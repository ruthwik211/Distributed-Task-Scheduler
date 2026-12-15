import http from 'k6/http';
import { check } from 'k6';
const runId=__ENV.RUN_ID;
if(!runId) throw new Error('Unique RUN_ID required');
export const options={vus:1,iterations:1,thresholds:{checks:['rate==1']}};
export default function() {
 const url=(__ENV.BASE_URL||'http://127.0.0.1:8080')+'/api/v1/tasks';
 const body={idempotencyKey:runId+':same',runId,payload:{message:'duplicate'}};
 const requests=Array.from({length:20},()=>['POST',url,JSON.stringify(body),{headers:{'Content-Type':'application/json'}}]);
 const results=http.batch(requests);
 check(results,{
  'one creation':r=>r.filter(x=>x.status===202).length===1,
  'nineteen replays':r=>r.filter(x=>x.status===200).length===19,
  'same task ID':r=>new Set(r.map(x=>x.json('id'))).size===1
 });
 body.payload.message='conflict';
 const conflict=http.post(url,JSON.stringify(body),{headers:{'Content-Type':'application/json'}});
 check(conflict,{'mismatch conflicts':r=>r.status===409});
}
