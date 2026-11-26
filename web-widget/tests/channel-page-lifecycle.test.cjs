const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const React = require('react');
const { act, create } = require('react-test-renderer');
const loadTypescript = require('./load-typescript.cjs');
const widgetRoot = path.resolve(__dirname, '..');
const deferred = () => { let resolve; const promise = new Promise(done => { resolve = done; }); return { promise, resolve }; };
const summary = (id, channel) => ({ id, channel, customerName: `Synthetic ${id}`, customerPhone: channel === 'INSTAGRAM' ? null : '+212600000001', providerExternalId: channel === 'INSTAGRAM' ? `synthetic-scoped-${id}` : null, integrationId: channel === 'INSTAGRAM' ? 'synthetic-integration' : null, status: 'HUMAN_TAKEN', lastMessage: null, lastActivity: '2026-01-01T00:00:00Z', priorityScore: 0, unreadCount: 0 });

function setup({ delayDetail = false } = {}) {
  let session = { sellerId: 'seller-a', generation: 1, token: 'synthetic' };
  const timers = new Map(), listeners = new Map(), renders = [], messageRenders = [], changes = [], deletes = [], detailRequests = [], invalidations = [];
  let url = new URL('https://fixture.invalid/dashboard/customers'), timerId = 0, streamHandlers;
  const window = {
    get location() { return { href: url.href, pathname: url.pathname, search: url.search, hash: url.hash }; },
    history: { pushState: (_, __, value) => { url = new URL(value, url); }, replaceState: (_, __, value) => { url = new URL(value, url); } },
    addEventListener: (name, callback) => listeners.set(name, callback), removeEventListener: name => listeners.delete(name),
  };
  const globals = { window, URL, URLSearchParams, AbortController, TextEncoder,
    setTimeout: callback => { const id = ++timerId; timers.set(id, callback); return id; }, clearTimeout: id => timers.delete(id) };
  const channels = { 'wa-a': 'WHATSAPP', 'ig-a': 'INSTAGRAM', 'ig-event': 'INSTAGRAM', 'wa-b': 'WHATSAPP' };
  const api = {
    authStorage: { isCurrentSession: snapshot => snapshot === session },
    listConversations: async (_status, _page, _size, _signal, channel) => ({ content: [summary(session.sellerId === 'seller-b' ? 'wa-b' : channel === 'INSTAGRAM' ? 'ig-a' : 'wa-a', channel)], last: true }),
    listConversationCounts: async () => ({ all: 1, humanTaken: 1, requiresAttention: 0, resolved: 0, aiHandling: 0, hotLead: 0 }),
    getConversationDetail: async id => { if (session.sellerId === 'seller-b' && id !== 'wa-b') throw new Error('Synthetic owned lookup rejected'); if (delayDetail) { const wait = deferred(); detailRequests.push({ id, ...wait }); return wait.promise; } return { summary: summary(id, channels[id]), messages: [{ id: `msg-${id}`, role: 'CUSTOMER', content: `Private synthetic ${id}`, createdAt: '2026-01-01T00:00:00Z' }], nextCursor: null }; },
    updateCustomer: (id, payload) => { const wait = deferred(); changes.push({ id, payload, ...wait }); return wait.promise; },
    deleteCustomer: id => { const wait = deferred(); deletes.push({ id, ...wait }); return wait.promise; },
    deleteConversation: id => { const wait = deferred(); deletes.push({ id, ...wait }); return wait.promise; },
  };
  function Row(props) { return React.createElement('div', null,
    React.createElement('button', { 'data-select': props.conversation.id, 'data-status': props.conversation.status, 'data-preview': props.conversation.lastMessage, onClick: () => props.onSelect(props.conversation) }, props.conversation.customerName),
    React.createElement('button', { 'data-edit': props.conversation.id, onClick: () => props.onEditCustomer(props.conversation) }, 'Edit'),
    React.createElement('button', { 'data-delete': props.conversation.id, onClick: () => props.onDeleteCustomer(props.conversation) }, 'Delete')); }
  function Header({ conversation }) { renders.push({ seller: session.sellerId, id: conversation.id, channel: conversation.channel }); return React.createElement('h2', { 'data-selected': conversation.id, 'data-status': conversation.status }, conversation.customerName); }
  function EditDialog(props) { return React.createElement('div', { 'data-edit-dialog': true, onSubmit: props.onSubmit }); }
  function DeleteDialog(props) { return React.createElement('div', { 'data-delete-dialog': true, onConfirm: props.onConfirm }); }
  const styles = new Proxy({}, { get: (_, key) => String(key) });
  const mocks = {
    '@/lib/api': api, '@/lib/realtimeDiagnostics': { markRealtime() {}, markConversationRealtime() {} },
    '@/hooks/useAuthSession': { useAuthSession: () => session },
    '@/hooks/useWhatsAppStatus': { useWhatsAppStatus: () => ({ whatsappStatus: { whatsappConnected: true }, isLoading: false, isError: false }) },
    '@/hooks/useInstagramIntegration': { useInstagramIntegration: () => ({ data: { enabled: true, status: 'CONNECTED', integrationId: 'synthetic-integration' }, isLoading: false, isError: false }) },
    '@/lib/whatsappConnectivity': {}, '@tanstack/react-query': { useQueryClient: () => ({ isFetching: () => 0, invalidateQueries: async filters => invalidations.push(JSON.parse(JSON.stringify(filters))) }) },
    'react-virtuoso': { Virtuoso: ({ data, itemContent }) => React.createElement('div', null, data.map((item, index) => React.createElement(React.Fragment, { key: item.id }, itemContent(index, item)))) },
    'next/link': ({ children }) => React.createElement('a', null, children),
    'next/image': props => React.createElement('img', props),
    '@/components/ui/commerce': { Button: ({ children }) => React.createElement('button', null, children), Select: () => null },
    './hooks/useConversationStream': { useConversationStream: handlers => { streamHandlers = handlers; return 'live'; } },
    './components/ConversationRow': { ConversationRow: Row }, './components/CustomerHeader': { CustomerHeader: Header },
    './components/CustomerContextDialog': { CustomerContextDialog: () => null },
    './components/ChatBubble': { ChatBubble: ({ message }) => { messageRenders.push({ channel: url.searchParams.get('channel'), id: message.id, deliveryStatus: message.deliveryStatus }); return React.createElement('p', { 'data-message': message.id, 'data-delivery-status': message.deliveryStatus, 'data-media-revision': message.mediaRevision, 'data-attachment-status': message.attachments?.[0]?.status, 'data-created-at': message.createdAt }, message.content); } },
    './components/LoadingState': { LoadingState: ({ label }) => React.createElement('p', null, label) },
    './components/EmptyState': { EmptyState: () => React.createElement('p', null, 'Empty') },
    './components/NewCustomerDialog': { NewCustomerDialog: () => null }, './components/EditCustomerDialog': { EditCustomerDialog: EditDialog },
    './components/ConfirmDeleteDialog': { ConfirmDeleteDialog: DeleteDialog }, './components/ComposerGlass': { ComposerGlass: ({ children }) => children },
  };
  const cache = new Map();
  function load(relative) {
    if (cache.has(relative)) return cache.get(relative);
    const file = path.join(widgetRoot, relative), source = fs.readFileSync(file, 'utf8'), moduleMocks = { ...mocks };
    for (const match of source.matchAll(/from\s+['"]([^'"]+)['"]/g)) {
      const request = match[1];
      if (Object.hasOwn(mocks, request)) continue;
      if (request.endsWith('.css')) { moduleMocks[request] = styles; continue; }
      let target = request.startsWith('@/') ? path.join(widgetRoot, request.slice(2)) : request.startsWith('.') ? path.resolve(path.dirname(file), request) : null;
      if (!target) continue;
      const resolved = ['.ts', '.tsx', '.js'].map(extension => target + extension).find(candidate => fs.existsSync(candidate));
      if (resolved) moduleMocks[request] = resolved === path.join(widgetRoot, 'lib/api.ts') ? api : load(path.relative(widgetRoot, resolved));
    }
    const exports = loadTypescript(relative, moduleMocks, globals); cache.set(relative, exports); return exports;
  }
  const CustomersPage = load('app/dashboard/customers/page.tsx').default;
  let renderer;
  const settle = async () => { for (let index = 0; index < 8; index++) await Promise.resolve(); };
  const mount = () => act(async () => { renderer = create(React.createElement(CustomersPage)); await settle(); });
  const click = props => act(async () => { renderer.root.findByProps(props).props.onClick(); await settle(); });
  const switchChannel = channel => act(async () => { renderer.root.findByProps({ id: `channel-tab-${channel.toLowerCase()}` }).props.onClick(); await settle(); });
  const flush = () => act(async () => { const pending = [...timers.values()]; timers.clear(); pending.forEach(callback => callback()); await settle(); });
  return { mount, click, switchChannel, flush, changes, deletes, renders, messageRenders, detailRequests, invalidations, get renderer() { return renderer; },
    resolve: (request, result) => act(async () => { request.resolve(result); await settle(); }),
    emit: callback => act(async () => { callback(streamHandlers); await settle(); }),
    switchSeller: () => act(async () => { session = { sellerId: 'seller-b', generation: 2, token: 'synthetic-next' }; renderer.update(React.createElement(CustomersPage)); await settle(); }),
    unmount: () => act(() => renderer?.unmount()),
  };
}

