import {readFileSync} from 'node:fs';
import test from 'node:test';import assert from 'node:assert/strict';import {readFile} from 'node:fs/promises';
import {execute} from '../web/engine/js/engine.js';
import {packQrr,unpackQrr} from '../web/qrr.js';
import {CURRENT_QRR_VERSION} from '../web/qrr-format.js';
import {currentQrrVersion} from '../scripts/qrr-format.mjs';
const run=r=>{const result=JSON.parse(execute(r));if(result.error)throw new Error(result.error);return result;};
const recover=(m,settings={})=>run({action:'recover',matrix:m,settings:{version:(m.text.split('\n').length-17)/4,list:0,...settings}});
test('QRR version limits match the codec and reject unsupported headers',async()=>{
 assert.equal(CURRENT_QRR_VERSION,await currentQrrVersion());
 const matrix=run({action:'demo',damage:false});
 const encoded=run({action:'qrrEncode',id:'version-boundary',history:JSON.stringify([{label:'Input',matrix,source:matrix,settings:{version:(matrix.text.split('\n').length-17)/4}}]),cursor:0});
 assert.equal(encoded.version,CURRENT_QRR_VERSION);
 for(const version of [23,CURRENT_QRR_VERSION])assert.equal((await unpackQrr(await packQrr({...encoded,version}))).version,version);
 for(const version of [22,CURRENT_QRR_VERSION+1])await assert.rejects(unpackQrr(await packQrr({...encoded,version})),/QRR/);
});
test('folded Finder placement is a rejected operation rather than an engine error',()=>{
 const width=280,pixels=Array(width*width).fill(0xffffff);
 for(let row=0;row<70;row++)for(let column=0;column<70;column++){
  const moduleRow=Math.floor(row/10),moduleColumn=Math.floor(column/10);
  if(moduleRow===0||moduleRow===6||moduleColumn===0||moduleColumn===6||(moduleRow>=2&&moduleRow<=4&&moduleColumn>=2&&moduleColumn<=4))pixels[(8+row)*width+10+column]=0;
 }
 for(const finders of [[1,30,40,3,40,180],[1,180,40,3,40,30]]){
  const settings={version:1,lmEnabled:false,quad:[10,10,210,10,210,210,10,210],finders};
  const result=run({action:'finder',width,height:width,pixels,settings,alignGrid:true,gridAssigned:true,role:0,x:45,y:43});
  assert.equal(result.placementRejected,true);assert.equal(result.confirmed,false);assert.equal(result.quad,null);
 }
});
test('first Finder search ignores the provisional grid pitch until orientation is assigned',()=>{
 const width=300,pixels=new Uint32Array(width*width).fill(0xffffff);
 for(let row=0;row<42;row++)for(let column=0;column<42;column++){
  const moduleX=Math.floor(column/6),moduleY=Math.floor(row/6);
  if(moduleX===0||moduleX===6||moduleY===0||moduleY===6||(moduleX>=2&&moduleX<=4&&moduleY>=2&&moduleY<=4))pixels[(row+60)*width+column+60]=0;
 }
 const request={action:'finder',width,height:width,pixels,settings:{version:1,quad:[30,30,270,30,270,270,30,270],assigned:true,automatic:false,black:96,white:160},x:80.5,y:80.5,alignGrid:true,role:0,gridAssigned:false};
 const found=run(request);assert.equal(found.confirmed,true);assert.ok(Math.hypot(found.x-80.5,found.y-80.5)<1);assert.equal(found.needsConfirmation,false);
 assert.equal(run({...request,gridAssigned:true}).confirmed,false);
});
test('an interior tap on a partial Finder keeps its location separate from confirmation',()=>{
 const width=170,pixels=new Uint32Array(width*width).fill(0xffffff);
 for(let y=70;y<=99;y++)for(let x=70;x<=99;x++)pixels[y*width+x]=0;
 const result=run({action:'finder',width,height:width,pixels,x:84.5,y:84.5,
  settings:{version:1,automatic:false,black:96,white:160}});
 assert.equal(result.confirmed,true);assert.equal(result.tapOnFinder,true);assert.equal(result.needsConfirmation,true);
 assert.ok(Math.hypot(result.x-84.5,result.y-84.5)<.1);
});
test('QRR preserves and clears unmeasured Finder roles across re-export',()=>{
 const matrix=run({action:'demo',damage:false}),version=(matrix.text.split('\n').length-17)/4;
 for(const role of [0,1,3]){
  const settings={version,assigned:true,quad:[10,10,210,10,210,210,10,210],visibleFinderRole:role,finders:[1,100,20]};
  const raw=run({action:'qrrEncode',id:'unmeasured-role',history:JSON.stringify([{label:'Role',matrix,source:matrix,settings}]),cursor:0});
  const session=run({action:'qrrDecode',...raw});assert.equal(session.history[0].settings.visibleFinderRole,role);
  session.history[0].settings.visibleFinderRole=null;
  const updated=run({action:'qrrEncode',...session,history:JSON.stringify(session.history)});
  assert.equal(run({action:'qrrDecode',...updated}).history[0].settings.visibleFinderRole,null);
 }
});
for(const [text,encoding] of [['日本語のQR復元テスト','UTF-8'],['漢字東京','Shift_JIS'],['QRevy · proof','ISO-8859-1'],['中文测试','GB2312'],['中文𠮷😀','GB18030'],['HELLO WORLD','UTF-8'],['1234567890','UTF-8']])test(`damaged QR round trip: ${text} (${encoding})`,()=>{
 const clean=run({action:'demo',text,encoding,damage:false}),damaged=run({action:'demo',text,encoding,damage:true});
 const r=recover(damaged);assert.ok(r.candidates.some(c=>c.text===text));assert.equal(r.candidates.find(c=>c.text===text).matrix.text,clean.text);assert.ok(Object.keys(r.candidates[0].trace).length>0);
});
test('strict text parsing rejects malformed input',()=>{for(const text of ['','?'.repeat(21),'0'.repeat(21)+'\n','1'.repeat(21)+'\r'+Array(20).fill('1'.repeat(21)).join('\n')])assert.throws(()=>run({action:'parse',text}));});
test('hard manual pins reject a contradictory correction',()=>{
 const m=run({action:'demo',damage:false,text:'FIXED PIN'}),rows=m.text.split('\n'),n=rows.length;
 const x=n-1,y=n-1,i=y*n+x;rows[y]=rows[y].slice(0,x)+(rows[y][x]==='1'?'0':'1');m.text=rows.join('\n');m.sources=m.sources.slice(0,i)+'1'+m.sources.slice(i+1);
 assert.equal(recover(m).candidates.length,0);assert.ok(recover(m,{lockManual:false}).candidates.some(c=>c.text==='FIXED PIN'));
});
test('explicit ECC and mask are enforced',()=>{const m=run({action:'demo',damage:false}),r=recover(m),c=r.candidates[0];assert.ok(recover(m,{ecc:c.ecc,mask:c.mask}).candidates.length);assert.equal(recover(m,{ecc:c.ecc,mask:(c.mask+1)%8,formatLimitMode:'EXACT',dataLimitMode:'EXACT'}).candidates.length,0);});
for(const [name,text] of [['bullet','QRevy app: recovered QR.'],['priority','QRevy repaired.']])test(`upstream ${name} regression`,{timeout:180000},async()=>{
 const input=await readFile(new URL(`./fixtures/${name}-before.txt`,import.meta.url),'utf8'),expected=(await readFile(new URL(`./fixtures/${name}-after.txt`,import.meta.url),'utf8')).trim();
 const m=run({action:'parse',text:input});const r=recover(m,{single:true,list:1});const c=r.candidates.find(c=>c.text===text);assert.ok(c,JSON.stringify(r).slice(0,1000));assert.equal(c.matrix.text,expected);
});
test('current QRR round trip and checksum tampering',async()=>{
 const m=run({action:'demo',damage:false}),history=[{label:'Imported fixture',matrix:m,source:m,settings:{version:(m.text.split('\n').length-17)/4}}];
 const raw=run({action:'qrrEncode',id:'test-session',history:JSON.stringify(history),cursor:0});
 assert.equal(raw.version,CURRENT_QRR_VERSION);
 const blob=await packQrr(raw),decoded=await unpackQrr(blob),session=run({action:'qrrDecode',...decoded});assert.equal(session.history[0].matrix.text,m.text);assert.equal(session.id,'test-session');
 const bytes=new Uint8Array(await blob.arrayBuffer());bytes[20]^=1;await assert.rejects(()=>unpackQrr(new Blob([bytes])));
});
test('QRR re-export retains edited unknown-region choices and photographic source in new history',()=>{
 const matrix=run({action:'demo',damage:false}),version=(matrix.text.split('\n').length-17)/4;
 const initial={version,colorUnknown:false,uniformUnknown:false,colorClusters:[5000,1000,1000,1000],photographicSource:true};
 const raw=run({action:'qrrEncode',id:'color-settings',history:JSON.stringify([{label:'Original',matrix,source:matrix,settings:initial}]),cursor:0});
 const session=run({action:'qrrDecode',...raw});
 const changed=structuredClone(session.history[0]);
 Object.assign(changed.settings,{colorUnknown:true,uniformUnknown:true,colorClusters:[4000,500,500,500],photographicSource:false});
 changed.label='Changed color settings';session.history.push(changed);session.cursor=1;
 const encoded=run({action:'qrrEncode',...session,history:JSON.stringify(session.history)});
 const restored=run({action:'qrrDecode',...encoded});
 assert.equal(restored.cursor,1);
 for(const [index,expected] of [initial,changed.settings].entries()){
  const actual=restored.history[index].settings;
  assert.equal(actual.colorUnknown,expected.colorUnknown);
  assert.equal(actual.uniformUnknown,expected.uniformUnknown);
  assert.deepEqual(actual.colorClusters,expected.colorClusters);
  assert.equal(actual.photographicSource,expected.photographicSource);
 }
});
test('unlocked imported QRR retains neighborhood search history through re-export',async()=>{
 const decoded=await unpackQrr(new Blob([await readFile(new URL('./fixtures/unlocked-corners.qrr',import.meta.url))]));
 const session=run({action:'qrrDecode',...decoded});
 for(const neighborhood of [true,false]){
  const h=structuredClone(session.history.at(-1));h.settings.neighborhood=neighborhood;
  session.history.push(h);session.cursor=session.history.length-1;
 }
 const encoded=run({action:'qrrEncode',...session,history:JSON.stringify(session.history)});
 const restored=run({action:'qrrDecode',...await unpackQrr(await packQrr(encoded))});
 assert.equal(restored.cursor,session.cursor);
 assert.deepEqual(restored.history.map(h=>h.settings.neighborhood),session.history.map(h=>h.settings.neighborhood));
 assert.deepEqual(restored.history.map(h=>h.matrix),session.history.map(h=>h.matrix));
});
test('source image sampling uses the original geometry and thresholds',()=>{
 const m=run({action:'demo',damage:false,text:'SAMPLE'}),rows=m.text.split('\n'),n=rows.length,unit=6,w=(n+8)*unit,pixels=new Uint32Array(w*w).fill(0xffffff);
 for(let y=0;y<n;y++)for(let x=0;x<n;x++)if(rows[y][x]==='1')for(let py=0;py<unit;py++)for(let px=0;px<unit;px++)pixels[((y+4)*unit+py)*w+(x+4)*unit+px]=0;
 const a=4*unit+(unit-1)/2,b=(n+3)*unit+(unit-1)/2;
 const r=run({action:'sample',width:w,height:w,pixels,settings:{version:(n-17)/4,quad:[a,a,b,a,b,b,a,b],automatic:true}});assert.equal(r.matrix.text,m.text);assert.equal(recover(r.matrix).candidates[0].text,'SAMPLE');
});
for(let version=23;version<=34;version++)test(`QRR schema ${version}: retain image-only snapshots without inventing observations`,async()=>{
 const chunks=[];const i32=n=>{const b=Buffer.alloc(4);b.writeInt32BE(n);chunks.push(b);};const i64=n=>{const b=Buffer.alloc(8);b.writeBigInt64BE(BigInt(n));chunks.push(b);};const utf=s=>{const b=Buffer.from(s);const n=Buffer.alloc(2);n.writeUInt16BE(b.length);chunks.push(n,b);};
 utf('image-only');i64(123);i32(1);i32(0);i32(1);utf('history');i64(123);i32(0);utf('Image only');utf('');chunks.push(Buffer.from([0,0,0]));i32(-1);chunks.push(Buffer.from(version>=27?[0,0,0,0]:[0,0,0]));
 const raw=Buffer.concat(chunks).toString('base64');const session=run({action:'qrrDecode',raw,version});assert.equal(session.history[0].imageOnly,true);assert.match(session.history[0].matrix.text,/^\?{21}\n/);
 const encoded=run({action:'qrrEncode',id:session.id,cursor:0,history:JSON.stringify(session.history),qrrRaw:raw,qrrVersion:version});const decoded=run({action:'qrrDecode',...encoded});assert.equal(decoded.history[0].imageOnly,true);
});

