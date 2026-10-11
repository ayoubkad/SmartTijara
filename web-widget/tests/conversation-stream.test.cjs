const { test } = require('node:test');
const assert = require('node:assert/strict');
const React = require('react');
const { act, create } = require('react-test-renderer');
const load = require('./load-typescript.cjs');

function setup() {
  let session = { sellerId: 'synthetic-seller-a', generation: 1, token: 'synthetic' }, renderer, state;
  const sources = [], timers = new Map(), marks = [], warnings = [];
  let timer = 0;
  class EventSource {
    constructor(url) { this.url = url; this.events = {}; this.closed = false; sources.push(this); }
    addEventListener(name, callback) { this.events[name] = callback; }
    close() { this.closed = true; }
  }
  const globals = { EventSource, setTimeout: callback => { timers.set(++timer, callback); return timer; }, clearTimeout: id => timers.delete(id),
    console: { ...console, warn: value => warnings.push(value) } };
  const eventStream = load('lib/eventStream.ts', {}, globals);
  const { useConversationStream } = load('app/dashboard/customers/hooks/useConversationStream.ts', {
    '@/lib/api': { conversationStreamUrl: () => `/synthetic/stream?seller=${session.sellerId}&generation=${session.generation}`, authStorage: { isCurrentSession: value => value === session } },
    '@/hooks/useAuthSession': { useAuthSession: () => session }, '@/lib/eventStream': eventStream,
    '@/lib/realtimeDiagnostics': { markRealtime: (stage, id) => marks.push({ stage, id }), markConversationRealtime: (stage, id) => marks.push({ stage, id }) },
    '../utils/isConversationSummary': load('app/dashboard/customers/utils/isConversationSummary.ts'),
  }, globals);
  function Harness({ handlers }) { state = useConversationStream(handlers); return null; }
  const render = handlers => act(() => { const component = React.createElement(Harness, { handlers }); if (renderer) renderer.update(component); else renderer = create(component); });
  const emit = (name, value, id = '') => act(() => { const source = sources.at(-1); (source.events[name] ?? source[`on${name}`])?.({ data: typeof value === 'string' ? value : JSON.stringify(value), lastEventId: id }); });
  const retry = () => act(() => { const pending = [...timers.values()]; timers.clear(); pending.forEach(callback => callback()); });
  return { render, emit, retry, sources, timers, marks, warnings, get state() { return state; },
    switchSeller: handlers => { session = { sellerId: 'synthetic-seller-b', generation: 2, token: 'synthetic-next' }; render(handlers); },
    unmount: () => act(() => renderer?.unmount()) };
}
const summary = { id: 'synthetic-ig', channel: 'INSTAGRAM', customerPhone: null, customerName: null, providerExternalId: 'synthetic-participant', integrationId: 'synthetic-integration', lastActivity: '2026-01-01T00:00:00Z', lastMessage: 'Synthetic', status: 'AI_HANDLING', priorityScore: 0, unreadCount: 0 };

test('one shared SSE delivers Instagram summaries and messages immediately, without a refetch or timer', () => {
  const env = setup(), received = [], messages = []; let opens = 0;
  try {
    env.render({ onConversation: value => received.push(value), onMessage: (...args) => messages.push(args), onConnected: () => opens++ });
    env.emit('open'); env.emit('connected', {});
    assert.equal(opens, 1); assert.equal(env.state, 'live');
    env.emit('conversation', summary, '100-0');
    env.emit('message', { conversationId: summary.id, message: { id: 'synthetic-message', role: 'CUSTOMER', content: 'Synthetic body', createdAt: '2026-01-01T00:00:00Z' } }, '101-0');
    assert.equal(received[0].channel, 'INSTAGRAM'); assert.equal(messages[0][0], summary.id);
    assert.equal(env.timers.size, 0); assert.ok(env.marks.some(mark => mark.stage === 'SSE_RECEIVED' && mark.id === summary.id));
    assert.equal(env.sources.length, 1);
  } finally { env.unmount(); }
});

