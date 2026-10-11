// Run against localhost; every API/provider request is mocked and no account login occurs.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const { chromium } = require('playwright');
const auditRendered = require('./commerce-accessibility.cjs');

async function run(options = {}) {
  const output = options.output || path.resolve(__dirname, '../../docs/validation/instagram');
  fs.mkdirSync(output, { recursive: true });
  const browser = await chromium.launch({ headless: true, executablePath: '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome' });
  const context = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
  const page = await context.newPage();
  const errors = [], checks = [], screenshots = [], imports = [], sent = [], releases = [];
  let orderReads = 0;
  let ig = { enabled: true, status: 'DISCONNECTED', integrationId: null, accountId: null, username: null, accountType: null, tokenExpiresAt: null, scopes: [], apiVersion: 'v26.0', storiesEnabled: false };
  let authUrl = 'https://evil.example/oauth/authorize';
  let sendErrorCode = null;
  const now = new Date().toISOString();
  const wa = { id: 'wa-1', channel: 'WHATSAPP', customerPhone: '+212600112233', customerName: 'Client WhatsApp', lastMessage: 'Historique WhatsApp', lastMessageRole: 'CUSTOMER', status: 'HUMAN_TAKEN', priorityScore: 0, unreadCount: 0, lastActivity: now };
  const first = { ...wa, id: 'ig-1', channel: 'INSTAGRAM', customerPhone: null, customerName: 'Salma Instagram', providerExternalId: 'synthetic-sender-1', integrationId: 'ig-connection-1', lastMessage: 'Bonjour depuis Instagram' };
  const second = { ...first, id: 'ig-2', customerName: 'Youssef Instagram', providerExternalId: 'synthetic-sender-2', lastMessage: 'Deuxième conversation Instagram' };
  const foreign = { ...first, id: 'ig-foreign', customerName: 'Ancienne connexion Instagram', integrationId: 'ig-connection-old', providerExternalId: 'synthetic-sender-foreign' };
  const conversations = [first, second, foreign, wa];
  const base = options.base || 'http://127.0.0.1:3100';
  page.on('pageerror', error => errors.push(error.message));
  page.on('dialog', dialog => dialog.accept());
  await page.addInitScript(() => {
    localStorage.setItem('token', 'synthetic-ui-token');
    localStorage.setItem('sellerId', 'synthetic-seller');
    window.testStreams = [];
    window.EventSource = class extends EventTarget {
      constructor(url) { super(); this.url = url; this.readyState = 1; window.testStreams.push(this); setTimeout(() => this.onopen?.(), 10); }
      close() { this.readyState = 2; }
    };
  });
  await context.route('**/*', async route => {
    const url = new URL(route.request().url());
    if (url.pathname.startsWith('/ai-api/')) url.pathname = url.pathname.slice('/ai-api'.length);
    if (url.hostname === 'www.instagram.com') return route.fulfill({ contentType: 'text/html', body: '<p>Mock Instagram authorization destination</p>' });
    if (!url.pathname.startsWith('/api/') && url.pathname !== '/health') return route.continue();
    const reply = value => route.fulfill({ json: value });
    if (url.pathname === '/health') return reply({ status: 'UP' });
    if (url.pathname === '/api/auth/profile') return reply({ id: 'synthetic-seller', name: 'Boutique de test', email: 'demo@example.test', plan: 'PRO', personalPhone: '+212600000000', whatsappStatus: 'DISCONNECTED_MANUAL' });
    if (url.pathname === '/api/v1/settings/whatsapp-status') return reply({ whatsapp_connected: false, connectivity_state: 'DISCONNECTED_MANUAL' });
    if (url.pathname === '/api/integrations/instagram') return reply(ig);
    if (url.pathname.endsWith('/instagram/connect')) return reply({ authorizationUrl: authUrl });
    if (url.pathname.endsWith('/instagram/disconnect')) { ig = { ...ig, status: 'DISCONNECTED' }; return reply(ig); }
    if (url.pathname.endsWith('/instagram/media/import')) {
      imports.push(route.request().postDataJSON());
      return reply(imports.length === 1 ? { status: 'PARTIAL', imported: 2, pages: 1, nextCursor: 'synthetic-resume', reason: 'TIME_LIMIT' } : { status: 'COMPLETE', imported: 1, pages: 1, nextCursor: null, reason: null });
    }
    if (url.pathname.endsWith('/instagram/media')) return reply({ items: [
      { id: 'media-1', mediaType: 'VIDEO', source: 'FEED', timestamp: now, permalink: 'https://www.instagram.com/p/synthetic/', mediaUrl: 'https://unrequested.example/video.mp4', thumbnailUrl: null, children: [], childrenPartial: false },
      { id: 'media-2', mediaType: 'CAROUSEL_ALBUM', source: 'FEED', timestamp: now, permalink: null, mediaUrl: null, thumbnailUrl: null, children: [{ id: 'child-1' }], childrenPartial: true },
    ].map(item => ({ ...item, source: url.searchParams.get('stories') === 'true' ? 'STORY' : 'FEED' })), nextCursor: url.searchParams.has('before') ? null : '1' });
    if (url.pathname === '/api/conversations/counts') return reply({ all: 4, humanTaken: 4, aiHandling: 0, requiresAttention: 0, hotLead: 0, resolved: 0 });
    if (url.pathname === '/api/conversations') return reply({ content: conversations, last: true });
    if (url.pathname === '/api/orders/customer') { orderReads++; return reply([]); }
    const conversation = conversations.find(item => url.pathname.includes(item.id)) || first;
    if (url.pathname.endsWith('/release')) {
      releases.push(conversation.id);
      Object.assign(conversation, { status: 'AI_HANDLING' });
      return reply(conversation);
    }
    if (url.pathname.endsWith('/takeover')) {
      Object.assign(conversation, { status: 'HUMAN_TAKEN' });
      return reply(conversation);
    }
    if (url.pathname.endsWith('/send')) {
      if (sendErrorCode) return route.fulfill({ status: sendErrorCode === 'INSTAGRAM_MESSAGE_TOO_LONG' ? 400 : 409, json: { code: sendErrorCode } });
      const payload = route.request().postDataJSON(); sent.push({ id: conversation.id, ...payload });
      Object.assign(conversation, { lastMessage: payload.message, lastMessageRole: 'HUMAN', lastMessageId: 'sent-1', lastActivity: new Date().toISOString() });
      return reply(conversation);
    }
    if (url.pathname.startsWith('/api/conversations/')) return reply({ summary: conversation, messages: [{ id: `${conversation.id}-message`, role: conversation.lastMessageRole, content: conversation.lastMessage, createdAt: now }], nextCursor: null });
    return reply({});
  });
  const visible = async locator => locator.waitFor({ state: 'visible', timeout: 30000 });
  const capture = async (name, selector) => {
    const lint = await page.evaluate(auditRendered, `${selector} *`);
    assert.deepEqual(lint, [], `${name} visual lint`);
    const dimensions = await page.evaluate(() => ({ width: innerWidth, scrollWidth: document.documentElement.scrollWidth }));
    assert.ok(dimensions.scrollWidth <= dimensions.width, `${name} horizontal overflow`);
    const file = path.join(output, `${name}.png`);
    await page.locator(selector).screenshot({ path: file });
    screenshots.push({ name, file, lint, ...dimensions });
  };
  try {
    await page.goto(`${base}/dashboard/settings?instagram=denied`);
    const settings = page.locator('#instagram-integration');
    await visible(settings.getByRole('button', { name: 'Connecter Instagram', exact: true }));
    await visible(settings.getByText(/La connexion a été annulée/));
    assert.ok(!page.url().includes('instagram='), 'Callback status is removed from URL');
    await settings.getByRole('button', { name: 'Connecter Instagram', exact: true }).click();
    await visible(settings.getByText('Impossible de démarrer la connexion Instagram. Veuillez réessayer.'));
    assert.ok(page.url().startsWith(base), 'Untrusted OAuth URL is rejected');
    await capture('settings-disconnected-desktop', '#instagram-integration');
    checks.push('Disconnected account, denied callback, unsafe authorization URL rejected');
    authUrl = 'https://www.instagram.com/oauth/authorize?client_id=synthetic';
    await settings.getByRole('button', { name: 'Connecter Instagram', exact: true }).click();
    await page.waitForURL('https://www.instagram.com/**');
    checks.push('Connect follows only mocked Instagram authorization destination');
    ig = { ...ig, status: 'CONNECTED', integrationId: first.integrationId, username: 'boutique_demo', accountId: 'synthetic-account', accountType: 'BUSINESS' };
    await page.goto(`${base}/dashboard/settings?instagram=connected`);
    await visible(settings.getByText('Instagram connecté.', { exact: true }));
    await settings.locator('summary').click();
    await visible(settings.getByText('Vidéo', { exact: true }));
    assert.equal(await settings.getByRole('checkbox').count(), 0, 'Unverified Stories option is hidden');
    assert.equal(await settings.locator('img, video').count(), 0, 'Metadata list requests no remote binaries');
    await settings.getByRole('button', { name: 'Actualiser les publications' }).click();
    await visible(settings.getByRole('button', { name: 'Continuer l’import' }));
    await settings.getByRole('button', { name: 'Continuer l’import' }).click();
    await visible(settings.getByText(/Import terminé/));
    assert.deepEqual(imports, [{ stories: false }, { stories: false, after: 'synthetic-resume' }]);
    const previousRequest = page.waitForRequest(request => new URL(request.url()).searchParams.get('before') === '1');
    await settings.getByRole('button', { name: 'Publications précédentes' }).click();
    await previousRequest;
    await visible(settings.getByRole('button', { name: 'Revenir aux plus récentes' }));
    await settings.getByRole('button', { name: 'Revenir aux plus récentes' }).click();
    await capture('settings-connected-desktop', '#instagram-integration');
    await page.setViewportSize({ width: 390, height: 844 });
    await capture('settings-connected-mobile', '#instagram-integration');
    await settings.getByRole('button', { name: 'Déconnecter Instagram' }).click();
    await visible(settings.getByText(/Instagram déconnecté. Votre historique reste disponible/));
    await visible(settings.getByText('Vidéo', { exact: true }));
    checks.push('Metadata import bounded continuation, stored paging, Stories gate, history after disconnect');
    ig = { ...ig, status: 'CONNECTED', storiesEnabled: true };
    await page.goto(`${base}/dashboard/settings`);
    await visible(settings.getByRole('button', { name: 'Déconnecter Instagram' }));
    await settings.locator('summary').click();
    const storiesRead = page.waitForRequest(request => new URL(request.url()).pathname.endsWith('/instagram/media') && new URL(request.url()).searchParams.get('stories') === 'true');
    await settings.getByRole('checkbox', { name: 'Stories disponibles' }).check();
    await storiesRead;
    await visible(settings.getByText('Story · Vidéo', { exact: true }));
    await settings.getByRole('button', { name: 'Actualiser les stories' }).click();
    await visible(settings.getByText(/Import terminé/));
    assert.equal(imports[2].stories, true);
    checks.push('Verified Stories selection reads and imports the Stories source');
    await page.setViewportSize({ width: 1440, height: 1000 });
    await page.goto(`${base}/dashboard/customers`);
    const chat = page.getByRole('region', { name: 'Conversation active' });
    await visible(chat.getByRole('heading', { name: first.customerName }));
    const input = chat.getByRole('textbox', { name: 'Votre message' });
    assert.equal(await input.isDisabled(), false, 'Instagram replies remain available while WhatsApp is disconnected');
    for (const name of [first.customerName, second.customerName, foreign.customerName, wa.customerName]) await visible(page.locator('button.commerce-conversation').filter({ hasText: name }));
    await visible(chat.getByRole('button', { name: 'Rendre à l’IA' }));
    await chat.getByRole('button', { name: 'Rendre à l’IA' }).click();
    await visible(chat.getByText('L’IA gère actuellement cette conversation.'));
    assert.deepEqual(releases, [first.id]);
    assert.equal(await input.count(), 0, 'manual composer closes when AI owns the conversation');
    await chat.getByRole('button', { name: 'Prendre en charge', exact: true }).filter({ visible: true }).click();
    await visible(input);
    assert.equal(await input.isDisabled(), false);
    const emitAiReply = async message => page.evaluate(({ conversationId, message }) => {
      window.testStreams.find(stream => stream.url.includes('/api/conversations/stream') && stream.readyState === 1)
        .dispatchEvent(new MessageEvent('message', { data: JSON.stringify({ conversationId, message }) }));
    }, { conversationId: first.id, message });
    const aiReply = { id: 'synthetic-ai-pending', role: 'AI', content: 'Réponse IA synthétique', createdAt: now,
      clientSideCorrelationId: 'synthetic-ai-request', deliveryStatus: 'SENDING' };
    await emitAiReply(aiReply);
    await visible(chat.getByText('Envoi en cours…'));
    await emitAiReply({ ...aiReply, id: 'synthetic-provider-sent', deliveryStatus: 'SENT' });
    await visible(chat.getByText('Envoyé', { exact: true }));
    assert.equal(await chat.getByText(aiReply.content, { exact: true }).count(), 1);
    await emitAiReply(aiReply);
    assert.equal(await chat.getByText('Envoi en cours…').count(), 0, 'late pending event cannot regress a sent reply');
    const failedReply = { ...aiReply, id: 'synthetic-ai-failed', clientSideCorrelationId: 'synthetic-ai-failure-request', content: 'Réponse IA conservée après échec' };
    await emitAiReply(failedReply);
    await visible(chat.getByText('Envoi en cours…'));
    await emitAiReply({ ...failedReply, deliveryStatus: 'FAILED' });
    await visible(chat.getByText('Échec de l’envoi'));
    assert.equal(await chat.getByText(failedReply.content, { exact: true }).count(), 1);
    checks.push('Existing Instagram release/takeover controls and AI ownership hint work; SENDING becomes SENT or FAILED without duplicate bubbles');
    await chat.getByRole('button', { name: 'Afficher le contexte client' }).click();
    const customerContext = page.getByRole('dialog', { name: 'Contexte client' });
    await visible(customerContext.getByText('Compte Instagram'));
    for (const label of ['Commandes', 'Téléphone', 'Modifier le client', 'Supprimer le client', 'Ouvrir WhatsApp']) assert.ok(!(await customerContext.innerText()).includes(label), label);
    assert.equal(orderReads, 0, 'Instagram context makes no order API request');
    await customerContext.getByRole('button', { name: 'Retour à la conversation' }).click();
    await input.fill('Réponse de test Instagram');
    const sendResponse = page.waitForResponse(response => new URL(response.url()).pathname.endsWith('/send') && response.status() === 200);
    await chat.getByRole('button', { name: 'Envoyer le message' }).click();
    await sendResponse;
    await visible(chat.getByText('Réponse de test Instagram', { exact: true }));
    assert.equal(sent.length, 1);
    assert.equal(sent[0].id, first.id);
    const oversized = '🙂'.repeat(251);
    await input.fill(oversized);
    await chat.getByRole('button', { name: 'Envoyer le message' }).click();
    await visible(page.getByRole('alert').filter({ hasText: '1 000 octets' }));
    assert.equal(await input.inputValue(), oversized);
    assert.equal(sent.length, 1, 'UTF-8 byte limit blocks the request before sending');
    sendErrorCode = 'INSTAGRAM_REPLY_WINDOW_CLOSED';
    await input.fill('Réponse hors délai');
    const rejectedReply = page.waitForResponse(response => new URL(response.url()).pathname.endsWith('/send') && response.status() === 409);
    await chat.getByRole('button', { name: 'Envoyer le message' }).click();
    await rejectedReply;
    await visible(page.getByRole('alert').filter({ hasText: '24 heures' }));
    assert.equal(await input.inputValue(), 'Réponse hors délai');
    sendErrorCode = null;
    await page.getByRole('alert').getByRole('button', { name: 'Fermer' }).click();
    await input.fill('');
    checks.push('UTF-8 length and backend reply-window errors preserve the draft and provide recovery');
    await capture('inbox-instagram-desktop', '.commerce-conversations');
    await page.locator('button.commerce-conversation').filter({ hasText: foreign.customerName }).click();
    await visible(chat.getByRole('heading', { name: foreign.customerName }));
    assert.equal(await chat.getByRole('textbox', { name: 'Votre message' }).isDisabled(), true);
    await visible(chat.getByText('Cette conversation appartient à une autre connexion Instagram.'));
    await page.locator('button.commerce-conversation').filter({ hasText: wa.customerName }).click();
    await visible(chat.getByRole('heading', { name: wa.customerName }));
    assert.equal(await chat.getByRole('textbox', { name: 'Votre message' }).isDisabled(), true);
    await page.locator('button.commerce-conversation').filter({ hasText: first.customerName }).click();
    await input.fill('Brouillon conservé');
    // Refetch on focus after the integration query's five-second freshness interval.
    ig = { ...ig, status: 'TOKEN_EXPIRED' };
    await page.waitForTimeout(5100);
    await page.evaluate(() => window.dispatchEvent(new Event('visibilitychange')));
    await page.waitForFunction(() => document.querySelector('[aria-label="Votre message"]')?.disabled);
    assert.equal(await input.inputValue(), 'Brouillon conservé');
    await visible(chat.getByText('Reconnectez Instagram pour envoyer de nouveaux messages.'));
    await page.setViewportSize({ width: 390, height: 844 });
    await capture('inbox-instagram-expired-mobile', '.commerce-conversations');
    // Nullable phone SSE summaries update the Instagram row without collapsing other channels.
    await page.evaluate(second => {
      window.testStreams.find(stream => stream.url.includes('/api/conversations/stream') && stream.readyState === 1).dispatchEvent(new MessageEvent('conversation', { data: JSON.stringify({ ...second, lastMessage: 'Nouveau message Instagram en direct' }) }));
    }, second);
    await chat.getByRole('button', { name: 'Retour à la liste des conversations' }).click();
    await visible(page.locator('button.commerce-conversation').filter({ hasText: 'Nouveau message Instagram en direct' }));
    checks.push('Mixed channels preserved, Instagram reply independent of WhatsApp, mismatched integration blocked, no invalid actions, draft retained on expiry, nullable SSE summary accepted');
    assert.deepEqual(errors, []);
    const report = { scope: 'Synthetic local browser fixtures; all API/provider traffic mocked; no live Instagram account or login.', checks, screenshots, errors, orderReads, sendCount: sent.length, importRequests: imports.length };
    fs.writeFileSync(path.join(output, 'frontend-browser.json'), JSON.stringify(report, null, 2));
    return report;
  } finally { await browser.close(); }
}

module.exports = { run };
if (require.main === module) run().then(report => console.log(JSON.stringify(report, null, 2))).catch(error => { console.error(error); process.exitCode = 1; });
