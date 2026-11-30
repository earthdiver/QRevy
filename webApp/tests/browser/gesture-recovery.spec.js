import {test,expect} from '@playwright/test';
import {continueAfterOrdinaryReading} from './input-helpers.js';

test.use({serviceWorkers:'block'});
async function photo(page){
 await page.addInitScript(()=>{localStorage.setItem('qrevy-automatic-repair','false');localStorage.setItem('qrevy-language','ja');});
 await page.goto('/');await expect(page.locator('#imageImport')).toBeEnabled();
 await page.locator('#imageFile').setInputFiles('tests/fixtures/clean.png');await page.locator('#cropApply').click();
 await continueAfterOrdinaryReading(page);await expect(page.locator('#recover')).toBeEnabled();
 await page.locator('#imageView').click();await page.locator('#canvas').scrollIntoViewIfNeeded();
}
const snapshot=page=>page.evaluate(async()=>{const s=(await(await import('/storage.js')).listSessions())[0];return {cursor:s.cursor,settings:s.history[s.cursor].settings};});
async function frame(page){await page.locator('#canvas').scrollIntoViewIfNeeded();return page.locator('#canvas').boundingBox();}
async function corner(page){
 const b=await frame(page),s=await snapshot(page),dimensions=await page.locator('#canvas').evaluate(c=>[Number(c.dataset.imageWidth),Number(c.dataset.imageHeight)]);
 return {x:b.x+s.settings.quad[4]/dimensions[0]*b.width,y:b.y+s.settings.quad[5]/dimensions[1]*b.height};
}
for(const interruption of ['outside release','capture loss','window blur','new contact sequence'])test(`touch editing recovers after ${interruption}`,async({page})=>{
 await photo(page);
 // Synthetic contacts cover the cleanup contract in WebKit as well as Chromium.
 // They have no native pointer capture, so releases can deliberately target the page.
 await page.locator('#canvas').evaluate(c=>{c.setPointerCapture=()=>{};});
 async function send(type,id,x,y,target='#canvas',primary=id===11){await page.locator(target).dispatchEvent(type,{pointerId:id,pointerType:'touch',isPrimary:primary,button:0,buttons:type==='pointerup'?0:1,clientX:x,clientY:y});}
 const b=await frame(page),x=b.x+b.width/2,y=b.y+b.height/2;
 await send('pointerdown',11,x-25,y);await send('pointerdown',12,x+25,y);
 if(interruption==='outside release'){await send('pointerup',11,0,0,'body');await send('pointerup',12,0,0,'body');}
 if(interruption==='capture loss')await send('lostpointercapture',11,x,y);
 if(interruption==='window blur')await page.evaluate(()=>window.dispatchEvent(new Event('blur')));
 await page.locator('#zoomIn').click();await expect(page.locator('#zoomLabel')).toHaveText('150%');await page.locator('#fitView').click();
 const next=await frame(page),nx=next.x+next.width/2,ny=next.y+next.height/2;
 await send('pointerdown',21,nx-20,ny,'#canvas',true);await send('pointerdown',22,nx+20,ny);
 await send('pointermove',21,nx-40,ny);await send('pointermove',22,nx+40,ny);
 await send('pointerup',21,nx-40,ny);await send('pointerup',22,nx+40,ny);
 await expect(page.locator('#zoomLabel')).toHaveText('200%');
 await page.locator('#fitView').click();const before=await snapshot(page),p=await corner(page);
 await send('pointerdown',31,p.x,p.y,'#canvas',true);await send('pointermove',31,p.x-14,p.y-14);await send('pointerup',31,p.x-14,p.y-14);
 await expect.poll(async()=>(await snapshot(page)).cursor).toBe(before.cursor+1);
 expect((await snapshot(page)).settings.quad[4]).toBeLessThan(before.settings.quad[4]);
 await expect(page.locator('#progress')).toBeHidden();
});