test('reconnect requests catch-up once, preserves the latest cursor and ignores the closed source', () => {
  const env = setup(); let opens = 0, received = 0;
  try {
    const handlers = { onConnected: () => opens++, onConversation: () => received++ };
    env.render(handlers); env.emit('open');
    env.emit('conversation', summary, '105-0'); env.emit('conversation', summary, '103-0');
    const old = env.sources[0]; env.emit('error'); assert.equal(env.state, 'offline');
    env.retry(); assert.match(env.sources[1].url, /lastEventId=105-0$/);
    act(() => old.events.conversation({ data: JSON.stringify(summary) })); assert.equal(received, 2);
    env.emit('open'); env.emit('connected', {}); assert.equal(opens, 2);
    assert.equal(env.sources.filter(source => !source.closed).length, 1);
  } finally { env.unmount(); }
});

test('rapid rerender uses the latest handlers without reopening; seller changes and navigation clean up', () => {
  const env = setup(), seen = [];
  try {
    env.render({ onConversation: () => seen.push('old') });
    for (let i = 0; i < 20; i++) env.render({ onConversation: () => seen.push('latest') });
    env.emit('conversation', summary); assert.deepEqual(seen, ['latest']); assert.equal(env.sources.length, 1);
    const old = env.sources[0]; env.switchSeller({ onConversation: () => seen.push('seller-b') });
    assert.equal(old.closed, true); act(() => old.events.conversation({ data: JSON.stringify(summary) })); assert.equal(seen.length, 1);
    env.emit('conversation', summary); assert.equal(seen[1], 'seller-b');
    env.unmount(); env.retry(); assert.ok(env.sources.every(source => source.closed)); assert.equal(env.timers.size, 0);
  } finally { env.unmount(); }
});

test('malformed SSE is ignored with fixed diagnostics, never payload fragments or private data', () => {
  const env = setup(), received = [];
  try {
    env.render({ onConversation: value => received.push(value), onMessage: value => received.push(value) });
    env.emit('conversation', '{invalid private-synthetic-marker');
    env.emit('message', '{invalid private-synthetic-marker');
    env.emit('conversation', { ...summary, channel: 'OTHER' });
    env.emit('message', { conversationId: summary.id, message: { id: 'synthetic', role: 'UNKNOWN', content: 'Private-synthetic-marker' } });
    assert.equal(received.length, 0); assert.equal(env.warnings.length, 2);
    assert.ok(env.warnings.every(warning => !warning.includes('private-synthetic-marker')));
  } finally { env.unmount(); }
});

test('order events use the existing stream, keep only routing metadata, and ignore the replaced seller source', () => {
  const env = setup(), received = [];
  try {
    const handlers = { onOrder: (value, type) => received.push({ value, type }) };
    env.render(handlers);
    env.emit('order.created', { orderId: 'synthetic-order-a', conversationId: summary.id, deliveryName: 'Not forwarded' });
    env.emit('order.updated', { orderId: 'synthetic-order-a' });
    assert.deepEqual(JSON.parse(JSON.stringify(received)), [
      { value: { orderId: 'synthetic-order-a', conversationId: summary.id }, type: 'order.created' },
      { value: { orderId: 'synthetic-order-a' }, type: 'order.updated' },
    ]);
    assert.equal(env.sources.length, 1);
    env.emit('order.created', { orderId: null });
    env.emit('order.updated', { orderId: 'synthetic', conversationId: 123 });
    env.emit('order.updated', '{private-synthetic-marker');
    assert.equal(received.length, 2);
    assert.ok(env.warnings.every(value => !value.includes('private-synthetic-marker')));
    const old = env.sources[0];
    env.switchSeller(handlers);
    act(() => old.events['order.created']({ data: JSON.stringify({ orderId: 'old-seller-order' }) }));
    assert.equal(received.length, 2);
  } finally { env.unmount(); }
});
