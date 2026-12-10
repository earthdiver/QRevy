import {BUILD_ID} from './build-id.js';
import {getLanguage} from './i18n.js';
const $=id=>document.getElementById(id);
// PWA uses one layout; obsolete appearance preferences do not change it.
document.body.dataset.appearance='classic';

$('versionButton').onclick=()=>{$('versionText').textContent=getLanguage()==='ja'?`QRevy PWA\nバージョン 0.2.2\nビルド ${BUILD_ID}\n修復エンジン: QRevy 0.22.2`:`QRevy PWA\nVersion 0.2.2\nBuild ${BUILD_ID}\nRecovery engine: QRevy 0.22.2`;$('versionDialog').showModal();};
let licenseRequest=0;
async function showLicense(){const request=++licenseRequest,choice=$('licenseChoice').value,file=choice==='privacy'?(getLanguage()==='ja'?'PRIVACY.ja.md':'PRIVACY.md'):choice;$('licenseText').textContent='';try{const response=await fetch('./licenses/'+file);if(!response.ok)throw new Error(String(response.status));const content=await response.text();if(request===licenseRequest)$('licenseText').textContent=content;}catch{$('licenseText').textContent=getLanguage()==='ja'?'ファイルを読み込めませんでした。':'Could not read the file.';}}
$('licensesButton').onclick=()=>{$('licensesDialog').showModal();showLicense();};$('licenseChoice').onchange=showLicense;
