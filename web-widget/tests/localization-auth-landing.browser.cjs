// Locale and responsive checks using synthetic API responses; no merchant or provider writes.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const launchBrowser = require('./browser-runtime.cjs');
const base = process.env.FRONTEND_URL || 'http://127.0.0.1:3107';
const output = path.resolve(__dirname, '../output/playwright/localization-extra');
fs.mkdirSync(output, { recursive: true });

async function fixture(browser, { locale = 'ar', width = 390 } = {}) {
  const context = await browser.newContext({ viewport: { width, height: 900 }, reducedMotion: process.env.REDUCED_MOTION || 'reduce' });
  await context.addCookies([{ name: 'smarttijara_locale', value: locale, url: base }]);
  const page = await context.newPage();
  const errors = [];
  page.on('pageerror', error => errors.push(error.message));
  page.on('console', message => { if (message.type() === 'error' && /hydration|did not match|server rendered|Missing translation/i.test(message.text())) errors.push(message.text()); });
  await page.route(/\/api\//, async route => {
    const endpoint = new URL(route.request().url()).pathname;
    const data = endpoint === '/api/auth/session'
      ? { token: 'synthetic-jwt', sellerId: 'synthetic-localization-seller', name: 'تاجر تجريبي', redirectTo: '/auth/phone' }
      : endpoint.includes('/whatsapp/onboarding/')
        ? { status: 'FAILED', qrCodeBase64: null, errorMessage: 'Technical provider diagnostics must stay hidden' }
        : { id: 'synthetic-localization-seller', name: 'تاجر تجريبي', email: 'merchant@example.test', phoneCompletionRequired: true };
    await route.fulfill({ status: 200, contentType: 'application/json', headers: { 'access-control-allow-origin': base, 'access-control-allow-credentials': 'true', 'access-control-allow-headers': 'authorization,content-type' }, body: JSON.stringify(data) });
  });
  return { context, page, errors };
}
async function assertSurface(page, locale) {
  assert.equal(await page.locator('html').getAttribute('lang'), locale);
  assert.equal(await page.locator('html').getAttribute('dir'), locale === 'ar' ? 'rtl' : 'ltr');
  const findings = await page.evaluate(() => {
    const visible = el => el.getBoundingClientRect().width && el.getBoundingClientRect().height && getComputedStyle(el).visibility !== 'hidden';
    return {
      overflow: document.documentElement.scrollWidth > innerWidth + 1,
      missingLabels: [...document.querySelectorAll('input, select')].filter(el => visible(el) && !el.labels?.length && !el.getAttribute('aria-label')).map(el => el.id),
      clippedHeadings: [...document.querySelectorAll('.auth-form-card h1, .auth-label, .auth-google-button, .auth-submit')].filter(el => visible(el) && el.scrollWidth > el.clientWidth + 1).map(el => el.textContent.trim()),
    };
  });
  assert.equal(findings.overflow, false, JSON.stringify(findings));
  assert.deepEqual(findings.missingLabels, []);
  assert.deepEqual(findings.clippedHeadings, []);
}

