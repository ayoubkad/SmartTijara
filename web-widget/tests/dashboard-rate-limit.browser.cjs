// Real isolated gateway/Redis/FastAPI/SSE/Chrome acceptance. Evolution is a fake provider.
// Usage: node tests/dashboard-rate-limit.browser.cjs /private/path/fixture.json
// The fixture contains credentials. They never appear in published results or screenshots.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const { chromium } = require('playwright');
const auditRendered = require('./commerce-accessibility.cjs');

const fixturePath = process.argv[2];
assert.ok(fixturePath, 'An isolated RealtimeAuditHarnessTest fixture is required');
const fixture = JSON.parse(fs.readFileSync(fixturePath, 'utf8'));
const frontend = process.env.FRONTEND_URL || 'http://localhost:3300';
const output = process.env.DASHBOARD_RATE_LIMIT_OUTPUT
  || path.resolve(__dirname, '../../docs/validation/dashboard-429');
const runId = Date.now().toString(36);
const checks = [];
const journeys = [];
const views = [];
fs.mkdirSync(output, { recursive: true });

function publish(result, error) {
  fs.writeFileSync(path.join(output, 'browser-results.json'), JSON.stringify({
    scope: 'Isolated Testcontainers gateway/PostgreSQL/Redis; real FastAPI, password login and native Chrome SSE; fake Evolution. Only the first reconnect response is deliberately injected as 429.',
    runId, result, checks, journeys, views, ...(error ? { error } : {}),
  }, null, 2));
}

function pass(scenario, extra = {}) {
  checks.push({ scenario, result: 'PASS', ...extra });
  publish('IN_PROGRESS');
  console.log(`${scenario}: PASS`);
}

function instrument(context) {
  return context.addInitScript(() => {
    window.auditStreams = [];
    const Native = window.EventSource;
    window.EventSource = class extends Native {
      constructor(url, options) {
        super(url, options);
        window.auditStreams.push(this);
      }
    };
  });
}

function observe(page) {
  const responses = [];
  const errors = [];
  page.on('response', response => {
    const pathname = new URL(response.url()).pathname;
    if (pathname.startsWith('/api/')) {
      responses.push({ pathname, status: response.status(), method: response.request().method(), at: Date.now() });
    }
  });
  page.on('pageerror', error => errors.push(error.name));
  page.on('dialog', dialog => dialog.accept());
  return { page, responses, errors };
}

async function makeContext(browser) {
  const context = await browser.newContext({ viewport: { width: 1440, height: 900 }, reducedMotion: 'reduce' });
  await instrument(context);
  // Cross-origin ports belong to the isolated local harness; no requests are mocked here.
  await context.route('**/api/**', route => {
    const headers = { ...route.request().headers() };
    delete headers.origin;
    return route.continue({ headers });
  });
  return context;
}

async function login(page, seller) {
  await page.goto(`${frontend}/auth/login`);
  await page.getByLabel('Adresse e-mail').fill(seller.email);
  await page.getByLabel('Mot de passe', { exact: true }).fill(seller.password);
  const response = page.waitForResponse(response => new URL(response.url()).pathname === '/api/auth/login'
    && response.request().method() === 'POST');
  await page.getByRole('button', { name: 'Se connecter', exact: true }).click();
  assert.equal((await response).status(), 200, `Real password login for ${seller.plan}`);
  await page.waitForURL('**/dashboard**');
  await page.locator('.commerce-app').waitFor();
  assert.equal(await page.evaluate(() => localStorage.getItem('sellerId')), seller.id);
}

const history = page => page.getByRole('region', { name: 'Conversation active' });

async function connectedProvider(request) {
  // Override prior scenarios and return the same JSON content type as Evolution.
  const response = await request.post(`${fixture.evolutionUrl}/__admin/mappings`, {
    data: { priority: 0, request: { method: 'GET', urlPathPattern: '/instance/connectionState/.*' },
      response: { status: 200, headers: { 'Content-Type': 'application/json' }, jsonBody: { instance: { state: 'open' } } } },
  });
  assert.equal(response.status(), 201);
}

async function navigate(page, label, pathname) {
  await page.getByRole('navigation', { name: 'Navigation principale', exact: true })
    .getByRole('link', { name: label, exact: true }).click();
  await page.waitForURL(url => url.pathname === pathname);
}

async function waitStreams(page) {
  await page.waitForFunction(() => ['/api/conversations/stream', '/api/v1/settings/whatsapp-events'].every(fragment =>
    window.auditStreams.filter(stream => stream.url.includes(fragment) && stream.readyState === 1).length === 1));
  const streams = await page.evaluate(() => Object.fromEntries(
    ['/api/conversations/stream', '/api/v1/settings/whatsapp-events'].map(fragment => [fragment,
      window.auditStreams.filter(stream => stream.url.includes(fragment) && stream.readyState !== 2).length])));
  assert.deepEqual(Object.values(streams), [1, 1], 'One open physical stream of each kind per mounted page');
  return streams;
}

