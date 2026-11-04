const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const { chromium } = require('playwright');
const auditRenderedCommerce = require('./commerce-accessibility.cjs');

const output = process.env.VISUAL_OUTPUT || '/tmp/smarttijara-cross-page-polish';
const baseUrl = process.env.FRONTEND_URL || 'http://127.0.0.1:3100';
fs.mkdirSync(output, { recursive: true });

(async () => {
  const browser = await chromium.launch({ headless: true });
  const page = await browser.newPage({ viewport: { width: 1440, height: 900 }, reducedMotion: 'reduce' });
  const runtimeErrors = [];
  page.on('pageerror', (error) => runtimeErrors.push(error.message));

  const customer = {
    id: 'customer-1',
    customerName: 'Salma Benali',
    customerPhone: '+212600000001',
    lastMessage: 'Bonjour',
    lastMessageRole: 'CUSTOMER',
    status: 'AI_HANDLING',
    priorityScore: 4,
    unreadCount: 1,
    lastActivity: new Date().toISOString(),
  };

  const productsList = [
    { id: 'p1', name: 'Kaftan de Soie Atlas', category: 'Mode', price: 1200, stockQuantity: 15, imageUrl: '' },
    { id: 'p2', name: 'Théière en Cuivre Ciselé', category: 'Maison', price: 350, stockQuantity: 0, imageUrl: '' },
    { id: 'p3', name: 'Huile d’Argan Pure 100ml', category: 'Beauté', price: 180, stockQuantity: 42, imageUrl: '' },
  ];

  await page.addInitScript(() => {
    localStorage.setItem('token', 'ui-test-token');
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
    if (url.pathname.startsWith('/ai-api/')) url.pathname = url.pathname.slice('/ai-api'.length);
    if (!url.pathname.startsWith('/api/') && url.pathname !== '/health') return route.continue();
    const reply = (value) => route.fulfill({ json: value });

    if (url.pathname === '/health') return reply({ status: 'UP' });
    if (url.pathname === '/api/auth/profile') {
      return reply({ id: 'seller-test', name: 'Boutique Atlas', plan: 'PRO', whatsappStatus: 'READY' });
    }
    if (url.pathname === '/api/auth/prompt') {
      return reply({ customPrompt: 'مرحبا بكم في متجرنا. نحن في خدمتكم للإجابة عن جميع استفساراتكم.' });
    }
    if (url.pathname === '/api/products') {
      return reply({ content: productsList, totalElements: 3, totalPages: 1, number: 0, last: true });
    }
    if (url.pathname === '/api/conversations/counts') {
      return reply({ all: 1, aiHandling: 1, requiresAttention: 0, hotLead: 0, humanTaken: 0, resolved: 0 });
    }
    if (url.pathname === '/api/conversations') return reply({ content: [customer], last: true });
    if (url.pathname === '/api/orders/customer') return reply([]);
    if (url.pathname.startsWith('/api/conversations/')) {
      return reply({ summary: customer, messages: [], nextCursor: null });
    }
    if (url.pathname === '/api/v1/dashboard/overview') {
      return reply({
        agent_online: true,
        whatsapp_connected: true,
        connectivity_state: 'CONNECTED',
        state_revision: 1,
        metrics: {
          requires_attention_count: 0,
          hot_leads_count: 0,
          ai_handling_count: 1,
          resolved_today_count: 0,
          converted_customers_count: 0,
          whatsapp_conversations_count: 1,
          confirmed_orders_count: 0,
          orders_today_count: 0,
          confirmed_revenue: 0,
          average_order_value: 0,
          trend_percentage: null
        },
        performance_weekly: { conversations_count: 1, hot_leads_count: 0, resolved_count: 0, orders_count: 0, revenue: 0 },
        orders_daily: [],
        customers_count: 1,
        urgent_conversations: []
      });
    }
    return reply({});
  });

  try {
    console.log('1. Testing Settings page: Actif badge integration...');
    await page.goto(`${baseUrl}/dashboard/settings`);
    await page.getByRole('heading', { name: 'Paramètres' }).waitFor();

    const subscriptionCard = page.locator('#subscription-plan');
    await subscriptionCard.waitFor();
    const actifBadge = subscriptionCard.getByText('Actif', { exact: true });
    assert.equal(await actifBadge.count(), 1, 'Actif badge is rendered in subscription plan');
    const badgeVisible = await actifBadge.isVisible();
    assert.ok(badgeVisible, 'Actif badge is visible');
    const badgeTag = await actifBadge.evaluate((el) => el.tagName.toLowerCase());
    assert.ok(['span', 'div'].includes(badgeTag), 'Badge rendered semantically');
    await page.screenshot({ path: path.join(output, 'settings-subscription-badge.png') });

    console.log('2. Testing Agent IA (Personalization) page...');
    await page.goto(`${baseUrl}/dashboard/personalization`);
    await page.getByRole('heading', { name: /Agent IA/i }).waitFor();

    const promptTextarea = page.locator('textarea#customPrompt');
    await promptTextarea.waitFor();
    const rows = await promptTextarea.getAttribute('rows');
    assert.equal(rows, '6', 'Prompt textarea has rows=6');

    const textareaStyle = await promptTextarea.evaluate((el) => {
      const computed = window.getComputedStyle(el);
      return {
        minHeight: parseFloat(computed.minHeight),
        lineHeight: parseFloat(computed.lineHeight),
        direction: el.getAttribute('dir') || computed.direction,
      };
    });
    assert.ok(textareaStyle.minHeight >= 160, `minHeight is at least 160px (found ${textareaStyle.minHeight}px)`);

    const counter = page.getByText(/\/2000/);
    await counter.waitFor();
    const counterText = await counter.innerText();
    assert.ok(counterText.includes('/2000'), `Character counter displays count (found "${counterText}")`);
    const counterClasses = await counter.getAttribute('class');
    assert.ok(counterClasses.includes('tabular-nums'), 'Counter uses tabular-nums for visual quietness');
    await page.screenshot({ path: path.join(output, 'agent-ia-prompt.png') });

    console.log('3. Testing Products page filters and action buttons...');
    await page.goto(`${baseUrl}/dashboard/products`);
    await page.getByRole('heading', { name: 'Produits' }).waitFor();

    const nativeSelects = await page.locator('select').count();
    assert.equal(nativeSelects, 0, 'No raw select elements used for products filters');

    const stockFilter = page.getByRole('combobox', { name: /Filtrer par.*stock/i });
    assert.equal(await stockFilter.count(), 1, 'Stock filter is an accessible combobox');
    const sortFilter = page.getByRole('combobox', { name: 'Trier les produits' });
    assert.equal(await sortFilter.count(), 1, 'Sort filter is an accessible combobox');

    // Test opening the stock filter
    await stockFilter.click();
    const stockListbox = page.getByRole('listbox', { name: /Filtrer par.*stock/i });
    await stockListbox.waitFor();
    assert.equal(await stockListbox.isVisible(), true, 'Stock filter dropdown opens with listbox');
    await page.keyboard.press('Escape');

    // Test edit and delete buttons have title tooltips
    const editButton = page.getByRole('button', { name: /Modifier/ }).first();
    assert.ok(await editButton.isVisible(), 'Modifier le produit button is visible');
    const editTitle = await editButton.getAttribute('title');
    assert.ok(editTitle && editTitle.toLowerCase().includes('modifier'), `Edit button has title tooltip: "${editTitle}"`);

    const deleteButton = page.getByRole('button', { name: /Supprimer/ }).first();
    assert.ok(await deleteButton.isVisible(), 'Supprimer le produit button is visible');
    const deleteTitle = await deleteButton.getAttribute('title');
    assert.ok(deleteTitle && deleteTitle.toLowerCase().includes('supprimer'), `Delete button has title tooltip: "${deleteTitle}"`);

    console.log('4. Testing Product Dialog composition and density...');
    const newProductBtn = page.getByRole('button', { name: 'Nouveau produit' });
    await newProductBtn.click();
    const dialog = page.getByRole('dialog');
    await dialog.waitFor();

    // Check dialog components
    const imageUploadArea = dialog.locator('label[for="product-image"]');
    assert.equal(await imageUploadArea.count(), 1, 'Image upload area is present');
    const uploadBounding = await imageUploadArea.boundingBox();
    assert.ok(uploadBounding.width > 0 && uploadBounding.width <= 250, `Image upload tile width is compact (found ${uploadBounding.width}px)`);

    const nameInput = dialog.locator('#product-name');
    assert.equal(await nameInput.isVisible(), true, 'Name input is present');
    const categoryInput = dialog.locator('#product-category');
    assert.equal(await categoryInput.isVisible(), true, 'Category input is present');
    const priceInput = dialog.locator('#product-price');
    assert.equal(await priceInput.isVisible(), true, 'Price input is present');
    const stockInput = dialog.locator('#product-stock');
    assert.equal(await stockInput.isVisible(), true, 'Stock input is present');
    const descriptionInput = dialog.locator('#product-description');
    assert.equal(await descriptionInput.isVisible(), true, 'Description textarea is present');

    const submitBtn = dialog.getByRole('button', { name: 'Créer le produit' });
    assert.equal(await submitBtn.isVisible(), true, 'Submit button is visible in sticky footer');

    await page.screenshot({ path: path.join(output, 'product-dialog-composition.png') });

    // Close dialog
    const closeBtn = dialog.getByRole('button', { name: 'Fermer', exact: true });
    await closeBtn.click();
    await dialog.waitFor({ state: 'hidden' });

    console.log('5. Testing Sidebar persistence across all routes...');
    // Initial state: expanded navigation
    const aside = page.locator('aside.lg\\:flex');
    const toggleBtn = aside.getByRole('button', { name: /navigation/i });
    await toggleBtn.waitFor();

    // Toggle collapse
    await toggleBtn.click();
    const isSavedCollapsed = await page.evaluate(() => localStorage.getItem('smarttijara_sidebar_collapsed'));
    assert.equal(isSavedCollapsed, 'true', 'Sidebar collapsed state saved to localStorage as true');

    await page.waitForFunction(() => {
      const el = document.querySelector('aside.lg\\:flex');
      return el && el.getBoundingClientRect().width <= 85;
    });
    await page.waitForTimeout(350);

    const collapsedWidth = await aside.evaluate((el) => el.getBoundingClientRect().width);
    assert.ok(collapsedWidth <= 85, `Sidebar is collapsed (width: ${collapsedWidth}px)`);

    // Navigate to /dashboard/customers
    await page.goto(`${baseUrl}/dashboard/customers`);
    await page.locator('h1').waitFor();
    await page.waitForTimeout(350);
    const customersAsideWidth = await page.locator('aside.lg\\:flex').evaluate((el) => el.getBoundingClientRect().width);
    assert.ok(customersAsideWidth <= 85, `Sidebar remains collapsed on /customers (width: ${customersAsideWidth}px)`);

    // Navigate to /dashboard/settings
    await page.goto(`${baseUrl}/dashboard/settings`);
    await page.locator('h1').waitFor();
    await page.waitForTimeout(350);
    const settingsAsideWidth = await page.locator('aside.lg\\:flex').evaluate((el) => el.getBoundingClientRect().width);
    assert.ok(settingsAsideWidth <= 85, `Sidebar remains collapsed on /settings (width: ${settingsAsideWidth}px)`);

    // Toggle expand again
    const settingsToggleBtn = page.locator('aside.lg\\:flex').getByRole('button', { name: /navigation/i });
    await settingsToggleBtn.click();
    const isSavedExpanded = await page.evaluate(() => localStorage.getItem('smarttijara_sidebar_collapsed'));
    assert.equal(isSavedExpanded, 'false', 'Sidebar collapsed state saved to localStorage as false');

    await page.waitForFunction(() => {
      const el = document.querySelector('aside.lg\\:flex');
      return el && el.getBoundingClientRect().width >= 200;
    });
    await page.waitForTimeout(350);

    const expandedWidth = await page.locator('aside.lg\\:flex').evaluate((el) => el.getBoundingClientRect().width);
    assert.ok(expandedWidth >= 200, `Sidebar expanded (width: ${expandedWidth}px)`);

    console.log('6. Checking responsiveness & accessibility at 1440px, 1280px, 1024px...');
    for (const width of [1440, 1280, 1024]) {
      await page.setViewportSize({ width, height: 900 });
      for (const route of ['dashboard', 'dashboard/customers', 'dashboard/products', 'dashboard/personalization', 'dashboard/settings']) {
        await page.goto(`${baseUrl}/${route}`);
        await page.locator('h1').waitFor();
        const overflow = await page.evaluate(() => document.documentElement.scrollWidth > window.innerWidth);
        assert.equal(overflow, false, `No overflow on /${route} at ${width}px`);
        const a11yErrors = await page.evaluate(auditRenderedCommerce);
        assert.deepEqual(a11yErrors, [], `Accessibility passed on /${route} at ${width}px`);
      }
    }

    assert.deepEqual(runtimeErrors, [], 'No runtime page errors encountered');
    console.log('ALL CROSS-PAGE POLISH CHECKS PASSED SUCCESSFULLY!');
  } finally {
    await browser.close();
  }
})().catch((err) => {
  console.error(err);
  process.exitCode = 1;
});