test('native touch capture loss permits subsequent pinch, corner editing and panning',async({page,context,browserName})=>{
 test.skip(browserName!=='chromium','Native multi-touch injection uses CDP');
 await page.setViewportSize({width:390,height:844});await photo(page);
 const cdp=await context.newCDPSession(page);
 await page.evaluate(()=>{window.activeContacts=[];document.getElementById('canvas').addEventListener('pointerdown',e=>window.activeContacts.push(e.pointerId));});
 const b=await frame(page),x=b.x+b.width/2,y=b.y+b.height/2;
 const touch=(type,touchPoints)=>cdp.send('Input.dispatchTouchEvent',{type,touchPoints});
 await touch('touchStart',[{x:x-25,y,id:1},{x:x+25,y,id:2}]);
 await touch('touchMove',[{x:x-26,y,id:1},{x:x+26,y,id:2}]);
 await page.locator('#canvas').evaluate(c=>{for(const id of window.activeContacts)if(c.hasPointerCapture(id))c.releasePointerCapture(id);});
 await touch('touchMove',[{x:5,y:5,id:1},{x:15,y:5,id:2}]);await touch('touchEnd',[]);
 await page.locator('#fitView').click();const next=await frame(page),nx=next.x+next.width/2,ny=next.y+next.height/2;
 await touch('touchStart',[{x:nx-20,y:ny,id:1},{x:nx+20,y:ny,id:2}]);
 await touch('touchMove',[{x:nx-40,y:ny,id:1},{x:nx+40,y:ny,id:2}]);await touch('touchEnd',[]);
 await expect(page.locator('#zoomLabel')).toHaveText('200%');
 await page.locator('#fitView').click();const before=await snapshot(page),p=await corner(page);
 await touch('touchStart',[{...p,id:1}]);await touch('touchMove',[{x:p.x-14,y:p.y-14,id:1}]);await touch('touchEnd',[]);
 await expect.poll(async()=>(await snapshot(page)).cursor).toBe(before.cursor+1);
 expect((await snapshot(page)).settings.quad[4]).toBeLessThan(before.settings.quad[4]);
 await page.locator('#zoomIn').click();await page.locator('#zoomIn').click();await page.locator('#panView').click();
 await page.locator('#canvasScroll').scrollIntoViewIfNeeded();const v=await page.locator('#canvasScroll').boundingBox(),px=v.x+v.width*.6,py=v.y+v.height*.6;
 await touch('touchStart',[{x:px,y:py,id:1}]);await touch('touchMove',[{x:px-40,y:py-40,id:1}]);await touch('touchEnd',[]);
 await expect.poll(()=>page.locator('#canvasScroll').evaluate(c=>c.scrollLeft)).toBeGreaterThan(0);
});


test('work surfaces suppress native selection and callouts while corner editing remains available',async({page})=>{
 await photo(page);
 for(const id of ['canvas','beforeCanvas']){
  const surface=page.locator('#'+id);
  await expect(surface).toHaveCSS('user-select','none');
  // The Linux WebKit runner does not implement iOS-only touch callouts.
  if(await page.evaluate(()=>CSS.supports('-webkit-touch-callout','none')))await expect(surface).toHaveCSS('-webkit-touch-callout','none');
  for(const type of ['selectstart','dragstart','contextmenu'])expect(await surface.evaluate((el,type)=>el.dispatchEvent(new Event(type,{bubbles:true,cancelable:true})),type)).toBe(false);
 }
 // Suppression is scoped to the image, so page text can still be selected/copied.
 expect(await page.locator('#cellSummary').evaluate(el=>el.dispatchEvent(new Event('selectstart',{bubbles:true,cancelable:true})))).toBe(true);
 const before=await snapshot(page),p=await corner(page);
 await page.mouse.dblclick(p.x,p.y);
 await page.mouse.move(p.x,p.y);await page.mouse.down();await page.mouse.move(p.x-16,p.y-16,{steps:6});await page.mouse.up();
 await expect.poll(async()=>(await snapshot(page)).cursor).toBe(before.cursor+1);
 expect(await page.evaluate(()=>getSelection().isCollapsed)).toBe(true);
});
