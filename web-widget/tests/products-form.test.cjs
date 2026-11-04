const { test } = require('node:test');
const assert = require('node:assert/strict');
const React = require('react');
const { act, create } = require('react-test-renderer');
const load = require('./load-typescript.cjs');

const text = node => Array.isArray(node) ? node.map(text).join('') : typeof node === 'string' || typeof node === 'number' ? String(node) : (node?.children ?? []).map(text).join('');

function mount({ products = [], save = async () => ({ data: {} }) } = {}) {
  const session = { sellerId: 'seller-one', generation: 1, token: 'token-one' };
  const calls = { post: [], put: [], refresh: 0 };
  const commerce = load('components/ui/commerce.tsx');
  const glyph = load('components/ui/dashboard-glyph.tsx');
  const mobile = load('app/dashboard/products/components/ProductMobileCards.tsx', {
    '@/components/ui/commerce': commerce,
    '@/components/ui/dashboard-glyph': glyph,
    '@/components/ui/action-menu': { ActionMenu: ({ actions }) => React.createElement('div', null, actions.map(action => React.createElement('button', { key: action.label, onClick: action.onSelect }, action.label))) },
    'next/image': () => null,
  }).ProductMobileCards;
  const window = new EventTarget();
  window.location = { search: '' };
  const { default: Page } = load('app/dashboard/products/page.tsx', {
    '@/lib/api': { __esModule: true, default: {
      post: (...args) => { calls.post.push(args); return save(...args); },
      put: (...args) => { calls.put.push(args); return save(...args); },
    }, authStorage: { isCurrentSession: original => original.generation === session.generation && original.sellerId === session.sellerId } },
    '@/hooks/useAuthSession': { useAuthSession: () => session },
    '@/hooks/useDialogFocus': { useDialogFocus() {} },
    '@/lib/productImport': {},
    './components/ProductCsvImportDialog': { ProductCsvImportDialog: () => null },
    './components/ProductMobileCards': { ProductMobileCards: mobile },
    '@/components/ui/commerce': commerce,
    '@/components/ui/dashboard-glyph': glyph,
    '@tanstack/react-query': {
      useQuery: () => ({ data: { content: products, number: 0, totalElements: products.length, totalPages: 1 }, isLoading: false, isError: false, isFetching: false }),
      useQueryClient: () => ({ invalidateQueries: async () => { calls.refresh++; } }),
    },
    '@/components/EmptyState': { EmptyState: () => null },
    'next/image': () => null,
  }, { window, URLSearchParams, Blob, FormData });
  let view;
  act(() => { view = create(React.createElement(Page)); });
  const button = label => view.root.findAllByType('button').find(node => text(node.props.children).trim() === label);
  return {
    view, calls, button,
    text: () => text(view.toJSON()),
    input: id => view.root.findByProps({ id }),
    change: (id, value) => act(() => { const input = view.root.findByProps({ id }); input.props.onChange({ target: { name: input.props.name, value } }); }),
    click: async label => { await act(async () => { button(label).props.onClick(); }); },
    stop: () => act(() => view.unmount()),
  };
}

const product = { id: 'internal-uuid-product', name: 'Écharpe', price: 50, stockQuantity: 3, category: 'Fashion', description: 'Soie' };

function assertCatalogFieldsOnly(h) {
  const names = h.view.root.findAll(node => ['input', 'select', 'textarea'].includes(node.type))
    .map(node => node.props.name).filter(Boolean).sort();
  assert.deepEqual(names, ['category', 'description', 'name', 'price', 'stockQuantity']);
  assert.equal(h.text().includes('SKU'), false);
  assert.equal(h.text().includes('Identifiant interne à votre catalogue'), false);
}

