'use client';

import React from 'react';
import Image from 'next/image';
import { Check, Loader2, Package, Pencil, Plus, Search, Trash2, X } from 'lucide-react';
import { Badge, Select, Table } from '@/components/ui/commerce';
import { DashboardGlyph } from '@/components/ui/dashboard-glyph';
import { EmptyState } from '@/components/EmptyState';
import { useI18n } from '@/lib/i18n';
import { cloudinarySquareThumbLoader, toCloudinaryImageUrl } from '@/lib/cloudinaryUrl';
import type { Product } from '../types';
import { productCategoryLabel } from '../utils';
import type { ProductCatalogStats, ProductSort, StockFilter } from '../hooks/useProductsCatalog';

function FormattedMadValue({ value }: { value: number }) {
  const { locale } = useI18n();
  const parts = new Intl.NumberFormat(locale === 'ar' ? 'ar-MA' : 'fr-MA', {
    style: 'currency',
    currency: 'MAD',
    minimumFractionDigits: 2,
    maximumFractionDigits: 2,
  }).formatToParts(value || 0);

  return (
    <p className="mt-2 whitespace-nowrap tabular-nums leading-tight">
      <bdi>
        {parts.map((part, idx) => (
          <span
            key={idx}
            className={
              part.type === 'integer' || part.type === 'group'
                ? 'text-2xl sm:text-3xl font-bold tracking-tight text-foreground'
                : 'text-base font-semibold text-slate-500 dark:text-slate-300'
            }
          >
            {part.value}
          </span>
        ))}
      </bdi>
    </p>
  );
}

export function ProductsStatsStrip({ stats }: { stats: ProductCatalogStats }) {
  const { t, formatNumber } = useI18n();
  const inStockSubtitle = stats.lowStock > 0
    ? t('products.stats.inStockWithLow', { low: formatNumber(stats.lowStock) })
    : t('products.stats.thisPage');

  return (
    <div className="commerce-catalog-summary">
      <div className="stat-card">
        <div className="flex items-start justify-between">
          <div>
            <p className="text-sm font-medium text-muted-foreground">{t('products.stats.totalTitle')}</p>
            <p className="commerce-catalog-summary__value">{formatNumber(stats.total)}</p>
          </div>
          <span className="commerce-icon-tile" data-tone="neutral"><DashboardGlyph name="catalog" /></span>
        </div>
        <p className="mt-2 text-xs text-muted-foreground">{t('products.stats.allCatalog')}</p>
      </div>
      <div className="stat-card">
        <div className="flex items-start justify-between">
          <div>
            <p className="text-sm font-medium text-muted-foreground">{t('products.stats.inStockPageTitle')}</p>
            <p className="commerce-catalog-summary__value">{formatNumber(stats.inStock)}</p>
          </div>
          <span className="commerce-icon-tile" data-tone="neutral"><DashboardGlyph name="stock" /></span>
        </div>
        <p className="mt-2 text-xs text-muted-foreground">{inStockSubtitle}</p>
      </div>
      <div className="stat-card">
        <div className="flex items-start justify-between">
          <div>
            <p className="text-sm font-medium text-muted-foreground">{t('products.stats.outOfStockPageTitle')}</p>
            <p className="commerce-catalog-summary__value">{formatNumber(stats.outOfStock)}</p>
          </div>
          <span className="commerce-icon-tile" data-tone="danger"><DashboardGlyph name="alert" /></span>
        </div>
        <p className="mt-2 text-xs text-muted-foreground">{t('products.stats.thisPage')}</p>
      </div>
      <div className="stat-card">
        <div className="flex items-start justify-between">
          <div className="min-w-0">
            <p className="text-sm font-medium text-muted-foreground">{t('products.stats.valuePageTitle')}</p>
            <FormattedMadValue value={stats.totalValue} />
          </div>
          <span className="commerce-icon-tile" data-tone="neutral"><DashboardGlyph name="revenue" /></span>
        </div>
        <p className="mt-2 text-xs text-muted-foreground">{t('products.stats.pageValue')}</p>
      </div>
    </div>
  );
}

