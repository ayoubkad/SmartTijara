const { test } = require('node:test');
const assert = require('node:assert/strict');
const React = require('react');
const { act, create } = require('react-test-renderer');
const load = require('./load-typescript.cjs');
const identity = load('app/dashboard/customers/utils/conversationIdentity.ts', { '@/lib/phone': load('lib/phone.ts') });
const keys = load('app/dashboard/customers/utils/conversationIdKey.ts');
const sorting = load('app/dashboard/customers/utils/sortConversations.ts', { './conversationIdentity': identity, './conversationIdKey': keys });
const merging = load('app/dashboard/customers/utils/mergeConversation.ts', { './conversationIdentity': identity, './conversationIdKey': keys, './sortConversations': sorting });
const summaries = load('app/dashboard/customers/utils/isConversationSummary.ts');
const ig = load('lib/instagramIntegration.ts', {}, { URL });
const summary = (id, extra = {}) => ({ id, channel: 'INSTAGRAM', integrationId: 'ig-connection-1', providerExternalId: `sender-${id}`, customerPhone: null, customerName: null, status: 'HUMAN_TAKEN', lastActivity: '2026-10-03T10:00:00Z', lastMessage: 'Bonjour', priorityScore: 0, unreadCount: 0, ...extra });
const connected = { enabled: true, status: 'CONNECTED', integrationId: 'ig-connection-1' };

test('Instagram reply requires the connected integration belonging to this thread', () => {
  assert.equal(ig.canReplyOnInstagram(summary('a'), connected), true);
  for (const status of ['DISCONNECTED', 'TOKEN_EXPIRED', 'PERMISSION_REVOKED', 'ERROR']) assert.equal(ig.canReplyOnInstagram(summary('a'), { ...connected, status }), false);
  for (const integrationId of [null, undefined, 'another-connection']) assert.equal(ig.canReplyOnInstagram(summary('a'), { ...connected, integrationId }), false);
  assert.equal(ig.canReplyOnInstagram(summary('a', { integrationId: null }), connected), false);
  assert.equal(ig.canReplyOnInstagram(summary('a', { channel: 'WHATSAPP' }), connected), false);
  assert.equal(ig.canReplyOnInstagram(summary('a'), { ...connected, enabled: false }), false);
});

test('mixed inbox preserves phone-less threads and scopes provider identity by integration', () => {
  const wa = summary('wa', { channel: 'WHATSAPP', customerPhone: '+212600112233' });
  const first = summary('ig-a');
  const second = summary('ig-b');
  const otherConnection = summary('ig-c', { providerExternalId: first.providerExternalId, integrationId: 'ig-connection-2' });
  assert.equal(sorting.sortConversations([wa, first, second, otherConnection]).length, 4);
  assert.equal(sorting.sortConversations([wa, summary('wa-duplicate', { channel: undefined, customerPhone: '0600112233' }), first]).length, 2);
  assert.equal(merging.mergeConversation([wa, first, second], summary('new'), 'ALL').length, 4);
  assert.equal(merging.mergeConversationLists([wa], [first, second], 'ALL').length, 3);
  assert.equal(sorting.sortConversations([summary('no-provider-a', { providerExternalId: null }), summary('no-provider-b', { providerExternalId: null }), wa]).length, 3);
});

test('SSE accepts a nullable Instagram phone and rejects malformed or unknown channels', () => {
  assert.equal(summaries.isConversationSummary(summary('a')), true);
  assert.equal(summaries.isConversationSummary(summary('a', { channel: 'WHATSAPP' })), false);
  assert.equal(summaries.isConversationSummary(summary('a', { channel: 'UNKNOWN', customerPhone: '+212600000000' })), false);
  assert.equal(summaries.isConversationSummary(summary('a', { integrationId: 42 })), false);
});

test('reply errors explain the reply window and message limit without showing provider diagnostics', () => {
  assert.match(ig.instagramSendErrorMessage({ response: { data: { code: 'INSTAGRAM_REPLY_WINDOW_CLOSED' } } }), /24 heures/);
  assert.match(ig.instagramSendErrorMessage({ response: { data: { code: 'INSTAGRAM_MESSAGE_TOO_LONG' } } }), /1 000 octets/);
  assert.equal(ig.instagramSendErrorMessage({ response: { data: { code: 'arbitrary-provider-diagnostic' } } }), null);
  assert.equal(ig.instagramSendErrorMessage(null), null);
});

test('OAuth and permalink navigation only accept the intended Instagram HTTPS destination', () => {
  assert.equal(ig.isInstagramAuthorizationUrl('https://www.instagram.com/oauth/authorize?client_id=example'), true);
  for (const value of ['https://instagram.com.evil.example/oauth/authorize', 'http://www.instagram.com/oauth/authorize', 'javascript:alert(1)', 'https://user@www.instagram.com/oauth/authorize']) assert.equal(ig.isInstagramAuthorizationUrl(value), false);
  assert.equal(ig.instagramPermalink('https://www.instagram.com/p/example/'), 'https://www.instagram.com/p/example/');
  assert.equal(ig.instagramPermalink('https://evil.example/media'), null);
  assert.equal(ig.instagramMediaLabel({ mediaType: 'VIDEO', source: 'FEED' }), 'Vidéo', 'VIDEO alone is not classified as a Reel');
});

test('Instagram context uses the shared order observer rather than replacing the customer tabs', () => {
  let requestedConversation;
  const { CustomerContextPanel } = load('app/dashboard/customers/components/CustomerContextPanel.tsx', {
    '@/lib/api': {},
    '../hooks/useCustomerOrders': { useCustomerOrders: id => { requestedConversation = id; return { data: [], isLoading: false, isError: false }; } },
    '@/components/ui/commerce': { Tab: props => React.createElement('button', props) },
    '@/components/ConversationStatusBadge': { ConversationStatusBadge: () => 'Prise en charge' },
    './CustomerSummaryChips': { CustomerSummaryChips: () => null }, './OrdersTab': { OrdersTab: () => null },
    './CompactOrderCard': { OrderStatusBadge: () => null }, './CustomerPhoneNumbers': { CustomerPhoneNumbers: () => null },
    './CustomerInfoTab': { CustomerInfoTab: () => null },
  });
  let view;
  act(() => { view = create(React.createElement(CustomerContextPanel, { conversation: summary('a'), onEditCustomer() {}, onDeleteCustomer() {} })); });
  try {
    assert.equal(requestedConversation, 'a');
    const rendered = JSON.stringify(view.toJSON());
    assert.ok(rendered.includes('Commandes')); assert.ok(rendered.includes('Infos client'));
    assert.ok(!rendered.includes('Compte Instagram'));
  } finally { act(() => view.unmount()); }
});
