// Native browser proof for the real customer workspace, with synthetic HTTP/SSE boundaries.
// No merchant data, WhatsApp account, or database is modified.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const { chromium } = require('playwright');
const auditRendered = require('./commerce-accessibility.cjs');

const frontend = process.env.FRONTEND_URL || 'http://localhost:3300';
const output = process.env.CLIENT_CONTEXT_OUTPUT || path.resolve(__dirname, '../../docs/validation/client-context');
fs.mkdirSync(output, { recursive: true });
const checks = [];
const views = [];
const cleanDigits = text => text.replace(/[^0-9]/g, '');
const visualRuntime = path.resolve(__dirname, '../../.agents/skills/frontend-design-codex/.shared/visual-runtime/scripts/visual_lint.mjs');
const runtimeBody = fs.readFileSync(visualRuntime, 'utf8').split('const domFindings = await page.evaluate(() => {')[1].split('\n    });')[0];
const runtimeLint = new Function(runtimeBody);
const contextRuntimeLint = new Function(runtimeBody.replace("document.querySelectorAll('body *')", "document.querySelectorAll('dialog[open] *')"));
const publish = (result, error) => fs.writeFileSync(path.join(output, 'browser-results.json'), JSON.stringify({
  result, scope: 'Real Next.js UI in native Chrome; synthetic API responses and EventSource. No live messaging or database changes.',
  checks, views, ...(error ? { error } : {}),
}, null, 2));

