import test from 'node:test';
import assert from 'node:assert/strict';
import {assetBuildId} from '../scripts/build-id.mjs';

test('published content identifies builds even when the app version stays the same',()=>{
 const assets=[['version',Buffer.from('0.2.3')],['app.js',Buffer.from('first')]];
 const id=assetBuildId(assets);
 assert.match(id,/^[a-f0-9]{16}$/);
 assert.equal(assetBuildId([...assets].reverse()),id);
 assert.notEqual(assetBuildId([assets[0],['app.js',Buffer.from('second')]]),id);
 assert.notEqual(assetBuildId([assets[0],['other.js',assets[1][1]]]),id);
 assert.notEqual(assetBuildId([...assets,['worker.js',Buffer.from('worker')]]),id);
 assert.notEqual(assetBuildId([['a',Buffer.from('bc')]]),assetBuildId([['ab',Buffer.from('c')]]));
});
