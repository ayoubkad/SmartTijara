const { test } = require('node:test');
const assert = require('node:assert/strict');
const React = require('react');
const { act, create } = require('react-test-renderer');
const load = require('./load-typescript.cjs');

const contact = load('lib/customerContact.ts', { './phone': load('lib/phone.ts') });
const text = node => Array.isArray(node) ? node.map(text).join('')
  : typeof node === 'string' || typeof node === 'number'
    ? String(node) : (node?.children ?? []).map(text).join('');
const order = (overrides = {}) => ({
  id: 'order-1', orderNumber: 'CMD-000069', sellerId: 'seller-1',
  conversationId: 'conversation-1', deliveryName: 'Salma Livraison',
  deliveryPhone: '0700112233', status: 'CONFIRMED',
  createdAt: '2026-10-02T12:00:00Z', currency: 'MAD',
  subtotalAmount: 18700, discountAmount: 0, totalAmount: 18700,
  items: [{ id: 'item-1', productName: 'ASUS ROG Zephyrus G14', quantity: 1, agreedUnitPrice: 18700 }],
  ...overrides,
});

function phoneComponent(globals = {}) {
  return load('app/dashboard/customers/components/CustomerPhoneNumbers.tsx', {
    '@/lib/customerContact': contact,
    '@/lib/appToast': { toastError() {}, toastSuccess() {} },
  }, globals).CustomerPhoneNumbers;
}

function render(Component, props) {
  let view;
  act(() => { view = create(React.createElement(Component, props)); });
  return view;
}

test('contact display formats Moroccan phones and strips personal WhatsApp addressing metadata', () => {
  for (const value of ['+212600112233', '0600112233', '00212600112233', '212600112233@s.whatsapp.net', '212600112233:12@c.us']) {
    const phone = contact.getContactPhone(value);
    assert.equal(phone.canonical, '+212600112233');
    assert.equal(phone.display, '+212 6 00 11 22 33');
  }
  assert.equal(contact.getContactPhone('+33612345678').display, '+33612345678');
  for (const value of [null, undefined, '', '7078', '123456789012345@lid', '212600112233@g.us', 'client@s.whatsapp.net']) {
    assert.equal(contact.getContactPhone(value), null);
  }
});

test('WhatsApp and delivery rows keep distinct sources and copy their own canonical values', async () => {
  const copied = [];
  const Component = phoneComponent({ navigator: { clipboard: { writeText: async value => copied.push(value) } } });
  const deliveryOrder = order();
  const view = render(Component, { whatsappPhone: '212600112233@s.whatsapp.net', deliveryOrder });
  try {
    assert.deepEqual(view.root.findAllByType('dt').map(text), [
      'Numéro WhatsApp', 'Téléphone de livraisonDernière commande',
    ]);
    const values = view.root.findAllByType('dd').map(node => text({ children: node.children }));
    assert.ok(values[0].startsWith('+212 6 00 11 22 33'));
    assert.ok(values[1].startsWith('+212 7 00 11 22 33'));
    const buttons = view.root.findAllByType('button');
    assert.deepEqual(buttons.map(button => button.props['aria-label']), ['Copier le numéro WhatsApp', 'Copier le téléphone de livraison']);
    await act(async () => { await buttons[0].props.onClick(); await buttons[1].props.onClick(); });
    assert.deepEqual(copied, ['+212600112233', '+212700112233']);
    assert.equal(deliveryOrder.deliveryPhone, '0700112233', 'Formatting does not mutate the order source');
  } finally { act(() => view.unmount()); }
});

