import {changeRecoverySetting,clickWorkspaceAction,continueAfterOrdinaryReading,openAppMenu,runRecovery,selectFinderRole,setAutomaticRepair} from './input-helpers.js';
import {test,expect} from '@playwright/test';
import {readFile} from 'node:fs/promises';

async function ready(page){await page.goto('/');await expect(page.locator('#textImport')).toBeEnabled();}
async function savedWork(page){
  await page.evaluate(()=>navigator.canShare=()=>false);
  const event=page.waitForEvent('download');await clickWorkspaceAction(page,'#exportSession');
  const bytes=await readFile(await(await event).path());
  return {bytes,session:JSON.parse(JSON.parse(bytes.toString()).payload)};
}
async function chooseDetailed(page){
  await expect(page.locator('#automaticDialog')).toBeVisible({timeout:60000});
  await page.locator('#automaticDetailed').click();
  await expect(page.locator('#automaticDialog')).not.toBeVisible();
  await expect(page.locator('#recover')).toBeEnabled();
}

test('quick automatic repair starts enabled and its preference persists for later imports',async({page})=>{
  await ready(page);
  await expect(page.locator('#automaticRepair')).toBeChecked();
  await setAutomaticRepair(page,false);

  await page.reload();await expect(page.locator('#textImport')).toBeEnabled();
  await expect(page.locator('#automaticRepair')).not.toBeChecked();

  await page.locator('#textFile').setInputFiles('tests/fixtures/priority-before.txt');
  await expect(page.locator('#recover')).toBeEnabled();
  await expect(page.locator('#automaticDialog')).not.toBeVisible();
  await page.locator('#inputChoices > summary').click();
  await setAutomaticRepair(page,true);

  await page.reload();await expect(page.locator('#textImport')).toBeEnabled();
  await expect(page.locator('#automaticRepair')).toBeChecked();
});

test('image LM preference starts enabled and survives saving and reopening the workspace',async({page})=>{
  await page.addInitScript(()=>localStorage.setItem('qrevy-automatic-repair','false'));
  await ready(page);await page.locator('#imageFile').setInputFiles('tests/fixtures/clean.png');
  await page.locator('#cropApply').click();await continueAfterOrdinaryReading(page);await expect(page.locator('#recover')).toBeEnabled();
  const initial=await savedWork(page);expect(initial.session.history[initial.session.cursor].settings.lmEnabled).toBe(true);
  expect(initial.session.history[initial.session.cursor].settings.uniformUnknown).toBe(false);
  await page.locator('#imageSettings > summary').click();await page.locator('.image-adjustment-body > details > summary').click();
  await expect(page.locator('#refine')).toBeChecked();await page.locator('#refine').uncheck();
  await expect(page.locator('#recover')).toBeEnabled();const disabled=await savedWork(page);
  await page.locator('#sessionFile').setInputFiles({name:'lm-choice.qrpwa',mimeType:'application/json',buffer:disabled.bytes});
  await expect(page.locator('#recover')).toBeEnabled();await expect(page.locator('#refine')).not.toBeChecked();
  const restored=await savedWork(page);expect(restored.session.history[restored.session.cursor].settings.lmEnabled).toBe(false);
});

test('automatic text repair retains execution conditions across detailed edits and workspace reload',async({page})=>{
  await ready(page);await page.locator('#textFile').setInputFiles('tests/fixtures/priority-before.txt');
  await chooseDetailed(page);
  const original=await savedWork(page),auto=original.session.history.filter(h=>h.automatic).at(-1);
  expect(auto).toBeDefined();
  expect(original.session.history[original.session.cursor].settings.uniformUnknown).toBe(false);
  await page.locator('[data-tab="input"]').click();await changeRecoverySetting(page,'#known','selectOption','2');
  await changeRecoverySetting(page,'#utf8','check');
  const edited=await savedWork(page),retained=edited.session.history.filter(h=>h.automatic).at(-1);
  expect(retained.automatic).toEqual(auto.automatic);
  await page.locator('#sessionFile').setInputFiles({name:'automatic-history.qrpwa',mimeType:'application/json',buffer:edited.bytes});
  await expect(page.locator('#recover')).toBeEnabled();
  const reopened=await savedWork(page);expect(reopened.session.history.filter(h=>h.automatic).at(-1).automatic).toEqual(auto.automatic);
});

