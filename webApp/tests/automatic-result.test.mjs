import test from 'node:test';
import assert from 'node:assert/strict';
import {automaticResultPresentation} from '../web/automatic-result.js';

const present=(automatic,candidates=[],japanese=false)=>automaticResultPresentation({automatic,candidates,japanese,statusText:'Status'});

test('successful content is retained verbatim and can be copied, including empty text',()=>{
 for(const text of ['https://example.test/private?token=123\n秘密', '']) {
  const result=present({selectedIndex:0,nextRetry:null},[{text}]);
  assert.equal(result.title,'Recovery candidate found');
  assert.equal(result.message,[text,'Status'].filter(Boolean).join('\n\n'));
  assert.equal(result.copyVisible,true);
  assert.equal(result.copyEnabled,true);
  assert.equal(result.retryVisible,false);
 }
 assert.equal(present({selectedIndex:0},[{text:null}]).copyEnabled,false);
});

test('an unfinished adjusted or reduced image explains a bounded retry and retained candidates',()=>{
 const result=present({selectedIndex:-1,nextRetry:'EXTENDED',correctedRetryTimedOut:true},[{text:'retained'}]);
 assert.match(result.message,/adjusted or reduced image did not finish because it reached a time or work limit/);
 assert.match(result.message,/Review retained candidates/);
 assert.match(result.message,/up to 20 seconds/);
 assert.equal(result.retryLabel,'Retry with more time (20 seconds)');
 assert.equal(result.retryVisible,true);
 assert.equal(result.copyVisible,false);
 assert.equal(result.copyEnabled,false);
});

test('an unlimited retry retains the explanation of search and success constraints',()=>{
 const result=present({selectedIndex:-1,nextRetry:'UNLIMITED'});
 assert.match(result.message,/without time limits/);
 assert.match(result.message,/Search and memory limits, decoding conditions, and success criteria remain unchanged/);
 assert.equal(result.retryLabel,'Retry without time limits');
 assert.equal(result.retryVisible,true);
});

test('the view does not infer retries from a failure reason or corrected timeout',()=>{
 const result=present({selectedIndex:-1,failureReason:'TIME_LIMIT',correctedRetryTimedOut:true,nextRetry:null});
 assert.equal(result.retryVisible,false);
 assert.doesNotMatch(result.message,/Retry the same input/);
});

test('Japanese presentation retains the limit explanation and bounded retry label',()=>{
 const result=present({selectedIndex:-1,nextRetry:'EXTENDED',correctedRetryTimedOut:true},[],true);
 assert.equal(result.title,'簡易自動修復の結果');
 assert.match(result.message,/補正または縮小した画像での再試行は、時間または計算量の上限により/);
 assert.match(result.message,/最大20秒/);
 assert.equal(result.retryLabel,'時間枠を広げて再試行（20秒）');
});
