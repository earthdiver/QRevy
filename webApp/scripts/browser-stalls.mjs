// Temporary workaround for WebKit bug 325840 (Playwright issues #42957 and #44440): under load, WebKit can
// cancel the first navigation to the COOP-protected app after its process switch. The document is
// answered, but the page never commits, so page.goto waits until the test times out; a longer
// timeout cannot help. Remove this module once a Playwright release ships the WebKit fix
// (WebKit pull request 75569).
import {join} from 'node:path';

const stallProjects=new Set(['iphone-webkit','desktop-webkit']);
// Full runs have shown at most two stalls; more failures indicate a real WebKit problem.
export const maxStallRetries=3;
// CI runs each of the two WebKit projects in its own job; together they stay within the full-run limit.
export const maxProjectStallRetries=1;
const timeoutError=/^(?:\w*Error: )?(?:page\.goto: )?(?:Test timeout of|Timeout) \d+ms exceeded/;

function clean(message) {return String(message??'').replace(/\x1b\[[0-9;]*m/g,'');}

function isStall(test) {
 if(!stallProjects.has(test.projectName) || test.results?.length!==1)return false;
 const [result]=test.results,errors=(result.errors??[]).map(error=>clean(error.message));
 return result.status==='timedOut' && result.retry===0 && errors.length>0 &&
  errors.every(message=>timeoutError.test(message)) &&
  errors.some(message=>message.includes('page.goto:') && message.includes('waiting until "load"'));
}

function tests(report) {
 const found=[];
 (function visit(suites) {
  for(const suite of suites??[]) {
   for(const spec of suite.specs??[])for(const test of spec.tests??[])found.push({spec,test});
   visit(suite.suites);
  }
 })(report?.suites);
 return found;
}

/** Return the failed tests when every failure is a WebKit navigation stall, otherwise null. */
export function navigationStalls(report,limit=maxStallRetries) {
 if(!report || report.errors?.length!==0 || report.stats?.flaky!==0 || !report.config?.rootDir)return null;
 const failed=tests(report).filter(({test})=>test.status==='unexpected');
 if(failed.length===0 || failed.length>limit || failed.length!==report.stats.unexpected ||
  !failed.every(({test})=>isStall(test)))return null;
 return failed.map(({spec,test})=>({project:test.projectName,file:spec.file,line:spec.line,column:spec.column,
  title:spec.title,path:join(report.config.rootDir,spec.file)}));
}

// A report names each spec after the test of its first selected project, so an individual retry of
// a later project carries a different spec id. Match the declaration and project instead.
function sameTest(spec,test,stall) {
 return spec.file===stall.file && spec.line===stall.line && spec.column===stall.column &&
  spec.title===stall.title && test.projectName===stall.project;
}

/** Find the retried test in a passing individual run; every test it selected must pass. */
function retriedTest(report,stall) {
 if(!report || report.errors?.length!==0 || report.stats?.unexpected!==0 || report.stats?.flaky!==0)return null;
 const selected=tests(report);
 if(selected.length===0 || !selected.every(({test})=>test.status==='expected' || test.status==='skipped'))return null;
 const match=selected.find(({spec,test})=>sameTest(spec,test,stall));
 const result=match?.test.results;
 return match && match.test.status==='expected' && result?.length===1 && result[0].status==='passed' &&
  result[0].retry===0 && !result[0].errors?.length ? match.test : null;
}

/**
 * Retry each WebKit navigation stall once, individually. When all retries pass, return a passing
 * result whose report carries the retried runs and lists them in stallRetries; otherwise keep the
 * original failure.
 */
export function withStallRetries(result,rerun,log=console.log,limit=maxStallRetries) {
 if(result.status===0)return result;
 const stalls=navigationStalls(result.report,limit);
 if(!stalls)return result;
 log(`WebKit navigation stall (WebKit bug 325840): retrying ${stalls.length} test(s) once, individually.`);
 const replacements=new Map();
 for(const stall of stalls) {
  const retry=rerun(stall),test=retry.status===0?retriedTest(retry.report,stall):null;
  log(`  ${test?'passed':'failed'} on retry: [${stall.project}] › ${stall.file}:${stall.line} › ${stall.title}`);
  if(!test)return result;
  replacements.set(stall,test);
 }
 const report=structuredClone(result.report);
 for(const {spec,test} of tests(report)) {
  const stall=[...replacements.keys()].find(stall=>sameTest(spec,test,stall));
  if(stall)spec.tests[spec.tests.indexOf(test)]=structuredClone(replacements.get(stall));
 }
 report.stats={...report.stats,expected:report.stats.expected+stalls.length,unexpected:report.stats.unexpected-stalls.length};
 report.stallRetries=stalls.map(({project,file,line,title})=>({project,file,line,title}));
 log(`Browser checks passed after ${stalls.length} individual WebKit stall retr${stalls.length===1?'y':'ies'}.`);
 return {status:0,report};
}
