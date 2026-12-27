import {test} from 'node:test';
import assert from 'node:assert/strict';
import {mkdtempSync,readFileSync,rmSync} from 'node:fs';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import {maxProjectStallRetries,maxStallRetries,navigationStalls,withStallRetries} from '../scripts/browser-stalls.mjs';
import {passedUnits,units} from '../scripts/browser-units.mjs';
import {isProjectRun,validate} from '../scripts/check-browser.mjs';

const projects=['iphone-webkit','android-chromium','desktop-chromium','desktop-firefox','desktop-webkit'];
const stallErrors=[{message:'Test timeout of 120000ms exceeded.'},
 {message:'Error: page.goto: Test timeout of 120000ms exceeded.\nCall log:\n  - navigating to "http://127.0.0.1:4175/", waiting until "load"\n'}];
const passed={status:'expected',results:[{status:'passed',retry:0,errors:[]}]};
const stalled={status:'unexpected',results:[{status:'timedOut',retry:0,errors:stallErrors}]};

// Each listed file declares its test at a fixed line, whichever files a report selects.
const declared={'a.spec.js':0,'b.spec.js':1};
// A report with one test per (file, project); outcome(file, project) overrides individual tests.
// Like Playwright, a spec id comes from the test of the first selected project, so an individual
// retry of a later project reports a different spec id for the same declaration.
function report(files,outcome=()=>passed,selected=projects) {
 const specs=files.map((file,index)=>{const n=declared[file]??index;return {id:`id-${file}-${selected[0]}`,file,line:10+n,column:3,title:`works ${n}`,
  tests:selected.map(projectName=>({projectName,expectedStatus:'passed',annotations:[],...structuredClone(outcome(file,projectName))}))};});
 const all=specs.flatMap(spec=>spec.tests);
 return {config:{rootDir:'/repo/webApp/tests/browser',projects:projects.map(name=>({name}))},errors:[],
  stats:{expected:all.filter(t=>t.status==='expected').length,unexpected:all.filter(t=>t.status==='unexpected').length,flaky:0,skipped:0},
  suites:[{specs}]};
}
const files=['a.spec.js','b.spec.js'];
const failing=(...cases)=>(file,project)=>cases.some(([f,p])=>f===file && p===project)?stalled:passed;

test('only WebKit page.goto timeouts waiting for load are navigation stalls',()=>{
 const stalls=navigationStalls(report(files,failing(['a.spec.js','desktop-webkit'],['b.spec.js','iphone-webkit'])));
 assert.deepEqual(stalls.map(({project,file,path})=>[project,file,path]),
  [['desktop-webkit','a.spec.js','/repo/webApp/tests/browser/a.spec.js'],['iphone-webkit','b.spec.js','/repo/webApp/tests/browser/b.spec.js']]);
 const timeoutOnly={status:'unexpected',results:[{status:'timedOut',retry:0,errors:[{message:'Error: page.goto: Timeout 120000ms exceeded.\nCall log:\n  - navigating to "http://127.0.0.1:4175/", waiting until "load"'}]}]};
 assert.equal(navigationStalls(report(files,(f,p)=>f==='a.spec.js' && p==='iphone-webkit'?timeoutOnly:passed)).length,1);
 const assertion={status:'unexpected',results:[{status:'failed',retry:0,errors:[{message:'Error: expect(locator).toHaveAttribute(expected) failed'}]}]};
 const clickTimeout={status:'unexpected',results:[{status:'timedOut',retry:0,errors:[{message:'Test timeout of 120000ms exceeded.'},
  {message:'Error: locator.click: Test timeout of 120000ms exceeded.'}]}]};
 for(const [name,other] of [['Chromium stall',failing(['a.spec.js','android-chromium'])],
  ['WebKit assertion',(f,p)=>f==='a.spec.js' && p==='desktop-webkit'?assertion:passed],
  ['WebKit click timeout',(f,p)=>f==='a.spec.js' && p==='desktop-webkit'?clickTimeout:passed],
  ['stall beside another failure',(f,p)=>p==='desktop-webkit'?(f==='a.spec.js'?stalled:assertion):passed]])
  assert.equal(navigationStalls(report(files,other)),null,name);
});

test('stalls beyond the retry limit, global errors and flaky results are not retried',()=>{
 const many=Array.from({length:maxStallRetries+1},(_,index)=>`s${index}.spec.js`);
 assert.equal(navigationStalls(report(many,(f,p)=>p==='desktop-webkit'?stalled:passed)),null);
 assert.equal(navigationStalls(report(many.slice(0,maxStallRetries),(f,p)=>p==='desktop-webkit'?stalled:passed)).length,maxStallRetries);
 const failed=report(files,failing(['a.spec.js','desktop-webkit']));
 assert.equal(navigationStalls({...failed,errors:[{message:'worker crashed'}]}),null);
 assert.equal(navigationStalls({...failed,stats:{...failed.stats,flaky:1}}),null);
 assert.equal(navigationStalls(report(files)),null);
});

