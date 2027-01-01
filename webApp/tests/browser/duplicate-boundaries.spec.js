import {test,expect} from '@playwright/test';

test('quick repair verifies overlapping detections of one damaged QR',async({page})=>{
 await page.goto('/');await expect(page.locator('#textImport')).toBeEnabled();
 const result=await page.evaluate(async()=>{
  const {execute}=await import('/engine/js/engine.js');
  const text='Duplicate boundary recovery with evidence';
  const rows=JSON.parse(execute({action:'demo',text,damage:false})).text.split('\n');
  const n=rows.length,pitch=8,margin=32,width=n*pitch+2*margin;
  const pixels=new Uint32Array(width*width).fill(0xffffff);
  for(let y=0;y<n;y++)for(let x=0;x<n;x++)if(rows[y][x]==='1')
   for(let dy=0;dy<pitch;dy++)for(let dx=0;dx<pitch;dx++)pixels[(margin+y*pitch+dy)*width+margin+x*pitch+dx]=0;
  // Independently generated damage; the original uploaded image is never a test fixture.
  for(let y=margin+(n-8)*pitch;y<width;y++)for(let x=margin+(n-8)*pitch;x<width;x++)pixels[y*width+x]=0;
  const end=margin+n*pitch,a=[margin,margin,end,margin,end,end,margin,end],b=[...a];b[4]+=4;b[5]+=4;
  const outcomes=[];
  try{
   for(const boundaries of [[...a,...b],[...b,...a]]){
    // Finished computations are kept per image, so each order needs an image of its own.
    pixels[0]--;
    globalThis.qrevyNativeScan=()=>({boundaries,decoded:null});
    const r=JSON.parse(execute({action:'quickRecoverImage',width,height:width,pixels,settings:{version:1},diagnostics:true}));
    outcomes.push({automatic:r.automatic,text:r.candidates?.[r.automatic?.selectedIndex]?.text});
   }
  }finally{delete globalThis.qrevyNativeScan;}
  return {text,outcomes};
 });
 for(const outcome of result.outcomes){
  expect(outcome.automatic.failureReason).toBeNull();
  expect(outcome.automatic.selectedIndex).toBeGreaterThanOrEqual(0);
  expect(outcome.automatic.report).toContain('NATIVE_GROUPING: singleSymbol=true');
  expect(outcome.automatic.report).toContain('UNIQUE_VERIFIED_CANDIDATE');
  expect(outcome.text).toBe(result.text);
 }
});
