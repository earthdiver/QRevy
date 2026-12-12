import {test} from 'node:test';
import assert from 'node:assert/strict';
import {mkdtempSync,mkdirSync,readFileSync,rmSync,writeFileSync} from 'node:fs';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import {cacheAllowed,fingerprint,fingerprintEnvironment,hostInputs,successfulReport,validate,wslDriverNames} from '../scripts/check-browser.mjs';

const report={stats:{expected:1280,unexpected:0,flaky:0,skipped:15},errors:[],
 config:{projects:['iphone-webkit','android-chromium','desktop-chromium','desktop-firefox','desktop-webkit'].map(name=>({name}))}};
function fixture(t) {
 const directory=mkdtempSync(join(tmpdir(),'qrevy-browser-cache-'));
 t.after(()=>rmSync(directory,{recursive:true,force:true}));
 let runs=0,key='initial',clock=1000000,result={status:0,report};
 return {directory,get runs(){return runs;},set key(value){key=value;},set clock(value){clock=value;},set result(value){result=value;},
  check:options=>validate({directory,key:()=>key,now:()=>clock,log:()=>{},run:()=>{runs++;return result;},...options})};
}
test('only identical, recent, complete successes can be reused',t=>{
 const f=fixture(t);assert.equal(f.check(),0);assert.equal(f.check(),0);assert.equal(f.runs,1);
 f.key='changed';f.check();assert.equal(f.runs,2);
 f.clock=999999;f.check();assert.equal(f.runs,3);
 f.clock=999999+24*60*60*1000-1;f.check();assert.equal(f.runs,3);
 f.clock=999999+24*60*60*1000;f.check();assert.equal(f.runs,4);
 f.check({reuse:false});assert.equal(f.runs,5);
});
test('failure, cancellation, flaky, empty, incomplete and malformed reports cannot publish success',t=>{
 const f=fixture(t);
 for(const result of [{status:9,report},{status:1},{status:0},
  {status:0,report:{...report,stats:{...report.stats,flaky:1}}},
  {status:0,report:{...report,stats:{...report.stats,expected:0}}},
  {status:0,report:{...report,errors:[{message:'error'}]}},
  {status:0,report:{...report,config:{projects:[]}}}]) {
  f.result=result;f.check({reuse:false});const before=f.runs;f.check();assert.equal(f.runs,before+1);
 }
 assert.equal(successfulReport(report),true);
});
test('a failed forced rerun invalidates the earlier success',t=>{
 const f=fixture(t);f.check();f.result={status:5};assert.equal(f.check({reuse:false}),5);
 assert.equal(f.check(),5);assert.equal(f.runs,3);
});
test('inputs changed during execution and corrupt receipts trigger fresh execution',t=>{
 const f=fixture(t);let version=0;
 f.check({key:()=>String(version++ )});f.check();assert.equal(f.runs,2);
 writeFileSync(join(f.directory,'success.json'),'invalid');f.check();assert.equal(f.runs,3);
});
test('CI, filtered runs, overrides and unsupported hosts bypass caching',()=>{
 assert.equal(cacheAllowed([],{},'linux'),true);
 for(const env of [{CI:'true'},{QREVY_BROWSER_CACHE:'off'},{QREVY_QA_FONT:'/font'},
  {QREVY_WEBKIT_EXECUTABLE:'/browser'},{LD_PRELOAD:'/library'},{LD_LIBRARY_PATH:'/libraries'},{NODE_OPTIONS:'--inspect'}])
  assert.equal(cacheAllowed([],env,'linux'),false);
 for(const arg of ['--list','--project=desktop-chromium','workflow.spec.js','--workers=1'])assert.equal(cacheAllowed([arg],{},'linux'),false);
 assert.equal(cacheAllowed([],{},'darwin'),false);
});
test('input bytes, file additions/deletions and runtime context invalidate fingerprints',t=>{
 const f=fixture(t),input=join(f.directory,'inputs');mkdirSync(input);
 const file=join(input,'fixture');writeFileSync(file,'first');const initial=fingerprint([input],{runtime:'one'});
 assert.equal(fingerprint([input],{runtime:'one'}),initial);
 writeFileSync(file,'other');assert.notEqual(fingerprint([input],{runtime:'one'}),initial);
 writeFileSync(file,'first');writeFileSync(join(input,'added'),'new');assert.notEqual(fingerprint([input],{runtime:'one'}),initial);
 rmSync(join(input,'added'));assert.equal(fingerprint([input],{runtime:'one'}),initial);
 assert.notEqual(fingerprint([input],{runtime:'two'}),initial);
 rmSync(file);assert.notEqual(fingerprint([input],{runtime:'one'}),initial);
});
test('only variables that can affect browser checks enter the fingerprinted environment',()=>{
 const base={PATH:'/usr/bin',HOME:'/home/user',LANG:'C.UTF-8'};
 const first=fingerprintEnvironment({...base,TERM:'xterm',PWD:'/one',SHLVL:'1',WSL_INTEROP:'/run/WSL/1_interop',
  CLAUDECODE:'1',CLAUDE_CODE_SESSION_ID:'one',CLAUDE_PID:'100',AI_AGENT:'agent-1',CODEX_SESSION_ID:'one',
  API_TIMEOUT_MS:'900000',QREVY_BROWSER_CACHE:'resume',QREVY_LOCK_TOKEN:'0123'});
 assert.deepEqual(first,fingerprintEnvironment(base));
 assert.deepEqual(fingerprintEnvironment({...base,TERM:'dumb',PWD:'/two',WSL_INTEROP:'/run/WSL/2_interop',
  CLAUDE_CODE_SESSION_ID:'two',CLAUDE_PID:'200',AI_AGENT:'agent-2',API_TIMEOUT_MS:'1'}),first);
 for(const changed of [{PATH:'/opt/bin'},{HOME:'/home/other'},{LANG:'ja_JP.UTF-8'},{LC_ALL:'C'},{TZ:'Asia/Tokyo'},
  {QREVY_TEST_TIMEOUT_MS:'60000'},{PLAYWRIGHT_BROWSERS_PATH:'/browsers'},{NODE_EXTRA_CA_CERTS:'/ca.pem'},
  {npm_config_registry:'https://registry.invalid/'},{FONTCONFIG_FILE:'/fonts.conf'},{LIBGL_ALWAYS_SOFTWARE:'1'},{JSC_useJIT:'false'},
  {XDG_DATA_DIRS:'/usr/share'},{http_proxy:'http://proxy.invalid'},{NO_PROXY:'localhost'}])
  assert.notDeepEqual(fingerprintEnvironment({...base,...changed}),first,JSON.stringify(changed));
});

