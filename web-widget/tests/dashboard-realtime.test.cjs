const { test } = require('node:test');
const assert = require('node:assert/strict');
const React = require('react');
const { act, create } = require('react-test-renderer');
const loadTypescript = require('./load-typescript.cjs');

function setup() {
  const sources = [];
  const invalidations = [];
  const timers = new Map();
  let nextTimer = 0;
  class EventSource {
    constructor(url) { this.url = url; this.events = {}; this.closed = false; sources.push(this); }
    addEventListener(name, callback) { this.events[name] = callback; }
    close() { this.closed = true; }
    emit(name) { (this.events[name] ?? this[`on${name}`])?.(); }
  }
  const client = {
    isFetching: () => 0,
    invalidateQueries: ({ queryKey }, options) => {
      assert.equal(options.cancelRefetch, false);
      invalidations.push(Array.from(queryKey));
      return Promise.resolve();
    },
  };
  const globals = {
    window: {}, EventSource,
    setTimeout: (fn) => { const id = ++nextTimer; timers.set(id, fn); return id; },
    clearTimeout: (id) => timers.delete(id),
  };
  const eventStream = loadTypescript('lib/eventStream.ts', {}, globals);
  if (eventStream._resetSharedStreamsForTesting) {
    eventStream._resetSharedStreamsForTesting();
  }
  let currentSeller = null;
  let generation = 1;
  const authStorage = {
    getSessionSnapshot: () => ({ sellerId: currentSeller, token: `token-${currentSeller}`, generation }),
    isCurrentSession: snapshot => snapshot.sellerId === currentSeller && snapshot.generation === generation,
  };
  const refreshQueue = loadTypescript('lib/refreshQueue.ts', {}, globals);
  const { useDashboardRealtime } = loadTypescript('hooks/useDashboardOverview.ts', {
    '@tanstack/react-query': { useQueryClient: () => client },
    '@/lib/api': { authStorage, conversationStreamUrl: () => `/api/conversations/stream?seller=${currentSeller || ''}&generation=${generation}` },
    '@/lib/aiApi': loadTypescript('lib/aiApi.ts'),
    '@/lib/eventStream': eventStream,
    '@/lib/refreshQueue': refreshQueue,
    '@/hooks/useAuthSession': { useAuthSession: () => authStorage.getSessionSnapshot() },
  }, globals);
  function Component({ sellerId, generation }) { useDashboardRealtime(sellerId, generation); return null; }
  let renderer;
  const render = (sellerId, nextGeneration = generation) => act(() => {
    currentSeller = sellerId;
    generation = nextGeneration;
    const element = React.createElement(Component, { sellerId, generation });
    if (renderer) renderer.update(element);
    else renderer = create(element);
  });
  return {
    sources, invalidations, timers, render,
    flush: () => act(async () => { const pending = [...timers.values()]; timers.clear(); pending.forEach(fn => fn()); }),
    unmount: () => act(() => renderer?.unmount()),
  };
}

test('rerenders and query refresh cycles keep one conversation subscription without a second WhatsApp subscriber', async () => {
  const env = setup();
  try {
    env.render('seller-a');
    env.sources[0].emit('open');
    env.sources[0].emit('conversation');
    await env.flush();
    for (let i = 0; i < 50; i++) env.render('seller-a');
    assert.equal(env.sources.length, 1);
    assert.equal(env.sources.filter(s => !s.closed).length, 1);
    assert.equal(env.invalidations.length, 2);
    assert.equal(env.timers.size, 0);
  } finally { env.unmount(); }
});

test('conversation and message bursts share one debounce', async () => {
  const env = setup();
  try {
    env.render('seller-a');
    for (let i = 0; i < 20; i++) {
      env.sources[0].emit('conversation');
      env.sources[0].emit('message');
    }
    assert.equal(env.timers.size, 1);
    await env.flush();
    assert.deepEqual(env.invalidations, [
      ['dashboard', 'overview', 'seller-a', 1], ['conversations', 'recent-overview', 'seller-a', 1],
    ]);
  } finally { env.unmount(); }
});