test('priority defaults to four, supports 4–14, preserves over-limit imports and blocks recovery',()=>{
 const source=run({action:'demo',text:'LIMIT',damage:false}),version=(source.text.split('\n').length-17)/4,settings={version,priorityLimit:4},allowed=run({action:'regions',matrix:source,settings}).allowed;
 const edit=(matrix,cells,settings)=>run({action:'edit',matrix,source,settings,cells,value:'*'});
 const four=edit(source,allowed.slice(0,4),settings);assert.equal((four.text.match(/\*/g)||[]).length,4);
 assert.throws(()=>edit(four,[allowed[4]],settings),/4/);assert.equal((four.text.match(/\*/g)||[]).length,4);
 const five=edit(four,[allowed[4]],{...settings,priorityLimit:5});assert.throws(()=>recover(five,{priorityLimit:4}),/4/);
 const history=[{label:'limit',matrix:five,source,settings:{...settings,priorityLimit:5}}];const encoded=run({action:'qrrEncode',id:'limit',history:JSON.stringify(history),cursor:0});assert.equal(run({action:'qrrDecode',...encoded}).history[0].settings.priorityLimit,5);
});
test('priority rejects unassigned orientation, remainder and mixed ranges atomically',()=>{
 const source=run({action:'demo',text:'A'.repeat(30),damage:false}),n=source.text.split('\n').length,settings={version:(n-17)/4},allowed=run({action:'regions',matrix:source,settings}).allowed;
 const edit=(cells,extra={})=>run({action:'edit',matrix:source,source,settings:{...settings,...extra},cells,value:'*'});
 assert.throws(()=>edit([allowed[0]],{assigned:false}));assert.throws(()=>edit([allowed[0],0]));
 // Version 2 remainder bits are outside the codeword coordinate list.
 if(n===25){assert.ok(!allowed.includes(13*n));assert.throws(()=>edit([13*n]));}
 assert.equal((source.text.match(/\*/g)||[]).length,0);
});
test('source switching retains values, unknowns stay tentative, restoring removes priority',()=>{
 const source=run({action:'demo',text:'SOURCE',damage:false}),n=source.text.split('\n').length,settings={version:(n-17)/4},i=n*n-1;
 const edit=(matrix,value,kind)=>run({action:'edit',matrix,source,settings,cells:[i],value,kind});
 const fixed=edit(source,'source','1');assert.equal(fixed.sources[i],'1');const soft=edit(fixed,'source','5');assert.equal(soft.sources[i],'5');assert.equal(soft.text,source.text);
 const unknown=edit(soft,'?');assert.equal(unknown.sources[i],'5');assert.throws(()=>edit(unknown,'source','1'));
 const priority=edit(unknown,'*');assert.equal(edit(priority,'source','0').text,source.text);
});
test('QRR preserves image tone, rotation, perspective, Finder points and priority settings',()=>{
 const m=run({action:'demo',damage:false}),version=(m.text.split('\n').length-17)/4,settings={version,quad:[10,10,200,10,200,200,10,200],curved:true,warp:[0,0,0,0,0.1,1,0,0,0,0.1,0,1,0,0,0.1],brightness:12,contrast:-20,toneInvert:true,priorityLimit:7,finders:[0,30,30],imageOps:[{type:'rotate',angle:1.2},{type:'rectify',quad:[10,10,200,10,200,200,10,200],version}]};
 const encoded=run({action:'qrrEncode',id:'settings',history:JSON.stringify([{label:'settings',matrix:m,source:m,settings}]),cursor:0}),s=run({action:'qrrDecode',...encoded}).history[0].settings;
 assert.equal(s.brightness,12);assert.equal(s.contrast,-20);assert.equal(s.toneInvert,true);assert.equal(s.priorityLimit,7);assert.equal(s.imageOps.length,1);assert.equal(s.imageOps[0].type,'source');assert.ok(Math.abs(s.imageOps[0].legacyAngle-1.2)<1e-6);assert.deepEqual(s.finders,[0,30,30]);assert.deepEqual(s.warp,settings.warp);
});
test('QRR re-export preserves a source-only edit and the one-time retry flag',()=>{
 const m=run({action:'demo',damage:false}),version=(m.text.split('\n').length-17)/4,settings={version},raw=run({action:'qrrEncode',id:'provenance',history:JSON.stringify([{label:'base',matrix:m,source:m,settings}]),cursor:0}),session=run({action:'qrrDecode',...raw});
 const h=session.history[0],i=m.sources.length-1;h.matrix=run({action:'edit',matrix:h.matrix,source:h.source,settings,cells:[i],value:'source',kind:'1'});h.oneTimeSingleSegment=true;
 const encoded=run({action:'qrrEncode',...session,history:JSON.stringify(session.history)}),restored=run({action:'qrrDecode',...encoded}).history[0];assert.equal(restored.matrix.sources[i],'1');assert.equal(restored.oneTimeSingleSegment,true);
});
test('sampling treats a large uniform occlusion as unknown only when enabled',()=>{
 const matrix=run({action:'demo',damage:false}),rows=matrix.text.split('\n'),n=rows.length,pitch=6,margin=12,size=n*pitch+2*margin;
 const occluded=(x,y)=>x>=9&&x<=17&&y>=9&&y<=17;
 const pixels=new Uint32Array(size*size).map((_,i)=>{const x=Math.floor((i%size-margin)/pitch),y=Math.floor((Math.floor(i/size)-margin)/pitch);
  return x>=0&&y>=0&&x<n&&y<n&&!occluded(x,y)&&rows[y][x]==='1'?0:0xffffff;});
 const c=margin+pitch/2,e=c+(n-1)*pitch,settings={version:(n-17)/4,quad:[c,c,e,c,e,e,c,e],automatic:false,black:64,white:192,quietZone:false,polarity:'NORMAL'};
 const cells=r=>r.matrix.text.split('\n').flatMap((row,y)=>[...row].map((v,x)=>occluded(x,y)?v:null)).filter(v=>v!==null);
 const disabled=run({action:'sample',width:size,height:size,pixels,settings});assert.ok(cells(disabled).every(v=>v==='0'));
 const enabled=run({action:'sample',width:size,height:size,pixels,settings:{...settings,uniformUnknown:true}});assert.ok(cells(enabled).every(v=>v==='?'));
});
test('shift-sensitive modules are estimated from center brightness only when enabled and survive QRR re-export',()=>{
 const matrix=run({action:'demo',damage:false}),rows=matrix.text.split('\n'),n=rows.length,pitch=8,margin=16,shift=3,size=n*pitch+2*margin;
 // Draw modules about a third of a module away from the sampled grid; neighboring readings then change under small shifts.
 const pixels=new Uint32Array(size*size).map((_,i)=>{const x=Math.floor((i%size-margin-shift)/pitch),y=Math.floor((Math.floor(i/size)-margin-shift)/pitch);
  return x>=0&&y>=0&&x<n&&y<n&&rows[y][x]==='1'?0:0xffffff;});
 const c=margin+pitch/2,e=c+(n-1)*pitch,settings={version:(n-17)/4,quad:[c,c,e,c,e,e,c,e],automatic:false,black:64,white:192,quietZone:false,polarity:'NORMAL',photographicSource:true};
 const sample=enabled=>run({action:'sample',width:size,height:size,pixels,settings:{...settings,shiftSensitiveCells:enabled}}).matrix.text.split('\n');
 const before=sample(false),after=sample(true);
 assert.ok(before.some(row=>row.includes('?')));
 for(let y=0;y<n;y++)for(let x=0;x<n;x++)assert.equal(after[y][x],rows[y][x],`${x},${y}`);
 const history=[{label:'Original',matrix,source:matrix,settings:{version:settings.version,shiftSensitiveCells:false,localContrast:false}},
  {label:'Estimated',matrix,source:matrix,settings:{version:settings.version,shiftSensitiveCells:true,localContrast:true}}];
 const restored=run({action:'qrrDecode',...run({action:'qrrEncode',id:'shift-sensitive',history:JSON.stringify(history),cursor:1})});
 assert.deepEqual(restored.history.map(h=>h.settings.shiftSensitiveCells),[false,true]);
 assert.deepEqual(restored.history.map(h=>h.settings.localContrast),[false,true]);
});
test('local-contrast sampling reads cells under a strong lighting gradient only when enabled',()=>{
 const matrix=run({action:'demo',damage:false}),rows=matrix.text.split('\n'),n=rows.length,pitch=8,margin=16,size=n*pitch+2*margin;
 // Light falls off across the image, so light modules on the dark side fall below a fixed black limit.
 const pixels=new Uint32Array(size*size).map((_,i)=>{const px=i%size,x=Math.floor((px-margin)/pitch),y=Math.floor((Math.floor(i/size)-margin)/pitch);
  const light=Math.round((x>=0&&y>=0&&x<n&&y<n&&rows[y][x]==='1'?20:255)*(0.15+0.85*px/(size-1)));return light*0x010101;});
 const c=margin+pitch/2,e=c+(n-1)*pitch,settings={version:(n-17)/4,quad:[c,c,e,c,e,e,c,e],automatic:false,black:64,white:192,quietZone:false,polarity:'NORMAL'};
 const sample=enabled=>run({action:'sample',width:size,height:size,pixels,settings:{...settings,localContrast:enabled}}).matrix.text.split('\n');
 const wrong=(read)=>read.reduce((sum,row,y)=>sum+[...row].filter((v,x)=>v!=='?'&&v!==rows[y][x]).length,0);
 const unread=(read)=>read.reduce((sum,row)=>sum+[...row].filter(v=>v==='?').length,0);
 const before=sample(false),after=sample(true);
 assert.ok(wrong(before)+unread(before)>n*n/10);
 assert.equal(wrong(after),0);
 assert.ok(unread(after)<unread(before));
});
test('uniform occlusion sampling includes covered Finder modules in either polarity',()=>{
 const matrix=run({action:'demo',damage:false}),rows=matrix.text.split('\n'),n=rows.length,pitch=6,margin=12,size=n*pitch+2*margin;
 for(const inverted of [false,true]){
  const pixels=new Uint32Array(size*size).map((_,i)=>{
   const x=Math.floor((i%size-margin)/pitch),y=Math.floor((Math.floor(i/size)-margin)/pitch);
   let level=x>=0&&x<7&&y>=0&&y<7?150:(x>=0&&y>=0&&x<n&&y<n&&rows[y][x]==='1'?0:255);
   if(inverted)level=255-level;return level*0x010101;
  });
  const c=margin+pitch/2,e=c+(n-1)*pitch;
  const settings={version:(n-17)/4,quad:[c,c,e,c,e,e,c,e],automatic:false,black:64,white:100,quietZone:false,polarity:inverted?'INVERTED':'NORMAL'};
  const sample=enabled=>run({action:'sample',width:size,height:size,pixels,settings:{...settings,uniformUnknown:enabled}}).matrix.text.split('\n');
  const before=sample(false),after=sample(true);
  for(let y=0;y<n;y++)for(let x=0;x<n;x++)assert.equal(after[y][x],x<7&&y<7?'?':before[y][x],`${inverted} ${x},${y}`);
 }
});
test('sampling rounds luminance and classifies unknown colors from pre-adjustment RGB',()=>{
 const width=140,height=140,settings={version:1,quad:[10,10,110,10,110,110,10,110],automatic:false,black:0,white:1,quietZone:false};
 const rounded=run({action:'sample',width,height,pixels:new Uint32Array(width*height).fill(5),settings});assert.ok(rounded.matrix.text.replace(/\n/g,'').split('').every(c=>c==='0'));
 const colors=run({action:'sample',width,height,pixels:new Uint32Array(width*height).fill(0xffffff),originalPixels:new Uint32Array(width*height).fill(0xff0000),settings:{...settings,colorUnknown:true,colorClusters:[5324,8009,6720,500]}});assert.ok(colors.matrix.text.includes('?'));
});