import {units,passedUnits} from '../scripts/browser-units.mjs';
import {browserTimeouts} from '../scripts/browser-timeouts.mjs';
function unitReport(status='passed',annotations=[]) {
 return {...report,suites:[{specs:[{id:'one',file:'one.spec.js',tests:[{projectName:'iphone-webkit',
  expectedStatus:'passed',status:status==='passed'?'expected':'skipped',annotations,
  results:[{status,retry:0,errors:[]}]}]}]}]};
}
test('units require complete results and explicitly reasoned skips',()=>{
 const good=unitReport(),manifest=units(good);
 assert.equal(passedUnits(manifest,good).length,1);
 assert.equal(passedUnits(manifest,unitReport('skipped')).length,0);
 assert.equal(passedUnits(manifest,unitReport('skipped',[{type:'skip',description:'Unsupported capability'}])).length,1);
 for(const status of ['failed','timedOut','interrupted'])assert.equal(passedUnits(manifest,unitReport(status)).length,0);
 assert.equal(passedUnits(manifest,{...good,errors:[{}]}).length,0);
 const missing=unitReport();missing.suites[0].specs[0].tests[0].results=[];
 assert.equal(passedUnits(manifest,missing).length,0);
 const duplicate=unitReport();duplicate.suites[0].specs.push(duplicate.suites[0].specs[0]);
 assert.equal(passedUnits(manifest,duplicate).length,0);
});
test('resume reuses completed units but retains failures until a fresh run',t=>{
 const f=fixture(t),good=unitReport(),manifest=units(good);
 f.result={status:1,report:{...good,stats:{...good.stats,unexpected:1}}};
 assert.equal(f.check({discover:()=>manifest}),1);
 assert.equal(f.check({discover:()=>manifest,resume:true}),1);
 assert.equal(f.runs,1);
 f.result={status:0,report:good};
 assert.equal(f.check({discover:()=>manifest,reuse:false}),0);
 assert.equal(f.runs,2);
});
test('input changes and expiry prevent partial reuse',t=>{
 const f=fixture(t),good=unitReport(),manifest=units(good);
 f.result={status:1,report:{...good,stats:{...good.stats,unexpected:1}}};f.check({discover:()=>manifest});
 f.key='changed';f.check({discover:()=>manifest,resume:true});assert.equal(f.runs,2);
 f.clock=1000000+24*60*60*1000;f.check({discover:()=>manifest,resume:true});assert.equal(f.runs,3);
});
test('timeout phases are independently configurable without shrinking defaults',()=>{
 assert.deepEqual(browserTimeouts({}),{test:120000,navigation:120000,action:20000,expect:20000,server:30000});
 assert.equal(browserTimeouts({QREVY_TEST_TIMEOUT_MS:'240000'}).test,240000);
 for(const value of ['0','-1','NaN','1.5',''])assert.throws(()=>browserTimeouts({QREVY_TEST_TIMEOUT_MS:value}));
});

