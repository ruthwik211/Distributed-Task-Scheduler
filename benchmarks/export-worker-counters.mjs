import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';

const root='benchmarks/results', records=[];
for(const directory of fs.readdirSync(root,{withFileTypes:true}).filter(e=>e.isDirectory())) {
 const folder=path.join(root,directory.name),summary=path.join(folder,'summary.json');
 if(!fs.existsSync(summary)||!JSON.parse(fs.readFileSync(summary,'utf8')).phase)continue;
 for(const file of fs.readdirSync(folder).filter(f=>f.endsWith('.log'))) {
  const content=fs.readFileSync(path.join(folder,file),'utf8');
  const samples=content.split(/\r?\n/).filter(line=>line.includes('WORKER_METRICS')).map(line=>{
   const sample={at:line.split(' ')[0]};
   for(const match of line.matchAll(/(\w+)=([^ ]+)/g))sample[match[1]]=match[1]==='workerId'?match[2]:Number(match[2]);
   return sample;
  });
  if(samples.length)records.push({source:path.join(folder,file).replaceAll('\\','/'),sha256:crypto.createHash('sha256').update(content).digest('hex'),samples});
 }
}
fs.writeFileSync(root+'/worker-counters.json',JSON.stringify(records,null,2));
console.log('Exported counters from '+records.length+' worker logs');
