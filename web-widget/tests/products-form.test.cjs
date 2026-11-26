const { test } = require('node:test');
const assert = require('node:assert/strict');
const React = require('react');
const { act, create } = require('react-test-renderer');
const load = require('./load-typescript.cjs');

const text = node => Array.isArray(node) ? node.map(text).join('') : typeof node === 'string' || typeof node === 'number' ? String(node) : (node?.children ?? []).map(text).join('');

function mount({ products = [], save = async () => ({ data: {} }), failProduct = false, slowInvalidate = false } = {}) {
  const session = { sellerId: 'seller-one', generation: 1, token: 'token-one' };
  const calls = { post: [], put: [], refresh: 0, setQueryData: [], signature: [], product: [], discard: [] };
  if (typeof URL.createObjectURL !== 'function') URL.createObjectURL = () => `blob:local-${calls.signature.length}`;
  if (typeof URL.revokeObjectURL !== 'function') URL.revokeObjectURL = () => {};
  class FakeXHR { constructor() { this.upload = {}; this.status = 200; this.responseText = ''; } open() {} send() { this.onload?.(); } }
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
  let releaseInvalidate;
  const { default: Page } = load('app/dashboard/products/page.tsx', {
    '@/lib/api': { __esModule: true, default: {
      post: (...args) => { calls.post.push(args); return save(...args); },
      put: (...args) => { calls.put.push(args); return save(...args); },
    }, authStorage: { isCurrentSession: original => original.generation === session.generation && original.sellerId === session.sellerId },
    longRunningApi: {
      post: async (url, body) => {
        if (String(url).includes('/media/signatures')) {
          calls.signature.push([url, body]);
          return {
            data: {
              signatures: body.items.map((item, index) => ({
                cloudName: 'demo', apiKey: 'key', timestamp: 1, signature: 'sig',
                folder: 'smarttijara/products/seller',
                publicId: `smarttijara/products/seller/newfile0${index + 1}`,
                resourceType: item.mediaType,
                allowedFormats: ['png'], eager: 'f_jpg', maxFileSizeBytes: 1000,
              })),
            },
          };
        }
        calls.product.push([url, body]);
        if (failProduct) throw new Error('save failed');
        return save(url, body);
      },
      put: async (url, body) => { calls.product.push([url, body]); return save(url, body); },
      delete: async (url, config) => { calls.discard.push({ url, publicId: config?.params?.publicId }); },
    } },
    '@/hooks/useAuthSession': { useAuthSession: () => session },
    '@/hooks/useDialogFocus': { useDialogFocus() {} },
    '@/lib/productImport': {},
    './components/ProductCsvImportDialog': { ProductCsvImportDialog: () => null },
    './components/ProductMobileCards': { ProductMobileCards: mobile },
    '@/components/ui/commerce': commerce,
    '@/components/ui/dashboard-glyph': glyph,
    '@tanstack/react-query': {
      useQuery: () => ({ data: { content: products, number: 0, totalElements: products.length, totalPages: 1 }, isLoading: false, isError: false, isFetching: false }),
      useQueryClient: () => ({
        setQueryData: (key, updater) => {
          const prev = { content: products, number: 0, size: 20, totalElements: products.length, totalPages: 1, last: true };
          calls.setQueryData.push({ key, next: updater(prev) });
        },
        invalidateQueries: () => {
          calls.refresh++;
          if (slowInvalidate) return new Promise((resolve) => { releaseInvalidate = resolve; });
          return Promise.resolve();
        },
      }),
    },
    '@/components/EmptyState': { EmptyState: () => null },
    'next/image': () => null,
  }, { window, URL, URLSearchParams, Blob, FormData, File, XMLHttpRequest: FakeXHR });
  let view;
  act(() => { view = create(React.createElement(Page)); });
  const button = label => view.root.findAllByType('button').find(node => text(node.props.children).trim() === label);
  return {
    view, calls, button,
    resolveInvalidate: () => releaseInvalidate?.(),
    text: () => text(view.toJSON()),
    input: id => view.root.findByProps({ id }),
    change: (id, value) => act(() => { const input = view.root.findByProps({ id }); input.props.onChange({ target: { name: input.props.name, value } }); }),
    click: async label => { await act(async () => { await button(label).props.onClick(); }); },
    fileInput: (kind) => view.root.findAllByType('input').find((node) => String(node.props.accept || '').includes(kind)),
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
    const payload = h.calls.post[0][1];
    assert.equal(payload instanceof FormData, false);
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
    const payload = h.calls.put[0][1];
    assert.equal(payload instanceof FormData, false);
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

test('selecting and removing a product image does not upload until save', async () => {
  const h = mount();
  try {
    await h.click('Nouveau produit');
    const file = new File([new Uint8Array(8)], 'scarf.png', { type: 'image/png' });
    await act(async () => { h.fileInput('image').props.onChange({ target: { files: [file], value: '' } }); });
    assert.equal(h.calls.signature.length, 0);
    assert.equal(h.calls.product.length, 0);
    const remove = h.view.root.findByProps({ 'aria-label': 'Retirer' });
    await act(async () => remove.props.onClick());
    assert.equal(h.calls.signature.length, 0);
    h.change('product-name', 'Écharpe'); h.change('product-price', '50'); h.change('product-stock', '1');
    await act(async () => { h.fileInput('image').props.onChange({ target: { files: [file], value: '' } }); });
    assert.equal(h.calls.signature.length, 0);
    await h.click('Créer le produit');
    assert.equal(h.calls.signature.length, 1);
    assert.equal(h.calls.signature[0][0], '/api/products/media/signatures');
    assert.equal(h.calls.product.length, 1);
    assert.equal(h.calls.product[0][1].media[0].publicId, 'smarttijara/products/seller/newfile01');
    assert.equal(h.calls.product[0][1].media[0].isCover, true);
    assert.equal(h.calls.post.length, 0);
  } finally { h.stop(); }
});

test('save updates React Query cache via setQueryData and closes modal before background invalidation completes', async () => {
  const createdProduct = { id: 'created-1', name: 'Caftan', price: 320, stockQuantity: 5, category: 'Fashion', description: 'Broderie' };
  const h = mount({
    products: [product],
    slowInvalidate: true,
    save: async () => ({ data: createdProduct }),
  });
  try {
    await h.click('Nouveau produit');
    assert.equal(h.view.root.findAllByProps({ role: 'dialog' }).length, 1);
    h.change('product-name', 'Caftan'); h.change('product-price', '320'); h.change('product-stock', '5');
    await h.click('Créer le produit');
    assert.equal(h.view.root.findAllByProps({ role: 'dialog' }).length, 0);
    assert.equal(h.calls.setQueryData.length, 1);
    assert.equal(h.calls.setQueryData[0].next.content[0].id, 'created-1');
    assert.equal(h.calls.refresh, 1);
    h.resolveInvalidate();
  } finally { h.stop(); }
});

test('a failed product save deletes the staged upload and keeps the form', async () => {
  const h = mount({ failProduct: true });
  try {
    await h.click('Nouveau produit');
    h.change('product-name', 'Écharpe'); h.change('product-price', '50'); h.change('product-stock', '1');
    const file = new File([new Uint8Array(8)], 'scarf.png', { type: 'image/png' });
    await act(async () => { h.fileInput('image').props.onChange({ target: { files: [file], value: '' } }); });
    await h.click('Créer le produit');
    assert.equal(h.calls.discard.length, 1);
    assert.equal(h.calls.discard[0].publicId, 'smarttijara/products/seller/newfile01');
    assert.ok(h.text().includes('Enregistrement impossible'));
    assert.equal(h.input('product-name').props.value, 'Écharpe');
    assert.equal(h.calls.refresh, 0);
  } finally { h.stop(); }
});

test('a 400 product validation message is shown in the modal', async () => {
  const h = mount({
    save: async () => { throw { response: { status: 400, data: { message: 'Video duration must be greater than 0 and at most 25 seconds.', detail: 'MEDIA_DURATION_INVALID' } } }; },
  });
  try {
    await h.click('Nouveau produit');
    h.change('product-name', 'Écharpe'); h.change('product-price', '50'); h.change('product-stock', '1');
    const file = new File([new Uint8Array(8)], 'clip.mp4', { type: 'video/mp4' });
    const video = { preload: '', duration: 12 };
    Object.defineProperty(video, 'src', { set() { video.onloadedmetadata?.(); } });
    await act(async () => { await h.fileInput('video').props.onChange({ target: { files: [file], value: '' } }); });
    await h.click('Créer le produit');
    assert.ok(h.text().includes('Video duration must be greater than 0 and at most 25 seconds.'));
    assert.equal(h.input('product-name').props.value, 'Écharpe');
  } finally { h.stop(); }
});

test('inline stock edit sends JSON PUT instead of FormData and updates React Query cache', async () => {
  const updated = { ...product, stockQuantity: 9 };
  const h = mount({
    products: [product],
    save: async () => ({ data: updated }),
  });
  try {
    const stockBtn = h.view.root.findByProps({ 'aria-label': `Modifier le stock de ${product.name}` });
    await act(async () => stockBtn.props.onClick());
    const stockInput = h.view.root.findByProps({ 'aria-label': `Modifier le stock de ${product.name}` });
    await act(async () => stockInput.props.onChange({ target: { value: '9' } }));
    const saveBtn = h.view.root.findByProps({ 'aria-label': 'Enregistrer' });
    await act(async () => { await saveBtn.props.onClick(); });
    assert.equal(h.calls.put.length, 1);
    assert.equal(h.calls.put[0][0], `/api/products/${product.id}`);
    assert.equal(h.calls.put[0][1] instanceof FormData, false);
    assert.equal(h.calls.put[0][1].stockQuantity, 9);
    assert.equal(h.calls.setQueryData.length, 1);
    assert.equal(h.calls.setQueryData[0].next.content[0].stockQuantity, 9);
  } finally { h.stop(); }
});
