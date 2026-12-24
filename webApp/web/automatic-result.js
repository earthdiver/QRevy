// Present the engine's completion decision without changing retry or recovery policy.
export function automaticResultPresentation({automatic,candidates,statusText,japanese}) {
 const success=automatic.selectedIndex>=0, retry=automatic.nextRetry, ja=japanese;
 const selected=candidates[automatic.selectedIndex];
 const bounded=retry==='EXTENDED';
 const retryMessage=bounded
  ?(ja?'同じ入力・格子を使い、最大20秒の時間枠で最初から再試行できます。':'Retry the same input and grid from the beginning with a time allowance of up to 20 seconds.')
  :(ja?'同じ入力・格子を使い、時間制限なしで最初から再試行できます。探索量・メモリの上限、復号条件、成功判定は維持します。':'Retry the same input and grid without time limits. Search and memory limits, decoding conditions, and success criteria remain unchanged.');
 return {
  title:success?(ja?'復元候補が見つかりました':'Recovery candidate found'):(ja?'簡易自動修復の結果':'Quick automatic repair result'),
  message:[
   success?selected?.text:'',
   statusText,
   !success&&automatic.correctedRetryTimedOut
    ?(ja?'補正または縮小した画像での再試行は、時間または計算量の上限により最後まで終わりませんでした。':'The retry on an adjusted or reduced image did not finish because it reached a time or work limit.'):null,
   !success&&candidates.length
    ?(ja?'候補の内容一覧から、見つかった候補を確認できます。':'Review retained candidates in Candidate contents.'):null,
   retry?retryMessage:null,
  ].filter(Boolean).join('\n\n'),
  retryVisible:!!retry,
  retryLabel:bounded?(ja?'時間枠を広げて再試行（20秒）':'Retry with more time (20 seconds)'):(ja?'時間制限なしで再試行':'Retry without time limits'),
  copyVisible:success,
  copyEnabled:success&&selected?.text!=null,
 };
}
