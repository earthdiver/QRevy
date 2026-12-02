import {changeEvidenceControl,clickInputAction,continueAfterOrdinaryReading,importRecoveryMatrix,openAppMenu,runRecovery} from './input-helpers.js';
import {test,expect} from '@playwright/test';
import {readFile} from 'node:fs/promises';
test.beforeEach(async({page})=>{await page.addInitScript(()=>{localStorage.setItem('qrevy-automatic-repair','false');localStorage.setItem('qrevy-language','ja');});});
async function photo(page,shape='square'){
 await page.goto('/');await installFont(page);await expect(page.locator('#imageImport')).toBeEnabled();
 let file='tests/fixtures/clean.png';
 if(shape!=='square'){
  const png=await page.evaluate(async({source,shape})=>{
   const image=new Image();image.src='data:image/png;base64,'+source;await image.decode();
   const canvas=document.createElement('canvas');canvas.width=image.width*(shape==='landscape'?3:1);canvas.height=image.height*(shape==='portrait'?3:1);
   const ctx=canvas.getContext('2d');ctx.fillStyle='#fff';ctx.fillRect(0,0,canvas.width,canvas.height);ctx.drawImage(image,(canvas.width-image.width)/2,(canvas.height-image.height)/2);
   return canvas.toDataURL().split(',')[1];
  },{source:(await readFile(file)).toString('base64'),shape});
  file={name:shape+'.png',mimeType:'image/png',buffer:Buffer.from(png,'base64')};
 }
 await page.locator('#imageFile').setInputFiles(file);
 if(shape!=='square'){await expect(page.locator('#cropApply')).toBeEnabled();await page.locator('#cropAll').click();}
 await page.locator('#cropApply').click();await continueAfterOrdinaryReading(page);await expect(page.locator('#recover')).toBeEnabled();
}
const size=page=>page.evaluate(()=>{const r=id=>{const e=document.getElementById(id),b=e.getBoundingClientRect();return {width:b.width,height:b.height,clientWidth:e.clientWidth,scrollLeft:e.scrollLeft,scrollTop:e.scrollTop};};return {canvas:r('canvas'),viewport:r('canvasScroll'),dock:r('previewDock'),zoom:document.getElementById('zoomLabel').textContent};});
async function expectContentHeight(page){
 await expect.poll(()=>page.evaluate(()=>{
  const viewport=document.getElementById('canvasScroll'),style=getComputedStyle(viewport),canvas=document.getElementById('canvas');
  const padding=parseFloat(style.paddingTop)+parseFloat(style.paddingBottom),caption=document.querySelector('#afterPane .comparison-caption').getBoundingClientRect().height;
  return Math.abs(viewport.getBoundingClientRect().height-Math.min(viewport.clientWidth,canvas.getBoundingClientRect().height+padding+caption));
 })).toBeLessThan(1);
}
test('image viewport and fitted size stay stable across repeated zoom and pan',async({page},info)=>{
 await photo(page);await page.locator('#imageView').click();await page.locator('#fitView').click();await page.waitForTimeout(100);const initial=await size(page);
 for(let i=0;i<8;i++){
  await page.locator('#zoomIn').click();await page.locator('#panView').click();const v=await page.locator('#canvasScroll').boundingBox();await page.mouse.move(v.x+v.width*.7,v.y+v.height*.7);await page.mouse.down();await page.mouse.move(v.x+v.width*.4,v.y+v.height*.4,{steps:5});await page.mouse.up();await page.locator('#panView').click();await page.locator('#fitView').click();
 }
 await page.waitForTimeout(100);const final=await size(page);await page.locator('#toast').waitFor({state:'hidden'});await page.screenshot({path:info.outputPath('repeated-image-gestures.png')});expect(final.viewport.height).toBeGreaterThanOrEqual(initial.viewport.height-1);expect(final.canvas.width).toBeCloseTo(initial.canvas.width,0);await expect(page.locator('#compactPreview')).toHaveCount(0);const tools=await page.locator('#viewTools').boundingBox();for(const id of ['imageView','matrixView','zoomIn','zoomOut','panView','fitView']){const b=await page.locator('#'+id).boundingBox();expect(b.x+b.width).toBeLessThanOrEqual(tools.x+tools.width+1);}
});
test('zooming out fits the viewport height to the image and fit restores the fitted height',async({page})=>{
 await photo(page);await page.locator('#imageView').click();const initial=await size(page);
 const padding=await page.locator('#canvasScroll').evaluate(el=>{const s=getComputedStyle(el);return parseFloat(s.paddingTop)+parseFloat(s.paddingBottom);});
 for(let i=0;i<3;i++){
  await page.locator('#zoomOut').click();
  await expect.poll(async()=>{const s=await size(page);return Math.abs(s.viewport.height-s.canvas.height-padding);}).toBeLessThan(1);
  const smaller=await size(page);expect(smaller.canvas.width).toBeCloseTo(initial.canvas.width/1.5**(i+1),0);
  expect(smaller.viewport.width).toBeCloseTo(initial.viewport.width,0);
  // Further renders must not repeatedly shrink a fit based on the current height.
  await page.locator('#panView').click();await page.waitForTimeout(100);
  expect((await size(page)).canvas.width).toBeCloseTo(smaller.canvas.width,0);
 }
 await page.locator('#fitView').click();
 await expect.poll(async()=>(await size(page)).viewport.height).toBeCloseTo(initial.viewport.height,0);
 expect((await size(page)).canvas.width).toBeCloseTo(initial.canvas.width,0);
});

