const { test } = require('node:test');
const assert = require('node:assert/strict');
const React = require('react');
const { act, create } = require('react-test-renderer');
const load = require('./load-typescript.cjs');
const text = node => Array.isArray(node) ? node.map(text).join('')
  : typeof node === 'string' || typeof node === 'number' ? String(node) : (node?.children ?? []).map(text).join('');
const phone = load('lib/phone.ts');
const identity = load('app/dashboard/customers/utils/conversationIdentity.ts', { '@/lib/phone': phone });
const baseConversation = { id: 'synthetic-instagram-thread', channel: 'INSTAGRAM', providerExternalId: '99887766554433221',
  integrationId: 'synthetic-integration', customerName: null, customerPhone: null, status: 'REQUIRES_ATTENTION',
  lastMessage: null, lastActivity: '2026-10-06T10:00:00Z', priorityScore: 0, unreadCount: 0 };

test('urgent overview normalizes nullable Instagram contact separately from its provider identity and keeps WhatsApp phone', async () => {
  let query;
  const urgent = [
    { id: 'ig-null', channel: 'INSTAGRAM', provider_external_id: '99887766554433221', customer_name: null, phone: null },
    { id: 'ig-named', channel: 'INSTAGRAM', provider_external_id: '99887766554433222', customer_name: 'Salma', phone: null },
    { id: 'ig-malformed', channel: 'INSTAGRAM', provider_external_id: '99887766554433223', customer_name: ' ', phone: '99887766554433223' },
    { id: 'wa', channel: 'WHATSAPP', provider_external_id: '212600112233@s.whatsapp.net', customer_name: null, phone: '+212600112233' },
  ].map(row => ({ ...row, last_message_content: null, classification: 'REQUIRES_ATTENTION', updated_at: '2026-10-06T10:00:00Z' }));
  const { useDashboardOverview } = load('hooks/useDashboardOverview.ts', {
    '@/lib/api': { __esModule: true, default: { get: async () => ({ data: { urgent_conversations: urgent,
      metrics: { confirmed_orders_count: 0, converted_customers_count: 0, whatsapp_conversations_count: 1 } } }) } },
    '@/lib/aiApi': load('lib/aiApi.ts'),
    '@/lib/eventStream': {}, '@/lib/refreshQueue': {},
    '@/hooks/useAuthSession': { useAuthSession: () => ({ sellerId: 'synthetic-seller', generation: 1 }) },
    '@tanstack/react-query': { useQuery: options => { query = options; return {}; }, useQueryClient: () => ({}) },
  });
  function Reader() { useDashboardOverview(); return null; }
  let view;
  act(() => { view = create(React.createElement(Reader)); });
  try {
    const overview = await query.queryFn({ signal: new AbortController().signal });
    const [anonymous, named, malformed, whatsapp] = overview.urgent_conversations;
    assert.equal(anonymous.customerName, '', 'missing merchant names stay empty until localized at render time');
    assert.equal(anonymous.phone, null);
    assert.equal(anonymous.providerExternalId, urgent[0].provider_external_id);
    assert.equal(anonymous.channel, 'INSTAGRAM');
    assert.equal(named.customerName, 'Salma');
    assert.equal(named.phone, null);
    assert.equal(malformed.phone, null, 'a provider identity can never become an Instagram phone');
    assert.equal(malformed.customerName, '');
    assert.equal(whatsapp.phone, '+212600112233');
    assert.equal(whatsapp.customerName, '+212600112233');
    assert.equal(whatsapp.channel, 'WHATSAPP');
  } finally { act(() => view.unmount()); }
});

test('Instagram conversation labels and avatars never use a scoped identity as a phone fallback', () => {
  const styles = new Proxy({}, { get: (_, key) => String(key) });
  const avatars = [];
  const mocks = {
    '../utils/conversationIdentity': identity,
    '../utils/channelNavigation': load('app/dashboard/customers/utils/channelNavigation.ts'),
    './PlatformLogo': load('app/dashboard/customers/components/PlatformLogo.tsx', { 'next/image': props => React.createElement('img', props) }),
    '@/components/ConversationStatusBadge': { ConversationStatusBadge: () => null },
    './RelativeTime': { RelativeTime: () => 'Aujourd’hui' },
    './CustomerAvatar': { CustomerAvatar: props => { avatars.push(props); return null; } },
    './ContextMenu': { ContextMenu: () => 'Unexpected contact actions' },
    './conversation-components.module.css': styles,
  };
  const { ConversationRow } = load('app/dashboard/customers/components/ConversationRow.tsx', mocks);
  const { CustomerHeader } = load('app/dashboard/customers/components/CustomerHeader.tsx', mocks);
  for (const customerName of [null, ' ', 'Salma']) {
    const conversation = { ...baseConversation, customerName, customerPhone: baseConversation.providerExternalId };
    assert.equal(identity.conversationDisplayName(conversation), customerName?.trim() || 'Client Instagram');
    let view;
    act(() => { view = create(React.createElement(React.Fragment, null,
      React.createElement(ConversationRow, { conversation, isSelected: false, onSelect() {} }),
      React.createElement(CustomerHeader, { conversation, onTakeover() {}, onRelease() {}, onResolve() {}, onBack() {}, onShowContext() {} }),
    )); });
    try {
      const rendered = text(view.toJSON());
      assert.ok(rendered.includes(customerName?.trim() || 'Client Instagram'));
      for (const absent of [baseConversation.providerExternalId, 'Unexpected contact actions', 'null', 'undefined']) assert.ok(!rendered.includes(absent), absent);
    } finally { act(() => view.unmount()); }
  }
  assert.ok(avatars.every(avatar => avatar.phone === null));
});

