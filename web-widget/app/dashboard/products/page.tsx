'use client';

import { useI18n } from '@/lib/i18n';
import { PageHeader, Button, Table, Badge, GlassSurface, Select } from '@/components/ui/commerce';
import { DashboardGlyph } from '@/components/ui/dashboard-glyph';
import { ProductMobileCards } from './components/ProductMobileCards';
import { ProductCsvImportDialog } from './components/ProductCsvImportDialog';
import type { Product } from './types';
import { productCategoryLabel } from './utils';
import { useDialogFocus } from '@/hooks/useDialogFocus';
import { useAuthSession } from '@/hooks/useAuthSession';
import React, { useCallback, useDeferredValue, useEffect, useMemo, useRef, useState } from 'react';
import { AxiosError, CanceledError } from 'axios';
import api, { authStorage, type SessionSnapshot } from '@/lib/api';
import { buildProductsExportCsv, downloadCsvBlob } from '@/lib/productImport';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import {
  Plus,
  Package,
  Loader2,
  AlertCircle,
  Search,
  Pencil,
  X,
  UploadCloud,
  Trash2,
  Download,
  Banknote,
  Check,
  ChevronDown,
} from 'lucide-react';
import Image from 'next/image';
import { EmptyState } from '@/components/EmptyState';
import { ProductsSkeleton } from '@/components/skeletons/ProductsSkeleton';
import { toastSuccess, toastError } from '@/lib/appToast';

interface PageResponse<T> {
  content: T[];
  number: number;
  size: number;
  totalElements: number;
  totalPages: number;
  last: boolean;
}

const PRODUCT_QUERY_KEY = ['products'] as const;
const PRODUCTS_PAGE_SIZE = 20;
const PRODUCT_STALE_TIME_MS = 10 * 60 * 1000;
type StockFilter = 'ALL' | 'IN_STOCK' | 'LOW_STOCK' | 'OUT_OF_STOCK';
type ProductSort = 'NAME' | 'PRICE_ASC' | 'PRICE_DESC' | 'STOCK_DESC';

function getAxiosErrorMessage(_error: unknown, fallback: string): string {
  // Unknown server prose is not a localized UI contract. Preserve a safe frontend message.
  return fallback;
}

async function fetchProductsPage(page: number, signal?: AbortSignal, identity?: SessionSnapshot): Promise<PageResponse<Product>> {
  if (identity && !authStorage.isCurrentSession(identity)) throw new CanceledError('Session changed');
  const response = await api.get<PageResponse<Product>>('/api/products', {
    params: { page, size: PRODUCTS_PAGE_SIZE },
    signal,
  });
  if (identity && !authStorage.isCurrentSession(identity)) throw new CanceledError('Session changed');
  return response.data;
}

