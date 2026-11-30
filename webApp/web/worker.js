import { execute } from './engine/js/engine.js';
import {loadNativeScanner,cacheNativeScanner} from './native-boundaries.js';
// Initialize once, outside repair budgets. Queue requests arriving during initialization.
const ready=loadNativeScanner().then(detect=>{globalThis.qrevyNativeScan=cacheNativeScanner(detect);})
  .catch(error=>{console.warn('Native detector unavailable; using Java reading and verified geometry',error);});
let queue=ready;
self.onmessage=({data})=>{
  queue=queue.then(()=>{
    globalThis.qrevyCheckpoint=result=>self.postMessage({id:data.id,checkpoint:result});
    try{self.postMessage({id:data.id,result:JSON.parse(execute(data.request))});}
    catch(error){self.postMessage({id:data.id,error:String(error?.message||error)});}
    finally{delete globalThis.qrevyCheckpoint;}
  });
};
ready.then(()=>self.postMessage({ready:true}));