function ProductsToolbar(props: {
  searchQuery: string;
  onSearchChange: (value: string) => void;
  isFetching: boolean;
  sortBy: ProductSort;
  onSortChange: (sort: ProductSort) => void;
  stockFilter: StockFilter;
  onStockFilterChange: (filter: StockFilter) => void;
  productsCount: number;
  stats: ProductCatalogStats;
}) {
  const { t, formatNumber } = useI18n();
  const chips = [
    { value: 'ALL', label: t('products.filters.all'), count: props.productsCount },
    { value: 'IN_STOCK', label: t('products.stock.availableHealthy'), count: Math.max(0, props.stats.inStock - props.stats.lowStock) },
    { value: 'LOW_STOCK', label: t('products.stock.low'), count: props.stats.lowStock },
    { value: 'OUT_OF_STOCK', label: t('products.stock.shortOut'), count: props.stats.outOfStock },
  ] as const;

  return (
    <div className="commerce-product-toolbar flex flex-col gap-3 border-b border-border p-4 sm:p-5">
      <div className="flex flex-col items-center justify-between gap-3 sm:flex-row">
        <div className="relative w-full sm:w-80">
          <Search className="pointer-events-none absolute start-3.5 top-1/2 h-4 w-4 -translate-y-1/2 text-muted-foreground" />
          <input
            type="text"
            aria-label={t('products.search.label')}
            placeholder={t('products.search.placeholder')}
            value={props.searchQuery}
            onChange={(e) => props.onSearchChange(e.target.value)}
            className="ui-input ps-10 h-9"
          />
          {props.searchQuery && (
            <button type="button" onClick={() => props.onSearchChange('')} aria-label={t('common.close')} className="absolute end-2 top-1/2 -translate-y-1/2 rounded p-1 text-muted-foreground hover:text-foreground">
              <X className="h-3.5 w-3.5" />
            </button>
          )}
        </div>
        <div className="flex w-full items-center justify-end gap-2 sm:w-auto">
          {props.isFetching && <Loader2 className="h-4 w-4 animate-spin text-muted-foreground" aria-label={t('products.refreshing')} />}
          <Select
            id="product-sort-by"
            value={props.sortBy}
            onValueChange={(val) => props.onSortChange(val as ProductSort)}
            ariaLabel={t('products.sort.label')}
            className="w-full sm:w-48"
            options={[
              { value: 'NAME', label: t('products.sort.name') },
              { value: 'PRICE_ASC', label: t('products.sort.priceAsc') },
              { value: 'PRICE_DESC', label: t('products.sort.priceDesc') },
              { value: 'STOCK_DESC', label: t('products.sort.stockDesc') },
            ]}
          />
        </div>
      </div>

      <p className="text-xs text-muted-foreground">{t('products.stats.thisPage')}</p>
      <div className="flex flex-wrap items-center gap-1.5" role="group" aria-label={t('products.filters.stock')}>
        {chips.map((chip) => {
          const active = props.stockFilter === chip.value;
          const chipClass = active
            ? 'border-primary/30 bg-accent text-accent-foreground font-semibold'
            : 'border-border bg-card text-muted-foreground hover:bg-muted hover:text-foreground';
          return (
            <button key={chip.value} type="button" aria-pressed={active} onClick={() => props.onStockFilterChange(chip.value)} className={`inline-flex items-center gap-1.5 rounded-full border px-3 py-1 text-xs font-medium transition-colors ${chipClass}`}>
              <span>{chip.label}</span>
              <span className="tabular-nums opacity-75">{formatNumber(chip.count)}</span>
            </button>
          );
        })}
      </div>
    </div>
  );
}

function stockBadgeDetails(stockQty: number): { tone: 'success' | 'warning' | 'danger'; labelKey: string } {
  if (stockQty === 0) return { tone: 'danger', labelKey: 'products.stock.shortOut' };
  if (stockQty <= 5) return { tone: 'warning', labelKey: 'products.stock.low' };
  return { tone: 'success', labelKey: 'products.stock.available' };
}

function stockTextColorClass(stockQty: number): string {
  if (stockQty === 0) return 'text-rose-600 dark:text-rose-400';
  if (stockQty <= 5) return 'text-amber-600 dark:text-amber-400';
  return 'text-foreground';
}

