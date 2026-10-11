// Run with the local frontend on port 3000: node tests/commerce-visual.browser.cjs
// All API requests and EventSource traffic are mocked; no business data is changed.
const assert = require('node:assert/strict');
const { chromium } = require('playwright');
const fs = require('node:fs');
const path = require('node:path');
const audit = require('./commerce-accessibility.cjs');
const output = process.env.VISUAL_OUTPUT || '/tmp/smarttijara-visual';
const baseUrl = process.env.FRONTEND_URL || 'http://127.0.0.1:3000';
fs.mkdirSync(output, {recursive:true});

(async () => {
  const browser = await chromium.launch({ headless: true });
  const page = await browser.newPage({
    viewport: { width: 1600, height: 1000 },
    reducedMotion: "reduce",
  });
  const errors = [];
  page.on('pageerror', (error) => errors.push(error.message));
  let orderReads = 0;
  const first = {
    id: 'customer-1',
    customerName: 'Salma Benali',
    customerPhone: '+212600000001',
    lastMessage: 'Bonjour, est-ce que ma commande arrive demain ?',
    lastMessageRole: 'CUSTOMER',
    status: 'AI_HANDLING',
    priorityScore: 4,
    unreadCount: 2,
    lastActivity: new Date().toISOString(),
  };
  const second = {
    ...first,
    id: 'customer-2',
    customerName: 'Youssef El Amrani',
    customerPhone: '+212600000002',
    unreadCount: 0,
    priorityScore: 0,
  };
  const orders = Array.from({ length: 8 }, (_, index) => ({
    id: `order-${index}`,
    orderNumber: 1042 - index,
    sellerId: 'seller-test',
    conversationId: first.id,
    deliveryName: first.customerName,
    deliveryPhone: first.customerPhone,
    shippingCity: 'Casablanca',
    shippingAddress: '12 rue des Fleurs, appartement 4',
    status: index === 1 ? 'SHIPPED' : index === 2 ? 'CANCELLED' : 'CONFIRMED',
    subtotalAmount: 450,
    discountAmount: 50,
    totalAmount: 400,
    currency: 'MAD',
    createdAt: new Date(Date.now() - index * 86400000).toISOString(),
    items: [
      {
        id: `item-${index}`,
        productName:
          'Sac en cuir artisanal avec bandoulière ajustable et pochette assortie',
        quantity: 2,
        agreedUnitPrice: 200,
        lineTotal: 400,
      },
    ],
  }));
  const messages = Array.from({ length: 12 }, (_, index) => ({
    id: `message-${index}`,
    role: index % 2 ? 'AI' : 'CUSTOMER',
    content:
      index % 2
        ? 'Bonjour Salma ! Votre commande est confirmée. La livraison est prévue demain à Casablanca.'
        : 'Merci ! Pouvez-vous me confirmer le créneau de livraison ?',
    createdAt: new Date(Date.now() - (12 - index) * 60000).toISOString(),
  }));
  await page.addInitScript(() => {
    localStorage.setItem('token', 'ui-test-token');
    localStorage.setItem('sellerId', 'seller-test');
    window.testStreams = [];
    window.EventSource = class extends EventTarget {
      constructor(url) {
        super();
        this.url = url;
        this.readyState = 1;
        window.testStreams.push(this);
        setTimeout(() => this.onopen?.(), 20);
      }
      close() {
        this.readyState = 2;
      }
    };
  });
  await page.route('**/*', async (route) => {
    const url = new URL(route.request().url());
    if (url.pathname.startsWith('/ai-api/')) url.pathname = url.pathname.slice('/ai-api'.length);
    if (!url.pathname.startsWith('/api/') && url.pathname !== '/health')
      return route.continue();
    const reply = (value) => route.fulfill({ json: value });
    if (url.pathname === '/api/auth/profile')
      return reply({
        id: 'seller-test',
        name: 'Boutique Atlas',
        plan: 'PRO',
        email: 'contact@boutique-atlas.test', personalPhone: '+212600000003',
        whatsappStatus: 'READY',
      });
    if (url.pathname === '/api/auth/prompt') return reply({customPrompt: 'Répondez avec bienveillance et précision. Confirmez les détails de la commande avec le client.\n\nإلى هضر الزبون بالدارجة، جاوبو بالدارجة وبطريقة واضحة.'});
    if (url.pathname === '/api/products') return reply({content: [
      {id:'p1', name:'Sac en cuir artisanal',category:'Accessoires',price:450,stockQuantity:24},
      {id:'p2', name:'Écharpe en soie naturelle',category:'Mode',price:180,stockQuantity:0},
      {id:'p3', name:'Panier tressé à la main · grand format',category:'Maison',price:320,stockQuantity:12},
      {id:'p4', name:'Tasse en céramique de Fès',category:'Maison',price:90,stockQuantity:36}
    ],totalElements:4,totalPages:1,number:0,last:true});
    if (url.pathname === '/api/v1/dashboard/overview') return reply({agent_online:true,whatsapp_connected:true,connectivity_state:'CONNECTED',state_revision:1,last_message_at:new Date().toISOString(),metrics:{requires_attention_count:3,hot_leads_count:8,ai_handling_count:12,resolved_today_count:7,converted_customers_count:24,whatsapp_conversations_count:80,confirmed_orders_count:32,orders_today_count:4,confirmed_revenue:12800,average_order_value:400,trend_percentage:null},performance_weekly:{conversations_count:80,hot_leads_count:8,resolved_count:32,orders_count:32,revenue:12800},orders_daily:Array.from({length:7},(_,i)=>({day:new Date(Date.now()-(6-i)*86400000).toISOString().slice(0,10),orders:[2,4,3,7,5,6,5][i],revenue:400})),customers_count:80,urgent_conversations:[]});
    if (url.pathname === '/health') return reply({ status: 'UP' });
    if (url.pathname === '/api/conversations/counts')
      return reply({
        all: 2,
        aiHandling: 2,
        requiresAttention: 0,
        hotLead: 0,
        humanTaken: 0,
        resolved: 0,
      });
    if (url.pathname === '/api/conversations')
      return reply({ content: [first, second], last: true });
    if (url.pathname === '/api/orders/customer') {
      orderReads++;
      return reply(
        url.searchParams.get('conversationId') === first.id ? orders : [],
      );
    }
    if (/\/api\/orders\/.+\/status/.test(url.pathname)) {
      const order = orders.find((item) => url.pathname.includes(item.id));
      order.status = route.request().postDataJSON().status;
      return reply(order);
    }
    const conversation = url.pathname.includes(second.id) ? second : first;
    if (url.pathname.endsWith('/takeover')) {
      conversation.status = 'HUMAN_TAKEN';
      return reply(conversation);
    }
    if (url.pathname.endsWith('/resolve')) {
      conversation.status = 'RESOLVED';
      return reply(conversation);
    }
    if (url.pathname.endsWith('/release')) {
      conversation.status = 'AI_HANDLING';
      return reply(conversation);
    }
    if (url.pathname.endsWith('/send')) {
      const input = route.request().postDataJSON();
      Object.assign(conversation, {
        lastMessage: input.message,
        lastMessageRole: 'HUMAN',
        lastMessageId: 'sent-1',
        lastActivity: new Date().toISOString(),
      });
      return reply(conversation);
    }
    if (url.pathname.startsWith('/api/conversations/'))
      return reply({ summary: conversation, messages, nextCursor: null });
    return reply({});
  });
  const report=[];
  const runtime = process.env.VISUAL_LINT_RUNTIME;
  const runtimeSource = runtime ? fs.readFileSync(runtime, 'utf8') : '';
  const lintBody = runtimeSource ? runtimeSource.split('const domFindings = await page.evaluate(() => {')[1].split('\n    });')[0] : '';
  const lintPage = lintBody ? new Function(lintBody) : null;
  try {
    for (const width of [1440,1280,1024,390]) {
      await page.setViewportSize({width,height:900});
      for (const route of ['customers','','products','personalization','settings']) {
        await page.goto(`${baseUrl}/dashboard/${route}`);
        await page.locator('h1').waitFor();
        await page.evaluate(()=>document.fonts.ready);
        if(route==='customers') {
          await page.getByRole('button',{name:/Salma Benali/}).first().click();
          await page.getByRole('button',{name:'Prendre en charge'}).waitFor();
        }
        await page.waitForTimeout(300);
        const name=route||'dashboard';
        await page.screenshot({path:path.join(output,`${name}-${width}.png`),fullPage:true});
        const state=await page.evaluate(()=>({
          overflow:document.documentElement.scrollWidth>innerWidth,
          heading:document.querySelector('h1')?.textContent,
          unlabeled:Array.from(document.querySelectorAll('button,input,textarea,select')).filter(e=>e.getBoundingClientRect().width && !e.closest('[hidden]') && !e.textContent.trim() && !e.getAttribute('aria-label') && !e.getAttribute('aria-labelledby') && !(e.labels?.length) && !['submit','hidden'].includes(e.type)).map(e=>e.outerHTML.slice(0,180))
        }));
        assert.equal(state.overflow,false,`${name} ${width}: no page overflow`);
        assert.deepEqual(state.unlabeled,[],`${name} ${width}: named controls`);
        if(lintPage) fs.writeFileSync(path.join(output,`${name}-${width}-lint.json`),JSON.stringify(await page.evaluate(lintPage),null,2));
        const accessibility = await page.evaluate(audit);
        assert.deepEqual(accessibility,[],`${name} ${width}: rendered text contrast and size`);
        report.push({name,width,...state,accessibility});
        if(route !== 'customers') {
          await page.locator('#dashboard-main').evaluate(e=>e.scrollTop=e.scrollHeight);
          await page.screenshot({path:path.join(output,`${name}-${width}-bottom.png`)});
          await page.locator('#dashboard-main').evaluate(e=>e.scrollTop=0);
        }
        if(route==='products' && [1024,390].includes(width)) {
          await page.getByRole('button',{name:'Nouveau produit',exact:true}).click();
          await page.getByRole('dialog').waitFor();
          assert.equal(await page.locator('#product-name').evaluate(e=>e===document.activeElement),true,'Dialog receives focus');
          const dialog=page.getByRole('dialog');
          await dialog.getByRole('button',{name:'Créer le produit',exact:true}).focus();
          await page.keyboard.press('Tab');
          assert.equal(await dialog.evaluate(e=>e.contains(document.activeElement)),true,'Tab stays in dialog');
          await page.waitForTimeout(100);
          await page.screenshot({path:path.join(output,`product-dialog-${width}.png`)});
          await page.getByRole('button',{name:'Fermer',exact:true}).click();
          assert.equal(await page.getByRole('button',{name:'Nouveau produit',exact:true}).evaluate(e=>e===document.activeElement),true,'Focus returns to opener');
        }
        if(route==='customers') {
          const context=page.getByRole('complementary',{name:'Contexte client'});
          if(width<1440) await page.getByRole('button',{name:'Afficher le contexte client'}).click();
          await context.getByRole('tab',{name:'Commandes'}).click();
          await context.locator('summary').first().click();
          await page.screenshot({path:path.join(output,`orders-${width}.png`),fullPage:true});
        }
      }
    }
    fs.writeFileSync(path.join(output,'report.json'),JSON.stringify({report,errors},null,2));
    assert.deepEqual(errors,[]);
    console.log(JSON.stringify(report));
  } finally { await browser.close(); }
})().catch(error=>{console.error(error);process.exitCode=1;});
