const { test } = require('node:test');
const assert = require('node:assert/strict');
const axios = require('axios');
const loadTypescript = require('./load-typescript.cjs');

function setup(statuses, headers = {}) {
  const delays = [];
  let calls = 0;
  const { installReadRateLimitRetry } = loadTypescript('lib/rateLimitRetry.ts', {}, {
    setTimeout: (fn, ms) => { delays.push(ms); queueMicrotask(fn); return 1; },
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
  assert.deepEqual(env.delays, [3000]);
  assert.equal(env.calls(), 2);
});

test('repeated throttling stops after two retries with exponential fallback', async () => {
  const env = setup([429]);
  await assert.rejects(env.instance.get('/api/conversations/counts'), e => e.response.status === 429);
  assert.equal(env.calls(), 3);
  assert.deepEqual(env.delays, [1000, 2000]);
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