async function installFont(page){if(!process.env.QREVY_QA_FONT)return;const bytes=await readFile(process.env.QREVY_QA_FONT);await page.evaluate(async b=>{const f=new FontFace('QRevyQA',`url(data:font/ttf;base64,${b})`);await f.load();document.fonts.add(f);},bytes.toString('base64'));await page.addStyleTag({content:'body,button,input,select,textarea{font-family:QRevyQA,sans-serif}pre{font-family:monospace,QRevyQA,sans-serif}'});}
for(const width of [320,390])test(`data uses a large dedicated reader and returns to the editor at width ${width}`,async({page},info)=>{
 await page.setViewportSize({width,height:844});await page.goto('/');await installFont(page);await importRecoveryMatrix(page);await expect(page.locator('#recover')).toBeEnabled();await expect(page.locator('#repairSummary')).toHaveCount(0);await page.locator('[data-tab="edit"]').click();await page.locator('#openInputData').click();const panel=page.locator('#inputDataPanel'),report=page.locator('#inputDataReport');await expect(panel).toBeVisible();await expect(report).toContainText('Binary');
 const r=await report.boundingBox(),v=page.viewportSize();expect(r.height).toBeGreaterThan(v.height*.5);expect(r.width).toBeGreaterThan(v.width*.8);await expect(page.locator('#closeInputData')).toBeInViewport();await expect(page.locator('#inputUnmask')).toBeInViewport();
 await report.evaluate(el=>el.scrollTop=el.scrollHeight);await expect.poll(()=>report.evaluate(el=>el.scrollTop)).toBeGreaterThan(0);await expect(page.locator('#closeInputData')).toBeInViewport();await report.evaluate(el=>el.scrollTop=0);await page.screenshot({path:info.outputPath('data-reader.png')});
 await page.locator('#inputPartial').check();await expect(report).toContainText('部分情報');await page.locator('#closeInputData').click();await expect(panel).toBeHidden();await expect(page.locator('#openInputData')).toBeFocused();await expect(page.locator('#undo')).toBeVisible();
 await runRecovery(page);await expect(page.locator('#payload')).toHaveValue('QRevy · Repair with evidence');await expect(page.locator('#metrics')).not.toContainText('最小RS余裕');
});
test('native two-finger zoom preserves capture, viewport size and subsequent panning',async({page,context},info)=>{
 test.skip(info.project.use.browserName!=='chromium','Native multi-touch is available through CDP');await page.setViewportSize({width:390,height:844});await photo(page);await page.locator('#panView').click();await page.locator('#canvasScroll').scrollIntoViewIfNeeded();const initial=await size(page),cdp=await context.newCDPSession(page);
 await page.evaluate(()=>{window.lostDuringGesture=0;window.touchStarts=0;window.touchEnds=0;const active=new Set();document.addEventListener('pointerdown',e=>{if(e.pointerType==='touch'&&e.target.id==='canvas'){active.add(e.pointerId);window.touchStarts++;}},true);document.addEventListener('pointerup',e=>{if(active.delete(e.pointerId))window.touchEnds++;},true);document.addEventListener('lostpointercapture',()=>{if(active.size===2)window.lostDuringGesture++;},true);});
 for(let i=0;i<5;i++){
  const b=await page.locator('#canvasScroll').boundingBox(),x=b.x+b.width/2,y=b.y+b.height/2;
  await cdp.send('Input.dispatchTouchEvent',{type:'touchStart',touchPoints:[{x:x-30,y,id:1},{x:x+30,y,id:2}]});
  for(const distance of [40,50,45,30])await cdp.send('Input.dispatchTouchEvent',{type:'touchMove',touchPoints:[{x:x-distance,y,id:1},{x:x+distance,y,id:2}]});
  await cdp.send('Input.dispatchTouchEvent',{type:'touchEnd',touchPoints:[]});
 }
 const end=await size(page);expect(end.viewport.height).toBeCloseTo(initial.viewport.height,0);expect(end.canvas.width).toBeCloseTo(initial.canvas.width,0);expect(await page.evaluate(()=>window.lostDuringGesture)).toBe(0);expect(await page.evaluate(()=>[window.touchStarts,window.touchEnds])).toEqual([10,10]);
 await page.locator('#zoomIn').click();await page.locator('#zoomIn').click();const b=await page.locator('#canvasScroll').boundingBox();await cdp.send('Input.dispatchTouchEvent',{type:'touchStart',touchPoints:[{x:b.x+b.width*.6,y:b.y+b.height*.6,id:1}]});await cdp.send('Input.dispatchTouchEvent',{type:'touchMove',touchPoints:[{x:b.x+b.width*.3,y:b.y+b.height*.3,id:1}]});await cdp.send('Input.dispatchTouchEvent',{type:'touchEnd',touchPoints:[]});expect((await size(page)).viewport.scrollLeft).toBeGreaterThan(0);
});