test('dashboard recent customers render Instagram names or fallback labels without numeric contact IDs', () => {
  const recent = [baseConversation, { ...baseConversation, id: 'named', customerName: 'Salma', customerPhone: baseConversation.providerExternalId }];
  const Wrapper = ({ children }) => React.createElement('div', null, children);
  const Overview = load('components/Overview.tsx', {
    '@/components/ui/commerce': { PageHeader: ({ title }) => React.createElement('h1', null, title), Table: Wrapper, Badge: Wrapper },
    '@/components/ConversationStatusBadge': { ConversationStatusBadge: () => 'À suivre' },
    'next/link': ({ children }) => React.createElement('a', null, children),
    '@tanstack/react-query': { useQuery: options => ({ data: { content: options.queryKey[0] === 'conversations' ? recent : [] }, isLoading: false }) },
    '@/hooks/useDashboardOverview': { useDashboardOverview: () => ({ dashboardOverview: null, isLoading: false, isError: false }) },
    '@/components/overview/StatsBar': { getWhatsAppConversionRate: () => null, StatsBar: () => null },
    '@/components/overview/OrdersChart': { OrdersChart: () => null },
    '@/lib/api': { listConversations() {} }, '@/lib/phone': phone,
    '@/lib/formatRelativeTime': { formatRelativeTime: () => 'Aujourd’hui' },
    '@/hooks/useWhatsAppStatus': { useWhatsAppStatus: () => ({ whatsappStatus: { connectivityState: 'DISCONNECTED_MANUAL' } }) },
    '@/lib/whatsappConnectivity': { getConnectivityLabel: () => 'WhatsApp déconnecté' },
    '@/hooks/useAuthSession': { useAuthSession: () => ({ sellerId: 'synthetic-seller', generation: 1 }) },
  }).default;
  let view;
  act(() => { view = create(React.createElement(Overview)); });
  try {
    const rendered = text(view.toJSON());
    assert.ok(rendered.includes('Client Instagram'));
    assert.ok(rendered.includes('Salma'));
    for (const absent of [baseConversation.providerExternalId, 'null', 'undefined']) assert.ok(!rendered.includes(absent), absent);
  } finally { act(() => view.unmount()); }
});

test('dashboard recent WhatsApp conversations format raw 212 phone numbers with formatMoroccanPhone', () => {
  const recent = [
    {
      id: 'wa-1',
      channel: 'WHATSAPP',
      customerName: 'Ayoub',
      customerPhone: '212658957078',
      status: 'AI_HANDLING',
      lastMessage: 'Bonjour',
      lastActivity: '2026-11-13T10:00:00Z',
      priorityScore: 0,
      unreadCount: 0,
    },
    {
      id: 'wa-no-phone',
      channel: 'WHATSAPP',
      customerName: 'Sara',
      customerPhone: null,
      status: 'AI_HANDLING',
      lastMessage: 'Salam',
      lastActivity: '2026-11-13T10:00:00Z',
      priorityScore: 0,
      unreadCount: 0,
    },
  ];
  const Wrapper = ({ children }) => React.createElement('div', null, children);
  const Overview = load('components/Overview.tsx', {
    '@/components/ui/commerce': { PageHeader: ({ title }) => React.createElement('h1', null, title), Table: Wrapper, Badge: Wrapper },
    '@/components/ConversationStatusBadge': { ConversationStatusBadge: () => 'Actif' },
    'next/link': ({ children }) => React.createElement('a', null, children),
    '@tanstack/react-query': { useQuery: options => ({ data: { content: options.queryKey[0] === 'conversations' ? recent : [] }, isLoading: false }) },
    '@/hooks/useDashboardOverview': { useDashboardOverview: () => ({ dashboardOverview: null, isLoading: false, isError: false }) },
    '@/components/overview/StatsBar': { getWhatsAppConversionRate: () => null, StatsBar: () => null },
    '@/components/overview/OrdersChart': { OrdersChart: () => null },
    '@/lib/api': { listConversations() {} },
    '@/lib/phone': phone,
    '@/lib/formatRelativeTime': { formatRelativeTime: () => 'Aujourd’hui' },
    '@/hooks/useWhatsAppStatus': { useWhatsAppStatus: () => ({ whatsappStatus: { connectivityState: 'CONNECTED' } }) },
    '@/lib/whatsappConnectivity': { getConnectivityLabel: () => 'WhatsApp connecté' },
    '@/hooks/useAuthSession': { useAuthSession: () => ({ sellerId: 'synthetic-seller', generation: 1 }) },
  }).default;
  let view;
  act(() => { view = create(React.createElement(Overview)); });
  try {
    const rendered = text(view.toJSON());
    assert.ok(rendered.includes('+212 658-957078'));
    assert.equal(rendered.includes('212658957078'), false);
    assert.ok(rendered.includes('Téléphone non renseigné'));
  } finally { act(() => view.unmount()); }
});
