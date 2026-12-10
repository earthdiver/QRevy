import {createHash} from 'node:crypto';

/** Fingerprint published contents, including paths, independently of the app version or Git. */
export function assetBuildId(assets){
 const hash=createHash('sha256');
 for(const [name,bytes] of [...assets].sort(([a],[b])=>a<b?-1:a>b?1:0)){
  hash.update(JSON.stringify([name,bytes.length]));hash.update(bytes);
 }
 return hash.digest('hex').slice(0,16);
}