function InlineStockCell(props: {
  product: Product;
  stockQty: number;
  isEditing: boolean;
  inlineStockValue: string;
  isSavingInlineStock: boolean;
  onStartEdit: (product: Product) => void;
  onChangeValue: (val: string) => void;
  onCancel: () => void;
  onCommit: (product: Product) => void;
}) {
  const { t, formatNumber } = useI18n();
  if (!props.isEditing) {
    return (
      <button
        type="button"
        onClick={() => props.onStartEdit(props.product)}
        aria-label={t('products.inlineStock.edit', { name: props.product.name })}
        title={t('products.inlineStock.edit', { name: props.product.name })}
        className={`inline-flex items-center gap-1 rounded-md px-2 py-1 text-sm tabular-nums font-semibold hover:bg-muted transition-colors ${stockTextColorClass(props.stockQty)}`}
      >
        <span>{formatNumber(props.stockQty)}</span>
        <Pencil className="h-3 w-3 opacity-0 group-hover:opacity-60 transition-opacity" aria-hidden="true" />
      </button>
    );
  }
  return (
    <div className="inline-flex items-center justify-end gap-1" dir="ltr">
      <input
        type="number"
        min="0"
        step="1"
        autoFocus
        value={props.inlineStockValue}
        onChange={(e) => props.onChangeValue(e.target.value)}
        onKeyDown={(e) => {
          if (e.key === 'Enter') { e.preventDefault(); props.onCommit(props.product); }
          else if (e.key === 'Escape') props.onCancel();
        }}
        aria-label={t('products.inlineStock.edit', { name: props.product.name })}
        className="h-8 w-16 rounded-md border border-ring bg-card px-2 text-end text-xs font-semibold tabular-nums text-foreground focus:outline-none"
      />
      <button type="button" disabled={props.isSavingInlineStock} onClick={() => props.onCommit(props.product)} aria-label={t('products.actions.save')} className="flex h-8 w-8 items-center justify-center rounded-md bg-primary text-primary-foreground">
        {props.isSavingInlineStock ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <Check className="h-3.5 w-3.5" />}
      </button>
      <button type="button" onClick={props.onCancel} aria-label={t('products.actions.cancel')} className="flex h-8 w-8 items-center justify-center rounded-md text-muted-foreground hover:bg-muted">
        <X className="h-3.5 w-3.5" />
      </button>
    </div>
  );
}

