import {test,expect} from '@playwright/test';

// Exercise timeouts independently of device speed, with real decoder output for candidate inspection.
test.use({serviceWorkers:'block'});
async function saved(page){return page.evaluate(async()=>{const {listSessions}=await import('./storage.js');const s=(await listSessions())[0];return s.history[s.cursor];});}
async function setup(page,candidateCount,missingGrid=false){
 await page.addInitScript(()=>{
  window.quickRequests=[];
  const Original=window.Worker;
  window.Worker=class extends Original {postMessage(data,...rest){if(data.request?.action==='quickRecoverImage')window.quickRequests.push(structuredClone(data.request.settings));return super.postMessage(data,...rest);}};
 });
 await page.route('**/worker.js',route=>route.fulfill({contentType:'text/javascript',headers:{'Cross-Origin-Embedder-Policy':'require-corp'},body:`
 import {execute} from './engine/js/engine.js';
 const run=r=>JSON.parse(execute(r));let quickCount=0;
 self.onmessage=({data})=>{
  const r=data.request;
  if(r.action!=='quickRecoverImage'){self.postMessage({id:data.id,result:run(r)});return;}
  const matrix=run({action:'demo',damage:false,text:'RETAINED EVIDENCE'}),n=matrix.text.split('\\n').length,version=(n-17)/4;
  const editorSettings={...r.settings,version,quad:[10,10,210,10,210,210,10,210],assigned:false,confirmedPolarity:'UNKNOWN',polarity:'AUTO',black:70,white:190};
  if(${missingGrid}){if(quickCount++===0)editorSettings.quad=null;else Object.assign(editorSettings,{assigned:true,confirmedPolarity:'NORMAL'});}
  const trialSettings={...editorSettings,quad:[210,210,10,210,10,10,210,10],assigned:true,confirmedPolarity:'INVERTED',black:20,white:230};
  const result=run({action:'recover',matrix,settings:{...trialSettings,list:0}});
  result.candidates=Array.from({length:${candidateCount}},(_,i)=>({...result.candidates[0],input:matrix,settings:{...trialSettings,confirmedPolarity:i?'NORMAL':'INVERTED'},quad:trialSettings.quad,automaticScanAssumption:'NONE',automaticScanListExtension:1,samplingInverted:!i}));
  result.input=matrix;result.settings=trialSettings;result.automaticScanAssumption='NONE';result.samplingInverted=true;
  result.editorInput={...matrix,text:matrix.text.replace(/[01]/g,'?'),sources:'0'.repeat(n*n)};result.editorSettings=editorSettings;
  result.automatic={selectedIndex:-1,failureReason:'TIME_LIMIT',report:'Controlled image timeout',nextRetry:r.unlimited?null:r.retry?'UNLIMITED':'EXTENDED'};
  self.postMessage({id:data.id,result});
 };self.postMessage({ready:true});`}));
 await page.goto('/');await expect(page.locator('#textImport')).toBeEnabled();
 await page.locator('#imageFile').setInputFiles('tests/fixtures/ordinary-failure.png');await page.locator('#cropApply').click();
 await expect(page.locator('#automaticDialog')).toBeVisible();
}
for(const count of [0,2])test(`failed automatic repair preserves editor and retry settings with ${count} retained candidates`,async({page})=>{
 await setup(page,count);
 await expect.poll(async()=>(await saved(page))?.settings.assigned).toBe(false);
 const initial=await saved(page);
 expect(initial.settings.confirmedPolarity).toBe('UNKNOWN');expect(initial.settings.black).toBe(70);
 expect(initial.settings.grid[0]).toEqual([10,10]);expect(initial.settings.grid.at(-1)).toEqual([210,210]);
 expect(initial.matrix.text).not.toMatch(/[01]/);expect(initial.observation.settings.assigned).toBe(true);
 expect(initial.observation.settings.confirmedPolarity).toBe('INVERTED');
 await page.locator('#automaticRetry').click();await expect(page.locator('#automaticDialog')).toBeVisible();
 const requests=await page.evaluate(()=>window.quickRequests);
 expect(requests).toHaveLength(2);expect(requests[1].assigned).toBe(false);expect(requests[1].confirmedPolarity).toBe('UNKNOWN');
 expect(requests[1].quad).toEqual(initial.settings.quad);expect(requests[1].black).toBe(70);
 await page.locator('#automaticDetailed').click();await expect(page.locator('#recover')).toBeDisabled();
 const detailed=await saved(page);expect(detailed.settings).toEqual(initial.settings);expect(detailed.matrix).toEqual(initial.matrix);
 if(count){
  await page.locator('.steps [data-tab="results"]').click();await expect(page.locator('#payload')).toHaveValue('RETAINED EVIDENCE');
  await page.locator('#candidatePicker').selectOption('1');
  await expect.poll(async()=>(await saved(page))?.observation.settings.confirmedPolarity).toBe('NORMAL');
  const switched=await saved(page);expect(switched.settings).toEqual(initial.settings);expect(switched.matrix).toEqual(initial.matrix);
  await page.locator('.steps [data-tab="input"]').click();await expect(page.locator('#recover')).toBeDisabled();
 }
 await page.locator('.steps [data-tab="edit"]').click();await page.locator('#imageView').click();await page.locator('#fitView').click();
 const canvas=page.locator('#canvas'),box=await canvas.boundingBox();await canvas.click({position:{x:box.width*.5,y:box.height*.5}});
 await expect(page.locator('#selectedCell')).toContainText(/値[=:]/);
 await page.locator('[data-value="1"]').click();await expect(page.locator('#selectedCell')).toContainText(/値[=:]\s*1/);
});

test('a completed extended grid estimate is reused by the unlimited retry',async({page})=>{
 await setup(page,0,true);
 await expect.poll(async()=>(await saved(page))?.automatic?.retrySettings?.black).toBe(70);
 const initial=await saved(page);
 expect(initial.automatic.retrySettings.quad).toBeNull();
 await page.locator('#automaticRetry').click();await expect(page.locator('#automaticDialog')).toBeVisible();
 await expect.poll(async()=>(await saved(page))?.settings.assigned).toBe(true);
 expect((await saved(page)).settings.confirmedPolarity).toBe('NORMAL');
 await page.locator('#automaticRetry').click();await expect(page.locator('#automaticDialog')).toBeVisible();
 const requests=await page.evaluate(()=>window.quickRequests);
 expect(requests).toHaveLength(3);
 expect(requests[1].quad).toBeNull();expect(requests[1].assigned).toBe(false);
 expect(requests[2].quad).toEqual([10,10,210,10,210,210,10,210]);expect(requests[2].assigned).toBe(true);
 expect(requests[2].confirmedPolarity).toBe('NORMAL');expect(requests[2].black).toBe(70);
});
