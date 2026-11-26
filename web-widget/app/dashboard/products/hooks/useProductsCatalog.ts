'use client';

import type React from 'react';
import { useCallback, useDeferredValue, useEffect, useMemo, useRef, useState } from 'react';
import { CanceledError } from 'axios';
import { useQuery, useQueryClient, type QueryClient } from '@tanstack/react-query';
import api, { authStorage, longRunningApi, type SessionSnapshot } from '@/lib/api';
import { discardStagedMedia, MediaSnapshot, StagedUploadError, uploadProductMediaDraft } from '../productMedia';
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

function readableMediaMessage(raw: unknown): string | null {
  if (typeof raw !== 'string') return null;
  const trimmed = raw.trim();
  if (!trimmed || trimmed.startsWith('MEDIA_')) return null;
  return trimmed;
}

function extractHttpResponse(error: unknown): { status?: number; data?: { message?: unknown; detail?: unknown } } | undefined {
  if (!error || typeof error !== 'object') return undefined;
  return (error as { response?: { status?: number; data?: { message?: unknown; detail?: unknown } } }).response;
}

function productSaveError(error: unknown) {
  const response = extractHttpResponse(error);
  if (response?.status !== 400) return 'products.errors.save';
  return readableMediaMessage(response.data?.message)
    ?? readableMediaMessage(response.data?.detail)
    ?? 'products.errors.save';
}

function upsertCachedProductPage(opts: {
  queryClient: QueryClient;
  session: SessionSnapshot;
  page: number;
  product: Product;
  isEdit: boolean;
}) {
  if (typeof opts.queryClient.setQueryData !== 'function') return;
  const targetPage = opts.isEdit ? opts.page : 0;
  opts.queryClient.setQueryData<PageResponse<Product>>(
    [...PRODUCT_QUERY_KEY, opts.session.sellerId, opts.session.generation, targetPage],
    (current) => {
      if (!current) return current;
      if (opts.isEdit) {
        return {
          ...current,
          content: current.content.map((item) => (item.id === opts.product.id ? opts.product : item)),
        };
      }
      const deduped = current.content.filter((item) => item.id !== opts.product.id);
      return {
        ...current,
        content: [opts.product, ...deduped].slice(0, current.size || PRODUCTS_PAGE_SIZE),
        totalElements: current.totalElements + 1,
      };
    },
  );
}

type ParsedProductPayload = NonNullable<ReturnType<typeof parseProductFormValues>>;

async function submitMultipartProduct(
  editingProductId: string | null,
  formData: FormData,
): Promise<Product | null> {
  const config = { headers: { 'Content-Type': 'multipart/form-data' } };
  const res = editingProductId
    ? await api.put<Product>(`/api/products/${editingProductId}`, formData, config)
    : await api.post<Product>('/api/products', formData, config);
  return res?.data ?? null;
}

async function submitJsonProduct(
  editingProductId: string | null,
  payload: ParsedProductPayload,
): Promise<Product | null> {
  const res = editingProductId
    ? await api.put<Product>(`/api/products/${editingProductId}`, payload)
    : await api.post<Product>('/api/products', payload);
  return res?.data ?? null;
}

