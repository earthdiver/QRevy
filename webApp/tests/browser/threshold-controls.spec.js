import {continueAfterOrdinaryReading} from './input-helpers.js';
import {openImageAdjustments} from './input-helpers.js';
import {test,expect} from '@playwright/test';
test.use({hasTouch:true});
const sample='tests/fixtures/clean.png';
test('threshold range and numeric controls stay paired through manual and automatic sampling',async({page})=>{
 await page.addInitScript(()=>localStorage.setItem('qrevy-automatic-repair','false'));
 await page.goto('/');await expect(page.locator('#imageImport')).toBeEnabled();
 await page.locator('#imageFile').setInputFiles(sample);
 await page.locator('#cropApply').click();await continueAfterOrdinaryReading(page);await expect(page.locator('#recover')).toBeEnabled();
 await page.locator('#imageSettings > summary').click();
 await expect(page.locator('#blackRange')).toHaveValue(await page.locator('#black').inputValue());
 await expect(page.locator('#whiteRange')).toHaveValue(await page.locator('#white').inputValue());
 await page.locator('#blackRange').scrollIntoViewIfNeeded();
 const rangeBox=await page.locator('#blackRange').boundingBox();
 await page.locator('#blackRange').tap({position:{x:Math.round(rangeBox.width*.75),y:rangeBox.height/2}});
 await expect(page.locator('#recover')).toBeEnabled();
 await expect(page.locator('#black')).toHaveValue(await page.locator('#blackRange').inputValue());
 expect(Number(await page.locator('#black').inputValue())).toBeGreaterThan(100);
 await expect(page.locator('#automatic')).not.toBeChecked();
 await page.locator('#black').fill('80');await page.locator('#black').blur();await expect(page.locator('#recover')).toBeEnabled();
 await expect(page.locator('#blackRange')).toHaveValue('80');await expect(page.locator('#automatic')).not.toBeChecked();
 await page.locator('#white').fill('81');await page.locator('#white').blur();await expect(page.locator('#recover')).toBeEnabled();
 // Native keyboard interaction exercises the range input's input/change sequence.
 await page.locator('#blackRange').focus();await page.keyboard.press('End');await expect(page.locator('#recover')).toBeEnabled();
 await expect(page.locator('#black')).toHaveValue('254');await expect(page.locator('#white')).toHaveValue('255');await expect(page.locator('#whiteRange')).toHaveValue('255');
 await page.locator('#whiteRange').focus();await page.keyboard.press('Home');await expect(page.locator('#recover')).toBeEnabled();
 await expect(page.locator('#white')).toHaveValue('1');await expect(page.locator('#black')).toHaveValue('0');await expect(page.locator('#blackRange')).toHaveValue('0');
 await page.locator('#black').fill('96');await page.locator('#black').blur();await expect(page.locator('#recover')).toBeEnabled();
 await expect(page.locator('#whiteRange')).toHaveValue('97');
 await page.locator('#white').fill('160');await page.locator('#white').blur();await expect(page.locator('#recover')).toBeEnabled();
 await page.locator('#automatic').check();await expect(page.locator('#recover')).toBeEnabled();
 await expect(page.locator('#automatic')).toBeChecked();
 await expect(page.locator('#blackRange')).toHaveValue(await page.locator('#black').inputValue());
 await expect(page.locator('#whiteRange')).toHaveValue(await page.locator('#white').inputValue());
 await page.locator('#black').fill('255');await page.locator('#black').blur();
 await expect(page.locator('#toast')).toContainText('濃度閾値');
 expect(Number(await page.locator('#black').inputValue())).toBeLessThan(Number(await page.locator('#white').inputValue()));
 await expect(page.locator('#blackRange')).toHaveValue(await page.locator('#black').inputValue());
});

