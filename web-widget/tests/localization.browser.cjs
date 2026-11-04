// Fixture-only browser QA. All API requests are intercepted; no live business data changes.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const launchBrowser = require('./browser-runtime.cjs');
const load = require('./load-typescript.cjs');
const { dictionaries } = load('lib/i18n/core.ts');
const contrastAudit = require('./commerce-accessibility.cjs');
const base = process.env.FRONTEND_URL || 'http://127.0.0.1:3107';
const output = process.env.VISUAL_OUTPUT || path.resolve(__dirname, '../output/playwright/localization');
fs.mkdirSync(output, { recursive: true });
const reports = [], errors = [], warnings = [], mutations = [];
const products = [{ id: 'p1', name: 'Sac en cuir Atlas حقيبة', category: 'Accessoires', description: 'Description du marchand وصف التاجر', price: '450.25', stockQuantity: 24 }, { id: 'p2', name: 'Écharpe en soie', category: 'Mode', price: 180, stockQuantity: 0 }];
const customer = { id: 'customer-1', customerName: 'Salma بنعلي', customerPhone: '+212600000001', lastMessage: 'Bonjour، أريد تأكيد الطلب CMD-000101', lastMessageRole: 'CUSTOMER', status: 'HUMAN_TAKEN', channel: 'WHATSAPP', unreadCount: 2, lastActivity: new Date().toISOString() };
const order = { id: 'order-1', orderNumber: 101, sellerId: 'seller-test', conversationId: customer.id, deliveryName: customer.customerName, deliveryPhone: customer.customerPhone, shippingCity: 'Casablanca', shippingAddress: '12 rue Atlas شارع الأطلس', status: 'CONFIRMED', subtotalAmount: 450.25, discountAmount: 0, totalAmount: 450.25, currency: 'MAD', createdAt: new Date().toISOString(), items: [{ id: 'item-1', productName: products[0].name, quantity: 1, catalogUnitPrice: 450.25, agreedUnitPrice: 450.25, lineTotal: 450.25 }] };
const messages = [{ id: 'm1', role: 'CUSTOMER', content: customer.lastMessage, createdAt: new Date().toISOString() }, { id: 'm2', role: 'HUMAN', content: 'مرحبا Salma، رابط الطلب https://example.com/CMD-000101', createdAt: new Date().toISOString() }];
async function fixture(context, { locale, legacy = false, phone = false, failure = false, empty = false } = {}) {
  if (locale) await context.addCookies([{ name: 'smarttijara_locale', value: locale, url: base }]);
  await context.addInitScript(({ locale, legacy }) => {
    if (legacy) { localStorage.setItem('token', 'fixture-token'); localStorage.setItem('sellerId', 'seller-test'); localStorage.setItem('seller_name', 'Boutique Atlas'); }
    if (locale) localStorage.setItem('smarttijara_locale', locale);
    window.EventSource = class extends EventTarget { constructor(url) { super(); this.url = url; this.readyState = 1; setTimeout(() => this.onopen?.(), 5); } close() { this.readyState = 2; } };
  }, { locale, legacy });
  await context.route('**/*', async route => {
    const url = new URL(route.request().url());
    if (!url.pathname.startsWith('/api/') && !url.pathname.startsWith('/ai-api/')) return route.continue();
    const pathname = url.pathname.replace(/^\/ai-api/, '');
    const reply = data => route.fulfill({ json: data });
    if (!['GET','HEAD'].includes(route.request().method())) mutations.push({ pathname, method: route.request().method() });
    if (pathname === '/api/auth/session') return reply({ token:'fixture-token',sellerId:'seller-test',sellerName:'Boutique Atlas',redirectTo:phone?'/auth/phone':'/dashboard' });
    if (pathname === '/api/auth/profile') return reply({ id:'seller-test',name:'Boutique Atlas',plan:'PRO',email:'merchant@example.com',personalPhone:'+212600000003',whatsappStatus:'READY',phoneCompletionRequired:phone });
    if (pathname === '/api/auth/prompt') return reply({ customPrompt:'Consignes du marchand — تعليمات التاجر الأصلية' });
    if (pathname === '/api/integrations/instagram') return reply({ connected:false,status:'DISCONNECTED',state:'DISCONNECTED' });
    if (pathname.startsWith('/api/instagram/media')) return reply({ items:[],data:[] });
    if (pathname.startsWith('/api/whatsapp/onboarding/')) return reply({status:'QR_READY',qrCodeBase64:'data:image/svg+xml,'+encodeURIComponent('<svg xmlns="http://www.w3.org/2000/svg" width="120" height="120"><rect width="120" height="120" fill="white"/><path d="M10 10h30v30H10zM70 10h30v30H70zM10 70h30v30H10z" fill="black"/></svg>')});
    if (failure && ['/api/products','/api/v1/dashboard/overview','/api/conversations'].includes(pathname)) return route.fulfill({status:500,json:{message:'Untranslated backend exception must stay hidden'}});
    if (pathname === '/api/products/stats') return reply({totalProducts:2,inStockProducts:1,outOfStockProducts:1,totalValue:10806});
    if (pathname === '/api/products') return reply({content:empty?[]:products,totalElements:empty?0:2,totalPages:1,number:0,last:true});
    if (pathname === '/api/v1/dashboard/overview') return reply({ agent_online:true,whatsapp_connected:true,connectivity_state:'CONNECTED',state_revision:1,metrics:{requires_attention_count:1,hot_leads_count:2,ai_handling_count:3,resolved_today_count:1,converted_customers_count:2,whatsapp_conversations_count:4,confirmed_orders_count:2,orders_today_count:1,confirmed_revenue:900.50,average_order_value:450.25,trend_percentage:20},orders_daily:Array.from({length:7},(_,i)=>({day:new Date(Date.now()-(6-i)*86400000).toISOString().slice(0,10),orders:i+1,revenue:450.25})),customers_count:4,urgent_conversations:[] });
    if (pathname === '/api/conversations/counts') return reply({all:empty?0:1,aiHandling:0,requiresAttention:0,hotLead:0,humanTaken:empty?0:1,resolved:0});
    if (pathname === '/api/conversations') return reply({content:empty?[]:[customer],last:true,totalElements:empty?0:1});
    if (pathname === '/api/orders/customer') return reply([order]);
    if (pathname.startsWith('/api/conversations/')) return reply({summary:customer,messages,nextCursor:null});
    if (pathname === '/health') return reply({status:'UP'});
    return reply({});
  });
}
async function observe(page, name, locale, width, screenshot = true) {
  await page.evaluate(() => document.fonts.ready);
  await page.waitForFunction(() => document.documentElement.dataset.localeReady === 'true' && !document.documentElement.dataset.localePending);
  assert.equal(await page.locator('html').getAttribute('lang'), locale);
  assert.equal(await page.locator('html').getAttribute('dir'), locale==='ar'?'rtl':'ltr');
  const findings = await page.evaluate(() => ({ width:innerWidth,scroll:document.documentElement.scrollWidth,body:getComputedStyle(document.body).visibility,unnamed:[...document.querySelectorAll('button')].filter(b=>b.getBoundingClientRect().width && getComputedStyle(b).visibility!=='hidden' && !b.textContent.trim() && !b.getAttribute('aria-label') && !b.getAttribute('aria-labelledby') && !b.getAttribute('title')).map(b=>b.outerHTML.slice(0,150)) }));
  assert.ok(findings.scroll<=findings.width+1,`${name} ${locale} ${width} overflow ${findings.scroll}`);
  assert.equal(findings.body, 'visible');
  const text = await page.locator('body').innerText();
  assert.ok(!text.includes('Untranslated backend exception'));
  const frenchLeaks = locale==='ar' ? await page.evaluate(fr => {
    const text=[...document.querySelectorAll('body *')].filter(e=>e.getBoundingClientRect().width && getComputedStyle(e).visibility!=='hidden').flatMap(e=>[...e.childNodes].filter(n=>n.nodeType===3).map(n=>n.textContent.trim()).concat(['aria-label','title','placeholder'].map(k=>e.getAttribute(k)).filter(Boolean)));
    return [...new Set(text.filter(s=>fr.includes(s)))];
  }, Object.entries(dictionaries.fr).filter(([k,v])=>v!==dictionaries.ar[k] && !v.includes('{') && v.length>3 && !['Casablanca'].includes(v)).map(([,v])=>v)) : [];
  const contrast = await page.evaluate(contrastAudit);
  reports.push({name,locale,width,...findings,frenchLeaks,contrast,screenshot:screenshot?`${locale}-${width}-${name}.png`:null});
  if (screenshot) await page.screenshot({path:path.join(output,`${locale}-${width}-${name}.png`),fullPage:true});
}
async function run() {
  const browser=await launchBrowser();
  try {
    const fresh=await browser.newContext();await fixture(fresh);const freshPage=await fresh.newPage();freshPage.on('pageerror',e=>errors.push(e.message));
    await freshPage.goto(`${base}/auth/login`);await freshPage.locator('h1').waitFor();await observe(freshPage,'fresh-login','ar',1280);
    await freshPage.locator('#email').fill('draft@example.com');await freshPage.locator('select').selectOption('fr');assert.equal(await freshPage.locator('#email').inputValue(),'draft@example.com');
    await freshPage.reload();await freshPage.locator('h1').waitFor();assert.equal(await freshPage.locator('select').inputValue(),'fr');assert.equal(await freshPage.locator('html').getAttribute('dir'),'ltr');
    await freshPage.locator('select').selectOption('ar');await freshPage.reload();await freshPage.locator('h1').waitFor();assert.equal(await freshPage.locator('select').inputValue(),'ar');await fresh.close();
    const legacy=await browser.newContext();await fixture(legacy,{legacy:true});const lp=await legacy.newPage();await lp.goto(`${base}/dashboard`);await lp.locator('h1').waitFor();assert.equal(await lp.locator('html').getAttribute('lang'),'fr');await legacy.close();
    for(const locale of ['ar','fr']) {
      const context=await browser.newContext({reducedMotion:'reduce'});await fixture(context,{locale,legacy:true});const page=await context.newPage();page.on('pageerror',e=>errors.push(e.message));page.on('console',m=>{if(m.type()==='error'||m.text().includes('Missing translation'))warnings.push(m.text())});
      for(const width of [1440,1024,768,375]) {await page.setViewportSize({width,height:1000});for(const route of ['','products','customers','personalization','settings']) {await page.goto(`${base}/dashboard/${route}`);await page.locator('h1').waitFor();await observe(page,route||'dashboard',locale,width);}}
      await page.setViewportSize({width:1440,height:1000});await page.goto(`${base}/dashboard/products`);await page.locator('h1').waitFor();
      await page.getByRole('button',{name:dictionaries[locale]['products.actions.new'],exact:true}).click();await page.getByRole('dialog').waitFor();await observe(page,'product-dialog',locale,1440);
      const nameInput=page.locator('#product-name');if(await nameInput.count()) {await nameInput.fill('Produit brouillon مسودة');await page.locator('.locale-selector select').selectOption(locale==='ar'?'fr':'ar', {force:true});assert.equal(await nameInput.inputValue(),'Produit brouillon مسودة');await page.locator('.locale-selector select').selectOption(locale, {force:true});}
      await page.keyboard.press('Escape');
      await page.getByRole('button',{name:dictionaries[locale]['products.actions.import'],exact:true}).click();await page.getByRole('dialog').waitFor();await observe(page,'csv-import',locale,1440);await page.keyboard.press('Escape');
      await page.goto(`${base}/dashboard/customers?selected=customer-1`);await page.locator('h1').waitFor();await page.getByText(customer.customerName,{exact:true}).first().click();await page.getByText(customer.lastMessage,{exact:true}).first().waitFor();await observe(page,'conversation',locale,1440);
      const composer=page.locator('textarea');if(await composer.count()){await composer.fill('Draft مسودة محفوظة');await page.locator('.locale-selector select').selectOption(locale==='ar'?'fr':'ar');assert.equal(await composer.inputValue(),'Draft مسودة محفوظة');assert.ok((await page.locator('body').innerText()).includes(customer.customerName));await page.locator('.locale-selector select').selectOption(locale);}
      await page.goto(`${base}/dashboard/personalization`);await page.locator('textarea').waitFor();const draft='Texte conservé تعليمات لم تُحفظ';await page.locator('textarea').fill(draft);await page.locator('.locale-selector select').selectOption(locale==='ar'?'fr':'ar');assert.equal(await page.locator('textarea').inputValue(),draft);
      await context.close();
      for(const route of ['login','register','onboarding','phone','google/callback']) {const auth=await browser.newContext({viewport:{width:375,height:1000},reducedMotion:'reduce'});await fixture(auth,{locale,legacy:route!=='login'&&route!=='register',phone:route==='phone'});const p=await auth.newPage();p.on('pageerror',e=>errors.push(e.message));await p.goto(`${base}/auth/${route}`);await p.locator('h1').waitFor();await observe(p,'auth-'+route.replace('/','-'),locale,375);await auth.close();}
      const marketing=await browser.newContext({viewport:{width:1440,height:1000},reducedMotion:'reduce'});await fixture(marketing,{locale});const mp=await marketing.newPage();await mp.goto(base);await mp.locator('h1').waitFor();await observe(mp,'home',locale,1440);await mp.setViewportSize({width:375,height:1000});await observe(mp,'home',locale,375);await marketing.close();
    }
    for(const state of ['empty','failure']) {const c=await browser.newContext({viewport:{width:375,height:1000},reducedMotion:'reduce'});await fixture(c,{locale:'ar',legacy:true,[state]:true});const p=await c.newPage();for(const route of ['products','customers','']){await p.goto(`${base}/dashboard/${route}`);await p.locator('h1').waitFor();if(state==='failure')await p.getByRole('alert').first().waitFor();await observe(p,`${state}-${route||'dashboard'}`,'ar',375);}await c.close();}
  } finally {await browser.close();fs.writeFileSync(path.join(output,'report.json'),JSON.stringify({reports,errors,warnings,mutations},null,2));}
  assert.deepEqual(errors,[]);assert.deepEqual(reports.flatMap(r=>r.frenchLeaks),[]);assert.deepEqual(reports.flatMap(r=>r.unnamed),[]);assert.deepEqual(reports.flatMap(r=>r.contrast),[]);
  console.log(JSON.stringify({pages:reports.length,errors,warnings,untranslatedFrench:reports.flatMap(r=>r.frenchLeaks),screenshots:output},null,2));
}
module.exports = { fixture, observe, dictionaries, reports, errors, warnings, customer, order, output };
if (require.main === module) run().catch(error=>{console.error(error);process.exitCode=1});