test('preview follows image height across tabs and viewport sizes and fills the phone width',async({page})=>{
 await photo(page);
 for(const viewport of [{width:320,height:844},{width:390,height:844},{width:390,height:500},{width:844,height:390},{width:1280,height:900}]){
  await page.setViewportSize(viewport);
  for(const tab of ['input','edit','results']){
   await page.locator(`.steps [data-tab="${tab}"]`).click();
   await page.locator('#imageView').click();await page.locator('#fitView').click();
   await expectContentHeight(page);
   if(viewport.width<=700)await expect.poll(async()=>(await size(page)).viewport.width).toBeCloseTo(viewport.width,0);
   const fitted=await size(page);
   expect(fitted.canvas.width).toBeLessThanOrEqual(fitted.viewport.width);
   expect(fitted.canvas.height).toBeLessThanOrEqual(fitted.viewport.height);
   expect(await page.evaluate(()=>document.documentElement.scrollWidth)).toBeLessThanOrEqual(viewport.width);
   await page.locator('#zoomIn').click();
   await expect.poll(async()=>(await size(page)).canvas.width).toBeGreaterThan(fitted.canvas.width);
   await expectContentHeight(page);
   await page.locator('#fitView').click();
  }
 }
});


for(const shape of ['square','landscape','portrait'])test(`${shape} preview follows image height below and above 100% with a square upper bound`,async({page})=>{
 await photo(page,shape);
 for(const tab of ['input','edit','results']){
  await page.locator(`.steps [data-tab="${tab}"]`).click();await page.locator('#imageView').click();await page.locator('#fitView').click();
  await expectContentHeight(page);const fitted=await size(page);
  expect(fitted.canvas.width/fitted.canvas.height).toBeCloseTo(shape==='landscape'?3:shape==='portrait'?1/3:1,2);
  // Landscape images still fit below the height limit at 150%, including on phones.
  if(shape==='landscape')expect(fitted.viewport.height).toBeLessThan(fitted.viewport.width);
  for(let i=0;i<5;i++){
   await page.locator('#zoomIn').click();await expectContentHeight(page);
   expect((await size(page)).canvas.width).toBeCloseTo(fitted.canvas.width*1.5**(i+1),0);
  }
  const enlarged=await size(page);expect(enlarged.viewport.height).toBeCloseTo(enlarged.viewport.clientWidth,0);
  for(let i=0;i<7;i++){
   await page.locator('#zoomOut').click();await expectContentHeight(page);
   expect((await size(page)).viewport.width).toBeCloseTo(fitted.viewport.width,0);
  }
  await page.locator('#fitView').click();await expectContentHeight(page);
  expect((await size(page)).canvas.width).toBeCloseTo(fitted.canvas.width,0);
  expect((await size(page)).viewport.height).toBeCloseTo(fitted.viewport.height,0);
 }
});


test('deleting the current workspace restores the empty preview height',async({page})=>{
 await page.goto('/');await expect(page.locator('#textImport')).toBeEnabled();const initial=await size(page);
 await importRecoveryMatrix(page);await expect(page.locator('#recover')).toBeEnabled();await page.locator('#fitView').click();
 await openAppMenu(page);await page.locator('#sessionsButton').click();page.once('dialog',dialog=>dialog.accept());
 await page.locator('#deleteAllSessions').click();await expect(page.locator('#sessionList .session-item')).toHaveCount(0);await page.locator('[data-close="sessionsDialog"]').click();
 await expect(page.locator('#emptyState')).toBeVisible();await expect(page.locator('#recover')).toBeDisabled();
 await expect.poll(async()=>(await size(page)).viewport.height).toBeCloseTo(initial.viewport.height,0);
});


