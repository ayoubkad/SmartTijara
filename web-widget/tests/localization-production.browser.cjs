const assert=require('node:assert/strict');const fs=require('node:fs');const path=require('node:path');const launchBrowser=require('./browser-runtime.cjs');
const {fixture,observe,reports,errors,warnings,output}=require('./localization.browser.cjs');const base=process.env.FRONTEND_URL||'http://127.0.0.1:3107';
(async()=>{const browser=await launchBrowser();try{
 for(const locale of ['ar','fr']){const c=await browser.newContext({viewport:{width:1440,height:1000},reducedMotion:'reduce'});await fixture(c,{locale,legacy:true});const p=await c.newPage();p.on('pageerror',e=>errors.push(e.message));p.on('console',m=>{if(/hydration|did not match|Missing translation/i.test(m.text()))warnings.push(m.text())});
 for(const route of ['/','/auth/login','/dashboard','/dashboard/customers','/dashboard/products','/dashboard/personalization','/dashboard/settings']){await p.goto(base+route);await p.locator('h1').waitFor();await observe(p,'production-'+(route.replaceAll('/','-')||'home'),locale,1440,route==='/dashboard');}
 const response=await c.request.get(base+'/auth/login');const html=await response.text();assert.ok(html.includes(`lang="${locale}"`));assert.ok(html.includes(`dir="${locale==='ar'?'rtl':'ltr'}"`));
 await p.locator('.locale-selector select').selectOption(locale==='ar'?'fr':'ar');await p.reload();await p.locator('h1').waitFor();await p.waitForFunction(()=>document.documentElement.dataset.localeReady==='true');assert.equal(await p.locator('html').getAttribute('lang'),locale==='ar'?'fr':'ar');await c.close();
 }
 }finally{await browser.close();fs.writeFileSync(path.join(output,'production-report.json'),JSON.stringify({reports,errors,warnings},null,2))}
 assert.deepEqual(errors,[]);assert.deepEqual(warnings,[]);assert.deepEqual(reports.flatMap(r=>r.frenchLeaks),[]);assert.deepEqual(reports.flatMap(r=>r.unnamed),[]);console.log(JSON.stringify({productionRoutes:reports.length,errors,warnings},null,2));
})().catch(e=>{console.error(e);process.exitCode=1});
