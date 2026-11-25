'use client';

import React from 'react';
import { AlertCircle, Download, Plus, UploadCloud, X } from 'lucide-react';
import { Button, PageHeader } from '@/components/ui/commerce';
import { ProductsSkeleton } from '@/components/skeletons/ProductsSkeleton';
import { ProductMobileCards } from './components/ProductMobileCards';
import { ProductCsvImportDialog } from './components/ProductCsvImportDialog';
import { ProductFormModal } from './components/ProductFormModal';
import { ProductsCatalogView, ProductsStatsStrip } from './components/ProductsCatalogView';
import { useProductsCatalog } from './hooks/useProductsCatalog';

function ProductsErrorBanner(props: {
  pageError: string;
  isQueryError: boolean;
  isFetching: boolean;
  onRetry: () => void;
  onDismiss: () => void;
  t: (key: string) => string;
}) {
  return (
    <div role="alert" className="flex flex-wrap items-center gap-3 rounded-lg border border-destructive/20 bg-[hsl(var(--dash-red-soft))] px-4 py-3">
      <AlertCircle className="h-5 w-5 shrink-0 text-destructive" />
      <p className="flex-1 text-sm font-medium text-destructive">{props.t(props.pageError)}</p>
      {props.isQueryError ? (
        <button onClick={props.onRetry} disabled={props.isFetching} className="text-sm font-semibold text-destructive disabled:opacity-50">
          {props.isFetching ? props.t('products.actions.loading') : props.t('products.actions.retry')}
        </button>
      ) : (
        <button onClick={props.onDismiss} aria-label={props.t('products.actions.dismissError')} className="text-destructive transition-colors hover:text-destructive">
          <X className="h-4 w-4" />
        </button>
      )}
    </div>
  );
}

export default function ProductsPage() {
  const catalog = useProductsCatalog();
  const { t } = catalog;

  if (catalog.isInitialLoading) {
    return <ProductsSkeleton />;
  }

  return (
    <div className="ui-page commerce-products-page">
      {catalog.pageError && (
        <ProductsErrorBanner
          pageError={catalog.pageError}
          isQueryError={catalog.productsQuery.isError}
          isFetching={catalog.productsQuery.isFetching}
          onRetry={() => { catalog.setError(null); void catalog.productsQuery.refetch(); }}
          onDismiss={() => catalog.setError(null)}
          t={t}
        />
      )}

      <PageHeader
        title={t('products.title')}
        description={t('products.description')}
        actions={
          <div className="flex flex-wrap items-center gap-3">
            <Button onClick={catalog.exportToCSV} disabled={catalog.filteredProducts.length === 0} variant="secondary" title={t('products.actions.exportTitle')}>
              <Download className="h-4 w-4" /> {t('products.actions.export')}
            </Button>
            <Button onClick={() => catalog.setIsImportModalOpen(true)} variant="secondary">
              <UploadCloud className="h-4 w-4" /> {t('products.actions.import')}
            </Button>
            <Button onClick={catalog.openAddModal} variant="primary">
              <Plus className="h-5 w-5" /> {t('products.actions.new')}
            </Button>
          </div>
        }
      />

      <ProductsStatsStrip stats={catalog.stats} />

      <ProductsCatalogView
        products={catalog.products}
        filteredProducts={catalog.filteredProducts}
        stats={catalog.stats}
        searchQuery={catalog.searchQuery}
        onSearchChange={catalog.setSearchQuery}
        stockFilter={catalog.stockFilter}
        onStockFilterChange={catalog.setStockFilter}
        sortBy={catalog.sortBy}
        onSortChange={catalog.setSortBy}
        onResetFilters={catalog.resetFilters}
        onOpenAdd={catalog.openAddModal}
        isError={catalog.productsQuery.isError}
        isFetching={catalog.productsQuery.isFetching}
        isLastPage={Boolean(catalog.productsQuery.data?.last)}
        currentPage={catalog.currentPage}
        totalPages={catalog.totalPages}
        totalElements={catalog.totalElements}
        onPrevPage={() => catalog.setProductPage((page) => Math.max(0, page - 1))}
        onNextPage={() => catalog.setProductPage((page) => page + 1)}
        inlineStockId={catalog.inlineStockId}
        inlineStockValue={catalog.inlineStockValue}
        isSavingInlineStock={catalog.isSavingInlineStock}
        onStartInlineStockEdit={catalog.startInlineStockEdit}
        onInlineStockValueChange={catalog.setInlineStockValue}
        onCancelInlineStockEdit={catalog.cancelInlineStockEdit}
        onCommitInlineStock={(product) => { void catalog.commitInlineStock(product); }}
        onEdit={catalog.openEditModal}
        onDelete={(id) => { void catalog.handleDelete(id); }}
        mobileCardsNode={
          <ProductMobileCards
            products={catalog.filteredProducts}
            onEdit={catalog.openEditModal}
            onDelete={(id) => { void catalog.handleDelete(id); }}
          />
        }
      />

      <ProductFormModal
        isOpen={catalog.isModalOpen}
        editingProductId={catalog.editingProductId}
        isSubmitting={catalog.isSubmitting}
        modalError={catalog.modalError}
        formData={catalog.formData}
        imagePreview={catalog.imagePreview}
        onClose={catalog.closeModal}
        onDismissError={() => catalog.setModalError(null)}
        onImageChange={catalog.handleImageChange}
        onInputChange={catalog.handleInputChange}
        editingProduct={catalog.products.find((product) => product.id === catalog.editingProductId) ?? null}
        onSubmit={(media, onProgress) => catalog.handleSubmit(media, onProgress)}
      />

      {catalog.isImportModalOpen && (
        <ProductCsvImportDialog
          onClose={() => catalog.setIsImportModalOpen(false)}
          onImported={async () => { catalog.setProductPage(0); await catalog.invalidateProducts(); }}
        />
      )}
    </div>
  );
}