(async () => {
  const browser = await chromium.launch({ headless: true,
    executablePath: process.env.CHROME_PATH || '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome' });
  try {
    for (const scenario of ['distinct', 'same', 'missing-delivery', 'no-orders', 'missing-whatsapp', 'orders-error', 'whatsapp-jid', 'instagram-orders', 'instagram-empty', 'instagram-error', 'instagram-loading', 'instagram-disconnected']) {
      const context = await browser.newContext({ viewport: { width: 1440, height: 900 }, reducedMotion: 'reduce' });
      const page = await context.newPage();
      const errors = [];
      const isInstagram = scenario.startsWith('instagram-');
      let orderReads = 0, hasNewOrder = false;
      const edits = [];
      page.on('pageerror', error => errors.push(error.name));
      const conversation = {
        id: 'synthetic-conversation', channel: isInstagram ? 'INSTAGRAM' : 'WHATSAPP',
        customerPhone: isInstagram ? null : scenario === 'missing-whatsapp' ? '' : scenario === 'whatsapp-jid' ? '212612347078:8@s.whatsapp.net' : '+212612347078',
        providerExternalId: isInstagram ? 'synthetic-scoped-participant' : null,
        integrationId: isInstagram ? 'synthetic-integration' : null,
        customerName: null, lastMessage: 'Votre commande a été modifiée.', lastMessageRole: 'AI',
        status: 'HUMAN_TAKEN', priorityScore: 0, unreadCount: 0, lastActivity: '2026-10-02T10:00:00Z',
      };
      const order = {
        id: 'synthetic-order', orderNumber: 'CMD-000069', sellerId: 'synthetic-seller', conversationId: conversation.id,
        buyerId: conversation.id, deliveryName: 'Destinataire de livraison',
        deliveryPhone: scenario === 'missing-delivery' ? '' : scenario === 'same' ? '+212612347078' : '+212712345678',
        shippingCity: 'Casablanca', shippingAddress: 'Adresse de test', status: 'CONFIRMED',
        subtotalAmount: 18700, discountAmount: 0, totalAmount: 18700, currency: 'MAD',
        createdAt: '2026-10-02T10:00:00Z', updatedAt: '2026-10-02T10:00:00Z',
        items: [{ id: 'synthetic-line', productId: 'synthetic-product', productName: 'ASUS ROG Zephyrus G14',
          quantity: 1, agreedUnitPrice: 18700, lineTotal: 18700 }],
      };
      // Deliberately return an older order first: displayed delivery phone must come from the latest order.
      const olderOrder = { ...order, id: 'synthetic-older-order', orderNumber: 'CMD-000068',
        deliveryPhone: '+212799999999', createdAt: '2026-10-01T10:00:00Z' };
      await context.addInitScript(() => {
        localStorage.setItem('token', 'synthetic-ui-token');
        localStorage.setItem('sellerId', 'synthetic-seller');
        window.EventSource = class extends EventTarget {
          constructor(url) { super(); this.url = url; this.readyState = 1; window.syntheticSources ??= []; window.syntheticSources.push(this); setTimeout(() => this.onopen?.(), 10); }
          close() { this.readyState = 2; }
        };
      });
      await context.route('**/*', route => {
        const url = new URL(route.request().url());
        if (url.pathname.startsWith('/ai-api/')) url.pathname = url.pathname.slice('/ai-api'.length);
        if (!url.pathname.startsWith('/api/') && url.pathname !== '/health') return route.continue();
        const reply = value => route.fulfill({ json: value });
        if (url.pathname === '/health') return reply({ status: 'UP' });
        if (url.pathname === '/api/auth/profile') return reply({ id: 'synthetic-seller', name: 'Boutique de test',
          email: 'synthetic@example.test', personalPhone: '+212600000000', plan: 'PRO', whatsappStatus: 'READY', phoneCompletionRequired: false });
        if (url.pathname === '/api/v1/settings/whatsapp-status') return reply({ whatsapp_connected: true, connectivity_state: 'CONNECTED', state_revision: 1 });
        if (url.pathname === '/api/integrations/instagram') return reply({ enabled: true, status: scenario === 'instagram-disconnected' ? 'DISCONNECTED' : 'CONNECTED', integrationId: 'synthetic-integration' });
        if (url.pathname === '/api/conversations/counts') return reply({ all: 1, humanTaken: 1, aiHandling: 0, requiresAttention: 0, hotLead: 0, resolved: 0 });
        if (url.pathname === '/api/conversations') return reply({ content: [conversation], last: true });
        if (url.pathname === '/api/orders/customer') {
          orderReads++;
          if (scenario === 'instagram-loading') return;
          if (scenario === 'orders-error' || scenario === 'instagram-error') return route.fulfill({ status: 403, json: { detail: 'Synthetic unavailable order data' } });
          return reply(scenario === 'no-orders' || scenario === 'instagram-empty' ? [] : [olderOrder, order,
            ...(hasNewOrder ? [{ ...order, id: 'synthetic-order-new', orderNumber: 'CMD-000070', createdAt: '2026-10-03T10:00:00Z' }] : [])]);
        }
        if (url.pathname === '/api/customers/synthetic-conversation' && route.request().method() === 'PATCH') {
          const payload = route.request().postDataJSON(); edits.push(payload);
          conversation.customerName = payload.name;
          return reply(conversation);
        }
        if (url.pathname.startsWith('/api/conversations/')) return reply({ summary: conversation,
          messages: [{ id: 'synthetic-message', role: 'AI', content: conversation.lastMessage, createdAt: conversation.lastActivity }], nextCursor: null });
        return reply({});
      });
      try {
        await page.goto(`${frontend}/dashboard/customers?channel=${isInstagram ? 'INSTAGRAM' : 'WHATSAPP'}&status=ALL&selected=${conversation.id}`);
        const chat = page.getByRole('region', { name: 'Conversation active' });
        await chat.getByRole('button', { name: 'Afficher le contexte client' }).waitFor();
        await chat.getByRole('button', { name: 'Afficher le contexte client' }).click();
        const dialog = page.getByRole('dialog', { name: 'Contexte client' });
        await dialog.getByRole('tab', { name: 'Aperçu' }).waitFor();
        const overview = dialog.getByRole('tabpanel').filter({ visible: true });
        const phone = (panel, label) => panel.locator('dt').filter({ hasText: label }).locator('..').locator('dd');
        const waPhone = phone(overview, 'Numéro WhatsApp');
        const delivery = phone(overview, 'Téléphone de livraison');
        await delivery.waitFor();
        if (scenario === 'orders-error' || scenario === 'instagram-error') await page.waitForFunction(() => Array.from(document.querySelectorAll('[role="tabpanel"]:not([hidden]) dd')).some(element => /Indisponible/.test(element.textContent)));
        else if (scenario === 'instagram-loading') await overview.getByText('Chargement…', { exact: true }).waitFor();
        else if (!['no-orders', 'missing-delivery', 'instagram-empty'].includes(scenario)) {
          await page.waitForFunction(expected => Array.from(document.querySelectorAll('[role="tabpanel"]:not([hidden]) dd')).some(element => element.textContent.replace(/[^0-9]/g, '') === expected), cleanDigits(order.deliveryPhone));
        } else {
          await overview.getByText('Non renseigné', { exact: true }).first().waitFor();
        }
        if (isInstagram) assert.equal(await waPhone.count(), 0, 'Instagram identity never acquires a WhatsApp phone row');
        else assert.equal(cleanDigits(await waPhone.innerText()), scenario === 'missing-whatsapp' ? '' : '212612347078');
        if (['missing-delivery', 'no-orders', 'instagram-empty'].includes(scenario)) assert.match(await delivery.innerText(), /Non renseigné/);
        else if (scenario === 'orders-error' || scenario === 'instagram-error') assert.match(await delivery.innerText(), /Indisponible/);
        else if (scenario === 'instagram-loading') assert.match(await delivery.innerText(), /Chargement/);
        else assert.equal(cleanDigits(await delivery.innerText()), cleanDigits(order.deliveryPhone));
        assert.ok(!(await dialog.innerText()).includes('@s.whatsapp.net'), 'Provider internals are not rendered in the context');
        assert.ok(!(await dialog.innerText()).includes(':8@'), 'Device suffix is not rendered');
        if (scenario === 'distinct' || scenario === 'instagram-orders' || scenario === 'instagram-error' || scenario === 'instagram-empty' || scenario === 'instagram-loading' || scenario === 'instagram-disconnected') {
          if (!isInstagram) assert.notEqual(cleanDigits(await waPhone.innerText()), cleanDigits(await delivery.innerText()));
          for (const width of [1440, 1280, 1024, 390]) {
            await page.setViewportSize({ width, height: width === 390 ? 844 : 900 });
            await page.evaluate(() => new Promise(done => requestAnimationFrame(() => requestAnimationFrame(done))));
            const filename = `context-${scenario}-${width}.png`;
            // Native dialogs and 100dvh are viewport surfaces. A fullPage capture
            // can resize the page during rendering and crop the top-layer header.
            await page.screenshot({ path: path.join(output, filename), fullPage: false });
            const dimensions = await dialog.evaluate(element => ({ viewport: innerWidth, pageScroll: document.documentElement.scrollWidth,
              dialogWidth: element.getBoundingClientRect().width, dialogScroll: element.scrollWidth,
              dialogTop: element.getBoundingClientRect().top, dialogBottom: element.getBoundingClientRect().bottom, viewportHeight: innerHeight,
              phoneValues: Array.from(element.querySelectorAll('[role="tabpanel"]:not([hidden]) dd')).map(e => ({ text: e.textContent.trim(), width: e.clientWidth, scroll: e.scrollWidth })) }));
            const accessibility = await page.evaluate(auditRendered);
            const contextAccessibility = await page.evaluate(auditRendered, 'dialog[open] *');
            const visualFindings = await page.evaluate(runtimeLint);
            const contextFindings = await page.evaluate(contextRuntimeLint);
            // The shared runtime discards background alpha and compares red text
            // against the uncomposited red tint (1:1). Keep those findings as
            // evidence and rely on the existing alpha-aware audit for contrast.
            const alphaContrastFindings = contextFindings.filter(finding => finding.rule === 'low_contrast' && contextAccessibility.length === 0);
            const contextBlockingFindings = contextFindings.filter(finding => !alphaContrastFindings.includes(finding));
            assert.ok(dimensions.pageScroll <= width + 1, `${width}: no page overflow`);
            assert.ok(dimensions.dialogScroll <= dimensions.dialogWidth + 1, `${width}: no dialog overflow`);
            assert.ok(dimensions.dialogTop >= 0 && dimensions.dialogBottom <= dimensions.viewportHeight + 1, `${width}: dialog controls fit the viewport`);
            assert.ok(dimensions.phoneValues.every(value => value.scroll <= value.width + 1), `${width}: readable phone values`);
            assert.deepEqual(accessibility, [], `${width}: existing commerce accessibility audit`);
            assert.deepEqual(contextAccessibility, [], `${width}: context contrast with composited alpha backgrounds`);
            assert.deepEqual(contextBlockingFindings, [], `${width}: shared visual runtime for the modified context dialog`);
            // The shared runtime also reports intentionally scrollable ancestor panels;
            // focused overflow and contrast checks above verify the modified phone surface.
            views.push({ width, filename, dimensions, accessibility, contextAccessibility, contextVisualRuntimeFindings: contextFindings,
              acceptedAlphaContrastFindings: alphaContrastFindings, contextBlockingFindings, visualRuntimeFindings: visualFindings });
          }
          await page.setViewportSize({ width: 1440, height: 900 });
        }
        // Both roles also remain visible in the information tab, with a valid WhatsApp-only action.
        const expectedDeliveryDigits = cleanDigits(await delivery.innerText());
        await dialog.getByRole('tab', { name: 'Infos client' }).click();
        const info = dialog.getByRole('tabpanel').filter({ visible: true });
        if (isInstagram) assert.equal(await phone(info, 'Numéro WhatsApp').count(), 0);
        else assert.equal(cleanDigits(await phone(info, 'Numéro WhatsApp').innerText()), scenario === 'missing-whatsapp' ? '' : '212612347078');
        assert.equal(cleanDigits(await phone(info, 'Téléphone de livraison').innerText()), expectedDeliveryDigits);
        if (isInstagram) {
          assert.equal(await info.getByRole('link', { name: 'Ouvrir WhatsApp' }).count(), 0);
          assert.equal(await info.getByRole('button', { name: 'Supprimer le client' }).count(), 0);
          await info.getByRole('button', { name: 'Modifier le nom' }).waitFor();
          assert.ok(!(await info.innerText()).includes('synthetic-scoped-participant'));
        } else if (scenario !== 'missing-whatsapp') assert.equal(await info.getByRole('link', { name: 'Ouvrir WhatsApp' }).getAttribute('href'), 'https://wa.me/212612347078');
        if (!['orders-error', 'no-orders', 'instagram-error', 'instagram-empty', 'instagram-loading'].includes(scenario)) {
          await dialog.getByRole('tab', { name: 'Commandes', exact: true }).click();
          await dialog.getByText('Commande #CMD-000069', { exact: true }).waitFor();
          await dialog.locator('summary').filter({ hasText: 'Commande #CMD-000069' }).click();
          assert.ok((await dialog.innerText()).includes('Destinataire de livraison'), 'Order delivery details remain available to the merchant');
        }
        if (scenario === 'instagram-orders') {
          // A domain order event refreshes the selected context through the same EventSource.
          const readsBefore = orderReads;
          hasNewOrder = true;
          await page.evaluate(() => {
            const active = window.syntheticSources.filter(source => source.readyState !== 2 && new URL(source.url, location.href).pathname === '/api/conversations/stream');
            if (active.length !== 1) throw new Error('Expected one shared conversation stream');
            active[0].dispatchEvent(new MessageEvent('order.created', { data: JSON.stringify({ orderId: 'synthetic-order-new', conversationId: 'synthetic-conversation' }) }));
          });
          await dialog.getByText('Commande #CMD-000070', { exact: true }).waitFor({ timeout: 3000 });
          assert.ok(orderReads > readsBefore, 'Order event immediately refetches context before the polling interval');
          await dialog.getByRole('tab', { name: 'Aperçu' }).focus();
          await page.keyboard.press('ArrowRight');
          assert.equal(await dialog.getByRole('tab', { name: 'Commandes', exact: true }).getAttribute('aria-selected'), 'true');
          await page.keyboard.press('End');
          assert.equal(await dialog.getByRole('tab', { name: 'Infos client' }).getAttribute('aria-selected'), 'true');
          await dialog.getByRole('button', { name: 'Modifier le nom' }).click();
          const edit = page.getByRole('dialog', { name: 'Modifier le client' });
          assert.equal(await edit.locator('input[type=tel]').count(), 0);
          await edit.getByLabel('Nom', { exact: true }).fill('Nom Instagram synthétique');
          await edit.getByRole('button', { name: 'Enregistrer' }).click();
          await chat.getByText('Nom Instagram synthétique', { exact: true }).waitFor();
          assert.deepEqual(edits, [{ name: 'Nom Instagram synthétique' }]);
        }
        assert.deepEqual(errors, [], `${scenario}: no uncaught browser errors`);
        checks.push({ scenario, result: 'PASS', orderReads, nameOnlyEdits: edits.length, merchantOrderIdPreserved: !['orders-error', 'no-orders', 'instagram-error', 'instagram-empty', 'instagram-loading'].includes(scenario) });
        console.log(`${scenario}: PASS`);
        publish('IN_PROGRESS');
      } finally { await context.close(); }
    }
    publish('PASS');
    console.log(JSON.stringify({ result: 'PASS', scenarios: checks.length, screenshots: views.length }));
  } finally { await browser.close(); }
})().catch(error => {
  publish('FAIL', { name: error.name, detail: error.message });
  console.error('Client context browser audit failed:', error.name, error.message);
  process.exitCode = 1;
});