test('a late WhatsApp edit cannot replace the selected Instagram detail', async () => {
  const env = setup();
  try {
    await env.mount(); await env.click({ 'data-edit': 'wa-a' });
    await act(async () => { void env.renderer.root.findByProps({ 'data-edit-dialog': true }).props.onSubmit({ name: 'Updated synthetic', phone: '+212600000001' }); });
    await env.switchChannel('INSTAGRAM');
    await env.resolve(env.changes[0], { ...summary('wa-a', 'WHATSAPP'), customerName: 'Updated synthetic' });
    assert.equal(env.renderer.root.findByType('h2').props['data-selected'], 'ig-a');
    assert.equal(env.renderer.root.findAllByProps({ 'data-message': 'msg-ig-a' }).length, 1);
    await env.switchChannel('WHATSAPP');
    assert.equal(env.renderer.root.findByProps({ 'data-select': 'wa-a' }).children[0], 'Updated synthetic');
  } finally { env.unmount(); }
});

test('a late WhatsApp delete cannot clear the selected Instagram conversation', async () => {
  const env = setup();
  try {
    await env.mount(); await env.click({ 'data-delete': 'wa-a' });
    await act(async () => { void env.renderer.root.findByProps({ 'data-delete-dialog': true }).props.onConfirm(); });
    await env.switchChannel('INSTAGRAM');
    await env.resolve(env.deletes[0], undefined);
    assert.equal(env.renderer.root.findByType('h2').props['data-selected'], 'ig-a');
    assert.equal(env.renderer.root.findAllByProps({ 'data-message': 'msg-ig-a' }).length, 1);
    await env.switchChannel('WHATSAPP');
    assert.equal(env.renderer.root.findAllByProps({ 'data-select': 'wa-a' }).length, 0);
  } finally { env.unmount(); }
});