function ProductTableRow(props: {
  product: Product;
  isEditingThisStock: boolean;
  inlineStockValue: string;
  isSavingInlineStock: boolean;
  onStartInlineStockEdit: (product: Product) => void;
  onInlineStockValueChange: (val: string) => void;
  onCancelInlineStockEdit: () => void;
  onCommitInlineStock: (product: Product) => void;
  onEdit: (product: Product) => void;
  onDelete: (id: string) => void;
}) {
  const { t, formatCurrency } = useI18n();
  const { product } = props;
  const stockQty = product.stockQuantity ?? 0;
  const badge = stockBadgeDetails(stockQty);

  return (
    <tr className="group hover:bg-slate-50/70 dark:hover:bg-white/[0.04] transition-colors">
      <td className="px-5 py-3.5">
        <div className="flex items-center gap-3">
          <div className="relative h-10 w-10 shrink-0 overflow-hidden rounded-lg bg-slate-100 ring-1 ring-border flex items-center justify-center text-slate-600 dark:bg-white/[0.06] dark:text-slate-300">
            {product.coverImageUrl ? (
              <Image
                src={toCloudinaryImageUrl(product.coverImageUrl, { width: 128, square: true })}
                loader={cloudinarySquareThumbLoader}
                alt={product.name}
                fill
                sizes="40px"
                className="object-cover"
              />
            ) : (
              <Package className="h-4.5 w-4.5" />
            )}
          </div>
          <div className="min-w-0 max-w-[260px]">
            <p dir="auto" className="break-words text-sm font-semibold text-foreground leading-snug">{product.name}</p>
            <span dir="auto" className="mt-0.5 inline-flex items-center rounded-md border border-border bg-muted/70 px-2 py-0.2 text-[13.5px] font-medium text-[var(--text-secondary)]">
              {productCategoryLabel(product.category, t)}
            </span>
            {(product.images?.length || product.video) ? (
              <span className="mt-1 block text-[12px] text-muted-foreground">{t('products.media.count', { count: (product.images?.length ?? 0) + (product.video ? 1 : 0) })}</span>
            ) : null}
          </div>
        </div>
      </td>
      <td className="px-5 py-3.5">
        <Badge tone={badge.tone}>
          <DashboardGlyph name={stockQty > 5 ? 'stock-status' : 'alert'} className="h-3.5 w-3.5 shrink-0" />
          {t(badge.labelKey)}
        </Badge>
      </td>
      <td className="px-5 py-3.5 text-end tabular-nums">
        <InlineStockCell
          product={product}
          stockQty={stockQty}
          isEditing={props.isEditingThisStock}
          inlineStockValue={props.inlineStockValue}
          isSavingInlineStock={props.isSavingInlineStock}
          onStartEdit={props.onStartInlineStockEdit}
          onChangeValue={props.onInlineStockValueChange}
          onCancel={props.onCancelInlineStockEdit}
          onCommit={props.onCommitInlineStock}
        />
      </td>
      <td className="px-5 py-3.5 text-end tabular-nums">
        <span className="whitespace-nowrap text-sm font-semibold tabular-nums text-foreground">
          <bdi>{formatCurrency(product.price || 0)}</bdi>
        </span>
      </td>
      <td className="px-5 py-3.5 text-end">
        <div className="flex justify-end items-center gap-1">
          <button onClick={() => props.onEdit(product)} className="flex h-8 w-8 items-center justify-center rounded-lg text-muted-foreground transition-colors hover:bg-muted hover:text-foreground" aria-label={t('products.actions.editNamed', { name: product.name })} title={t('products.actions.editNamed', { name: product.name })}>
            <Pencil className="h-4 w-4" />
          </button>
          <button onClick={() => props.onDelete(product.id)} className="flex h-8 w-8 items-center justify-center rounded-lg text-muted-foreground transition-colors hover:bg-destructive/10 hover:text-destructive" aria-label={t('products.actions.deleteNamed', { name: product.name })} title={t('products.actions.deleteNamed', { name: product.name })}>
            <Trash2 className="h-4 w-4" />
          </button>
        </div>
      </td>
    </tr>
  );
}

function ProductsEmptyContent(props: {
  hasProducts: boolean;
  hasFilter: boolean;
  onResetFilters: () => void;
  onOpenAdd: () => void;
}) {
  const { t } = useI18n();
  if (props.hasProducts && props.hasFilter) {
    return (
      <EmptyState
        icon={Search}
        title={t('products.empty.searchTitle')}
        description={t('products.empty.searchDescription')}
        action={{ label: t('products.filters.reset'), onClick: props.onResetFilters }}
        className="my-6 border-0 shadow-none py-10"
      />
    );
  }
  return (
    <EmptyState
      icon={Package}
      title={t('products.empty.title')}
      description={t('products.empty.description')}
      action={{ label: t('products.actions.add'), onClick: props.onOpenAdd, icon: Plus }}
      className="my-8 border-0 shadow-none py-12"
    />
  );
}

interface ProductsCatalogViewProps {
  products: Product[];
  filteredProducts: Product[];
  stats: ProductCatalogStats;
  searchQuery: string;
  onSearchChange: (value: string) => void;
  stockFilter: StockFilter;
  onStockFilterChange: (filter: StockFilter) => void;
  sortBy: ProductSort;
  onSortChange: (sort: ProductSort) => void;
  onResetFilters: () => void;
  onOpenAdd: () => void;
  isError: boolean;
  isFetching: boolean;
  isLastPage: boolean;
  currentPage: number;
  totalPages: number;
  totalElements: number;
  onPrevPage: () => void;
  onNextPage: () => void;
  inlineStockId: string | null;
  inlineStockValue: string;
  isSavingInlineStock: boolean;
  onStartInlineStockEdit: (product: Product) => void;
  onInlineStockValueChange: (val: string) => void;
  onCancelInlineStockEdit: () => void;
  onCommitInlineStock: (product: Product) => void;
  onEdit: (product: Product) => void;
  onDelete: (id: string) => void;
  mobileCardsNode: React.ReactNode;
}