import TimingReporter from '../scripts/browser-timing-reporter.mjs';
test('timing separates navigation, assertions and actions using Playwright step titles',()=>{
 const reporter=new TimingReporter(),test={parent:{project:()=>({name:'webkit'})}};
 for(const step of [{category:'pw:api',title:'Navigate to "/"',duration:300},
  {category:'expect',title:'Expect toBeVisible',duration:20},
  {category:'pw:api',title:'Click',duration:10}])reporter.onStepEnd(test,{},step);
 assert.deepEqual(reporter.samples.map(sample=>sample.category),['navigation','expectation','action']);
});

test('an interrupted fresh attempt invalidates previous partial progress',t=>{
 const f=fixture(t),good=unitReport(),manifest=units(good);
 f.result={status:1,report:{...good,stats:{...good.stats,unexpected:1}}};f.check({discover:()=>manifest});
 assert.throws(()=>f.check({reuse:false,discover:()=>{throw new Error('interrupted');}}));
 f.check({discover:()=>manifest,resume:true});assert.equal(f.runs,2);
});

test('an unexplained process failure does not certify any completed units',t=>{
 const f=fixture(t),good=unitReport(),manifest=units(good);
 f.result={status:1,report:good};f.check({discover:()=>manifest});
 f.check({discover:()=>manifest,resume:true});assert.equal(f.runs,2);
});
test('WSL host inputs cover package state and WSL components but not the boot identity',()=>{
 const wsl=new Set(['/var/lib/dpkg/status','/etc/os-release','/etc/ld.so.cache','/home/user/.fonts',
  '/usr/lib/wsl/lib','/mnt/wslg/versions.txt','/proc/sys/kernel/random/boot_id']);
 for(const kernel of ['6.18.58.1-microsoft-standard-WSL2','4.4.0-19041-Microsoft'])
  assert.deepEqual(hostInputs('/home/user',path=>wsl.has(path),kernel),['/var/lib/dpkg/status','/etc/os-release',
   '/etc/ld.so.cache','/home/user/.fonts','/usr/lib/wsl/lib','/mnt/wslg/versions.txt']);
 assert.deepEqual(hostInputs('/home/user',path=>path!=='/usr/lib/wsl/lib' && path!=='/mnt/wslg/versions.txt' && wsl.has(path),
  '6.18.58.1-microsoft-standard-WSL2'),['/var/lib/dpkg/status','/etc/os-release','/etc/ld.so.cache','/home/user/.fonts']);
 assert.equal(hostInputs('/home/user',path=>path!=='/var/lib/dpkg/status' && wsl.has(path),'6.18.58.1-microsoft-standard-WSL2'),null);
});
test('ordinary Linux host inputs require the boot identity',()=>{
 const linux=new Set(['/proc/sys/kernel/random/boot_id','/var/lib/dpkg/status','/etc/os-release','/etc/fonts']);
 assert.deepEqual(hostInputs('/home/user',path=>linux.has(path),'6.12.0-1-amd64'),
  ['/proc/sys/kernel/random/boot_id','/var/lib/dpkg/status','/etc/os-release','/etc/fonts']);
 assert.equal(hostInputs('/home/user',path=>path!=='/proc/sys/kernel/random/boot_id' && linux.has(path),'6.12.0-1-amd64'),null);
});
test('WSL driver updates change the driver names while other hosts report none',()=>{
 assert.deepEqual(wslDriverNames(()=>['gpu.inf_amd64_2','audio.inf_amd64_1']),['audio.inf_amd64_1','gpu.inf_amd64_2']);
 assert.deepEqual(wslDriverNames(()=>{throw new Error('missing');}),[]);
});
