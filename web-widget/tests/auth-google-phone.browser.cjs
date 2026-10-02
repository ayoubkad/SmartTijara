// Production UI checks with synthetic API/OIDC-completed state; no live Google or merchant data.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const { chromium } = require('playwright');
const base = process.env.FRONTEND_URL || 'http://localhost:3002';
const output = process.env.VISUAL_OUTPUT || path.resolve(__dirname, '../output/playwright/google-phone');
fs.mkdirSync(output, { recursive: true });
const visualLintSource = fs.readFileSync(path.resolve(__dirname, '../../.shared/visual-runtime/scripts/visual_lint.mjs'), 'utf8');
const lintMarker = 'const domFindings = await page.evaluate(';
const lintStart = visualLintSource.indexOf(lintMarker) + lintMarker.length;
const lintEnd = visualLintSource.indexOf('\n    });', lintStart);
// Run the shared visual runtime DOM audit inside the API-fixtured browser context.
const sharedVisualLint = `(${visualLintSource.slice(lintStart, lintEnd)}\n})()`;

const session = { sellerId: 'synthetic-seller', name: 'Marchand de test', redirectTo: '/auth/phone' };
const profile = { id: session.sellerId, name: session.name, email: 'synthetic@example.test', personalPhone: null, plan: 'FREE', whatsappStatus: 'PENDING_ONBOARDING', phoneCompletionRequired: true };

async function fixture(browser, { width = 390, height = 844, completed = false, rejectPhone = false, onboardingGate = false, previousSession = false, whatsappReady = false, unauthenticated = false } = {}) {
  const context = await browser.newContext({ viewport: { width, height }, reducedMotion: 'reduce' });
  await context.addCookies([
    { name: 'XSRF-TOKEN', value: 'synthetic-csrf', url: base },
    { name: 'jwt', value: 'synthetic-httponly-session', url: base, httpOnly: true, sameSite: 'Lax' },
  ]);
  await context.addInitScript(() => {
    window.__authStreams = [];
    const NativeEventSource = window.EventSource;
    window.EventSource = class extends NativeEventSource {
      constructor(url, options) {
        super(url, options);
        window.__authStreams.push({ url: String(url), withCredentials: options?.withCredentials });
      }
    };
  });
  if (previousSession) await context.addInitScript(() => {
    if (sessionStorage.getItem('legacy-session-fixture-seeded')) return;
    sessionStorage.setItem('legacy-session-fixture-seeded', 'true');
    localStorage.setItem('token', 'previous-token');
    sessionStorage.setItem('token', 'previous-tab-token');
    localStorage.setItem('sellerId', 'synthetic-seller');
  });
  const requests = [];
  const errors = [];
  const page = await context.newPage();
  page.on('pageerror', error => errors.push(error.message));
  await page.route(/\/api\//, async route => {
    const request = route.request();
    const requestHeaders = await request.allHeaders();
    const endpoint = new URL(request.url()).pathname;
    requests.push({ endpoint, method: request.method(), body: request.postDataJSON(), authorization: requestHeaders.authorization, csrf: requestHeaders['x-xsrf-token'], cookie: requestHeaders.cookie });
    const headers = { 'access-control-allow-origin': base, 'access-control-allow-credentials': 'true', 'access-control-allow-methods': 'GET,POST,PUT,PATCH,DELETE,OPTIONS', 'access-control-allow-headers': 'content-type,cache-control,pragma,authorization,x-xsrf-token' };
    let data = {};
    let status = 200;
    if (request.method() === 'OPTIONS') status = 204;
    else if (endpoint === '/api/auth/session') data = { ...session, redirectTo: whatsappReady ? '/dashboard' : completed ? '/auth/onboarding' : '/auth/phone' };
    else if (endpoint === '/api/auth/profile/phone') {
      if (rejectPhone) { status = 400; data = { detail: 'Numéro invalide.' }; }
      else { completed = true; data = { ...profile, personalPhone: request.postDataJSON().personalPhone, phoneCompletionRequired: false }; }
    } else if (endpoint === '/api/auth/profile') {
      if (unauthenticated) { status = 401; data = { detail: 'Authentication required' }; }
      else data = { ...profile, phoneCompletionRequired: !completed, whatsappStatus: whatsappReady ? 'READY' : profile.whatsappStatus };
    }
    else if (endpoint === '/api/products') data = { content: [], number: 0, size: 20, totalElements: 0, totalPages: 0, last: true };
    else if (endpoint === '/api/v1/dashboard/overview') data = {
      agent_online: true, whatsapp_connected: true, connectivity_state: 'CONNECTED',
      metrics: { confirmed_orders_count: 0, converted_customers_count: 0, whatsapp_conversations_count: 0 },
      orders_daily: [], urgent_conversations: [],
    };
    else if (endpoint === '/api/conversations') data = { content: [], last: true };
    else if (endpoint.endsWith('/stream') || endpoint.endsWith('/whatsapp-events')) {
      await route.fulfill({ status: 200, headers, contentType: 'text/event-stream', body: 'event: ready\ndata: {}\n\n' });
      return;
    }
    else if (endpoint === '/api/auth/logout') {
      status = 204;
      headers['set-cookie'] = 'jwt=; Path=/; Max-Age=0; HttpOnly; SameSite=Lax';
    }
    else if (endpoint === '/api/auth/login') data = { ...session, redirectTo: '/auth/onboarding' };
    else if (endpoint === '/api/auth/register') data = { ...session, qrCodeBase64: null, whatsappProvisioningStatus: 'PENDING_ONBOARDING', registrationMessage: 'Compte créé.' };
    else if (endpoint.includes('/whatsapp/onboarding/')) {
      if (onboardingGate && !completed) { status = 403; data = { error: 'PHONE_COMPLETION_REQUIRED', redirect: '/auth/phone' }; }
      else data = { status: 'FAILED', qrCodeBase64: null, errorMessage: null };
    }
    await route.fulfill({ status, headers, contentType: 'application/json', body: status === 204 ? '' : JSON.stringify(data) });
  });
  await page.route('**/health', route => route.fulfill({ status: 200, headers: { 'access-control-allow-origin': base, 'access-control-allow-credentials': 'true' }, body: '{}' }));
  return { context, page, requests, errors };
}

