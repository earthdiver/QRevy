import {test,expect} from '@playwright/test';
import {openAppMenu} from './input-helpers.js';

for(const language of ['ja','en'])test(`version information identifies the loaded build offline in ${language}`,async({page,context})=>{
 await page.addInitScript(language=>localStorage.setItem('qrevy-language',language),language);
 await page.goto('/');await expect(page.locator('#textImport')).toBeEnabled();
 const id=await page.evaluate(async()=> (await import('/build-id.js')).BUILD_ID);
 expect(id).toMatch(/^[a-f0-9]{16}$/);
 await context.setOffline(true);
 await openAppMenu(page);await page.locator('#helpButton').click();
 await expect(page.locator('#appearanceButton,#appearanceDialog')).toHaveCount(0);
 await page.locator('#versionButton').click();
 await expect(page.locator('#versionText')).toContainText(`${language==='ja'?'ビルド':'Build'} ${id}`);
 await expect(page.locator('#versionText')).toContainText('0.2.2');
});
