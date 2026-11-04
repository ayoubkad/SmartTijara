const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const os = require('node:os');
const { chromium } = require('playwright');
const auditRendered = require('./commerce-accessibility.cjs');

(async () => {
  const base = process.env.MEDIA_TEST_URL || 'http://127.0.0.1:3111';
  const output = process.env.MEDIA_TEST_OUTPUT || path.join(os.tmpdir(), 'smarttijara-instagram-message-media');
  fs.mkdirSync(output, { recursive: true });
  const browser = await chromium.launch({ headless: true, executablePath: process.env.CHROME_PATH || '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome' });
  const context = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
  const page = await context.newPage();
  const failures = [], external = [], accessRequests = [];
  const image = fs.readFileSync(path.resolve(__dirname, '../public/images/landing/hero-stage-grid.png'));
  const timestamp = '2026-10-20T10:00:00Z';
  const conversation = { id: 'synthetic-conversation', channel: 'INSTAGRAM', providerExternalId: '123456789', integrationId: 'synthetic-integration', customerPhone: null,
    customerName: 'Client Instagram de test', status: 'AI_HANDLING', lastMessage: 'Images de la conversation', lastMessageRole: 'CUSTOMER', lastActivity: timestamp, priorityScore: 0, unreadCount: 0 };
  const attachment = (id, status = 'READY') => ({ id, position: 0, providerType: 'image', mediaType: 'image', status, revision: 1 });
  const messages = [
    { id: 'incoming-image', role: 'CUSTOMER', content: 'Voici ma photo.', createdAt: timestamp, mediaRevision: 1, attachments: [attachment('incoming-attachment')] },
    { id: 'outgoing-image', role: 'AI', content: 'Photo du produit du catalogue.', createdAt: '2026-10-20T10:01:00Z', deliveryStatus: 'SENT', mediaRevision: 1, attachments: [attachment('outgoing-attachment')] },
    { id: 'pending-image', role: 'CUSTOMER', content: '', createdAt: '2026-10-20T10:02:00Z', mediaRevision: 1, attachments: [attachment('pending-attachment', 'PENDING')] },
    { id: 'unsupported-media', role: 'CUSTOMER', content: '', createdAt: '2026-10-20T10:03:00Z', mediaRevision: 1, attachments: [attachment('unsupported-attachment', 'UNSUPPORTED')] },
  ];
  page.on('pageerror', error => failures.push(error.message));
  await page.addInitScript(() => {
    localStorage.setItem('token', 'synthetic-media-test-token');
    localStorage.setItem('sellerId', 'synthetic-seller');
    window.testStreams = [];
    window.EventSource = class extends EventTarget {
      constructor(url) { super(); this.url = url; this.readyState = 1; window.testStreams.push(this); setTimeout(() => this.onopen?.(), 10); }
      close() { this.readyState = 2; }
    };
  });
  await context.route('**/*', async route => {
    const url = new URL(route.request().url());
    const headers = { 'access-control-allow-origin': base, 'access-control-allow-credentials': 'true', 'access-control-allow-headers': 'authorization,content-type,cache-control,pragma,x-xsrf-token', 'access-control-allow-methods': 'GET,POST,OPTIONS' };
    const reply = value => route.fulfill({ headers, json: value });
    if (route.request().method() === 'OPTIONS') return route.fulfill({ headers, status: 204 });
    if (url.hostname === 'res.cloudinary.com') return route.fulfill({ contentType: 'image/png', body: image });
    if (url.pathname.startsWith('/ai-api/')) url.pathname = url.pathname.slice('/ai-api'.length);
    if (url.pathname === '/health') return reply({ status: 'UP' });
    if (url.pathname === '/api/auth/profile') return reply({ id: 'synthetic-seller', name: 'Boutique de test', email: 'synthetic@example.test', plan: 'PRO', personalPhone: '+212600000000', whatsappStatus: 'READY' });
    if (url.pathname === '/api/v1/settings/whatsapp-status') return reply({ whatsapp_connected: true, connectivity_state: 'CONNECTED' });
    if (url.pathname === '/api/integrations/instagram') return reply({ enabled: true, status: 'CONNECTED', integrationId: conversation.integrationId });
    if (url.pathname === '/api/conversations/counts') return reply({ all: 1, aiHandling: 1, humanTaken: 0, requiresAttention: 0, hotLead: 0, resolved: 0 });
    if (url.pathname === '/api/conversations') return reply({ content: url.searchParams.get('channel') === 'WHATSAPP' ? [] : [conversation], last: true });
    if (url.pathname === '/api/orders/customer') return reply([]);
    if (url.pathname.endsWith('/access')) {
      accessRequests.push({ path: url.pathname, authorization: route.request().headers().authorization });
      return reply({ url: 'https://res.cloudinary.com/synthetic/image/authenticated/example.png?signature=synthetic', expiresAt: '2099-01-01T00:00:00Z' });
    }
    if (url.pathname.startsWith('/api/conversations/')) return reply({ summary: conversation, messages, nextCursor: null });
    if (url.pathname.startsWith('/api/')) return reply({});
    if (['127.0.0.1', 'localhost'].includes(url.hostname)) return route.continue();
    external.push(url.hostname);
    return route.abort();
  });
  const waitForImages = count => page.waitForFunction(expected => document.querySelectorAll('button[aria-label="Ouvrir l’image en grand"]').length === expected
    && Array.from(document.querySelectorAll('button[aria-label="Ouvrir l’image en grand"] img')).every(element => element.complete && element.naturalWidth > 0), count);
  const capture = async name => {
    assert.deepEqual(await page.evaluate(auditRendered, '[aria-label="Conversation active"] *'), []);
    assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth));
    await page.screenshot({ path: path.join(output, `${name}.png`) });
  };
  try {
    await page.goto(`${base}/dashboard/customers?channel=INSTAGRAM&selected=${conversation.id}`);
    await waitForImages(2);
    await page.getByText('Pièce jointe non prise en charge.', { exact: true }).waitFor();
    await page.getByText('Chargement de l’image…', { exact: true }).waitFor();
    assert.ok(accessRequests.every(request => request.authorization === 'Bearer synthetic-media-test-token'));
    await capture('desktop');
    const opener = page.getByRole('button', { name: 'Ouvrir l’image en grand' }).first();
    await opener.click();
    const dialog = page.getByRole('dialog', { name: 'Image de la conversation' });
    await dialog.waitFor();
    await page.keyboard.press('Tab');
    assert.equal(await dialog.evaluate(element => element.contains(document.activeElement)), true);
    await page.keyboard.press('Shift+Tab');
    assert.equal(await dialog.evaluate(element => element.contains(document.activeElement)), true);
    await page.keyboard.press('Escape');
    assert.equal(await opener.evaluate(element => document.activeElement === element), true);
    messages[2] = { ...messages[2], mediaRevision: 2, attachments: [attachment('pending-attachment')] };
    await page.evaluate(({ conversationId, message }) => window.testStreams.find(stream => stream.readyState === 1 && stream.url.includes('/api/conversations/stream'))
      .dispatchEvent(new MessageEvent('message', { data: JSON.stringify({ conversationId, message }) })), { conversationId: conversation.id, message: messages[2] });
    await waitForImages(3);
    await page.reload();
    await waitForImages(3);
    await page.setViewportSize({ width: 390, height: 844 });
    await page.getByText('Client Instagram de test', { exact: true }).first().click();
    await waitForImages(3);
    await capture('mobile');
    await page.getByRole('button', { name: 'Ouvrir l’image en grand' }).first().click();
    await dialog.waitFor();
    await page.screenshot({ path: path.join(output, 'mobile-fullscreen.png') });
    await dialog.getByRole('button', { name: 'Fermer l’image' }).click();
    assert.deepEqual(failures, []);
    assert.deepEqual(external, []);
    console.log(JSON.stringify({ result: 'PASS', incoming: true, outgoing: true, sse: true, reload: true, keyboard: true, mobile: true, accessRequests: accessRequests.length, output }));
  } finally { await browser.close(); }
})().catch(error => { console.error(error); process.exitCode = 1; });