async function internalUpsert(request, seller, suffix, customerPhone = seller.customerPhone) {
  const response = await request.put(`${fixture.apiUrl}/api/internal/conversations/upsert`, {
    headers: { 'X-SmartTijara-Internal-Secret': fixture.internalSecret },
    data: {
      sellerId: seller.id, customerPhone,
      customerName: customerPhone === seller.customerPhone ? `Audit customer ${seller.fixtureIndex}` : 'Audit switching customer',
      lastMessage: `Synthetic rate-limit ${runId} ${suffix}`, lastMessageRole: 'CUSTOMER',
      status: 'HUMAN_TAKEN', priorityDelta: 0, recordHistory: true, messageId: `rate-${runId}-${suffix}`,
    },
  });
  assert.equal(response.status(), 200);
  return response.json();
}

function responseCounts(responses) {
  const byPath = {};
  const byStatus = {};
  for (const response of responses) {
    const key = `${response.method} ${response.pathname}`;
    byPath[key] = (byPath[key] || 0) + 1;
    byStatus[response.status] = (byStatus[response.status] || 0) + 1;
  }
  return { byPath, byStatus };
}

async function visualCheck(page, label, widths, { dialog = false } = {}) {
  for (const width of widths) {
    await page.setViewportSize({ width, height: width === 390 ? 844 : 900 });
    if (!dialog && width === 390) {
      const row = page.locator('button').filter({ hasText: 'Audit customer 1', visible: true }).first();
      if (await row.count()) await row.click();
    }
    const filename = `${label}-${width}.png`;
    await page.screenshot({ path: path.join(output, filename), fullPage: true });
    const dimensions = await page.evaluate(() => ({
      viewport: innerWidth,
      scroll: document.documentElement.scrollWidth,
      targets: Array.from(document.querySelectorAll('.whatsapp-degraded-banner button, [aria-labelledby="whatsapp-reconnect-title"] button'))
        .map(element => ({ name: element.getAttribute('aria-label') || element.textContent.trim(),
          width: element.getBoundingClientRect().width, height: element.getBoundingClientRect().height })),
    }));
    const lint = await page.evaluate(auditRendered);
    views.push({ label, width, filename, dimensions, commerceAccessibility: lint });
    assert.ok(dimensions.scroll <= width + 1, `${label} ${width}: no horizontal overflow`);
    for (const target of dimensions.targets) assert.ok(target.width >= 44 && target.height >= 44,
      `Reconnect controls have 44px targets: ${JSON.stringify(target)}`);
    assert.deepEqual(lint.filter(finding => /Trop de tentatives|Réessayer dans|Reconnecter WhatsApp/.test(finding.text)), [], 'Rate-limit copy passes the existing commerce accessibility audit');
  }
}