test('quick repair retains its automatic policy through current QRR and replays the selected input',()=>{
 const matrix=run({action:'demo',text:'AUTOMATIC POLICY',damage:true});
 const r=run({action:'quickRecover',matrix,settings:{version:(matrix.text.split('\n').length-17)/4},firstRun:true});
 assert.equal(r.automatic.nextRetry,null);
 assert.ok(r.automatic.selectedIndex>=0);assert.equal(r.settings.uniformUnknown,false);
 const c=r.candidates[r.automatic.selectedIndex];assert.equal(c.text,'AUTOMATIC POLICY');
 const h={label:'Quick automatic repair',kind:'AUTO_RECOVERY',matrix:c.input,source:c.input,settings:c.settings,automaticScanAssumption:c.automaticScanAssumption,automaticScanListExtension:c.automaticScanListExtension,samplingInverted:c.samplingInverted};
 const encoded=run({action:'qrrEncode',id:'quick-policy',history:JSON.stringify([h]),cursor:0});assert.equal(encoded.version,CURRENT_QRR_VERSION);
 const restored=run({action:'qrrDecode',...encoded}).history[0];
 assert.equal(restored.automaticScanAssumption,h.automaticScanAssumption);assert.equal(restored.automaticScanListExtension,h.automaticScanListExtension);
 const replay=run({action:'recover',matrix:restored.matrix,settings:restored.settings,automaticScanAssumption:restored.automaticScanAssumption,automaticScanListExtension:restored.automaticScanListExtension,samplingInverted:restored.samplingInverted});
 assert.ok(replay.candidates.some(candidate=>candidate.text==='AUTOMATIC POLICY'));
});