test('Instagram edit stays name-only even if a dialog provides a phone field', async () => {
  const env = setup();
  try {
    await env.mount(); await env.switchChannel('INSTAGRAM'); await env.click({ 'data-edit': 'ig-a' });
    await act(async () => { void env.renderer.root.findByProps({ 'data-edit-dialog': true }).props.onSubmit({ name: 'Nom synthétique', phone: '+212600000001' }); });
    assert.deepEqual(JSON.parse(JSON.stringify(env.changes[0].payload)), { name: 'Nom synthétique' });
    await env.resolve(env.changes[0], { ...summary('ig-a', 'INSTAGRAM'), customerName: 'Nom synthétique' });
    assert.equal(env.renderer.root.findByType('h2').props['data-selected'], 'ig-a');
    assert.equal(env.renderer.root.findByProps({ 'data-select': 'ig-a' }).children[0], 'Nom synthétique');
  } finally { env.unmount(); }
});

test('order SSE refreshes selected seller/session context and ignores a different conversation', async () => {
  const env = setup();
  try {
    await env.mount(); await env.switchChannel('INSTAGRAM');
    env.invalidations.length = 0;
    await env.emit(handlers => {
      handlers.onOrder({ orderId: 'order-wa', conversationId: 'wa-a' }, 'order.created');
      handlers.onOrder({ orderId: 'order-ig', conversationId: 'ig-a' }, 'order.created');
      handlers.onOrder({ orderId: 'legacy-order-without-conversation' }, 'order.updated');
    });
    assert.deepEqual(env.invalidations, [
      { queryKey: ['customer-orders', 'seller-a', 1, 'ig-a'] },
      { queryKey: ['customer-orders', 'seller-a', 1, 'ig-a'] },
    ]);
    await env.switchSeller(); env.invalidations.length = 0;
    await env.emit(handlers => handlers.onOrder({ orderId: 'seller-b-order', conversationId: 'wa-b' }, 'order.updated'));
    assert.deepEqual(env.invalidations, [{ queryKey: ['customer-orders', 'seller-b', 2, 'wa-b'] }]);
  } finally { env.unmount(); }
});

