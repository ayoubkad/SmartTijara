const { test } = require('node:test');
const assert = require('node:assert/strict');
const axios = require('axios');
const React = require('react');
const { act, create } = require('react-test-renderer');
const loadTypescript = require('./load-typescript.cjs');

test('dashboard AI reads and SSE ignore stale host configuration and preserve the seller session and disconnected metrics', async () => {
  const origin = 'https://dashboard.example.test';
  const merchantId = 'seller /A';
  const storage = new Map([['token', 'synthetic-dashboard-session'], ['sellerId', merchantId]]);
  const requests = [], streams = [], queries = new Map();
  const globals = {
    window: { location: { origin }, addEventListener() {}, removeEventListener() {} },
    document: { cookie: '' },
    localStorage: { getItem: key => storage.get(key) ?? null },
    URL, URLSearchParams,
    EventSource: class {
      constructor(url, options) { this.url = url; this.withCredentials = options?.withCredentials ?? false; streams.push(this); }
      addEventListener() {}
      close() { this.closed = true; }
    },
  };
  const data = {
    agent_online: false, whatsapp_connected: false, connectivity_state: 'DISCONNECTED_MANUAL',
    last_message_at: null,
    metrics: { confirmed_orders_count: 2, converted_customers_count: 1,
      whatsapp_conversations_count: 5, confirmed_revenue: 120 },
  };
  const api = loadTypescript('lib/api.ts', {
    axios: { __esModule: true, default: { ...axios, create: config => axios.create({
      ...config, adapter: async request => {
        requests.push(request);
        return { status: 200, statusText: 'OK', headers: {}, config: request, data };
      },
    }) } },
    './rateLimitRetry': { installReadRateLimitRetry() {} },
  }, globals);
  const eventStream = loadTypescript('lib/eventStream.ts', {}, globals);
  const refreshQueue = loadTypescript('lib/refreshQueue.ts', {}, globals);
  const common = {
    '@/lib/api': api,
    '@/lib/aiApi': loadTypescript('lib/aiApi.ts', {}, {
      process: { env: { NEXT_PUBLIC_AI_API_URL: 'http://localhost:8001' } },
    }),
    '@/lib/eventStream': eventStream,
    '@/lib/refreshQueue': refreshQueue,
    '@/hooks/useAuthSession': { useAuthSession: () => api.authStorage.getSessionSnapshot() },
    '@tanstack/react-query': {
      useQuery: options => { queries.set(options.queryKey[1], options); return {}; },
      useQueryClient: () => ({}),
    },
    '@/lib/sellerProfile': {
      fetchSellerProfile: async () => ({ whatsappStatus: 'DISCONNECTED_MANUAL', lastConnectedAt: null }),
      invalidateSellerProfileCache() {},
    },
    '@/lib/whatsappConnectivity': loadTypescript('lib/whatsappConnectivity.ts'),
  };
  const { useDashboardOverview } = loadTypescript('hooks/useDashboardOverview.ts', common, globals);
  const { useWhatsAppStatus } = loadTypescript('hooks/useWhatsAppStatus.ts', common, globals);
  const { useWhatsAppEventStream } = loadTypescript('hooks/useWhatsAppEventStream.ts', common, globals);
  function Dashboard() { useDashboardOverview(); useWhatsAppStatus(); useWhatsAppEventStream(); return null; }
  let renderer;
  try {
    act(() => { renderer = create(React.createElement(Dashboard)); });
    const signal = new AbortController().signal;
    const overview = await queries.get('overview').queryFn({ signal });
    const status = await queries.get('whatsapp-status').queryFn({ signal });
    assert.equal(overview.connectivity_state, 'DISCONNECTED_MANUAL');
    assert.equal(overview.metrics.confirmed_orders_count, 2);
    assert.equal(overview.metrics.confirmed_revenue, 120);
    assert.equal(status.connectivityState, 'DISCONNECTED_MANUAL');
    assert.equal(status.whatsappConnected, false);
    assert.equal(status.whatsappQrcode, null);
    assert.equal(requests.length, 2);
    assert.deepEqual(requests.map(request => new URL(axios.getUri(request), origin).pathname), [
      '/ai-api/api/v1/dashboard/overview', '/ai-api/api/v1/settings/whatsapp-status',
    ]);
    for (const request of requests) {
      const url = new URL(axios.getUri(request), origin);
      assert.equal(url.origin, origin);
      assert.equal(url.searchParams.get('merchant_id'), merchantId);
      assert.equal(request.headers.get('Authorization'), undefined);
      assert.equal(request.withCredentials, true);
      assert.equal(request.signal, signal);
    }
    const whatsappStream = streams.find(stream => stream.url.includes('whatsapp-events'));
    assert.ok(whatsappStream);
    assert.equal(whatsappStream.withCredentials, true);
    const streamUrl = new URL(whatsappStream.url, origin);
    assert.equal(streamUrl.origin, origin);
    assert.equal(streamUrl.pathname, '/ai-api/api/v1/settings/whatsapp-events');
    assert.equal(streamUrl.searchParams.get('merchant_id'), merchantId);
  } finally {
    act(() => renderer?.unmount());
    assert.ok(streams.every(stream => stream.closed));
  }
});

