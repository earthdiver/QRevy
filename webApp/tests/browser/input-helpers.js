import {expect} from '@playwright/test';
import {readFile} from 'node:fs/promises';
// Detailed-editor tests explicitly leave the ordinary reading result when a clean image is imported.
export async function continueAfterOrdinaryReading(page){
 await page.addLocatorHandler(page.locator('#ordinaryDialog'),async()=>{
  await page.locator('#ordinaryDetailed').click();
 });
}

// Confirmed Finder roles lock their corners. Release them through the UI before
// scenarios that deliberately reposition every corner, then confirm orientation.
export async function currentSettings(page){
 await page.evaluate(()=>navigator.canShare=()=>false);
 const download=page.waitForEvent('download');await clickWorkspaceAction(page,'#exportSession');
 const envelope=JSON.parse(await readFile(await(await download).path(),'utf8')),workspace=JSON.parse(envelope.payload);
 return workspace.history[workspace.cursor].settings;
}

export async function selectFinderRole(page,role){
 if(role===''){
  const selected=page.locator('[data-finder-role][aria-pressed="true"]');if(await selected.count())await selected.click();
 }else await page.locator(`[data-finder-role="${role}"]`).click();
}

export async function removeFinderRole(page,role,settings=null){
 await page.locator('[data-tab="input"]').click();
 const s=settings||await currentSettings(page),i=s.finders.findIndex((value,index)=>index%3===0&&value===Number(role));
 expect(i).toBeGreaterThanOrEqual(0);
 await page.locator('#removeFinder').click();
 const canvas=page.locator('#canvas');await canvas.scrollIntoViewIfNeeded();
 const point=await canvas.evaluate((c,p)=>{const r=c.getBoundingClientRect();return {x:p[0]*r.width/Number(c.dataset.imageWidth),y:p[1]*r.height/Number(c.dataset.imageHeight)};},s.finders.slice(i+1,i+3));
 await canvas.click({position:point});await expect(page.locator('#removeFinder')).toHaveAttribute('aria-pressed','false');await expect(page.locator('#progress')).toBeHidden();
}

export async function releaseFinderConstraints(page){
 await page.locator('[data-tab="input"]').click();
 const settings=await currentSettings(page);
 for(let i=0;i<settings.finders.length;i+=3)await removeFinderRole(page,settings.finders[i],settings);
 if(await page.locator('#clearVisibleFinder').isVisible())await page.locator('#clearVisibleFinder').click();
 await expect(page.locator('#progress')).toBeHidden();
}

export async function importRecoveryMatrix(page){
 await expect(page.locator('#textImport')).toBeEnabled();
 await setAutomaticRepair(page,false);
 const text=await page.evaluate(async()=>{const {execute}=await import('/engine/js/engine.js');return JSON.parse(execute({action:'demo'})).text;});
 await page.locator('#textFile').setInputFiles({name:'recovery-fixture.txt',mimeType:'text/plain',buffer:Buffer.from(text)});
 await expect(page.locator('#recover')).toBeEnabled();
}

// Assign a real role through the same image interaction available to users.
export async function assignFinderOrientation(page){
 await page.locator('[data-tab="input"]').click();
 if(!await page.locator('#orientationNotice').isVisible())return;
 if(await page.locator('#matrixToImage').isVisible())await page.locator('#matrixToImage').click();
 await page.locator('#imageView').click();await page.locator('#fitView').click();
 await selectFinderRole(page,'0');
 const c=page.locator('#canvas'),b=await c.boundingBox();
 await c.click({position:{x:b.width*.26,y:b.height*.26}});
 await page.locator('#orientationNotice').waitFor({state:'hidden'});
}

export async function openResultData(page){
 const section=page.locator('#resultDataPanel');
 if(!await section.evaluate(el=>el.open))await section.locator(':scope > summary').click();
}

export async function openAppMenu(page){
 if(await page.locator('#appMenuButton').getAttribute('aria-expanded')!=='true')await page.locator('#appMenuButton').click();
}

export async function openWorkspaceMenu(page){
 if(!await page.locator('#workMenu').isVisible()){
  await openAppMenu(page);
  await page.locator('#workMenuButton').click();
 }
}

export async function clickWorkspaceAction(page,selector){
 await openWorkspaceMenu(page);
 await page.locator(selector).click();
}

export async function openRecoverySettings(page){
 await page.locator('.steps [data-tab="input"]').click();
 if(!await page.locator('#repairDetails').evaluate(el=>el.open))
  await page.locator('#repairDetails > summary').click();
}

export async function changeRecoverySetting(page,selector,method,...args){
 await openRecoverySettings(page);
 await page.locator(selector)[method](...args);
}

export async function setAutomaticRepair(page,enabled){
 await page.locator('.steps [data-tab="input"]').click();
 if(!await page.locator('#inputChoices').evaluate(el=>el.open))
  await page.locator('#inputChoices > summary').click();
 await page.locator('#automaticRepair').setChecked(enabled);
}

export async function openInputChoices(page){
 await page.locator('#inputChoices').waitFor({state:'attached'});
 if(!await page.locator('[data-panel="input"]').isVisible())
  await page.locator('.steps [data-tab="input"]').click();
 if(!await page.locator('#inputChoices').evaluate(el=>el.open))
  await page.locator('#inputChoices > summary').click();
}

export async function clickInputAction(page,selector){
 await openInputChoices(page);
 await page.locator(selector).click();
}

export async function showDiagnostics(page){
 const section=page.locator('#resultDiagnosticSection');
 if(!await section.evaluate(el=>el.open))await section.locator(':scope > summary').click();
}

export async function changeEvidenceControl(page,selector,method,...args){
 const control=page.locator(selector),details=control.locator('xpath=ancestor::details');
 for(let i=0;i<await details.count();i++){
  const section=details.nth(i);
  if(!await section.evaluate(el=>el.open))await section.locator(':scope > summary').click();
 }
 await control[method](...args);
}

export async function runRecovery(page){
 if(!await page.locator('#recover').isVisible())
  await page.locator('.steps [data-tab="input"]').click();
 await page.locator('#recover').click();
}

export async function openImageAdjustments(page){
 await page.locator('.steps [data-tab="input"]').click();
 for(const selector of ['#imageSettings','.image-adjustment-body > details']){
  const section=page.locator(selector).first();
  if(!await section.evaluate(el=>el.open))await section.locator(':scope > summary').click();
 }
}
