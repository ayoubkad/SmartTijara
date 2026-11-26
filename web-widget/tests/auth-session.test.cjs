const { test } = require('node:test');
const assert = require('node:assert/strict');
const { AxiosHeaders } = require('axios');
const loadTypescript = require('./load-typescript.cjs');

function setup(session) {
  const storage = new Map([['token', 'previous-jwt'], ['sellerId', 'previous-seller']]);
  const resolveSession = typeof session === 'function'
    ? session
    : () => session ?? { token: 'current-jwt', sellerId: 'current-seller', name: 'Merchant', redirectTo: '/auth/phone' };
  const requests = [];
  const destinations = [];
  const instances = [];
  const create = () => {
    const instance = {
      requestInterceptor: null,
      responseInterceptor: null,
      interceptors: {
        request: { use: callback => { instance.requestInterceptor = callback; } },
        response: { use: (success, failure) => { instance.responseInterceptor = failure; } },
      },
      get: async (url, config) => {
        const headers = new AxiosHeaders(config.headers);
        await instance.requestInterceptor({ method: 'get', url, headers });
        requests.push({ url, headers });
        return { data: resolveSession() };
      },
    };
    instances.push(instance);
    return instance;
  };
  const api = loadTypescript('lib/api.ts', {
    axios: { __esModule: true, default: { create, isAxiosError: () => false } },
    './rateLimitRetry': { installReadRateLimitRetry() {} },
  }, {
    window: { location: { assign: destination => destinations.push(destination), replace: destination => destinations.push(destination) } },
    document: { cookie: '' },
    URLSearchParams,
    localStorage: {
      getItem: key => storage.get(key) ?? null,
      setItem: (key, value) => storage.set(key, value),
      removeItem: key => storage.delete(key),
    },
  });
  return { api, instances, storage, requests, destinations };
}

test('Google start clears stale browser identity and performs full backend navigation', () => {
  const state = setup();
  state.api.startGoogleAuthentication();
  assert.equal(state.storage.has('token'), false);
  assert.equal(state.storage.has('sellerId'), false);
  assert.equal(state.destinations.length, 1);
  assert.ok(state.destinations[0].endsWith('/oauth2/authorization/google'));
  assert.equal(state.requests.length, 0);
});

test('cookie session restoration suppresses previous bearer, purges localStorage token and stores current SmartTijara identity', async () => {
  const state = setup();
  const session = await state.api.restoreAuthenticatedSession();
  assert.equal(state.requests[0].url, '/api/auth/session');
  assert.equal(state.requests[0].headers.get('Authorization'), false);
  assert.equal(state.storage.has('token'), false);
  assert.equal(state.api.authStorage.getToken(), null);
  assert.equal(state.storage.get('sellerId'), 'current-seller');
  assert.equal(state.storage.get('seller_name'), 'Merchant');
  assert.equal(session.redirectTo, '/auth/phone');
});

test('cookie session restoration tracks the opaque marker and ignores a raw response jwt', async () => {
  const bodies = [
    { token: 'jwt-one.a.b', sessionMarker: 'marker-stable', sellerId: 'seller-1', name: 'Merchant', redirectTo: '/dashboard' },
    { token: 'jwt-two.c.d', sessionMarker: 'marker-stable', sellerId: 'seller-1', name: 'Merchant', redirectTo: '/dashboard' },
    { sessionMarker: 'marker-rotated', sellerId: 'seller-1', name: 'Merchant', redirectTo: '/dashboard' },
  ];
  let index = 0;
  const state = setup(() => bodies[index++]);
  await state.api.restoreAuthenticatedSession();
  const stable = state.storage.get('smarttijara_session');
  await state.api.restoreAuthenticatedSession();
  assert.equal(state.storage.get('smarttijara_session'), stable);
  await state.api.restoreAuthenticatedSession();
  assert.notEqual(state.storage.get('smarttijara_session'), stable);
  assert.equal(state.storage.has('token'), false);
  assert.equal(String(state.storage.get('smarttijara_session')).includes('jwt-'), false);
  assert.equal(state.storage.get('sellerId'), 'seller-1');
});

test('business request relies on HttpOnly cookie credentials without exposing a localStorage bearer header', async () => {
  const state = setup();
  const headers = new AxiosHeaders();
  await state.instances[0].requestInterceptor({ method: 'get', headers });
  assert.equal(headers.get('Authorization'), undefined);
});

test('phone completion API gate sends browser to phone step instead of WhatsApp', async () => {
  const state = setup();
  state.api.setupAxiosInterceptors();
  const error = { response: { status: 403, data: { error: 'PHONE_COMPLETION_REQUIRED', redirect: '/auth/phone' } } };
  await assert.rejects(state.instances[0].responseInterceptor(error));
  assert.deepEqual(state.destinations, ['/auth/phone']);
});

test('existing onboarding gate preserves reason banner and rejects arbitrary redirect destinations', async () => {
  const state = setup();
  state.api.setupAxiosInterceptors();
  const error = { response: { status: 403, data: { error: 'ONBOARDING_REQUIRED', redirect: 'https://example.test/' } } };
  await assert.rejects(state.instances[0].responseInterceptor(error));
  assert.deepEqual(state.destinations, ['/auth/onboarding?reason=onboarding_required']);
});