test('threshold labels honor Finder polarity and inverted numeric input uses image intensities',async({page})=>{
 await page.addInitScript(()=>localStorage.setItem('qrevy-automatic-repair','false'));
 await page.goto('/');await expect(page.locator('#imageImport')).toBeEnabled();
 await page.locator('#imageFile').setInputFiles('tests/fixtures/clean.png');await page.locator('#cropApply').click();await continueAfterOrdinaryReading(page);await expect(page.locator('#recover')).toBeEnabled();await page.locator('#imageSettings > summary').click();
 await openImageAdjustments(page);await page.locator('#polarity').selectOption('INVERTED');await expect(page.locator('#recover')).toBeEnabled();
 await expect(page.locator('#blackLabel')).toContainText('画像の暗部');
 await expect(page.locator('#black')).toHaveValue(await page.locator('#blackRange').inputValue());
 // Invert the imported image before Finder detection, without copying the source file.
 await page.locator('#imageFile').setInputFiles('tests/fixtures/clean.png');await page.locator('#cropInvert').check();await page.locator('#cropApply').click();await continueAfterOrdinaryReading(page);await expect(page.locator('#recover')).toBeEnabled();
 if(!await page.locator('#imageSettings').evaluate(e=>e.open))await page.locator('#imageSettings > summary').click();
 await expect(page.locator('#blackLabel')).toContainText('画像の明部');
 await expect.poll(async()=>Number(await page.locator('#black').inputValue())+Number(await page.locator('#blackRange').inputValue())).toBe(255);
 await page.locator('#black').fill('180');await page.locator('#black').blur();await expect(page.locator('#recover')).toBeEnabled();
 await expect(page.locator('#blackRange')).toHaveValue('75');await expect(page.locator('#blackRange')).toHaveAttribute('aria-valuetext','180');await expect(page.locator('#blackLabel')).toContainText('180以上');
 await page.locator('#white').fill('80');await page.locator('#white').blur();await expect(page.locator('#recover')).toBeEnabled();
 await expect(page.locator('#whiteRange')).toHaveValue('175');await expect(page.locator('#whiteRange')).toHaveAttribute('aria-valuetext','80');await expect(page.locator('#whiteLabel')).toContainText('80以下');
 await openImageAdjustments(page);await page.locator('#polarity').selectOption('NORMAL');await expect(page.locator('#recover')).toBeEnabled();
 await expect(page.locator('#blackLabel')).toContainText('画像の明部');await expect(page.locator('#black')).toHaveValue('180');
 await page.locator('#black').fill('0');await page.locator('#black').blur();
 await expect(page.locator('#toast')).toContainText('QRの黒 > QRの白');await expect(page.locator('#black')).toHaveValue('180');
});

for(const input of ['mouse','touch'])test(`threshold thumbs keep tracking a native ${input} drag across live previews`,async({page,browserName})=>{
 test.skip(input==='touch'&&browserName!=='chromium','Native multi-event touch input requires CDP.');
 await page.addInitScript(()=>localStorage.setItem('qrevy-automatic-repair','false'));
 await page.goto('/');await expect(page.locator('#imageImport')).toBeEnabled();
 await page.locator('#imageFile').setInputFiles(sample);await page.locator('#cropApply').click();
 await continueAfterOrdinaryReading(page);await expect(page.locator('#recover')).toBeEnabled();
 await page.locator('#imageSettings > summary').click();
 for(const [key,value] of [['black','80'],['white','190']]){
  await page.locator('#'+key).fill(value);await page.locator('#'+key).blur();await expect(page.locator('#recover')).toBeEnabled();
 }
 const cdp=input==='touch'?await page.context().newCDPSession(page):null;
 for(const [key,start,middle,end] of [['black',80,110,140],['white',190,215,240]]){
  const range=page.locator('#'+key+'Range');await range.scrollIntoViewIfNeeded();
  const box=await range.boundingBox(),min=Number(await range.getAttribute('min')),max=Number(await range.getAttribute('max'));
  const point=value=>({x:box.x+8+(box.width-16)*(value-min)/(max-min),y:box.y+box.height/2});
  const move=async value=>{const p=point(value);if(cdp)await cdp.send('Input.dispatchTouchEvent',{type:'touchMove',touchPoints:[{...p,id:1}]});else await page.mouse.move(p.x,p.y,{steps:4});};
  const p=point(start);
  if(cdp)await cdp.send('Input.dispatchTouchEvent',{type:'touchStart',touchPoints:[{...p,id:1}]});
  else{await page.mouse.move(p.x,p.y);await page.mouse.down();}
  try{
   await move(middle);
   await expect.poll(async()=>Number(await range.inputValue())).toBeGreaterThan(middle-10);
   // Wait for a preview to finish while the same finger/button remains down.
   await expect(page.locator('#recover')).toBeEnabled();
   await move(end);
   await expect.poll(async()=>Number(await range.inputValue())).toBeGreaterThan(end-10);
  }finally{
   if(cdp)await cdp.send('Input.dispatchTouchEvent',{type:'touchEnd',touchPoints:[]});else await page.mouse.up();
  }
  await expect(page.locator('#recover')).toBeEnabled();
  await expect(page.locator('#'+key)).toHaveValue(await range.inputValue());
 }
});