test('automatic TXT import accepts more than fourteen priority marks but detailed repair keeps its own limit',async({page})=>{
  // A real clean QR with format observations erased and fifteen data marks.
  // This prevents ordinary decoding while preserving a valid recoverable target.
  const {execute}=await import('../../web/engine/js/engine.js');
  const clean=JSON.parse(execute({action:'demo',text:'TXT AUTO 42',damage:false}));
  const n=clean.text.split('\n').length,rows=clean.text.split('\n').map(row=>[...row]);
  const allowed=JSON.parse(execute({action:'regions',matrix:clean,settings:{version:(n-17)/4}})).allowed;
  for(let i=0;i<n;i++){rows[8][i]='?';rows[i][8]='?';}
  for(const index of allowed.filter(i=>i%n!==8&&Math.floor(i/n)!==8).slice(-15))rows[Math.floor(index/n)][index%n]='*';
  const input={name:'automatic-priority.txt',mimeType:'text/plain',buffer:Buffer.from(rows.map(row=>row.join('')).join('\n'))};
  await ready(page);await page.locator('#textFile').setInputFiles(input);await chooseDetailed(page);
  await page.locator('[data-tab="edit"]').click();await expect(page.locator('#priorityCount')).toContainText('15 / 4');
  await runRecovery(page);await expect(page.locator('#toast')).toContainText(/上限4|limit 4/i);
  const retained=await savedWork(page);expect(retained.session.history[retained.session.cursor].matrix.text.match(/\*/g)).toHaveLength(15);
  await page.locator('[data-tab="input"]').click();await setAutomaticRepair(page,false);
  await page.locator('#textFile').setInputFiles(input);await expect(page.locator('#toast')).toContainText('14');
  await expect(page.locator('#automaticDialog')).not.toBeVisible();
});

async function observeRequests(page){
  await page.addInitScript(()=>{
    window.recoveryRequests=[];
    const OriginalWorker=window.Worker;
    window.Worker=class extends OriginalWorker{
      postMessage(data,...rest){const r=data.request;if(r)window.recoveryRequests.push({action:r.action,settings:structuredClone(r.settings),matrix:structuredClone(r.matrix),automaticScanAssumption:r.automaticScanAssumption,automaticScanListExtension:r.automaticScanListExtension,timeLimitMillis:r.timeLimitMillis,unlimited:r.unlimited,outlinesFirst:r.outlinesFirst});return super.postMessage(data,...rest);}
    };
  });
}
async function controlledAutomatic(page,{failureReason=null,assumption='UTF8',extension=2,holdUntilStopped=false,correctedRetryTimedOut=false}={}){
  // Preserve real engine candidates; control completion to exercise otherwise
  // machine-speed-dependent timeout and retained-candidate UI paths.
  await page.route('**/worker.js',route=>route.fulfill({contentType:'text/javascript',headers:{'Cross-Origin-Embedder-Policy':'require-corp'},body:`
    import {execute} from './engine/js/engine.js';
    self.onmessage=async({data})=>{
      const r=data.request,quick=r.action==='quickRecover';
      if(quick&&${holdUntilStopped})while(!r.stop||Atomics.load(r.stop,0)===0)await new Promise(resolve=>setTimeout(resolve,10));
      const result=JSON.parse(execute(quick?{...r,action:'recover',settings:{...r.settings,list:0}}:r));
      if(quick){
        const n=r.matrix.text.split('\\n').length,last=35.5+(n-1)*8,quad=[35.5,35.5,last,35.5,last,last,35.5,last],settings={...r.settings,quad,assigned:true};
        result.candidates=result.candidates.map(c=>({...c,input:r.matrix,settings,quad,automaticScanAssumption:${JSON.stringify(assumption)},automaticScanListExtension:${extension},samplingInverted:false}));
        result.input=r.matrix;result.settings=settings;
        result.automatic={selectedIndex:${failureReason?'(-1)':'0'},failureReason:${JSON.stringify(failureReason)},report:'controlled automatic trial',timeLimitsEnabled:!r.unlimited,correctedRetryTimedOut:${correctedRetryTimedOut},nextRetry:r.unlimited?null:(${JSON.stringify(failureReason)}==='TIME_LIMIT'||${correctedRetryTimedOut})?(r.retry?'UNLIMITED':'EXTENDED'):null};
      }
      self.postMessage({id:data.id,result});
    };self.postMessage({ready:true});`}));
}
async function automaticSample(page){
  const {execute}=await import('../../web/engine/js/engine.js');
  const matrix=JSON.parse(execute({action:'demo',text:'Automatic history 0702933',damage:true}));
  await page.locator('#textFile').setInputFiles({name:'auto-sample.txt',mimeType:'text/plain',buffer:Buffer.from(matrix.text)});
  await expect(page.locator('#automaticDialog')).toBeVisible({timeout:60000});
}