test('automatic TXT repair accepts priority observations beyond the manual limit',()=>{
 const matrix=run({action:'demo',text:'PRIORITY AUTO',damage:false}),n=matrix.text.split('\n').length,settings={version:(n-17)/4};
 const allowed=run({action:'regions',matrix,settings}).allowed;
 const flat=matrix.text.replace(/\n/g,'').split('');for(const i of allowed.slice(0,15))flat[i]='*';
 matrix.text=Array.from({length:n},(_,y)=>flat.slice(y*n,(y+1)*n).join('')).join('\n');
 const result=run({action:'quickRecover',matrix,settings,firstRun:true,timeLimitMillis:1000});
 assert.equal(typeof result.automatic.selectedIndex,'number');
 assert.ok(result.candidates.every(c=>c.input&&c.settings));
 assert.throws(()=>recover(matrix),/4/);
});

test('old workspace LM geometry is discarded when Finder orientation is unassigned',()=>{
 const matrix=run({action:'demo',damage:false,text:'LEGACY LM'}),n=matrix.text.split('\n').length;
 const base=[4,4,n+3,4,n+3,n+3,4,n+3],applied=base.map(v=>v+.25);
 for(const assigned of [false,true]){
  const settings={version:(n-17)/4,quad:applied,assigned,lmEnabled:true,lmBaseQuad:base,lmAppliedQuad:applied};
  const encoded=run({action:'qrrEncode',id:'legacy-lm',cursor:0,history:JSON.stringify([{matrix,source:matrix,settings,label:'LM snapshot'}])});
  const decoded=run({action:'qrrDecode',...encoded}).history[0].settings;
  assert.equal(encoded.version,CURRENT_QRR_VERSION);assert.equal(decoded.lmEnabled,true);assert.equal(decoded.assigned,assigned);
  assert.deepEqual(decoded.lmAppliedQuad,assigned?applied:null);
  assert.deepEqual(decoded.quad,applied);
 }
});

test('malformed UTF-8 preserves following ASCII and the final replacement character',async()=>{
 const text=await readFile(new URL('./fixtures/malformed-utf8.txt',import.meta.url),'utf8');
 const result=recover(run({action:'parse',text}));
 assert.ok(result.candidates.some(c=>c.text==='\uFFFDH\uFFFD\u0006\uFFFD'),JSON.stringify(result.candidates.map(c=>c.text)));
});

test('image detection leaves unknown polarity automatic',()=>{
 const width=100,height=100;const r=run({action:'detect',width,height,pixels:Array(width*height).fill(0xffffff),settings:{}});
 assert.equal(r.confirmedPolarity,'UNKNOWN');assert.equal(r.polarity,'AUTO');
});
test('automatic image repair tries inverted polarity when no polarity was specified',()=>{
 const matrix=run({action:'demo',text:'AUTO POLARITY',damage:false}),rows=matrix.text.split('\n'),n=rows.length,pitch=8,width=(n+8)*pitch,pixels=Array(width*width).fill(0);
 for(let y=0;y<n;y++)for(let x=0;x<n;x++)if(rows[y][x]==='0')for(let dy=0;dy<pitch;dy++)for(let dx=0;dx<pitch;dx++)pixels[((y+4)*pitch+dy)*width+(x+4)*pitch+dx]=0xffffff;
 const first=4*pitch+(pitch-1)/2,last=first+(n-1)*pitch;
 const result=run({action:'quickRecoverImage',width,height:width,pixels,firstRun:true,settings:{version:(n-17)/4,quad:[first,first,last,first,last,last,first,last],assigned:false,automatic:false,black:64,white:192}});
 assert.ok(result.automatic.selectedIndex>=0);assert.equal(result.candidates[result.automatic.selectedIndex].text,'AUTO POLARITY');
 assert.equal(result.editorSettings.uniformUnknown,true);assert.equal(result.candidates[result.automatic.selectedIndex].settings.uniformUnknown,true);
});