async function journey(browser, seller) {
  const context = await makeContext(browser);
  const first = observe(await context.newPage());
  let second;
  const started = Date.now();
  try {
    await connectedProvider(context.request);
    // Explicitly restore a repeatable connected fixture after an interrupted cooldown check.
    const profile = await context.request.get(`${fixture.apiUrl}/api/auth/profile`, {
      headers: { Authorization: `Bearer ${seller.token}` },
    });
    assert.equal(profile.status(), 200);
    if ((await profile.json()).whatsappStatus !== 'READY') {
      await context.request.get(`${fixture.apiUrl}/health`);
      const csrf = (await context.cookies(fixture.apiUrl)).find(cookie => cookie.name === 'XSRF-TOKEN');
      assert.ok(csrf, 'The isolated setup receives a real CSRF cookie');
      const reconnect = await context.request.post(`${fixture.apiUrl}/api/auth/whatsapp/reconnect`, {
        headers: { Authorization: `Bearer ${seller.token}`, 'X-XSRF-TOKEN': decodeURIComponent(csrf.value) },
      });
      assert.equal(reconnect.status(), 200);
    }
    await login(first.page, seller);
    await navigate(first.page, 'Clients', '/dashboard/customers');
    await history(first.page).getByRole('heading', { name: `Audit customer ${seller.fixtureIndex}`, exact: true }).waitFor();
    await waitStreams(first.page);
    second = observe(await context.newPage());
    await second.page.goto(`${frontend}/dashboard/customers`);
    await history(second.page).getByRole('heading', { name: `Audit customer ${seller.fixtureIndex}`, exact: true }).waitFor();
    await waitStreams(second.page);

    // Rapid client-side navigation preserves the dashboard layout and its status stream.
    await Promise.all([first, second].map(async ({ page }) => {
      for (const [label, pathname] of [['Produits', '/dashboard/products'], ['Paramètres', '/dashboard/settings'],
        ['Pilotage', '/dashboard'], ['Clients', '/dashboard/customers']]) {
        await navigate(page, label, pathname);
      }
      await history(page).getByRole('heading', { name: `Audit customer ${seller.fixtureIndex}`, exact: true }).waitFor();
      await waitStreams(page);
      await page.getByRole('searchbox', { name: 'Rechercher dans les conversations' }).fill('Audit');
      await page.getByRole('button', { name: 'Effacer la recherche' }).click();
      await page.getByRole('combobox', { name: 'Filtrer les conversations' }).click();
      await page.getByRole('option', { name: /^Pris en charge/ }).click();
      await page.getByRole('combobox', { name: 'Filtrer les conversations' }).click();
      await page.getByRole('option', { name: /^Tous/ }).click();
    }));

    const otherPhone = `21261100${seller.fixtureIndex}999`;
    await internalUpsert(first.page.request, seller, `switch-${seller.plan}`, otherPhone);
    await first.page.locator('button').filter({ hasText: 'Audit switching customer' }).first().click();
    await history(first.page).getByRole('heading', { name: 'Audit switching customer', exact: true }).waitFor();
    await first.page.locator('button').filter({ hasText: `Audit customer ${seller.fixtureIndex}` }).first().click();
    await history(first.page).getByRole('heading', { name: `Audit customer ${seller.fixtureIndex}`, exact: true }).waitFor();
    await second.page.locator('button').filter({ hasText: `Audit customer ${seller.fixtureIndex}` }).first().click();

    // A burst of canonical summaries exercises the counts refresh coalescer without billing the dashboard bucket.
    await first.page.waitForTimeout(300);
    const countsBefore = [first, second].map(state => state.responses.filter(response => response.pathname === '/api/conversations/counts').length);
    await Promise.all(Array.from({ length: 6 }, (_, index) => internalUpsert(first.page.request, seller, `burst-${seller.plan}-${index}`)));
    const lastText = `Synthetic rate-limit ${runId} burst-${seller.plan}-5`;
    await Promise.all([first, second].map(({ page }) => history(page).getByText(lastText, { exact: true }).waitFor()));
    // SSE message rendering may precede the HTTP counts response; wait for both tabs.
    for (let attempt = 0; attempt < 100; attempt++) {
      if ([first, second].every((state, index) => state.responses.filter(response => response.pathname === '/api/conversations/counts').length > countsBefore[index])) break;
      await first.page.waitForTimeout(50);
    }
    await first.page.waitForTimeout(200);
    const countsDelta = [first, second].map((state, index) => state.responses.filter(response => response.pathname === '/api/conversations/counts').length - countsBefore[index]);
    assert.ok(countsDelta.every(count => count >= 1 && count <= 2), `Six summary events require at most one read and one trailing reconciliation per tab: ${JSON.stringify(countsDelta)}`);

    const streams = await Promise.all([first, second].map(({ page }) => waitStreams(page)));
    for (const state of [first, second]) {
      assert.deepEqual(state.errors, [], `${seller.plan}: no uncaught browser errors`);
      assert.deepEqual(state.responses.filter(response => response.status === 429), [], `${seller.plan}: no 429 in the legitimate two-tab journey`);
      assert.deepEqual(state.responses.filter(response => response.status === 401), [], `${seller.plan}: no unauthorized dashboard reads`);
      assert.deepEqual(state.responses.filter(response => response.status >= 500), [], `${seller.plan}: no server failures in the normal journey`);
    }
    if (seller.plan === 'FREE') await visualCheck(first.page, 'connected', [1440, 1280, 1024, 390]);
    journeys.push({ plan: seller.plan, tabs: 2, durationMs: Date.now() - started, countsDelta, streams,
      requests: [first, second].map(state => responseCounts(state.responses)), browserErrors: [] });
    pass(`${seller.plan}: real login, rapid navigation, filters, selection and SSE in two tabs without 429`);
  } finally { await context.close(); }
}

