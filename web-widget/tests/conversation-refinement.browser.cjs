// Real frontend, entirely synthetic API/EventSource boundaries. No provider or merchant writes.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const launchBrowser = require('./browser-runtime.cjs');
const load = require('./load-typescript.cjs');
const contrastAudit = require('./commerce-accessibility.cjs');
const { dictionaries } = load('lib/i18n/core.ts');
const base = process.env.FRONTEND_URL || 'http://127.0.0.1:3107';
const output = process.env.VISUAL_OUTPUT || path.resolve(__dirname, '../output/playwright/conversation-refinement');
fs.mkdirSync(output, { recursive: true });
const examples = ['Ok Bghite Samsung Galaxy S26 wx Kayen?', 'وعليكم السلام! Samsung Galaxy S26 متوفر عندنا.', 'كاين عندنا iPhone 18 Pro Max، الثمن ديالو 20000.00 درهم.', 'Chocolat Noir 70% 100g'];
const longUrl = 'https://example.test/catalogue/' + 'long-product-identifier-'.repeat(20) + '?ref=SamsungGalaxyS26&price=20000.00';
const imageUrl = 'https://res.cloudinary.com/synthetic/image/upload/conversation-fixture.png';
const png = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=', 'base64');
const now = '2026-11-04T12:00:00.000Z';
const reports = [], failures = [], runtimeEvidence = [], contrastEvidence = [];
const label = (locale, key) => dictionaries[locale][key];

