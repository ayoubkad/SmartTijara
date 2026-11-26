const { test } = require('node:test');
const assert = require('node:assert/strict');
const React = require('react');
const { act, create } = require('react-test-renderer');
const { QueryClient, QueryClientProvider } = require('@tanstack/react-query');
const load = require('./load-typescript.cjs');
const keys = load('lib/customerOrders.ts');
const contact = load('lib/customerContact.ts', { './phone': load('lib/phone.ts') });
const text = node => Array.isArray(node) ? node.map(text).join('') : typeof node === 'string' ? node : (node?.children ?? []).map(text).join('');
const wait = () => new Promise(done => setTimeout(done, 25));
const deferred = () => { let resolve; const promise = new Promise(done => { resolve = done; }); return { promise, resolve }; };

test('real Query observers isolate seller/generation/conversation and abort replaced history requests', async () => {
  let session = { sellerId: 'seller-a', generation: 1, token: 'synthetic' }, data, renderer;
  const requests = [];
  const api = { authStorage: { isCurrentSession: value => value === session }, getCustomerOrders: params => {
    const request = { ...params, ...deferred(), sellerId: session.sellerId };
    requests.push(request); return request.promise;
  } };
  const { useCustomerOrders } = load('app/dashboard/customers/hooks/useCustomerOrders.ts', {
    '@/lib/api': api, '@/hooks/useAuthSession': { useAuthSession: () => session }, '@/lib/customerOrders': keys,
  });
  const client = new QueryClient({ defaultOptions: { queries: { retry: false, gcTime: Infinity } } });
  function Harness({ id }) { data = useCustomerOrders(id).data; return null; }
  const render = async id => act(async () => {
    const view = React.createElement(QueryClientProvider, { client }, React.createElement(Harness, { id }));
    if (renderer) renderer.update(view); else renderer = create(view);
    await wait();
  });
  try {
    await render('ig-a');
    assert.equal(requests.length, 1); assert.ok(requests[0].signal instanceof AbortSignal);
    await render('wa-a');
    assert.equal(requests[0].signal.aborted, true); assert.equal(data, undefined);
    await act(async () => { requests[1].resolve([{ id: 'wa-order' }]); await wait(); });
    assert.equal(data[0].id, 'wa-order');
    await act(async () => { requests[0].resolve([{ id: 'obsolete-ig-order' }]); await wait(); });
    assert.equal(data[0].id, 'wa-order');
    assert.equal(client.getQueryData(keys.customerOrderQueryKey(session, 'ig-a')), undefined);
    session = { sellerId: 'seller-b', generation: 2, token: 'synthetic-next' };
    await render('wa-a');
    assert.equal(data, undefined, 'same conversation key cannot reuse another seller cache');
    await act(async () => { requests[2].resolve([{ id: 'seller-b-order' }]); await wait(); });
    assert.equal(data[0].id, 'seller-b-order');
    session = { ...session, generation: 3 };
    await render('wa-a');
    assert.equal(data, undefined, 'session generation cannot reuse the previous authenticated cache');
    assert.equal(requests.length, 4);
    await act(async () => { requests[3].resolve([]); await wait(); });
    assert.deepEqual(data, []);
  } finally { act(() => renderer.unmount()); client.clear(); }
});

test('completion after logout cannot populate order cache even when the request ignores cancellation', async () => {
  let session = { sellerId: 'seller-a', generation: 1, token: 'synthetic' }, renderer, result;
  const request = deferred(), oldSession = session;
  const { useCustomerOrders } = load('app/dashboard/customers/hooks/useCustomerOrders.ts', {
    '@/lib/api': { getCustomerOrders: () => request.promise, authStorage: { isCurrentSession: value => value === session } },
    '@/hooks/useAuthSession': { useAuthSession: () => session }, '@/lib/customerOrders': keys,
  });
  const client = new QueryClient({ defaultOptions: { queries: { retry: false, gcTime: Infinity } } });
  function Harness() { result = useCustomerOrders('ig-a'); return null; }
  try {
    await act(async () => { renderer = create(React.createElement(QueryClientProvider, { client }, React.createElement(Harness))); await wait(); });
    session = { sellerId: null, token: null, generation: 2 };
    await act(async () => { request.resolve([{ id: 'old-private-order' }]); await wait(); });
    assert.equal(client.getQueryData(keys.customerOrderQueryKey(oldSession, 'ig-a')), undefined);
    assert.equal(client.getQueryState(keys.customerOrderQueryKey(oldSession, 'ig-a')).status, 'error');
    assert.equal(result.data, undefined);
  } finally { act(() => renderer.unmount()); client.clear(); }
});