async function saveProductRequest(opts: {
  editingProductId: string | null;
  payload: ParsedProductPayload;
  selectedImage: File | null;
  session: SessionSnapshot;
  setProductPage: (page: number) => void;
}): Promise<Product | null> {
  const data = opts.selectedImage
    ? await submitMultipartProduct(
      opts.editingProductId,
      buildProductFormData({ payload: opts.payload, selectedImage: opts.selectedImage }),
    )
    : await submitJsonProduct(opts.editingProductId, opts.payload);
  if (!opts.editingProductId && authStorage.isCurrentSession(opts.session)) {
    opts.setProductPage(0);
  }
  return data;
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

async function submitProductWithMediaDraft(opts: {
  editingProductId: string | null;
  payload: ParsedProductPayload;
  media: MediaSnapshot;
  onProgress: (key: string, ratio: number | null) => void;
  session: SessionSnapshot;
  setProductPage: (page: number) => void;
  onStagedIds: (ids: string[]) => void;
}): Promise<Product | null> {
  const prepared = await uploadProductMediaDraft(opts.media, opts.onProgress);
  opts.onStagedIds(prepared.uploadedPublicIds);
  const body = { ...opts.payload, media: prepared.media };
  const res = opts.editingProductId
    ? await longRunningApi.put<Product>(`/api/products/${opts.editingProductId}`, body)
    : await longRunningApi.post<Product>('/api/products', body);
  if (!opts.editingProductId && authStorage.isCurrentSession(opts.session)) {
    opts.setProductPage(0);
  }
  return res?.data ?? null;
}

async function handleFailedProductSave(
  error: unknown,
  uploadedPublicIds: string[],
  session: SessionSnapshot,
  setModalError: (error: string | null) => void,
) {
  const staged = error instanceof StagedUploadError ? error.uploadedPublicIds : uploadedPublicIds;
  if (staged.length > 0) {
    await discardStagedMedia(staged);
  }
  if (authStorage.isCurrentSession(session)) {
    setModalError(productSaveError(error));
  }
}

async function executeProductSave(opts: {
  session: SessionSnapshot;
  editingProductId: string | null;
  selectedImage: File | null;
  media: MediaSnapshot | null;
  onProgress: (key: string, ratio: number | null) => void;
  payload: ParsedProductPayload;
  setModalError: (error: string | null) => void;
  setIsSubmitting: (submitting: boolean) => void;
  setProductPage: (page: number) => void;
  upsertCachedProduct: (product: Product, isEdit: boolean) => void;
  invalidateProducts: () => Promise<void>;
  closeModal: () => void;
}) {
  opts.setIsSubmitting(true);
  opts.setModalError(null);
  let uploadedPublicIds: string[] = [];
  try {
    const savedProduct = opts.media
      ? await submitProductWithMediaDraft({
        editingProductId: opts.editingProductId,
        payload: opts.payload,
        media: opts.media,
        onProgress: opts.onProgress,
        session: opts.session,
        setProductPage: opts.setProductPage,
        onStagedIds: (ids) => { uploadedPublicIds = ids; },
      })
      : await saveProductRequest({
        editingProductId: opts.editingProductId,
        payload: opts.payload,
        selectedImage: opts.selectedImage,
        session: opts.session,
        setProductPage: opts.setProductPage,
      });
    if (!authStorage.isCurrentSession(opts.session)) return;
    if (savedProduct?.id) {
      opts.upsertCachedProduct(savedProduct, Boolean(opts.editingProductId));
    }
    opts.closeModal();
    void opts.invalidateProducts();
  } catch (error) {
    await handleFailedProductSave(error, uploadedPublicIds, opts.session, opts.setModalError);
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
  upsertCachedProduct: (product: Product, isEdit: boolean) => void;
  invalidateProducts: () => Promise<void>;
  closeModal: () => void;
}) {
  return useCallback(async (media: MediaSnapshot | null = null, onProgress: (key: string, ratio: number | null) => void = () => {}) => {
    if (!authStorage.isCurrentSession(opts.session)) return;
    const payload = parseProductFormValues(opts.formData);
    if (!payload) {
      opts.setModalError('products.errors.invalid');
      return;
    }
    await executeProductSave({
      ...opts,
      payload,
      media,
      onProgress,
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
  upsertCachedProduct: (product: Product, isEdit: boolean) => void,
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
    setModalError, setIsSubmitting, setProductPage, upsertCachedProduct, invalidateProducts, closeModal: controls.closeModal,
  });

  return {
    modalError, setModalError, isModalOpen, isSubmitting, editingProductId, formData,
    imagePreview: imagePicker.imagePreview, handleImageChange: imagePicker.handleImageChange,
    handleInputChange, handleSubmit, ...controls,
  };
}

function buildInlineStockBody(product: Product, nextQty: number) {
  return {
    name: product.name,
    description: product.description || '',
    price: product.price,
    category: product.category || 'General',
    stockQuantity: nextQty,
  };
}

async function saveInlineProductStock(ctx: {
  session: SessionSnapshot;
  product: Product;
  nextQty: number;
  upsertCachedProduct: (product: Product, isEdit: boolean) => void;
  invalidateProducts: () => Promise<void>;
  setInlineStockId: (id: string | null) => void;
  setIsSavingInlineStock: (saving: boolean) => void;
}) {
  ctx.setIsSavingInlineStock(true);
  try {
    const res = await api.put<Product>(`/api/products/${ctx.product.id}`, buildInlineStockBody(ctx.product, ctx.nextQty));
    if (!authStorage.isCurrentSession(ctx.session)) return;
    if (res?.data?.id) ctx.upsertCachedProduct(res.data, true);
    ctx.setInlineStockId(null);
    toastSuccess('products.inlineStock.saved');
    void ctx.invalidateProducts();
  } catch {
    if (authStorage.isCurrentSession(ctx.session)) toastError('products.errors.save');
  } finally {
    if (authStorage.isCurrentSession(ctx.session)) ctx.setIsSavingInlineStock(false);
  }
}

function useInlineStockEditor(
  session: SessionSnapshot,
  upsertCachedProduct: (product: Product, isEdit: boolean) => void,
  invalidateProducts: () => Promise<void>,
) {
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
      session, product, nextQty, upsertCachedProduct, invalidateProducts, setInlineStockId, setIsSavingInlineStock,
    });
  }, [session, isSavingInlineStock, inlineStockValue, upsertCachedProduct, invalidateProducts]);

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
  const upsertCachedProduct = useCallback(
    (product: Product, isEdit: boolean) =>
      upsertCachedProductPage({ queryClient, session, page: productPage, product, isEdit }),
    [queryClient, session, productPage],
  );
  const invalidateProducts = useCallback(() => invalidateProductsCache(queryClient, session), [queryClient, session]);
  const modal = useProductModalState(session, upsertCachedProduct, invalidateProducts, setProductPage);
  const inlineStock = useInlineStockEditor(session, upsertCachedProduct, invalidateProducts);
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
