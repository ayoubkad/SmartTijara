// Requires the private isolated RealtimeAuditHarnessTest fixture and local UI/AI API.
const fs = require('node:fs');
const assert = require('node:assert/strict');
const { chromium } = require('playwright');

(async () => {
  const fixture = JSON.parse(fs.readFileSync(process.argv[2], 'utf8'));
  const seller = fixture.seller1;
  const browser = await chromium.launch({
    headless: true,
    executablePath: process.env.AUDIT_CHROME_PATH || '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome',
    args: ['--disable-web-security'],
  });
  let releaseSnapshot = () => {};
  try {
    const page = await browser.newPage({ viewport: { width: 1440, height: 900 } });
    await page.addInitScript(({ token, id }) => {
      localStorage.setItem('token', token);
      localStorage.setItem('sellerId', id);
      window.__SMARTTIJARA_REALTIME_DIAGNOSTICS__ = true;
      window.auditReceivedMessageIds = [];
      window.auditStreams = [];
      const Native = window.EventSource;
      window.EventSource = class extends Native {
        constructor(url, options) {
          super(url, options);
          window.auditStreams.push(this);
          this.addEventListener('message', event => {
            try {
              const payload = JSON.parse(event.data);
              if (payload.message?.id) window.auditReceivedMessageIds.push(payload.message.id);
            } catch {}
          });
        }
      };
    }, { token: seller.token, id: seller.id });
    await page.route('**/api/**', route => {
      const headers = { ...route.request().headers() };
      delete headers.origin;
      return route.continue({ headers });
    });
    const history = () => page.getByRole('region', { name: 'Conversation active' });
    await page.goto(`${process.env.FRONTEND_URL || 'http://127.0.0.1:3300'}/dashboard/customers`);
    await page.locator('button').filter({ hasText: 'Audit switching customer' }).first().click();
    await history().getByRole('heading', { name: 'Audit switching customer' }).waitFor();
    await page.waitForFunction(() => window.auditStreams.some(stream => stream.url.includes('/api/conversations/stream') && stream.readyState === 1));

    let snapshotReady;
    const captured = new Promise(resolve => { snapshotReady = resolve; });
    const release = new Promise(resolve => { releaseSnapshot = resolve; });
    const detailUrl = `${fixture.apiUrl}/api/conversations/${seller.conversationId}?*`;
    const delayDetail = async route => {
      const headers = { ...route.request().headers() };
      delete headers.origin;
      const response = await route.fetch({ headers });
      snapshotReady();
      await release;
      await route.fulfill({ response });
    };
    await page.route(detailUrl, delayDetail);
    await page.locator('button').filter({ hasText: 'Audit customer 1' }).first().click();
    await Promise.race([captured, new Promise((_, reject) => setTimeout(() => reject(new Error('History snapshot was not captured')), 15000))]);
    const runId = Date.now();
    const messageId = `matrix-pending-detail-${runId}`;
    const text = `Synthetic arrival while older history response is pending ${runId}`;
    const response = await page.request.post(`${fixture.apiUrl}/api/chat/webhook/${seller.id}`, {
      headers: { 'X-Smarttijara-Webhook-Secret': fixture.webhookSecret },
      data: { event: 'messages.upsert', data: { messages: [{
        key: { id: messageId, remoteJid: `${seller.customerPhone}@s.whatsapp.net`, fromMe: false },
        message: { conversation: text }, pushName: 'Audit customer 1',
      }] } },
    });
    assert.equal(response.status(), 200);
    await page.waitForFunction(id => window.auditReceivedMessageIds.includes(id), messageId);
    releaseSnapshot();
    await history().getByText(text, { exact: true }).waitFor();
    await page.unroute(detailUrl, delayDetail);
    assert.equal(await history().getByText(text, { exact: true }).count(), 1);
    const results = { pendingHistoryDoesNotOverwriteSse: 'PASS' };
    fs.writeFileSync('../docs/validation/whatsapp-realtime/races.json', JSON.stringify(results, null, 2));

    const outgoing = `Synthetic merchant reply with optimistic reconciliation ${runId}`;
    await page.getByRole('textbox', { name: 'Votre message' }).fill(outgoing);
    const sent = page.waitForResponse(r => new URL(r.url()).pathname === `/api/conversations/${seller.conversationId}/send`
      && r.request().method() === 'POST');
    await page.getByRole('button', { name: 'Envoyer le message', exact: true }).click();
    await history().getByText(outgoing, { exact: true }).waitFor();
    assert.equal((await sent).status(), 200);
    await page.waitForTimeout(250);
    assert.equal(await history().getByText(outgoing, { exact: true }).count(), 1);
    results.optimisticOutgoingSingleBubble = 'PASS';
    fs.writeFileSync('../docs/validation/whatsapp-realtime/races.json', JSON.stringify(results, null, 2));
    console.log(JSON.stringify(results));
  } finally {
    releaseSnapshot();
    await browser.close();
  }
})().catch(error => {
  console.error('Realtime race audit failed:', error.name, error.message.replace(/access_token=[^\s&]+/g, 'access_token=[redacted]'));
  process.exitCode = 1;
});
