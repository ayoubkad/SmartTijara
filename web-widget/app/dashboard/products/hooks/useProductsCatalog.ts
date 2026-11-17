'use client';

import type React from 'react';
import { useCallback, useDeferredValue, useEffect, useMemo, useRef, useState } from 'react';
import { CanceledError } from 'axios';
import { useQuery, useQueryClient, type QueryClient } from '@tanstack/react-query';
import api, { authStorage, type SessionSnapshot } from '@/lib/api';
import { buildProductsExportCsv, downloadCsvBlob } from '@/lib/productImport';
import { useAuthSession } from '@/hooks/useAuthSession';
import { useDialogFocus } from '@/hooks/useDialogFocus';
import { useI18n } from '@/lib/i18n';
import { toastError, toastSuccess } from '@/lib/appToast';
import type { Product } from '../types';
import {
  buildEditFormValues,
  buildProductFormData,
  computeProductStats,
  filterAndSortProducts,
  INITIAL_PRODUCT_FORM_DATA,
  isValidInlineStockChange,
  parseProductFormValues,
  type ProductCatalogStats,
  type ProductFormValues,
  type ProductSort,
  type StockFilter,
} from '../utils/catalogHelpers';

export type { ProductCatalogStats, ProductFormValues, ProductSort, StockFilter };