test('failed automatic image repair keeps the uniform-region choice of detailed analysis',()=>{
 const width=64,pixels=new Uint32Array(width*width).fill(0xffffff);
 for(const uniformUnknown of [false,true]){
  const result=run({action:'quickRecoverImage',width,height:width,pixels,settings:{version:1,uniformUnknown},firstRun:true});
  assert.equal(result.automatic.selectedIndex,-1);assert.equal(result.editorSettings.uniformUnknown,uniformUnknown);
 }
});
test('detailed repair repeats a selected result that needs the wider error limit of automatic repair',()=>{
 const text='LIMIT OF AUTOMATIC REPAIR',matrix=run({action:'demo',damage:false,text}),rows=matrix.text.split('\n').map(row=>[...row]),n=rows.length;
 const total={25:44,29:70,33:100}[n]*8,wrong=Math.ceil(total*.06);
 // Consecutive bits in the two rightmost columns keep the errors in few codewords.
 for(let i=0;i<wrong;i++){const x=n-1-i%2,y=n-1-Math.floor(i/2);rows[y][x]=rows[y][x]==='1'?'0':'1';}
 matrix.text=rows.map(row=>row.join('')).join('\n');
 const quick=run({action:'quickRecover',matrix,settings:{version:(n-17)/4,automatic:false},firstRun:true});
 assert.equal(quick.candidates[quick.automatic.selectedIndex]?.text,text);
 assert.equal(recover(matrix).candidates.some(c=>c.text===text),false);
 assert.equal(quick.editorSettings.dataLimitMode,'MANUAL');assert.equal(quick.editorSettings.dataLimit,Math.ceil(total*.07));
 const again=run({action:'recover',matrix,settings:quick.editorSettings});
 assert.deepEqual(again.candidates.map(c=>c.text),[text]);
});
test('quick image repair starts without earlier center-brightness or corrected readings',()=>{
 const width=64,pixels=new Uint32Array(width*width).fill(0xffffff);
 const result=run({action:'quickRecoverImage',width,height:width,pixels,settings:{version:1,shiftSensitiveCells:true,localContrast:true},firstRun:true});
 assert.equal(result.automatic.selectedIndex,-1);
 for(const settings of [result.settings,result.retrySettings,result.editorSettings]){
  assert.equal(settings.shiftSensitiveCells,false);assert.equal(settings.localContrast,false);
 }
});

test('QRR correctable fixed cells become hard pins when corrections are disabled again',()=>{
 const matrix=run({action:'demo',damage:false,text:'QRR PIN'}),rows=matrix.text.split('\n'),n=rows.length,index=n*n-1;
 rows[n-1]=rows[n-1].slice(0,-1)+(rows[n-1].at(-1)==='1'?'0':'1');matrix.text=rows.join('\n');
 matrix.sources=matrix.sources.slice(0,index)+'6';
 const raw=run({action:'qrrEncode',id:'relocked-pin',cursor:0,history:JSON.stringify([{label:'Fixed but correctable',matrix,source:matrix,settings:{version:(n-17)/4,lockManual:false}}])});
 const session=run({action:'qrrDecode',...raw}),h=session.history[0];
 assert.equal(h.matrix.sources[index],'6');assert.equal(h.settings.lockManual,false);
 assert.ok(recover(h.matrix,{...h.settings,list:0,lockManual:false}).candidates.some(c=>c.text==='QRR PIN'));
 assert.equal(recover(h.matrix,{...h.settings,list:0,lockManual:true}).candidates.length,0);
 h.matrix.sources=h.matrix.sources.slice(0,index)+'5';
 assert.ok(recover(h.matrix,{...h.settings,list:0,lockManual:true}).candidates.some(c=>c.text==='QRR PIN'),'soft edits must remain correctable');
});

test('QRR export accepts long history descriptions without changing the history cursor',()=>{
 const matrix=run({action:'demo',damage:false}),settings={version:(matrix.text.split('\n').length-17)/4};
 for(const length of [1600,1601,16000]){
  const history=[{label:'Curved grid',detail:'格'.repeat(length),matrix,source:matrix,settings},{label:'Later edit',matrix,source:matrix,settings}];
  const encoded=run({action:'qrrEncode',id:'long-history',cursor:0,history:JSON.stringify(history)});
  const decoded=run({action:'qrrDecode',...encoded});
  assert.equal(decoded.history[0].detail,'格'.repeat(Math.min(length,1600)));
  assert.equal(decoded.history.length,2);assert.equal(decoded.cursor,0);
 }
});

test('automatic image repair returns cell hit-test coordinates matching each candidate geometry',()=>{
 const matrix=run({action:'demo',text:'GRID AUDIT',damage:false}),rows=matrix.text.split('\n'),n=rows.length,pitch=6,width=(n+8)*pitch,pixels=Array(width*width).fill(0xffffff);
 for(let y=0;y<n;y++)for(let x=0;x<n;x++)if(rows[y][x]==='1')for(let dy=0;dy<pitch;dy++)for(let dx=0;dx<pitch;dx++)pixels[((y+4)*pitch+dy)*width+(x+4)*pitch+dx]=0;
 const result=run({action:'quickRecoverImage',width,height:width,pixels,firstRun:true,settings:{version:(n-17)/4,assigned:false}});
 assert.ok(result.automatic.selectedIndex>=0);
 for(const candidate of result.candidates){
  const size=17+4*candidate.version,grid=candidate.settings.grid;
  assert.equal(grid.length,size*size);assert.ok(grid.every(p=>p.length===2&&p.every(Number.isFinite)));
  for(const [index,corner] of [[0,0],[size-1,1],[size*size-1,2],[size*(size-1),3]]){
   assert.ok(Math.hypot(grid[index][0]-candidate.quad[corner*2],grid[index][1]-candidate.quad[corner*2+1])<1e-6);
  }
 }
 assert.equal(result.settings.grid.length,result.input.text.split('\n').length**2);
});