test('a whole-project run has its own smaller retry limit',()=>{
 for(const args of [['--project=desktop-webkit'],['--project=iphone-webkit']])assert.equal(isProjectRun(args),true);
 for(const args of [[],['--project=desktop-webkit','a.spec.js'],['--project=a','--project=b'],['--project=desktop-*'],['--workers=1'],['a.spec.js']])
  assert.equal(isProjectRun(args),false,args.join(' '));
 // The two WebKit projects together must not exceed the limit of one complete run.
 assert.ok(maxProjectStallRetries>=1 && 2*maxProjectStallRetries<=maxStallRetries);
 const run=files=>({status:1,report:report(files,()=>stalled,['desktop-webkit'])});
 const retry=()=>({status:0,report:report(['a.spec.js'],undefined,['desktop-webkit'])});
 assert.equal(withStallRetries(run(['a.spec.js']),retry,()=>{},maxProjectStallRetries).status,0);
 const two=run(files);
 assert.equal(withStallRetries(two,()=>assert.fail('must not retry'),()=>{},maxProjectStallRetries),two);
});

test('passing individual retries of any project certify the run and are recorded',()=>{
 const original=report(files,failing(['a.spec.js','desktop-webkit']));
 const calls=[],messages=[];
 const result=withStallRetries({status:1,report:original},stall=>{
  calls.push([stall.project,`${stall.path}:${stall.line}`]);
  return {status:0,report:report(['a.spec.js'],undefined,['desktop-webkit'])};
 },message=>messages.push(message));
 assert.deepEqual(calls,[['desktop-webkit','/repo/webApp/tests/browser/a.spec.js:10']]);
 assert.equal(result.status,0);
 assert.deepEqual(result.report.stats,{...original.stats,expected:original.stats.expected+1,unexpected:0});
 assert.deepEqual(result.report.stallRetries,[{project:'desktop-webkit',file:'a.spec.js',line:10,title:'works 0'}]);
 const manifest=units(report(files));
 assert.equal(passedUnits(manifest,result.report).length,manifest.size);
 assert.equal(passedUnits(manifest,original).length,manifest.size-1);
 assert.ok(messages.some(message=>message.includes('WebKit bug 325840')));
});

test('a failed or incomplete retry keeps the original failure',()=>{
 const original={status:1,report:report(files,failing(['a.spec.js','desktop-webkit'],['b.spec.js','iphone-webkit']))};
 const retryReports=[
  {status:1,report:report(['a.spec.js'],()=>stalled,['desktop-webkit'])},
  {status:0,report:report(['other.spec.js'],undefined,['desktop-webkit'])},
  {status:0,report:report(['a.spec.js'],undefined,['iphone-webkit'])},
  {status:0,report:(retried=>{retried.suites[0].specs[0].column=4;return retried;})(report(['a.spec.js'],undefined,['desktop-webkit']))},
  {status:0,report:{...report(['a.spec.js'],undefined,['desktop-webkit']),errors:[{message:'global'}]}},
  {status:0}];
 for(const retry of retryReports) {
  let calls=0;
  assert.equal(withStallRetries(original,()=>{calls++;return retry;},()=>{}),original);
  assert.equal(calls,1);
 }
 const unrelated={status:1,report:report(files,failing(['a.spec.js','desktop-chromium']))};
 assert.equal(withStallRetries(unrelated,()=>assert.fail('must not retry'),()=>{}),unrelated);
});

test('a run certified by retries publishes a receipt that lists them',t=>{
 const directory=mkdtempSync(join(tmpdir(),'qrevy-browser-stalls-'));
 t.after(()=>rmSync(directory,{recursive:true,force:true}));
 const original=report(files,failing(['b.spec.js','iphone-webkit']));
 const retried=withStallRetries({status:1,report:original},()=>({status:0,report:report(['b.spec.js'],undefined,['iphone-webkit'])}),()=>{});
 const manifest=units(report(files));
 assert.equal(validate({directory,key:()=>'key',now:()=>1000,log:()=>{},discover:()=>manifest,run:()=>retried}),0);
 const receipt=JSON.parse(readFileSync(join(directory,'success.json'),'utf8'));
 assert.deepEqual(receipt.stallRetries,[{project:'iphone-webkit',file:'b.spec.js',line:11,title:'works 1'}]);
});