test('shared SSE routes summaries by channel and shows messages only for the selected conversation', async () => {
  const env = setup();
  try {
    await env.mount();
    await env.emit(handlers => {
      handlers.onConversation(summary('ig-event', 'INSTAGRAM'));
      handlers.onMessage('ig-a', { id: 'ig-inactive-message', role: 'CUSTOMER', content: 'Synthetic inactive', createdAt: '2026-01-01T00:00:00Z' });
      handlers.onMessage('wa-a', { id: 'wa-active-message', role: 'CUSTOMER', content: 'Synthetic active', createdAt: '2026-01-01T00:00:00Z' });
    });
    assert.equal(env.renderer.root.findAllByProps({ 'data-select': 'ig-event' }).length, 0);
    assert.equal(env.renderer.root.findAllByProps({ 'data-message': 'ig-inactive-message' }).length, 0);
    assert.equal(env.renderer.root.findAllByProps({ 'data-message': 'wa-active-message' }).length, 1);
    await env.switchChannel('INSTAGRAM');
    assert.equal(env.renderer.root.findAllByProps({ 'data-select': 'ig-event' }).length, 1);
    assert.equal(env.renderer.root.findAllByProps({ 'data-message': 'wa-active-message' }).length, 0);
  } finally { env.unmount(); }
});

test('changing seller session never renders the prior seller selection or private message state', async () => {
  const env = setup();
  try {
    await env.mount();
    const priorRenders = env.renders.length;
    await env.switchSeller();
    assert.ok(env.renders.slice(priorRenders).every(render => render.id !== 'wa-a' && render.id !== 'ig-a'));
    assert.equal(env.renderer.root.findAllByProps({ 'data-message': 'msg-wa-a' }).length, 0);
    assert.equal(env.renderer.root.findByType('h2').props['data-selected'], 'wa-b');
  } finally { env.unmount(); }
});


test('switching platform never renders the previous conversation messages beneath the new platform', async () => {
  const env = setup();
  try {
    await env.mount();
    const before = env.messageRenders.length;
    await env.switchChannel('INSTAGRAM');
    assert.ok(env.messageRenders.slice(before).every(render => render.id !== 'msg-wa-a'));
    assert.equal(env.renderer.root.findAllByProps({ 'data-message': 'msg-ig-a' }).length, 1);
    const returnBefore = env.messageRenders.length;
    await env.switchChannel('WHATSAPP');
    assert.ok(env.messageRenders.slice(returnBefore).every(render => render.id !== 'msg-ig-a'));
  } finally { env.unmount(); }
});

test('selected Instagram history keeps a message received before an older detail snapshot settles', async () => {
  const env = setup({ delayDetail: true });
  try {
    await env.mount(); await env.switchChannel('INSTAGRAM');
    await env.emit(handlers => handlers.onMessage('ig-a', { id: 'synthetic-live', role: 'CUSTOMER', content: 'Synthetic live during history', createdAt: '2026-01-02T00:00:00Z' }));
    await env.resolve(env.detailRequests.find(request => request.id === 'ig-a'), { summary: summary('ig-a', 'INSTAGRAM'), messages: [{ id: 'synthetic-old', role: 'CUSTOMER', content: 'Synthetic old', createdAt: '2026-01-01T00:00:00Z' }], nextCursor: null });
    assert.equal(env.renderer.root.findAllByProps({ 'data-message': 'synthetic-live' }).length, 1);
    assert.equal(env.renderer.root.findAllByProps({ 'data-message': 'synthetic-old' }).length, 1);
  } finally { env.unmount(); }
});

test('SENDING to SENT at an unchanged source timestamp reconciles one Instagram bubble and ignores replay', async () => {
  const env = setup();
  const pending = { id: 'synthetic.pending', role: 'AI', content: 'Synthetic response', createdAt: '2026-01-02T00:00:00Z', clientSideCorrelationId: 'synthetic-request', deliveryStatus: 'SENDING' };
  try {
    await env.mount(); await env.switchChannel('INSTAGRAM');
    await env.emit(handlers => handlers.onMessage('ig-a', pending));
    await env.emit(handlers => handlers.onMessage('ig-a', { ...pending, id: 'synthetic.provider', deliveryStatus: 'SENT' }));
    await env.emit(handlers => handlers.onMessage('ig-a', pending));
    assert.equal(env.renderer.root.findAllByProps({ 'data-message': 'synthetic.pending' }).length, 0);
    const sent = env.renderer.root.findAllByProps({ 'data-message': 'synthetic.provider' });
    assert.equal(sent.length, 1); assert.equal(sent[0].props['data-delivery-status'], 'SENT');
  } finally { env.unmount(); }
});