test.describe(() => {
 // Request-routing fixtures must bypass the offline cache.
 test.use({serviceWorkers:'block'});
test('automatic timeout retries use the same input at twenty seconds then unlimited and keep candidates',async({page})=>{
  await observeRequests(page);await controlledAutomatic(page,{failureReason:'TIME_LIMIT'});await ready(page);await automaticSample(page);
  await expect(page.locator('#automaticRetry')).toContainText('20');
  await page.locator('#automaticRetry').click();await expect(page.locator('#automaticDialog')).toBeVisible();
  await expect(page.locator('#automaticRetry')).toContainText(/時間制限なし|without time limits/);
  await page.locator('#automaticRetry').click();await expect(page.locator('#automaticDialog')).toBeVisible();
  await expect(page.locator('#automaticRetry')).toBeHidden();await chooseDetailed(page);
  const requests=await page.evaluate(()=>window.recoveryRequests.filter(r=>r.action==='quickRecover'));
  expect(requests).toHaveLength(3);expect(requests[0].timeLimitMillis).toBeUndefined();
  expect(requests[1].timeLimitMillis).toBe(20000);expect(requests[2].unlimited).toBe(true);
  expect(requests[1].matrix).toEqual(requests[0].matrix);expect(requests[2].matrix).toEqual(requests[0].matrix);
  expect({...requests[1].settings,quad:null}).toEqual(requests[0].settings);expect(requests[1].settings.quad).not.toBeNull();expect(requests[2].settings).toEqual(requests[1].settings);
  await page.locator('[data-tab="results"]').click();await expect(page.locator('#payload')).toHaveValue('Automatic history 0702933');
  await expect(page.locator('#automaticStatus')).toContainText(/制限時間|time limit/);
});
});

test.describe(() => {
 // Request-routing fixtures must bypass the offline cache.
 test.use({serviceWorkers:'block'});
test('a timed-out corrected retry is followed by both retries',async({page})=>{
  await observeRequests(page);await controlledAutomatic(page,{failureReason:'UNRESOLVED',correctedRetryTimedOut:true});await ready(page);await automaticSample(page);
  await expect(page.locator('#automaticMessage')).toContainText(/補正または縮小した画像|adjusted or reduced image/);
  await expect(page.locator('#automaticRetry')).toContainText('20');
  await page.locator('#automaticRetry').click();await expect(page.locator('#automaticDialog')).toBeVisible();
  // The retry without time limits repeats the correction, so its timeout alone merits that retry.
  await expect(page.locator('#automaticRetry')).toContainText(/時間制限なし|without time limits/);
  await page.locator('#automaticRetry').click();await expect(page.locator('#automaticRetry')).toBeHidden();
  const requests=await page.evaluate(()=>window.recoveryRequests.filter(r=>r.action==='quickRecover'));
  expect(requests).toHaveLength(3);expect(requests[1].timeLimitMillis).toBe(20000);expect(requests[2].unlimited).toBe(true);
});
});

