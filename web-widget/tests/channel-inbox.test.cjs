const { test } = require('node:test');
const assert = require('node:assert/strict');
const React = require('react');
const { act, create } = require('react-test-renderer');
const loadTypescript = require('./load-typescript.cjs');

const summary = (id, channel = 'WHATSAPP', status = 'AI_HANDLING') => ({ id, channel, status, customerName: channel === 'INSTAGRAM' ? null : 'Client test', customerPhone: channel === 'INSTAGRAM' ? null : '+212600000001', integrationId: channel === 'INSTAGRAM' ? 'test-integration' : null, providerExternalId: channel === 'INSTAGRAM' ? `scoped-${id}` : null, lastMessage: null, lastActivity: '2026-01-01T00:00:00Z', priorityScore: 0, unreadCount: 0 });
const page = (content, last = true) => ({ content, last, number: 0, size: 20, totalElements: content.length, totalPages: 1 });
const defer = () => { let resolve, reject; const promise = new Promise((done, fail) => { resolve = done; reject = fail; }); return { promise, resolve, reject }; };

function setup(search = '', { deferCounts = false } = {}) {
  const requests = [], countRequests = [], details = [], timers = new Map(), listeners = new Map();
  let timerId = 0;
  const session = { sellerId: 'seller-test', token: 'synthetic', generation: 1 };
  let url = new URL(`https://fixture.invalid/dashboard/customers${search}`);
  const window = {
    get location() { return { href: url.href, pathname: url.pathname, search: url.search, hash: url.hash }; },
    history: { pushState: (_, __, path) => { url = new URL(path, url); }, replaceState: (_, __, path) => { url = new URL(path, url); } },
    addEventListener: (name, callback) => listeners.set(name, callback),
    removeEventListener: name => listeners.delete(name),
  };
  const globals = { window, URL, URLSearchParams, AbortController,
    setTimeout: callback => { const id = ++timerId; timers.set(id, callback); return id; }, clearTimeout: id => timers.delete(id) };
  const api = {
    authStorage: { isCurrentSession: value => value === session },
    listConversations: (status, offset, size, signal, channel) => { const wait = defer(); requests.push({ status, offset, size, signal, channel, ...wait }); return wait.promise; },
    listConversationCounts: (signal, channel) => { const wait = defer(); countRequests.push({ signal, channel, ...wait }); return deferCounts ? wait.promise : Promise.resolve({ all: channel === 'INSTAGRAM' ? 4 : 7, aiHandling: 0, hotLead: 0, humanTaken: 0, requiresAttention: 0, resolved: 0 }); },
    getConversationDetail: (id, _before, _limit, _timestamp, signal) => { const wait = defer(); details.push({ id, signal, ...wait }); return wait.promise; },
  };
  const phone = loadTypescript('lib/phone.ts');
  const identity = loadTypescript('app/dashboard/customers/utils/conversationIdentity.ts', { '@/lib/phone': phone });
  const key = loadTypescript('app/dashboard/customers/utils/conversationIdKey.ts');
  const sorting = loadTypescript('app/dashboard/customers/utils/sortConversations.ts', { './conversationIdentity': identity, './conversationIdKey': key });
  const merging = loadTypescript('app/dashboard/customers/utils/mergeConversation.ts', { './conversationIdentity': identity, './conversationIdKey': key, './sortConversations': sorting });
  const navigation = loadTypescript('app/dashboard/customers/utils/channelNavigation.ts', {}, globals);
  const { useChannelConversations } = loadTypescript('app/dashboard/customers/hooks/useChannelConversations.ts', {
    '@/lib/api': api, '@/lib/realtimeDiagnostics': { markConversationRealtime() {} }, '@/lib/refreshQueue': loadTypescript('lib/refreshQueue.ts', {}, globals), '../utils/conversationIdKey': key,
    '../utils/mergeConversation': merging, '../utils/channelNavigation': navigation,
  }, globals);
  let current, renderer;
  function Harness() { current = useChannelConversations(session); return null; }
  const mount = () => act(async () => { renderer = create(React.createElement(Harness)); await Promise.resolve(); });
  const run = callback => act(async () => { callback(current); await Promise.resolve(); });
  const resolve = (request, value) => act(async () => { request.resolve(value); await Promise.resolve(); });
  const reject = request => act(async () => { request.reject(new Error('Synthetic unavailable')); await Promise.resolve(); });
  const flushCounts = () => run(() => { const pending = [...timers.values()]; timers.clear(); pending.forEach(callback => callback()); });
  return { mount, run, resolve, reject, flushCounts, requests, countRequests, details, get current() { return current; }, get url() { return url; },
    pop: search => run(() => { url = new URL(`https://fixture.invalid/dashboard/customers${search}`); listeners.get('popstate')?.(); }),
    unmount: () => act(() => renderer?.unmount()) };
}

