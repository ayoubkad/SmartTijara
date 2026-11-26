// Run against a local dev server: node web-widget/tests/customer-workspace.browser.cjs
// All API requests and EventSource traffic are mocked; no business data is changed.
const assert = require('node:assert/strict');
const { chromium } = require('playwright');

(async () => {
  const browser = await chromium.launch({ headless: true, executablePath: process.env.CHROME_PATH || undefined });
  const page = await browser.newPage({
    viewport: { width: 1600, height: 1000 },
  });
  const errors = [];
  page.on('pageerror', (error) => errors.push(error.message));
  let orderReads = 0;
  const first = {
    id: 'customer-1',
    customerName: 'Salma Benali',
    customerPhone: '+212600000001',
    lastMessage: 'Bonjour, est-ce que ma commande arrive demain ?',
    lastMessageRole: 'CUSTOMER',
    status: 'AI_HANDLING',
    priorityScore: 4,
    unreadCount: 2,
    lastActivity: new Date().toISOString(),
  };
  const second = {
    ...first,
    id: 'customer-2',
    customerName: 'Youssef El Amrani',
    customerPhone: '+212600000002',
    unreadCount: 0,
    priorityScore: 0,
  };
  const orders = Array.from({ length: 8 }, (_, index) => ({
    id: `order-${index}`,
    orderNumber: 1042 - index,
    sellerId: 'seller-test',
    conversationId: first.id,
    deliveryName: first.customerName,
    deliveryPhone: first.customerPhone,
    shippingCity: 'Casablanca',
    shippingAddress: '12 rue des Fleurs, appartement 4',
    status: index === 1 ? 'SHIPPED' : index === 2 ? 'CANCELLED' : 'CONFIRMED',
    subtotalAmount: 450,
    discountAmount: 50,
    totalAmount: 400,
    currency: 'MAD',
    createdAt: new Date(Date.now() - index * 86400000).toISOString(),
    items: [
      {
        id: `item-${index}`,
        productName:
          'Sac en cuir artisanal avec bandoulière ajustable et pochette assortie',
        quantity: 2,
        agreedUnitPrice: 200,
        lineTotal: 400,
      },
    ],
  }));
  const messages = Array.from({ length: 12 }, (_, index) => ({
    id: `message-${index}`,
    role: index % 2 ? 'AI' : 'CUSTOMER',
    content:
      index % 2
        ? 'Bonjour Salma ! Votre commande est confirmée. La livraison est prévue demain à Casablanca.'
        : 'Merci ! Pouvez-vous me confirmer le créneau de livraison ?',
    createdAt: new Date(Date.now() - (12 - index) * 60000).toISOString(),
  }));
  await page.addInitScript(() => {
    localStorage.setItem('token', 'ui-test-token');
    localStorage.setItem('sellerId', 'seller-test');
    window.testStreams = [];
    window.EventSource = class extends EventTarget {
      constructor(url) {
        super();
        this.url = url;
        this.readyState = 1;
        window.testStreams.push(this);
        setTimeout(() => this.onopen?.(), 20);
      }
      close() {
        this.readyState = 2;
      }
    };
  });
  await page.route('**/*', async (route) => {
    const url = new URL(route.request().url());
    if (url.pathname.startsWith('/ai-api/')) url.pathname = url.pathname.slice('/ai-api'.length);
    if (!url.pathname.startsWith('/api/') && url.pathname !== '/health')
      return route.continue();
    const reply = (value) => route.fulfill({ json: value });
    if (url.pathname === '/api/auth/profile')
      return reply({
        id: 'seller-test',
        name: 'Boutique Atlas',
        plan: 'PRO',
        whatsappStatus: 'READY',
      });
    if (url.pathname === '/health') return reply({ status: 'UP' });
    if (url.pathname === '/api/v1/settings/whatsapp-status') return reply({ whatsapp_connected: true, connectivity_state: 'CONNECTED' });
    if (url.pathname === '/api/conversations/counts')
      return reply({
        all: 2,
        aiHandling: 2,
        requiresAttention: 0,
        hotLead: 0,
        humanTaken: 0,
        resolved: 0,
      });
    if (url.pathname === '/api/conversations')
      return reply({ content: [first, second], last: true });
    if (url.pathname === '/api/orders/customer') {
      orderReads++;
      return reply(
        url.searchParams.get('conversationId') === first.id ? orders : [],
      );
    }
    if (/\/api\/orders\/.+\/status/.test(url.pathname)) {
      const order = orders.find((item) => url.pathname.includes(item.id));
      order.status = route.request().postDataJSON().status;
      return reply(order);
    }
    const conversation = url.pathname.includes(second.id) ? second : first;
    if (url.pathname.endsWith('/takeover')) {
      conversation.status = 'HUMAN_TAKEN';
      return reply(conversation);
    }
    if (url.pathname.endsWith('/resolve')) {
      conversation.status = 'RESOLVED';
      return reply(conversation);
    }
    if (url.pathname.endsWith('/release')) {
      conversation.status = 'AI_HANDLING';
      return reply(conversation);
    }
    if (url.pathname.endsWith('/send')) {
      const input = route.request().postDataJSON();
      Object.assign(conversation, {
        lastMessage: input.message,
        lastMessageRole: 'HUMAN',
        lastMessageId: 'sent-1',
        lastActivity: new Date().toISOString(),
      });
      return reply(conversation);
    }
    if (url.pathname.startsWith('/api/conversations/'))
      return reply({ summary: conversation, messages, nextCursor: null });
    return reply({});
  });
  const visible = async (locator) => {
    await locator.waitFor({ state: 'visible' });
  };
  const chat = page.getByRole('region', { name: 'Conversation active' });
  const context = page.getByRole('dialog', { name: 'Contexte client' });
  try {
    await page.goto(
      process.env.CUSTOMER_TEST_URL ||
        'http://127.0.0.1:3100/dashboard/customers',
    );
    await page.getByRole('button', { name: new RegExp(first.customerName) }).first().click();
    await visible(chat.getByRole('heading', { name: first.customerName }));
    assert.equal(await context.count(), 0, 'Context is closed by default on desktop');
    const chatBox = await chat.boundingBox();
    assert.ok(chatBox.width > 800, `Conversation uses the reclaimed context column (${chatBox.width}px)`);
    await page.screenshot({ path: '/tmp/smarttijara-customers-conversation.png' });
    await chat.getByRole('button', { name: 'Afficher le contexte client' }).click();
    await visible(context.getByRole('tab', { name: 'Aperçu' }));
    await visible(context.getByText(first.customerName, { exact: true }).first());
    assert.equal(await context.evaluate(element => element.matches(':modal')), true);
    await context.getByRole('tab', { name: 'Commandes' }).click();
    await visible(context.locator('details').first());
    assert.equal(await context.locator('details').count(), 8);
    assert.ok(
      (await context.locator('details').first().boundingBox()).height < 145,
      'Collapsed orders remain compact',
    );
    await context.locator('summary').first().click();
    await context
      .getByRole('button', { name: 'Expédier', exact: true })
      .click();
    await visible(
      context.locator('details').first().getByText('Expédiée', { exact: true }),
    );
    await context.getByRole('tab', { name: 'Commandes' }).focus();
    await page.keyboard.press('ArrowRight');
    assert.equal(
      await context
        .getByRole('tab', { name: 'Infos client' })
        .getAttribute('aria-selected'),
      'true',
    );
    await visible(context.getByRole('button', { name: 'Modifier le client' }));
    await context.getByRole('button', { name: 'Modifier le client' }).click();
    await visible(page.getByRole('dialog'));
    await page
      .getByRole('dialog')
      .getByRole('button', { name: 'Annuler' })
      .click();
    await chat.getByRole('button', { name: 'Prendre en charge' }).click();
    await chat.getByRole('textbox', { name: 'Votre message' }).fill('Merci pour votre commande !');
    await chat.getByRole('button', { name: 'Afficher le contexte client' }).click();
    await page.keyboard.press('Shift+Tab');
    assert.equal(await context.evaluate(element => element.contains(document.activeElement)), true, 'Keyboard focus stays inside the dialog');
    await page.keyboard.press('Escape');
    assert.equal(await chat.getByRole('textbox', { name: 'Votre message' }).inputValue(), 'Merci pour votre commande !', 'Opening context preserves the draft');
    await chat.getByRole('button', { name: 'Envoyer le message' }).click();
    await visible(
      chat.getByText('Merci pour votre commande !', { exact: true }),
    );
    await chat.getByRole('button', { name: 'Afficher le contexte client' }).click();
    await context.getByRole('tab', { name: 'Infos client' }).click();
    const readsBeforeEvent = orderReads;
    const orderRefresh = page.waitForResponse((response) =>
      response.url().includes('/api/orders/customer'),
    );
    const liveMessage = {
      id: 'live-1',
      role: 'CUSTOMER',
      content: 'Nouveau message en direct',
      createdAt: new Date().toISOString(),
    };
    Object.assign(first, {
      lastMessage: liveMessage.content,
      lastMessageRole: liveMessage.role,
      lastMessageId: liveMessage.id,
      lastActivity: liveMessage.createdAt,
    });
    messages.push(liveMessage);
    await page.evaluate(({ conversationId, message }) => {
      const source = window.testStreams.find(
        (stream) =>
          stream.readyState === 1 &&
          stream.url.includes('/conversations/stream'),
      );
      source.dispatchEvent(
        new MessageEvent('message', {
          data: JSON.stringify({
            conversationId,
            message,
          }),
        }),
      );
    }, { conversationId: first.id, message: liveMessage });
    await visible(chat.getByText('Nouveau message en direct'));
    await orderRefresh;
    assert.ok(
      orderReads > readsBeforeEvent,
      'SSE refreshes orders while Customer Info is active',
    );
    const subscriptions = await page.evaluate(() => ({
      conversations: window.testStreams.filter(stream => stream.readyState === 1 && stream.url.includes('/api/conversations/stream')).length,
      whatsapp: window.testStreams.filter(stream => stream.readyState === 1 && stream.url.includes('/api/v1/settings/whatsapp-events')).length,
      total: window.testStreams.filter(stream => stream.readyState === 1).length,
    }));
    assert.deepEqual(subscriptions, { conversations: 1, whatsapp: 1, total: 2 }, 'One physical subscription per dashboard stream');
    await context.getByRole('tab', { name: 'Commandes' }).click();
    await visible(context.getByRole('tabpanel', { name: 'Commandes' }));
    await context.locator('summary').first().click();
    await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))));
    await page.screenshot({ path: '/tmp/smarttijara-customers-desktop.png' });
    await page.keyboard.press('Escape');
    await chat.getByRole('button', { name: 'Résoudre' }).click();
    await visible(
      chat.getByRole('button', { name: 'Rouvrir la conversation' }),
    );
    await chat.getByRole('button', { name: 'Rouvrir la conversation' }).click();
    await chat.getByRole('button', { name: 'Rendre à l’IA' }).click();
    await visible(chat.getByRole('button', { name: 'Prendre en charge' }));
    await page.setViewportSize({ width: 1280, height: 800 });
    await chat
      .getByRole('button', { name: 'Afficher le contexte client' })
      .click();
    await visible(context);
    assert.equal(await chat.isVisible(), true);
    assert.equal(await context.getByRole('button', { name: 'Retour à la conversation' }).evaluate(element => element === document.activeElement), true, 'Context receives keyboard focus');
    await context
      .getByRole('button', { name: 'Retour à la conversation' })
      .click();
    await visible(chat);
    assert.equal(await chat.getByRole('button', { name: 'Afficher le contexte client' }).evaluate(element => element === document.activeElement), true, 'Focus returns to context toggle');
    await page.setViewportSize({ width: 390, height: 844 });
    await chat.getByRole('button', { name: 'Retour à la liste des conversations' }).click();
    await page
      .getByRole('button', { name: /Salma Benali/ })
      .first()
      .click();
    await visible(chat);
    await chat
      .getByRole('button', { name: 'Afficher le contexte client' })
      .click();
    await visible(context);
    assert.ok(
      await page.evaluate(
        () => document.documentElement.scrollWidth <= window.innerWidth,
      ),
      'No horizontal overflow on mobile',
    );
    await page.screenshot({ path: '/tmp/smarttijara-customers-mobile.png' });
    await context
      .getByRole('button', { name: 'Retour à la conversation' })
      .click();
    await chat
      .getByRole('button', { name: 'Retour à la liste des conversations' })
      .click();
    await page
      .getByRole('button', { name: /Youssef El Amrani/ })
      .first()
      .click();
    await chat
      .getByRole('button', { name: 'Afficher le contexte client' })
      .click();
    assert.equal(
      await context
        .getByRole('tab', { name: 'Aperçu' })
        .getAttribute('aria-selected'),
      'true',
      'Customer changes reset context',
    );
    await context.getByRole('tab', { name: 'Commandes' }).click();
    await visible(context.getByText('Aucune commande pour ce client.'));
    assert.deepEqual(errors, [], 'No browser runtime errors');
    console.log(
      'PASS: responsive layout, compact orders, status mutation, keyboard tabs, customer edit, takeover/send/resolve/release, SSE message and order invalidation, one subscription per stream, customer switch and empty orders.',
    );
  } finally {
    await browser.close();
  }
})().catch((error) => {
  console.error(error);
  process.exitCode = 1;
});