test.describe(() => {
 // Request-routing fixtures must bypass the offline cache.
 test.use({serviceWorkers:'block'});
test('automatic QRR history retains the selected execution assumptions',async({page},info)=>{
  await observeRequests(page);await controlledAutomatic(page,{assumption:'UTF8_SINGLE_SEGMENT',extension:2});await ready(page);await automaticSample(page);await chooseDetailed(page);
  await page.locator('[data-tab="results"]').click();
  await page.locator('#languageButton').click();await expect(page.locator('#automaticStatus')).toContainText('UTF-8 and a single segment');
  await page.screenshot({path:info.outputPath('automatic-result-conditions-en.png'),fullPage:true});
  await page.locator('#languageButton').click();await expect(page.locator('#automaticStatus')).toContainText('UTF-8と単一セグメント');
  await page.screenshot({path:info.outputPath('automatic-result-conditions.png'),fullPage:true});
  const before=await savedWork(page),expected=before.session.history[before.session.cursor].settings;
  await page.locator('[data-tab="edit"]').click();await page.evaluate(()=>navigator.canShare=()=>false);
  const download=page.waitForEvent('download');await clickWorkspaceAction(page,'#exportQrr');const bytes=await readFile(await(await download).path());
  await page.evaluate(()=>window.recoveryRequests=[]);
  await page.locator('#sessionFile').setInputFiles({name:'automatic.qrr',mimeType:'application/octet-stream',buffer:bytes});
  await expect(page.locator('#payload')).toHaveValue('Automatic history 0702933',{timeout:60000});
  await expect.poll(()=>page.evaluate(()=>window.recoveryRequests.filter(r=>r.action==='recover'||r.action==='recoverImage').length)).toBe(1);
  await expect(page.locator('#recover')).toBeEnabled();
  const requests=await page.evaluate(()=>window.recoveryRequests.filter(r=>r.action==='recover'||r.action==='recoverImage'));
  expect(requests).toHaveLength(1);expect(requests[0].action).toBe('recover');
  expect(requests[0].automaticScanAssumption).toBe('UTF8_SINGLE_SEGMENT');expect(requests[0].automaticScanListExtension).toBe(2);
  await page.locator('[data-tab="input"]').click();await expect(page.locator('#known')).toHaveValue(String(expected.known));expect(await page.locator('#utf8').isChecked()).toBe(expected.utf8);expect(await page.locator('#single').isChecked()).toBe(expected.single);
});
});

test('assigning a Finder again preserves the enabled LM preference',async({page})=>{
  await page.addInitScript(()=>localStorage.setItem('qrevy-automatic-repair','false'));
  await ready(page);await page.locator('#imageFile').setInputFiles('tests/fixtures/clean.png');await page.locator('#cropApply').click();await continueAfterOrdinaryReading(page);await expect(page.locator('#recover')).toBeEnabled();
  await expect(page.locator('#refine')).toBeChecked();await selectFinderRole(page,'0');
  const canvas=page.locator('#canvas'),box=await canvas.boundingBox();await canvas.click({position:{x:60/232*box.width,y:60/232*box.height}});
  await expect(page.locator('#recover')).toBeEnabled();await expect(page.locator('#refine')).toBeChecked();
  const saved=await savedWork(page);expect(saved.session.history[saved.session.cursor].settings.lmEnabled).toBe(true);
});

test.describe(() => {
 // Request-routing fixtures must bypass the offline cache.
 test.use({serviceWorkers:'block'});
test('Detailed analysis interrupts automatic processing and opens settings with the input retained',async({page})=>{
  await controlledAutomatic(page,{failureReason:'INTERRUPTED',holdUntilStopped:true});await ready(page);
  const {execute}=await import('../../web/engine/js/engine.js');const matrix=JSON.parse(execute({action:'demo',text:'Automatic history 0702933',damage:true}));
  await page.locator('#textFile').setInputFiles({name:'interrupt-auto.txt',mimeType:'text/plain',buffer:Buffer.from(matrix.text)});
  await expect(page.locator('#progress')).toBeVisible();await expect(page.locator('#cancel')).toHaveText(/詳細解析|Detailed analysis/);
  await page.locator('#cancel').click();await expect(page.locator('#progress')).not.toBeVisible();
  await expect(page.locator('body')).toHaveAttribute('data-active-tab','input');await expect(page.locator('#automaticDialog')).not.toBeVisible();await expect(page.locator('#recover')).toBeEnabled();
  const saved=await savedWork(page);expect(saved.session.history[saved.session.cursor].matrix.text).toBe(matrix.text);
});
});

