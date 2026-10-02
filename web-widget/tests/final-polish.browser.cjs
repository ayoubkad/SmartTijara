// Run against the production frontend on port 3100 (or set FRONTEND_URL).
// API requests and EventSource traffic are mocked; no business data is changed.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const { chromium } = require('playwright');
const auditRenderedCommerce = require('./commerce-accessibility.cjs');

const output = process.env.VISUAL_OUTPUT || '/tmp/smarttijara-liquid-glass';
const baseUrl = process.env.FRONTEND_URL || 'http://127.0.0.1:3100';
fs.mkdirSync(output, { recursive: true });

const QR_IMAGE = `data:image/svg+xml,${encodeURIComponent(`
  <svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 21 21" shape-rendering="crispEdges">
    <rect width="21" height="21" fill="white"/>
    <path fill="#082A33" d="M1 1h7v7H1zM13 1h7v7h-7zM1 13h7v7H1zM3 3h3v3H3zM15 3h3v3h-3zM3 15h3v3H3zM10 1h2v2h-2zM9 4h3v2H9zM10 7h2v3h-2zM13 9h2v2h-2zM16 9h4v2h-4zM9 12h2v4H9zM12 12h3v2h-3zM16 13h2v3h-2zM12 16h2v2h-2zM15 18h5v2h-5zM18 15h2v2h-2zM9 18h2v2H9z"/>
  </svg>
`)}`;
const EXPIRED_MESSAGE = 'Le code QR a expiré. Veuillez en générer un nouveau pour poursuivre la connexion.';

