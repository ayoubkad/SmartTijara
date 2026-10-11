const { test } = require('node:test');
const assert = require('node:assert/strict');
const React = require('react');
const { act, create } = require('react-test-renderer');
const loadTypescript = require('./load-typescript.cjs');

function setup() {
  let session = { sellerId: 'seller-a', token: 'token-a', generation: 1 };
  const listeners = new Map();
  const sources = [];
  const timers = new Map();
  const invalidations = [];
  const profiles = [];
  let clears = 0;
  let nextTimer = 0;
  let nextRefresh;
  const globals = {
    window: {
      addEventListener: (name, fn) => {
        if (!listeners.has(name)) listeners.set(name, new Set());
        listeners.get(name).add(fn);
      },
      removeEventListener: (name, fn) => listeners.get(name)?.delete(fn),
    },
    setTimeout: (fn, delay) => { timers.set(++nextTimer, { fn, delay }); return nextTimer; },
    clearTimeout: id => timers.delete(id),
  };
  const authStorage = {
    getSessionSnapshot: () => ({ ...session }),
    isCurrentSession: previous => previous.generation === session.generation && previous.token === session.token && previous.sellerId === session.sellerId,
  };
  const api = { authStorage, AUTH_SESSION_CHANGE_EVENT: 'session-change' };
  const authHook = loadTypescript('hooks/useAuthSession.ts', { '@/lib/api': api }, globals);
  const refreshQueue = loadTypescript('lib/refreshQueue.ts', {}, globals);
  const client = {
    isFetching: () => 0,
    invalidateQueries: (filter, options) => {
      assert.equal(options.cancelRefetch, false);
      invalidations.push(Array.from(filter.queryKey));
      return nextRefresh ?? Promise.resolve();
    },
  };
  const { useWhatsAppEventStream } = loadTypescript('hooks/useWhatsAppEventStream.ts', {
    '@tanstack/react-query': { useQueryClient: () => client },
    '@/lib/api': api,
    '@/lib/aiApi': loadTypescript('lib/aiApi.ts'),
    '@/hooks/useAuthSession': authHook,
    '@/lib/refreshQueue': refreshQueue,
    '@/lib/sellerProfile': {
      invalidateSellerProfileCache: () => clears++,
      fetchSellerProfile: async notify => { profiles.push(notify); return { id: session.sellerId }; },
    },
    '@/lib/eventStream': {
      subscribeToEventStream: (url, options) => {
        const source = { url, options, closed: false };
        sources.push(source);
        return () => { source.closed = true; };
      },
    },
  }, globals);
  const snapshots = [];
  function Consumer() { snapshots.push(authHook.useAuthSession()); return null; }
  function Layout({ consumers = 3 }) {
    useWhatsAppEventStream();
    return React.createElement(React.Fragment, null, ...Array.from({ length: consumers }, (_, key) => React.createElement(Consumer, { key })));
  }
  let renderer;
  const emit = name => act(() => [...(listeners.get(name) ?? [])].forEach(listener => listener()));
  return {
    sources, timers, invalidations, profiles, snapshots, listeners,
    get clears() { return clears; },
    render: () => act(() => { const element = React.createElement(Layout); if (renderer) renderer.update(element); else renderer = create(element); }),
    emit,
    changeSession: next => { session = next; emit('session-change'); },
    changeOtherTab: next => { session = next; emit('storage'); },
    setRefreshPromise: promise => { nextRefresh = promise; },
    flush: () => act(async () => { const pending = [...timers.values()]; timers.clear(); pending.forEach(timer => timer.fn()); }),
    unmount: () => act(() => renderer?.unmount()),
  };
}

test('one layout WhatsApp stream serves multiple consumers and coalesces state bursts into one profile notification', async () => {
  const env = setup();
  try {
    env.render();
    for (let i = 0; i < 30; i++) env.render();
    assert.equal(env.sources.length, 1);
    for (let i = 0; i < 30; i++) {
      env.sources[0].options.events.ready();
      env.sources[0].options.events['state-change']();
    }
    assert.equal(env.timers.size, 1);
    await env.flush();
    assert.equal(env.clears, 1);
    assert.deepEqual(env.profiles, [true]);
    assert.deepEqual(env.invalidations, [
      ['settings', 'whatsapp-status', 'seller-a', 1],
      ['dashboard', 'overview', 'seller-a', 1],
    ]);
  } finally { env.unmount(); }
});

test('state events arriving during a refresh cause only one trailing refresh', async () => {
  const env = setup();
  let resolve;
  env.setRefreshPromise(new Promise(yes => { resolve = yes; }));
  try {
    env.render();
    env.sources[0].options.events.ready();
    await env.flush();
    for (let i = 0; i < 30; i++) env.sources[0].options.events['state-change']();
    assert.equal(env.timers.size, 0);
    await act(async () => { resolve(); });
    env.setRefreshPromise(null);
    await env.flush();
    assert.equal(env.clears, 2);
    assert.equal(env.invalidations.length, 4);
    assert.equal(env.timers.size, 0);
  } finally { env.unmount(); }
});

test('credential changes rebind streams, cancel pending refreshes and ignore late old-session events', async () => {
  const env = setup();
  try {
    env.render();
    const old = env.sources[0];
    old.options.events.ready();
    env.changeSession({ sellerId: 'seller-a', token: 'new-token', generation: 2 });
    assert.equal(old.closed, true);
    assert.equal(env.sources.length, 2);
    old.options.events['state-change']();
    await env.flush();
    assert.equal(env.invalidations.length, 0);
    env.sources[1].options.events.ready();
    await env.flush();
    assert.equal(env.invalidations[0][3], 2);
    env.changeOtherTab({ sellerId: 'seller-b', token: 'token-b', generation: 3 });
    assert.equal(env.sources[1].closed, true);
    assert.ok(env.sources[2].url.includes('merchant_id=seller-b'));
  } finally { env.unmount(); }
  assert.ok([...env.listeners.values()].every(set => set.size === 0));
});

test('metadata updates preserve the session object and keep existing subscriptions', () => {
  const env = setup();
  try {
    env.render();
    const before = env.snapshots.at(-1);
    env.emit('storage');
    env.emit('session-change');
    assert.equal(env.snapshots.at(-1), before);
    assert.equal(env.sources.length, 1);
  } finally { env.unmount(); }
});