function springApiForOrigin(origin, configuredOrigin) {
  const requests = [];
  const storage = new Map([['token', 'synthetic-spring-session'], ['sellerId', 'synthetic-seller']]);
  const globals = {
    process: { env: { NEXT_PUBLIC_API_URL: configuredOrigin } },
    window: origin ? { location: { origin }, addEventListener() {}, removeEventListener() {} } : undefined,
    document: { cookie: '' },
    localStorage: { getItem: key => storage.get(key) ?? null },
    URL, URLSearchParams,
  };
  const api = loadTypescript('lib/api.ts', {
    axios: { __esModule: true, default: { ...axios, create: config => axios.create({
      ...config, adapter: async request => {
        requests.push(request);
        return { status: 200, statusText: 'OK', headers: {}, config: request, data: {} };
      },
    }) } },
    './rateLimitRetry': { installReadRateLimitRetry() {} },
  }, globals);
  return { api, requests };
}

test('rotated dev tunnel routes Spring lists, counts, selected history and shared SSE to the current dashboard', async () => {
  const current = 'https://current-dashboard.trycloudflare.com';
  const stale = 'https://previous-dashboard.trycloudflare.com';
  const { api, requests } = springApiForOrigin(current, stale);
  const controller = new AbortController();
  for (const channel of ['WHATSAPP', 'INSTAGRAM']) {
    await api.listConversations('ALL', 1, 20, controller.signal, channel);
    await api.listConversationCounts(controller.signal, channel);
  }
  await api.getConversationDetail('synthetic-conversation', 'synthetic-cursor', 20, 123, controller.signal);
  assert.equal(requests.length, 5);
  for (const request of requests) {
    const url = new URL(axios.getUri(request), current);
    assert.equal(url.origin, current);
    assert.equal(request.headers.get('Authorization'), undefined);
    assert.equal(request.withCredentials, true);
    assert.equal(request.signal, controller.signal);
  }
  assert.deepEqual(requests.slice(0, 4).map(r => new URL(axios.getUri(r), current).searchParams.get('channel')),
    ['WHATSAPP', 'WHATSAPP', 'INSTAGRAM', 'INSTAGRAM']);
  const detail = new URL(axios.getUri(requests[4]), current);
  assert.equal(detail.pathname, '/api/conversations/synthetic-conversation');
  assert.equal(detail.searchParams.get('before'), 'synthetic-cursor');
  assert.equal(detail.searchParams.get('limit'), '20');
  assert.equal(detail.searchParams.get('_t'), '123');
  const stream = new URL(api.conversationStreamUrl());
  assert.equal(stream.origin, current);
  assert.equal(stream.pathname, '/api/conversations/stream');
  assert.equal(stream.searchParams.has('access_token'), false);
});

test('ordinary production, local development and SSR retain the explicitly configured Spring origin', async () => {
  for (const [page, configured] of [
    ['https://dashboard.example.test', 'https://api.example.test'],
    ['http://localhost:3000', 'http://localhost:8080'],
    [undefined, 'https://api.example.test'],
    ['https://dashboard.trycloudflare.com', 'https://api.example.test'],
  ]) {
    const { api, requests } = springApiForOrigin(page, configured);
    await api.listConversationCounts();
    assert.equal(new URL(axios.getUri(requests[0]), configured).origin, configured);
    assert.equal(new URL(api.conversationStreamUrl()).origin, configured);
    assert.equal(new URL(axios.getUri(requests[0]), configured).searchParams.has('channel'), false);
  }
});