export function ProductsCatalogView(props: ProductsCatalogViewProps) {
  const { t, formatNumber } = useI18n();
  const hasFilter = Boolean(props.searchQuery.trim() || props.stockFilter !== 'ALL');

  return (
    <div className="card-solid commerce-product-collection overflow-hidden rounded-xl">
      <ProductsToolbar
        searchQuery={props.searchQuery}
        onSearchChange={props.onSearchChange}
        isFetching={props.isFetching}
        sortBy={props.sortBy}
        onSortChange={props.onSortChange}
        stockFilter={props.stockFilter}
        onStockFilterChange={props.onStockFilterChange}
        productsCount={props.products.length}
        stats={props.stats}
      />

      {props.isError && props.products.length === 0 ? (
        <div role="status" className="p-12 text-center text-muted-foreground">{t('products.errors.unavailable')}</div>
      ) : props.filteredProducts.length === 0 ? (
        <ProductsEmptyContent
          hasProducts={props.products.length > 0}
          hasFilter={hasFilter}
          onResetFilters={props.onResetFilters}
          onOpenAdd={props.onOpenAdd}
        />
      ) : (
        <>
          {props.mobileCardsNode}
          <div className="commerce-product-table max-h-[620px] overflow-auto">
            <Table className="min-w-[660px]">
              <thead className="sticky top-0 z-10">
                <tr className="bg-muted/95 border-y border-border text-xs font-semibold uppercase tracking-wider text-muted-foreground backdrop-blur-xs">
                  <th scope="col" className="px-5 py-3 text-start !bg-transparent !text-xs !font-semibold !uppercase !tracking-wider !text-muted-foreground">{t('products.table.product')}</th>
                  <th scope="col" className="px-5 py-3 text-start !bg-transparent !text-xs !font-semibold !uppercase !tracking-wider !text-muted-foreground">{t('products.table.availability')}</th>
                  <th scope="col" className="px-5 py-3 text-end !bg-transparent !text-xs !font-semibold !uppercase !tracking-wider !text-muted-foreground">{t('products.field.stock')}</th>
                  <th scope="col" className="px-5 py-3 text-end !bg-transparent !text-xs !font-semibold !uppercase !tracking-wider !text-muted-foreground">{t('products.field.priceMad')}</th>
                  <th scope="col" className="px-5 py-3 text-end !bg-transparent !text-xs !font-semibold !uppercase !tracking-wider !text-muted-foreground">{t('products.table.actions')}</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-border/60">
                {props.filteredProducts.map((product) => (
                  <ProductTableRow
                    key={product.id}
                    product={product}
                    isEditingThisStock={props.inlineStockId === product.id}
                    inlineStockValue={props.inlineStockValue}
                    isSavingInlineStock={props.isSavingInlineStock}
                    onStartInlineStockEdit={props.onStartInlineStockEdit}
                    onInlineStockValueChange={props.onInlineStockValueChange}
                    onCancelInlineStockEdit={props.onCancelInlineStockEdit}
                    onCommitInlineStock={props.onCommitInlineStock}
                    onEdit={props.onEdit}
                    onDelete={props.onDelete}
                  />
                ))}
              </tbody>
            </Table>
          </div>
        </>
      )}

      {props.totalPages > 1 && (
        <div className="flex flex-col gap-3 border-t border-border px-4 py-4 sm:flex-row sm:items-center sm:justify-between sm:px-6">
          <p className="text-sm font-medium text-muted-foreground">
            {t('products.pagination', {
              page: formatNumber(props.currentPage + 1),
              pages: formatNumber(props.totalPages),
              count: formatNumber(props.totalElements),
            })}
          </p>
          <div className="flex items-center gap-2">
            <button type="button" onClick={props.onPrevPage} disabled={props.currentPage === 0 || props.isFetching} className="btn-premium px-3 py-2 disabled:cursor-not-allowed disabled:opacity-50">
              {t('products.actions.previous')}
            </button>
            <button type="button" onClick={props.onNextPage} disabled={props.isLastPage || props.isFetching} className="btn-premium px-3 py-2 disabled:cursor-not-allowed disabled:opacity-50">
              {t('products.actions.next')}
            </button>
          </div>
        </div>
      )}
    </div>
  );
}