test('manual creation has only catalog fields and never accepts a merchant UUID or SKU', async () => {
  const h = mount();
  try {
    await h.click('Nouveau produit');
    assertCatalogFieldsOnly(h);
    h.change('product-name', 'Écharpe'); h.change('product-price', '50'); h.change('product-stock', '0');
    h.change('product-description', 'Description complète');
    await h.click('Créer le produit');
    assert.equal(h.calls.post.length, 1);
    const payload = JSON.parse(await h.calls.post[0][1].get('product').text());
    assert.deepEqual(Object.keys(payload).sort(), ['category', 'description', 'name', 'price', 'stockQuantity']);
    assert.equal(payload.name, 'Écharpe');
    assert.equal(payload.description, 'Description complète');
    assert.equal(Object.hasOwn(payload, 'id'), false);
    assert.equal(Object.hasOwn(payload, 'sku'), false);
    assert.equal(h.calls.refresh, 1);
  } finally { h.stop(); }
});

test('invalid stock is announced without sending a request and dismiss preserves form entries', async () => {
  const h = mount();
  try {
    await h.click('Nouveau produit');
    h.change('product-name', 'Produit'); h.change('product-price', '0'); h.change('product-stock', '-1');
    await h.click('Créer le produit');
    assert.equal(h.calls.post.length, 0);
    const alert = h.view.root.findByProps({ role: 'alert' });
    assert.ok(text(alert).includes('une quantité de stock positive ou nulle'));
    const dismiss = alert.findByProps({ 'aria-label': 'Fermer l’erreur du produit' });
    await act(async () => dismiss.props.onClick());
    assert.equal(h.view.root.findAllByProps({ role: 'alert' }).length, 0);
    assert.equal(h.input('product-name').props.value, 'Produit');
    assert.equal(h.input('product-stock').props.value, '-1');
    assertCatalogFieldsOnly(h);
  } finally { h.stop(); }
});

test('edit keeps UUID only in URL and announces a recoverable backend error without losing edited values', async () => {
  const message = 'Le catalogue est temporairement indisponible. Réessayez.';
  const h = mount({ products: [product], save: async () => { throw { response: { status: 503, data: { message } } }; } });
  try {
    await h.click('Modifier');
    assertCatalogFieldsOnly(h);
    assert.equal(h.input('product-name').props.value, product.name);
    h.change('product-name', 'Écharpe modifiée');
    h.change('product-price', '42.50');
    await h.click('Enregistrer');
    assert.equal(h.calls.put.length, 1);
    assert.equal(h.calls.put[0][0], `/api/products/${product.id}`);
    const payload = JSON.parse(await h.calls.put[0][1].get('product').text());
    assert.deepEqual(Object.keys(payload).sort(), ['category', 'description', 'name', 'price', 'stockQuantity']);
    assert.equal(payload.price, 42.5);
    assert.equal(Object.hasOwn(payload, 'id'), false);
    const alert = h.view.root.findByProps({ role: 'alert' });
    assert.ok(text(alert).includes('Enregistrement impossible. Vérifiez les champs et réessayez.'));
    assert.ok(!text(alert).includes(message));
    assert.equal(h.calls.refresh, 0);
    const dismiss = alert.findByProps({ 'aria-label': 'Fermer l’erreur du produit' });
    await act(async () => dismiss.props.onClick());
    assert.equal(h.view.root.findAllByProps({ role: 'alert' }).length, 0);
    assert.equal(h.input('product-name').props.value, 'Écharpe modifiée');
    assert.equal(h.input('product-price').props.value, '42.50');
  } finally { h.stop(); }
});

test('catalog names and categories are searchable in desktop and mobile views without exposing internal UUID', async () => {
  const h = mount({ products: [product, { ...product, id: 'other-id', name: 'Lampe', category: 'Home' }] });
  try {
    const table = h.view.root.findByType('table');
    const cards = h.view.root.findByProps({ 'aria-label': 'Liste des produits' });
    assert.ok(text(table).includes('Écharpe'));
    assert.ok(text(cards).includes('Écharpe'));
    assert.equal(h.text().includes('internal-uuid-product'), false);
    assert.equal(h.text().includes('SKU'), false);
    await act(async () => { h.view.root.findByProps({ 'aria-label': 'Rechercher un produit' }).props.onChange({ target: { value: 'fashion' } }); });
    assert.ok(h.text().includes('Écharpe'));
    assert.ok(!h.text().includes('Lampe'));
  } finally { h.stop(); }
});
