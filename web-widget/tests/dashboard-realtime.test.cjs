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
  const client = { invalidateQueries: ({ queryKey }) => invalidations.push(Array.from(queryKey)) };
  const globals = {
    window: {}, EventSource,
    setTimeout: (fn) => { const id = ++nextTimer; timers.set(id, fn); return id; },
    clearTimeout: (id) => timers.delete(id),
  };
  const eventStream = loadTypescript('lib/eventStream.ts', {}, globals);
  if (eventStream._resetSharedStreamsForTesting) {
    eventStream._resetSharedStreamsForTesting();
  }
  const { useDashboardRealtime } = loadTypescript('hooks/useDashboardOverview.ts', {
    '@tanstack/react-query': { useQueryClient: () => client },
    '@/lib/api': { conversationStreamUrl: () => '/api/conversations/stream' },
    '@/lib/eventStream': eventStream,
  }, globals);
  function Component({ sellerId }) { useDashboardRealtime(sellerId); return null; }
  let renderer;
  const render = (sellerId) => act(() => {
    const element = React.createElement(Component, { sellerId });
    if (renderer) renderer.update(element);
    else renderer = create(element);
  });
  return {
    sources, invalidations, timers, render,
    flush: () => act(() => { const pending = [...timers.values()]; timers.clear(); pending.forEach(fn => fn()); }),
    unmount: () => act(() => renderer?.unmount()),
  };
}

test('rerenders and open/query refresh cycles keep exactly one subscription per endpoint', () => {
  const env = setup();
  try {
    env.render('seller-a');
    env.sources[0].emit('open');
    env.sources[1].emit('ready');
    env.flush();
    for (let i = 0; i < 50; i++) env.render('seller-a');
    assert.equal(env.sources.length, 2);
    assert.equal(env.sources.filter(s => !s.closed).length, 2);
    assert.equal(env.invalidations.length, 2);
    assert.equal(env.timers.size, 0);
  } finally { env.unmount(); }
});

test('conversation, message and WhatsApp bursts share one debounce', () => {
  const env = setup();
  try {
    env.render('seller-a');
    for (let i = 0; i < 20; i++) {
      env.sources[0].emit('conversation');
      env.sources[0].emit('message');
      env.sources[1].emit('state-change');
    }
    assert.equal(env.timers.size, 1);
    env.flush();
    assert.deepEqual(env.invalidations, [
      ['dashboard', 'overview', 'seller-a'], ['conversations', 'recent-overview'],
    ]);
  } finally { env.unmount(); }
});

test('seller changes close old streams and cancel pending refreshes', () => {
  const env = setup();
  try {
    env.render('seller-a');
    env.sources[0].emit('message');
    env.render('seller-b');
    assert.equal(env.sources[0].url, env.sources[2].url);
    assert.equal(env.sources.length, 4);
    env.flush();
    assert.ok(env.sources.slice(0, 2).every(s => s.closed));
    env.sources[0].emit('message'); // An already queued browser callback is harmless.
    env.flush();
    assert.equal(env.invalidations.length, 0);
    env.sources[2].emit('message');
    env.flush();
    assert.equal(env.invalidations[0][2], 'seller-b');
  } finally { env.unmount(); }
});

test('unmount cancels timers and closes both streams; no seller opens nothing', () => {
  const env = setup();
  env.render(null);
  assert.equal(env.sources.length, 0);
  env.render('seller-a');
  env.sources[0].emit('open');
  env.unmount();
  env.sources[1].emit('ready');
  env.flush();
  assert.ok(env.sources.every(s => s.closed));
  assert.equal(env.invalidations.length, 0);
});
