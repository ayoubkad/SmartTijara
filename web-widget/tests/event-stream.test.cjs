const { test } = require('node:test');
const assert = require('node:assert/strict');
const loadTypescript = require('./load-typescript.cjs');

function setup() {
  const sources = [];
  const timers = new Map();
  let id = 0;
  class EventSource {
    constructor(url) {
      this.url = url;
      this.events = {};
      this.closed = false;
      this.readyState = 0;
      sources.push(this);
    }
    addEventListener(name, handler) { this.events[name] = handler; }
    close() { this.closed = true; }
  }
  const { subscribeToEventStream, _resetSharedStreamsForTesting } = loadTypescript('lib/eventStream.ts', {}, {
    EventSource,
    setTimeout: (fn, delay) => { timers.set(++id, { fn, delay }); return id; },
    clearTimeout: timerId => timers.delete(timerId),
  });
  if (_resetSharedStreamsForTesting) {
    _resetSharedStreamsForTesting();
  }
  return {
    sources, timers, subscribeToEventStream,
    retry: () => {
      const pending = [...timers.values()];
      timers.clear();
      pending.forEach(t => t.fn());
    },
  };
}

test('singleton ref-counting: two consumers share one EventSource, unmount maintains or closes source', () => {
  const env = setup();
  const url = '/api/conversations/stream';

  // 1. Mount two consumers using the same URL
  let c1Open = false;
  let c2Open = false;
  const stop1 = env.subscribeToEventStream(url, {
    events: {},
    onOpen: () => { c1Open = true; },
  });
  const stop2 = env.subscribeToEventStream(url, {
    events: {},
    onOpen: () => { c2Open = true; },
  });

  // 2. Assert only ONE EventSource is created
  assert.equal(env.sources.length, 1);
  const source = env.sources[0];
  assert.equal(source.closed, false);

  source.onopen();
  assert.ok(c1Open);
  assert.ok(c2Open);

  // 3. Unmount one consumer
  stop1();

  // 4. Assert the EventSource remains open
  assert.equal(source.closed, false);
  assert.equal(env.sources.length, 1);

  // 5. Unmount the last consumer
  stop2();

  // 6. Assert the EventSource closes after grace period
  assert.equal(source.closed, false); // still in grace period
  env.retry(); // flush grace timer
  assert.equal(source.closed, true);
});

test('React StrictMode grace period: remount within grace period reuses the active source', () => {
  const env = setup();
  const url = '/api/conversations/stream';

  // Mount 1
  const stop1 = env.subscribeToEventStream(url, { events: {} });
  assert.equal(env.sources.length, 1);
  const source = env.sources[0];

  // StrictMode unmount (refCount -> 0, grace timer started)
  stop1();
  assert.equal(source.closed, false);
  assert.equal(env.timers.size, 1); // grace timer

  // StrictMode immediate remount (refCount -> 1, grace timer cancelled)
  const stop2 = env.subscribeToEventStream(url, { events: {} });
  assert.equal(env.sources.length, 1);
  assert.equal(source.closed, false);
  assert.equal(env.timers.size, 0); // cancelled

  stop2();
  env.retry();
  assert.equal(source.closed, true);
});

test('terminal stream errors reconnect with 1s->30s capped exponential backoff and no concurrent timers', () => {
  const env = setup();
  const stop = env.subscribeToEventStream('/api/conversations/stream', { events: {} });
  try {
    // Expected base delays: 1s, 2s, 4s, 8s, 16s, 30s, 30s, 30s
    for (let i = 0; i < 8; i++) {
      const source = env.sources.at(-1);
      source.onerror();
      source.onerror(); // duplicate queued native errors must not add a timer
      assert.ok(source.closed);

      // 8. Assert only one reconnect timer exists
      assert.equal(env.timers.size, 1);

      const delay = [...env.timers.values()][0].delay;
      const expectedBase = Math.min(1000 * (2 ** i), 30000);

      // 9. Assert reconnect delay increases and is capped at 30s + small jitter (<500ms)
      assert.ok(delay >= expectedBase && delay < expectedBase + 500);

      env.retry();
      assert.equal(env.sources.filter(s => !s.closed).length, 1);
    }

    // 10. Assert successful open resets backoff
    env.sources.at(-1).onopen();
    env.sources.at(-1).onerror();
    const resetDelay = [...env.timers.values()][0].delay;
    assert.ok(resetDelay >= 1000 && resetDelay < 1500, `Expected reset delay ~1s, got ${resetDelay}`);
  } finally {
    stop();
    env.retry();
  }
});

test('unsubscription cancels pending reconnection and ignores late events', () => {
  const env = setup();
  let messages = 0;
  const stop = env.subscribeToEventStream('/api/conversations/stream', {
    events: { message: () => messages++ },
  });
  const source = env.sources[0];
  source.events.message?.({ data: '{}' });
  source.onerror(); // schedules reconnect
  stop(); // cancels reconnect

  source.events.message?.({ data: '{}' });
  source.onopen?.();
  source.onerror?.();
  env.retry(); // flush any grace timers
  assert.equal(env.timers.size, 0);
  assert.equal(env.sources.length, 1);
  assert.equal(messages, 1);
});

test('manual reconnect preserves the last Redis stream ID in the existing endpoint', () => {
  const env=setup();
  const stop=env.subscribeToEventStream('/api/conversations/stream?existing=value',{events:{message:()=>{}}});
  env.sources[0].events.message({data:'{}',lastEventId:'1790939963901-0'});
  env.sources[0].onerror();env.retry();
  assert.equal(env.sources[1].url,'/api/conversations/stream?existing=value&lastEventId=1790939963901-0');
  stop();env.retry();
});
