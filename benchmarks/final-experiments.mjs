import {spawn} from 'node:child_process';
import {fs,path,assert,output,manifest,sql,json,quote,sleep,until,launch,ready,stop,workers,request,submit,completed,results,save,record,children,fleetProcesses} from './harness.mjs';

const phase=process.argv[2] || 'recovery';
const repetitionsOverride=process.env.BENCHMARK_REPETITIONS?Number(process.env.BENCHMARK_REPETITIONS):null;
if(repetitionsOverride!==null)assert.ok(Number.isInteger(repetitionsOverride)&&repetitionsOverride>=1&&repetitionsOverride<=10,'Invalid BENCHMARK_REPETITIONS');
assert.ok(['recovery','horizontal','latency','vertical','delivery'].includes(phase),'Unknown phase');
const prefix='final-'+Date.now()+'-'+phase;
manifest.driver='k6 v2.4.0 + native JVM orchestration';
manifest.phase=phase;
const resumed=process.env.BENCHMARK_RESUME_FROM ? JSON.parse(fs.readFileSync(process.env.BENCHMARK_RESUME_FROM,'utf8')) : null;
const completedRuns=[];
const resumePaths=new Set();
function collectCompleted(summary) {
 assert.equal(summary.phase,phase,'Resume phase mismatch');
 completedRuns.push(...summary.runs);
 if(summary.resumedFrom) {
  const source=path.resolve(summary.resumedFrom);
  assert.ok(!resumePaths.has(source),'Resume history contains a cycle');
  resumePaths.add(source);
  collectCompleted(JSON.parse(fs.readFileSync(source,'utf8')));
 }
}
if(resumed) {
 collectCompleted(resumed);
 manifest.resumedFrom=process.env.BENCHMARK_RESUME_FROM;
 manifest.previouslyCompletedRunIds=completedRuns.map(run=>run.runId);
}
let api,receiver,sampler,dbTimer,dbBusy=false;
const sampleManifest=path.resolve('.local/resources-'+process.pid+'.json');
let activeRun='startup';
function command(executable,args,log) {
 return new Promise((resolve,reject)=>{
  const fd=fs.openSync(log,'a');
  const child=spawn(executable,args,{windowsHide:true,stdio:['ignore',fd,fd]});fs.closeSync(fd);
  child.on('error',reject);child.on('exit',code=>code===0?resolve():reject(new Error(executable+' exited '+code+'; '+log)));
 });
}
const k6=process.env.K6 || path.resolve('.tools/k6/k6-v2.4.0-windows-amd64/k6.exe');
async function load(run,count,settings={}) {
 activeRun=run;updateResources();
 const args=['run','--quiet','--summary-export',path.resolve(output,run+'-k6.json'),'-e','RUN_ID='+run,'-e','COUNT='+count];
 for(const [key,value] of Object.entries(settings)) args.push('-e',key+'='+value);
 args.push('benchmarks/submit.js');
 await command(k6,args,path.join(output,run+'-k6.txt'));
}
function updateResources() {
 fs.writeFileSync(sampleManifest,JSON.stringify({runId:activeRun,pids:[...children].map(c=>c.pid)}));
}
async function receiverMode(extra=[]) {
 if(receiver) await stop(receiver);
 receiver=launch('receiver',extra.length?['--spring.profiles.active=benchmark',...extra]:[]);
 await ready(receiver);updateResources();
}
async function warm(name,count=100) {await submit(name,count);await completed(name,count);}
async function verifyRun(run,count,extra={}) {
 await completed(run,count);
 const result=await results(run,count);
 assert.equal(result.accepted,count);assert.equal(result.succeeded,count);
 assert.equal(result.effects,count);assert.equal(result.missing,0);assert.equal(result.mismatches,0);
 const checks=await json("SELECT count(*) FILTER(WHERE a.claimed_at<a.eligible_at OR a.started_at<a.eligible_at)::int early_attempts,count(*) FILTER(WHERE a.started_at IS NULL)::int unstarted_attempts FROM scheduler.tasks t JOIN scheduler.task_attempts a ON a.task_id=t.id WHERE t.run_id="+quote(run));
 assert.equal(checks.early_attempts,0);
 const historyErrors=+await sql("SELECT count(*) FROM (SELECT t.id,t.attempt_count FROM scheduler.tasks t LEFT JOIN scheduler.task_attempts a ON a.task_id=t.id WHERE t.run_id="+quote(run)+" GROUP BY t.id HAVING count(a.task_id)<>t.attempt_count OR max(a.attempt_number)<>t.attempt_count) invalid");
 assert.equal(historyErrors,0);
 Object.assign(result,checks,{historyErrors});
 record({...extra,...result});return result;
}
function identity(process) {
 const match=fs.readFileSync(process.log,'utf8').match(/Worker started workerId=([a-f0-9-]+)/);
 assert.ok(match);return match[1];
}
async function owned(workerId,run) {
 return JSON.parse(await sql("SELECT coalesce(json_agg(r),'[]'::json) FROM (SELECT id,attempt_count,worker_id,lease_until FROM scheduler.tasks WHERE worker_id="+quote(workerId)+"::uuid AND run_id="+quote(run)+" AND status='RUNNING') r"));
}
async function recoverySamples(run,event,oldWorker) {
 const rows=JSON.parse(await sql("SELECT json_agg(r) FROM (SELECT t.id,t.status,a.attempt_number,a.worker_id,a.claimed_at,a.started_at,t.completed_at,extract(epoch FROM(a.claimed_at-"+quote(event.failureAt)+"::timestamptz)) reassignment_seconds,extract(epoch FROM(t.completed_at-"+quote(event.failureAt)+"::timestamptz)) completion_seconds FROM scheduler.tasks t LEFT JOIN scheduler.task_attempts a ON a.task_id=t.id AND a.attempt_number=2 WHERE t.run_id="+quote(run)+") r"));
 for(const row of rows) {
  assert.equal(row.status,'SUCCEEDED');assert.equal(row.attempt_number,2);assert.notEqual(row.worker_id,oldWorker);
  const old=event.affected.find(x=>x.id===row.id);
  row.lease_expiry_to_reassignment_seconds=(Date.parse(row.claimed_at)-Date.parse(old.lease_until))/1000;
 }
 return rows;
}
try {
 api=launch('scheduler',['--spring.profiles.active=api']);await ready(api);
 await receiverMode();
 const preciseKey=prefix+'-precision';
 const preciseBody=amount=>'{"idempotencyKey":"'+preciseKey+'","payload":{"amount":'+amount+'}}';
 const sendPrecise=body=>fetch('http://127.0.0.1:8080/api/v1/tasks',{method:'POST',headers:{'Content-Type':'application/json'},body});
 assert.equal((await sendPrecise(preciseBody('0.1234567890123456789012345678901'))).status,202);
 assert.equal((await sendPrecise(preciseBody('0.1234567890123456789012345678902'))).status,409);
 assert.equal(await sql("SELECT payload->>'amount' FROM scheduler.tasks WHERE idempotency_key="+quote(preciseKey)),'0.1234567890123456789012345678901');
 manifest.checks.push('Actual HTTP parser preserves distinct high precision decimals and returns semantic conflict');
 updateResources();
 sampler=spawn('powershell',['-NoProfile','-ExecutionPolicy','Bypass','-File','scripts/sample-resources.ps1','-Manifest',sampleManifest,'-OutputFile',path.resolve(output,'resources.jsonl')],{windowsHide:true,stdio:'ignore'});
 dbTimer=setInterval(async()=>{
  updateResources();
  if(dbBusy)return;dbBusy=true;
  try {
   const stats=await json("SELECT clock_timestamp() AS at,numbackends,xact_commit,xact_rollback,blks_read,blks_hit,tup_returned,tup_fetched FROM pg_stat_database WHERE datname=current_database()");
   fs.appendFileSync(path.join(output,'database-resources.jsonl'),JSON.stringify({runId:activeRun,...stats})+'\n');
  } catch(error) {manifest.resourceError=error.message;} finally {dbBusy=false;}
 },2000);

 if(phase==='recovery') {
  for(let eventIndex=0;eventIndex<20;eventIndex++) {
   await workers(0);
   const point=eventIndex%2===0?'before-send':'after-success';
   const run=prefix+'-'+eventIndex;activeRun=run;
   const doomed=launch('scheduler',['--spring.profiles.active=worker,benchmark','--benchmark.hold-key-prefix='+run+':','--benchmark.hold-point='+point]);
   await ready(doomed);await submit(run,8);
   await until(()=>fs.readFileSync(doomed.log,'utf8').split('BENCHMARK_HELD').length-1===8,15000);
   await workers(2); // Both peers are fully started BEFORE failure and have all slots free.
   const peersReadyAt=new Date().toISOString(),oldWorker=identity(doomed);
   const before=await owned(oldWorker,run);assert.equal(before.length,8);
   const failureAt=new Date().toISOString();
   await stop(doomed);
   const exitObservedAt=new Date().toISOString();
   const affected=await owned(oldWorker,run);assert.equal(affected.length,8);
   const event={eventId:eventIndex,runId:run,point,failureAt,exitObservedAt,peersReadyAt,peerWorkerIds:fleetProcesses().map(identity),oldWorker,affected};
   await completed(run,8);event.samples=await recoverySamples(run,event,oldWorker);
   manifest.crashes.push(event);
   const result=await verifyRun(run,8,{experiment:'healthy-peer-recovery',eventIndex,point});
   if(point==='after-success') assert.equal(result.duplicates,8);
   save();console.log('CRASH '+eventIndex+' '+point+' recovered=8');
  }
  await workers(0);
  const run=prefix+'-stale',held=launch('scheduler',['--spring.profiles.active=worker,benchmark','--benchmark.hold-key-prefix='+run+':','--benchmark.hold-point=after-success']);
  await ready(held);await submit(run,8);
  await until(()=>fs.readFileSync(held.log,'utf8').split('BENCHMARK_HELD').length-1===8,15000);
  await workers(2);
  const controlLog=path.join(output,'suspend-resume.txt');
  await command('powershell',['-NoProfile','-ExecutionPolicy','Bypass','-File','scripts/process-control.ps1','-ProcessId',String(held.child.pid),'-Action','Suspend'],controlLog);
  const suspendedAt=new Date().toISOString();
  try {
   await completed(run,8);
   const stateBefore=await sql("SELECT json_agg(r ORDER BY id) FROM (SELECT id,status,attempt_count,completed_at,updated_at FROM scheduler.tasks WHERE run_id="+quote(run)+") r");
   await command('powershell',['-NoProfile','-ExecutionPolicy','Bypass','-File','scripts/process-control.ps1','-ProcessId',String(held.child.pid),'-Action','Resume'],controlLog);
   await until(()=>fs.readFileSync(held.log,'utf8').split('Stale completion rejected').length-1===8,45000);
   const stateAfter=await sql("SELECT json_agg(r ORDER BY id) FROM (SELECT id,status,attempt_count,completed_at,updated_at FROM scheduler.tasks WHERE run_id="+quote(run)+") r");
   assert.equal(stateAfter,stateBefore);
   manifest.staleWorker={runId:run,suspendedAt,rejectedCompletions:8,acceptedStaleWrites:0,unchangedNewGeneration:true};
   await verifyRun(run,8,{experiment:'suspend-resume'});
  } finally {
   await command('powershell',['-NoProfile','-ExecutionPolicy','Bypass','-File','scripts/process-control.ps1','-ProcessId',String(held.child.pid),'-Action','Resume'],controlLog);
   await stop(held);
  }
 }
 if(phase==='horizontal'||phase==='vertical') {
  await receiverMode(['--benchmark.receiver-delay-ms=50']);
  const configurations=phase==='horizontal'?[1,2,3,5].map(n=>[n,8]):[1,2,4,8,16].map(n=>[1,n]);
  const repetitions=repetitionsOverride ?? (phase==='horizontal'?3:1);
  for(let repetition=1;repetition<=repetitions;repetition++) {
   for(const [count,capacity] of configurations) {
    if(completedRuns.some(run=>run.repetition===repetition&&run.workers===count&&run.capacity===capacity)) continue;
    await workers(count,['--scheduler.worker.concurrency='+capacity,'--scheduler.worker.batch-size='+capacity]);
    await warm(prefix+'-warm-'+repetition+'-'+count+'-'+capacity);
    const run=prefix+'-'+repetition+'-'+count+'-'+capacity;
    const due=new Date(Date.now()+30000).toISOString();
    await load(run,10000,{DUE_AT:due});
    assert.ok(Date.now()<Date.parse(due),'Preload finished after eligibility');
    await verifyRun(run,10000,{experiment:phase,workers:count,capacity,repetition,receiverDelayMs:50,scheduledAt:due});
   }
  }
 }
 if(phase==='latency') {
  for(let repetition=1;repetition<=(repetitionsOverride??3);repetition++) {
   for(const pollMs of [50,5]) {
    if(completedRuns.some(run=>run.repetition===repetition&&run.pollMs===pollMs)) continue;
    await workers(1,['--scheduler.worker.poll-interval='+pollMs+'ms']);
    await warm(prefix+'-warm-'+repetition+'-'+pollMs);
    const run=prefix+'-'+repetition+'-'+pollMs;
    await load(run,5000,{MODE:'steady',RATE:50,DURATION_SEC:100,LEAD_MS:2000,VUS:100});
    await verifyRun(run,5000,{experiment:'latency',workers:1,capacity:8,pollMs,repetition,offeredRate:50});
   }
  }
 }
 if(phase==='delivery') {
  const run=prefix+'-workload';
  await receiverMode(['--benchmark.receiver-delay-ms=50','--benchmark.failure-key='+run+':0','--benchmark.first-response-delay-ms=2500']);
  await workers(3);await warm(prefix+'-warm');
  const loading=load(run,10000);
  for(let eventIndex=0;eventIndex<3;eventIndex++) {
   const victim=fleetProcesses()[eventIndex];
   await until(async()=> (await owned(identity(victim),run)).length>=4,30000);
   const oldWorker=identity(victim),before=await owned(oldWorker,run);
   const failureAt=new Date().toISOString();await stop(victim);
   const exitObservedAt=new Date().toISOString();
   const affected=await owned(oldWorker,run);
   assert.ok(affected.length>0,'Failure must abandon owned work');
   manifest.crashes.push({eventId:eventIndex,runId:run,failureAt,exitObservedAt,oldWorker,before,affected});
   // Restore capacity while other workers stay alive. Replacement startup is NOT the recovery metric.
   const replacement=launch('scheduler',['--spring.profiles.active=worker']);await ready(replacement);
   save();
  }
  await loading;
  await verifyRun(run,10000,{experiment:'ongoing-workload-failures',crashEvents:3,receiverDelayMs:50});
  for(const event of manifest.crashes) {
   event.samples=[];
   for(const old of event.affected) {
    const sample=await json("SELECT t.id,t.status,a.attempt_number,a.worker_id,a.claimed_at,t.completed_at,extract(epoch FROM(a.claimed_at-"+quote(event.failureAt)+"::timestamptz)) reassignment_seconds FROM scheduler.tasks t JOIN scheduler.task_attempts a ON a.task_id=t.id WHERE t.id="+quote(old.id)+"::uuid AND a.attempt_number="+(old.attempt_count+1));
    assert.equal(sample.status,'SUCCEEDED');assert.notEqual(sample.worker_id,event.oldWorker);
    sample.lease_expiry_to_reassignment_seconds=(Date.parse(sample.claimed_at)-Date.parse(old.lease_until))/1000;
    event.samples.push(sample);
   }
  }
 }
 assert.equal(await sql("SELECT payload->>'amount' FROM receiver.notification_inbox WHERE idempotency_key="+quote(preciseKey)),'0.1234567890123456789012345678901');
 manifest.checks.push('Receiver effect retains every submitted decimal digit');
 manifest.finishedAt=new Date().toISOString();
} catch(error) {manifest.error=error.stack;save();process.exitCode=1;console.error(error);}
finally {
 if(dbTimer)clearInterval(dbTimer);
 if(fs.existsSync(sampleManifest))fs.unlinkSync(sampleManifest);
 if(sampler)sampler.kill();
 await workers(0);
 for(const child of [...children]) {if(child.exitCode===null&&child.signalCode===null)child.kill();}
 save();console.log('Evidence: '+output);
}
