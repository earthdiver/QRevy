import {test,expect} from '@playwright/test';
import {readFileSync} from 'node:fs';

// Place the clean fixture symbol on a white canvas of the given side, in the page's own encoder.
async function paddedFixture(page,side){
 const fixture=readFileSync('tests/fixtures/clean.png').toString('base64');
 const url=await page.evaluate(async({fixture,side})=>{
  const img=new Image();img.src='data:image/png;base64,'+fixture;await img.decode();
  const c=document.createElement('canvas');c.width=c.height=side;const cx=c.getContext('2d');cx.fillStyle='#fff';cx.fillRect(0,0,side,side);
  const s=side>=2000?4:1;cx.imageSmoothingEnabled=false;cx.drawImage(img,(side-img.width*s)/2,(side-img.height*s)/2,img.width*s,img.height*s);
  return c.toDataURL('image/png');
 },{fixture,side});
 return {name:`padded-${side}.png`,mimeType:'image/png',buffer:Buffer.from(url.split(',')[1],'base64')};
}
async function cropValues(page){return Promise.all(['cropX','cropY','cropW','cropH'].map(async id=>Number(await page.locator('#'+id).inputValue())));}
// Record every data-frame change in the page with the position of Crop and analyze at that moment, so a
// short detection state cannot pass unseen between expectation polls. With applyOnPending, Crop and
// analyze is clicked as soon as detection starts, while it is certainly still running.
async function recordFrames(page,applyOnPending=false){
 await page.evaluate(applyOnPending=>{
  const apply=()=>document.querySelector('#cropApply');
  window.cropApplyBox=()=>{const r=apply().getBoundingClientRect();return {x:r.x,y:r.y,width:r.width,height:r.height};};
  window.frameStates=[];
  new MutationObserver(records=>{
   const changes=records.filter(record=>record.target.matches('dialog.image-dialog'));
   changes.forEach((record,index)=>{
    const value=index+1<changes.length?changes[index+1].oldValue:record.target.dataset.frame;
    // Rewriting the current value is not a state change.
    if(value===(window.frameStates.at(-1)?.value??null))return;
    window.frameStates.push({value,box:window.cropApplyBox()});
    if(value==='pending' && applyOnPending)apply().click();
   });
  }).observe(document,{subtree:true,attributes:true,attributeOldValue:true,attributeFilter:['data-frame']});
 },applyOnPending);
}
async function frameStates(page){return page.evaluate(()=>window.frameStates);}
// Symbol detection runs after the content extent; wait until it has applied a frame or found none.
async function frameSettled(page){await expect(page.locator('dialog.image-dialog')).toHaveAttribute('data-frame',/^(applied|none)$/,{timeout:60000});return page.locator('dialog.image-dialog').getAttribute('data-frame');}

test.beforeEach(async({page})=>{
 await page.addInitScript(()=>localStorage.setItem('qrevy-automatic-repair','false'));
 await page.goto('/');
 await expect(page.locator('#imageImport')).toBeEnabled();
});

test('crop starts around the symbol and Select all still selects the whole image',async({page})=>{
 await page.locator('#imageFile').setInputFiles(await paddedFixture(page,900));
 await expect(page.locator('#cropApply')).toBeEnabled();
 expect(await frameSettled(page)).toBe('applied');
 await expect(page.locator('#cropFrameNotice')).toBeVisible();
 const [x,y,w,h]=await cropValues(page);
 // The 232-pixel fixture, a symbol with its four-cell quiet zone, is centered at 334..566; the
 // detected frame covers exactly that symbol and quiet zone, without the rest of the margin.
 for(const edge of [x,y])expect(Math.abs(edge-334)).toBeLessThanOrEqual(2);
 for(const edge of [x+w,y+h])expect(Math.abs(edge-566)).toBeLessThanOrEqual(2);
 await page.locator('#cropAll').click();
 expect(await cropValues(page)).toEqual([0,0,900,900]);
});

test('an image filled by the symbol starts with the whole image selected',async({page})=>{
 await page.locator('#imageFile').setInputFiles('tests/fixtures/clean.png');
 await expect(page.locator('#cropApply')).toBeEnabled();
 await frameSettled(page);
 expect(await cropValues(page)).toEqual([0,0,232,232]);
});

test('the detected frame does not replace a selection the user has started changing',async({page})=>{
 await page.locator('#imageFile').setInputFiles(await paddedFixture(page,900));
 await expect(page.locator('#cropApply')).toBeEnabled();
 await page.locator('#cropAll').click();
 await expect(page.locator('dialog.image-dialog')).toHaveAttribute('data-frame',/^(stopped|applied|none)$/);
 expect(await cropValues(page)).toEqual([0,0,900,900]);
});

