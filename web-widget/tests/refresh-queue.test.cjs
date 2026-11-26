const { test } = require('node:test');
const assert = require('node:assert/strict');
const { QueryClient, QueryObserver } = require('@tanstack/react-query');
const loadTypescript = require('./load-typescript.cjs');

function deferred() {
  let resolve, reject;
  const promise = new Promise((yes, no) => { resolve = yes; reject = no; });
  return { promise, resolve, reject };
}
const drain = async () => { for (let i = 0; i < 8; i++) await Promise.resolve(); };

function setup(refresh) {
  const timers = new Map();
  let nextId = 0;
  const module = loadTypescript('lib/refreshQueue.ts', {}, {
    setTimeout: (callback, delay) => { timers.set(++nextId, { callback, delay }); return nextId; },
    clearTimeout: id => timers.delete(id),
  });
  return {
    queue: module.createRefreshQueue(refresh), timers,
    flush: async () => {
      const pending = [...timers.values()];
      timers.clear();
      pending.forEach(timer => timer.callback());
      await drain();
    },
  };
}

test('100ms burst coalesces; arrivals during a request produce exactly one trailing read', async () => {
  const reads = [];
  const env = setup(() => { const next = deferred(); reads.push(next); return next.promise; });
  const initial = Array.from({ length: 30 }, () => env.queue.request());
  assert.equal(env.timers.size, 1);
  assert.equal([...env.timers.values()][0].delay, 100);
  await env.flush();
  assert.equal(reads.length, 1);
  const trailing = Array.from({ length: 30 }, () => env.queue.request());
  assert.equal(env.timers.size, 0, 'a running request prevents concurrent reads');
  reads[0].resolve();
  await Promise.all(initial);
  await env.flush();
  assert.equal(reads.length, 2);
  reads[1].resolve();
  await Promise.all(trailing);
  assert.equal(env.timers.size, 0);
  env.queue.dispose();
});

test('dispose settles pending callers and prevents a trailing read after an active request', async () => {
  const current = deferred();
  let reads = 0;
  const env = setup(() => { reads++; return current.promise; });
  const initial = env.queue.request();
  await env.flush();
  const pending = env.queue.request();
  env.queue.dispose();
  await pending;
  current.resolve();
  await initial;
  await env.flush();
  assert.equal(reads, 1);
  assert.equal(env.timers.size, 0);
  await env.queue.request();
});

test('failed reads reject their callers and leave the queue usable', async () => {
  const current = deferred();
  let reads = 0;
  const env = setup(() => ++reads === 1 ? current.promise : Promise.resolve());
  const result = env.queue.request();
  const rejected = assert.rejects(result, /offline/);
  await env.flush();
  current.reject(new Error('offline'));
  await rejected;
  const next = env.queue.request();
  await env.flush();
  await next;
  assert.equal(reads, 2);
  env.queue.dispose();
});

test('an event during an active TanStack fetch is followed by an authoritative fetch without cancellation', async () => {
  const { refreshQueriesAfterCurrentFetch } = loadTypescript('lib/refreshQueue.ts');
  const client = new QueryClient({ defaultOptions: { queries: { retry: false, gcTime: Infinity } } });
  const requests = [];
  const observer = new QueryObserver(client, {
    queryKey: ['settings', 'whatsapp-status', 'seller-a', 1],
    queryFn: ({ signal }) => {
      const next = deferred();
      requests.push({ ...next, signal });
      return next.promise;
    },
  });
  const stop = observer.subscribe(() => {});
  try {
    assert.equal(requests.length, 1);
    const reconciled = refreshQueriesAfterCurrentFetch(client, ['settings', 'whatsapp-status', 'seller-a', 1]);
    requests[0].resolve({ revision: 1 });
    await drain();
    assert.equal(requests.length, 2);
    assert.equal(requests[0].signal.aborted, false);
    requests[1].resolve({ revision: 2 });
    await reconciled;
    assert.equal(client.getQueryData(['settings', 'whatsapp-status', 'seller-a', 1]).revision, 2);
  } finally {
    stop(); client.clear();
  }
});
