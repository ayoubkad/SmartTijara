const { test } = require('node:test');
const assert = require('node:assert/strict');
const React = require('react');
const { act, create } = require('react-test-renderer');
const load = require('./load-typescript.cjs');
const text = node => Array.isArray(node) ? node.map(text).join('') : typeof node === 'string' || typeof node === 'number' ? String(node) : (node?.children ?? []).map(text).join('');

test('catalog cache, placeholders and open forms follow the seller session, including before effect reset', async () => {
  let session = { sellerId: 'seller-A', generation: 1, token: 'token-A' };
  const pages = new Map([['seller-A', {
    content: [{ id: 'product-A', name: 'Catalogue privé A', price: 10, stockQuantity: 2 }],
    number: 0, size: 20, totalElements: 1, totalPages: 1, last: true,
  }]]);
  let config;
  let reads = 0;
  const client = { invalidateQueries: async () => {} };
  const { default: Page } = load('app/dashboard/products/page.tsx', {
    '@/lib/api': { __esModule: true, default: { get: async () => { reads++; return { data: pages.get(session.sellerId) }; } }, authStorage: { isCurrentSession: snapshot => snapshot.generation === session.generation && snapshot.sellerId === session.sellerId } },
    '@/hooks/useAuthSession': { useAuthSession: () => session },
    '@/hooks/useDialogFocus': { useDialogFocus() {} },
    '@/lib/productImport': {},
    './components/ProductCsvImportDialog': { ProductCsvImportDialog: () => React.createElement('p', null, 'Import ouvert') },
    './components/ProductMobileCards': { ProductMobileCards: () => null },
    '@/components/ui/commerce': load('components/ui/commerce.tsx'),
    '@/components/ui/dashboard-glyph': load('components/ui/dashboard-glyph.tsx'),
    '@tanstack/react-query': {
      useQuery: next => { config = next; const data = pages.get(next.queryKey[1]); return { data, isLoading: !data, isFetching: false, isError: false }; },
      useQueryClient: () => client,
    },
    '@/components/EmptyState': { EmptyState: () => null },
    'next/image': () => null,
  }, { window: { location: { search: '' } }, URLSearchParams });
  let view;
  act(() => { view = create(React.createElement(Page)); });
  try {
    const oldConfig = config;
    assert.deepEqual([...oldConfig.queryKey], ['products', 'seller-A', 1, 0]);
    assert.ok(text(view.toJSON()).includes('Catalogue privé A'));
    const buttons = () => view.root.findAllByType('button');
    const importButton = buttons().find(button => text(button.props.children).trim() === 'Import groupé');
    act(() => importButton.props.onClick());
    assert.ok(text(view.toJSON()).includes('Import ouvert'));
    act(() => view.root.findByProps({ placeholder: 'Rechercher un produit…' }).props.onChange({ target: { value: 'Catalogue privé A' } }));
    session = { sellerId: 'seller-B', generation: 2, token: 'token-B' };
    // Even before React receives the identity event, the stale query must not
    // read using the new credentials or populate the old seller's cache.
    await assert.rejects(oldConfig.queryFn({ signal: undefined }), /Session changed/);
    assert.equal(reads, 0);
    act(() => view.update(React.createElement(Page)));
    assert.deepEqual([...config.queryKey], ['products', 'seller-B', 2, 0]);
    assert.equal(config.placeholderData(pages.get('seller-A'), { queryKey: oldConfig.queryKey }), undefined);
    assert.ok(!text(view.toJSON()).includes('Catalogue privé A'));
    assert.ok(!text(view.toJSON()).includes('Import ouvert'));
    pages.set('seller-B', { ...pages.get('seller-A'), content: [{ id: 'product-B', name: 'Catalogue B', price: 20, stockQuantity: 1 }] });
    act(() => view.update(React.createElement(Page)));
    assert.ok(text(view.toJSON()).includes('Catalogue B'));
    assert.equal(view.root.findByProps({ placeholder: 'Rechercher un produit…' }).props.value, '');
    assert.equal(config.placeholderData(pages.get('seller-B'), { queryKey: ['products', 'seller-B', 2, 0] }), pages.get('seller-B'));
  } finally { act(() => view.unmount()); }
});
