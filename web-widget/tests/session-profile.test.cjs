const { test } = require('node:test');
const assert = require('node:assert/strict');
const axios = require('axios');
const load = require('./load-typescript.cjs');

function deferred() {
  let resolve, reject;
  const promise = new Promise((yes, no) => { resolve = yes; reject = no; });
  return { promise, resolve, reject };
}
const tick = () => new Promise(resolve => setImmediate(resolve));

function setup(adapter = async config => ({ data: {}, status: 200, config, headers: {} })) {
  const storage = new Map([['token', 'token-A'], ['sellerId', 'seller-A']]);
  const statusStorage = new Map();
  const window = new EventTarget();
  window.location = { href: '', replace: url => { window.location.href = url; }, assign: url => { window.location.href = url; } };
  const globals = {
    window, document: { cookie: 'XSRF-TOKEN=fixture' }, Event, CustomEvent, AbortController, URL, URLSearchParams,
    localStorage: { getItem: key => storage.get(key) ?? null, setItem: (key, value) => storage.set(key, value), removeItem: key => storage.delete(key) },
    sessionStorage: { getItem: key => statusStorage.get(key) ?? null, setItem: (key, value) => statusStorage.set(key, value), removeItem: key => statusStorage.delete(key) },
  };
  const api = load('lib/api.ts', {
    axios: { __esModule: true, default: { ...axios, create: config => axios.create({ ...config, adapter }) } },
    './rateLimitRetry': { installReadRateLimitRetry() {} },
  }, globals);
  api.authStorage.setSession('token-A', 'seller-A');
  api.setupAxiosInterceptors();
  return { api, globals, storage, statusStorage, window };
}

test('identity changes and logout advance generation without persisting raw JWT; name updates preserve it', () => {
  const { api, window, storage } = setup();
  assert.equal(storage.has('token'), false);
  const initial = api.authStorage.getSessionSnapshot();
  api.authStorage.setSession('token-A', 'seller-A', 'New name');
  assert.equal(api.authStorage.getGeneration(), initial.generation);
  assert.equal(api.authStorage.isCurrentSession(initial), true);
  api.authStorage.setSession('token-B', 'seller-B');
  assert.equal(storage.has('token'), false);
  assert.equal(api.authStorage.getGeneration(), initial.generation + 1);
  assert.equal(api.authStorage.isCurrentSession(initial), false);
  storage.set('smarttijara_session', 's1_rotated_other_tab');
  window.dispatchEvent(Object.assign(new Event('storage'), { key: 'smarttijara_session' }));
  assert.equal(api.authStorage.getGeneration(), initial.generation + 2);
  api.authStorage.clearSession();
  assert.equal(api.authStorage.getGeneration(), initial.generation + 3);
});

test('late 401 and onboarding 403 cannot redirect or clear a newer login', async () => {
  for (const status of [401, 403]) {
    const response = deferred();
    const env = setup(async config => {
      await response.promise;
      throw new axios.AxiosError('Denied', 'ERR_BAD_RESPONSE', config, {}, {
        status, config, headers: {}, data: { error: 'PHONE_COMPLETION_REQUIRED', redirect: '/auth/phone' },
      });
    });
    const request = env.api.default.get('/api/conversations/counts');
    await tick();
    env.api.authStorage.setSession('token-B', 'seller-B');
    response.resolve();
    await assert.rejects(request);
    assert.equal(env.api.authStorage.getSellerId(), 'seller-B');
    assert.equal(env.window.location.href, '');
  }
});

test('current session 401 expires that session; invalid login credentials do not', async () => {
  const env = setup(async config => { throw new axios.AxiosError('Denied', 'ERR_BAD_RESPONSE', config, {}, { status: 401, config, headers: {}, data: {} }); });
  await assert.rejects(env.api.default.post('/api/auth/login', {}));
  assert.equal(env.api.authStorage.getSellerId(), 'seller-A');
  await assert.rejects(env.api.default.get('/api/auth/profile'));
  assert.equal(env.api.authStorage.getSellerId(), null);
  assert.equal(env.window.location.href, '/auth/login');
});

