'use client';

import { PageHeader, Button, Table, Badge, GlassSurface, Select } from '@/components/ui/commerce';
import { DashboardGlyph } from '@/components/ui/dashboard-glyph';
import { ProductMobileCards } from './components/ProductMobileCards';
import type { Product } from './types';
import { useDialogFocus } from '@/hooks/useDialogFocus';
import React, { useCallback, useDeferredValue, useEffect, useMemo, useState } from 'react';
import { AxiosError } from 'axios';
import api, { longRunningApi } from '@/lib/api';
import { keepPreviousData, useQuery, useQueryClient } from '@tanstack/react-query';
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
  Filter,
  ArrowUpDown,
  TrendingUp,
  Banknote
} from 'lucide-react';
import Image from 'next/image';
import { EmptyState } from '@/components/EmptyState';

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
type StockFilter = 'ALL' | 'IN_STOCK' | 'OUT_OF_STOCK';
type ProductSort = 'NAME' | 'PRICE_ASC' | 'PRICE_DESC' | 'STOCK_DESC';

function getAxiosErrorMessage(error: unknown, fallback: string): string {
  const axiosError = error as AxiosError<{ detail?: string; message?: string }>;
  return axiosError.response?.data?.detail || axiosError.response?.data?.message || fallback;
}

async function fetchProductsPage(page: number, signal?: AbortSignal): Promise<PageResponse<Product>> {
  const response = await api.get<PageResponse<Product>>('/api/products', {
    params: { page, size: PRODUCTS_PAGE_SIZE },
    signal,
  });
  return response.data;
}