test('channel switch aborts requests and ignores a late WhatsApp response', async () => {
  const env = setup();
  try {
    await env.mount();
    assert.equal(env.requests[0].channel, 'WHATSAPP');
    await env.run(current => current.changeChannel('INSTAGRAM'));
    assert.equal(env.requests[0].signal.aborted, true);
    assert.equal(env.requests[1].channel, 'INSTAGRAM');
    await env.resolve(env.requests[1], page([summary('ig-a', 'INSTAGRAM')]));
    await env.resolve(env.requests[0], page([summary('wa-a')]));
    assert.deepEqual(Array.from(env.current.conversations, item => item.id), ['ig-a']);
    await env.flushCounts();
    assert.equal(env.current.counts.all, 4);
    assert.equal(env.url.searchParams.get('channel'), 'INSTAGRAM');
  } finally { env.unmount(); }
});

test('each channel retains its filter, search, loaded pages and selected conversation', async () => {
  const env = setup();
  try {
    await env.mount();
    await env.resolve(env.requests[0], page([summary('wa-a')], false));
    await env.run(current => { current.setSelectedId('wa-a'); current.setSearchQuery('WhatsApp search'); });
    await env.run(current => { void current.loadConversations(1); });
    await env.resolve(env.requests[1], page([{ ...summary('wa-b'), customerPhone: '+212600000002' }]));
    await env.run(current => current.changeChannel('INSTAGRAM'));
    await env.resolve(env.requests[2], page([summary('ig-a', 'INSTAGRAM')]));
    await env.run(current => { current.setSearchQuery('Instagram search'); current.setSelectedId('ig-a'); current.setActiveStatus('HUMAN_TAKEN'); });
    await env.resolve(env.requests[3], page([summary('ig-a', 'INSTAGRAM', 'HUMAN_TAKEN')]));
    await env.run(current => current.changeChannel('WHATSAPP'));
    assert.equal(env.current.activeStatus, 'ALL');
    assert.equal(env.current.searchQuery, 'WhatsApp search');
    assert.equal(env.current.selectedId, 'wa-a');
    assert.equal(env.current.page, 1);
    assert.equal(env.current.conversations.length, 2);
    assert.equal(env.requests.length, 4, 'returning to a loaded inbox does not discard its pages');
    await env.run(current => current.changeChannel('INSTAGRAM'));
    assert.equal(env.current.activeStatus, 'HUMAN_TAKEN');
    assert.equal(env.current.searchQuery, 'Instagram search');
    assert.equal(env.current.selectedId, 'ig-a');
  } finally { env.unmount(); }
});

test('summary events update their own inbox and pagination does not duplicate messages or contacts', async () => {
  const env = setup();
  try {
    await env.mount();
    await env.resolve(env.requests[0], page([summary('wa-a')], false));
    await env.run(current => current.updateConversation(summary('ig-event', 'INSTAGRAM')));
    assert.deepEqual(Array.from(env.current.conversations, item => item.id), ['wa-a']);
    await env.run(current => { void current.loadConversations(1); });
    await env.resolve(env.requests[1], page([summary('wa-a'), { ...summary('wa-b'), customerPhone: '+212600000002' }, summary('wrong-channel', 'INSTAGRAM')]));
    assert.equal(env.current.conversations.length, 2);
    await env.run(current => current.changeChannel('INSTAGRAM'));
    await env.resolve(env.requests[2], page([summary('ig-event', 'INSTAGRAM'), summary('ig-b', 'INSTAGRAM')]));
    assert.deepEqual(Array.from(env.current.conversations, item => item.channel), ['INSTAGRAM', 'INSTAGRAM']);
    assert.equal(new Set(env.current.conversations.map(item => item.id)).size, 2);
  } finally { env.unmount(); }
});

