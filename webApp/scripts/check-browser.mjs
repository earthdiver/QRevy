// Reuse only complete local runs with identical browser inputs and host packages.
import {createHash} from 'node:crypto';
import {closeSync,existsSync,lstatSync,mkdirSync,openSync,readFileSync,readSync,readdirSync,readlinkSync,renameSync,rmSync,writeFileSync} from 'node:fs';
import {dirname,join,resolve} from 'node:path';
import {availableParallelism,release,version} from 'node:os';
import {spawnSync} from 'node:child_process';
import {fileURLToPath} from 'node:url';

import {units,passedUnits} from './browser-units.mjs';
import {maxProjectStallRetries,maxStallRetries,withStallRetries} from './browser-stalls.mjs';

const ttl=24*60*60*1000;
export function fingerprint(paths,context) {
 const hash=createHash('sha256');
 const buffer=Buffer.alloc(1024*1024);
 const field=value=>hash.update(JSON.stringify(value)+'\n');
 function visit(path,ancestors=new Set()) {
  const stat=lstatSync(path);field([path,stat.mode]);
  if(stat.isSymbolicLink()) {
   if(ancestors.has(path))throw new Error('Cyclic input symlink');
   field(readlinkSync(path));visit(resolve(dirname(path),readlinkSync(path)),new Set([...ancestors,path]));
  } else if(stat.isDirectory()) {
   for(const name of readdirSync(path).sort())visit(join(path,name),ancestors);
  } else if(stat.isFile()) {
   field(stat.size);const fd=openSync(path,'r');
   try {let length;while((length=readSync(fd,buffer,0,buffer.length,null)))hash.update(buffer.subarray(0,length));}
   finally {closeSync(fd);}
  } else throw new Error('Unsupported input file');
 }
 field(context);for(const path of paths)visit(path);return hash.digest('hex');
}

// Fingerprint only variables that can change how the browser checks run: QRevy test settings,
// Playwright/Node/npm configuration, tool and browser lookup, locale and time zone, fonts, native
// libraries, graphics, browser engines and proxies. Terminal, shell and agent session variables
// describe the caller, so a run started from another shell or agent session remains reusable.
const environmentNames=new Set(['PATH','HOME','TMPDIR','TZ','LANG','LANGUAGE','DEBUG',
 'XDG_CACHE_HOME','XDG_CONFIG_HOME','XDG_DATA_HOME','XDG_DATA_DIRS']);
const environmentPrefixes=['QREVY_','PLAYWRIGHT_','PW_','NODE_','npm_config_','NPM_CONFIG_','LC_','LD_','FONTCONFIG_',
 'LIBGL_','MESA_','GALLIUM_','GTK_','GDK_','MOZ_','WEBKIT_','JSC_','CHROME_'];
const callerOnly=new Set(['QREVY_BROWSER_CACHE','QREVY_LOCK_TOKEN']);
export function fingerprintEnvironment(env) {
 return Object.entries(env).filter(([key])=>!callerOnly.has(key) && (environmentNames.has(key) ||
  environmentPrefixes.some(prefix=>key.startsWith(prefix)) || /^(http|https|all|no)_proxy$/i.test(key)))
  .sort(([a],[b])=>a.localeCompare(b));
}

export function cacheAllowed(args,env,platform=process.platform) {
 return platform==='linux' && args.length===0 && !env.CI && env.QREVY_BROWSER_CACHE!=='off' &&
  !['QREVY_QA_FONT','QREVY_WEBKIT_EXECUTABLE','LD_PRELOAD','LD_LIBRARY_PATH','NODE_OPTIONS'].some(key=>env[key]);
}

/** CI runs one whole Playwright project per job. Any other argument selects or changes tests. */
export function isProjectRun(args) {return args.length===1 && /^--project=[\w-]+$/.test(args[0]);}

