const { test } = require('node:test');
const assert = require('node:assert/strict');
const React = require('react');
const { act, create } = require('react-test-renderer');
const load = require('./load-typescript.cjs');

const styles = new Proxy({}, { get: (_, key) => String(key) });
const text = node => typeof node === 'string' || typeof node === 'number' ? String(node)
  : Array.isArray(node) ? node.map(text).join('') : (node?.children ?? []).map(text).join('');
const summary = extra => ({ id: 'synthetic-conversation', channel: 'WHATSAPP', customerName: 'Synthetic Salma', customerPhone: '+212600000001',
  status: 'HOT_LEAD', lastMessage: 'وعليكم السلام! Samsung Galaxy S26 متوفر عندنا.', lastMessageRole: 'AI',
  lastActivity: '2026-11-04T10:00:00Z', priorityScore: 87, unreadCount: 3, ...extra });
const common = {
  './conversation-components.module.css': { __esModule: true, default: styles },
  './RelativeTime': { RelativeTime: () => 'il y a 5 min' },
  './CustomerAvatar': { CustomerAvatar: () => null },
  './PlatformLogo': { PlatformLogo: () => null },
};

test('compact status uses a labeled dot without changing the default semantic icon or status values', () => {
  const { ConversationStatusBadge } = load('components/ConversationStatusBadge.tsx');
  let view;
  act(() => { view = create(React.createElement(ConversationStatusBadge, { status: 'HOT_LEAD' })); });
  try {
    assert.ok(view.root.findAllByType('svg').some(icon => String(icon.props.className).includes('lucide-flame')));
    assert.equal(text(view.toJSON()), 'Lead chaud');
    act(() => view.update(React.createElement(ConversationStatusBadge, { status: 'HOT_LEAD', presentation: 'dot' })));
    assert.equal(view.root.findAllByType('svg').length, 0);
    assert.equal(text(view.toJSON()), 'Lead chaud');
    assert.equal(view.root.findByProps({ 'data-status': 'HOT_LEAD' }).props['data-presentation'], 'dot');
    act(() => view.update(React.createElement(ConversationStatusBadge, { status: 'AI_HANDLING', presentation: 'dot', isChannelAiPaused: true })));
    assert.equal(view.root.findAllByType('svg').length, 0);
    assert.equal(text(view.toJSON()), 'IA en pause');
    assert.equal(view.root.findByProps({ 'data-status': 'AI_HANDLING' }).props['data-ai-paused'], 'true');
    act(() => view.update(React.createElement(ConversationStatusBadge, { status: 'ORDER_CONFIRMED' })));
    assert.equal(text(view.toJSON()), 'Commande confirmée');
    assert.equal(view.root.findByProps({ 'data-status': 'ORDER_CONFIRMED' }).props['data-status'], 'ORDER_CONFIRMED');
  } finally { act(() => view.unmount()); }
});

test('ORDER_CONFIRMED badge renders Arabic label طلبية مؤكدة when locale is ar', () => {
  const core = load('lib/i18n/core.ts');
  core.setActiveLocale('ar');
  const { ConversationStatusBadge } = load('components/ConversationStatusBadge.tsx', {
    '@/lib/i18n': { useI18n: () => ({ t: core.translate }) },
  });
  let view;
  act(() => { view = create(React.createElement(ConversationStatusBadge, { status: 'ORDER_CONFIRMED' })); });
  try {
    assert.equal(text(view.toJSON()), 'طلبية مؤكدة');
    assert.equal(view.root.findByProps({ 'data-status': 'ORDER_CONFIRMED' }).props['data-status'], 'ORDER_CONFIRMED');
  } finally {
    core.setActiveLocale('fr');
    act(() => view.unmount());
  }
});

test('list sender and untouched mixed-language preview share one text flow, with unread/menu/selection preserved', () => {
  let selected, edited = 0, deleted = 0;
  const conversation = summary();
  const { ConversationRow } = load('app/dashboard/customers/components/ConversationRow.tsx', {
    ...common,
    './ContextMenu': { ContextMenu: ({ onEditCustomer, onDeleteCustomer }) => React.createElement('div', { 'data-contact-actions': true },
      React.createElement('button', { onClick: onEditCustomer }, 'edit-fixture'), React.createElement('button', { onClick: onDeleteCustomer }, 'delete-fixture')) },
  });
  let view;
  act(() => { view = create(React.createElement(ConversationRow, { conversation, isSelected: true, onSelect: value => { selected = value; },
    onEditCustomer: () => edited++, onDeleteCustomer: () => deleted++ })); });
  try {
    const preview = view.root.findByProps({ className: 'previewText' });
    assert.equal(preview.type, 'p');
    const inline = preview.findAllByType('bdi');
    assert.equal(text(inline[0]), 'Agent IA:');
    assert.equal(text(inline[1]), conversation.lastMessage);
    assert.equal(inline[1].props.dir, 'auto');
    assert.equal(view.root.findAllByType('svg').length, 0, 'no lightning or flame in the list');
    assert.ok(!text(view.toJSON()).includes('87'));
    const row = view.root.findByProps({ 'aria-current': 'true' });
    act(() => row.props.onClick());
    assert.equal(selected, conversation);
    act(() => view.root.findAllByType('button').find(button => text(button) === 'edit-fixture').props.onClick());
    act(() => view.root.findAllByType('button').find(button => text(button) === 'delete-fixture').props.onClick());
    assert.equal(edited, 1); assert.equal(deleted, 1);
    assert.equal(text(view.root.findByProps({ className: 'unread' })), '3');
    assert.equal(conversation.status, 'HOT_LEAD'); assert.equal(conversation.priorityScore, 87);
  } finally { act(() => view.unmount()); }
});