test('Instagram context preserves shared tabs/orders while keeping delivery phone separate from channel identity', () => {
  const CustomerPhoneNumbers = load('app/dashboard/customers/components/CustomerPhoneNumbers.tsx', {
    '@/lib/customerContact': contact, '@/lib/appToast': { toastSuccess() {}, toastError() {} },
  }).CustomerPhoneNumbers;
  const { CustomerInfoTab } = load('app/dashboard/customers/components/CustomerInfoTab.tsx', {
    '@/lib/customerContact': contact, './CustomerPhoneNumbers': { CustomerPhoneNumbers }, './RelativeTime': { RelativeTime: () => null },
  });
  const conversation = { id: 'ig-a', channel: 'INSTAGRAM', customerPhone: '+212600000001', customerName: null, status: 'AI_HANDLING', priorityScore: 0 };
  const latest = { id: 'order-a', orderNumber: 'CMD-000001', deliveryPhone: '+212700000002', createdAt: '2026-10-08T12:00:00Z' };
  const { CustomerContextPanel } = load('app/dashboard/customers/components/CustomerContextPanel.tsx', {
    '@/lib/api': {}, '../hooks/useCustomerOrders': { useCustomerOrders: () => ({ data: [latest], isLoading: false, isError: false, refetch() {} }) },
    '@/components/ui/commerce': { Tab: props => React.createElement('button', props) },
    '@/components/ConversationStatusBadge': { ConversationStatusBadge: () => null },
    './CustomerSummaryChips': { CustomerSummaryChips: () => null },
    './OrdersTab': { OrdersTab: ({ orders }) => React.createElement('div', null, orders.map(order => order.id).join(',')) },
    './CompactOrderCard': { OrderStatusBadge: () => null },
    './CustomerPhoneNumbers': { CustomerPhoneNumbers }, './CustomerInfoTab': { CustomerInfoTab },
  });
  let renderer;
  try {
    act(() => { renderer = create(React.createElement(CustomerContextPanel, { conversation, onEditCustomer() {}, onDeleteCustomer() {} })); });
    const output = text(renderer.toJSON());
    assert.equal(renderer.root.findAllByType('button').filter(node => node.props.role === 'tab').length, 3);
    assert.ok(output.includes('order-a')); assert.ok(output.includes('CMD-000001'));
    assert.ok(output.includes('+212 7 00 00 00 02')); assert.ok(output.includes('Client Instagram'));
    assert.ok(!output.includes('Numéro WhatsApp')); assert.ok(!output.includes('+212 6 00 00 00 01'));
    assert.equal(renderer.root.findAllByType('a').length, 0);
    assert.ok(output.includes('Modifier le nom')); assert.ok(!output.includes('Supprimer le client'));
  } finally { act(() => renderer.unmount()); }
});

test('Instagram edit submits name only and WhatsApp retains required phone validation', async () => {
  const submitted = [];
  const { EditCustomerDialog } = load('app/dashboard/customers/components/EditCustomerDialog.tsx', {
    '@/hooks/useDialogFocus': { useDialogFocus() {} }, '@/lib/phone': load('lib/phone.ts'),
    '@/components/ui/commerce': { GlassSurface: props => React.createElement('div', props) },
  }, { window: { addEventListener() {}, removeEventListener() {} } });
  let renderer;
  try {
    act(() => { renderer = create(React.createElement(EditCustomerDialog, { channel: 'INSTAGRAM', initialName: null, initialPhone: null, onClose() {}, onSubmit: async payload => submitted.push(payload) })); });
    assert.equal(renderer.root.findAllByProps({ type: 'tel' }).length, 0);
    act(() => renderer.root.findByProps({ id: 'edit-customer-name' }).props.onChange({ target: { value: ' Nom de test ' } }));
    await act(async () => { await renderer.root.findByType('form').props.onSubmit({ preventDefault() {} }); });
    assert.deepEqual(JSON.parse(JSON.stringify(submitted)), [{ name: 'Nom de test' }]);
    act(() => renderer.unmount());
    act(() => { renderer = create(React.createElement(EditCustomerDialog, { initialName: null, initialPhone: null, onClose() {}, onSubmit: async payload => submitted.push(payload) })); });
    assert.equal(renderer.root.findAllByProps({ type: 'tel' }).length, 1);
    await act(async () => { await renderer.root.findByType('form').props.onSubmit({ preventDefault() {} }); });
    assert.equal(submitted.length, 1); assert.ok(text(renderer.toJSON()).includes('Le numéro de téléphone est requis.'));
  } finally { act(() => renderer.unmount()); }
});