test('initial open and reconnect reconcile overview once even when no events are replayed', async () => {
  const env = setup();
  try {
    env.render('seller-a');
    const first = env.sources[0];
    first.emit('open');
    await env.flush();
    assert.deepEqual(env.invalidations, [
      ['dashboard', 'overview', 'seller-a', 1], ['conversations', 'recent-overview', 'seller-a', 1],
    ]);

    first.emit('error');
    await env.flush(); // reconnect backoff, without a business event or replay
    const second = env.sources[1];
    assert.equal(first.closed, true);
    assert.equal(env.sources.filter(source => !source.closed).length, 1);
    second.emit('open');
    second.emit('conversation'); // replay and open share the same bounded refresh
    second.emit('message');
    await env.flush();
    assert.equal(env.invalidations.length, 4);
    assert.equal(env.timers.size, 0);

    second.emit('error');
    await env.flush();
    env.sources[2].emit('open'); // only the authoritative snapshot recovers state
    await env.flush();
    assert.equal(env.invalidations.length, 6);
    assert.equal(env.sources.filter(source => !source.closed).length, 1);
  } finally { env.unmount(); }
});

test('seller changes close old streams and cancel pending refreshes', async () => {
  const env = setup();
  try {
    env.render('seller-a');
    env.sources[0].emit('message');
    env.render('seller-b');
    await env.flush();
    assert.ok(env.sources[0].closed);
    env.sources[0].emit('message'); // An already queued browser callback is harmless.
    await env.flush();
    assert.equal(env.invalidations.length, 0);
    env.sources[1].emit('message');
    await env.flush();
    assert.equal(env.invalidations[0][2], 'seller-b');
  } finally { env.unmount(); }
});

test('unmount cancels timers and closes streams; no seller opens nothing', async () => {
  const env = setup();
  env.render(null);
  assert.equal(env.sources.length, 0);
  env.render('seller-a');
  env.sources[0].emit('conversation');
  env.unmount();
  env.sources[0].emit('conversation');
  await env.flush();
  assert.ok(env.sources.every(s => s.closed));
  assert.equal(env.invalidations.length, 0);
});

test('new credentials for the same seller close the previous stream and isolate refresh keys', async () => {
  const env = setup();
  try {
    env.render('seller-a', 1);
    env.sources[0].emit('conversation');
    env.render('seller-a', 2);
    assert.equal(env.sources[0].closed, true);
    await env.flush();
    assert.equal(env.invalidations.length, 0);
    env.sources[1].emit('message');
    await env.flush();
    assert.equal(env.invalidations[0][3], 2);
  } finally { env.unmount(); }
});

test('useDashboardOverview does not open a second realtime stream when layout already owns useDashboardRealtime', () => {
  const sources = [];
  class EventSource {
    constructor(url) { this.url = url; this.events = {}; this.closed = false; sources.push(this); }
    addEventListener(name, callback) { this.events[name] = callback; }
    close() { this.closed = true; }
  }
  const globals = { window: {}, EventSource, setTimeout: () => 1, clearTimeout: () => {} };
  const eventStream = loadTypescript('lib/eventStream.ts', {}, globals);
  eventStream._resetSharedStreamsForTesting?.();
  const authStorage = {
    getSessionSnapshot: () => ({ sellerId: 'seller-a', token: 'tok', generation: 1 }),
    isCurrentSession: () => true,
  };
  const { useDashboardOverview } = loadTypescript('hooks/useDashboardOverview.ts', {
    '@tanstack/react-query': {
      useQuery: () => ({ data: null, isLoading: false, isError: false, error: null, refetch: () => {} }),
      useQueryClient: () => ({}),
    },
    '@/lib/api': { authStorage, conversationStreamUrl: () => '/api/conversations/stream' },
    '@/lib/aiApi': loadTypescript('lib/aiApi.ts'),
    '@/lib/eventStream': eventStream,
    '@/lib/refreshQueue': loadTypescript('lib/refreshQueue.ts', {}, globals),
    '@/hooks/useAuthSession': { useAuthSession: () => authStorage.getSessionSnapshot() },
  }, globals);
  function DualConsumer() {
    useDashboardOverview();
    useDashboardOverview();
    return null;
  }
  let view;
  act(() => { view = create(React.createElement(DualConsumer)); });
  try {
    assert.equal(sources.length, 0, 'useDashboardOverview must not open SSE streams on its own');
  } finally {
    act(() => view.unmount());
  }
});