test('a selected deep link without channel resolves the owned detail before listing and preserves legacy filters', async () => {
  const env = setup('?selected=ig-a&filter=requires_attention&other=keep');
  try {
    await env.mount();
    assert.equal(env.requests.length, 0);
    assert.equal(env.details[0].id, 'ig-a');
    await env.resolve(env.details[0], { summary: summary('ig-a', 'INSTAGRAM'), messages: [], nextCursor: null });
    assert.equal(env.requests[0].channel, 'INSTAGRAM');
    assert.equal(env.requests[0].status, 'REQUIRES_ATTENTION');
    assert.equal(env.current.selectedId, 'ig-a');
    assert.equal(env.url.searchParams.get('other'), 'keep');
    assert.equal(env.url.searchParams.get('filter'), 'requires_attention');
    assert.equal(env.url.searchParams.get('channel'), 'INSTAGRAM');
  } finally { env.unmount(); }
});

test('back and forward navigation restore channel, status and selection without mutating conversations', async () => {
  const env = setup();
  try {
    await env.mount();
    await env.resolve(env.requests[0], page([summary('wa-a')]));
    await env.pop('?channel=INSTAGRAM&status=RESOLVED&selected=ig-a');
    await env.resolve(env.details[0], { summary: summary('ig-a', 'INSTAGRAM', 'RESOLVED'), messages: [], nextCursor: null });
    assert.equal(env.current.activeChannel, 'INSTAGRAM');
    assert.equal(env.current.activeStatus, 'RESOLVED');
    assert.equal(env.current.selectedId, 'ig-a');
    await env.resolve(env.requests[1], page([summary('ig-a', 'INSTAGRAM', 'RESOLVED')]));
    await env.pop('?channel=WHATSAPP&status=ALL&selected=wa-a');
    await env.resolve(env.details[1], { summary: summary('wa-a'), messages: [], nextCursor: null });
    assert.equal(env.current.selectedId, 'wa-a');
    assert.equal(env.current.conversations[0].status, 'AI_HANDLING');
  } finally { env.unmount(); }
});


test('returning after an aborted refresh clears loading and retains the previously loaded pages', async () => {
  const env = setup();
  try {
    await env.mount();
    await env.resolve(env.requests[0], page([summary('wa-a')]));
    await env.run(current => { void current.loadConversations(0); });
    assert.equal(env.current.isLoadingList, true);
    await env.run(current => current.changeChannel('INSTAGRAM'));
    assert.equal(env.requests[1].signal.aborted, true);
    await env.resolve(env.requests[2], page([summary('ig-a', 'INSTAGRAM')]));
    await env.run(current => current.changeChannel('WHATSAPP'));
    assert.equal(env.current.isLoadingList, false);
    assert.equal(env.current.conversations[0].id, 'wa-a');
    await env.resolve(env.requests[1], page([summary('wa-late')]));
    assert.equal(env.current.conversations[0].id, 'wa-a');
  } finally { env.unmount(); }
});

test('a stale explicit channel in a selected deep link aligns with the owned conversation', async () => {
  const env = setup('?channel=WHATSAPP&selected=ig-a');
  try {
    await env.mount();
    assert.equal(env.requests.length, 0);
    await env.resolve(env.details[0], { summary: summary('ig-a', 'INSTAGRAM'), messages: [], nextCursor: null });
    assert.equal(env.current.activeChannel, 'INSTAGRAM');
    assert.equal(env.requests[0].channel, 'INSTAGRAM');
    assert.equal(env.url.searchParams.get('channel'), 'INSTAGRAM');
  } finally { env.unmount(); }
});

test('drafts survive inbox changes and late failures restore the correct conversation without overwriting newer text', async () => {
  const { useConversationDrafts } = loadTypescript('app/dashboard/customers/hooks/useConversationDrafts.ts');
  let current, renderer;
  function Harness({ id, session = 'seller-a:1' }) { current = useConversationDrafts(id, session); return null; }
  const render = (id, session) => act(() => { const element = React.createElement(Harness, { id, session }); if (renderer) renderer.update(element); else renderer = create(element); });
  try {
    render('wa-a'); act(() => current.setDraft('WhatsApp draft'));
    render('ig-a'); act(() => current.setDraft('Instagram draft'));
    render('wa-a'); assert.equal(current.draft, 'WhatsApp draft');
    act(() => current.setDraft(''));
    render('ig-a'); act(() => current.restoreDraft('wa-a', 'failed draft'));
    assert.equal(current.draft, 'Instagram draft');
    render('wa-a'); assert.equal(current.draft, 'failed draft');
    act(() => current.setDraft('newer text'));
    act(() => current.restoreDraft('wa-a', 'old failed draft'));
    assert.equal(current.draft, 'newer text');
    render('wa-a', 'seller-b:1'); assert.equal(current.draft, '');
  } finally { act(() => renderer?.unmount()); }
});