function auditImage(text,{inverted=false,missingFinders=false,color=false}={}){
 const matrix=run({action:'demo',text,damage:false}),rows=matrix.text.split('\n'),n=rows.length,pitch=8,width=(n+8)*pitch;
 const pixels=new Uint32Array(width*width).fill(inverted?0:0xffffff);
 for(let y=0;y<n;y++)for(let x=0;x<n;x++){
  let rgb=(rows[y][x]==='1')!==inverted?0:0xffffff;
  if(missingFinders&&(x>=n-8&&y<9||x<9&&y>=n-8))rgb=0x808080;
  if(color&&x>=10&&x<14&&y>=10&&y<14)rgb=0xff0000;
  for(let dy=0;dy<pitch;dy++)for(let dx=0;dx<pitch;dx++)pixels[((y+4)*pitch+dy)*width+(x+4)*pitch+dx]=rgb;
 }
 const first=4*pitch+(pitch-1)/2,last=first+(n-1)*pitch;
 return {matrix,n,pitch,request:{width,height:width,pixels},settings:{version:(n-17)/4,quad:[first,first,last,first,last,last,first,last],assigned:true,automatic:false,black:64,white:192,lmEnabled:false,curved:false,list:0}};
}
test('detailed AUTO repair includes inverted polarity and retains the winning input',()=>{
 const {matrix,request,settings}=auditImage('INVERTED DETAIL',{inverted:true,missingFinders:true});
 const auto=run({action:'recoverImage',...request,matrix,settings:{...settings,polarity:'AUTO',confirmedPolarity:'UNKNOWN'}});
 const normal=run({action:'recoverImage',...request,matrix,settings:{...settings,polarity:'NORMAL'}});
 assert.equal(normal.candidates.length,0);assert.ok(auto.candidates.some(c=>c.text==='INVERTED DETAIL'));
 assert.ok(auto.candidates.every(c=>c.input));
});
test('tone refresh rechecks a surviving manually assigned inverted Finder',()=>{
 const {request,settings,pitch}=auditImage('MANUAL POLARITY',{inverted:true,missingFinders:true});
 const center=settings.quad[0]+3*pitch;
 const pixels=Array.from(request.pixels,rgb=>{const r=Math.min(255,(rgb>>16)+13),g=Math.min(255,((rgb>>8)&255)+13),b=Math.min(255,(rgb&255)+13);return (r<<16)|(g<<8)|b;});
 const result=run({action:'sample',...request,pixels,refreshPolarity:true,settings:{...settings,polarity:'AUTO',confirmedPolarity:'INVERTED',finders:[0,center,center],brightness:5}});
 assert.equal(result.confirmedPolarity,'INVERTED');assert.equal(result.matrix.text[0],'1');
});
test('tone refresh without assigned Finders keeps polarity without scanning the whole image',()=>{
 const {request,settings}=auditImage('TONE ONLY',{inverted:true});
 let scans=0;globalThis.qrevyNativeScan=()=>{scans++;return {boundaries:[],decoded:null};};
 try{
  const base={...request,refreshPolarity:true,settings:{...settings,polarity:'AUTO',confirmedPolarity:'INVERTED',finders:[]}};
  const brighter=run({...base,action:'sample'});
  assert.equal(brighter.confirmedPolarity,'INVERTED');assert.equal(brighter.matrix.text[0],'1');
  assert.equal(run({...base,action:'sample',toneInversionChanged:true}).confirmedPolarity,'NORMAL');
  assert.equal(run({...base,action:'sample',toneInversionChanged:true,settings:{...base.settings,confirmedPolarity:'UNKNOWN'}}).confirmedPolarity,'UNKNOWN');
  assert.equal(scans,0);
 }finally{delete globalThis.qrevyNativeScan;}
});
test('grid detection and LM refinement observe the stop request',()=>{
 const {request,settings}=auditImage('STOP DETECT');
 const stop=new Int32Array(1);Atomics.store(stop,0,1);
 assert.match(JSON.parse(execute({action:'detect',...request,stop})).error,/cancel/i);
 const shifted={...settings,quad:settings.quad.map((v,i)=>v+(i%2?2:-2)),lmEnabled:true};
 assert.equal(run({action:'refine',...request,settings:shifted}).refined,true);
 for(const action of ['refine','sample','curve','refineCurve'])assert.match(JSON.parse(execute({action,...request,settings:shifted,stop})).error,/cancel/i);
});
test('manual Finder alignment moves its grid center while preserving unassigned corners',()=>{
 const {request,settings,n,pitch}=auditImage('FINDER ALIGNMENT');
 const shifted={...settings,quad:settings.quad.map(v=>v-3)},center=settings.quad[0]+3*pitch;
 const before=run({action:'sample',...request,settings:shifted});
 const finder=run({action:'finder',...request,settings:shifted,x:center,y:center,alignGrid:true,role:0});
 assert.equal(finder.confirmed,true);assert.notDeepEqual(finder.quad,shifted.quad);
 const after=run({action:'sample',...request,settings:{...shifted,quad:finder.quad}});
 const point=after.grid[3*n+3];assert.ok(Math.hypot(point[0]-finder.x,point[1]-finder.y)<1e-6);
 for(const index of [n-1,(n-1)*n,n*n-1])for(let axis=0;axis<2;axis++)assert.ok(Math.abs(after.grid[index][axis]-before.grid[index][axis])<1e-6);
});
test('grid detection prefers Finder outlines only when asked',()=>{
 const {request}=auditImage('OUTLINES FIRST');
 const ordinary=run({action:'detect',...request});assert.notEqual(ordinary.source,'FINDER_OUTLINE');
 const outlines=run({action:'detect',...request,outlinesFirst:true});
 assert.equal(outlines.source,'FINDER_OUTLINE');
 // The outlines show the orientation, so the grid is ready for LM and curved correction.
 assert.equal(outlines.assigned,true);assert.equal(outlines.autoAssignedFinders.length,9);assert.equal(outlines.confirmedPolarity,'NORMAL');
 assert.equal(outlines.version,ordinary.version);
});
test('grid estimates share finished computations without changing each other',()=>{
 const target=auditImage('SHARED STEPS').request,other=auditImage('ANOTHER IMAGE').request;
 const orders=[false,true],detect=outlinesFirst=>run({action:'detect',...target,outlinesFirst});
 // Another image between two estimates discards what is shared, so these start from scratch.
 const fresh=orders.map(order=>{run({action:'detect',...other});return detect(order);});
 run({action:'detect',...other});
 run({action:'quickRecoverImage',...target,settings:{assigned:false},firstRun:true,timeLimitMillis:10000});
 assert.deepEqual(orders.map(detect),fresh);assert.deepEqual([...orders].reverse().map(detect).reverse(),fresh);
});
test('only detailed repair offers the one-time single-segment retry, and on the same image it succeeds',()=>{
 const matrix=run({action:'parse',text:readFileSync(new URL('./fixtures/retry-single.txt',import.meta.url),'utf8')});
 const rows=matrix.text.split('\n'),n=rows.length,pitch=10,margin=40,width=n*pitch+2*margin,pixels=new Uint32Array(width*width).fill(0xffffff);
 for(let y=0;y<n*pitch;y++)for(let x=0;x<n*pitch;x++){const cell=rows[Math.floor(y/pitch)][Math.floor(x/pitch)];pixels[(margin+y)*width+margin+x]=cell==='1'?0:cell==='0'?0xffffff:0x808080;}
 const a=margin+pitch/2,b=margin+(n-1)*pitch+pitch/2,common={version:(n-17)/4,list:0,ecc:'L',mask:0,dataLimitMode:'MANUAL',dataLimit:1};
 const request={action:'recoverImage',width,height:width,pixels,matrix,settings:{...common,quad:[a,a,b,a,b,b,a,b],assigned:true,confirmedPolarity:'NORMAL',black:60,white:200}};
 const checked=run(request);assert.equal(checked.retryAvailable,true);assert.equal(checked.candidates.length,0);
 assert.deepEqual(run({...request,settings:{...request.settings,single:true}}).candidates.map(c=>c.text),['qrevy-a']);
 for(const quick of [{action:'quickRecover',matrix},{action:'quickRecoverImage',width,height:width,pixels}])
  assert.equal(run({...quick,settings:common,unlimited:true}).retryAvailable,false);
});
test('settings saved with a grid classification still open',()=>{
 const {request}=auditImage('OLD SESSION'),detected=run({action:'detect',...request});
 const settings={version:detected.version,quad:detected.quad,assigned:detected.assigned,initialGrid:detected.initialGrid};
 const expected=run({action:'sample',...request,settings});
 for(const validation of ['VERIFIED','UNVERIFIED','MODIFIED'])
  assert.deepEqual(run({action:'sample',...request,settings:{...settings,unverifiedInitialGrid:validation==='UNVERIFIED',initialGrid:{...detected.initialGrid,validation}}}),expected);
});
test('quick image color clusters use original RGB after tone adjustments',()=>{
 const {request}=auditImage('COLOR',{color:true});
 const pixels=Array.from(request.pixels,rgb=>{const r=Math.min(255,(rgb>>16)+77),g=Math.min(255,((rgb>>8)&255)+77),b=Math.min(255,(rgb&255)+77);return (r<<16)|(g<<8)|b;});
 const adjusted={...request,pixels,originalPixels:request.pixels};
 const detected=run({action:'detect',...adjusted});
 const quick=run({action:'quickRecoverImage',...adjusted,settings:{brightness:30,assigned:false},firstRun:true,timeLimitMillis:10000});
 assert.ok(detected.colorClusters.length>0);assert.deepEqual(quick.settings.colorClusters,detected.colorClusters);
 const s=quick.candidates[0]?.settings||quick.settings;
 const sampled=run({action:'sample',...adjusted,settings:{...s,colorUnknown:true}});
 assert.equal(sampled.matrix.text.split('\n')[11][11],'?');
});

for(const text of ['😀','𠮷','A😀','😀A','日本語😀','日本語😀x'])test(`UTF-16BE preserves the complete payload: ${text}`,()=>{
 const matrix=run({action:'demo',text,encoding:'UTF-16BE',damage:false});
 assert.ok(recover(matrix).candidates.some(c=>c.text===text));
});