(async () => {
  const browser = await chromium.launch({ headless: true, ...(process.env.PLAYWRIGHT_BROWSER_CHANNEL ? { channel: process.env.PLAYWRIGHT_BROWSER_CHANNEL } : {}) });
  const page = await browser.newPage({ viewport: { width: 1440, height: 900 }, reducedMotion: 'reduce' });
  const runtimeErrors = [];
  let onboardingState = 'QR_READY';
  page.on('pageerror', (error) => runtimeErrors.push(error.message));

  const customer = {
    id: 'customer-polish',
    customerName: 'Salma Benali',
    customerPhone: '+212600000001',
    lastMessage: 'Bonjour, est-ce que ma commande arrive demain ?',
    lastMessageRole: 'CUSTOMER',
    status: 'AI_HANDLING',
    priorityScore: 4,
    unreadCount: 2,
    lastActivity: new Date().toISOString(),
  };
  const orders = [{
    id: 'order-polish',
    orderNumber: 1042,
    sellerId: 'seller-test',
    conversationId: customer.id,
    customerName: customer.customerName,
    customerPhone: customer.customerPhone,
    shippingCity: 'Casablanca',
    shippingAddress: '12 rue des Fleurs, appartement 4',
    status: 'CONFIRMED',
    subtotalAmount: 400,
    discountAmount: 0,
    totalAmount: 400,
    currency: 'MAD',
    createdAt: new Date().toISOString(),
    items: [
      {
        id: 'item-main',
        productName: 'Sac en cuir artisanal avec bandoulière ajustable',
        quantity: 2,
        catalogUnitPrice: 200,
        agreedUnitPrice: 200,
        discountAmount: 0,
        lineTotal: 400,
      },
      {
        id: 'item-gift',
        productName: 'Échantillon offert',
        quantity: 1,
        catalogUnitPrice: 0,
        agreedUnitPrice: 0,
        discountAmount: 0,
        lineTotal: 0,
      },
    ],
  }];
  const messages = [{
    id: 'message-1',
    role: 'CUSTOMER',
    content: 'Merci de confirmer ma commande.',
    createdAt: new Date().toISOString(),
  }];

  await page.addInitScript(() => {
    localStorage.setItem('sellerId', 'seller-test');
    localStorage.setItem('seller_name', 'Boutique Atlas');
    window.EventSource = class extends EventTarget {
      constructor(url) {
        super();
        this.url = url;
        this.readyState = 1;
        setTimeout(() => this.onopen?.(), 10);
      }
      close() { this.readyState = 2; }
    };
  });

  await page.route('**/*', async (route) => {
    const url = new URL(route.request().url());
    if (!url.pathname.startsWith('/api/') && url.pathname !== '/health') return route.continue();
    const reply = (value) => route.fulfill({ json: value });
    if (url.pathname === '/health') return reply({ status: 'UP' });
    if (url.pathname === '/api/auth/profile') {
      return reply({ id: 'seller-test', name: 'Boutique Atlas', plan: 'PRO', whatsappStatus: 'READY' });
    }
    if (url.pathname === '/api/whatsapp/onboarding/seller-test') {
      return reply(onboardingState === 'EXPIRED'
        ? { status: 'EXPIRED', qrCodeBase64: null, errorMessage: EXPIRED_MESSAGE }
        : { status: 'QR_READY', qrCodeBase64: QR_IMAGE, errorMessage: null });
    }
    if (url.pathname === '/api/conversations/counts') {
      return reply({ all: 1, aiHandling: 1, requiresAttention: 0, hotLead: 0, humanTaken: 0, resolved: 0 });
    }
    if (url.pathname === '/api/conversations') return reply({ content: [customer], last: true });
    if (url.pathname === '/api/orders/customer') return reply(orders);
    if (url.pathname.startsWith('/api/conversations/')) {
      return reply({ summary: customer, messages, nextCursor: null });
    }
    return reply({});
  });

  try {
    for (const width of [1440, 1280, 1024]) {
      await page.setViewportSize({ width, height: 900 });

      onboardingState = 'QR_READY';
      await page.goto(`${baseUrl}/auth/onboarding?reason=onboarding_required`);
      await page.getByRole('img', { name: 'Code QR WhatsApp' }).waitFor();
      const normalCopy = await page.locator('body').innerText();
      assert.ok(normalCopy.includes('Terminez la configuration de WhatsApp'));
      assert.ok(!normalCopy.includes('Please complete WhatsApp setup'));
      await page.screenshot({ path: path.join(output, `onboarding-normal-${width}.png`), fullPage: true });

      onboardingState = 'EXPIRED';
      await page.goto(`${baseUrl}/auth/onboarding?reason=onboarding_required`);
      await page.getByText(EXPIRED_MESSAGE, { exact: true }).waitFor();
      assert.equal(await page.getByText(EXPIRED_MESSAGE, { exact: true }).count(), 1, 'Expired QR warning is shown once');
      assert.equal(await page.getByRole('button', { name: 'Générer un nouveau code QR' }).count(), 1);
      await page.screenshot({ path: path.join(output, `onboarding-expired-${width}.png`), fullPage: true });

      await page.goto(`${baseUrl}/dashboard/customers`);
      await page.getByRole('button', { name: /Salma Benali/ }).first().click();
      await page.getByRole('heading', { name: 'Salma Benali' }).waitFor();
      assert.equal(await page.locator('select#conversation-filter').count(), 0, 'Native select was removed');

      const filter = page.getByRole('combobox', { name: 'Filtrer les conversations' });
      await page.getByRole('button', { name: 'Nouveau client' }).focus();
      // Search and other named controls may precede the filter in the tab order.
      for (let step = 0; step < 12 && !(await filter.evaluate(element => element === document.activeElement)); step++) {
        await page.keyboard.press('Tab');
      }
      assert.equal(await filter.evaluate((element) => element === document.activeElement), true, 'Filter is keyboard reachable');
      const focusStyle = await filter.evaluate((element) => getComputedStyle(element).outlineStyle);
      assert.notEqual(focusStyle, 'none', 'Filter has a visible focus indicator');
      await page.keyboard.press('Enter');
      const listbox = page.getByRole('listbox', { name: 'Filtrer les conversations' });
      await listbox.waitFor();
      const backdropSupported = await page.evaluate(() =>
        CSS.supports('backdrop-filter', 'blur(1px)') || CSS.supports('-webkit-backdrop-filter', 'blur(1px)'),
      );
      const listboxGlass = await listbox.evaluate((element) => {
        const style = getComputedStyle(element);
        return {
          backdrop: style.backdropFilter || style.webkitBackdropFilter,
          background: style.backgroundColor,
          border: style.borderColor,
          shadow: style.boxShadow,
        };
      });
      if (backdropSupported) assert.match(listboxGlass.backdrop, /blur/);
      assert.notEqual(listboxGlass.background, 'rgba(0, 0, 0, 0)');
      assert.notEqual(listboxGlass.border, 'rgba(0, 0, 0, 0)');
      assert.equal(await listbox.getByRole('option', { selected: true }).count(), 1);
      await page.keyboard.press('ArrowDown');
      assert.ok(await filter.getAttribute('aria-activedescendant'));
      await page.keyboard.press('Escape');
      assert.equal(await listbox.count(), 0, 'Escape closes the filter');
      await filter.click();
      await listbox.waitFor();
      await page.screenshot({ path: path.join(output, `glass-filter-${width}.png`), fullPage: true });
      await page.keyboard.press('Escape');

      const rowMenuButton = page.getByRole('button', { name: `Actions pour ${customer.customerName}`, exact: true }).first();
      await rowMenuButton.hover();
      await rowMenuButton.click();
      assert.equal(await rowMenuButton.getAttribute('aria-expanded'), 'true', 'Customer action trigger is expanded');
      const rowMenu = page.getByRole('menu');
      await rowMenu.waitFor();
      assert.equal(await rowMenu.count(), 1, 'Customer action popover is mounted');
      // Current action menus use an opaque themed surface rather than a blur.
      const menuSurface = await rowMenu.evaluate(element => {
        const style = getComputedStyle(element);
        return { background: style.backgroundColor, border: style.borderColor };
      });
      assert.notEqual(menuSurface.background, 'rgba(0, 0, 0, 0)', 'Customer action popover has a readable surface');
      assert.notEqual(menuSurface.border, 'rgba(0, 0, 0, 0)', 'Customer action popover has a visible boundary');
      await page.screenshot({ path: path.join(output, `glass-popover-${width}.png`), fullPage: true });
      await page.keyboard.press('Escape');
      assert.equal(await rowMenu.count(), 0, 'Escape closes the customer action popover');

      await page.getByRole('button', { name: 'Nouveau client' }).click();
      const newCustomerDialog = page.getByRole('dialog', { name: 'Nouveau client' });
      await newCustomerDialog.waitFor();
      const dialogSurface = newCustomerDialog.locator('.ui-glass-surface--dialog');
      if (backdropSupported) {
        assert.match(await dialogSurface.evaluate((element) => getComputedStyle(element).backdropFilter), /blur/);
      }
      await page.screenshot({ path: path.join(output, `glass-dialog-${width}.png`), fullPage: true });
      await page.keyboard.press('Escape');
      assert.equal(await newCustomerDialog.count(), 0, 'Escape closes the glass dialog');

      await page.locator('.commerce-app').evaluate((element) => {
        element.setAttribute('data-reduce-transparency', 'true');
      });
      await filter.click();
      await listbox.waitFor();
      const fallbackStyle = await listbox.evaluate((element) => {
        const style = getComputedStyle(element);
        return {
          backdrop: style.backdropFilter || style.webkitBackdropFilter,
          shadow: style.boxShadow,
        };
      });
      assert.equal(fallbackStyle.backdrop, 'none', 'Reduced transparency disables backdrop filtering');
      assert.equal(fallbackStyle.shadow, 'none', 'Reduced transparency removes the glass shadow');
      await page.screenshot({ path: path.join(output, `glass-reduced-transparency-${width}.png`), fullPage: true });
      await page.keyboard.press('Escape');
      await page.locator('.commerce-app').evaluate((element) => {
        element.removeAttribute('data-reduce-transparency');
      });

      const context = page.getByRole('dialog', { name: 'Contexte client' });
      if (!(await context.isVisible())) {
        await page.getByRole('button', { name: 'Afficher le contexte client' }).click();
      }
      await context.getByRole('tab', { name: 'Infos client' }).click();
      await context.getByRole('button', { name: 'Modifier le client' }).waitFor();
      await page.screenshot({ path: path.join(output, `customer-info-${width}.png`), fullPage: true });

      await context.getByRole('tab', { name: 'Commandes' }).click();
      const order = context.locator('details').first();
      await order.waitFor();
      await order.locator('summary').click();
      await order.getByText('Total ligne', { exact: true }).last().waitFor();
      assert.equal(await order.getByText('0 MAD / unité', { exact: true }).count(), 1, 'Zero unit price remains identified');
      assert.equal(await order.getByText('0 MAD', { exact: true }).count(), 1, 'Zero line total remains visible and labeled');
      await page.screenshot({ path: path.join(output, `order-expanded-${width}.png`), fullPage: true });

      assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth), `No horizontal overflow at ${width}px`);
      assert.deepEqual(await page.evaluate(auditRenderedCommerce), [], `Rendered contrast and text size pass at ${width}px`);
    }
    assert.deepEqual(runtimeErrors, []);
    console.log(`PASS: final polish states checked at 1440px, 1280px and 1024px. Screenshots: ${output}`);
  } finally {
    await browser.close();
  }
})().catch((error) => {
  console.error(error);
  process.exitCode = 1;
});