export default function ProductsPage() {
  const queryClient = useQueryClient();
  const [productPage, setProductPage] = useState(0);
  const [error, setError] = useState<string | null>(null);
  const [modalError, setModalError] = useState<string | null>(null);
  const [importError, setImportError] = useState<string | null>(null);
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
  const [selectedCsvFile, setSelectedCsvFile] = useState<File | null>(null);
  const [importSuccessMsg, setImportSuccessMsg] = useState<string | null>(null);

  useDialogFocus('product-modal-title', isModalOpen);
  useDialogFocus('import-modal-title', isImportModalOpen);

  const productsQuery = useQuery({
    queryKey: [...PRODUCT_QUERY_KEY, productPage],
    queryFn: ({ signal }) => fetchProductsPage(productPage, signal),
    placeholderData: keepPreviousData,
    staleTime: PRODUCT_STALE_TIME_MS,
  });

  const products = useMemo(() => productsQuery.data?.content ?? [], [productsQuery.data?.content]);
  const currentPage = productsQuery.data?.number ?? productPage;
  const totalPages = productsQuery.data?.totalPages ?? 0;
  const totalElements = productsQuery.data?.totalElements ?? products.length;
  const isInitialLoading = productsQuery.isLoading && products.length === 0;
  const pageError = error || (productsQuery.isError
    ? getAxiosErrorMessage(productsQuery.error, 'Impossible de charger les produits. Veuillez réessayer.')
    : null);

  const invalidateProducts = useCallback(async () => {
    await queryClient.invalidateQueries({ queryKey: PRODUCT_QUERY_KEY });
  }, [queryClient]);

  const stats = useMemo(() => {
    const total = totalElements;
    const inStock = products.filter(p => p.stockQuantity > 0).length;
    const outOfStock = products.length - inStock;
    const totalValue = products.reduce((acc, p) => acc + (p.price * p.stockQuantity), 0);
    return { total, inStock, outOfStock, totalValue };
  }, [products, totalElements]);

  const deferredSearchQuery = useDeferredValue(searchQuery);

  const filteredProducts = useMemo(() => {
    const normalizedSearch = deferredSearchQuery.trim().toLocaleLowerCase();
    const matchingProducts = products.filter((product) => {
      const matchesSearch = !normalizedSearch
        || product.name.toLocaleLowerCase().includes(normalizedSearch)
        || product.id.toLocaleLowerCase().includes(normalizedSearch)
        || (product.category ?? '').toLocaleLowerCase().includes(normalizedSearch);
      const matchesStock = stockFilter === 'ALL'
        || (stockFilter === 'IN_STOCK' ? product.stockQuantity > 0 : product.stockQuantity === 0);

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
    if (filteredProducts.length === 0) return;
    const headers = ['ID', 'Name', 'Price', 'Stock Quantity', 'Category'];
    const csvRows = filteredProducts.map(p =>
      [p.id, `"${p.name.replace(/"/g, '""')}"`, p.price, p.stockQuantity, p.category || 'General'].join(',')
    );
    const csvContent = [headers.join(','), ...csvRows].join('\n');
    const blob = new Blob([csvContent], { type: 'text/csv;charset=utf-8;' });
    const url = URL.createObjectURL(blob);
    const link = document.createElement('a');
    link.setAttribute('href', url);
    link.setAttribute('download', 'products_export.csv');
    document.body.appendChild(link);
    link.click();
    document.body.removeChild(link);
    URL.revokeObjectURL(url);
  }, [filteredProducts]);

  const handleInputChange = useCallback((e: React.ChangeEvent<HTMLInputElement | HTMLTextAreaElement | HTMLSelectElement>) => {
    const { name, value } = e.target;
    setFormData((prev) => ({ ...prev, [name]: value }));
  }, []);

  const downloadCsvTemplate = useCallback(() => {
    const headers = 'name,description,price,category,stock';
    const sampleRow = 'Sample Product,A great product,19.99,General,100';
    const csvContent = `${headers}\n${sampleRow}`;
    const blob = new Blob([csvContent], { type: 'text/csv;charset=utf-8;' });
    const url = URL.createObjectURL(blob);
    const link = document.createElement('a');
    link.setAttribute('href', url);
    link.setAttribute('download', 'products_template.csv');
    document.body.appendChild(link);
    link.click();
    document.body.removeChild(link);
    URL.revokeObjectURL(url);
  }, []);

  const handleImageChange = useCallback((e: React.ChangeEvent<HTMLInputElement>) => {
    if (e.target.files && e.target.files[0]) {
      const file = e.target.files[0];
      setSelectedImage(file);
      const reader = new FileReader();
      reader.onloadend = () => {
        setImagePreview(reader.result as string);
      };
      reader.readAsDataURL(file);
    }
  }, []);

  const handleCsvChange = useCallback((e: React.ChangeEvent<HTMLInputElement>) => {
    if (e.target.files && e.target.files[0]) {
      setSelectedCsvFile(e.target.files[0]);
    }
  }, []);

  const handleDelete = async (productId: string) => {
    if (!confirm('Are you sure you want to delete this product? It will be removed from your inventory and AI search.')) {
      return;
    }
    try {
      await api.delete(`/api/products/${productId}`);
      await invalidateProducts();
    } catch (err) {
      setError(getAxiosErrorMessage(err, 'Failed to delete product.'));
    }
  };

  const handleSubmit = async () => {
    const price = Number(formData.price);
    const stockQuantity = Number(formData.stockQuantity);

    if (!formData.name.trim() || !Number.isFinite(price) || price < 0 || !Number.isInteger(stockQuantity) || stockQuantity < 0) {
      setModalError('Indique un nom, un prix valide et une quantité de stock positive ou nulle.');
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
        setProductPage(0);
      }
      await invalidateProducts();
      closeModal();
    } catch (err) {
      setModalError(getAxiosErrorMessage(err, 'Enregistrement impossible. Vérifiez les champs et réessayez.'));
    } finally {
      setIsSubmitting(false);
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
    const action = new URLSearchParams(window.location.search).get('action');
    if (action === 'new') {
      openAddModal();
    }
  }, [openAddModal]);

  useEffect(() => {
    if (!isModalOpen && !isImportModalOpen) return;

    const closeOnEscape = (event: KeyboardEvent) => {
      if (event.key !== 'Escape' || isSubmitting) return;
      setIsModalOpen(false);
      setIsImportModalOpen(false);
    };

    window.addEventListener('keydown', closeOnEscape);
    return () => window.removeEventListener('keydown', closeOnEscape);
  }, [isImportModalOpen, isModalOpen, isSubmitting]);

  const openEditModal = (product: Product) => {
    setEditingProductId(product.id);
    setFormData({
      name: product.name,
      description: product.description || '',
      price: product.price.toString(),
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

  const handleImportSubmit = async () => {
    if (!selectedCsvFile) return;
    try {
      setIsSubmitting(true);
      setImportError(null);
      const data = new FormData();
      data.append('file', selectedCsvFile);
      const response = await longRunningApi.post('/api/products/bulk-import', data, { headers: { 'Content-Type': 'multipart/form-data' } });
      setImportSuccessMsg(`Successfully imported ${response.data.importedCount} produits!`);
      setProductPage(0);
      await invalidateProducts();
      setTimeout(() => setIsImportModalOpen(false), 2000);
    } catch (err) {
      setImportError(getAxiosErrorMessage(err, 'Failed to import products. Please check your CSV format and try again.'));
    } finally {
      setIsSubmitting(false);
    }
  };

  if (isInitialLoading) {
    return (
      <div className="flex flex-col items-center justify-center min-h-[60vh]">
        <div className="rounded-lg border border-border bg-white p-4 shadow-sm">
          <Loader2 className="h-8 w-8 animate-spin text-primary" />
        </div>
        <p className="mt-4 text-sm font-medium text-muted-foreground">Chargement du catalogue…</p>
      </div>
    );
  }

  return (
    <div className="ui-page commerce-products-page">
      {/* Page-level Error Banner */}
      {pageError && (
        <div className="animate-fade-in-up flex items-center gap-3 rounded-lg border border-destructive/20 bg-destructive/10 px-4 py-3">
          <AlertCircle className="h-5 w-5 shrink-0 text-destructive" />
          <p className="flex-1 text-sm font-medium text-destructive">{pageError}</p>
          {productsQuery.isError ? (
            <button
              onClick={() => { setError(null); void productsQuery.refetch(); }}
              disabled={productsQuery.isFetching}
              className="text-sm font-semibold text-destructive disabled:opacity-50"
            >
              {productsQuery.isFetching ? 'Chargement…' : 'Réessayer'}
            </button>
          ) : (
            <button onClick={() => setError(null)} aria-label="Fermer l’erreur" className="text-destructive transition-colors hover:text-destructive">
              <X className="h-4 w-4" />
            </button>
          )}
        </div>
      )}

      {/* Page Header */}
      <PageHeader title="Produits" description="Gérez votre catalogue, vos prix et vos stocks." actions={
        <div className="flex flex-wrap items-center gap-3">
          <Button
            onClick={exportToCSV}
            disabled={filteredProducts.length === 0}
            variant="secondary"
            title="Exporter les produits affichés"
          >
            <Download className="h-4 w-4" /> Exporter
          </Button>
          <Button
            onClick={() => { setImportError(null); setImportSuccessMsg(null); setSelectedCsvFile(null); setIsImportModalOpen(true); }}
            variant="secondary"
          >
            <UploadCloud className="h-4 w-4" /> Import groupé
          </Button>
          <Button
            onClick={openAddModal}
            variant="primary"
          >
            <Plus className="h-5 w-5" /> Nouveau produit
          </Button>
        </div>
      } />

      {/* Stats Row */}
      <div className="grid grid-cols-1 sm:grid-cols-2 xl:grid-cols-4 gap-4">
        <div className="stat-card">
          <div className="flex items-start justify-between">
            <div>
              <p className="text-sm font-medium text-muted-foreground">Produits</p>
              <h3 className="mt-1 text-2xl font-semibold break-words text-foreground">{stats.total}</h3>
            </div>
            <span className="commerce-icon-tile" data-tone="info">
              <DashboardGlyph name="catalog" />
            </span>
          </div>
          <p className="mt-4 flex items-center gap-1 text-xs text-muted-foreground">
            <TrendingUp className="h-3 w-3 text-success" /> Produits du catalogue
          </p>
        </div>
        <div className="stat-card">
          <div className="flex items-start justify-between">
            <div>
              <p className="text-sm font-medium text-muted-foreground">En stock</p>
              <h3 className="mt-1 text-2xl font-semibold break-words text-foreground">{stats.inStock}</h3>
            </div>
            <span className="commerce-icon-tile" data-tone="success">
              <DashboardGlyph name="stock" />
            </span>
          </div>
          <p className="mt-4 text-xs text-muted-foreground">Sur cette page</p>
        </div>
        <div className="stat-card">
          <div className="flex items-start justify-between">
            <div>
              <p className="text-sm font-medium text-muted-foreground">Rupture de stock</p>
              <h3 className="mt-1 text-2xl font-semibold break-words text-foreground">{stats.outOfStock}</h3>
            </div>
            <span className="commerce-icon-tile" data-tone="danger">
              <DashboardGlyph name="alert" />
            </span>
          </div>
          <p className="mt-4 text-xs text-muted-foreground">Sur cette page</p>
        </div>
        <div className="stat-card">
          <div className="flex items-start justify-between">
            <div>
              <p className="text-sm font-medium text-muted-foreground">Valeur du stock</p>
              <h3 className="mt-1 text-2xl font-semibold break-words text-foreground">{Number(stats.totalValue || 0).toLocaleString('fr-FR')} MAD</h3>
            </div>
            <span className="commerce-icon-tile" data-tone="success">
              <DashboardGlyph name="revenue" />
            </span>
          </div>
          <p className="mt-4 text-xs text-muted-foreground">Valeur de cette page</p>
        </div>
      </div>

      {/* Main Content: Table */}
      <div className="card-solid commerce-product-collection overflow-hidden rounded-lg">
        <div className="commerce-product-toolbar flex flex-col items-center justify-between gap-4 border-b border-border p-4 sm:flex-row sm:p-5">
          <div className="relative w-full sm:w-96">
            <Search className="absolute left-4 top-1/2 h-4 w-4 -translate-y-1/2 text-muted-foreground" />
            <input
              type="text"
              aria-label="Rechercher un produit"
              placeholder="Rechercher un produit…"
              value={searchQuery}
              onChange={(e) => setSearchQuery(e.target.value)}
              className="w-full rounded-lg border border-input bg-white py-2.5 pl-12 pr-4 text-sm text-foreground shadow-sm transition-[background-color,border-color,color,box-shadow,opacity] placeholder:text-muted-foreground focus:border-primaire focus:outline-none focus:ring-4 focus:ring-primaire/20"
            />
          </div>
          <div className="flex w-full flex-wrap items-center gap-2 sm:w-auto sm:flex-nowrap">
            {productsQuery.isFetching && (
              <Loader2 className="h-4 w-4 animate-spin text-muted-foreground" aria-label="Mise à jour de l’inventaire" />
            )}
            <Select
              id="product-stock-filter"
              value={stockFilter}
              onValueChange={(val) => setStockFilter(val as StockFilter)}
              ariaLabel="Filtrer par état de stock"
              className="w-full sm:w-44"
              options={[
                { value: 'ALL', label: 'Tous les stocks' },
                { value: 'IN_STOCK', label: 'En stock' },
                { value: 'OUT_OF_STOCK', label: 'Rupture' },
              ]}
            />
            <Select
              id="product-sort-by"
              value={sortBy}
              onValueChange={(val) => setSortBy(val as ProductSort)}
              ariaLabel="Trier les produits"
              className="w-full sm:w-44"
              options={[
                { value: 'NAME', label: 'Nom A–Z' },
                { value: 'PRICE_ASC', label: 'Prix croissant' },
                { value: 'PRICE_DESC', label: 'Prix décroissant' },
                { value: 'STOCK_DESC', label: 'Stock décroissant' },
              ]}
            />
          </div>
        </div>
        {productsQuery.isError && products.length === 0 ? (
          <div role="status" className="p-12 text-center text-muted-foreground">
            Le catalogue est temporairement indisponible. Réessayez le chargement ci-dessus.
          </div>
        ) : filteredProducts.length === 0 ? (
          <EmptyState
            icon={Package}
            title="Aucun produit trouvé"
            description="Ajuste ta recherche ou ajoute ton premier produit pour enrichir ton catalogue IA."
            action={{
              label: 'Ajouter un produit',
              onClick: openAddModal,
              icon: Plus,
            }}
            className="my-8 border-0 shadow-none py-12"
          />
        ) : (
          <>
          <ProductMobileCards products={filteredProducts} onEdit={openEditModal} onDelete={handleDelete} />
          <div className="commerce-product-table overflow-x-auto">
            <Table className="min-w-[660px]">
              <thead>
                <tr className="bg-muted text-xs font-bold uppercase text-muted-foreground">
                  <th scope="col" className="px-8 py-5">Produit</th>
                  <th scope="col" className="px-6 py-5">Disponibilité</th>
                  <th scope="col" className="px-6 py-5">Stock</th>
                  <th scope="col" className="px-6 py-5">Prix (MAD)</th>
                  <th scope="col" className="px-8 py-5 text-right">Actions</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-slate-100">
                {filteredProducts.map((product) => (
                  <tr key={product.id} className="group transition-colors hover:bg-muted">
                    <td className="px-8 py-5">
                      <div className="flex items-center gap-4">
                        <div className="relative h-12 w-12 shrink-0 overflow-hidden rounded-lg bg-muted ring-1 ring-slate-100 flex items-center justify-center">
                          {product.coverImageUrl ? (
                            <Image
                              src={product.coverImageUrl}
                              alt={product.name}
                              fill
                              sizes="48px"
                              className="object-cover"
                            />
                          ) : (
                            <Package className="h-6 w-6 text-muted-foreground" />
                          )}
                        </div>
                        <div className="min-w-0 max-w-[260px]">
                          <p className="truncate text-sm font-bold text-foreground transition-colors group-hover:text-primary">{product.name}</p>
                          <p className="mt-1 text-xs font-medium text-muted-foreground">{product.category || 'General'}</p>
                        </div>
                      </div>
                    </td>
                    <td className="px-6 py-5">
                      <Badge tone={product.stockQuantity > 0 ? 'success' : 'danger'}>
                        <DashboardGlyph name={product.stockQuantity > 0 ? 'stock-status' : 'alert'} className="h-4 w-4 shrink-0" />
                        {product.stockQuantity > 0 ? 'En stock' : 'Rupture'}
                      </Badge>
                    </td>
                    <td className="px-6 py-5">
                      <span className="text-sm font-medium text-foreground">{product.stockQuantity} <span className="ml-1 text-muted-foreground">unités</span></span>
                    </td>
                    <td className="px-6 py-5">
                      <span className="whitespace-nowrap text-sm font-semibold tabular-nums text-foreground">{Number(product.price || 0).toLocaleString('fr-FR')} MAD</span>
                    </td>
                    <td className="px-8 py-5 text-right">
                      <div className="flex justify-end items-center gap-2">
                        <button
                          onClick={() => openEditModal(product)}
                          className="flex h-10 w-10 items-center justify-center rounded-lg text-muted-foreground transition-[background-color,border-color,color,box-shadow,opacity] hover:bg-muted hover:text-foreground"
                          aria-label={`Modifier ${product.name}`}
                          title={`Modifier ${product.name}`}
                        >
                          <Pencil className="h-4 w-4" />
                        </button>
                        <button
                          onClick={() => handleDelete(product.id)}
                          className="flex h-10 w-10 items-center justify-center rounded-lg text-muted-foreground transition-[background-color,border-color,color,box-shadow,opacity] hover:bg-destructive/10 hover:text-destructive"
                          aria-label={`Supprimer ${product.name}`}
                          title={`Supprimer ${product.name}`}
                        >
                          <Trash2 className="h-5 w-5" />
                        </button>
                      </div>
                    </td>
                  </tr>
                ))}
              </tbody>
            </Table>
          </div>
          </>
        )}
        {totalPages > 1 && (
          <div className="flex flex-col gap-3 border-t border-border px-4 py-4 sm:flex-row sm:items-center sm:justify-between sm:px-6">
            <p className="text-sm font-medium text-muted-foreground">
              Page {currentPage + 1} sur {totalPages} · {totalElements.toLocaleString()} produits
            </p>
            <div className="flex items-center gap-2">
              <button
                type="button"
                onClick={() => setProductPage((page) => Math.max(0, page - 1))}
                disabled={currentPage === 0 || productsQuery.isFetching}
                className="btn-premium px-3 py-2 disabled:cursor-not-allowed disabled:opacity-50"
              >
                Précédent
              </button>
              <button
                type="button"
                onClick={() => setProductPage((page) => page + 1)}
                disabled={productsQuery.data?.last || productsQuery.isFetching}
                className="btn-premium px-3 py-2 disabled:cursor-not-allowed disabled:opacity-50"
              >
                Suivant
              </button>
            </div>
          </div>
        )}
      </div>

      {/* Product Modal */}
      {isModalOpen && (
        <div className="fixed inset-0 z-[100] flex items-center justify-center p-4 sm:p-6" role="dialog" aria-modal="true" aria-labelledby="product-modal-title">
          <button type="button" className="ui-dialog-backdrop absolute inset-0" onClick={closeModal} aria-label="Fermer la fenêtre produit" />
          <GlassSurface variant="dialog" className="animate-scale-in relative w-full max-w-2xl overflow-hidden">
            <div className="flex items-center justify-between border-b border-border p-5">
              <h2 id="product-modal-title" className="text-xl font-semibold tracking-tight text-foreground">{editingProductId ? 'Modifier le produit' : 'Ajouter un produit'}</h2>
              <button type="button" onClick={closeModal} className="rounded-lg p-1 text-muted-foreground hover:bg-muted hover:text-foreground" aria-label="Fermer"><X className="h-6 w-6" /></button>
            </div>

            <div className="custom-scrollbar max-h-[70vh] space-y-6 overflow-y-auto p-6 sm:p-8">
              {/* Modal Error Message */}
              {modalError && (
                <div className="animate-fade-in-up flex items-start gap-3 rounded-lg border border-destructive/20 bg-destructive/10 px-4 py-3">
                  <AlertCircle className="mt-0.5 h-5 w-5 shrink-0 text-destructive" />
                  <div className="flex-1 min-w-0">
                    <p className="text-sm font-bold text-destructive">Enregistrement impossible</p>
                    <p className="mt-1 text-xs text-destructive">{modalError}</p>
                  </div>
                  <button onClick={() => setModalError(null)} className="shrink-0 text-destructive transition-colors hover:text-destructive">
                    <X className="h-4 w-4" />
                  </button>
                </div>
              )}

              <div className="grid grid-cols-1 gap-5 md:grid-cols-[190px_minmax(0,1fr)]">
                {/* 1. Image upload area - compact & balanced */}
                <div className="flex flex-col">
                  <span className="mb-1.5 text-xs font-bold uppercase tracking-wider text-muted-foreground">Visuel</span>
                  <label htmlFor="product-image" className="group relative block flex-1 cursor-pointer">
                    <input id="product-image" type="file" className="hidden" accept="image/*" onChange={handleImageChange} />
                    <div className="relative flex h-full min-h-[160px] w-full flex-col items-center justify-center gap-2 overflow-hidden rounded-lg border-2 border-dashed border-input bg-muted p-3 text-center transition-[background-color,border-color,color,box-shadow,opacity] group-hover:border-primaire group-hover:bg-primaire/[0.04]">
                      {imagePreview ? (
                        <>
                          {/* eslint-disable-next-line @next/next/no-img-element */}
                          <img src={imagePreview} className="absolute inset-0 h-full w-full object-cover" alt="Aperçu du produit" />
                          <div className="absolute inset-0 flex flex-col items-center justify-center gap-1.5 bg-black/45 p-2 opacity-0 transition-opacity group-hover:opacity-100">
                            <UploadCloud className="h-6 w-6 text-white" />
                            <span className="rounded-full bg-white/95 px-2.5 py-1 text-xs font-bold text-foreground shadow-sm">Changer</span>
                          </div>
                        </>
                      ) : (
                        <>
                          <div className="flex h-10 w-10 items-center justify-center rounded-full bg-white text-muted-foreground shadow-sm group-hover:text-primaire">
                            <UploadCloud className="h-5 w-5" />
                          </div>
                          <p className="text-xs font-semibold text-foreground">Ajouter une photo</p>
                          <p className="text-xs font-medium text-muted-foreground">Format conseillé : 1200×800</p>
                        </>
                      )}
                    </div>
                  </label>
                </div>

                {/* 2. Core Product Fields */}
                <div className="space-y-4">
                  <div className="space-y-1.5">
                    <label htmlFor="product-name" className="text-xs font-bold uppercase tracking-wider text-muted-foreground">Nom du produit</label>
                    <input
                      id="product-name"
                      name="name"
                      required
                      value={formData.name}
                      onChange={handleInputChange}
                      className="input-premium"
                      placeholder="Ex. : Écharpe en soie"
                    />
                  </div>
                  <div className="space-y-1.5">
                    <label htmlFor="product-category" className="text-xs font-bold uppercase tracking-wider text-muted-foreground">Catégorie</label>
                    <select
                      id="product-category"
                      name="category"
                      value={formData.category}
                      onChange={handleInputChange}
                      className="input-premium appearance-none"
                    >
                      <option value="General">General</option>
                      <option value="Fashion">Fashion</option>
                      <option value="Electronics">Electronics</option>
                      <option value="Home">Home</option>
                    </select>
                  </div>
                  <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
                    <div className="space-y-1.5">
                      <label htmlFor="product-price" className="text-xs font-bold uppercase tracking-wider text-muted-foreground">Prix (MAD)</label>
                      <div className="relative">
                        <Banknote className="absolute left-3.5 top-1/2 -translate-y-1/2 h-4 w-4 text-muted-foreground" />
                        <input
                          id="product-price"
                          type="number"
                          name="price"
                          value={formData.price}
                          onChange={handleInputChange}
                          className="input-premium pl-9 tabular-nums"
                          placeholder="0.00"
                          min="0"
                          step="0.01"
                          required
                        />
                      </div>
                    </div>
                    <div className="space-y-1.5">
                      <label htmlFor="product-stock" className="text-xs font-bold uppercase tracking-wider text-muted-foreground">Quantité stock</label>
                      <input
                        id="product-stock"
                        type="number"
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
                <label htmlFor="product-description" className="text-xs font-bold uppercase tracking-wider text-muted-foreground">Description</label>
                <textarea
                  id="product-description"
                  name="description"
                  value={formData.description}
                  onChange={handleInputChange}
                  rows={3}
                  className="input-premium resize-none"
                  placeholder="Décrivez ce produit pour vos clients…"
                />
              </div>
            </div>

            <div className="flex items-center justify-end gap-3 border-t border-border bg-muted p-5">
              <button type="button" onClick={closeModal} className="btn-ghost">Annuler</button>
              <button
                type="button"
                onClick={handleSubmit}
                disabled={isSubmitting}
                className="btn-brand min-w-[140px]"
              >
                {isSubmitting ? <Loader2 className="h-5 w-5 animate-spin mx-auto" /> : (editingProductId ? 'Enregistrer' : 'Créer le produit')}
              </button>
            </div>
          </GlassSurface>
        </div>
      )}

      {/* Bulk Import Modal */}
      {isImportModalOpen && (
        <div className="fixed inset-0 z-[100] flex items-center justify-center p-4" role="dialog" aria-modal="true" aria-labelledby="import-modal-title">
          <button type="button" className="ui-dialog-backdrop absolute inset-0" onClick={() => setIsImportModalOpen(false)} aria-label="Fermer l’importation" />
          <GlassSurface variant="dialog" className="animate-scale-in relative w-full max-w-lg overflow-hidden">
            <div className="flex items-center justify-between border-b border-border p-5">
              <h2 id="import-modal-title" className="text-xl font-semibold tracking-tight text-foreground">Importation groupée</h2>
              <button type="button" onClick={() => setIsImportModalOpen(false)} className="rounded-lg p-1 text-muted-foreground hover:bg-muted hover:text-foreground" aria-label="Fermer"><X className="h-6 w-6" /></button>
            </div>

            <div className="space-y-6 p-6 sm:p-8">
              {/* Import Error Message */}
              {importError && (
                <div className="animate-fade-in-up flex items-start gap-3 rounded-lg border border-destructive/20 bg-destructive/10 px-4 py-3">
                  <AlertCircle className="mt-0.5 h-5 w-5 shrink-0 text-destructive" />
                  <div className="flex-1 min-w-0">
                    <p className="text-sm font-bold text-destructive">Importation impossible</p>
                    <p className="mt-1 text-xs text-destructive">{importError}</p>
                  </div>
                  <button onClick={() => setImportError(null)} className="shrink-0 text-destructive transition-colors hover:text-destructive">
                    <X className="h-4 w-4" />
                  </button>
                </div>
              )}

              {importSuccessMsg && (
                <div className="rounded-lg border border-success/20 bg-success/10 p-4 text-center text-sm font-bold text-success">
                  {importSuccessMsg}
                </div>
              )}

              <div className="space-y-2">
                <p className="text-sm text-muted-foreground">Importez votre catalogue au format CSV pour mettre à jour votre inventaire.</p>
                <button
                  onClick={downloadCsvTemplate}
                  className="text-xs font-bold uppercase text-primary underline underline-offset-4 transition-colors hover:text-primary"
                >
                  Télécharger le modèle CSV
                </button>
              </div>

              <label htmlFor="products-csv" className="block group">
                <input id="products-csv" type="file" className="hidden" accept=".csv,text/csv" onChange={handleCsvChange} />
                <div className="flex aspect-video cursor-pointer flex-col items-center justify-center gap-4 rounded-lg border-2 border-dashed border-input bg-muted transition-[background-color,border-color,color,box-shadow,opacity] group-hover:border-primary/30 group-hover:bg-muted/40">
                   <UploadCloud className="h-10 w-10 text-muted-foreground transition-colors group-hover:text-primary" />
                   {selectedCsvFile ? (
                     <div className="text-center">
                       <p className="text-sm font-bold text-foreground">{selectedCsvFile.name}</p>
                       <p className="text-xs text-muted-foreground mt-1">Prêt pour l’importation</p>
                     </div>
                   ) : (
                     <p className="text-sm font-semibold text-foreground">Sélectionner un fichier CSV</p>
                   )}
                </div>
              </label>
            </div>

            <div className="flex items-center justify-end gap-3 border-t border-border bg-muted p-5">
              <button type="button" onClick={() => setIsImportModalOpen(false)} className="btn-ghost">Annuler</button>
              <button
                type="button"
                onClick={handleImportSubmit}
                disabled={isSubmitting || !selectedCsvFile}
                className="btn-brand min-w-[140px]"
              >
                {isSubmitting ? <Loader2 className="h-5 w-5 animate-spin mx-auto" /> : 'Importer'}
              </button>
            </div>
          </GlassSurface>
        </div>
      )}
    </div>
  );
}