// Package-manager state covers installed native libraries and fonts. Elsewhere on Linux, the boot
// identity conservatively covers drivers and modules installed outside it. WSL injects GPU libraries
// and WSLg components that are hashed directly, so a WSL reboot alone keeps reuse. WSL kernels name
// Microsoft in their release; others count as ordinary Linux. Returns null on unsupported hosts.
export function hostInputs(home,exists=existsSync,kernel=release()) {
 const required=['/var/lib/dpkg/status','/etc/os-release'];
 if(!/microsoft/i.test(kernel))required.unshift('/proc/sys/kernel/random/boot_id');
 if(!required.every(path=>exists(path)))return null;
 return [...required,...['/etc/ld.so.cache','/etc/fonts','/usr/share/fonts','/usr/local/share/fonts',
  join(home,'.fonts'),join(home,'.local/share/fonts'),join(home,'.config/fontconfig'),
  '/usr/lib/wsl/lib','/mnt/wslg/versions.txt'].filter(path=>exists(path))];
}

// The WSL driver store is too large to hash; its versioned directory names identify driver updates.
export function wslDriverNames(read=readdirSync) {
 try {return read('/usr/lib/wsl/drivers').sort();} catch {return [];}
}

export function successfulReport(report) {
 const stats=report?.stats;
 return stats?.expected>0 && stats.unexpected===0 && stats.flaky===0 &&
  report.errors?.length===0 && report.config?.projects?.length===5;
}

// Production callers hold the OS lock across discovery, execution and publication.
export function validate({directory,key,run,discover,reuse=true,resume=false,now=Date.now,log=console.log}) {
 mkdirSync(directory,{recursive:true});
 const receipt=join(directory,'success.json'),progress=join(directory,'progress.json');
 const before=key();
 let previous;try {previous=JSON.parse(readFileSync(receipt,'utf8'));} catch {}
 const age=now()-previous?.completed;
 if(reuse && previous?.key===before && age>=0 && age<ttl && successfulReport(previous.report)) {
  log(`Browser checks reused: ${previous.report.stats.expected} passed, ${previous.report.stats.skipped} skipped.`);
  return 0;
 }
 log(!reuse?'Browser cache: fresh execution requested.':!previous?'Browser cache: no complete receipt.':
  previous.key!==before?'Browser cache: inputs or environment changed.':'Browser cache: receipt expired.');
 rmSync(receipt,{force:true});
 let saved;try {saved=JSON.parse(readFileSync(progress,'utf8'));} catch {}
 const valid=resume && saved?.key===before && now()-saved.started>=0 && now()-saved.started<ttl;
 const campaign=valid?saved:{key:before,started:now(),passed:[],failed:false};
 // Invalidate prior progress before discovery or execution can be interrupted.
 if(!valid){writeFileSync(progress+'.tmp',JSON.stringify(campaign));renameSync(progress+'.tmp',progress);}
 const manifest=discover?.();
 if(discover && (!manifest || manifest.size===0))throw new Error('Browser test discovery failed or returned no tests');
 const skipped=manifest?[...manifest.keys()].filter(name=>campaign.passed.includes(name)):[];
 log(`Browser units reused: ${skipped.length}/${manifest?.size??0}.`);
 const result=manifest && skipped.length===manifest.size?{status:0}:run(skipped);
 const stable=before===key();
 if(manifest && stable) {
  const explainedExit=result.status===0 || (result.status===1 &&
   (result.report?.stats?.unexpected>0 || result.report?.stats?.flaky>0));
  campaign.passed=[...new Set([...skipped,...(explainedExit?passedUnits(manifest,result.report):[])])];
  campaign.failed ||= result.status!==0 || (result.report && (result.report.errors?.length!==0 || result.report.stats?.unexpected>0 || result.report.stats?.flaky>0));
  writeFileSync(progress+'.tmp',JSON.stringify(campaign));renameSync(progress+'.tmp',progress);
  if(campaign.failed)log('Browser failure history retained. Resume is diagnostic; a fresh complete run is required to pass.');
 }
 // A resumed campaign with failures never produces a whole-run success receipt.
 const complete=manifest?campaign.passed.length===manifest.size:successfulReport(result.report);
 if(result.status===0 && complete && stable && !campaign.failed && successfulReport(result.report) && skipped.length===0) {
  writeFileSync(receipt+'.tmp',JSON.stringify({key:before,completed:now(),stallRetries:result.report.stallRetries??[],report:{stats:result.report.stats,
   errors:[],config:{projects:result.report.config.projects.map(({name})=>({name}))}}}));
  renameSync(receipt+'.tmp',receipt);
 }
 return result.status || (campaign.failed || !complete || !stable?1:0);
}