test('editing a restored QRR preserves recovered cells outside the selection',()=>{
 const clean=run({action:'demo',text:'RESTORED',damage:false}),source=run({action:'demo',text:'RESTORED',damage:true});
 const matrix={...clean,sources:'2'.repeat(clean.sources.length)},version=(matrix.text.split('\n').length-17)/4;
 const raw=run({action:'qrrEncode',id:'restored-edit',cursor:0,history:JSON.stringify([{label:'Applied recovery',kind:'APPLY_RECOVERY',matrix,source,settings:{version}}])});
 const snapshot=run({action:'qrrDecode',...raw}).history[0],target=matrix.sources.length-1;
 const edit=(m,value,kind)=>run({action:'edit',matrix:m,source:snapshot.source,settings:snapshot.settings,cells:[target],value,kind});
 const changed=edit(snapshot.matrix,'?'),before=snapshot.matrix.text.replaceAll('\n',''),after=changed.text.replaceAll('\n','');
 assert.equal(after.slice(0,target),before.slice(0,target));assert.equal(after[target],'?');
 assert.equal(changed.sources.slice(0,target),snapshot.matrix.sources.slice(0,target));
 const restored=edit(changed,'source','0');
 assert.equal(restored.text.replaceAll('\n','')[target],source.text.replaceAll('\n','')[target]);
 assert.equal(restored.text.replaceAll('\n','').slice(0,target),before.slice(0,target));
 const fixed=edit(snapshot.matrix,'source','1');
 assert.equal(fixed.text,snapshot.matrix.text);assert.equal(fixed.sources[target],'1');
 const unchanged=edit(snapshot.matrix,before[target]);assert.deepEqual(unchanged,snapshot.matrix);
});

test('malformed Shift_JIS payload retains the following ASCII space',async()=>{
 // ECI 20, BYTE payload 82 20 48 69, with valid QR error correction.
 const text=await readFile(new URL('./fixtures/malformed-shift-jis.txt',import.meta.url),'utf8');
 const matrix=run({action:'parse',text});
 assert.equal(recover(matrix).candidates[0].text,'\uFFFD Hi');
});

test('QRR source transforms preserve perspective, correction preferences and legacy reference angles',()=>{
 const matrix=run({action:'demo',damage:false}),version=(matrix.text.split('\n').length-17)/4;
 for(const legacyAngle of [null,15,-30])for(const quad of [null,[10,20,200,10,210,220,20,200]]){
  const imageOps=[{type:'source',angle:35,quad,version,legacyAngle}];
  const settings={version,imageOps,lmEnabled:true,curved:true,finders:[0,35,40]};
  const encoded=run({action:'qrrEncode',id:'source-transform',history:JSON.stringify([{matrix,source:matrix,settings}]),cursor:0});
  const decoded=run({action:'qrrDecode',...encoded}).history[0].settings;
  assert.deepEqual(decoded.imageOps,imageOps.map(op=>({...op,...(legacyAngle!=null?{legacyRaster:'android'}:{})})));assert.equal(decoded.lmEnabled,true);assert.equal(decoded.curved,true);assert.deepEqual(decoded.finders,settings.finders);
 }
});

for(const order of ['be','le'])test(`BOM-detected UTF-16 ${order} preserves a final supplementary character`,async()=>{
 const text=await readFile(new URL(`./fixtures/utf16-bom-${order}.txt`,import.meta.url),'utf8');
 const matrix=run({action:'parse',text});assert.ok(recover(matrix).candidates.some(c=>c.text==='😀'));
});

test('curve refinement ranks every candidate stably and sampling honors a planar preview',()=>{
 const matrix=run({action:'demo',damage:false,text:'CURVE RANKING'}),rows=matrix.text.split('\n'),n=rows.length,unit=6,width=(n+8)*unit;
 const pixels=new Uint32Array(width*width).fill(0xffffff);
 for(let y=0;y<n;y++)for(let x=0;x<n;x++)if(rows[y][x]==='1')for(let dy=0;dy<unit;dy++)for(let dx=0;dx<unit;dx++)pixels[((y+4)*unit+dy)*width+(x+4)*unit+dx]=0;
 const a=4*unit+(unit-1)/2,b=(n+3)*unit+(unit-1)/2,quad=[a,a,b,a,b,b,a,b],outside=quad.map(v=>v+width*2);
 const settings={version:(n-17)/4,quad:outside,previewQuad:quad,previewGeometryVersion:1,curved:true,automatic:false,black:96,white:160};
 const request={width,height:width,pixels,settings};
 assert.equal(run({...request,action:'sample'}).matrix.text,matrix.text);
 const candidates=[{quad:outside,warp:null},{quad,warp:null},{quad:quad.slice(),warp:null}];
 const refined=run({...request,action:'refineCurve',settings:{...settings,previewQuad:outside},candidates,selected:0});
 assert.deepEqual(refined.order,[1,2,0]);
 assert.deepEqual(refined.quad,outside);assert.equal(refined.refined,true);
});

test('planar corrections survive QRR export and retain their sampling coordinates',()=>{
 const matrix=run({action:'demo',damage:false,text:'PLANAR SESSION'}),n=matrix.text.split('\n').length;
 const quad=[10,10,210,10,210,210,10,210],previewQuad=quad.map(v=>v+20);
 const settings={version:(n-17)/4,quad,previewQuad,previewGeometryVersion:1,curved:true,warp:null,lmEnabled:false,assigned:true,automatic:false,black:96,white:160};
 const request={action:'sample',width:260,height:260,pixels:new Uint32Array(260*260).fill(0xffffff)};
 const expected=run({...request,settings});
 assert.deepEqual(expected.grid[0],[30,30]);
 const encoded=run({action:'qrrEncode',id:'planar-roundtrip',cursor:0,history:JSON.stringify([{label:'Input',matrix,source:matrix,settings}])});
 const decoded=run({action:'qrrDecode',...encoded}).history[0].settings;
 assert.deepEqual(decoded.previewQuad,previewQuad);assert.equal(decoded.previewGeometryVersion,1);
 assert.deepEqual(decoded.quad,quad);assert.deepEqual(run({...request,settings:decoded}).grid,expected.grid);
 for(const legacy of [{...settings,previewGeometryVersion:null},{...settings,curved:false}]){
  assert.deepEqual(run({...request,settings:legacy}).grid[0],[10,10]);
  const raw=run({action:'qrrEncode',id:'inactive-preview',cursor:0,history:JSON.stringify([{label:'Input',matrix,source:matrix,settings:legacy}])});
  assert.equal(run({action:'qrrDecode',...raw}).history[0].settings.previewQuad,null);
 }
});

test('unassigned previews keep provisional thresholds and cached observations cannot retain edits or stale pixels',()=>{
 const {request,settings}=auditImage('PROVISIONAL');
 const pixels=Array.from(request.pixels,p=>p===0?0x6e6e6e:0x969696);
 const base={action:'sample',...request,pixels,settings:{...settings,assigned:false,automatic:true,provisionalBlack:96,provisionalWhite:160}};
 const result=run(base);assert.equal(result.black,96);assert.equal(result.white,160);
 assert.equal(result.matrix.text.replace(/[^01]/g,''),'');
 const classified=run({...base,settings:{...base.settings,automatic:false,black:120,white:140}});
 assert.ok(classified.matrix.text.includes('1'));assert.ok(classified.matrix.text.includes('0'));
 classified.matrix.text='mutated';assert.notEqual(run({...base,settings:{...base.settings,automatic:false,black:120,white:140}}).matrix.text,'mutated');
 const replaced=run({...base,pixels:new Uint32Array(pixels.length).fill(0xffffff)});
 assert.equal(replaced.matrix.text.includes('0'),true);assert.equal(replaced.matrix.text.includes('1'),false);
});
test('image-only threshold refresh preserves confirmed polarity',()=>{
 const {request,settings}=auditImage('THRESHOLDS');
 const result=run({action:'sample',...request,refreshThresholds:true,settings:{...settings,provisionalBlack:1,provisionalWhite:254,confirmedPolarity:'INVERTED'}});
 assert.equal(result.confirmedPolarity,'INVERTED');
 assert.notDeepEqual([result.provisionalBlack,result.provisionalWhite],[1,254]);
});
test('recovery publishes only validated interruption checkpoints and leaves normal completion intact',()=>{
 const matrix=run({action:'demo',damage:false,text:'Retained checkpoint'}),snapshots=[];
 globalThis.qrevyCheckpoint=value=>snapshots.push(value);
 try{
  const completed=recover(matrix);
  assert.ok(snapshots.length>0);
  const partial=snapshots.at(-1);assert.equal(partial.candidates[0].text,'Retained checkpoint');
  assert.deepEqual(partial.candidates[0].codewords,completed.candidates[0].codewords);
  assert.ok(partial.candidates[0].trace);assert.match(partial.summary,/中断|interrupted|未完了|incomplete/i);
  assert.equal(completed.candidates[0].text,'Retained checkpoint');
 }finally{delete globalThis.qrevyCheckpoint;}
});

