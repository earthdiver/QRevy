import {defineConfig,devices} from '@playwright/test';
import {browserWorkers} from './scripts/browser-workers.mjs';
import {browserTimeouts} from './scripts/browser-timeouts.mjs';
const budgets=browserTimeouts();
const testPort=process.env.QREVY_TEST_PORT||'4175';
const baseURL=`http://127.0.0.1:${testPort}`;
const webkitLaunch=process.env.QREVY_WEBKIT_EXECUTABLE?{executablePath:process.env.QREVY_WEBKIT_EXECUTABLE}:{};
export default defineConfig({
 // The checkout lock serializes runs in one checkout; concurrent worktrees need
 // distinct server ports. Keep artifacts per port so no run clears another's.
 outputDir:`../build/browser-tests/${testPort}`,
 webServer:{command:'npm run dev',url:baseURL,env:{PORT:testPort,HOST:'127.0.0.1'},reuseExistingServer:false,timeout:budgets.server},
 testDir:'tests/browser',timeout:budgets.test,expect:{timeout:budgets.expect},workers:browserWorkers(),
 use:{navigationTimeout:budgets.navigation,actionTimeout:budgets.action,baseURL,locale:'ja-JP',trace:{mode:'retain-on-failure',screenshots:false}},
 projects:[
  {name:'iphone-webkit',use:{...devices['iPhone 13'],browserName:'webkit',launchOptions:webkitLaunch}},
  {name:'android-chromium',use:{...devices['Pixel 7'],browserName:'chromium'}},
  {name:'desktop-chromium',use:{browserName:'chromium',viewport:{width:1440,height:1000}}},
  {name:'desktop-firefox',use:{browserName:'firefox',viewport:{width:1440,height:1000}}},
  {name:'desktop-webkit',use:{browserName:'webkit',viewport:{width:1440,height:1000},launchOptions:webkitLaunch}}
 ]
});
