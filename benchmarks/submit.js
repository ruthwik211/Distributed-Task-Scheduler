import http from 'k6/http';
import { check } from 'k6';
import exec from 'k6/execution';
import { Counter } from 'k6/metrics';
const runId=__ENV.RUN_ID;
if(!runId || !/^[a-zA-Z0-9_-]{1,80}$/.test(runId)) throw new Error('Unique RUN_ID (ASCII letters, digits, _ or -; max 80) required');
const mode=__ENV.MODE || 'fixed';
if(!['fixed','steady'].includes(mode)) throw new Error('MODE must be fixed or steady');
function number(name, fallback,min=1,max=1000000) {
 const n=Number(__ENV[name] || fallback);
 if(!Number.isInteger(n)||n<min||n>max) throw new Error('Invalid '+name);
 return n;
}
const count=number('COUNT',10000),rate=number('RATE',50),duration=number('DURATION_SEC',100);
const vus=number('VUS',20,1,200),lead=number('LEAD_MS',0,0,3600000);
if(__ENV.DUE_AT && !Number.isFinite(Date.parse(__ENV.DUE_AT))) throw new Error('Invalid DUE_AT');
const accepted=new Counter('accepted_tasks'),replays=new Counter('replayed_tasks'),rejected=new Counter('rejected_tasks');
export const options={
 scenarios:{submit:mode==='steady'?{executor:'constant-arrival-rate',rate,timeUnit:'1s',duration:duration+'s',preAllocatedVUs:vus,maxVUs:Math.max(vus,100)}:
 {executor:'shared-iterations',vus,iterations:count,maxDuration:'20m'}},
 summaryTrendStats:['avg','med','p(95)','p(99)','max'],
 thresholds:{checks:['rate==1'],http_req_failed:['rate==0'],replayed_tasks:['count==0'],rejected_tasks:['count==0'],
 ...(mode==='steady'?{dropped_iterations:['count==0']}:{})}
};
export default function() {
 // Some constant-arrival-rate runs schedule an iteration exactly at the duration boundary.
 // Keep the requested dataset exact without changing the configured arrival rate.
 if(mode==='steady' && exec.scenario.iterationInTest>=count) return;
 const key=runId+':'+exec.scenario.iterationInTest;
 const body={idempotencyKey:key,runId,payload:{message:'benchmark notification'}};
 if(__ENV.DUE_AT) body.scheduledAt=__ENV.DUE_AT;
 else if(lead) body.scheduledAt=new Date(Date.now()+lead).toISOString();
 const response=http.post((__ENV.BASE_URL||'http://127.0.0.1:8080')+'/api/v1/tasks',JSON.stringify(body),{headers:{'Content-Type':'application/json'},timeout:'10s'});
 let result;try{result=response.json();}catch(_){result=null;}
 const valid=check(response,{'new accepted':r=>r.status===202,'id and key':()=>result&&result.id&&result.idempotencyKey===key,
 'accepted before due':()=>!body.scheduledAt||Date.now()<Date.parse(body.scheduledAt)});
 accepted.add(valid?1:0);replays.add(response.status===200?1:0);rejected.add(!valid&&response.status!==200?1:0);
}
