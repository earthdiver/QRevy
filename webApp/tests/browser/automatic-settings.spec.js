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
  const nextAction={text:'Check cell (3,4)',label:'Review input',target:'editor',detail:'Cell details'};
  if(r.action==='recoverImage'){self.postMessage({id:data.id,result:{candidates:[],summary:'Controlled detailed failure',nextAction,retryAvailable:true}});return;}
  if(r.action==='recover'&&r.observation){self.postMessage({id:data.id,result:{...run(r),summary:'Controlled recalculation',nextAction,retryAvailable:true}});return;}
  if(r.action!=='quickRecoverImage'){self.postMessage({id:data.id,result:run(r)});return;}
  const matrix=run({action:'demo',damage:false,text:'RETAINED EVIDENCE'}),n=matrix.text.split('\\n').length,version=(n-17)/4;
  const editorSettings={...r.settings,version,quad:[10,10,210,10,210,210,10,210],assigned:false,confirmedPolarity:'UNKNOWN',polarity:'AUTO',black:70,white:190};
  if(${missingGrid}){if(quickCount++===0)editorSettings.quad=null;else Object.assign(editorSettings,{assigned:true,confirmedPolarity:'NORMAL'});}
  const trialSettings={...editorSettings,quad:[210,210,10,210,10,10,210,10],assigned:true,confirmedPolarity:'INVERTED',black:20,white:230};
  const result=run({action:'recover',matrix,settings:{...trialSettings,list:0}});
  result.candidates=Array.from({length:${candidateCount}},(_,i)=>({...result.candidates[0],input:matrix,settings:{...trialSettings,confirmedPolarity:i?'NORMAL':'INVERTED'},quad:trialSettings.quad,automaticScanAssumption:'NONE',automaticScanListExtension:1,samplingInverted:!i}));
  result.input=matrix;result.settings=trialSettings;result.automaticScanAssumption='NONE';result.samplingInverted=true;
  result.editorInput={...matrix,text:matrix.text.replace(/[01]/g,'?'),sources:'0'.repeat(n*n)};result.editorSettings=editorSettings;
  result.nextAction=nextAction;result.retryAvailable=true;
  result.automatic={selectedIndex:-1,failureReason:'TIME_LIMIT',report:'Controlled image timeout',nextRetry:r.unlimited?null:r.retry?'UNLIMITED':'EXTENDED'};
  self.postMessage({id:data.id,result});
 };self.postMessage({ready:true});`}));
 await page.goto('/');await expect(page.locator('#textImport')).toBeEnabled();
 await page.locator('#imageFile').setInputFiles('tests/fixtures/ordinary-failure.png');await page.locator('#cropApply').click();
 await expect(page.locator('#automaticDialog')).toBeVisible();
}
for(const count of [0,2])test(`failed automatic repair keeps its settings for retries and detailed repair estimates its own with ${count} retained candidates`,async({page})=>{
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
 await page.locator('#automaticDetailed').click();await expect(page.locator('body')).toHaveAttribute('data-active-tab','input');
 const detailed=await saved(page);
 // Neither the tried grid nor its orientation reaches the editor; the thresholds are those of the image.
 expect(detailed.settings.initialGrid).not.toBeNull();expect(detailed.settings.quad).not.toEqual(initial.settings.quad);
 expect(detailed.settings.black).not.toBe(70);expect(detailed.automatic.gridPending).toBe(false);expect(detailed.matrix.text).toMatch(/[01]/);
 if(count){
  await page.locator('.steps [data-tab="results"]').click();await expect(page.locator('#payload')).toHaveValue('RETAINED EVIDENCE');
  await page.locator('#candidatePicker').selectOption('1');
  await expect.poll(async()=>(await saved(page))?.observation.settings.confirmedPolarity).toBe('NORMAL');
  const switched=await saved(page);expect(switched.settings).toEqual(detailed.settings);expect(switched.matrix).toEqual(detailed.matrix);
  await page.locator('.steps [data-tab="input"]').click();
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

test('choosing the results during the estimate for detailed repair stays there',async({page})=>{
 await setup(page,2);
 await page.evaluate(()=>{const post=Worker.prototype.postMessage;Worker.prototype.postMessage=function(data,...rest){if(data.request?.action==='detect'){window.releaseDetect=()=>post.call(this,data,...rest);return;}return post.call(this,data,...rest);};});
 await page.locator('#automaticDetailed').click();await expect.poll(()=>page.evaluate(()=>!!window.releaseDetect)).toBe(true);
 await page.locator('.steps [data-tab="input"]').click();await page.locator('.steps [data-tab="results"]').click();
 await expect(page.locator('#payload')).toHaveValue('RETAINED EVIDENCE');
 await page.evaluate(()=>window.releaseDetect());
 await expect.poll(async()=>(await saved(page))?.automatic?.gridPending).toBe(false);await expect(page.locator('#progress')).toBeHidden();
 await expect(page.locator('body')).toHaveAttribute('data-active-tab','results');await expect(page.locator('#payload')).toHaveValue('RETAINED EVIDENCE');
 await page.locator('.steps [data-tab="input"]').click();await expect(page.locator('body')).toHaveAttribute('data-active-tab','input');
 expect((await saved(page)).settings.black).not.toBe(70);
});

test('advice about cells is shown only for the grid of detailed repair',async({page})=>{
 await setup(page,0);await page.locator('#automaticClose').click();
 const guide=page.locator('#nextResultGuide'),action=page.locator('#nextResultAction'),retry=page.locator('#retrySingle');
 await expect(page.locator('body')).toHaveAttribute('data-active-tab','results');
 await expect(guide).toBeHidden();await expect(action).toBeHidden();
 await page.locator('.steps [data-tab="input"]').click();await expect(page.locator('body')).toHaveAttribute('data-active-tab','input');
 await page.locator('.steps [data-tab="results"]').click();
 // The result may still be viewed, but nothing was checked with the grid that replaced its own.
 await expect(page.locator('#resultStatus')).not.toContainText('前回実行');
 await expect(guide).toBeHidden();await expect(action).toBeHidden();await expect(retry).toBeHidden();
 await page.evaluate(()=>document.querySelector('#recover').click());
 await expect(page.locator('#resultStatus')).toContainText('Controlled detailed failure');
 if(await page.locator('#singleRetryDialog').isVisible())await page.locator('#singleRetryDialog').evaluate(d=>d.close());
 await expect(guide).toHaveText('Check cell (3,4)');await expect(action).toBeVisible();await expect(retry).toBeVisible();
});

// The engine never sets retryAvailable for quick repair. The controlled results do, so that the
// comparison with the input that was really repaired has to hide the retry.
for(const count of [0,2])test(`a quick repair retry after detailed repair opened does not pass for the input of the editor with ${count} candidates`,async({page})=>{
 await setup(page,count);await page.locator('#automaticDetailed').click();
 await expect(page.locator('body')).toHaveAttribute('data-active-tab','input');
 const before=await saved(page);expect(before.automatic.gridPending).toBe(false);
 // No visible control repeats quick repair at this point; the handler is called directly.
 await page.evaluate(()=>document.querySelector('#automaticRetry').click());
 await expect(page.locator('#automaticDialog')).toBeVisible();await page.locator('#automaticClose').click();
 const after=await saved(page);expect(after.settings).toEqual(before.settings);expect(after.matrix).toEqual(before.matrix);
 await expect(page.locator('body')).toHaveAttribute('data-active-tab','results');
 await expect(page.locator('#resultStatus')).not.toContainText('前回実行');
 await expect(page.locator('#retrySingle')).toBeHidden();await expect(page.locator('#nextResultGuide')).toBeHidden();
 if(count){await expect(page.locator('#payload')).toHaveValue('RETAINED EVIDENCE');await expect(page.locator('#copyPayload')).toBeEnabled();}
});

for(const count of [0,2])test(`quick repair recalculated from the history does not pass for the input of the editor with ${count} candidates`,async({page})=>{
 await setup(page,count);await page.locator('#automaticDetailed').click();
 await expect(page.locator('body')).toHaveAttribute('data-active-tab','input');
 const before=await saved(page);
 await page.locator('#utf8').evaluate(e=>{e.checked=!e.checked;e.dispatchEvent(new Event('change',{bubbles:true}));});
 await expect.poll(async()=>(await saved(page))?.settings.utf8).toBe(!before.settings.utf8);
 await page.evaluate(()=>document.querySelector('#undo').click());
 await expect(page.locator('#resultStatus')).toContainText('Controlled recalculation');await expect(page.locator('#progress')).toBeHidden();
 const after=await saved(page);expect(after.settings).toEqual(before.settings);expect(after.matrix).toEqual(before.matrix);
 await page.locator('.steps [data-tab="results"]').click();
 await expect(page.locator('#resultStatus')).not.toContainText('前回実行');
 await expect(page.locator('#retrySingle')).toBeHidden();await expect(page.locator('#nextResultGuide')).toBeHidden();
 await expect(page.locator('#payload')).toHaveValue('RETAINED EVIDENCE');await expect(page.locator('#copyPayload')).toBeEnabled();
});
