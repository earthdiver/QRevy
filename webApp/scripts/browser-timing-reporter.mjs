import {mkdirSync,writeFileSync} from 'node:fs';
import {dirname,resolve} from 'node:path';
export default class TimingReporter {
 constructor(){this.samples=[];this.tests=[];}
 onBegin(config){this.config=config;}
 onStepEnd(test,result,step){
  if(!['pw:api','expect'].includes(step.category))return;
  const category=(/^(page\.goto|Navigate\b)/.test(step.title))?'navigation':step.category==='expect'?'expectation':'action';
  this.samples.push({project:test.parent.project().name,category,duration:step.duration,failed:Boolean(step.error)});
 }
 onTestEnd(test,result){this.tests.push({project:test.parent.project().name,file:test.location.file,title:test.title,
  duration:result.duration,status:result.status});}
 onEnd(result){this.result=result;}
 onExit(){
  if(!this.tests.length)return;
  const groups={};
  for(const sample of this.samples){const key=`${sample.project}/${sample.category}`;(groups[key]??=[]).push(sample.duration);}
  const timings=Object.fromEntries(Object.entries(groups).map(([name,values])=>{
   values.sort((a,b)=>a-b);return [name,{count:values.length,p95Ms:values[Math.ceil(values.length*.95)-1],maxMs:values.at(-1)}];
  }));
  const output=process.env.PLAYWRIGHT_JSON_OUTPUT_FILE?process.env.PLAYWRIGHT_JSON_OUTPUT_FILE+'.timing.json':
   resolve(this.config.projects[0].outputDir,'timings.json');
  mkdirSync(dirname(output),{recursive:true});
  writeFileSync(output,JSON.stringify({status:this.result?.status,durationMs:this.result?.duration,timings,tests:this.tests},null,2));
  console.log(`Browser timing report: ${output}`);
 }
}