test('platform tabs expose selection, local recognizable logos and keyboard navigation', () => {
  const navigation = loadTypescript('app/dashboard/customers/utils/channelNavigation.ts');
  const Logo = loadTypescript('app/dashboard/customers/components/PlatformLogo.tsx', { 'next/image': props => React.createElement('img', props) }).PlatformLogo;
  const { ChannelTabs } = loadTypescript('app/dashboard/customers/components/ChannelTabs.tsx', {
    '../utils/channelNavigation': navigation, './PlatformLogo': { PlatformLogo: Logo }, '../customers.module.css': {},
  });
  const changes = []; let renderer;
  try {
    act(() => { renderer = create(React.createElement(ChannelTabs, { channel: 'WHATSAPP', onChange: channel => changes.push(channel) })); });
    const tabs = renderer.root.findAllByProps({ role: 'tab' });
    assert.equal(tabs.length, 2);
    assert.equal(tabs[0].props['aria-selected'], true);
    assert.equal(tabs[1].props.tabIndex, -1);
    assert.deepEqual(renderer.root.findAllByType('img').map(node => node.props.src), ['/platforms/whatsapp.svg', '/platforms/instagram.svg']);
    let prevented = false;
    act(() => tabs[0].props.onKeyDown({ key: 'ArrowRight', preventDefault: () => { prevented = true; } }));
    assert.equal(prevented, true);
    assert.deepEqual(changes, ['INSTAGRAM']);
    assert.equal(renderer.root.findAllByProps({ 'data-channel-ai-paused': 'true' }).length, 0);

    act(() => {
      renderer.update(React.createElement(ChannelTabs, {
        channel: 'WHATSAPP',
        onChange: channel => changes.push(channel),
        whatsappAiEnabled: false,
        instagramAiEnabled: true,
      }));
    });
    assert.equal(tabs[0].findAllByProps({ 'data-channel-ai-paused': 'true' }).length, 0);
    assert.equal(tabs[1].findAllByProps({ 'data-channel-ai-paused': 'true' }).length, 0);
  } finally { act(() => renderer?.unmount()); }
});

test('list and counts API keep legacy arguments and append the optional channel without losing cancellation', async () => {
  const requests = [];
  const axios = { create: () => ({
    interceptors: { request: { use() {} }, response: { use() {} } },
    get: async (url, config) => { requests.push({ url, config }); return { data: { synthetic: true } }; },
  }) };
  const api = loadTypescript('lib/api.ts', { axios, './rateLimitRetry': { installReadRateLimitRetry() {} } });
  const controller = new AbortController();
  await api.listConversations('HUMAN_TAKEN', 2, 20, controller.signal);
  await api.listConversations('ALL', 0, 20, controller.signal, 'INSTAGRAM');
  await api.listConversationCounts(controller.signal);
  await api.listConversationCounts(controller.signal, 'WHATSAPP');
  assert.equal(requests[0].config.params.status, 'HUMAN_TAKEN');
  assert.equal(requests[0].config.params.page, 2);
  assert.equal(Object.hasOwn(requests[0].config.params, 'channel'), false);
  assert.equal(requests[1].config.params.channel, 'INSTAGRAM');
  assert.equal(Object.hasOwn(requests[2].config, 'params'), false);
  assert.equal(requests[3].config.params.channel, 'WHATSAPP');
  assert.ok(requests.every(request => request.config.signal === controller.signal));
});

test('late page snapshots and old replay cannot undo an immediate Instagram preview or status', async () => {
  const env = setup('?channel=INSTAGRAM');
  try {
    await env.mount();
    await env.resolve(env.requests[0], page([summary('ig-a', 'INSTAGRAM')], false));
    await env.run(current => { void current.loadConversations(1); });
    const live = { ...summary('ig-a', 'INSTAGRAM', 'HUMAN_TAKEN'), lastMessage: 'Synthetic current', lastActivity: '2026-01-02T00:00:00Z' };
    await env.run(current => current.updateConversation(live));
    await env.resolve(env.requests[1], page([summary('ig-a', 'INSTAGRAM'), summary('ig-b', 'INSTAGRAM')]));
    assert.equal(env.current.conversations.find(item => item.id === 'ig-a').lastMessage, 'Synthetic current');
    await env.run(current => current.updateConversation(summary('ig-a', 'INSTAGRAM')));
    assert.equal(env.current.conversations.find(item => item.id === 'ig-a').status, 'HUMAN_TAKEN');
    await env.run(current => { void current.loadConversations(0); });
    await env.resolve(env.requests[2], page([summary('ig-a', 'INSTAGRAM')]));
    assert.equal(env.current.conversations.find(item => item.id === 'ig-a').lastMessage, 'Synthetic current');
    assert.equal(env.current.conversations.filter(item => item.id === 'ig-a').length, 1);
  } finally { env.unmount(); }
});

