const { test } = require('node:test');
const assert = require('node:assert/strict');
const { AxiosHeaders } = require('axios');
const loadTypescript = require('./load-typescript.cjs');

function setup() {
  const storage = new Map([['token', 'previous-jwt'], ['sellerId', 'previous-seller']]);
  const tabStorage = new Map([['token', 'previous-tab-jwt'], ['seller_whatsapp_status', 'READY']]);
  const reads = [];
  const requests = [];
  const destinations = [];
  const instances = [];
  const document = { cookie: '' };
  let warmups = 0;
  let closedStreams = 0;
  let reloads = 0;
  const listeners = new Map();
  const create = defaults => {
    const instance = {
      defaults,
      requestInterceptor: null,
      responseInterceptor: null,
      interceptors: {
        request: { use: callback => { instance.requestInterceptor = callback; } },
        response: { use: (success, failure) => { instance.responseInterceptor = failure; } },
      },
      get: async (url, config = {}) => {
        const headers = new AxiosHeaders(config.headers);
        await instance.requestInterceptor({ method: 'get', url, headers });
        requests.push({ url, headers });
        return { data: { sellerId: 'current-seller', name: 'Merchant', redirectTo: '/auth/phone' } };
      },
    };
    instances.push(instance);
    return instance;
  };
  const api = loadTypescript('lib/api.ts', {
    axios: { __esModule: true, default: {
      create,
      isAxiosError: () => false,
      get: async (url, config) => {
        warmups++;
        requests.push({ url, config });
        await Promise.resolve();
        document.cookie = 'XSRF-TOKEN=fresh%2Dcsrf';
      },
    } },
    './rateLimitRetry': { installReadRateLimitRetry() {} },
    './eventStream': { closeEventStreams: () => closedStreams++ },
  }, {
    window: {
      addEventListener: (name, callback) => listeners.set(name, callback),
      location: { assign: destination => destinations.push(destination), replace: destination => destinations.push(destination), reload: () => reloads++ },
    },
    document,
    URL,
    URLSearchParams,
    localStorage: {
      getItem: key => { reads.push(key); return storage.get(key) ?? null; },
      setItem: (key, value) => storage.set(key, value),
      removeItem: key => storage.delete(key),
    },
    sessionStorage: {
      getItem: key => { reads.push(key); return tabStorage.get(key) ?? null; },
      setItem: (key, value) => tabStorage.set(key, value),
      removeItem: key => tabStorage.delete(key),
    },
  });
  return { api, instances, storage, tabStorage, reads, requests, destinations, document, warmups: () => warmups, closedStreams: () => closedStreams, reloads: () => reloads, listeners };
}

test('migration deletes legacy JWTs from both browser stores without reading them', () => {
  const state = setup();
  assert.equal(state.storage.has('token'), false);
  assert.equal(state.tabStorage.has('token'), false);
  assert.equal(state.storage.get('sellerId'), 'previous-seller');
  assert.deepEqual(state.reads, []);
  assert.equal('getToken' in state.api.authStorage, false);
});

test('Google start clears stale browser identity and performs full backend navigation', () => {
  const state = setup();
  state.api.startGoogleAuthentication();
  assert.equal(state.storage.has('token'), false);
  assert.equal(state.storage.has('sellerId'), false);
  assert.equal(state.destinations.length, 1);
  assert.ok(state.destinations[0].endsWith('/oauth2/authorization/google'));
  assert.equal(state.requests.length, 0);
});

test('cookie session restoration needs no JSON token and stores only current metadata', async () => {
  const state = setup();
  const session = await state.api.restoreAuthenticatedSession();
  assert.equal(state.requests[0].url, '/api/auth/session');
  assert.equal(state.requests[0].headers.get('Authorization'), undefined);
  assert.equal(state.storage.has('token'), false);
  assert.equal(state.storage.get('sellerId'), 'current-seller');
  assert.equal(state.storage.get('seller_name'), 'Merchant');
  assert.equal(session.redirectTo, '/auth/phone');
});

test('both cookie clients leave browser bearer headers absent and keep credentials enabled', async () => {
  const state = setup();
  // A still-open older tab writing a JWT must never affect new requests.
  state.storage.set('token', 'stale-jwt');
  for (const instance of state.instances) {
    const headers = new AxiosHeaders();
    await instance.requestInterceptor({ method: 'get', headers });
    assert.equal(headers.get('Authorization'), undefined);
    assert.equal(instance.defaults.withCredentials, true);
    assert.equal(instance.defaults.xsrfCookieName, 'XSRF-TOKEN');
    assert.equal(instance.defaults.xsrfHeaderName, 'X-XSRF-TOKEN');
  }
  assert.equal(state.reads.includes('token'), false);
});

test('unsafe cookie requests share CSRF warmup and send the decoded CSRF header', async () => {
  const state = setup();
  const requests = ['post', 'patch'].map((method, index) => ({ method, headers: new AxiosHeaders(), index }));
  await Promise.all(requests.map(request => state.instances[request.index].requestInterceptor(request)));
  assert.equal(state.warmups(), 1);
  assert.equal(state.requests[0].url, '/health');
  assert.equal(state.requests[0].config.withCredentials, true);
  for (const request of requests) {
    assert.equal(request.headers.get('X-XSRF-TOKEN'), 'fresh-csrf');
    assert.equal(request.headers.get('Authorization'), undefined);
  }
});

test('conversation stream URL contains no credential even if old storage contains a JWT', () => {
  const state = setup();
  state.storage.set('token', 'stale-jwt');
  const url = new URL(state.api.conversationStreamUrl());
  assert.equal(url.pathname, '/api/conversations/stream');
  assert.equal(url.search, '');
  assert.equal(url.hash, '');
  assert.equal(state.reads.includes('token'), false);
});

test('logout cleanup clears metadata, status and any legacy JWTs', () => {
  const state = setup();
  state.storage.set('token', 'stale-jwt');
  state.tabStorage.set('token', 'stale-tab-jwt');
  state.api.authStorage.setSession('seller', 'Merchant');
  state.api.authStorage.clearSession();
  assert.equal(state.storage.size, 0);
  assert.equal(state.tabStorage.size, 0);
  assert.equal(state.closedStreams(), 2);
});

test('account identity changes close previous streams; other tabs reload cookie-authoritative context', () => {
  const state = setup();
  state.api.authStorage.setSession('seller-b', 'Merchant B');
  assert.equal(state.closedStreams(), 1);
  state.api.authStorage.setSession('seller-b', 'Merchant B');
  assert.equal(state.closedStreams(), 1);
  state.listeners.get('storage')({ key: 'sellerId', newValue: 'seller-c' });
  assert.equal(state.closedStreams(), 2);
  assert.equal(state.reloads(), 1);
  state.listeners.get('storage')({ key: 'sidebarCollapsed' });
  assert.equal(state.reloads(), 1);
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
