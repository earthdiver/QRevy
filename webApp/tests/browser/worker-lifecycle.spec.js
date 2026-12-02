import {changeRecoverySetting,importRecoveryMatrix,openResultData,runRecovery} from './input-helpers.js';
import {test, expect} from '@playwright/test';

test.use({serviceWorkers: 'block'});

test('forced stop preserves prior results and supports inspection and recovery after restart', async ({page}) => {
  const errors = [];
  page.on('pageerror', error => errors.push(error.message));
  await page.addInitScript(() => localStorage.setItem('qrevy-automatic-repair', 'false'));
  // Let the first recovery finish, then hold the next one even after a cooperative stop.
  let workerLoads = 0;
  await page.route('**/worker.js', route => route.fulfill({
    contentType: 'text/javascript',
    headers: {'Cross-Origin-Embedder-Policy': 'require-corp'},
    body: `import {execute} from './engine/js/engine.js';
      let recoveries = 0;
      self.onmessage = ({data}) => {
        if (${workerLoads++ === 0} && data.request.action === 'recover' && ++recoveries === 2) {
          self.postMessage({progress: 'Waiting for forced stop'});
          return;
        }
        try { self.postMessage({id: data.id, result: JSON.parse(execute(data.request))}); }
        catch (error) { self.postMessage({id: data.id, error: String(error)}); }
      };
      self.postMessage({ready: true});`,
  }));
  await page.goto('/');
  const payload = 'Worker lifecycle';
  const matrix = await page.evaluate(async text => {
    const {execute} = await import('/engine/js/engine.js');
    return JSON.parse(execute({action: 'demo', text, damage: true})).text;
  }, payload);
  await page.locator('#textFile').setInputFiles({name: 'worker-lifecycle.txt', mimeType: 'text/plain', buffer: Buffer.from(matrix)});
  await expect(page.locator('#recover')).toBeEnabled();
  await runRecovery(page);
  await expect(page.locator('#payload')).toHaveValue(payload);
  const savedInput = await page.evaluate(async () => {
    const session = (await (await import('/storage.js')).listSessions())[0];
    return session.history[session.cursor].matrix;
  });
  await runRecovery(page);
  await expect(page.locator('#progressText')).toContainText('Waiting for forced stop');
  const cooperative = await page.evaluate(() => typeof SharedArrayBuffer !== 'undefined' && crossOriginIsolated);
  await page.locator('#cancel').click();
  if (cooperative) {
    await expect(page.locator('#forceStopHelp')).toBeVisible();
    await page.locator('#cancel').click();
  }
  await expect(page.locator('#progress')).toBeHidden();
  await expect(page.locator('#recover')).toBeEnabled();
  await page.locator('[data-tab="results"]').click();
  await expect(page.locator('#payload')).toHaveValue(payload);
  await expect(page.locator('#copyPayload')).toBeEnabled();
  // Inspection must rebuild the previous worker's candidate handles.
  await openResultData(page);
  await expect(page.locator('#hex')).not.toBeEmpty();
  await expect(page.locator('#progress')).toBeHidden();
  const restoredInput = await page.evaluate(async () => {
    const session = (await (await import('/storage.js')).listSessions())[0];
    return session.history[session.cursor].matrix;
  });
  expect(restoredInput).toEqual(savedInput);
  await runRecovery(page);
  await expect(page.locator('#progress')).toBeHidden();
  await expect(page.locator('#payload')).toHaveValue(payload);
  expect(errors).toEqual([]);
});

for(const [isolated,retainFirst] of [[true,false],[false,false],[false,true]])test(`stopping a running search preserves its candidates and search records (shared memory: ${isolated}, first candidate only: ${retainFirst})`,async({page})=>{
 await page.addInitScript(isolated=>{localStorage.setItem('qrevy-automatic-repair','false');if(!isolated)Object.defineProperty(globalThis,'SharedArrayBuffer',{value:undefined});},isolated);
 let workerLoads=0;
 await page.route('**/worker.js',route=>route.fulfill({contentType:'text/javascript',headers:{'Cross-Origin-Embedder-Policy':'require-corp'},body:`
 import {execute} from './engine/js/engine.js';
 self.onmessage=({data})=>{
  let checkpointSent=false;
  globalThis.qrevyCheckpoint=result=>{if(!${retainFirst}||!checkpointSent){self.postMessage({id:data.id,checkpoint:result});checkpointSent=true;}};
  const result=JSON.parse(execute(data.request));
  if(${workerLoads++===0}&&data.request.action==='recover'){self.postMessage({progress:'Checkpoint ready'});return;}
  self.postMessage({id:data.id,result});
 };self.postMessage({ready:true});
 `}));
 await page.goto('/');await expect(page.locator('#textImport')).toBeEnabled();
 if(retainFirst){
  await page.locator('#textFile').setInputFiles('tests/fixtures/two-candidates.txt');await expect(page.locator('#recover')).toBeEnabled();
  await page.locator('#repairDetails > summary').click();
  await changeRecoverySetting(page,'#ecc','selectOption','L');await changeRecoverySetting(page,'#mask','selectOption','0');await changeRecoverySetting(page,'#list','selectOption','0');
 }else await importRecoveryMatrix(page);
 await expect(page.locator('#recover')).toBeEnabled();
 await runRecovery(page);await expect(page.locator('#progressText')).toContainText('Checkpoint ready');
 await page.locator('#cancel').click();
 if(isolated&&await page.locator('#progress').isVisible())await page.locator('#cancel').click();
 await expect(page.locator('#progress')).toBeHidden();await expect(page.locator('#resultCount')).not.toHaveText('0');
 await expect(page.locator('#payload')).toHaveValue(retainFirst?'A':'QRevy · Repair with evidence');
 await expect(page.locator('#resultStatus')).toContainText(/中断|未完了/);
 await expect(page.locator('#copyPayload')).toBeEnabled();
 const count=await page.locator('#resultCount').textContent();if(retainFirst)expect(count).toBe('1');
 await openResultData(page);await expect(page.locator('#hex')).not.toBeEmpty();
 await page.locator('#languageButton').click();
 await expect(page.locator('#resultStatus')).toContainText('Search was interrupted by the user.');
 await expect(page.locator('#resultCount')).toHaveText(count);
});
