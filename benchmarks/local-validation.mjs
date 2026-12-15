import {fs,path,assert,output,manifest,sql,quote,until,launch,ready,stop,workers,request,completed,save,children,fleetProcesses} from './harness.mjs';
const prefix='validation-'+Date.now();
let api,receiver;
async function check(name,action) { await action();manifest.checks.push(name);save();console.log('PASS '+name); }
async function receiverMode(extra=[]) {
 if(receiver) await stop(receiver);
 receiver=launch('receiver',['--spring.profiles.active=benchmark',...extra]);await ready(receiver);
}
try {
 api=launch('scheduler',['--spring.profiles.active=api']);await ready(api);
 await receiverMode();await workers(1);
 await check('future schedule, cancellation, canonical offset replay and request bounds',async()=>{
  const run=prefix+'-future',scheduledAt=new Date(Date.now()+3000).toISOString();
  const body={idempotencyKey:run+':0',runId:run,payload:{a:1,b:2},scheduledAt};
  const created=await request(body);assert.equal(created.status,202);
  assert.equal((await request({...body,scheduledAt:scheduledAt.replace('Z','+00:00'),payload:{b:2,a:1},maxAttempts:5})).status,200);
  assert.equal((await request({...body,scheduledAt:new Date(Date.parse(scheduledAt)+1).toISOString()})).status,409);
  await completed(run,1);
  const early=+await sql('SELECT count(*) FROM scheduler.tasks t JOIN scheduler.task_attempts a ON a.task_id=t.id WHERE t.run_id='+quote(run)+' AND (a.started_at<t.scheduled_at OR a.claimed_at<t.scheduled_at)');
  assert.equal(early,0);
  const cancelled=await request({...body,idempotencyKey:prefix+':cancel',runId:prefix+'-cancel',scheduledAt:new Date(Date.now()+60000).toISOString()});
  for(let i=0;i<2;i++) assert.equal((await fetch('http://127.0.0.1:8080/api/v1/tasks/'+cancelled.body.id+'/cancel',{method:'POST'})).status,200);
  assert.equal((await request({idempotencyKey:prefix+':huge',payload:{message:'x'.repeat(40000)}})).status,413);
  assert.equal((await request({idempotencyKey:'unsafe key',payload:{}})).status,400);
 });
 await check('concurrent receiver deduplication and committed conflict audit',async()=>{
  const key=prefix+':receiver';
  const send=payload=>fetch('http://127.0.0.1:8081/internal/notifications',{method:'POST',headers:{'Content-Type':'application/json','Idempotency-Key':key},body:JSON.stringify(payload)});
  const responses=await Promise.all(Array.from({length:20},()=>send({message:'same'})));
  assert.equal(responses.filter(r=>r.status===201).length,1);assert.equal(responses.filter(r=>r.status===200).length,19);
  assert.equal((await send({message:'different'})).status,409);
  assert.equal(+await sql("SELECT count(*) FROM receiver.notification_inbox WHERE idempotency_key="+quote(key)),1);
  assert.equal(+await sql("SELECT count(*) FROM receiver.delivery_events WHERE idempotency_key="+quote(key)+" AND outcome='CONFLICT'"),1);
 });
 for(const scenario of [{name:'retry',failures:2,budget:5,status:'SUCCEEDED',attempts:3},{name:'exhaustion',failures:10,budget:2,status:'FAILED',attempts:2},{name:'permanent',permanent:true,budget:5,status:'FAILED',attempts:1}]) {
  await workers(0);
  const run=prefix+'-'+scenario.name,key=run+':0';
  await receiverMode(['--benchmark.failure-key='+key,'--benchmark.fail-first='+(scenario.failures||0),'--benchmark.permanent-failure='+(scenario.permanent||false)]);
  await workers(1);
  await check(scenario.name+' HTTP classification and persisted attempt budget',async()=>{
   const accepted=await request({idempotencyKey:key,runId:run,maxAttempts:scenario.budget,payload:{message:'test'}});
   assert.equal(accepted.status,202);await completed(run,1);
   const task=await (await fetch('http://127.0.0.1:8080/api/v1/tasks/'+accepted.body.id)).json();
   assert.equal(task.status,scenario.status);assert.equal(task.attemptCount,scenario.attempts);
   const history=await (await fetch('http://127.0.0.1:8080/api/v1/tasks/'+accepted.body.id+'/attempts')).json();
   assert.equal(history.length,scenario.attempts);
   if(scenario.name==='retry') {
    assert.ok(Date.parse(history[1].eligibleAt)-Date.parse(history[0].finishedAt)>=480);
    assert.ok(Date.parse(history[2].eligibleAt)-Date.parse(history[1].finishedAt)>=980);
   }
  });
 }
 manifest.finishedAt=new Date().toISOString();
} catch(error) {manifest.error=error.stack;process.exitCode=1;console.error(error);}
finally {
 await workers(0);if(receiver) await stop(receiver);if(api) await stop(api);
 for(const child of children) child.kill();save();console.log('Evidence: '+output);
}