test('the same number still has two roles; absent delivery never falls back to WhatsApp', () => {
  const Component = phoneComponent();
  const view = render(Component, { whatsappPhone: '+212600112233', deliveryOrder: order({ deliveryPhone: '+212600112233' }) });
  try {
    assert.equal(text(view.toJSON()).split('+212 6 00 11 22 33').length - 1, 2);
    act(() => view.update(React.createElement(Component, { whatsappPhone: '+212600112233', deliveryOrder: order({ deliveryPhone: null }) })));
    assert.equal(text(view.toJSON()).split('+212 6 00 11 22 33').length - 1, 1);
    assert.ok(text(view.toJSON()).includes('Téléphone de livraisonDernière commandeNon renseigné'));
    assert.equal(view.root.findAllByType('button').length, 1);
    act(() => view.update(React.createElement(Component, { whatsappPhone: null, isLoading: true })));
    assert.ok(text(view.toJSON()).includes('Numéro WhatsAppNon renseigné'));
    assert.ok(text(view.toJSON()).includes('Téléphone de livraisonChargement…'));
    act(() => view.update(React.createElement(Component, { whatsappPhone: '+212600112233', isError: true })));
    assert.ok(text(view.toJSON()).includes('Téléphone de livraisonIndisponible'));
  } finally { act(() => view.unmount()); }
});

test('context overview and customer info use the latest order without mixing delivery and conversation', () => {
  const CustomerPhoneNumbers = phoneComponent();
  const { CustomerInfoTab } = load('app/dashboard/customers/components/CustomerInfoTab.tsx', {
    '@/lib/customerContact': contact,
    './CustomerPhoneNumbers': { CustomerPhoneNumbers },
    './RelativeTime': { RelativeTime: () => null },
  });
  const conversation = { id: 'conversation-1', customerPhone: '+212600112233', customerName: null, status: 'AI_HANDLING', priorityScore: 0 };
  const oldOrder = order({ id: 'old', deliveryPhone: '+212711223344', createdAt: '2026-10-01T12:00:00Z' });
  const latest = order();
  const { CustomerContextPanel } = load('app/dashboard/customers/components/CustomerContextPanel.tsx', {
    '@/lib/api': { getCustomerOrders() {} },
    '../hooks/useCustomerOrders': { useCustomerOrders: () => ({ data: [oldOrder, latest], isLoading: false, isError: false, refetch() {} }) },
    '@tanstack/react-query': { useQuery: () => ({ data: [oldOrder, latest], isLoading: false, isError: false, refetch() {} }) },
    '@/components/ui/commerce': { Tab: props => React.createElement('button', props) },
    '@/components/ConversationStatusBadge': { ConversationStatusBadge: () => null },
    './CustomerSummaryChips': { CustomerSummaryChips: () => null },
    './OrdersTab': { OrdersTab: () => null },
    './CompactOrderCard': { OrderStatusBadge: () => null },
    './CustomerPhoneNumbers': { CustomerPhoneNumbers },
    './CustomerInfoTab': { CustomerInfoTab },
    './RelativeTime': { RelativeTime: () => null },
  });
  const view = render(CustomerContextPanel, { conversation, onEditCustomer() {}, onDeleteCustomer() {} });
  try {
    const panels = view.root.findAll(node => node.props.role === 'tabpanel');
    assert.ok(text({ children: panels[0].children }).includes('+212 7 00 11 22 33'));
    assert.ok(text({ children: panels[2].children }).includes('+212 7 00 11 22 33'));
    assert.ok(!text(view.toJSON()).includes('+212 7 11 22 33 44'));
    assert.ok(text(view.toJSON()).includes('#CMD-000069'));
    const infoTab = view.root.findAllByType('button').filter(node => node.props.role === 'tab')[2];
    act(() => infoTab.props.onClick());
    assert.equal(view.root.findAll(node => node.props.role === 'tabpanel')[2].props.hidden, false);
  } finally { act(() => view.unmount()); }
});

test('merchant order details keep the technical order ID and use backend delivery fields', () => {
  const { CompactOrderCard } = load('app/dashboard/customers/components/CompactOrderCard.tsx', {
    '@/lib/customerContact': contact,
    '@/components/ui/commerce': { Badge: props => React.createElement('span', null, props.children) },
  });
  const view = render(CompactOrderCard, { order: order(), isUpdating: false, onUpdateStatus() {} });
  try {
    const output = text(view.toJSON());
    assert.ok(output.includes('Commande #CMD-000069'));
    assert.ok(output.includes('Salma Livraison'));
    assert.ok(output.includes('+212 7 00 11 22 33'));
    assert.ok(!output.includes('@s.whatsapp.net'));
  } finally { act(() => view.unmount()); }
});