test('image imports run automatic repair and retain the image and selected content for detailed analysis',async({page})=>{
  await ready(page);await page.locator('#imageFile').setInputFiles('tests/fixtures/ordinary-failure.png');await page.locator('#cropApply').click();
  await chooseDetailed(page);await expect(page.locator('#imageView')).toBeEnabled();
  const saved=await savedWork(page);expect(saved.session.image).toMatch(/^data:image\//);
  expect(saved.session.history.some(h=>h.automaticScanAssumption)).toBe(true);
  expect(saved.session.history[saved.session.cursor].settings.uniformUnknown).toBe(true);
  await page.locator('[data-tab="results"]').click();await expect(page.locator('#payload')).toHaveValue('QRevy repaired.');
  // The conditions are those of the automatic trial that produced the candidate, not the editor defaults.
  await expect(page.locator('#executedSettings')).not.toContainText(/Default settings|初期設定/);
  await expect(page.locator('#executedSettings')).toContainText(/uniform|連続領域/i);
});

test('a failed quick repair leaves detailed repair its own estimate, made once in the same history entry',async({page})=>{
  await observeRequests(page);await ready(page);
  // A checkerboard has no Finders, so quick repair fails while detailed repair can still open.
  const data=await page.evaluate(()=>{const c=document.createElement('canvas');c.width=c.height=232;const x=c.getContext('2d');x.fillStyle='white';x.fillRect(0,0,232,232);x.fillStyle='black';for(let j=0;j<21;j++)for(let i=0;i<21;i++)if((i+j)%2)x.fillRect(32+i*8,32+j*8,8,8);return c.toDataURL().split(',')[1];});
  await page.locator('#imageFile').setInputFiles({name:'checkerboard.png',mimeType:'image/png',buffer:Buffer.from(data,'base64')});
  await page.locator('#cropApply').click();await expect(page.locator('#automaticDialog')).toBeVisible({timeout:60000});
  const detects=()=>page.evaluate(()=>window.recoveryRequests.filter(r=>r.action==='detect').map(r=>r.outlinesFirst));
  expect(await detects()).toEqual([]);
  // The pending estimate survives closing the page before detailed repair opens.
  await page.reload();await openAppMenu(page);await page.locator('#sessionsButton').click();await page.locator('#sessionList .session-item button').first().click();
  await expect(page.locator('#sessionsDialog')).not.toBeVisible();await expect(page.locator('#progress')).toBeHidden();
  // On a slow device quick repair can run out of time before it tries a grid. Without an attempt to show,
  // the work reopens in the input editor, which estimates at once; otherwise the estimate still waits.
  const reopened=(await savedWork(page)).session.history.at(-1),attempted=reopened.automaticScanAssumption!=null;
  await expect(page.locator('body')).toHaveAttribute('data-active-tab',attempted?'results':'input');
  expect(reopened.automatic.gridPending).toBe(attempted);expect(await detects()).toEqual(attempted?[]:[true]);
  await page.locator('.steps [data-tab="input"]').click();
  await expect(page.locator('body')).toHaveAttribute('data-active-tab','input');
  await expect.poll(detects).toEqual([true]);
  const saved=await savedWork(page),entry=saved.session.history[saved.session.cursor];
  expect(saved.session.history).toHaveLength(1);expect(entry.automatic.gridPending).toBe(false);
  expect(entry.settings.assigned&&!entry.settings.initialGrid).toBe(false);
  for(const tab of ['edit','input'])await page.locator(`.steps [data-tab="${tab}"]`).click();
  expect(await detects()).toEqual([true]);
});

test('failed automatic image repair leaves uniform regions OFF and a saved ON choice is restored',async({page})=>{
  await ready(page);
  const data=await page.evaluate(()=>{const c=document.createElement('canvas');c.width=c.height=120;const x=c.getContext('2d');x.fillStyle='white';x.fillRect(0,0,120,120);return c.toDataURL().split(',')[1];});
  await page.locator('#imageFile').setInputFiles({name:'blank-synthetic.png',mimeType:'image/png',buffer:Buffer.from(data,'base64')});
  await page.locator('#cropApply').click();await expect(page.locator('#automaticDialog')).toBeVisible({timeout:60000});
  await page.locator('#automaticDetailed').click();await expect(page.locator('#automaticDialog')).not.toBeVisible();
  await expect(page.locator('#recover')).toBeDisabled();
  const failed=await savedWork(page);expect(failed.session.history[failed.session.cursor].settings.uniformUnknown).toBe(false);
  await page.locator('.steps [data-tab="input"]').click();await page.locator('#uniformUnknown').check();
  const enabled=await savedWork(page);expect(enabled.session.history[enabled.session.cursor].settings.uniformUnknown).toBe(true);
  await page.locator('.steps [data-tab="input"]').click();await page.locator('#uniformUnknown').uncheck();
  await page.locator('#sessionFile').setInputFiles({name:'uniform-choice.qrpwa',mimeType:'application/json',buffer:enabled.bytes});
  await expect(page.locator('#uniformUnknown')).toBeChecked();
  const restored=await savedWork(page);expect(restored.session.history[restored.session.cursor].settings.uniformUnknown).toBe(true);
});

for(const input of ['upright','turned','settings'])test(`quick repair of text advises only what fits the editor: ${input}`,async({page})=>{
  const {readFileSync}=await import('node:fs');
  const rows=readFileSync('tests/fixtures/priority-before.txt','utf8').trim().split(/\s+/);
  const erased=rows.map((row,y)=>[...row].map((c,x)=>x>8&&(x*7+y*5)%3<2?'?':c).join(''));
  const turned=erased.map((_,y)=>erased.map((_,x)=>erased[erased.length-1-x][y]).join(''));
  const text=input==='settings'?readFileSync('tests/fixtures/invalid-format.txt','utf8'):(input==='upright'?erased:turned).join('\n');
  await page.goto('/');await expect(page.locator('#textImport')).toBeEnabled();
  await page.locator('#textFile').setInputFiles({name:'quick.txt',mimeType:'text/plain',buffer:Buffer.from(text)});
  await expect(page.locator('#automaticDialog')).toBeVisible({timeout:60000});await page.locator('#automaticClose').click();
  await expect(page.locator('#resultCount')).toHaveText('0');
  const guide=page.locator('#nextResultGuide');
  if(input==='upright')await expect(guide).toContainText('セル (');
  // Quick repair turned this matrix before reading it, so its cells have other positions in the editor.
  else if(input==='turned')await expect(guide).toBeHidden();
  else await expect(guide).toContainText('ECC・マスク');
});

/** A bent version 4 symbol whose top-right Finder is covered. */
async function bentSymbol(page,text){
 const url=await page.evaluate(async text=>{
  const {execute}=await import('./engine/js/engine.js');
  const rows=JSON.parse(execute({action:'demo',damage:false,text})).text.split('\n');
  const n=rows.length,size=280,canvas=document.createElement('canvas');canvas.width=canvas.height=size;
  const cx=canvas.getContext('2d'),data=cx.createImageData(size,size),bend=x=>1.4*Math.sin(2*Math.PI*x/(n-1));
  for(let y=0;y<size;y++)for(let x=0;x<size;x++){
   let sum=0;
   for(let j=-1;j<=1;j++)for(let i=-1;i<=1;i++){
    const u=(x+i/3-44)/6,v=(y+j/3-44)/6,mx=Math.floor(u+.5),my=Math.floor(v-bend(u)+.5),inside=mx>=0&&my>=0&&mx<n&&my<n;
    sum+=inside&&mx>=n-8&&my<8?128:inside&&rows[my][mx]==='1'?20:235;
   }
   data.data.set([sum/9,sum/9,sum/9,255],4*(y*size+x));
  }
  cx.putImageData(data,0,0);return canvas.toDataURL('image/png');
 },text);
 return {name:'bent.png',mimeType:'image/png',buffer:Buffer.from(url.split(',')[1],'base64')};
}
for(const lm of [true,false])test(`detailed repair alone follows a bent symbol with a covered Finder, LM ${lm}`,async({page})=>{
 await page.addInitScript(()=>localStorage.setItem('qrevy-automatic-repair','false'));
 await page.goto('/');await expect(page.locator('#imageImport')).toBeEnabled();
 const text='Bent symbol with two Finders';
 await page.locator('#imageFile').setInputFiles(await bentSymbol(page,text));
 await expect(page.locator('#cropApply')).toBeEnabled();await page.locator('#cropAll').click();await page.locator('#cropApply').click();
 await expect(page.locator('#recover')).toBeEnabled();await expect(page.locator('#version')).toHaveValue('4');
 const toggle=async(id,value)=>{await page.locator('#'+id).evaluate((el,value)=>{if(el.checked===value)return;el.checked=value;el.dispatchEvent(new Event('change',{bubbles:true}));},value);await expect(page.locator('#recover')).toBeEnabled();};
 await toggle('refine',lm);await toggle('curved',true);
 await expect(page.locator('#curveChoice')).toBeVisible();await expect(page.locator('#curveStatus')).toContainText('1/');
 await page.locator('#recover').click();
 await expect(page.locator('#payload')).toHaveValue(text);
});
