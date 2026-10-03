const { test } = require('node:test');
const assert = require('node:assert/strict');
const React = require('react');
const { act, create } = require('react-test-renderer');
const loadTypescript = require('./load-typescript.cjs');

test('failed catalog offers a real retry instead of claiming the catalog is empty', () => {
  let retries = 0;
  let query = {
    isLoading: false, isFetching: false, isError: true,
    error: new Error('Network failure'), data: undefined,
    refetch: () => { retries++; },
  };
  const client = { prefetchQuery: () => {}, invalidateQueries: () => {} };
  const { default: ProductsPage } = loadTypescript('app/dashboard/products/page.tsx', {
    '@/lib/api': {},
    '@/hooks/useAuthSession': { useAuthSession: () => ({ sellerId: 'seller-one', generation: 1, token: 'token-one' }) },
    '@/lib/productImport': {},
    './components/ProductCsvImportDialog': { ProductCsvImportDialog: () => null },
    '@/hooks/useDialogFocus': loadTypescript('hooks/useDialogFocus.ts'),
    '@/components/ui/commerce': loadTypescript('components/ui/commerce.tsx'),
    '@/components/ui/dashboard-glyph': loadTypescript('components/ui/dashboard-glyph.tsx'),
    './components/ProductMobileCards': loadTypescript('app/dashboard/products/components/ProductMobileCards.tsx', {
      '@/components/ui/action-menu': loadTypescript('components/ui/action-menu.tsx'),
      '@/components/ui/commerce': loadTypescript('components/ui/commerce.tsx'),
      '@/components/ui/dashboard-glyph': loadTypescript('components/ui/dashboard-glyph.tsx'),
      'next/image': () => null,
    }),
    '@tanstack/react-query': { useQuery: () => query, useQueryClient: () => client },
    '@/components/EmptyState': { EmptyState: ({ title }) => React.createElement('p', null, title) },
    'next/image': () => null,
  }, { URLSearchParams, window: { location: { search: '' } } });
  let renderer;
  try {
    act(() => { renderer = create(React.createElement(ProductsPage)); });
    const errorView = JSON.stringify(renderer.toJSON());
    assert.ok(errorView.includes('temporairement indisponible'));
    assert.ok(!errorView.includes('Aucun produit trouvé'));
    const retryButton = renderer.root.findAllByType('button').find(b => b.props.children === 'Réessayer');
    assert.ok(retryButton);
    act(() => retryButton.props.onClick());
    assert.equal(retries, 1);
    query = {
      ...query, isError: false, error: null,
      data: { content: [{ id: 'p1', name: 'Produit retrouvé', price: 10, stockQuantity: 2 }],
        number: 0, size: 20, totalElements: 1, totalPages: 1, last: true },
    };
    act(() => renderer.update(React.createElement(ProductsPage)));
    const recoveredView = JSON.stringify(renderer.toJSON());
    assert.ok(recoveredView.includes('Produit retrouvé'));
    assert.ok(!recoveredView.includes('temporairement indisponible'));
  } finally { act(() => renderer?.unmount()); }
});