async function fixture(browser, { locale = 'ar', width = 1440, collapsed = false, empty = false, failure = false, slow = false, single = false, forcedColors } = {}) {
  const context = await browser.newContext({ viewport: { width, height: 1000 }, reducedMotion: 'reduce', ...(forcedColors ? { forcedColors } : {}) });
  await context.addCookies([{ name: 'smarttijara_locale', value: locale, url: base }]);
  await context.addInitScript(({ locale, collapsed }) => {
    localStorage.setItem('token', 'synthetic-conversation-token');
    localStorage.setItem('sellerId', 'synthetic-seller');
    localStorage.setItem('seller_name', 'Synthetic Atlas');
    localStorage.setItem('smarttijara_locale', locale);
    localStorage.setItem('smarttijara_sidebar_collapsed', String(collapsed));
    window.__fixtureStreams = [];
    window.EventSource = class extends EventTarget {
      constructor(url) { super(); this.url = url; this.readyState = 1; window.__fixtureStreams.push(this); setTimeout(() => this.onopen?.(), 5); }
      close() { this.readyState = 2; }
    };
  }, { locale, collapsed });
  const requests = [], errors = [], warnings = [];
  const models = ['WHATSAPP', 'INSTAGRAM'].flatMap(channel => ['AI_HANDLING', 'HUMAN_TAKEN', 'RESOLVED', ...(channel === 'WHATSAPP' ? ['HOT_LEAD'] : [])].map((status, index) => ({
    id: `${channel.toLowerCase()}-${index + 1}`, channel, customerName: `${channel === 'WHATSAPP' ? 'Salma' : 'Nadia'} ${['AI', 'Human', 'Resolved', 'Lead'][index]} بنعلي`,
    customerPhone: channel === 'WHATSAPP' ? '+21260000000' + index : null,
    integrationId: channel === 'INSTAGRAM' ? 'synthetic-instagram' : null,
    providerExternalId: channel === 'INSTAGRAM' ? `synthetic-provider-${index}` : null,
    status, priorityScore: index === 3 ? 85 : 4, unreadCount: index === 0 ? 2 : 0,
    lastMessage: index % 2 ? examples[2] : examples[0], lastMessageRole: index % 2 ? 'AI' : 'CUSTOMER', lastMessageId: 'm8', lastActivity: now,
  })));
  const messages = [
    ...examples.map((content, index) => ({ id: `m${index + 1}`, role: index === 0 || index === 3 ? 'CUSTOMER' : 'AI', content, createdAt: `2026-11-04T11:${40 + index}:00.000Z` })),
    { id: 'm5', role: 'HUMAN', senderType: 'MERCHANT', content: 'Bonjour، مسودتك محفوظة. CMD-000101 — +212600000001', createdAt: '2026-11-04T11:45:00.000Z' },
    { id: 'm6', role: 'AI', content: longUrl, createdAt: '2026-11-04T11:46:00.000Z' },
    { id: 'm7', role: 'CUSTOMER', content: 'Photo منتج العميل', createdAt: '2026-11-04T11:47:00.000Z', attachments: [{ id: 'image-1', mediaType: 'IMAGE', status: 'READY', position: 0, revision: 1 }] },
    { id: 'm8', role: 'CUSTOMER', content: 'شكراً، أريد Samsung Galaxy S26 باللون الأخضر.', createdAt: '2026-11-04T11:48:00.000Z' },
  ];
  runtimeEvidence.push({ locale, width, collapsed, empty, failure, slow, forcedColors: forcedColors || 'none', requests, errors, warnings });
  const page = await context.newPage();
  page.setDefaultTimeout(15000);
  page.on('pageerror', e => errors.push(e.message));
  page.on('console', m => { if (m.type() === 'error' || /Missing translation/.test(m.text())) warnings.push(m.text()); });
  await context.route('**/*', async route => {
    const request = route.request(), url = new URL(request.url());
    const pathname = url.pathname.replace(/^\/ai-api/, '');
    const headers = { 'access-control-allow-origin': new URL(base).origin, 'access-control-allow-credentials': 'true', 'access-control-allow-methods': 'GET,POST,PUT,PATCH,DELETE,OPTIONS', 'access-control-allow-headers': 'content-type,cache-control,pragma,authorization,x-xsrf-token' };
    if (request.url() === imageUrl) return route.fulfill({ status: 200, contentType: 'image/png', body: png });
    if (!pathname.startsWith('/api/') && pathname !== '/health') {
      if (url.origin !== new URL(base).origin) return route.abort();
      return route.continue();
    }
    requests.push({ pathname, method: request.method(), body: request.postData() });
    const reply = (data, status = 200) => route.fulfill({ status, headers, contentType: 'application/json', body: status === 204 ? '' : JSON.stringify(data) });
    if (request.method() === 'OPTIONS') return reply({}, 204);
    if (pathname === '/health') return reply({ status: 'UP' });
    if (pathname === '/api/auth/session') return reply({ token: 'synthetic-conversation-token', sellerId: 'synthetic-seller', name: 'Synthetic Atlas', redirectTo: '/dashboard' });
    if (pathname === '/api/auth/profile') return reply({ id: 'synthetic-seller', name: 'Synthetic Atlas', email: 'synthetic@example.test', plan: 'PRO', whatsappStatus: 'READY', personalPhone: '+212600000099' });
    if (pathname === '/api/integrations/instagram') return reply({ enabled: true, status: 'CONNECTED', integrationId: 'synthetic-instagram', username: 'synthetic.atlas' });
    if (pathname === '/api/v1/dashboard/overview' || pathname === '/api/v1/settings/whatsapp-status') return reply({ agent_online: true, whatsapp_connected: true, connectivity_state: 'CONNECTED', state_revision: 1, metrics: {}, orders_daily: [] });
    if (pathname === '/api/conversations/counts') {
      const channel = url.searchParams.get('channel') || 'WHATSAPP', matching = models.filter(m => m.channel === channel), list = empty ? [] : single ? matching.slice(0, 1) : matching;
      return reply({ all: list.length, aiHandling: list.filter(m => m.status === 'AI_HANDLING').length, humanTaken: list.filter(m => m.status === 'HUMAN_TAKEN').length, resolved: list.filter(m => m.status === 'RESOLVED').length, hotLead: list.filter(m => m.status === 'HOT_LEAD').length, requiresAttention: 0 });
    }
    if (pathname === '/api/conversations') {
      if (slow) await new Promise(resolve => setTimeout(resolve, 3000));
      if (failure) return reply({ detail: 'Synthetic untranslated diagnostics' }, 500);
      const channel = url.searchParams.get('channel') || 'WHATSAPP', status = url.searchParams.get('status') || 'ALL';
      const matching = models.filter(m => m.channel === channel && (status === 'ALL' || m.status === status));
      const list = empty ? [] : single ? matching.slice(0, 1) : matching;
      return reply({ content: list, last: true, number: 0, totalElements: list.length, totalPages: 1 });
    }
    if (pathname === '/api/orders/customer') return reply([]);
    if (/\/attachments\/[^/]+\/access$/.test(pathname)) return reply({ url: imageUrl, expiresAt: '2099-01-01T00:00:00.000Z' });
    const model = models.find(m => pathname.includes(`/${m.id}`));
    if (model) {
      if (pathname.endsWith('/takeover')) { model.status = 'HUMAN_TAKEN'; return reply(model); }
      if (pathname.endsWith('/release')) { model.status = 'AI_HANDLING'; return reply(model); }
      if (pathname.endsWith('/resolve')) { model.status = 'RESOLVED'; return reply(model); }
      if (pathname.endsWith('/send')) {
        const input = request.postDataJSON();
        const sent = { id: 'synthetic-sent', role: 'HUMAN', senderType: 'MERCHANT', content: input.message, createdAt: now };
        messages.push(sent); Object.assign(model, { lastMessage: input.message, lastMessageRole: 'HUMAN', lastMessageId: sent.id, lastActivity: now });
        return reply(model);
      }
      return reply({ summary: model, messages, nextCursor: null });
    }
    return reply({});
  });
  return { context, page, requests, errors, warnings, models, messages };
}
const chatPane = page => page.locator('section[class*="chatPane"]');
const listPane = page => page.locator('aside[class*="listPane"]');
async function ready(page, locale) {
  await page.waitForFunction(() => document.documentElement.dataset.localeReady === 'true');
  await page.locator('#channel-tab-whatsapp').waitFor({ state: 'attached' });
  await page.evaluate(() => document.fonts.ready);
  assert.equal(await page.locator('html').getAttribute('lang'), locale);
}
async function select(page, model) {
  await page.getByRole('button', { name: new RegExp(model.customerName) }).first().click();
  await chatPane(page).getByRole('heading', { name: model.customerName, exact: true }).waitFor();
  await page.getByText(examples[0], { exact: true }).last().waitFor();
}
async function measure(page) {
  return page.evaluate(() => {
    const rect = selector => { const node = document.querySelector(selector); if (!node) return null; const r = node.getBoundingClientRect(), css = getComputedStyle(node); return { x: r.x, y: r.y, width: r.width, height: r.height, display: css.display, direction: css.direction, gap: css.gap, borderRadius: css.borderRadius, backdropFilter: css.backdropFilter, background: css.backgroundColor }; };
    return { viewport: { width: innerWidth, height: innerHeight }, documentWidth: document.documentElement.scrollWidth, shell: rect('.commerce-shell-header'), workspace: rect('[class*="workspace"]'), pageHeader: rect('[class*="pageHeader"]'), channelTabs: rect('[role="tablist"]'), columns: rect('[class*="columns"]'), listPane: rect('aside[class*="listPane"]'), chatPane: rect('section[class*="chatPane"]'), chatHeader: rect('section[class*="chatPane"] > header'), messages: rect('[data-composer]'), footer: rect('[class*="bottomBar"]'), composer: rect('form[class*="composer"]'), sidebar: rect('.commerce-sidebar') };
  });
}
async function capture(page, name, locale) {
  await ready(page, locale);
  const measurement = await measure(page);
  const file = `${name}-${locale}-${measurement.viewport.width}.png`;
  await page.screenshot({ path: path.join(output, file), fullPage: false });
  reports.push({ name, locale, screenshot: file, ...measurement });
  return measurement;
}
async function baseline(browser) {
  for (const locale of ['ar', 'fr']) {
    const state = await fixture(browser, { locale });
    await state.page.goto(`${base}/dashboard/customers`);
    await ready(state.page, locale);
    await select(state.page, state.models[0]);
    await capture(state.page, 'baseline-ai-expanded', locale);
    await state.context.close();
  }
}
async function assertLayout(page, locale, name) {
  await ready(page, locale);
  const result = await page.evaluate(() => {
    const visible = node => { const r = node.getBoundingClientRect(); return !!r.width && !!r.height && getComputedStyle(node).visibility !== 'hidden'; };
    const chat = document.querySelector('section[class*="chatPane"]');
    const list = document.querySelector('aside[class*="listPane"]');
    const tabs = document.querySelector('[role="tablist"]');
    const selectedTab = tabs?.querySelector('[role="tab"][aria-selected="true"]');
    const controlledPanel = selectedTab && document.getElementById(selectedTab.getAttribute('aria-controls'));
    const tabSemantics = { exists: !!controlledPanel, tabOutsidePanel: !!controlledPanel && !controlledPanel.contains(selectedTab), labelledByTab: !!controlledPanel && controlledPanel.getAttribute('aria-labelledby') === selectedTab.id };
    const unnamed = [...document.querySelectorAll('button')].filter(node => visible(node) && !node.textContent.trim() && !node.getAttribute('aria-label') && !node.getAttribute('aria-labelledby') && !node.getAttribute('title')).map(node => node.outerHTML.slice(0, 150));
    const overflowingMessages = [...document.querySelectorAll('[class*="messageContent"]')].filter(node => visible(node) && node.scrollWidth > node.clientWidth + 2).map(node => node.textContent.slice(0, 80));
    const controls = [...(chat?.querySelectorAll('header button') || [])].filter(visible).map(node => { const r = node.getBoundingClientRect(); return { name: node.getAttribute('aria-label') || node.textContent.trim(), x: r.x, right: r.right, width: r.width, height: r.height }; });
    return { documentWidth: document.documentElement.scrollWidth, viewport: innerWidth, unnamed, overflowingMessages, tabsInList: !!list?.contains(tabs), tabSemantics, controls };
  });
  assert.ok(result.documentWidth <= result.viewport + 1, `${name}: document overflow ${result.documentWidth}/${result.viewport}`);
  assert.deepEqual(result.unnamed, [], `${name}: unnamed controls`);
  assert.deepEqual(result.overflowingMessages, [], `${name}: overflowing message text`);
  assert.equal(result.tabsInList, true, `${name}: channel navigation belongs to list pane`);
  assert.deepEqual(result.tabSemantics, { exists: true, tabOutsidePanel: true, labelledByTab: true }, `${name}: selected tab controls the separate labelled list panel`);
  assert.equal(await listPane(page).locator('.lucide-flame, .lucide-zap').count(), 0, 'no decorative lead flame or score lightning in the list');
  for (const control of result.controls) {
    assert.ok(control.x >= -1 && control.right <= result.viewport + 1, `${name}: offscreen action ${control.name}`);
    assert.ok(control.width >= 24 && control.height >= 24, `${name}: small action ${control.name}`);
  }
  assert.equal(await page.locator('html').getAttribute('dir'), locale === 'ar' ? 'rtl' : 'ltr');
  return result;
}
async function assertMessages(page, locale) {
  const results = [];
  for (let i = 0; i < examples.length; i++) {
    const message = page.locator(`[data-message-id="m${i + 1}"]`);
    const content = message.locator('[class*="messageContent"]');
    assert.equal(await content.getAttribute('dir'), 'auto');
    assert.equal(await content.textContent(), examples[i], `message source changed for ${locale}: ${i}`);
    assert.equal(await message.locator('svg[class*="bubbleTail"]').count(), 0);
    assert.equal(await message.locator(':scope > div').first().evaluate(node => getComputedStyle(node).backdropFilter), 'none', 'message bubbles avoid repeated backdrop filters');
    const metadata = message.locator('[class*="messageMetadata"]');
    assert.ok(await metadata.locator('time').count(), 'timestamp remains in metadata');
    assert.ok(await metadata.locator('[class*="senderLabel"]').count(), 'sender remains in metadata');
    const side = await message.evaluate(node => {
      const bubble = node.querySelector('[class*="bubble"]'), bounds = node.getBoundingClientRect(), r = bubble.getBoundingClientRect();
      const content = node.querySelector('[class*="messageContent"]'), prose = content.firstElementChild || content;
      return { role: node.getAttribute('data-message-role'), leftGap: r.left - bounds.left, rightGap: bounds.right - r.right, direction: getComputedStyle(prose).direction };
    });
    assert.equal(side.direction, i === 1 || i === 2 ? 'rtl' : 'ltr', `message direction follows content, not ${locale}`);
    side.physical = side.leftGap <= side.rightGap ? 'left' : 'right';
    results.push(side);
  }
  assert.equal(results[0].physical, results[3].physical, 'customer role placement ignores its text language');
  assert.equal(results[1].physical, results[2].physical, 'AI role placement ignores its text language');
  assert.notEqual(results[0].physical, results[1].physical, 'customer and assistant remain visually distinct');
  assert.equal(await page.locator('[data-message-id="m6"] [class*="messageContent"]').textContent(), longUrl);
  const imageButton = page.getByRole('button', { name: label(locale, 'customers.ui.ouvrir_limage_en_grand'), exact: true });
  await imageButton.waitFor();
  await imageButton.click();
  const lightbox = page.getByRole('dialog', { name: label(locale, 'customers.ui.image_de_la_conversation'), exact: true });
  await lightbox.waitFor();
  assert.equal(await lightbox.locator('img').getAttribute('src'), imageUrl);
  await page.keyboard.press('Escape');
  await lightbox.waitFor({ state: 'hidden' });
  return results;
}
async function backToList(page, locale) {
  const back = chatPane(page).getByRole('button', { name: label(locale, 'customers.ui.retour_a_la_liste_des_conversations'), exact: true });
  if (await back.isVisible()) await back.click();
}
async function finalChecks(browser) {
  const placement = {};
  for (const locale of process.env.LOCALES ? process.env.LOCALES.split(',') : ['ar', 'fr']) {
    for (const width of process.env.VIEWPORTS ? process.env.VIEWPORTS.split(',').map(Number) : [320, 375, 768, 1024, 1440]) {
      const state = await fixture(browser, { locale, width });
      const { page } = state;
      try {
        await page.goto(`${base}/dashboard/customers`);
        await ready(page, locale);
        const newCustomer = page.getByRole('button', { name: label(locale, 'customers.ui.nouveau_client'), exact: true });
        await newCustomer.click();
        await page.getByRole('dialog').waitFor();
        await page.keyboard.press('Escape');
        await page.getByRole('dialog').waitFor({ state: 'hidden' });
        await select(page, state.models[0]);
        const initial = await assertLayout(page, locale, `AI ${locale} ${width}`);
        assert.equal(await chatPane(page).locator('textarea').count(), 0, 'AI ownership hides the active composer');
        const footer = page.locator('[class*="bottomBar"]');
        const footerTakeover = footer.getByRole('button', { name: label(locale, 'customers.ui.prendre_en_charge'), exact: true });
        await footerTakeover.waitFor();
        const footerBox = await footerTakeover.boundingBox();
        assert.ok(footerBox.y + footerBox.height <= 1001 && footerBox.y >= 0, 'footer action remains within viewport');
        const rolePositions = await assertMessages(page, locale);
        if (width === 1440) placement[locale] = rolePositions.map(item => ({ role: item.role, physical: item.physical }));
        await page.locator('[data-composer]').evaluate(node => { node.scrollTop = 0; });
        await capture(page, 'ai-mixed-top', locale);
        await page.locator('[data-composer]').evaluate(node => { node.scrollTop = node.scrollHeight; });
        const lastBox = await page.locator('[data-message-id="m8"]').boundingBox();
        const scrollBox = await page.locator('[data-composer]').boundingBox();
        assert.ok(lastBox.y + lastBox.height <= scrollBox.y + scrollBox.height + 2, 'latest message remains above reserved footer');
        if (width === 1440) {
          const findings = await page.evaluate(contrastAudit);
          contrastEvidence.push({ locale, width, findings });
          assert.deepEqual(findings, [], 'contrast audit for visible text');
        }
        await chatPane(page).getByRole('button', { name: label(locale, 'customers.ui.afficher_le_contexte_client'), exact: true }).click();
        const context = page.getByRole('dialog', { name: label(locale, 'customers.ui.contexte_client'), exact: true });
        await context.waitFor();
        const contextBox = await context.boundingBox();
        assert.ok(contextBox.x >= -1 && contextBox.x + contextBox.width <= width + 1, 'context dialog fits viewport');
        if (width === 320 || width === 1440) await capture(page, 'context-dialog', locale);
        await context.getByRole('tab', { name: label(locale, 'customers.ui.apercu'), exact: true }).waitFor();
        const dialogControls = context.locator(':is(button:not(:disabled), input:not(:disabled), textarea:not(:disabled), select:not(:disabled), a[href], summary, [tabindex="0"]):visible');
        await dialogControls.last().focus();
        await page.keyboard.press('Tab');
        assert.equal(await dialogControls.first().evaluate(node => document.activeElement === node), true, 'context keyboard focus remains trapped');
        await page.keyboard.press('Escape');
        await context.waitFor({ state: 'hidden' });
        await footerTakeover.click();
        await chatPane(page).locator('textarea').waitFor();
        assert.equal(state.models[0].status, 'HUMAN_TAKEN');
        assert.ok(state.requests.some(r => r.pathname.endsWith('/takeover') && r.method === 'POST'));
        const draft = 'Draft Samsung Galaxy S26 — مسودة 20000.00 درهم';
        await chatPane(page).locator('textarea').fill(draft);
        const other = locale === 'ar' ? 'fr' : 'ar';
        await page.locator('.locale-selector select').selectOption(other);
        await ready(page, other);
        assert.equal(await chatPane(page).locator('textarea').inputValue(), draft);
        assert.ok((await chatPane(page).innerText()).includes(state.models[0].customerName));
        await page.locator('.locale-selector select').selectOption(locale);
        await ready(page, locale);
        assert.equal(await chatPane(page).locator('textarea').inputValue(), draft);
        await assertLayout(page, locale, `human ${locale} ${width}`);
        await page.waitForFunction(() => [...document.querySelectorAll('section[class*="chatPane"] header button')].every(button => !button.disabled));
        await capture(page, 'human-draft', locale);
        const sendRequest = page.waitForRequest(request => new URL(request.url()).pathname.endsWith('/send') && request.method() === 'POST');
        await chatPane(page).getByRole('button', { name: label(locale, 'customers.ui.envoyer_le_message'), exact: true }).click();
        assert.equal((await sendRequest).postDataJSON().message, draft);
        await page.locator('[data-message-id="synthetic-sent"]').waitFor();
        await page.getByText(draft, { exact: true }).last().waitFor();
        await chatPane(page).getByRole('button', { name: label(locale, 'customers.ui.rendre_a_lia'), exact: true }).click();
        await footerTakeover.waitFor();
        assert.equal(state.models[0].status, 'AI_HANDLING');
        await chatPane(page).getByRole('button', { name: label(locale, 'customers.ui.resoudre'), exact: true }).click();
        const reopen = page.locator('[class*="bottomBar"]').getByRole('button', { name: label(locale, 'customers.ui.rouvrir_la_conversation'), exact: true });
        await reopen.waitFor();
        assert.equal(state.models[0].status, 'RESOLVED');
        assert.equal(await chatPane(page).locator('textarea').count(), 0);
        await reopen.click();
        await chatPane(page).locator('textarea').waitFor();
        await backToList(page, locale);
        if (width === 1440) {
          await page.getByRole('tab', { name: 'WhatsApp', exact: true }).focus();
          await page.keyboard.press(locale === 'ar' ? 'ArrowLeft' : 'ArrowRight');
          await page.waitForFunction(() => document.getElementById('channel-tab-instagram')?.getAttribute('aria-selected') === 'true');
        } else await page.getByRole('tab', { name: 'Instagram', exact: true }).click();
        await select(page, state.models.find(m => m.channel === 'INSTAGRAM' && m.status === 'AI_HANDLING'));
        await assertLayout(page, locale, `Instagram ${locale} ${width}`);
        await capture(page, 'instagram-ai', locale);
        await backToList(page, locale);
        await page.getByRole('tab', { name: 'WhatsApp', exact: true }).click();
        await select(page, state.models[0]);
        if (width >= 1024) {
          const sidebar = page.locator('.commerce-sidebar'), before = await sidebar.boundingBox();
          await page.locator('.commerce-sidebar-toggle').click();
          await page.waitForFunction(previous => document.querySelector('.commerce-sidebar').getBoundingClientRect().width <= 90, before.width);
          await assertLayout(page, locale, `collapsed ${locale} ${width}`);
          await capture(page, 'sidebar-collapsed', locale);
          await page.locator('.commerce-sidebar-toggle').click();
        } else {
          const menu = page.getByRole('button', { name: label(locale, 'navigation.open'), exact: true });
          await menu.click();
          await page.locator('#mobile-navigation').waitFor();
          await page.keyboard.press('Escape');
          await page.locator('#mobile-navigation').waitFor({ state: 'hidden' });
          assert.equal(await menu.evaluate(node => document.activeElement === node), true);
        }
        if (width === 1440) assert.equal((await measure(page)).shell.height, 56);
        assert.deepEqual(state.errors, [], `${locale} ${width} runtime errors`);
        assert.deepEqual(state.warnings.filter(message => /hydration|did not match|server rendered|Missing translation/i.test(message)), [], `${locale} ${width} hydration/locale warnings`);
      } finally { await state.context.close(); }
    }
  }
  if (placement.ar && placement.fr) assert.deepEqual(placement.ar, placement.fr, 'role placement is physical and independent of the Dashboard locale');
  for (const locale of ['ar', 'fr']) {
    const state = await fixture(browser, { locale, width: 375, single: true });
    await state.page.goto(`${base}/dashboard/customers`); await ready(state.page, locale);
    await state.page.getByRole('button', { name: new RegExp(state.models[0].customerName) }).first().waitFor();
    const meta = await state.page.locator('[class*="listMeta"]').innerText();
    assert.equal(/1 conversations/.test(meta), false, 'French singular grammar');
    if (locale === 'ar') assert.ok(meta.includes('محادثة واحدة'), `Arabic singular grammar: ${meta}`);
    await state.context.close();
  }
  for (const mode of ['empty', 'failure', 'slow']) {
    const state = await fixture(browser, { locale: 'ar', width: 375, [mode]: true });
    await state.page.goto(`${base}/dashboard/customers`); await ready(state.page, 'ar');
    if (mode === 'failure') await state.page.getByRole('alert').first().waitFor();
    else if (mode === 'slow') await state.page.getByRole('status').filter({ hasText: label('ar', 'customers.ui.chargement_des_conversations') }).waitFor();
    else await state.page.waitForFunction(() => !document.querySelector('[data-testid="virtuoso-item-list"]'));
    await assertLayout(state.page, 'ar', mode);
    await capture(state.page, mode, 'ar');
    assert.ok(!(await state.page.locator('body').innerText()).includes('Synthetic untranslated diagnostics'));
    if (mode === 'slow') await state.page.getByRole('button', { name: new RegExp(state.models[0].customerName) }).first().waitFor();
    await state.context.close();
  }
  for (const mode of ['reduced-transparency', 'forced-colors']) {
    const state = await fixture(browser, { locale: 'ar', width: 375, ...(mode === 'forced-colors' ? { forcedColors: 'active' } : {}) });
    if (mode === 'reduced-transparency') {
      const cdp = await state.context.newCDPSession(state.page);
      await cdp.send('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-reduced-transparency', value: 'reduce' }, { name: 'prefers-reduced-motion', value: 'reduce' }] });
    }
    await state.page.goto(`${base}/dashboard/customers`); await ready(state.page, 'ar'); await select(state.page, state.models[0]);
    await assertLayout(state.page, 'ar', mode);
    await capture(state.page, mode, 'ar');
    const computed = await state.page.locator('[class*="bottomBar"]').evaluate(node => ({ backdrop: getComputedStyle(node).backdropFilter, background: getComputedStyle(node).backgroundColor }));
    if (mode === 'reduced-transparency') assert.equal(computed.backdrop, 'none');
    reports[reports.length - 1].fallback = computed;
    await state.context.close();
  }
  assert.deepEqual(runtimeEvidence.flatMap(item => item.errors), [], 'no runtime page errors');
  assert.deepEqual(runtimeEvidence.filter(item => !item.failure).flatMap(item => item.warnings), [], 'no unexpected browser console errors');
}
async function run() {
  const browser = await launchBrowser();
  try { await (process.env.BASELINE === '1' ? baseline(browser) : finalChecks(browser)); }
  catch (error) { failures.push({ message: error.message, stack: error.stack }); throw error; }
  finally { await browser.close(); fs.writeFileSync(path.join(output, process.env.BASELINE === '1' ? 'baseline-report.json' : 'report.json'), JSON.stringify({ base, reports, failures, runtime: runtimeEvidence, contrast: contrastEvidence, syntheticOnly: true }, null, 2)); }
  console.log(JSON.stringify({ mode: process.env.BASELINE === '1' ? 'baseline' : 'final', captures: reports.length, pageErrors: runtimeEvidence.flatMap(item => item.errors).length, consoleErrors: runtimeEvidence.flatMap(item => item.warnings).length, hydrationWarnings: runtimeEvidence.flatMap(item => item.warnings).filter(message => /hydration|did not match|server rendered/i.test(message)).length, contrastAudits: contrastEvidence.length, contrastFindings: contrastEvidence.flatMap(item => item.findings).length, output }));
}
module.exports = { fixture, examples, longUrl, measure };
if (require.main === module) run().catch(error => { console.error(error); process.exitCode = 1; });
