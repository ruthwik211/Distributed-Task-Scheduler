import fs from 'node:fs';
import path from 'node:path';
import {spawn} from 'node:child_process';
import assert from 'node:assert/strict';
const root=process.cwd(), env={...process.env};
for(const line of fs.readFileSync('.env','utf8').split(/\r?\n/)) {
 const match=line.match(/^([A-Z_]+)=(.*)$/); if(match) env[match[1]]=match[2];
}
const psql=process.env.PSQL || 'C:/Program Files/PostgreSQL/17/bin/psql.exe';
const output='benchmarks/results/local-'+new Date().toISOString().replace(/[:.]/g,'-');
fs.mkdirSync(output,{recursive:true});
const manifest={startedAt:new Date().toISOString(),driver:process.env.BENCHMARK_DRIVER || 'Node fetch',runs:[],checks:[],crashes:[]};
let queryIndex=0;
const sql=q=>new Promise((resolve,reject)=>{
 const file=path.join(root,'.local','query-'+process.pid+'-'+(queryIndex++));
 fs.writeFileSync(file+'.sql',q);const input=fs.openSync(file+'.sql','r'),out=fs.openSync(file+'.out','w'),err=fs.openSync(file+'.err','w');
 const child=spawn(psql,['-X','-q','-t','-A','-v','ON_ERROR_STOP=1','-h',env.DB_HOST,'-p',env.DB_PORT||'5432','-U',env.DB_USERNAME,'-d',env.DB_NAME],{env:{...env,PGPASSWORD:env.DB_PASSWORD},windowsHide:true,stdio:[input,out,err]});
 [input,out,err].forEach(fd=>fs.closeSync(fd));child.on('error',reject);child.on('close',code=>code===0?resolve(fs.readFileSync(file+'.out','utf8').trim()):reject(new Error(fs.readFileSync(file+'.err','utf8'))));
});
const json=async q=>JSON.parse(await sql('SELECT row_to_json(result) FROM ('+q+') result;'));
const quote=s=>"'"+s.replaceAll("'","''")+"'";
const sleep=ms=>new Promise(resolve=>setTimeout(resolve,ms));
async function until(fn,timeout=120000) {
 const deadline=Date.now()+timeout;
 while(Date.now()<deadline) { if(await fn()) return; await sleep(100); }
 throw new Error('Condition timed out');
}
const children=new Set();
function launch(module,properties=[]) {
 const name=module+'-'+Date.now()+'-'+Math.random().toString(16).slice(2);
 const log=path.join(output,name+'.log'), fd=fs.openSync(log,'a');
 const child=spawn('java',['-jar',module+'/target/'+module+'-1.0.0.jar',...properties],{env,windowsHide:true,stdio:['ignore',fd,fd]});
 fs.closeSync(fd); children.add(child);
 child.on('exit',()=>children.delete(child));
 return {child,log};
}
async function ready(process) {
 await until(()=> {
  if(process.child.exitCode!==null || process.child.signalCode!==null) throw new Error('JVM exited: '+process.log);
  return fs.readFileSync(process.log,'utf8').includes('Started ');
 },90000);
}
async function stop(process) {
 if(process.child.exitCode===null) {
  process.child.kill(); await until(()=>process.child.exitCode!==null || process.child.signalCode!==null,10000);
 }
}
let fleet=[];
async function workers(count,extra=[]) {
 for(const process of fleet) await stop(process); fleet=[];
 for(let i=0;i<count;i++) fleet.push(launch('scheduler',['--spring.profiles.active=worker',...extra]));
 await Promise.all(fleet.map(ready));
}
async function request(body) {
 const response=await fetch('http://127.0.0.1:8080/api/v1/tasks',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(body)});
 return {status:response.status,body:await response.json()};
}
async function submit(run,count,{lead=0,spacing=0}={}) {
 const start=Date.now(),due=start+lead;
 let index=0;
 await Promise.all(Array.from({length:20},async()=>{
  while(index<count) {
   const n=index++,body={idempotencyKey:run+':'+n,runId:run,payload:{message:'benchmark notification'}};
   if(lead) body.scheduledAt=new Date(due+n*spacing).toISOString();
   const response=await request(body); assert.equal(response.status,202);assert.equal(response.body.idempotencyKey,body.idempotencyKey);
  }
 }));
 return {acceptanceSeconds:(Date.now()-start)/1000,scheduledFrom:lead?new Date(due).toISOString():null};
}
async function completed(run,count) {
 await until(async()=>+(await sql("SELECT count(*) FROM scheduler.tasks WHERE run_id="+quote(run)+" AND status IN ('SUCCEEDED','FAILED','CANCELLED')"))===count,1800000);
}
async function results(run,count) {
 const r=quote(run);
 const totals=await json("SELECT count(*)::int accepted,count(*) FILTER(WHERE status='SUCCEEDED')::int succeeded,count(*) FILTER(WHERE status='FAILED')::int failed,count(*) FILTER(WHERE status IN ('PENDING','RUNNING'))::int unfinished FROM scheduler.tasks WHERE run_id="+r);
 const latency=await json("SELECT count(*)::int samples,count(*) FILTER(WHERE a.started_at<a.eligible_at OR a.claimed_at<a.eligible_at)::int early,percentile_cont(0.5) WITHIN GROUP(ORDER BY extract(epoch from(a.started_at-a.eligible_at))*1000) p50_ms,percentile_cont(0.95) WITHIN GROUP(ORDER BY extract(epoch from(a.started_at-a.eligible_at))*1000) p95_ms,percentile_cont(0.99) WITHIN GROUP(ORDER BY extract(epoch from(a.started_at-a.eligible_at))*1000) p99_ms,max(extract(epoch from(a.started_at-a.eligible_at))*1000) max_ms FROM scheduler.task_attempts a JOIN scheduler.tasks t ON t.id=a.task_id WHERE t.run_id="+r+" AND a.attempt_number=1");
 const effects=await json("SELECT count(*)::int effects,count(*) FILTER(WHERE n.payload<>t.payload)::int mismatches FROM scheduler.tasks t JOIN receiver.notification_inbox n USING(idempotency_key) WHERE t.run_id="+r);
 const audit=await json("SELECT count(*) FILTER(WHERE d.outcome='CREATED')::int created,count(*) FILTER(WHERE d.outcome='DUPLICATE')::int duplicates,count(*) FILTER(WHERE d.outcome='RETRYABLE_FAILURE')::int transient_failures FROM receiver.delivery_events d JOIN scheduler.tasks t USING(idempotency_key) WHERE t.run_id="+r);
 const window=await json("SELECT extract(epoch from(max(t.completed_at)-min(a.started_at))) seconds FROM scheduler.tasks t JOIN scheduler.task_attempts a ON a.task_id=t.id WHERE t.run_id="+r);
 const missing=+(await sql("SELECT count(*) FROM generate_series(0,"+(count-1)+") n LEFT JOIN scheduler.tasks t ON t.idempotency_key="+r+"||':'||n::text LEFT JOIN receiver.notification_inbox i ON i.idempotency_key=t.idempotency_key WHERE t.id IS NULL OR i.idempotency_key IS NULL"));
 return {runId:run,intended:count,...totals,...effects,...audit,missing,latency,processingSeconds:window.seconds,successfulTasksPerSecond:totals.unfinished?null:totals.succeeded/window.seconds};
}
function save() { fs.writeFileSync(path.join(output,'summary.json'),JSON.stringify(manifest,null,2)); }
function record(result) {manifest.runs.push(result);save();console.log(JSON.stringify(result));}

export {fs,path,assert,output,manifest,sql,json,quote,sleep,until,launch,ready,stop,workers,request,submit,completed,results,save,record,children};
export function fleetProcesses() { return fleet; }