function main() {
 const root=resolve(dirname(fileURLToPath(import.meta.url)),'..');
 const directory=join(root,'../build/browser-validation');
 const args=process.argv.slice(2),env=process.env;
 // Receipts, progress and reports are written only under this checkout's lock.
 const lock=join(root,'../scripts/browser-validation-lock.py');
 if(spawnSync('python3',[lock,'--held'],{stdio:'inherit'}).status!==0)
  return spawnSync('python3',[lock,process.execPath,fileURLToPath(import.meta.url),...args],{stdio:'inherit'}).status??1;
 const stdio='inherit';
 const run=(reportFile,extra=[])=>{
  if(reportFile)rmSync(reportFile,{force:true});
  const child=spawnSync('npm',['run','test:browser','--',...args,...extra,...(reportFile?['--reporter=line,json,./scripts/browser-timing-reporter.mjs','--forbid-only']:[])],{
   cwd:root,stdio,env:reportFile?{...env,PLAYWRIGHT_JSON_OUTPUT_FILE:reportFile}:env});
  let report;try {if(reportFile)report=JSON.parse(readFileSync(reportFile,'utf8'));} catch {}
  return {status:child.status??1,report};
 };
 // Complete runs and whole projects retry WebKit navigation stalls individually; other filtered runs
 // report failures as they are.
 const project=isProjectRun(args),whole=args.length===0 || project;
 const retrying=result=>whole?withStallRetries(result,stall=>run(join(directory,`retry-${process.pid}.json`),
  [...(project?[]:[`--project=${stall.project}`]),`${stall.path}:${stall.line}`]),console.log,
  project?maxProjectStallRetries:maxStallRetries):result;
 const fresh=()=>whole?retrying(run(join(directory,`report-${process.pid}.json`))).status:run().status;
 mkdirSync(directory,{recursive:true});
 if(!cacheAllowed(args,env)) {
  if(args.length===0)rmSync(join(directory,'success.json'),{force:true});
  return fresh();
 }
 // Unsupported hosts and custom executable/font/library overrides always run fresh.
 const host=hostInputs(env.HOME);
 if(!host)return fresh();
 const browsers=resolve(env.PLAYWRIGHT_BROWSERS_PATH || join(env.XDG_CACHE_HOME || join(env.HOME,'.cache'),'ms-playwright'));
 const paths=['dist','tests','scripts','playwright.config.js','package.json','package-lock.json','node_modules']
  .map(path=>join(root,path));
 paths.push(join(root,'../scripts/check-web.sh'),join(root,'../scripts/browser-validation-lock.py'),process.execPath,...host);
 // Include every installed engine, including Chromium's separate headless shell.
 // Exclude Playwright installation bookkeeping, which npm ci refreshes.
 try {for(const name of readdirSync(browsers).sort())if(!name.startsWith('.'))paths.push(join(browsers,name));}
 catch {return fresh();}
 const context={node:process.version,platform:process.platform,arch:process.arch,kernel:release(),kernelBuild:version(),
  cpus:availableParallelism(),wslDrivers:wslDriverNames(),
  env:fingerprintEnvironment(env)};
 // Resolve fingerprint errors before running: never retry a failed test silently.
 let initial;try {initial=fingerprint(paths,context);} catch(error) {
  console.log(`Browser cache unavailable: ${error.message}`);return fresh();
 }
 let first=true;
 return validate({directory,reuse:env.QREVY_BROWSER_CACHE!=='refresh',resume:env.QREVY_BROWSER_CACHE==='resume',
  discover:()=>{const result=run(join(directory,`manifest-${process.pid}.json`),['--list']);return result.status===0?units(result.report):null;},key:()=>{if(first){first=false;return initial;}return fingerprint(paths,context);},
  run:skipped=>{
   const list=join(directory,`skip-${process.pid}.txt`);writeFileSync(list,skipped.join('\n'));
   return retrying(run(join(directory,`report-${process.pid}.json`),skipped.length?['--test-list-invert',list]:[]));
  }});
}

if(process.argv[1] && resolve(process.argv[1])===fileURLToPath(import.meta.url)) {
 try {process.exitCode=main();} catch(error) {console.error(error);process.exitCode=1;}
}
