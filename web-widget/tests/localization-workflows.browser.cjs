const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const launchBrowser = require('./browser-runtime.cjs');
const { fixture, observe, dictionaries, reports, errors, output } = require('./localization.browser.cjs');
const base = process.env.FRONTEND_URL || 'http://127.0.0.1:3107';
(async()=>{
 const browser = await launchBrowser();
 try {
  for(const locale of ['ar','fr']) {
   const c=await browser.newContext({viewport:{width:320,height:900},reducedMotion:'reduce'});await fixture(c,{locale,legacy:true});const p=await c.newPage();p.on('pageerror',e=>errors.push(e.message));
   for(const route of ['','products','customers']){await p.goto(`${base}/dashboard/${route}`);await p.locator('h1').waitFor();await observe(p,`narrow-${route||'dashboard'}`,locale,320);}
   const opener=p.getByRole('button',{name:dictionaries[locale]['navigation.open'],exact:true});await opener.click();await p.locator('#mobile-navigation').waitFor({state:'visible'});await observe(p,'navigation-drawer',locale,320);await p.keyboard.press('Escape');await p.waitForFunction(()=>document.activeElement?.getAttribute('aria-controls')==='mobile-navigation');
   await p.goto(`${base}/dashboard/customers?selected=customer-1`);await p.locator('h1').waitFor();await p.getByText('Salma بنعلي',{exact:true}).first().click();await p.getByRole('button',{name:dictionaries[locale]['customers.ui.afficher_le_contexte_client']}).click();await p.getByRole('dialog').waitFor();await p.getByRole('tab',{name:dictionaries[locale]['customers.ui.commandes'],exact:true}).click();await p.locator('dialog details summary').first().click();await observe(p,'order-details',locale,320);assert.ok((await p.getByRole('dialog').innerText()).includes('Sac en cuir Atlas حقيبة'));await p.keyboard.press('Escape');
   await p.goto(`${base}/dashboard/products`);await p.locator('h1').waitFor();await p.getByRole('button',{name:dictionaries[locale]['products.actions.new'],exact:true}).click();await p.getByRole('dialog').waitFor();await observe(p,'narrow-product-dialog',locale,320);assert.ok(await p.locator('#product-name').isVisible());await p.keyboard.press('Escape');
   await p.goto(`${base}/auth`);await p.waitForURL('**/auth/login');await p.locator('h1').waitFor();assert.equal(await p.locator('html').getAttribute('lang'),locale);
   await p.goto(`${base}/missing-localized-page`);await p.locator('h1').waitFor();await observe(p,'not-found',locale,320);
   await c.close();
  }
 }finally{await browser.close();fs.writeFileSync(path.join(output,'workflows-report.json'),JSON.stringify({reports,errors},null,2))}
 assert.deepEqual(errors,[]);assert.deepEqual(reports.flatMap(r=>r.frenchLeaks),[]);assert.deepEqual(reports.flatMap(r=>r.unnamed),[]);
 console.log(JSON.stringify({pages:reports.length,errors,frenchLeaks:reports.flatMap(r=>r.frenchLeaks)},null,2));
})().catch(e=>{console.error(e);process.exitCode=1});