test('message-only events immediately update preview and ALL follows server activity ordering', async () => {
  const env = setup('?channel=INSTAGRAM');
  try {
    await env.mount();
    await env.resolve(env.requests[0], page([{ ...summary('ig-a', 'INSTAGRAM'), priorityScore: 100 }, summary('ig-b', 'INSTAGRAM')]));
    await env.run(current => current.updateMessagePreview('ig-b', { id: 'synthetic-message', role: 'CUSTOMER', content: 'Synthetic preview', createdAt: '2026-01-02T00:00:00Z' }));
    assert.equal(env.current.conversations[0].id, 'ig-b');
    assert.equal(env.current.conversations[0].lastMessageRole, 'CUSTOMER');
    assert.equal(env.current.conversations[0].lastMessageId, 'synthetic-message');
    await env.run(current => current.updateMessagePreview('ig-b', { id: 'old', role: 'CUSTOMER', content: 'Synthetic old', createdAt: '2026-01-01T00:00:00Z' }));
    assert.equal(env.current.conversations[0].lastMessage, 'Synthetic preview');
  } finally { env.unmount(); }
});

test('an unknown message resolves only its owned conversation and routes the returned Instagram identity', async () => {
  const env = setup();
  try {
    await env.mount(); await env.resolve(env.requests[0], page([summary('wa-a')]));
    await env.run(current => current.updateMessagePreview('ig-new', { id: 'synthetic-new', role: 'CUSTOMER', content: 'Synthetic new', createdAt: '2026-01-02T00:00:00Z' }));
    await env.run(current => current.updateMessagePreview('ig-new', { id: 'synthetic-new', role: 'CUSTOMER', content: 'Synthetic new', createdAt: '2026-01-02T00:00:00Z' }));
    assert.equal(env.details.length, 1); assert.equal(env.requests.length, 1);
    await env.resolve(env.details[0], { summary: summary('ig-new', 'INSTAGRAM'), messages: [], nextCursor: null });
    assert.deepEqual(Array.from(env.current.conversations, item => item.id), ['wa-a']);
    await env.run(current => current.changeChannel('INSTAGRAM'));
    assert.equal(env.current.conversations[0].id, 'ig-new');
  } finally { env.unmount(); }
});

test('reconnect refreshes loaded pages in each channel, removes deleted records and keeps mid-fetch SSE', async () => {
  const env = setup();
  try {
    await env.mount(); await env.resolve(env.requests[0], page([summary('wa-a')], false));
    await env.run(current => { void current.loadConversations(1); });
    await env.resolve(env.requests[1], page([{ ...summary('wa-deleted'), customerPhone: '+212600000003' }]));
    await env.run(current => current.changeChannel('INSTAGRAM'));
    await env.resolve(env.requests[2], page([summary('ig-a', 'INSTAGRAM')]));
    await env.run(current => current.reconcileAfterConnect());
    assert.equal(env.requests[3].channel, 'WHATSAPP'); assert.equal(env.requests[4].channel, 'INSTAGRAM');
    await env.run(current => current.updateConversation({ ...summary('ig-new', 'INSTAGRAM'), lastActivity: '2026-01-02T00:00:00Z' }));
    await env.resolve(env.requests[4], page([summary('ig-a', 'INSTAGRAM')]));
    assert.deepEqual(Array.from(env.current.conversations, item => item.id), ['ig-new', 'ig-a']);
    await env.resolve(env.requests[3], page([summary('wa-a')], false));
    assert.equal(env.requests[5].offset, 1);
    await env.resolve(env.requests[5], page([]));
    await env.run(current => current.changeChannel('WHATSAPP'));
    assert.equal(env.current.page, 1); assert.equal(env.current.hasMore, false);
    assert.deepEqual(Array.from(env.current.conversations, item => item.id), ['wa-a']);
  } finally { env.unmount(); }
});