test('applying while the frame is detected stops detection without restarting the engine worker',async({page})=>{
 await page.addInitScript(()=>{const Native=window.Worker;window.engineWorkers=0;window.Worker=class extends Native{constructor(url,options){super(url,options);if(String(url).endsWith('/worker.js'))window.engineWorkers++;}};});
 await page.reload();await expect(page.locator('#imageImport')).toBeEnabled();
 const before=await page.evaluate(()=>window.engineWorkers);
 const image=await paddedFixture(page,2000);
 await recordFrames(page,true);
 await page.locator('#imageFile').setInputFiles(image);
 await expect(page.locator('#cropApply')).not.toBeVisible({timeout:60000});
 await expect(page.locator('#recover')).toBeEnabled({timeout:60000});
 expect((await frameStates(page)).map(state=>state.value)).toEqual(['pending','stopped']);
 expect(await page.evaluate(()=>window.engineWorkers)).toBe(before);
});

test('applying the detected frame does not move Crop and analyze',async({page})=>{
 const image=await paddedFixture(page,2000);
 await recordFrames(page);
 await page.locator('#imageFile').setInputFiles(image);
 expect(await frameSettled(page)).toBe('applied');
 await expect(page.locator('#cropFrameNotice')).toBeVisible();await expect(page.locator('#cropDetected')).toBeVisible();
 const states=await frameStates(page);
 expect(states.map(state=>state.value)).toEqual(['pending','applied']);
 expect(await page.evaluate(()=>window.cropApplyBox())).toEqual(states[0].box);
});

test('Detected frame restores the frame fitted to the symbol',async({page})=>{
 await page.locator('#imageFile').setInputFiles(await paddedFixture(page,900));
 expect(await frameSettled(page)).toBe('applied');
 const detected=await cropValues(page);
 await page.locator('#cropX').fill('0');await page.locator('#cropX').dispatchEvent('change');
 expect((await cropValues(page))[0]).toBe(0);
 await page.locator('#cropDetected').click();
 expect(await cropValues(page)).toEqual(detected);
});

test('added margin does not lower the analysis resolution of the initial crop',async({page})=>{
 const widths=[];
 // Both sources stay within every device's decoding limit; only the white margin differs.
 for(const side of [2000,2600]){
  await page.locator('#imageFile').setInputFiles(await paddedFixture(page,side));
  await expect(page.locator('#cropApply')).toBeEnabled();
  await frameSettled(page);
  await page.locator('#cropApply').click();
  await expect(page.locator('#cropApply')).not.toBeVisible();
  await expect(page.locator('#canvas')).toHaveAttribute('data-image-width',/\d+/);
  widths.push(Number(await page.locator('#canvas').getAttribute('data-image-width')));
  await expect(page.locator('#recover')).toBeEnabled({timeout:60000});
 }
 // The 928-pixel symbol and its quiet zone fit the analysis size, so neither crop is reduced.
 expect(widths[0]).toBeLessThan(1800);
 expect(Math.abs(widths[0]-widths[1])).toBeLessThanOrEqual(widths[0]*.01);
});

test('all browsers decode large images at most 2600 pixels on the long side',async({page})=>{
 await page.locator('#imageFile').setInputFiles(await paddedFixture(page,3600));
 await expect(page.locator('#cropApply')).toBeEnabled();
 await page.locator('#cropAll').click();
 expect((await cropValues(page))[2]).toBe(1800);
});

test('fractional crop bounds and output dimensions match Android rounding',async({page})=>{
 const layouts=await page.evaluate(async()=>{
  const {analysisCropLayout}=await import('/image-tools.js');
  return [analysisCropLayout(2400,1597,[0,0,2400,1597],[0,0,2400,1597]),
   analysisCropLayout(2400,1597,[10.8,20.2,100.4,200.9],[0,0,2400,1597])];
 });
 expect(layouts[0]).toEqual({left:0,top:0,width:2400,height:1597,outputWidth:1800,outputHeight:1198});
 expect(layouts[1]).toEqual({left:10,top:20,width:101,height:201,outputWidth:76,outputHeight:151});
 const url=await page.evaluate(()=>{const canvas=document.createElement('canvas');canvas.width=2400;canvas.height=1597;const context=canvas.getContext('2d');context.fillStyle='#fff';context.fillRect(0,0,2400,1597);return canvas.toDataURL('image/png');});
 await page.locator('#imageFile').setInputFiles({name:'crop-rounding.png',mimeType:'image/png',buffer:Buffer.from(url.split(',')[1],'base64')});
 await page.locator('#cropApply').click();await expect(page.locator('#canvas')).toHaveAttribute('data-image-width','1800');
 await expect(page.locator('#canvas')).toHaveAttribute('data-image-height','1198');
});

// Reading is covered separately; these scenarios continue into the detailed editor.
test.beforeEach(async({page})=>{await page.addLocatorHandler(page.locator('#ordinaryDialog'),async()=>{await page.locator('#ordinaryDetailed').click();});});