test('an unsent Instagram AI response cannot hide the authoritative failure status', async () => {
  const env = setup();
  const pending = { id: 'synthetic-unsent', role: 'AI', content: 'Synthetic unsent response', createdAt: '2026-01-02T00:00:00Z', deliveryStatus: 'SENDING' };
  try {
    await env.mount(); await env.switchChannel('INSTAGRAM');
    await env.emit(handlers => handlers.onConversation({ ...summary('ig-a', 'INSTAGRAM'), status: 'AI_HANDLING', lastMessage: 'Synthetic customer' }));
    await env.emit(handlers => handlers.onMessage('ig-a', pending));
    assert.equal(env.renderer.root.findByProps({ 'data-select': 'ig-a' }).props['data-preview'], 'Synthetic customer');
    await env.emit(handlers => {
      handlers.onMessage('ig-a', { ...pending, deliveryStatus: 'FAILED' });
      handlers.onConversation({ ...summary('ig-a', 'INSTAGRAM'), status: 'REQUIRES_ATTENTION', lastMessage: 'Synthetic customer' });
    });
    assert.equal(env.renderer.root.findByProps({ 'data-select': 'ig-a' }).props['data-status'], 'REQUIRES_ATTENTION');
    assert.equal(env.renderer.root.findByType('h2').props['data-status'], 'REQUIRES_ATTENTION');
    assert.equal(env.renderer.root.findByProps({ 'data-message': pending.id }).props['data-delivery-status'], 'FAILED');
  } finally { env.unmount(); }
});


test('legacy WhatsApp AI events without provider status still update their own preview', async () => {
  const env = setup();
  try {
    await env.mount();
    await env.emit(handlers => handlers.onMessage('wa-a', { id: 'synthetic-wa-ai', role: 'AI', content: 'Synthetic accepted WhatsApp reply', createdAt: '2026-01-02T00:00:00Z' }));
    assert.equal(env.renderer.root.findByProps({ 'data-select': 'wa-a' }).props['data-preview'], 'Synthetic accepted WhatsApp reply');
    assert.equal(env.renderer.root.findAllByProps({ 'data-message': 'synthetic-wa-ai' }).length, 1);
    await env.switchChannel('INSTAGRAM');
    assert.equal(env.renderer.root.findAllByProps({ 'data-message': 'synthetic-wa-ai' }).length, 0);
  } finally { env.unmount(); }
});

test('image-only Instagram SSE enriches the same bubble and survives an older history snapshot', async () => {
  const env = setup({ delayDetail: true });
  const pending = { id: 'synthetic-image', role: 'CUSTOMER', content: '', createdAt: '2026-01-02T00:00:00Z', mediaRevision: 1,
    attachments: [{ id: 'synthetic-attachment', position: 0, providerType: 'image', mediaType: 'image', status: 'PENDING', revision: 1 }] };
  try {
    await env.mount(); await env.switchChannel('INSTAGRAM');
    await env.emit(handlers => handlers.onMessage('ig-a', pending));
    await env.emit(handlers => handlers.onMessage('ig-a', { ...pending, mediaRevision: 2, createdAt: '2099-01-01T00:00:00Z', attachments: [{ ...pending.attachments[0], status: 'READY', revision: 2 }] }));
    await env.resolve(env.detailRequests.find(request => request.id === 'ig-a'), { summary: summary('ig-a', 'INSTAGRAM'), messages: [pending], nextCursor: null });
    await env.emit(handlers => handlers.onMessage('ig-a', pending));
    const images = env.renderer.root.findAllByProps({ 'data-message': pending.id });
    assert.equal(images.length, 1);
    assert.equal(images[0].props['data-media-revision'], 2);
    assert.equal(images[0].props['data-attachment-status'], 'READY');
    assert.equal(images[0].props['data-created-at'], pending.createdAt);
  } finally { env.unmount(); }
});

test('a newer attachment revision cannot downgrade a terminal Instagram delivery in the workspace', async () => {
  const env = setup();
  const sent = { id: 'synthetic-sent-image', role: 'AI', content: 'Synthetic image', createdAt: '2026-01-02T00:00:00Z', deliveryStatus: 'SENT', mediaRevision: 1,
    attachments: [{ id: 'synthetic-outbound-attachment', position: 0, providerType: 'image', mediaType: 'image', status: 'PENDING', revision: 1 }] };
  try {
    await env.mount(); await env.switchChannel('INSTAGRAM');
    await env.emit(handlers => handlers.onMessage('ig-a', sent));
    await env.emit(handlers => handlers.onMessage('ig-a', { ...sent, deliveryStatus: 'SENDING', mediaRevision: 2, attachments: [{ ...sent.attachments[0], status: 'READY', revision: 2 }] }));
    const image = env.renderer.root.findByProps({ 'data-message': sent.id });
    assert.equal(image.props['data-delivery-status'], 'SENT');
    assert.equal(image.props['data-media-revision'], 2);
    assert.equal(image.props['data-attachment-status'], 'READY');
  } finally { env.unmount(); }
});
