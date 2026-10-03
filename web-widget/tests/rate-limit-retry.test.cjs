const { test } = require('node:test');
const assert = require('node:assert/strict');
const axios = require('axios');
const loadTypescript = require('./load-typescript.cjs');

function setup(statuses, headers = {}) {
  const delays = [];
  let calls = 0;
  let now = 10_000;
  const { installReadRateLimitRetry } = loadTypescript('lib/rateLimitRetry.ts', {}, {
    Date: class extends Date { static now() { return now; } },
    Math: Object.assign(Object.create(Math), { random: () => 0.5 }),
    URL,
    setTimeout: (fn, ms) => { delays.push(ms); queueMicrotask(() => { now += ms; fn(); }); return 1; },
    clearTimeout: () => {},
  });
  const instance = axios.create({ adapter: async config => {
    const status = statuses[Math.min(calls++, statuses.length - 1)];
    const response = { status, headers, data: { content: [{ id: 'product-1' }] }, config, statusText: '' };
    if (status >= 400) throw new axios.AxiosError('HTTP error', 'ERR_BAD_RESPONSE', config, {}, response);
    return response;
  } });
  installReadRateLimitRetry(instance);
  return { instance, delays, calls: () => calls };
}

test('Retry-After accepts seconds and HTTP dates, never shortening long limits', () => {
  const { rateLimitDelay } = loadTypescript('lib/rateLimitRetry.ts');
  assert.equal(rateLimitDelay('4', 0), 4000);
  const now = Date.parse('2026-09-20T12:00:00Z');
  assert.equal(rateLimitDelay('Sun, 20 Sep 2026 12:00:05 GMT', 0, now), 5000);
  assert.equal(rateLimitDelay('invalid', 1), 2000);
  assert.equal(rateLimitDelay(undefined, 0), 1000);
  assert.equal(rateLimitDelay('0', 1), 2000);
  assert.equal(rateLimitDelay('3600', 0), null);
});

test('throttled product GET recovers and returns its actual data', async () => {
  const env = setup([429, 200], { 'retry-after': '3' });
  const response = await env.instance.get('/api/products');
  assert.equal(response.data.content[0].id, 'product-1');
  assert.equal(env.delays.length, 1);
  assert.ok(env.delays[0] >= 2990 && env.delays[0] <= 3250);
  assert.equal(env.calls(), 2);
});

test('repeated throttling stops after two retries with exponential fallback', async () => {
  const env = setup([429]);
  await assert.rejects(env.instance.get('/api/conversations/counts'), e => e.response.status === 429);
  assert.equal(env.calls(), 3);
  assert.equal(env.delays.length, 2);
  assert.ok(env.delays[0] >= 990 && env.delays[0] <= 1250);
  assert.ok(env.delays[1] >= 1990 && env.delays[1] <= 2250);
});

test('mutations and non-429 failures are never replayed by this interceptor', async () => {
  for (const method of ['post', 'put', 'patch', 'delete']) {
    const env = setup([429]);
    await assert.rejects(env.instance.request({ url: '/api/products', method }));
    assert.equal(env.calls(), 1);
    assert.equal(env.delays.length, 0);
  }
  for (const status of [400, 401, 403, 404, 500]) {
    const env = setup([status]);
    await assert.rejects(env.instance.get('/api/products'));
    assert.equal(env.calls(), 1);
  }
});

test('cancelling a read during backoff cancels its timer and prevents replay', async () => {
  const controller = new AbortController();
  let calls = 0;
  let cancelledTimer = false;
  const { installReadRateLimitRetry } = loadTypescript('lib/rateLimitRetry.ts', {}, {
    setTimeout: () => { queueMicrotask(() => controller.abort()); return 7; },
    clearTimeout: id => { cancelledTimer = id === 7; },
  });
  const instance = axios.create({ adapter: async config => {
    calls++;
    throw new axios.AxiosError('throttled', 'ERR_BAD_RESPONSE', config, {}, { status: 429, headers: {} });
  } });
  installReadRateLimitRetry(instance);
  await assert.rejects(instance.get('/api/products', { signal: controller.signal }), axios.isCancel);
  assert.equal(calls, 1);
  assert.equal(cancelledTimer, true);
});

test('ordinary and long-running clients share cooldown; another origin or session stays independent', async () => {
  let now = 10_000;
  const timers = [];
  const { installReadRateLimitRetry } = loadTypescript('lib/rateLimitRetry.ts', {}, {
    URL,
    Date: class extends Date { static now() { return now; } },
    Math: Object.assign(Object.create(Math), { random: () => 0.5 }),
    setTimeout: (fn, delay) => { timers.push({ fn, delay }); return timers.length; },
    clearTimeout() {},
  });
  const requests = [];
  const makeClient = (origin, failFirst = false) => {
    let calls = 0;
    const instance = axios.create({ baseURL: origin, adapter: async config => {
      requests.push({ origin, session: config.session, now });
      const response = { status: failFirst && calls++ === 0 ? 429 : 200, headers: { 'retry-after': '5' }, data: {}, config };
      if (response.status === 429) throw new axios.AxiosError('Throttled', 'ERR_BAD_RESPONSE', config, {}, response);
      return response;
    } });
    installReadRateLimitRetry(instance, { getSessionKey: config => String(config.session) });
    return instance;
  };
  const ordinary = makeClient('https://gateway.test', true);
  const longRunning = makeClient('https://gateway.test');
  const otherOrigin = makeClient('https://ai.test');
  const first = ordinary.get('/api/products', { session: 1 });
  await new Promise(resolve => setImmediate(resolve));
  const second = longRunning.get('/api/auth/profile', { session: 1 });
  await new Promise(resolve => setImmediate(resolve));
  assert.equal(requests.length, 1);
  assert.equal(timers.length, 2);
  assert.ok(timers.every(timer => timer.delay >= 5_000 && timer.delay <= 5_250));
  await otherOrigin.get('/api/v1/settings/whatsapp-status', { session: 1 });
  await longRunning.get('/api/products', { session: 2 });
  assert.equal(requests.length, 3);
  now += Math.max(...timers.map(timer => timer.delay));
  timers.forEach(timer => timer.fn());
  await Promise.all([first, second]);
  assert.equal(requests.length, 5);
  assert.ok(requests.slice(3).every(request => request.now >= 15_000));
});

test('changing session during cooldown cancels the old GET immediately without replay', async () => {
  let active = 1;
  let calls = 0;
  const sessionListeners = new Set();
  const { installReadRateLimitRetry } = loadTypescript('lib/rateLimitRetry.ts', {}, { URL });
  const instance = axios.create({ adapter: async config => {
    calls++;
    throw new axios.AxiosError('Throttled', 'ERR_BAD_RESPONSE', config, {}, { status: 429, headers: { 'retry-after': '5' } });
  } });
  installReadRateLimitRetry(instance, {
    getSessionKey: config => String(config.session),
    isCurrentRequest: config => config.session === active,
    subscribeSessionChange: listener => { sessionListeners.add(listener); return () => sessionListeners.delete(listener); },
  });
  const request = instance.get('/api/products', { session: 1 });
  await new Promise(resolve => setImmediate(resolve));
  active = 2;
  sessionListeners.forEach(listener => listener());
  await assert.rejects(request, axios.isCancel);
  assert.equal(calls, 1);
  assert.equal(sessionListeners.size, 0);
});