export default function ProductsPage() {
  const { t, locale, formatNumber, formatCurrency } = useI18n();
  const session = useAuthSession();
  const queryClient = useQueryClient();
  const [productPage, setProductPage] = useState(0);
  const [error, setError] = useState<string | null>(null);
  const [modalError, setModalError] = useState<string | null>(null);
  const [isModalOpen, setIsModalOpen] = useState<boolean>(false);
  const [isSubmitting, setIsSubmitting] = useState<boolean>(false);
  const [editingProductId, setEditingProductId] = useState<string | null>(null);
  const [formData, setFormData] = useState({
    name: '',
    description: '',
    price: '',
    category: 'General',
    stockQuantity: '',
  });
  const [selectedImage, setSelectedImage] = useState<File | null>(null);
  const [imagePreview, setImagePreview] = useState<string | null>(null);
  const [searchQuery, setSearchQuery] = useState('');
  const [stockFilter, setStockFilter] = useState<StockFilter>('ALL');
  const [sortBy, setSortBy] = useState<ProductSort>('NAME');
  const [isImportModalOpen, setIsImportModalOpen] = useState<boolean>(false);
  const [inlineStockId, setInlineStockId] = useState<string | null>(null);
  const [inlineStockValue, setInlineStockValue] = useState<string>('');
  const [isSavingInlineStock, setIsSavingInlineStock] = useState<boolean>(false);

  useDialogFocus('product-modal-title', isModalOpen);

  const productsQuery = useQuery({
    queryKey: [...PRODUCT_QUERY_KEY, session.sellerId, session.generation, productPage],
    queryFn: ({ signal }) => fetchProductsPage(productPage, signal, session),
    enabled: Boolean(session.sellerId),
    placeholderData: (previous, previousQuery) => previousQuery?.queryKey[1] === session.sellerId
      && previousQuery.queryKey[2] === session.generation ? previous : undefined,
    staleTime: PRODUCT_STALE_TIME_MS,
  });

  const products = useMemo(() => productsQuery.data?.content ?? [], [productsQuery.data?.content]);
  const currentPage = productsQuery.data?.number ?? productPage;
  const totalPages = productsQuery.data?.totalPages ?? 0;
  const totalElements = productsQuery.data?.totalElements ?? products.length;
  const hasLoadedOnceRef = useRef(Boolean(productsQuery.data));
  if (productsQuery.data !== undefined || productsQuery.isError) {
    hasLoadedOnceRef.current = true;
  }
  const isInitialLoading = !hasLoadedOnceRef.current && productsQuery.isLoading && !productsQuery.data;
  const pageError = error || (productsQuery.isError
    ? getAxiosErrorMessage(productsQuery.error, 'products.errors.load')
    : null);

  const invalidateProducts = useCallback(async () => {
    await queryClient.invalidateQueries({ queryKey: [...PRODUCT_QUERY_KEY, session.sellerId, session.generation] });
  }, [queryClient, session.sellerId, session.generation]);

  useEffect(() => {
    hasLoadedOnceRef.current = false;
    setProductPage(0);
    setSearchQuery('');
    setStockFilter('ALL');
    setSortBy('NAME');
    setIsImportModalOpen(false);
    setIsModalOpen(false);
    setEditingProductId(null);
    setFormData({ name: '', description: '', price: '', category: 'General', stockQuantity: '' });
    setSelectedImage(null);
    setImagePreview(null);
    setError(null);
    setModalError(null);
    setIsSubmitting(false);
  }, [session.generation]);

  const stats = useMemo(() => {
    const total = totalElements;
    const inStock = products.filter(p => p.stockQuantity > 0).length;
    const lowStock = products.filter(p => p.stockQuantity > 0 && p.stockQuantity <= 5).length;
    const outOfStock = products.length - inStock;
    const totalValue = products.reduce((acc, p) => acc + (p.price * p.stockQuantity), 0);
    return { total, inStock, lowStock, outOfStock, totalValue };
  }, [products, totalElements]);

  const deferredSearchQuery = useDeferredValue(searchQuery);

  const filteredProducts = useMemo(() => {
    const normalizedSearch = deferredSearchQuery.trim().toLocaleLowerCase();
    const matchingProducts = products.filter((product) => {
      const matchesSearch = !normalizedSearch
        || product.name.toLocaleLowerCase().includes(normalizedSearch)
        || product.id.toLocaleLowerCase().includes(normalizedSearch)
        || (product.category ?? '').toLocaleLowerCase().includes(normalizedSearch);
      const qty = product.stockQuantity ?? 0;
      const matchesStock = stockFilter === 'ALL'
        || (stockFilter === 'IN_STOCK'
          ? qty > 5
          : stockFilter === 'LOW_STOCK'
            ? qty > 0 && qty <= 5
            : qty === 0);

      return matchesSearch && matchesStock;
    });

    return [...matchingProducts].sort((left, right) => {
      if (sortBy === 'PRICE_ASC') return left.price - right.price;
      if (sortBy === 'PRICE_DESC') return right.price - left.price;
      if (sortBy === 'STOCK_DESC') return right.stockQuantity - left.stockQuantity;
      return left.name.localeCompare(right.name);
    });
  }, [deferredSearchQuery, products, sortBy, stockFilter]);

  const exportToCSV = useCallback(() => {
    if (!authStorage.isCurrentSession(session)) return;
    if (filteredProducts.length === 0) return;
    downloadCsvBlob(new Blob([buildProductsExportCsv(filteredProducts)], { type: 'text/csv;charset=utf-8;' }), 'products_export.csv');
  }, [filteredProducts, session]);

  const handleInputChange = useCallback((e: React.ChangeEvent<HTMLInputElement | HTMLTextAreaElement | HTMLSelectElement>) => {
    const { name, value } = e.target;
    setFormData((prev) => ({ ...prev, [name]: value }));
  }, []);

  const handleImageChange = useCallback((e: React.ChangeEvent<HTMLInputElement>) => {
    if (!authStorage.isCurrentSession(session)) return;
    if (e.target.files && e.target.files[0]) {
      const file = e.target.files[0];
      setSelectedImage(file);
      const reader = new FileReader();
      reader.onloadend = () => {
        if (authStorage.isCurrentSession(session)) setImagePreview(reader.result as string);
      };
      reader.readAsDataURL(file);
    }
  }, [session]);

  const handleDelete = async (productId: string) => {
    if (!authStorage.isCurrentSession(session)) return;
    if (!confirm(t('products.actions.deleteConfirm'))) {
      return;
    }
    if (!authStorage.isCurrentSession(session)) return;
    try {
      await api.delete(`/api/products/${productId}`);
      if (!authStorage.isCurrentSession(session)) return;
      await invalidateProducts();
    } catch (err) {
      if (!authStorage.isCurrentSession(session)) return;
      setError(getAxiosErrorMessage(err, 'products.errors.delete'));
    }
  };

  const handleSubmit = async () => {
    if (!authStorage.isCurrentSession(session)) return;
    const normalizedPriceString = String(formData.price).trim().replace(/\s+/g, '').replace(',', '.');
    const price = normalizedPriceString.length > 0 ? Number(normalizedPriceString) : NaN;
    const stockQuantity = Number(formData.stockQuantity);

    if (!formData.name.trim() || !Number.isFinite(price) || price < 0 || !Number.isInteger(stockQuantity) || stockQuantity < 0) {
      setModalError('products.errors.invalid');
      return;
    }

    try {
      setIsSubmitting(true);
      setModalError(null);
      const data = new FormData();
      data.append('product', new Blob([JSON.stringify({
        name: formData.name,
        description: formData.description,
        price,
        category: formData.category,
        stockQuantity,
      })], { type: 'application/json' }));
      if (selectedImage) data.append('image', selectedImage);
      if (editingProductId) {
        await api.put(`/api/products/${editingProductId}`, data, { headers: { 'Content-Type': 'multipart/form-data' } });
      } else {
        await api.post('/api/products', data, { headers: { 'Content-Type': 'multipart/form-data' } });
        if (!authStorage.isCurrentSession(session)) return;
        setProductPage(0);
      }
      if (!authStorage.isCurrentSession(session)) return;
      await invalidateProducts();
      if (!authStorage.isCurrentSession(session)) return;
      closeModal();
    } catch (err) {
      if (!authStorage.isCurrentSession(session)) return;
      setModalError(getAxiosErrorMessage(err, 'products.errors.save'));
    } finally {
      if (authStorage.isCurrentSession(session)) setIsSubmitting(false);
    }
  };

  const openAddModal = useCallback(() => {
    setEditingProductId(null);
    setFormData({ name: '', description: '', price: '', category: 'General', stockQuantity: '' });
    setSelectedImage(null);
    setImagePreview(null);
    setModalError(null);
    setIsModalOpen(true);
  }, []);

  useEffect(() => {
    const params = new URLSearchParams(window.location.search);
    if (params.get('action') === 'new') {
      openAddModal();
      params.delete('action');
      const nextSearch = params.toString();
      window.history?.replaceState?.(
        window.history.state ?? null,
        '',
        `${window.location.pathname || '/dashboard/products'}${nextSearch ? `?${nextSearch}` : ''}`,
      );
    }
  }, [openAddModal]);

  useEffect(() => {
    if (!isModalOpen) return;

    const closeOnEscape = (event: KeyboardEvent) => {
      if (event.key !== 'Escape' || isSubmitting) return;
      setIsModalOpen(false);
    };

    window.addEventListener('keydown', closeOnEscape);
    return () => window.removeEventListener('keydown', closeOnEscape);
  }, [isModalOpen, isSubmitting]);

  const openEditModal = (product: Product) => {
    if (!authStorage.isCurrentSession(session)) return;
    setEditingProductId(product.id);
    setFormData({
      name: product.name,
      description: product.description || '',
      price: product.price != null ? product.price.toFixed(2).replace('.', ',') : '',
      category: product.category || 'General',
      stockQuantity: product.stockQuantity == null ? '' : product.stockQuantity.toString(),
    });
    setSelectedImage(null);
    setImagePreview(product.coverImageUrl || null);
    setModalError(null);
    setIsModalOpen(true);
  };

  const closeModal = useCallback(() => {
    setIsModalOpen(false);
    setEditingProductId(null);
    setImagePreview(null);
  }, []);

  const commitInlineStock = async (product: Product) => {
    if (!authStorage.isCurrentSession(session) || isSavingInlineStock) return;
    const nextQty = Number(inlineStockValue);
    if (!Number.isInteger(nextQty) || nextQty < 0) {
      setInlineStockId(null);
      return;
    }
    if (nextQty === (product.stockQuantity ?? 0)) {
      setInlineStockId(null);
      return;
    }
    setIsSavingInlineStock(true);
    try {
      const payload = new FormData();
      payload.append('product', new Blob([JSON.stringify({
        name: product.name,
        description: product.description || '',
        price: product.price,
        category: product.category || 'General',
        stockQuantity: nextQty,
      })], { type: 'application/json' }));
      await api.put(`/api/products/${product.id}`, payload, {
        headers: { 'Content-Type': 'multipart/form-data' },
      });
      if (!authStorage.isCurrentSession(session)) return;
      setInlineStockId(null);
      toastSuccess('products.inlineStock.saved');
      await invalidateProducts();
    } catch {
      if (authStorage.isCurrentSession(session)) toastError('products.errors.save');
    } finally {
      if (authStorage.isCurrentSession(session)) setIsSavingInlineStock(false);
    }
  };

  if (isInitialLoading) {
    return <ProductsSkeleton />;
  }

  return (
    <div className="ui-page commerce-products-page">
      {/* Page-level Error Banner */}
      {pageError && (
        <div role="alert" className="flex flex-wrap items-center gap-3 rounded-lg border border-destructive/20 bg-[hsl(var(--dash-red-soft))] px-4 py-3">
          <AlertCircle className="h-5 w-5 shrink-0 text-destructive" />
          <p className="flex-1 text-sm font-medium text-destructive">{t(pageError)}</p>
          {productsQuery.isError ? (
            <button
              onClick={() => { setError(null); void productsQuery.refetch(); }}
              disabled={productsQuery.isFetching}
              className="text-sm font-semibold text-destructive disabled:opacity-50"
            >
              {productsQuery.isFetching ? t('products.actions.loading') : t('products.actions.retry')}
            </button>
          ) : (
            <button onClick={() => setError(null)} aria-label={t('products.actions.dismissError')} className="text-destructive transition-colors hover:text-destructive">
              <X className="h-4 w-4" />
            </button>
          )}
        </div>
      )}

      {/* Page Header */}
      <PageHeader title={t('products.title')} description={t('products.description')} actions={
        <div className="flex flex-wrap items-center gap-3">
          <Button
            onClick={exportToCSV}
            disabled={filteredProducts.length === 0}
            variant="secondary"
            title={t('products.actions.exportTitle')}
          >
            <Download className="h-4 w-4" /> {t('products.actions.export')}
          </Button>
          <Button
            onClick={() => setIsImportModalOpen(true)}
            variant="secondary"
          >
            <UploadCloud className="h-4 w-4" /> {t('products.actions.import')}
          </Button>
          <Button
            onClick={openAddModal}
            variant="primary"
          >
            <Plus className="h-5 w-5" /> {t('products.actions.new')}
          </Button>
        </div>
      } />

      {/* Stats Row */}
      <div className="commerce-catalog-summary">
        <div className="stat-card">
          <div className="flex items-start justify-between">
            <div>
              <p className="text-sm font-medium text-muted-foreground">{t('products.stats.totalTitle')}</p>
              <p className="commerce-catalog-summary__value">{formatNumber(stats.total)}</p>
            </div>
            <span className="commerce-icon-tile" data-tone="neutral">
              <DashboardGlyph name="catalog" />
            </span>
          </div>
          <p className="mt-2 text-xs text-muted-foreground">
            {t('products.stats.allCatalog')}
          </p>
        </div>
        <div className="stat-card">
          <div className="flex items-start justify-between">
            <div>
              <p className="text-sm font-medium text-muted-foreground">{t('products.stats.inStockPageTitle')}</p>
              <p className="commerce-catalog-summary__value">{formatNumber(stats.inStock)}</p>
            </div>
            <span className="commerce-icon-tile" data-tone="neutral">
              <DashboardGlyph name="stock" />
            </span>
          </div>
          <p className="mt-2 text-xs text-muted-foreground">
            {stats.lowStock > 0
              ? t('products.stats.inStockWithLow', { low: formatNumber(stats.lowStock) })
              : t('products.stats.thisPage')}
          </p>
        </div>
        <div className="stat-card">
          <div className="flex items-start justify-between">
            <div>
              <p className="text-sm font-medium text-muted-foreground">{t('products.stats.outOfStockPageTitle')}</p>
              <p className="commerce-catalog-summary__value">{formatNumber(stats.outOfStock)}</p>
            </div>
            <span className="commerce-icon-tile" data-tone="danger">
              <DashboardGlyph name="alert" />
            </span>
          </div>
          <p className="mt-2 text-xs text-muted-foreground">{t('products.stats.thisPage')}</p>
        </div>
        <div className="stat-card">
          <div className="flex items-start justify-between">
            <div className="min-w-0">
              <p className="text-sm font-medium text-muted-foreground">{t('products.stats.valuePageTitle')}</p>
              <p className="mt-2 whitespace-nowrap tabular-nums leading-tight">
                <bdi>
                  {new Intl.NumberFormat(locale === 'ar' ? 'ar-MA' : 'fr-MA', {
                    style: 'currency',
                    currency: 'MAD',
                    minimumFractionDigits: 2,
                    maximumFractionDigits: 2,
                  }).formatToParts(stats.totalValue || 0).map((part, idx) => (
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
            </div>
            <span className="commerce-icon-tile" data-tone="neutral">
              <DashboardGlyph name="revenue" />
            </span>
          </div>
          <p className="mt-2 text-xs text-muted-foreground">{t('products.stats.pageValue')}</p>
        </div>
      </div>

      {/* Main Content: Table */}
      <div className="card-solid commerce-product-collection overflow-hidden rounded-xl">
        <div className="commerce-product-toolbar flex flex-col gap-3 border-b border-border p-4 sm:p-5">
          <div className="flex flex-col items-center justify-between gap-3 sm:flex-row">
            <div className="relative w-full sm:w-80">
              <Search className="pointer-events-none absolute start-3.5 top-1/2 h-4 w-4 -translate-y-1/2 text-muted-foreground" />
              <input
                type="text"
                aria-label={t('products.search.label')}
                placeholder={t('products.search.placeholder')}
                value={searchQuery}
                onChange={(e) => setSearchQuery(e.target.value)}
                className="ui-input ps-10 h-9"
              />
              {searchQuery && (
                <button
                  type="button"
                  onClick={() => setSearchQuery('')}
                  aria-label={t('common.close')}
                  className="absolute end-2 top-1/2 -translate-y-1/2 rounded p-1 text-muted-foreground hover:text-foreground"
                >
                  <X className="h-3.5 w-3.5" />
                </button>
              )}
            </div>
            <div className="flex w-full items-center justify-end gap-2 sm:w-auto">
              {productsQuery.isFetching && (
                <Loader2 className="h-4 w-4 animate-spin text-muted-foreground" aria-label={t('products.refreshing')} />
              )}
              <Select
                id="product-sort-by"
                value={sortBy}
                onValueChange={(val) => setSortBy(val as ProductSort)}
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

          {/* Stock Filter Chips */}
          <p className="text-xs text-muted-foreground">{t('products.stats.thisPage')}</p>
          <div className="flex flex-wrap items-center gap-1.5" role="group" aria-label={t('products.filters.stock')}>
            {(
              [
                { value: 'ALL', label: t('products.filters.all'), count: products.length },
                { value: 'IN_STOCK', label: t('products.stock.availableHealthy'), count: Math.max(0, stats.inStock - stats.lowStock) },
                { value: 'LOW_STOCK', label: t('products.stock.low'), count: stats.lowStock },
                { value: 'OUT_OF_STOCK', label: t('products.stock.shortOut'), count: stats.outOfStock },
              ] as const
            ).map((chip) => {
              const active = stockFilter === chip.value;
              return (
                <button
                  key={chip.value}
                  type="button"
                  aria-pressed={active}
                  onClick={() => setStockFilter(chip.value)}
                  className={`inline-flex items-center gap-1.5 rounded-full border px-3 py-1 text-xs font-medium transition-colors ${
                    active
                      ? 'border-primary/30 bg-accent text-accent-foreground font-semibold'
                      : 'border-border bg-card text-muted-foreground hover:bg-muted hover:text-foreground'
                  }`}
                >
                  <span>{chip.label}</span>
                  <span className="tabular-nums opacity-75">{formatNumber(chip.count)}</span>
                </button>
              );
            })}
          </div>
        </div>
        {productsQuery.isError && products.length === 0 ? (
          <div role="status" className="p-12 text-center text-muted-foreground">
            {t('products.errors.unavailable')}
          </div>
        ) : filteredProducts.length === 0 ? (
          products.length > 0 && (searchQuery.trim() || stockFilter !== 'ALL') ? (
            <EmptyState
              icon={Search}
              title={t('products.empty.searchTitle')}
              description={t('products.empty.searchDescription')}
              action={{
                label: t('products.filters.reset'),
                onClick: () => {
                  setSearchQuery('');
                  setStockFilter('ALL');
                },
              }}
              className="my-6 border-0 shadow-none py-10"
            />
          ) : (
            <EmptyState
              icon={Package}
              title={t('products.empty.title')}
              description={t('products.empty.description')}
              action={{
                label: t('products.actions.add'),
                onClick: openAddModal,
                icon: Plus,
              }}
              className="my-8 border-0 shadow-none py-12"
            />
          )
        ) : (
          <>
          <ProductMobileCards products={filteredProducts} onEdit={openEditModal} onDelete={handleDelete} />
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
                {filteredProducts.map((product) => {
                  const stockQty = product.stockQuantity ?? 0;
                  const stockColorClass = stockQty === 0
                    ? 'text-rose-600 dark:text-rose-400'
                    : stockQty <= 5
                      ? 'text-amber-600 dark:text-amber-400'
                      : 'text-foreground';
                  const isEditingThisStock = inlineStockId === product.id;
                  return (
                  <tr key={product.id} className="group hover:bg-slate-50/70 dark:hover:bg-white/[0.04] transition-colors">
                    <td className="px-5 py-3.5">
                      <div className="flex items-center gap-3">
                        <div className="relative h-10 w-10 shrink-0 overflow-hidden rounded-lg bg-slate-100 ring-1 ring-border flex items-center justify-center text-slate-600 dark:bg-white/[0.06] dark:text-slate-300">
                          {product.coverImageUrl ? (
                            <Image
                              src={product.coverImageUrl}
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
                        </div>
                      </div>
                    </td>
                    <td className="px-5 py-3.5">
                      <Badge tone={stockQty > 0 ? (stockQty <= 5 ? 'warning' : 'success') : 'danger'}>
                        <DashboardGlyph name={stockQty > 5 ? 'stock-status' : 'alert'} className="h-3.5 w-3.5 shrink-0" />
                        {stockQty === 0
                          ? t('products.stock.shortOut')
                          : stockQty <= 5
                            ? t('products.stock.low')
                            : t('products.stock.available')}
                      </Badge>
                    </td>
                    <td className="px-5 py-3.5 text-end tabular-nums">
                      {isEditingThisStock ? (
                        <div className="inline-flex items-center justify-end gap-1" dir="ltr">
                          <input
                            type="number"
                            min="0"
                            step="1"
                            autoFocus
                            value={inlineStockValue}
                            onChange={(e) => setInlineStockValue(e.target.value)}
                            onKeyDown={(e) => {
                              if (e.key === 'Enter') {
                                e.preventDefault();
                                void commitInlineStock(product);
                              } else if (e.key === 'Escape') {
                                setInlineStockId(null);
                              }
                            }}
                            aria-label={t('products.inlineStock.edit', { name: product.name })}
                            className="h-8 w-16 rounded-md border border-ring bg-card px-2 text-end text-xs font-semibold tabular-nums text-foreground focus:outline-none"
                          />
                          <button
                            type="button"
                            disabled={isSavingInlineStock}
                            onClick={() => void commitInlineStock(product)}
                            aria-label={t('products.actions.save')}
                            className="flex h-8 w-8 items-center justify-center rounded-md bg-primary text-primary-foreground"
                          >
                            {isSavingInlineStock ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <Check className="h-3.5 w-3.5" />}
                          </button>
                          <button
                            type="button"
                            onClick={() => setInlineStockId(null)}
                            aria-label={t('products.actions.cancel')}
                            className="flex h-8 w-8 items-center justify-center rounded-md text-muted-foreground hover:bg-muted"
                          >
                            <X className="h-3.5 w-3.5" />
                          </button>
                        </div>
                      ) : (
                        <button
                          type="button"
                          onClick={() => {
                            setInlineStockId(product.id);
                            setInlineStockValue(String(stockQty));
                          }}
                          aria-label={t('products.inlineStock.edit', { name: product.name })}
                          title={t('products.inlineStock.edit', { name: product.name })}
                          className={`inline-flex items-center gap-1 rounded-md px-2 py-1 text-sm tabular-nums font-semibold hover:bg-muted transition-colors ${stockColorClass}`}
                        >
                          <span>{formatNumber(stockQty)}</span>
                          <Pencil className="h-3 w-3 opacity-0 group-hover:opacity-60 transition-opacity" aria-hidden="true" />
                        </button>
                      )}
                    </td>
                    <td className="px-5 py-3.5 text-end tabular-nums">
                      <span className="whitespace-nowrap text-sm font-semibold tabular-nums text-foreground">
                        <bdi>{formatCurrency(product.price || 0)}</bdi>
                      </span>
                    </td>
                    <td className="px-5 py-3.5 text-end">
                      <div className="flex justify-end items-center gap-1">
                        <button
                          onClick={() => openEditModal(product)}
                          className="flex h-8 w-8 items-center justify-center rounded-lg text-muted-foreground transition-colors hover:bg-muted hover:text-foreground"
                          aria-label={t('products.actions.editNamed', { name: product.name })}
                          title={t('products.actions.editNamed', { name: product.name })}
                        >
                          <Pencil className="h-4 w-4" />
                        </button>
                        <button
                          onClick={() => handleDelete(product.id)}
                          className="flex h-8 w-8 items-center justify-center rounded-lg text-muted-foreground transition-colors hover:bg-destructive/10 hover:text-destructive"
                          aria-label={t('products.actions.deleteNamed', { name: product.name })}
                          title={t('products.actions.deleteNamed', { name: product.name })}
                        >
                          <Trash2 className="h-4 w-4" />
                        </button>
                      </div>
                    </td>
                  </tr>
                  );
                })}
              </tbody>
            </Table>
          </div>
          </>
        )}
        {totalPages > 1 && (
          <div className="flex flex-col gap-3 border-t border-border px-4 py-4 sm:flex-row sm:items-center sm:justify-between sm:px-6">
            <p className="text-sm font-medium text-muted-foreground">
              {t('products.pagination', { page: formatNumber(currentPage + 1), pages: formatNumber(totalPages), count: formatNumber(totalElements) })}
            </p>
            <div className="flex items-center gap-2">
              <button
                type="button"
                onClick={() => setProductPage((page) => Math.max(0, page - 1))}
                disabled={currentPage === 0 || productsQuery.isFetching}
                className="btn-premium px-3 py-2 disabled:cursor-not-allowed disabled:opacity-50"
              >
                {t('products.actions.previous')}
              </button>
              <button
                type="button"
                onClick={() => setProductPage((page) => page + 1)}
                disabled={productsQuery.data?.last || productsQuery.isFetching}
                className="btn-premium px-3 py-2 disabled:cursor-not-allowed disabled:opacity-50"
              >
                {t('products.actions.next')}
              </button>
            </div>
          </div>
        )}
      </div>

      {/* Product Modal */}
      {isModalOpen && (
        <div className="product-edit-dialog fixed inset-0 z-[100] flex items-center justify-center p-3 sm:p-6" role="dialog" aria-modal="true" aria-labelledby="product-modal-title">
          <button type="button" className="ui-dialog-backdrop absolute inset-0" onClick={closeModal} aria-label={t('products.modal.close')} />
          <GlassSurface variant="dialog" className="animate-scale-in relative flex max-h-[calc(100dvh-1.5rem)] w-full max-w-2xl flex-col overflow-hidden">
            <div className="flex shrink-0 items-center justify-between border-b border-border px-5 py-4">
              <h2 id="product-modal-title" className="text-xl font-semibold tracking-tight text-foreground">{editingProductId ? t('products.actions.editProduct') : t('products.actions.add')}</h2>
              <button type="button" onClick={closeModal} className="rounded-lg p-1 text-muted-foreground hover:bg-muted hover:text-foreground" aria-label={t('products.actions.close')}><X className="h-6 w-6" /></button>
            </div>

            <div className="custom-scrollbar min-h-0 flex-1 space-y-5 overflow-y-auto p-5 sm:p-7">
              {/* Modal Error Message */}
              {modalError && (
                <div role="alert" className="animate-fade-in-up flex items-start gap-3 rounded-lg border border-destructive/20 bg-[hsl(var(--dash-red-soft))] px-4 py-3">
                  <AlertCircle className="mt-0.5 h-5 w-5 shrink-0 text-destructive" />
                  <div className="flex-1 min-w-0">
                    <p className="text-sm font-bold text-destructive">{t('products.errors.saveTitle')}</p>
                    <p className="mt-1 text-xs text-destructive">{t(modalError)}</p>
                  </div>
                  <button type="button" onClick={() => setModalError(null)} aria-label={t('products.errors.dismissProduct')} className="shrink-0 text-destructive transition-colors hover:text-destructive">
                    <X className="h-4 w-4" />
                  </button>
                </div>
              )}

              <div className="grid grid-cols-1 gap-5 md:grid-cols-[190px_minmax(0,1fr)]">
                {/* 1. Image upload area - compact & balanced */}
                <div className="flex flex-col">
                  <span className="mb-1.5 text-xs font-bold uppercase tracking-wider text-muted-foreground">{t('products.field.visual')}</span>
                  <label htmlFor="product-image" className="group relative block flex-1 cursor-pointer">
                    <input id="product-image" type="file" className="sr-only" accept="image/*" onChange={handleImageChange} aria-label={t('products.image.add')} />
                    <div className="relative flex h-full min-h-[160px] w-full flex-col items-center justify-center gap-2 overflow-hidden rounded-lg border border-dashed border-border bg-muted/40 dark:bg-[var(--surface-2)] p-3 text-center transition-[background-color,border-color,color,box-shadow,opacity] group-hover:border-primary">
                      {imagePreview ? (
                        <>
                          {/* eslint-disable-next-line @next/next/no-img-element */}
                          <img src={imagePreview} className="absolute inset-0 h-full w-full object-cover" alt={t('products.image.preview')} />
                          <div className="absolute inset-0 flex flex-col items-center justify-center gap-1.5 bg-black/55 p-2 opacity-0 transition-opacity group-hover:opacity-100">
                            <UploadCloud className="h-6 w-6 text-primary" />
                            <span className="rounded-full bg-card px-2.5 py-1 text-xs font-bold text-foreground shadow-sm">{t('products.image.change')}</span>
                          </div>
                        </>
                      ) : (
                        <>
                          <div className="flex h-10 w-10 items-center justify-center rounded-full border border-border bg-card/60 text-muted-foreground opacity-60 transition-[color,opacity,border-color] group-hover:border-primary/40 group-hover:text-primary group-hover:opacity-100">
                            <UploadCloud className="h-5 w-5" />
                          </div>
                          <p className="text-xs font-semibold text-foreground">{t('products.image.add')}</p>
                          <p className="text-xs font-medium text-muted-foreground">{t('products.image.format')}</p>
                        </>
                      )}
                    </div>
                  </label>
                </div>

                {/* 2. Core Product Fields */}
                <div className="space-y-4">
                  <div className="space-y-1.5">
                    <label htmlFor="product-name" className="text-xs font-bold uppercase tracking-wider text-muted-foreground">{t('products.field.name')}</label>
                    <input
                      id="product-name"
                      name="name"
                      dir="auto"
                      required
                      value={formData.name}
                      onChange={handleInputChange}
                      className="input-premium"
                      placeholder={t('products.field.namePlaceholder')}
                    />
                  </div>
                  <div className="space-y-1.5">
                    <label htmlFor="product-category" className="text-xs font-bold uppercase tracking-wider text-muted-foreground">{t('products.field.category')}</label>
                    <div className="relative">
                      <select
                        id="product-category"
                        name="category"
                        value={formData.category}
                        onChange={handleInputChange}
                        className="input-premium appearance-none pe-10 cursor-pointer"
                      >
                        <option value="General">{t('products.category.general')}</option>
                        <option value="Fashion">{t('products.category.fashion')}</option>
                        <option value="Electronics">{t('products.category.electronics')}</option>
                        <option value="Home">{t('products.category.home')}</option>
                      </select>
                      <ChevronDown className="pointer-events-none absolute end-3.5 top-1/2 h-4 w-4 -translate-y-1/2 text-muted-foreground" aria-hidden="true" />
                    </div>
                  </div>
                  <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
                    <div className="space-y-1.5">
                      <label htmlFor="product-price" className="text-xs font-bold uppercase tracking-wider text-muted-foreground">{t('products.field.priceMad')}</label>
                      <div className="relative">
                        <Banknote className="pointer-events-none absolute start-3.5 top-1/2 -translate-y-1/2 h-4 w-4 text-muted-foreground" />
                        <input
                          id="product-price"
                          type="text"
                          inputMode="decimal"
                          dir="ltr"
                          name="price"
                          value={formData.price}
                          onChange={handleInputChange}
                          className="input-premium ps-10 tabular-nums"
                          placeholder={t('products.field.pricePlaceholder')}
                          required
                        />
                      </div>
                    </div>
                    <div className="space-y-1.5">
                      <label htmlFor="product-stock" className="text-xs font-bold uppercase tracking-wider text-muted-foreground">{t('products.field.quantity')}</label>
                      <input
                        id="product-stock"
                        type="number"
                        dir="ltr"
                        name="stockQuantity"
                        value={formData.stockQuantity}
                        onChange={handleInputChange}
                        className="input-premium tabular-nums"
                        placeholder="0"
                        min="0"
                        step="1"
                        required
                      />
                    </div>
                  </div>
                </div>
              </div>

              {/* 3. Description spanning full width */}
              <div className="space-y-1.5">
                <label htmlFor="product-description" className="text-xs font-bold uppercase tracking-wider text-muted-foreground">{t('products.field.description')}</label>
                <textarea
                  id="product-description"
                  name="description"
                  dir="auto"
                  value={formData.description}
                  onChange={handleInputChange}
                  rows={3}
                  className="input-premium min-h-[84px] h-auto resize-none"
                  placeholder={t('products.field.descriptionPlaceholder')}
                />
              </div>
            </div>

            <div className="flex shrink-0 items-center justify-end gap-3 border-t border-border bg-muted px-5 py-4">
              <button type="button" onClick={closeModal} className="btn-ghost">{t('products.actions.cancel')}</button>
              <button
                type="button"
                onClick={handleSubmit}
                disabled={isSubmitting}
                className="btn-brand min-w-[140px]"
              >
                {isSubmitting ? <Loader2 className="h-5 w-5 animate-spin mx-auto" /> : (editingProductId ? t('products.actions.save') : t('products.actions.create'))}
              </button>
            </div>
          </GlassSurface>
        </div>
      )}

      {isImportModalOpen && <ProductCsvImportDialog
        onClose={() => setIsImportModalOpen(false)}
        onImported={async () => { setProductPage(0); await invalidateProducts(); }}
      />}
    </div>
  );
}