(async () => {
  const browser = await launchBrowser();
  const captures = [];
  try {
    if (process.env.SCOPE !== 'landing') {
    for (const width of [320, 390, 768, 1440]) {
      for (const locale of ['ar', 'fr']) {
        const state = await fixture(browser, { locale, width });
        const { page } = state;
        await page.goto(`${base}/auth/login`, { waitUntil: 'networkidle' });
        await page.locator('.auth-form-card h1').waitFor();
        await assertSurface(page, locale);
        await page.locator('#email').fill('merchant@example.test');
        await page.locator('#password').fill('Unsent-password-123');
        await page.locator('.locale-selector select').selectOption(locale === 'ar' ? 'fr' : 'ar');
        assert.equal(await page.locator('#email').inputValue(), 'merchant@example.test');
        assert.equal(await page.locator('#password').inputValue(), 'Unsent-password-123');
        await assertSurface(page, locale === 'ar' ? 'fr' : 'ar');
        await page.locator('.locale-selector select').selectOption(locale);
        const filename = `auth-login-${locale}-${width}.png`;
        await page.screenshot({ path: path.join(output, filename), fullPage: true });
        assert.deepEqual(state.errors, []);
        captures.push(filename);
        await state.context.close();
      }
    }
    const invalid = await fixture(browser, { locale: 'fr', width: 390 });
    await invalid.page.goto(`${base}/auth/login`, { waitUntil: 'networkidle' });
    await invalid.page.locator('.auth-submit').click();
    await invalid.page.getByText('Saisissez une adresse e-mail valide.', { exact: true }).waitFor();
    await invalid.page.locator('.locale-selector select').selectOption('ar');
    await invalid.page.getByText('أدخل عنوان بريد إلكتروني صالحاً.', { exact: true }).waitFor();
    assert.equal(await invalid.page.getByText('Saisissez une adresse e-mail valide.', { exact: true }).count(), 0);
    await invalid.context.close();

    for (const route of ['register', 'phone', 'onboarding', 'google/callback']) {
      const state = await fixture(browser, { locale: 'ar', width: 390 });
      await state.page.goto(`${base}/auth/${route}`, { waitUntil: 'networkidle' });
      await state.page.locator('h1').waitFor();
      await assertSurface(state.page, 'ar');
      assert.equal(await state.page.getByText('Technical provider diagnostics must stay hidden').count(), 0);
      const filename = `auth-${route.replaceAll('/', '-')}-ar-390.png`;
      await state.page.screenshot({ path: path.join(output, filename), fullPage: true });
      captures.push(filename);
      await state.context.close();
    }

    }
    for (const width of [320, 390, 768, 1440]) {
      const state = await fixture(browser, { locale: 'ar', width });
      const { page } = state;
      await page.goto(base, { waitUntil: 'domcontentloaded', timeout: 120000 });
      await page.locator('#hero-title').waitFor();
      await page.waitForFunction(() => localStorage.getItem('smarttijara_locale') === 'ar');
      await assertSurface(page, 'ar');
      const selector = page.locator('.landing-language select');
      assert.equal(await selector.isVisible(), true);
      await selector.selectOption('fr');
      await assertSurface(page, 'fr');
      assert.match(await page.locator('#hero-title').textContent(), /24\/7.*WhatsApp.*Instagram/);
      assert.match(await page.locator('.landing-hero-copy > p').textContent(), /MAD/);
      const theme = page.locator('.landing-theme');
      const initialTheme = await page.locator('html').getAttribute('data-theme');
      await theme.click();
      assert.notEqual(await page.locator('html').getAttribute('data-theme'), initialTheme);
      await page.locator('#product button').last().click();
      assert.equal(await page.locator('#product button').last().getAttribute('aria-pressed'), 'true');
      for (const group of ['.landing-ai-scenario-tabs', '.landing-dashboard-rail-tabs']) {
        const buttons = page.locator(group).getByRole('button');
        for (const button of await buttons.all()) {
          await button.click();
          assert.equal(await button.getAttribute('aria-pressed'), 'true');
          await assertSurface(page, 'fr');
        }
      }
      await page.locator('.landing-pricing-toggle button').last().click();
      assert.match(await page.locator('.landing-pricing-price-unit').first().textContent(), /annuellement/);
      await assertSurface(page, 'fr');
      await theme.click();
      if (width <= 768) {
        await page.getByRole('button', { name: 'Ouvrir le menu' }).click();
        await page.getByRole('navigation', { name: 'Navigation mobile' }).getByRole('link', { name: 'Fonctionnalités', exact: true }).waitFor();
        await page.keyboard.press('Escape');
        assert.equal(await page.locator('#landing-mobile-menu').isVisible(), false);
      }
      await page.locator('.landing-roi-slider').fill('120');
      await page.locator('.landing-roi-value-badge strong').getByText('120', { exact: true }).waitFor();
      await page.locator('.landing-faq-trigger').first().click();
      await page.locator('.landing-faq-answer').first().waitFor();
      await selector.selectOption('ar');
      assert.equal(await page.locator('.landing-roi-slider').inputValue(), '120');
      assert.equal(await page.locator('#product button').last().getAttribute('aria-pressed'), 'true');
      assert.equal(await page.locator('.landing-pricing-toggle button').last().getAttribute('aria-pressed'), 'true');
      assert.match(await page.locator('#hero-title').textContent(), /واتساب.*إنستغرام/);
      assert.equal(await page.locator('.landing-faq-trigger').first().getAttribute('aria-expanded'), 'true');
      await assertSurface(page, 'ar');
      await selector.selectOption('fr');
      await page.evaluate(() => window.scrollTo({ top: 0, behavior: 'instant' }));
      const filename = `landing-fr-${width}.png`;
      await page.screenshot({ path: path.join(output, filename), fullPage: false });
      captures.push(filename);
      assert.deepEqual(state.errors, []);
      await state.context.close();
    }
    const checks = ['landing ar/fr 320/390/768/1440', 'light/dark toggle', 'channel and billing selection', 'scenario and dashboard controls', 'mobile menu keyboard Escape', 'calculator/FAQ state preserved across switch', 'document language/direction', 'no document overflow'];
    if (process.env.SCOPE !== 'landing') {
      checks.push('auth ar/fr 320/390/768/1440', 'login drafts preserved across switch', 'visible error switches language', 'all auth route headings');
    }
    fs.writeFileSync(path.join(output, 'report.json'), JSON.stringify({ captures, checks, api: 'synthetic fixtures only' }, null, 2));
    console.log(JSON.stringify({ captures: captures.length, output }));
  } finally { await browser.close(); }
})();