export interface PageResponse<T> {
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

async function fetchProductsPage(opts: {
  page: number;
  signal?: AbortSignal;
  identity?: SessionSnapshot;
}): Promise<PageResponse<Product>> {
  const { page, signal, identity } = opts;
  if (identity && !authStorage.isCurrentSession(identity)) throw new CanceledError('Session changed');
  const response = await api.get<PageResponse<Product>>('/api/products', {
    params: { page, size: PRODUCTS_PAGE_SIZE },
    signal,
  });
  if (identity && !authStorage.isCurrentSession(identity)) throw new CanceledError('Session changed');
  return response.data;
}

function isPlaceholderSessionMatch(
  previousQuery: { queryKey: readonly unknown[] } | undefined,
  session: SessionSnapshot,
): boolean {
  if (!previousQuery) return false;
  return previousQuery.queryKey[1] === session.sellerId && previousQuery.queryKey[2] === session.generation;
}

function extractProductsPageMeta(ctx: {
  data: PageResponse<Product> | undefined;
  fallbackPage: number;
  productsLength: number;
}) {
  return {
    currentPage: ctx.data?.number ?? ctx.fallbackPage,
    totalPages: ctx.data?.totalPages ?? 0,
    totalElements: ctx.data?.totalElements ?? ctx.productsLength,
  };
}

function resolveInitialLoadingFlag(ctx: {
  hasLoadedOnceRef: React.MutableRefObject<boolean>;
  data: PageResponse<Product> | undefined;
  isError: boolean;
  isLoading: boolean;
}): boolean {
  if (ctx.data !== undefined || ctx.isError) ctx.hasLoadedOnceRef.current = true;
  return !ctx.hasLoadedOnceRef.current && !ctx.data && ctx.isLoading;
}

function useProductsQueryState(session: SessionSnapshot, productPage: number) {
  const productsQuery = useQuery({
    queryKey: [...PRODUCT_QUERY_KEY, session.sellerId, session.generation, productPage],
    queryFn: ({ signal }) => fetchProductsPage({ page: productPage, signal, identity: session }),
    enabled: Boolean(session.sellerId),
    placeholderData: (previous, previousQuery) => (isPlaceholderSessionMatch(previousQuery, session) ? previous : undefined),
    staleTime: PRODUCT_STALE_TIME_MS,
  });

  const products = useMemo(() => productsQuery.data?.content ?? [], [productsQuery.data?.content]);
  const hasLoadedOnceRef = useRef(Boolean(productsQuery.data));
  const isInitialLoading = resolveInitialLoadingFlag({
    hasLoadedOnceRef,
    data: productsQuery.data,
    isError: productsQuery.isError,
    isLoading: productsQuery.isLoading,
  });
  const meta = extractProductsPageMeta({
    data: productsQuery.data,
    fallbackPage: productPage,
    productsLength: products.length,
  });

  return { productsQuery, products, ...meta, isInitialLoading, hasLoadedOnceRef };
}

function useNewProductUrlTrigger(openAddModal: () => void) {
  useEffect(() => {
    const params = new URLSearchParams(window.location?.search ?? '');
    if (params.get('action') !== 'new') return;
    openAddModal();
    params.delete('action');
    const nextSearch = params.toString();
    window.history?.replaceState?.(
      window.history.state ?? null,
      '',
      `${window.location.pathname || '/dashboard/products'}${nextSearch ? `?${nextSearch}` : ''}`,
    );
  }, [openAddModal]);
}

function useModalEscapeListener(opts: { isModalOpen: boolean; isSubmitting: boolean; onClose: () => void }) {
  useEffect(() => {
    if (!opts.isModalOpen || typeof window.addEventListener !== 'function') return;
    const closeOnEscape = (event: KeyboardEvent) => {
      if (event.key === 'Escape' && !opts.isSubmitting) opts.onClose();
    };
    window.addEventListener('keydown', closeOnEscape);
    return () => window.removeEventListener('keydown', closeOnEscape);
  }, [opts]);
}

async function saveProductRequest(opts: {
  editingProductId: string | null;
  formData: FormData;
  session: SessionSnapshot;
  setProductPage: (page: number) => void;
}) {
  const config = { headers: { 'Content-Type': 'multipart/form-data' } };
  if (opts.editingProductId) {
    await api.put(`/api/products/${opts.editingProductId}`, opts.formData, config);
    return;
  }
  await api.post('/api/products', opts.formData, config);
  if (authStorage.isCurrentSession(opts.session)) opts.setProductPage(0);
}

function readImagePreviewDataUrl(file: File, onLoaded: (url: string) => void) {
  const reader = new FileReader();
  reader.onloadend = () => onLoaded(reader.result as string);
  reader.readAsDataURL(file);
}

function useProductImagePicker(session: SessionSnapshot) {
  const [selectedImage, setSelectedImage] = useState<File | null>(null);
  const [imagePreview, setImagePreview] = useState<string | null>(null);

  const handleImageChange = useCallback((e: React.ChangeEvent<HTMLInputElement>) => {
    if (!authStorage.isCurrentSession(session)) return;
    const file = e.target.files?.[0];
    if (!file) return;
    setSelectedImage(file);
    readImagePreviewDataUrl(file, (url) => {
      if (authStorage.isCurrentSession(session)) setImagePreview(url);
    });
  }, [session]);

  return { selectedImage, setSelectedImage, imagePreview, setImagePreview, handleImageChange };
}

async function executeProductSave(opts: {
  session: SessionSnapshot;
  editingProductId: string | null;
  formData: FormData;
  setModalError: (error: string | null) => void;
  setIsSubmitting: (submitting: boolean) => void;
  setProductPage: (page: number) => void;
  invalidateProducts: () => Promise<void>;
  closeModal: () => void;
}) {
  opts.setIsSubmitting(true);
  opts.setModalError(null);
  try {
    await saveProductRequest({
      editingProductId: opts.editingProductId,
      formData: opts.formData,
      session: opts.session,
      setProductPage: opts.setProductPage,
    });
    if (!authStorage.isCurrentSession(opts.session)) return;
    await opts.invalidateProducts();
    if (authStorage.isCurrentSession(opts.session)) opts.closeModal();
  } catch {
    if (authStorage.isCurrentSession(opts.session)) opts.setModalError('products.errors.save');
  } finally {
    if (authStorage.isCurrentSession(opts.session)) opts.setIsSubmitting(false);
  }
}

function useProductFormSubmission(opts: {
  session: SessionSnapshot;
  editingProductId: string | null;
  formData: ProductFormValues;
  selectedImage: File | null;
  setModalError: (error: string | null) => void;
  setIsSubmitting: (submitting: boolean) => void;
  setProductPage: (page: number) => void;
  invalidateProducts: () => Promise<void>;
  closeModal: () => void;
}) {
  return useCallback(async () => {
    if (!authStorage.isCurrentSession(opts.session)) return;
    const payload = parseProductFormValues(opts.formData);
    if (!payload) {
      opts.setModalError('products.errors.invalid');
      return;
    }
    await executeProductSave({
      ...opts,
      formData: buildProductFormData({ payload, selectedImage: opts.selectedImage }),
    });
  }, [opts]);
}

function useProductModalControls(opts: {
  session: SessionSnapshot;
  setIsModalOpen: (open: boolean) => void;
  setEditingProductId: (id: string | null) => void;
  setFormData: React.Dispatch<React.SetStateAction<ProductFormValues>>;
  setModalError: (error: string | null) => void;
  setIsSubmitting: (submitting: boolean) => void;
  setSelectedImage: (file: File | null) => void;
  setImagePreview: (preview: string | null) => void;
}) {
  const closeModal = useCallback(() => {
    opts.setIsModalOpen(false);
    opts.setEditingProductId(null);
    opts.setImagePreview(null);
  }, [opts]);

  const openAddModal = useCallback(() => {
    opts.setEditingProductId(null);
    opts.setFormData(INITIAL_PRODUCT_FORM_DATA);
    opts.setSelectedImage(null);
    opts.setImagePreview(null);
    opts.setModalError(null);
    opts.setIsModalOpen(true);
  }, [opts]);

  const openEditModal = useCallback((product: Product) => {
    if (!authStorage.isCurrentSession(opts.session)) return;
    opts.setEditingProductId(product.id);
    opts.setFormData(buildEditFormValues(product));
    opts.setSelectedImage(null);
    opts.setImagePreview(product.coverImageUrl || null);
    opts.setModalError(null);
    opts.setIsModalOpen(true);
  }, [opts]);

  const resetModalForSession = useCallback(() => {
    openAddModal();
    opts.setIsModalOpen(false);
    opts.setIsSubmitting(false);
  }, [openAddModal, opts]);

  return { closeModal, openAddModal, openEditModal, resetModalForSession };
}

function useProductModalState(
  session: SessionSnapshot,
  invalidateProducts: () => Promise<void>,
  setProductPage: (page: number) => void,
) {
  const [modalError, setModalError] = useState<string | null>(null);
  const [isModalOpen, setIsModalOpen] = useState<boolean>(false);
  const [isSubmitting, setIsSubmitting] = useState<boolean>(false);
  const [editingProductId, setEditingProductId] = useState<string | null>(null);
  const [formData, setFormData] = useState<ProductFormValues>(INITIAL_PRODUCT_FORM_DATA);
  const imagePicker = useProductImagePicker(session);

  useDialogFocus('product-modal-title', isModalOpen);
  const dismissModal = useCallback(() => setIsModalOpen(false), []);
  useModalEscapeListener({ isModalOpen, isSubmitting, onClose: dismissModal });

  const controls = useProductModalControls({
    session, setIsModalOpen, setEditingProductId, setFormData, setModalError,
    setIsSubmitting, setSelectedImage: imagePicker.setSelectedImage, setImagePreview: imagePicker.setImagePreview,
  });
  useNewProductUrlTrigger(controls.openAddModal);

  const handleInputChange = useCallback(
    (e: React.ChangeEvent<HTMLInputElement | HTMLTextAreaElement | HTMLSelectElement>) => {
      const { name, value } = e.target;
      setFormData((prev) => ({ ...prev, [name]: value }));
    },
    [],
  );

  const handleSubmit = useProductFormSubmission({
    session, editingProductId, formData, selectedImage: imagePicker.selectedImage,
    setModalError, setIsSubmitting, setProductPage, invalidateProducts, closeModal: controls.closeModal,
  });

  return {
    modalError, setModalError, isModalOpen, isSubmitting, editingProductId, formData,
    imagePreview: imagePicker.imagePreview, handleImageChange: imagePicker.handleImageChange,
    handleInputChange, handleSubmit, ...controls,
  };
}

async function saveInlineProductStock(ctx: {
  session: SessionSnapshot;
  product: Product;
  nextQty: number;
  invalidateProducts: () => Promise<void>;
  setInlineStockId: (id: string | null) => void;
  setIsSavingInlineStock: (saving: boolean) => void;
}) {
  ctx.setIsSavingInlineStock(true);
  try {
    const payload = buildProductFormData({
      payload: {
        name: ctx.product.name,
        description: ctx.product.description || '',
        price: ctx.product.price,
        category: ctx.product.category || 'General',
        stockQuantity: ctx.nextQty,
      },
    });
    await api.put(`/api/products/${ctx.product.id}`, payload, { headers: { 'Content-Type': 'multipart/form-data' } });
    if (!authStorage.isCurrentSession(ctx.session)) return;
    ctx.setInlineStockId(null);
    toastSuccess('products.inlineStock.saved');
    await ctx.invalidateProducts();
  } catch {
    if (authStorage.isCurrentSession(ctx.session)) toastError('products.errors.save');
  } finally {
    if (authStorage.isCurrentSession(ctx.session)) ctx.setIsSavingInlineStock(false);
  }
}

function useInlineStockEditor(session: SessionSnapshot, invalidateProducts: () => Promise<void>) {
  const [inlineStockId, setInlineStockId] = useState<string | null>(null);
  const [inlineStockValue, setInlineStockValue] = useState<string>('');
  const [isSavingInlineStock, setIsSavingInlineStock] = useState<boolean>(false);

  const startInlineStockEdit = useCallback((product: Product) => {
    setInlineStockId(product.id);
    setInlineStockValue(String(product.stockQuantity ?? 0));
  }, []);

  const cancelInlineStockEdit = useCallback(() => setInlineStockId(null), []);

  const commitInlineStock = useCallback(async (product: Product) => {
    if (!authStorage.isCurrentSession(session) || isSavingInlineStock) return;
    const nextQty = Number(inlineStockValue);
    if (!isValidInlineStockChange({ nextQty, currentStock: product.stockQuantity })) {
      setInlineStockId(null);
      return;
    }
    await saveInlineProductStock({
      session, product, nextQty, invalidateProducts, setInlineStockId, setIsSavingInlineStock,
    });
  }, [session, isSavingInlineStock, inlineStockValue, invalidateProducts]);

  return {
    inlineStockId, inlineStockValue, setInlineStockValue, isSavingInlineStock,
    startInlineStockEdit, cancelInlineStockEdit, commitInlineStock,
  };
}

async function deleteProductById(opts: {
  productId: string;
  session: SessionSnapshot;
  invalidateProducts: () => Promise<void>;
  setError: (error: string | null) => void;
}) {
  try {
    await api.delete(`/api/products/${opts.productId}`);
    if (authStorage.isCurrentSession(opts.session)) await opts.invalidateProducts();
  } catch {
    if (authStorage.isCurrentSession(opts.session)) opts.setError('products.errors.delete');
  }
}

function useProductDeleteAction(opts: {
  session: SessionSnapshot;
  confirmLabel: string;
  invalidateProducts: () => Promise<void>;
  setError: (error: string | null) => void;
}) {
  return useCallback(async (productId: string) => {
    if (!authStorage.isCurrentSession(opts.session)) return;
    if (!confirm(opts.confirmLabel) || !authStorage.isCurrentSession(opts.session)) return;
    await deleteProductById({
      productId,
      session: opts.session,
      invalidateProducts: opts.invalidateProducts,
      setError: opts.setError,
    });
  }, [opts]);
}

function invalidateProductsCache(queryClient: QueryClient, session: SessionSnapshot): Promise<void> {
  return queryClient.invalidateQueries({ queryKey: [...PRODUCT_QUERY_KEY, session.sellerId, session.generation] });
}

const STOCK_FILTERS = new Set<string>(['ALL', 'IN_STOCK', 'LOW_STOCK', 'OUT_OF_STOCK']);

function getWindowSearch(): string {
  if (typeof window === 'undefined') return '';
  return window.location?.search ?? '';
}

function readStockQueryFilter(): StockFilter | null {
  const stock = new URLSearchParams(getWindowSearch()).get('stock');
  return stock && STOCK_FILTERS.has(stock) ? (stock as StockFilter) : null;
}

function useStockQuerySync(setStockFilter: (next: StockFilter) => void) {
  useEffect(() => {
    if (typeof window === 'undefined' || typeof window.addEventListener !== 'function') return;
    const syncStock = () => {
      const next = readStockQueryFilter();
      if (next) setStockFilter(next);
    };
    window.addEventListener('popstate', syncStock);
    window.addEventListener('smarttijara:query-sync', syncStock);
    return () => {
      window.removeEventListener('popstate', syncStock);
      window.removeEventListener('smarttijara:query-sync', syncStock);
    };
  }, [setStockFilter]);
}

function useCatalogFilterState(products: Product[], session: SessionSnapshot) {
  const [searchQuery, setSearchQuery] = useState('');
  const [stockFilter, setStockFilter] = useState<StockFilter>(() => readStockQueryFilter() ?? 'ALL');
  const [sortBy, setSortBy] = useState<ProductSort>('NAME');

  useStockQuerySync(setStockFilter);

  const deferredSearchQuery = useDeferredValue(searchQuery);
  const filteredProducts = useMemo(
    () => filterAndSortProducts({ products, searchQuery: deferredSearchQuery, stockFilter, sortBy }),
    [deferredSearchQuery, products, sortBy, stockFilter],
  );

  const exportToCSV = useCallback(() => {
    if (!authStorage.isCurrentSession(session) || filteredProducts.length === 0) return;
    downloadCsvBlob(new Blob([buildProductsExportCsv(filteredProducts)], { type: 'text/csv;charset=utf-8;' }), 'products_export.csv');
  }, [filteredProducts, session]);

  const resetFilters = useCallback(() => {
    setSearchQuery('');
    setStockFilter('ALL');
  }, []);

  return {
    searchQuery, setSearchQuery, stockFilter, setStockFilter,
    sortBy, setSortBy, filteredProducts, exportToCSV, resetFilters,
  };
}

export function useProductsCatalog() {
  const { t, locale, formatNumber, formatCurrency } = useI18n();
  const session = useAuthSession();
  const queryClient = useQueryClient();
  const [productPage, setProductPage] = useState(0);
  const [error, setError] = useState<string | null>(null);
  const [isImportModalOpen, setIsImportModalOpen] = useState<boolean>(false);

  const query = useProductsQueryState(session, productPage);
  const invalidateProducts = useCallback(() => invalidateProductsCache(queryClient, session), [queryClient, session]);
  const modal = useProductModalState(session, invalidateProducts, setProductPage);
  const inlineStock = useInlineStockEditor(session, invalidateProducts);
  const filters = useCatalogFilterState(query.products, session);
  const handleDelete = useProductDeleteAction({
    session, confirmLabel: t('products.actions.deleteConfirm'), invalidateProducts, setError,
  });

  const prevGenerationRef = useRef(session.generation);
  useEffect(() => {
    if (prevGenerationRef.current === session.generation) return;
    prevGenerationRef.current = session.generation;
    query.hasLoadedOnceRef.current = false;
    setProductPage(0);
    filters.resetFilters();
    filters.setSortBy('NAME');
    setIsImportModalOpen(false);
    setError(null);
    modal.resetModalForSession();
    // Only reset workspace state when the authenticated seller generation rotates.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [session.generation]);

  const stats = useMemo(
    () => computeProductStats({ products: query.products, totalElements: query.totalElements }),
    [query.products, query.totalElements],
  );

  return {
    t, locale, formatNumber, formatCurrency,
    productsQuery: query.productsQuery,
    products: query.products,
    currentPage: query.currentPage,
    totalPages: query.totalPages,
    totalElements: query.totalElements,
    isInitialLoading: query.isInitialLoading,
    pageError: error || (query.productsQuery.isError ? 'products.errors.load' : null),
    setError, setProductPage, stats,
    isImportModalOpen, setIsImportModalOpen,
    invalidateProducts, handleDelete,
    ...filters, ...modal, ...inlineStock,
  };
}