test('an event during a counts request discards the stale counts and reconciles without double increments', async () => {
  const env = setup('?channel=INSTAGRAM', { deferCounts: true });
  const counts = all => ({ all, aiHandling: all, hotLead: 0, humanTaken: 0, requiresAttention: 0, resolved: 0 });
  try {
    await env.mount(); await env.resolve(env.requests[0], page([summary('ig-a', 'INSTAGRAM')]));
    await env.flushCounts();
    await env.run(current => current.updateConversation(summary('ig-new', 'INSTAGRAM')));
    await env.resolve(env.countRequests[0], counts(1));
    assert.equal(env.current.counts, null);
    await env.flushCounts();
    await env.resolve(env.countRequests[1], counts(2));
    assert.equal(env.current.counts.all, 2);
    await env.run(current => current.updateConversation(summary('ig-new', 'INSTAGRAM')));
    await env.flushCounts(); await env.resolve(env.countRequests[2], counts(2));
    assert.equal(env.current.counts.all, 2);
  } finally { env.unmount(); }
});

test('fresh reconnect metadata wins equal activity timestamps while a mid-fetch equal-time SSE wins the snapshot', async () => {
  const env = setup('?channel=INSTAGRAM');
  try {
    await env.mount(); await env.resolve(env.requests[0], page([summary('ig-a', 'INSTAGRAM')]));
    await env.run(current => current.updateConversation(summary('ig-a', 'INSTAGRAM')));
    await env.run(current => current.reconcileAfterConnect());
    await env.resolve(env.requests[1], page([summary('ig-a', 'INSTAGRAM', 'HUMAN_TAKEN')]));
    assert.equal(env.current.conversations[0].status, 'HUMAN_TAKEN');
    await env.run(current => current.reconcileAfterConnect());
    await env.run(current => current.updateConversation(summary('ig-a', 'INSTAGRAM', 'RESOLVED')));
    await env.resolve(env.requests[2], page([summary('ig-a', 'INSTAGRAM', 'HUMAN_TAKEN')]));
    assert.equal(env.current.conversations[0].status, 'RESOLVED');
    await env.run(current => { void current.loadConversations(0); });
    await env.run(current => current.updateConversation(summary('ig-a', 'INSTAGRAM', 'AI_HANDLING')));
    await env.resolve(env.requests[3], page([summary('ig-a', 'INSTAGRAM', 'RESOLVED')]));
    assert.equal(env.current.conversations[0].status, 'AI_HANDLING');
  } finally { env.unmount(); }
});

test('initial stream-open catch-up cancels the older snapshot and keeps loading until authoritative data arrives', async () => {
  const env = setup('?channel=INSTAGRAM');
  try {
    await env.mount(); await env.run(current => current.reconcileAfterConnect());
    assert.equal(env.requests[0].signal.aborted, true); assert.equal(env.current.isLoadingList, true);
    await env.resolve(env.requests[1], page([summary('ig-new', 'INSTAGRAM')]));
    assert.equal(env.current.isLoadingList, false); assert.equal(env.current.conversations[0].id, 'ig-new');
    await env.resolve(env.requests[0], page([summary('ig-stale', 'INSTAGRAM')]));
    assert.equal(env.current.conversations[0].id, 'ig-new');
  } finally { env.unmount(); }
});

test('an unavailable initial reconnect snapshot shows a recoverable error instead of a false empty inbox', async () => {
  const env = setup('?channel=INSTAGRAM');
  try {
    await env.mount(); await env.run(current => current.reconcileAfterConnect());
    await env.reject(env.requests[1]);
    assert.equal(env.current.isLoadingList, false); assert.equal(env.current.error, 'customers.ui.impossible_de_charger_les_conversations_actualisez_la_liste_pour_reessayer');
    const { translateForLocale } = loadTypescript('lib/i18n/core.ts');
    assert.ok(translateForLocale('fr', env.current.error).includes('Actualisez la liste'));
    assert.ok(translateForLocale('ar', env.current.error).includes('تعذّر تحميل المحادثات'));
    await env.run(current => { void current.loadConversations(0); });
    await env.resolve(env.requests[2], page([summary('ig-a', 'INSTAGRAM')]));
    assert.equal(env.current.error, null); assert.equal(env.current.conversations[0].id, 'ig-a');
  } finally { env.unmount(); }
});