test('candidate floods space slow interruption checkpoints without changing the completed result',()=>{
 // Most cells are unknown, so many valid payloads satisfy the remaining evidence.
 const rows=run({action:'demo',damage:false,text:'FLOOD'}).text.split('\n');
 const matrix=run({action:'parse',text:rows.map((row,y)=>[...row].map((c,x)=>(x*5+y*3)%5===0?c:'?').join('')).join('\n')});
 let checkpoints=0;
 globalThis.qrevyCheckpoint=()=>{checkpoints++;const until=Date.now()+200;while(Date.now()<until){}};
 try{
  const result=recover(matrix);
  assert.ok(result.candidates.length>10);assert.ok(result.candidates.some(c=>c.text==='FLOOD'));
  // Every new candidate would otherwise publish its own 200 ms checkpoint.
  assert.ok(checkpoints>=1&&checkpoints<result.candidates.length/2,`${checkpoints} checkpoints for ${result.candidates.length} candidates`);
 }finally{delete globalThis.qrevyCheckpoint;}
});

test('automatic search allowance excludes presenting retained candidates',()=>{
 const matrix=run({action:'demo',damage:false,text:'Checkpoint allowance'});let checkpoints=0;
 globalThis.qrevyCheckpoint=()=>{checkpoints++;const until=Date.now()+1200;while(Date.now()<until){}};
 try{
  const result=run({action:'quickRecover',matrix,settings:{version:(matrix.text.split('\n').length-17)/4,automatic:false},timeLimitMillis:1000});
  assert.equal(checkpoints,1);assert.equal(result.automatic.failureReason,null);assert.equal(result.automatic.selectedIndex,0);
 }finally{delete globalThis.qrevyCheckpoint;}
});


test('a curved reading with every cell decided passes its threshold to the editor and the history',()=>{
 const text='Pale cells on a gently bent symbol',rows=run({action:'demo',text,damage:false}).text.split('\n'),n=rows.length,pitch=8,width=(n+12)*pitch;
 const lift=(x,y)=>{const u=Math.min(1,Math.max(0,(x+.5)/n)),v=Math.min(1,Math.max(0,(y+.5)/n));return .8*Math.sin(Math.PI*u)*Math.sin(Math.PI*v);};
 // Data cells away from the function patterns; four of five are pale, between the automatic thresholds.
 const pale=(x,y)=>x!==6&&y!==6&&(x>8&&x<n-9||y>8&&y<n-9)&&(x*7+y*11+x*y)%5<4;
 const tone=(px,py)=>{const tx=(px+.5)/pitch-6.5,ty=(py+.5)/pitch-6.5;let x=tx,y=ty;for(let i=0;i<12;i++){const s=lift(x,y);x=tx-s;y=ty+s;}
  x=Math.floor(x+.5);y=Math.floor(y+.5);if(x<0||y<0||x>=n||y>=n)return 220;const dark=rows[y][x]==='1';return pale(x,y)?(dark?92:168):(dark?40:220);};
 const pixels=new Uint32Array(width*width).map((_,i)=>{const x=i%width,y=Math.floor(i/width);
  return Math.round((tone(x-.25,y-.25)+tone(x+.25,y-.25)+tone(x-.25,y+.25)+tone(x+.25,y+.25))/4)*0x010101;});
 const image={width,height:width,pixels},r=run({action:'quickRecoverImage',...image,firstRun:true,settings:{version:1,assigned:false},timeLimitMillis:60000});
 const c=r.candidates[r.automatic.selectedIndex];assert.equal(c?.text,text);
 for(const settings of [c.settings,r.editorSettings]){
  assert.equal(settings.automatic,false);assert.equal(settings.white,settings.black+1);
  assert.equal(settings.shiftSensitiveCells,true);assert.equal(settings.localContrast,true);assert.ok(settings.warp?.length);
  assert.equal(run({action:'sample',...image,settings}).matrix.text,c.input.text);
 }
 assert.equal(r.editorInput.text,c.input.text);assert.equal(r.retrySettings.automatic,true);
});

test('a selected inverted image result starts the editor from its grid and keeps QRR preferences separate',()=>{
 const matrix=run({action:'demo',text:'SEPARATE CONDITIONS',damage:false}),rows=matrix.text.split('\n'),n=rows.length,pitch=8,width=(n+8)*pitch;
 const pixels=Array(width*width).fill(0);
 for(let y=0;y<n;y++)for(let x=0;x<n;x++)if(rows[y][x]==='1')for(let dy=0;dy<pitch;dy++)for(let dx=0;dx<pitch;dx++)pixels[((y+4)*pitch+dy)*width+(x+4)*pitch+dx]=0xffffff;
 const first=35.5,last=first+(n-1)*pitch;
 const settings={version:(n-17)/4,quad:[first,first,last,first,last,last,first,last],assigned:false,confirmedPolarity:'UNKNOWN',polarity:'AUTO',automatic:false,black:64,white:192};
 const r=run({action:'quickRecoverImage',width,height:width,pixels,settings,firstRun:true,timeLimitMillis:10000});
 const c=r.candidates.find(c=>c.text==='SEPARATE CONDITIONS');assert.ok(c);
 assert.equal(c.settings.confirmedPolarity,'INVERTED');
 assert.equal(r.editorSettings.assigned,true);assert.equal(r.editorSettings.confirmedPolarity,'INVERTED');
 assert.deepEqual(r.editorSettings.quad,c.settings.quad);assert.equal(r.editorSettings.version,c.version);
 assert.equal(r.editorSettings.black,64);assert.equal(r.editorSettings.white,192);
 assert.equal(r.editorInput.text,c.input.text);
 // Retries still repeat the automatic input, and payload assumptions stay with the result.
 assert.equal(r.retrySettings.assigned,false);assert.equal(r.retrySettings.confirmedPolarity,'UNKNOWN');
 assert.equal(r.editorSettings.utf8,false);assert.equal(r.editorSettings.single,false);
 const history=[{label:'Automatic',matrix:r.editorInput,source:r.editorInput,settings:r.editorSettings,
  automaticScanAssumption:c.automaticScanAssumption,automaticScanListExtension:c.automaticScanListExtension,samplingInverted:c.samplingInverted,
  observation:{matrix:c.input,settings:c.settings},selection:{version:c.version,ecc:c.ecc,mask:c.mask,codewords:c.codewords}}];
 const encoded=run({action:'qrrEncode',id:'separate-conditions',history:JSON.stringify(history),cursor:0});
 const restored=run({action:'qrrDecode',...encoded}).history[0];
 assert.equal(restored.settings.assigned,true);assert.equal(restored.settings.confirmedPolarity,'INVERTED');
 assert.equal(restored.observation.settings.confirmedPolarity,'INVERTED');assert.equal(restored.observation.settings.assigned,true);
 assert.equal(restored.observation.matrix.text,c.input.text);
 const replay=run({action:'recover',matrix:restored.observation.matrix,settings:restored.observation.settings,automaticScanAssumption:restored.automaticScanAssumption,automaticScanListExtension:restored.automaticScanListExtension});
 assert.ok(replay.candidates.some(c=>c.text==='SEPARATE CONDITIONS'));
});