async function audit(page) {
  return page.evaluate(() => {
    const findings = [];
    if (document.documentElement.scrollWidth > innerWidth + 1) findings.push('horizontal overflow');
    const visible = element => {
      const rect = element.getBoundingClientRect();
      return rect.width && rect.height && getComputedStyle(element).visibility !== 'hidden';
    };
    for (const input of document.querySelectorAll('input')) {
      if (visible(input) && !input.labels?.length) findings.push(`missing label: ${input.id}`);
    }
    for (const button of document.querySelectorAll('button')) {
      if (visible(button) && !button.textContent.trim() && !button.getAttribute('aria-label')) findings.push('unnamed button');
    }
    for (const image of document.querySelectorAll('img')) if (!image.hasAttribute('alt')) findings.push('missing image alt');
    for (const element of document.querySelectorAll('.auth-form-card h1, .auth-label, .auth-google-button, .auth-submit, .auth-connected')) {
      if (visible(element) && element.scrollWidth > element.clientWidth + 1) findings.push(`text overflow: ${element.textContent.trim()}`);
    }
    return findings;
  });
}

(async () => {
  const browser = await chromium.launch({ headless: true, ...(process.env.PLAYWRIGHT_BROWSER_CHANNEL ? { channel: process.env.PLAYWRIGHT_BROWSER_CHANNEL } : {}) });
  const captures = [];
  const checks = [];
  const visualLint = [];
  try {
    for (const route of ['login', 'register', 'phone']) {
      for (const width of route === 'phone' ? [390, 430, 768, 1440] : [390, 430, 1440]) {
        const state = await fixture(browser, { width, height: width === 390 ? 844 : width === 430 ? 932 : width === 768 ? 1024 : 900 });
        await state.page.goto(`${base}/auth/${route}`, { waitUntil: 'networkidle' });
        await state.page.getByRole('heading', { level: 1 }).waitFor();
        if (route === 'phone') await state.page.getByLabel('Téléphone personnel').waitFor();
        const findings = await audit(state.page);
        const sharedFindings = await state.page.evaluate(sharedVisualLint);
        visualLint.push({ route, width, findings: sharedFindings });
        assert.equal(sharedFindings.some(finding => finding.severity === 'major' && /auth-google-button|auth-connected|auth-session-loading|auth-logout/.test(finding.selector)), false);
        assert.deepEqual(findings, [], `${route} ${width}: ${findings.join(', ')}`);
        assert.deepEqual(state.errors, []);
        const filename = `${route}-${width}.png`;
        await state.page.screenshot({ path: path.join(output, filename), fullPage: true });
        captures.push({ route, width, filename, findings, mockedApi: true });
        await state.context.close();
      }
    }

    const invalid = await fixture(browser, { rejectPhone: true });
    await invalid.page.goto(`${base}/auth/phone`, { waitUntil: 'networkidle' });
    const input = invalid.page.getByLabel('Téléphone personnel');
    assert.equal(await input.inputValue(), '');
    await invalid.page.getByRole('button', { name: 'Continuer', exact: true }).click();
    assert.equal(await input.getAttribute('aria-invalid'), 'true');
    assert.equal(await input.getAttribute('aria-describedby'), 'personalPhone-error');
    assert.equal(invalid.requests.filter(r => r.endpoint.endsWith('/profile/phone')).length, 0);
    assert.equal(await input.evaluate(element => element === document.activeElement), true);
    await input.fill('06 12 34 56 78');
    await invalid.page.getByRole('button', { name: 'Continuer', exact: true }).click();
    await invalid.page.getByText('Numéro invalide.', { exact: true }).waitFor();
    await invalid.page.screenshot({ path: path.join(output, 'phone-error-390.png'), fullPage: true });
    checks.push('empty manual field, client invalid rejection/focus, server field error');
    await invalid.context.close();

    const manual = await fixture(browser, { previousSession: true });
    await manual.page.goto(`${base}/auth/phone`, { waitUntil: 'networkidle' });
    assert.equal(manual.requests.find(r => r.endpoint === '/api/auth/session' && r.method === 'GET').authorization, undefined);
    await manual.page.getByLabel('Téléphone personnel').fill('00212 06 12 34 56 78');
    await manual.page.getByRole('button', { name: 'Continuer', exact: true }).click();
    await manual.page.waitForURL('**/auth/onboarding?reason=onboarding_required');
    const submitted = manual.requests.find(r => r.endpoint === '/api/auth/profile/phone' && r.method === 'POST');
    assert.deepEqual(submitted.body, { personalPhone: '212612345678' });
    assert.equal(await manual.page.evaluate(() => localStorage.getItem('token')), null);
    assert.equal(await manual.page.evaluate(() => sessionStorage.getItem('token')), null);
    assert.equal(submitted.authorization, undefined);
    assert.equal(submitted.csrf, 'synthetic-csrf');
    assert.ok(submitted.cookie.includes('jwt=synthetic-httponly-session'));
    assert.equal(await manual.page.evaluate(() => document.cookie.includes('jwt=')), false);
    checks.push('legacy JWTs deleted, cookie-only normalized phone payload, CSRF preserved, onboarding resumes');
    await manual.context.close();

    const complete = await fixture(browser, { completed: true, previousSession: true });
    await complete.page.goto(`${base}/auth/phone`, { waitUntil: 'networkidle' });
    await complete.page.waitForURL('**/auth/onboarding?reason=onboarding_required');
    assert.equal(complete.requests.some(r => r.endpoint === '/api/auth/profile/phone'), false);
    checks.push('completed phone skips form');
    await complete.context.close();

    const callback = await fixture(browser, { completed: true, previousSession: true });
    await callback.page.goto(`${base}/auth/google/callback`, { waitUntil: 'networkidle' });
    await callback.page.waitForURL('**/auth/onboarding?reason=onboarding_required');
    assert.equal(callback.requests.find(r => r.endpoint === '/api/auth/session' && r.method === 'GET').authorization, undefined);
    assert.equal(await callback.page.evaluate(() => localStorage.getItem('sellerId')), session.sellerId);
    assert.equal(await callback.page.evaluate(() => localStorage.getItem('token')), null);
    checks.push('Google callback restores existing SmartTijara browser session without URL token');
    await callback.context.close();

    const dashboard = await fixture(browser, { previousSession: true });
    await dashboard.page.goto(`${base}/dashboard/products`, { waitUntil: 'networkidle' });
    await dashboard.page.waitForURL('**/auth/phone');
    checks.push('dashboard live profile phone gate');
    await dashboard.context.close();

    const restoredDashboard = await fixture(browser, { width: 1440, height: 900, completed: true, whatsappReady: true });
    await restoredDashboard.page.goto(`${base}/dashboard`, { waitUntil: 'networkidle' });
    await restoredDashboard.page.waitForFunction(() => window.__authStreams.some(stream => stream.url.includes('/api/conversations/stream')));
    assert.equal(new URL(restoredDashboard.page.url()).pathname, '/dashboard');
    assert.equal(await restoredDashboard.page.evaluate(() => localStorage.getItem('sellerId')), session.sellerId);
    const streams = await restoredDashboard.page.evaluate(() => window.__authStreams);
    for (const stream of streams) {
      assert.equal(stream.withCredentials, true);
      assert.equal(new URL(stream.url).searchParams.has('access_token'), false);
    }
    assert.ok(restoredDashboard.requests.find(request => request.endpoint === '/api/auth/profile').cookie.includes('jwt=synthetic-httponly-session'));
    assert.ok(restoredDashboard.requests.every(request => request.authorization === undefined));
    await restoredDashboard.page.getByRole('link', { name: 'Produits', exact: true }).first().click();
    await restoredDashboard.page.waitForURL('**/dashboard/products');
    checks.push('cookie-only dashboard bootstraps metadata, navigation and credentialed SSE without URL JWT');
    await restoredDashboard.context.close();

    const anonymousDashboard = await fixture(browser, { previousSession: true, unauthenticated: true });
    await anonymousDashboard.page.goto(`${base}/dashboard/products`, { waitUntil: 'networkidle' });
    await anonymousDashboard.page.waitForURL('**/auth/login');
    assert.equal(anonymousDashboard.requests.some(request => request.endpoint === '/api/products'), false);
    assert.equal(await anonymousDashboard.page.evaluate(() => localStorage.getItem('sellerId')), null);
    checks.push('unauthorized profile redirects to login before dashboard children render');
    await anonymousDashboard.context.close();

    const onboarding = await fixture(browser, { onboardingGate: true });
    await onboarding.page.goto(`${base}/auth/onboarding`, { waitUntil: 'networkidle' });
    await onboarding.page.waitForURL('**/auth/phone');
    assert.ok(onboarding.requests.some(request => request.endpoint === '/api/auth/session'));
    checks.push('direct cookie-only onboarding restores metadata then applies API phone gate');
    await onboarding.context.close();

    const logout = await fixture(browser);
    await logout.page.goto(`${base}/auth/phone`, { waitUntil: 'networkidle' });
    await logout.page.getByRole('button', { name: 'Se déconnecter', exact: true }).click();
    await logout.page.waitForURL('**/auth/login');
    assert.ok(logout.requests.some(r => r.endpoint === '/api/auth/logout' && r.method === 'POST'));
    assert.equal(await logout.page.evaluate(() => localStorage.getItem('token')), null);
    assert.equal(await logout.page.evaluate(() => localStorage.getItem('sellerId')), null);
    assert.equal((await logout.context.cookies()).some(cookie => cookie.name === 'jwt'), false);
    checks.push('logout clears API cookie before browser identity');
    await logout.context.close();

    const google = await fixture(browser, { previousSession: true });
    await google.page.route('**/oauth2/authorization/google', route => route.fulfill({ contentType: 'text/html', body: '<p>Synthetic OAuth navigation target</p>' }));
    await google.page.goto(`${base}/auth/login?error=google_auth_cancelled`, { waitUntil: 'networkidle' });
    await google.page.getByText('La connexion Google a été annulée. Vous pouvez réessayer.').waitFor();
    await google.page.getByRole('button', { name: 'Continuer avec Google', exact: true }).click();
    await google.page.waitForURL('**/oauth2/authorization/google');
    assert.equal(await google.page.evaluate(() => location.search), '');
    checks.push('friendly Google cancellation, full backend OAuth navigation');
    await google.context.close();

    const passwordLogin = await fixture(browser);
    await passwordLogin.page.goto(`${base}/auth/login`, { waitUntil: 'networkidle' });
    await passwordLogin.page.getByLabel('Adresse e-mail').fill('  DEMO@example.test ');
    await passwordLogin.page.getByLabel('Mot de passe', { exact: true }).fill('valid-test-password');
    await passwordLogin.page.getByRole('button', { name: 'Se connecter', exact: true }).click();
    await passwordLogin.page.waitForURL('**/auth/onboarding?reason=onboarding_required');
    assert.deepEqual(passwordLogin.requests.find(request => request.endpoint === '/api/auth/login' && request.method === 'POST').body, { email: 'demo@example.test', password: 'valid-test-password' });
    assert.equal(await passwordLogin.page.evaluate(() => localStorage.getItem('token')), null);
    assert.equal(passwordLogin.requests.find(request => request.endpoint === '/api/auth/login' && request.method === 'POST').csrf, 'synthetic-csrf');
    checks.push('existing password login payload and onboarding redirect');
    await passwordLogin.context.close();

    const passwordRegister = await fixture(browser);
    await passwordRegister.page.goto(`${base}/auth/register`, { waitUntil: 'networkidle' });
    await passwordRegister.page.getByLabel('Nom complet').fill('Marchand test');
    await passwordRegister.page.getByLabel('Adresse e-mail').fill('Demo@example.test');
    await passwordRegister.page.getByLabel('Téléphone personnel').fill('06 12 34 56 78');
    await passwordRegister.page.getByLabel('Mot de passe', { exact: true }).fill('valid-test-password');
    await passwordRegister.page.getByRole('button', { name: 'Créer mon compte', exact: true }).click();
    await passwordRegister.page.getByRole('heading', { name: 'Connectez votre WhatsApp' }).waitFor();
    const registration = passwordRegister.requests.find(request => request.endpoint === '/api/auth/register' && request.method === 'POST').body;
    assert.equal(registration.personalPhone, '212612345678');
    assert.equal(registration.password, 'valid-test-password');
    assert.equal(registration.email, 'demo@example.test');
    assert.equal(await passwordRegister.page.evaluate(() => localStorage.getItem('token')), null);
    assert.equal(passwordRegister.requests.find(request => request.endpoint === '/api/auth/register' && request.method === 'POST').csrf, 'synthetic-csrf');
    checks.push('existing password registration stores manual phone and opens WhatsApp onboarding');
    await passwordRegister.context.close();

    const keyboard = await fixture(browser, { width: 390, height: 450 });
    await keyboard.page.goto(`${base}/auth/phone`, { waitUntil: 'networkidle' });
    await keyboard.page.getByLabel('Téléphone personnel').focus();
    const continueButton = keyboard.page.getByRole('button', { name: 'Continuer', exact: true });
    await continueButton.scrollIntoViewIfNeeded();
    const bounds = await continueButton.boundingBox();
    assert.ok(bounds.y >= 0 && bounds.y + bounds.height <= 450);
    assert.deepEqual(await audit(keyboard.page), []);
    await keyboard.page.screenshot({ path: path.join(output, 'phone-keyboard-height-390.png'), fullPage: true });
    checks.push('390px compact viewport primary action scrolls fully into view with phone focused');
    await keyboard.context.close();

    fs.writeFileSync(path.join(output, 'browser-results.json'), JSON.stringify({ base, productionBuild: true, mockNotice: 'Synthetic API state replaces Google/OIDC and API responses; actual compiled Next.js routes and components render.', captures, checks }, null, 2));
    fs.writeFileSync(path.join(output, 'visual-lint.json'), JSON.stringify({ source: '.shared/visual-runtime/scripts/visual_lint.mjs', results: visualLint, note: 'Shared DOM audit runs in API-fixtured pages; inherited ancestor text and decorative preview/SR-only findings are reviewed separately from actionable controls.' }, null, 2));
    console.log(JSON.stringify({ captures: captures.length, checks: checks.length, output }, null, 2));
  } finally { await browser.close(); }
})().catch(error => { console.error(error); process.exitCode = 1; });