test('conversation row displays neutral waiting status without colored pill or AI Handling text when channel AI is paused', () => {
  const conversation = summary({ status: 'AI_HANDLING' });
  const { ConversationRow } = load('app/dashboard/customers/components/ConversationRow.tsx', {
    ...common,
    './ContextMenu': { ContextMenu: () => null },
  });
  let view;
  act(() => {
    view = create(React.createElement(ConversationRow, {
      conversation,
      isSelected: false,
      isChannelAiPaused: true,
      onSelect() {},
    }));
  });
  try {
    assert.equal(view.root.findAllByProps({ 'data-ai-paused': 'true' }).length, 0);
    assert.equal(view.root.findByProps({ 'data-status': 'AI_HANDLING' }).props['data-ai-paused'], undefined);
    assert.ok(!text(view.toJSON()).includes('Géré par'));
    assert.ok(text(view.toJSON()).includes('En attente'));
    assert.equal(view.root.findAllByType('svg').length, 0);
  } finally { act(() => view.unmount()); }
});

test('header ownership actions, context, resolution and updating guard keep their original handlers for each channel/status', () => {
  const { CustomerHeader } = load('app/dashboard/customers/components/CustomerHeader.tsx', common);
  for (const channel of ['WHATSAPP', 'INSTAGRAM']) for (const status of ['AI_HANDLING', 'HOT_LEAD', 'ORDER_CONFIRMED', 'REQUIRES_ATTENTION', 'HUMAN_TAKEN', 'RESOLVED']) {
    const calls = { take: 0, release: 0, resolve: 0, context: 0, back: 0 };
    const props = { conversation: summary({ channel, status }), onTakeover: () => calls.take++, onRelease: () => calls.release++,
      onResolve: () => calls.resolve++, onShowContext: () => calls.context++, onBack: () => calls.back++ };
    let view;
    act(() => { view = create(React.createElement(CustomerHeader, props)); });
    try {
      const primary = view.root.findAllByType('button').find(button => button.props.className.includes('primaryAction'));
      act(() => primary.props.onClick());
      assert.equal(calls.release, status === 'HUMAN_TAKEN' ? 1 : 0);
      assert.equal(calls.take, status === 'HUMAN_TAKEN' ? 0 : 1);
      assert.ok(primary.props['aria-label']);
      const resolve = view.root.findAllByProps({ 'aria-label': 'Résoudre' });
      assert.equal(resolve.length, status === 'RESOLVED' ? 0 : 1);
      if (resolve.length) { act(() => resolve[0].props.onClick()); assert.equal(calls.resolve, 1); }
      act(() => view.root.findByProps({ 'data-context-toggle': true }).props.onClick());
      assert.equal(calls.context, 1);
      assert.ok(text(view.toJSON()).includes(channel === 'INSTAGRAM' ? 'Instagram' : 'WhatsApp'));
      act(() => view.update(React.createElement(CustomerHeader, { ...props, isUpdating: true })));
      assert.equal(view.root.findAllByType('button').find(button => button.props.className.includes('primaryAction')).props.disabled, true);
    } finally { act(() => view.unmount()); }
  }
});

test('customer context shows the original numeric score, including zero, without declaring urgency or changing its meaning', () => {
  const { CustomerContextPanel } = load('app/dashboard/customers/components/CustomerContextPanel.tsx', {
    './CustomerPhoneNumbers': { CustomerPhoneNumbers: () => null }, './CustomerSummaryChips': { CustomerSummaryChips: () => null },
    './OrdersTab': { OrdersTab: () => null }, './CustomerInfoTab': { CustomerInfoTab: () => null },
    './CompactOrderCard': { OrderStatusBadge: () => null },
    '../hooks/useCustomerOrders': { useCustomerOrders: () => ({ data: [], isLoading: false, isError: false, refetch() {} }) },
  });
  for (const score of [0, 87.5]) {
    const conversation = summary({ priorityScore: score });
    let view;
    act(() => { view = create(React.createElement(CustomerContextPanel, { conversation, onEditCustomer() {}, onDeleteCustomer() {} })); });
    try {
      const label = text(view.root.findByProps({ 'data-customer-score': true }));
      assert.equal(label, `Score du client : ${new Intl.NumberFormat('fr-MA').format(score)}`);
      assert.ok(!/urgent|priorité|intervention/i.test(label));
      assert.equal(conversation.priorityScore, score);
    } finally { act(() => view.unmount()); }
  }
});