test('comparison viewport follows both previews and their captions across zoom levels',async({page})=>{
 await page.goto('/');await importRecoveryMatrix(page);await expect(page.locator('#recover')).toBeEnabled();await runRecovery(page);
 await expect(page.locator('#payload')).not.toHaveValue('');await page.locator('#resultEvidenceTab').click();await changeEvidenceControl(page,'#resultStage','selectOption','compare');
 for(const action of ['fitView','zoomIn','zoomIn','zoomOut','zoomOut','zoomOut','fitView']){
  await page.locator('#'+action).click();await expectContentHeight(page);
  const after=await page.locator('#canvas').boundingBox(),before=await page.locator('#beforeCanvas').boundingBox();
  expect(before.width).toBeCloseTo(after.width,0);expect(before.height).toBeCloseTo(after.height,0);
 }
});


for(const width of [320,390,430])test(`cell editing actions scroll below the pinned preview at width ${width}`,async({page})=>{
 await page.setViewportSize({width,height:844});await photo(page);
 await page.locator('.steps [data-tab="edit"]').click();
 const c=page.locator('#canvas');await c.scrollIntoViewIfNeeded();const box=await c.boundingBox();
 await c.click({position:{x:box.width/2,y:box.height/2}});
 expect(await page.locator('#editorActions').evaluate(el=>!!el.closest('#previewDock'))).toBe(false);
 for(const value of ['0','1','?','*']){
  const button=page.locator(`[data-value="${value}"]`);await button.click();
  await expect(page.locator('#selectedCell')).toContainText(new RegExp('値[=:]\\s*'+(value==='?'||value==='*'?'\\':'')+value));
 }
 await page.locator('#editorActions details > summary').click();await page.locator('[data-move="0,1"]').click();
 await page.locator('#prioritySettings').click();await expect(page.locator('#priorityDialog')).toBeVisible();await page.locator('#closePriority').click();
 await page.locator('#openInputData').click();await expect(page.locator('#inputDataReport')).not.toBeEmpty();await page.locator('#closeInputData').click();
 await page.locator('#cellSourceHelp').scrollIntoViewIfNeeded();
 const dock=await page.locator('#previewDock').boundingBox(),header=await page.locator('body > header').boundingBox();
 expect(Math.abs(dock.y-header.y-header.height)).toBeLessThan(2);
});


test('desktop previews settle after narrowing the window with native scrollbars',async({playwright,browserName,isMobile,baseURL})=>{
 test.skip(browserName!=='chromium'||isMobile,'Exercise Chromium with space-consuming desktop scrollbars.');
 // Headless Chromium normally hides the scrollbars that affect layout on Windows.
 const browser=await playwright.chromium.launch({ignoreDefaultArgs:['--hide-scrollbars']});
 try {
  const page=await browser.newPage({baseURL,locale:'ja-JP',viewport:{width:1440,height:900}});
  await page.addInitScript(()=>{localStorage.setItem('qrevy-automatic-repair','false');localStorage.setItem('qrevy-language','ja');});
  await photo(page);
  expect(await page.evaluate(()=>{
   const probe=document.createElement('div');probe.style.cssText='position:fixed;width:100px;height:100px;overflow:scroll';
   document.body.append(probe);const width=probe.offsetWidth-probe.clientWidth;probe.remove();return width;
  })).toBeGreaterThan(0);
  async function expectSettled(){
   const frames=await page.evaluate(async()=>{
    const frames=[];
    for(let i=0;i<50;i++){
     await new Promise(requestAnimationFrame);
     const canvas=document.getElementById('canvas').getBoundingClientRect(),viewport=document.getElementById('canvasScroll').getBoundingClientRect();
     if(i>=10)frames.push([canvas.width,canvas.height,canvas.x,canvas.y,viewport.width,viewport.height]);
    }
    return frames;
   });
   for(let column=0;column<frames[0].length;column++){
    const values=frames.map(frame=>frame[column]);
    expect(Math.max(...values)-Math.min(...values),`Preview coordinate ${column} must settle at width ${page.viewportSize().width}`).toBeLessThan(.5);
   }
  }
  for(const width of [1440,1100,960,800,700,600,1100,1440]){
   await page.setViewportSize({width,height:900});
   for(const mode of ['imageView','matrixView']){
    await page.locator('#'+mode).click();await expectSettled();
   }
  }
  await page.setViewportSize({width:1100,height:900});
  for(const tab of ['input','edit','results']){
   await page.locator(`.steps [data-tab="${tab}"]`).click();
   await page.locator('#imageView').click();
   for(const action of ['zoomIn','zoomOut','fitView']){
    await page.locator('#'+action).click();await expectSettled();
   }
  }
 } finally {await browser.close();}
});
