const { test } = require('node:test');
const assert = require('node:assert/strict');
const React = require('react');
const { act, create } = require('react-test-renderer');
const load = require('./load-typescript.cjs');
const styles = new Proxy({}, { get: (_, name) => String(name) });
const text = node => Array.isArray(node) ? node.map(text).join('')
  : typeof node === 'string' || typeof node === 'number' ? String(node) : (node?.children ?? []).map(text).join('');
const { upsertDeliveryMessage } = load('app/dashboard/customers/utils/upsertDeliveryMessage.ts');
const aiMessage = (extra = {}) => ({ id: 'ai.pending', role: 'AI', content: 'Synthetic reply',
  createdAt: '2026-10-05T10:00:00Z', clientSideCorrelationId: 'request-a', deliveryStatus: 'SENDING', ...extra });

test('Instagram AI delivery updates reconcile the pending reply once and retain terminal status across replays', () => {
  const initial = new Map();
  const sending = upsertDeliveryMessage(initial, aiMessage());
  assert.equal(initial.size, 0);
  const sent = upsertDeliveryMessage(sending, aiMessage({ id: 'provider.sent', deliveryStatus: 'SENT' }));
  assert.equal(sent.size, 1);
  assert.equal(sent.has('ai.pending'), false);
  assert.equal(sent.get('provider.sent').deliveryStatus, 'SENT');
  assert.equal(sending.get('ai.pending').deliveryStatus, 'SENDING');
  assert.equal(upsertDeliveryMessage(sent, aiMessage()), sent);
  assert.equal(upsertDeliveryMessage(sent, aiMessage({ id: 'provider.sent', deliveryStatus: 'SENT' })), sent);

  const failed = upsertDeliveryMessage(sending, aiMessage({ deliveryStatus: 'FAILED' }));
  assert.equal(failed.size, 1);
  assert.equal(failed.get('ai.pending').deliveryStatus, 'FAILED');
  assert.equal(upsertDeliveryMessage(failed, aiMessage()), failed);
  assert.equal(upsertDeliveryMessage(failed, aiMessage({ deliveryStatus: 'FAILED' })), failed);
  const another = upsertDeliveryMessage(sent, aiMessage({ id: 'another.pending', clientSideCorrelationId: 'request-b' }));
  assert.equal(another.size, 2, 'identical response text from a different AI turn remains distinct');
  assert.equal(upsertDeliveryMessage(initial, aiMessage({ deliveryStatus: null })), null);
  assert.equal(upsertDeliveryMessage(initial, aiMessage({ role: 'CUSTOMER' })), null);
});

test('Instagram and WhatsApp use the same human takeover release action and pending protection', () => {
  const identity = load('app/dashboard/customers/utils/conversationIdentity.ts', { '@/lib/phone': load('lib/phone.ts') });
  const { CustomerHeader } = load('app/dashboard/customers/components/CustomerHeader.tsx', {
    '../utils/conversationIdentity': identity,
    '../utils/channelNavigation': load('app/dashboard/customers/utils/channelNavigation.ts'),
    './PlatformLogo': load('app/dashboard/customers/components/PlatformLogo.tsx', { 'next/image': props => React.createElement('img', props) }),
    '@/components/ConversationStatusBadge': { ConversationStatusBadge: () => null },
    './CustomerAvatar': { CustomerAvatar: () => null }, './RelativeTime': { RelativeTime: () => 'Aujourd’hui' },
    './conversation-components.module.css': styles,
  });
  for (const channel of ['INSTAGRAM', 'WHATSAPP']) {
    let releases = 0, takes = 0, view;
    const props = { conversation: { id: channel, channel, customerName: 'Synthetic customer', customerPhone: null,
      status: 'HUMAN_TAKEN', lastActivity: '2026-10-05T10:00:00Z' },
      onRelease: () => releases++, onTakeover: () => takes++, onResolve() {}, onBack() {}, onShowContext() {} };
    act(() => { view = create(React.createElement(CustomerHeader, props)); });
    try {
      const release = view.root.findAllByType('button').find(button => text(button).includes('Rendre à l’IA'));
      assert.ok(release, channel);
      act(() => release.props.onClick());
      assert.equal(releases, 1);
      assert.equal(takes, 0);
      act(() => view.update(React.createElement(CustomerHeader, { ...props, isUpdating: true })));
      assert.equal(view.root.findAllByType('button').find(button => text(button).includes('Rendre à l’IA')).props.disabled, true);
    } finally { act(() => view.unmount()); }
  }
});

test('message bubbles display only supported outbound states in French without claiming delivery or reads', () => {
  const { ChatBubble } = load('app/dashboard/customers/components/ChatBubble.tsx', {
    '../utils/formatTime': { formatTime: () => '10:00' },
    '../utils/isRtlText': { isRtlText: () => false },
    './MarkdownText': { MarkdownText: ({ content }) => content },
    './MessageAttachment': { MessageAttachment: () => null },
    './conversation-components.module.css': styles,
  });
  for (const [status, label] of [['SENDING', 'Envoi en cours…'], ['SENT', 'Envoyé'], ['FAILED', 'Échec de l’envoi']]) {
    let view;
    act(() => { view = create(React.createElement(ChatBubble, { message: aiMessage({ deliveryStatus: status }) })); });
    try {
      assert.equal(text(view.root.findByProps({ role: 'status' })), label);
      assert.ok(text(view.toJSON()).includes('Synthetic reply'));
      assert.ok(!text(view.toJSON()).includes('Lu'));
      assert.ok(!text(view.toJSON()).includes('Livré'));
      act(() => view.update(React.createElement(ChatBubble, { message: aiMessage({ role: 'CUSTOMER', deliveryStatus: status }) })));
      assert.equal(view.root.findAllByProps({ role: 'status' }).length, 0);
      act(() => view.update(React.createElement(ChatBubble, { message: aiMessage({ deliveryStatus: null }) })));
      assert.equal(view.root.findAllByProps({ role: 'status' }).length, 0, 'legacy WhatsApp messages remain unchanged');
    } finally { act(() => view.unmount()); }
  }
});
