// A unit includes every test and hook in one project/spec file.
export function units(report) {
 const result=new Map();
 function visit(suites) {
  for(const suite of suites??[]) {
   for(const spec of suite.specs??[])for(const test of spec.tests??[]) {
    const name=`[${test.projectName}] › ${spec.file}`;
    const entries=result.get(name)??[];
    entries.push({id:spec.id,test});result.set(name,entries);
   }
   visit(suite.suites);
  }
 }
 visit(report?.suites);return result;
}
export function passedUnits(manifest,report) {
 if(!report || report.errors?.length!==0)return [];
 const actual=units(report),passed=[];
 for(const [name,expected] of manifest) {
  const found=actual.get(name);
  if(!found || found.length!==expected.length)continue;
  const ids=new Set(found.map(entry=>entry.id));
  if(ids.size!==expected.length || !expected.every(entry=>ids.has(entry.id)))continue;
  if(found.every(({test})=>{
   if(test.results?.length!==1)return false;
   const [run]=test.results;
   if(run.errors?.length || run.retry!==0)return false;
   if(run.status==='passed')return test.status==='expected' && test.expectedStatus==='passed';
   return run.status==='skipped' && [...(test.annotations??[]),...(run.annotations??[])]
    .some(annotation=>annotation.type==='skip' && annotation.description?.trim());
  }))passed.push(name);
 }
 return passed;
}