test('a delayed cookie bootstrap cannot replace a newly authenticated identity', async () => {
  const pending = deferred();
  const env = setup(async config => { await pending.promise; return { config, status: 200, headers: {}, data: { token: 'cookie-A', sellerId: 'seller-A', name: 'A' } }; });
  const request = env.api.restoreAuthenticatedSession();
  await tick();
  env.api.authStorage.setSession('token-B', 'seller-B');
  pending.resolve();
  await assert.rejects(request, axios.isCancel);
  assert.equal(env.api.authStorage.getSellerId(), 'seller-B');
});

function profileSetup() {
  const env = setup();
  const requests = [], events = [];
  let now = 10_000;
  const profile = load('lib/sellerProfile.ts', {
    '@/lib/api': { ...env.api, __esModule: true, default: { get: (_url, config) => {
      const request = { ...deferred(), config };
      requests.push(request);
      return request.promise;
    } } },
  }, { ...env.globals, Date: { now: () => now } });
  env.window.addEventListener(profile.PROFILE_REFRESH_EVENT, event => events.push(event.detail));
  return { ...env, profile, requests, events, advance: ms => { now += ms; } };
}
const sellerProfile = (status = 'READY', name = 'Merchant A') => ({ id: 'seller-A', name, whatsappStatus: status, plan: 'FREE' });

test('profile reads share in-flight and one-second cache, with result-bearing notifications', async () => {
  const env = profileSetup();
  const first = env.profile.fetchSellerProfile(false);
  const second = env.profile.fetchSellerProfile(true);
  assert.equal(env.requests.length, 1);
  env.requests[0].resolve({ data: sellerProfile() });
  assert.equal((await first).name, 'Merchant A');
  await second;
  assert.equal(env.events.length, 1);
  assert.equal(env.events[0].profile.id, 'seller-A');
  assert.equal(env.events[0].generation, env.api.authStorage.getGeneration());
  await env.profile.fetchSellerProfile();
  assert.equal(env.requests.length, 1);
  env.advance(1001);
  const later = env.profile.fetchSellerProfile();
  assert.equal(env.requests.length, 2);
  env.requests[1].resolve({ data: sellerProfile() });
  await later;
});

test('state changes during a profile fetch consolidate into one authoritative trailing fetch', async () => {
  const env = profileSetup();
  const read = env.profile.fetchSellerProfile();
  for (let i = 0; i < 10; i++) env.profile.invalidateSellerProfileCache();
  env.requests[0].resolve({ data: sellerProfile('READY') });
  await tick();
  assert.equal(env.requests.length, 2);
  assert.equal(env.events.length, 0);
  env.requests[1].resolve({ data: sellerProfile('DISCONNECTED_MANUAL') });
  assert.equal((await read).whatsappStatus, 'DISCONNECTED_MANUAL');
  assert.equal(env.requests.length, 2);
  assert.equal(env.events.length, 1);
});

test('late profile results cannot write into the new session, even if transport ignores abort', async () => {
  const env = profileSetup();
  const old = env.profile.fetchSellerProfile();
  env.api.authStorage.setSession('token-B', 'seller-B', 'Merchant B');
  assert.equal(env.requests[0].config.signal.aborted, true);
  env.requests[0].resolve({ data: sellerProfile('READY', 'Old merchant') });
  assert.equal(await old, null);
  assert.equal(env.api.authStorage.getSellerId(), 'seller-B');
  assert.equal(env.storage.get('seller_name'), 'Merchant B');
  assert.equal(env.profile.getCachedWhatsAppStatus(), null);
  assert.equal(env.events.length, 0);
});

test('cancelling one consumer preserves the shared profile fetch for the other', async () => {
  const env = profileSetup();
  const controller = new AbortController();
  const cancelled = env.profile.fetchSellerProfile(false, { signal: controller.signal });
  const retained = env.profile.fetchSellerProfile();
  controller.abort();
  await assert.rejects(cancelled, axios.isCancel);
  assert.equal(env.requests[0].config.signal.aborted, false);
  env.requests[0].resolve({ data: sellerProfile() });
  assert.equal((await retained).id, 'seller-A');
});