async function reconnectCooldown(browser, seller) {
  const context = await makeContext(browser);
  const state = observe(await context.newPage());
  const page = state.page;
  let posts = 0;
  try {
    await connectedProvider(context.request);
    await login(page, seller);
    await navigate(page, 'Paramètres', '/dashboard/settings');
    const disconnect = page.getByRole('button', { name: 'Déconnecter WhatsApp', exact: true });
    await page.locator('[aria-labelledby="whatsapp-settings-title"]').waitFor();
    if (await disconnect.count()) await disconnect.click();
    await page.getByText('WhatsApp déconnecté par vous', { exact: true }).first().waitFor();
    await navigate(page, 'Clients', '/dashboard/customers');
    await history(page).getByRole('heading', { name: `Audit customer ${seller.fixtureIndex}`, exact: true }).waitFor();
    const composer = page.getByRole('textbox', { name: 'Votre message' });
    assert.equal(await composer.isDisabled(), true);
    await page.route('**/api/auth/whatsapp/reconnect', route => {
      if (route.request().method() !== 'POST') return route.continue();
      posts += 1;
      if (posts > 1) return route.continue();
      return route.fulfill({ status: 429, headers: { 'Retry-After': '3', 'Content-Type': 'application/json' },
        body: JSON.stringify({ code: 'RATE_LIMIT_EXCEEDED', message: 'Synthetic rate-limit response' }) });
    });
    await page.locator('.whatsapp-degraded-banner').getByRole('button', { name: 'Reconnecter WhatsApp', exact: true }).click();
    const dialog = page.getByRole('dialog', { name: 'Reconnecter WhatsApp', exact: true });
    await dialog.getByRole('alert').waitFor();
    await dialog.getByRole('button', { name: /^Réessayer dans [1-3] s$/ }).waitFor();
    assert.equal(await dialog.getByRole('button', { name: /^Réessayer dans/ }).isDisabled(), true);
    assert.equal(await page.locator('.whatsapp-degraded-banner').getByRole('button', { name: 'Reconnecter WhatsApp' }).isDisabled(), true);
    // Screenshot the visible countdown immediately; a separate long wait then proves no POST retry occurred.
    await visualCheck(page, 'reconnect-cooldown', [1440, 1280, 1024, 390], { dialog: true });
    await page.setViewportSize({ width: 1440, height: 900 });
    await dialog.getByRole('button', { name: 'Réessayer', exact: true }).waitFor();
    assert.equal(await dialog.getByRole('button', { name: 'Réessayer', exact: true }).isEnabled(), true);
    assert.equal(posts, 1, 'POST is never retried automatically');
    const response = page.waitForResponse(response => new URL(response.url()).pathname === '/api/auth/whatsapp/reconnect'
      && response.request().method() === 'POST' && response.status() === 200);
    await dialog.getByRole('button', { name: 'Réessayer', exact: true }).click();
    await response;
    await page.waitForFunction(() => !document.querySelector('.whatsapp-degraded-banner'));
    assert.equal(posts, 2, 'The next POST requires an explicit merchant click');
    await history(page).getByText(`Synthetic rate-limit ${runId} burst-${seller.plan}-5`, { exact: true }).waitFor();
    assert.equal(await composer.isDisabled(), false);
    assert.deepEqual(state.errors, []);
    pass('Reconnect 429: countdown and disabled controls; no automatic POST; explicit retry restores connection and history', { posts, injected429: 1 });
  } catch (error) {
    await page.screenshot({ path: path.join(output, 'reconnect-failure.png'), fullPage: true }).catch(() => {});
    const ui = await page.evaluate(() => ({
      now: Date.now(), pathname: location.pathname,
      dialogOpen: !!document.querySelector('[aria-labelledby="whatsapp-reconnect-title"]'),
      banner: document.querySelector('.whatsapp-degraded-banner')?.textContent,
      controls: Array.from(document.querySelectorAll('.whatsapp-degraded-banner button, [aria-labelledby="whatsapp-reconnect-title"] button'))
        .map(button => ({ name: button.getAttribute('aria-label') || button.textContent.trim(), disabled: button.disabled })),
    })).catch(() => null);
    fs.writeFileSync(path.join(output, 'reconnect-failure.json'), JSON.stringify({ posts, ui,
      requests: responseCounts(state.responses), errors: state.errors }, null, 2));
    throw error;
  } finally { await context.close(); }
}

(async () => {
  const browser = await chromium.launch({ headless: true,
    executablePath: process.env.CHROME_PATH || '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome',
    args: ['--disable-web-security'] });
  try {
    for (let index = 1; index <= 3; index++) {
      const seller = { ...fixture[`seller${index}`], fixtureIndex: index };
      assert.ok(['FREE', 'STARTER', 'PRO'].includes(seller.plan), 'Fixture must retain each real commercial plan');
      await journey(browser, seller);
    }
    assert.deepEqual(journeys.map(journey => journey.plan).sort(), ['FREE', 'PRO', 'STARTER']);
    await reconnectCooldown(browser, { ...fixture.seller1, fixtureIndex: 1 });
    publish('PASS');
    console.log(JSON.stringify({ result: 'PASS', checks: checks.length, offers: journeys.map(journey => journey.plan), screenshots: views.length }));
  } finally { await browser.close(); }
})().catch(error => {
  const detail = String(error.message).replace(/(access_token|token|password)=[^\s&]+/gi, '$1=[redacted]');
  publish('FAIL', { name: error.name, detail });
  console.error('Dashboard acceptance failed:', error.name, detail);
  process.exitCode = 1;
});
