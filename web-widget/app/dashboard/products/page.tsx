'use client';

import React, { useCallback, useEffect, useMemo, useState } from 'react';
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
  CheckCircle2,
  AlertTriangle,
  Layers,
  TrendingUp,
  DollarSign
} from 'lucide-react';
import { AxiosError } from 'axios';
import Image from 'next/image';

interface Product {
  id: string;
  name: string;
  price: number;
  stockQuantity: number;
  coverImageUrl?: string;
  description?: string;
  category?: string;
}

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

function getAxiosErrorMessage(error: unknown, fallback: string): string {
  const axiosError = error as AxiosError<{ detail?: string; message?: string }>;
  return axiosError.response?.data?.detail || axiosError.response?.data?.message || fallback;
}

async function fetchProductsPage(page: number): Promise<PageResponse<Product>> {
  const response = await api.get<PageResponse<Product>>('/api/products', {
    params: { page, size: PRODUCTS_PAGE_SIZE },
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
  const [isImportModalOpen, setIsImportModalOpen] = useState<boolean>(false);
  const [selectedCsvFile, setSelectedCsvFile] = useState<File | null>(null);
  const [importSuccessMsg, setImportSuccessMsg] = useState<string | null>(null);

  const productsQuery = useQuery({
    queryKey: [...PRODUCT_QUERY_KEY, productPage],
    queryFn: () => fetchProductsPage(productPage),
    placeholderData: keepPreviousData,
    staleTime: PRODUCT_STALE_TIME_MS,
  });

  const products = useMemo(() => productsQuery.data?.content ?? [], [productsQuery.data?.content]);
  const currentPage = productsQuery.data?.number ?? productPage;
  const totalPages = productsQuery.data?.totalPages ?? 0;
  const totalElements = productsQuery.data?.totalElements ?? products.length;
  const isInitialLoading = productsQuery.isLoading && products.length === 0;
  const pageError = error || (productsQuery.isError
    ? getAxiosErrorMessage(productsQuery.error, 'Failed to load products. Please try again.')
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

  const filteredProducts = useMemo(() => {
    if (!searchQuery.trim()) return products;
    return products.filter(product =>
      product.name.toLowerCase().includes(searchQuery.toLowerCase()) ||
      product.id.toLowerCase().includes(searchQuery.toLowerCase()) ||
      (product.category ?? '').toLowerCase().includes(searchQuery.toLowerCase())
    );
  }, [products, searchQuery]);

  const exportToCSV = useCallback(() => {
    if (products.length === 0) return;
    const headers = ['ID', 'Name', 'Price', 'Stock Quantity', 'Category'];
    const csvRows = products.map(p =>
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
  }, [products]);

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
    try {
      setIsSubmitting(true);
      setModalError(null);
      const data = new FormData();
      data.append('product', new Blob([JSON.stringify({
        name: formData.name,
        description: formData.description,
        price: parseFloat(formData.price),
        category: formData.category,
        stockQuantity: parseInt(formData.stockQuantity, 10),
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
      setModalError(getAxiosErrorMessage(err, 'Failed to save product. Please check all fields and try again.'));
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

  const openEditModal = (product: Product) => {
    setEditingProductId(product.id);
    setFormData({
      name: product.name,
      description: product.description || '',
      price: product.price.toString(),
      category: product.category || 'General',
      stockQuantity: product.stockQuantity.toString(),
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
      setImportSuccessMsg(`Successfully imported ${response.data.importedCount} products!`);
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
        <div className="rounded-lg border border-slate-200 bg-white p-4 shadow-sm">
          <Loader2 className="h-8 w-8 animate-spin text-brand-600" />
        </div>
        <p className="mt-4 text-sm font-medium text-slate-500">Synchronizing inventory...</p>
      </div>
    );
  }

  return (
    <div className="animate-fade-in-up space-y-6 p-4 sm:p-6 lg:p-8">
      {/* Page-level Error Banner */}
      {pageError && (
        <div className="animate-fade-in-up flex items-center gap-3 rounded-lg border border-red-200 bg-red-50 px-4 py-3">
          <AlertCircle className="h-5 w-5 shrink-0 text-red-600" />
          <p className="flex-1 text-sm font-medium text-red-700">{pageError}</p>
          <button onClick={() => setError(null)} className="text-red-500 transition-colors hover:text-red-700">
            <X className="h-4 w-4" />
          </button>
        </div>
      )}

      {/* Page Header */}
      <div className="flex flex-col justify-between gap-5 md:flex-row md:items-end">
        <div className="space-y-1">
          <div className="inline-flex items-center gap-2 rounded-full border border-emerald-200 bg-emerald-50 px-3 py-1 text-xs font-semibold text-emerald-700">
            <span className="h-1.5 w-1.5 rounded-full bg-emerald-500" />
            WhatsApp catalog synced
          </div>
          <h1 className="text-3xl font-bold text-slate-950">Product Inventory</h1>
          <p className="text-sm text-slate-500 sm:text-base">Manage your catalog, stock levels, and AI-ready product data.</p>
        </div>
        <div className="flex flex-wrap items-center gap-3">
          <button 
            onClick={exportToCSV}
            disabled={products.length === 0}
            className="btn-premium"
          >
            <Download className="h-4 w-4" /> Export
          </button>
          <button 
            onClick={() => { setImportError(null); setImportSuccessMsg(null); setSelectedCsvFile(null); setIsImportModalOpen(true); }}
            className="btn-premium"
          >
            <UploadCloud className="h-4 w-4" /> Bulk Import
          </button>
          <button 
            onClick={openAddModal}
            className="btn-brand"
          >
            <Plus className="h-5 w-5" /> Add New Product
          </button>
        </div>
      </div>

      {/* Stats Row */}
      <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-4 gap-4">
        <div className="stat-card">
          <div className="flex items-start justify-between">
            <div>
              <p className="text-sm font-medium text-slate-500">Total Products</p>
              <h3 className="mt-1 text-3xl font-bold text-slate-950">{stats.total}</h3>
            </div>
            <div className="flex h-10 w-10 items-center justify-center rounded-lg bg-brand-50 text-brand-700">
              <Layers className="h-5 w-5" />
            </div>
          </div>
          <p className="mt-4 flex items-center gap-1 text-xs text-slate-500">
            <TrendingUp className="h-3 w-3 text-emerald-600" /> Catalog health is improving
          </p>
        </div>
        <div className="stat-card">
          <div className="flex items-start justify-between">
            <div>
              <p className="text-sm font-medium text-slate-500">Active Stock</p>
              <h3 className="mt-1 text-3xl font-bold text-emerald-700">{stats.inStock}</h3>
            </div>
            <div className="flex h-10 w-10 items-center justify-center rounded-lg bg-emerald-50 text-emerald-700">
              <CheckCircle2 className="h-5 w-5" />
            </div>
          </div>
          <p className="mt-4 text-xs text-slate-500">Across all categories</p>
        </div>
        <div className="stat-card">
          <div className="flex items-start justify-between">
            <div>
              <p className="text-sm font-medium text-slate-500">Out of Stock</p>
              <h3 className="mt-1 text-3xl font-bold text-red-600">{stats.outOfStock}</h3>
            </div>
            <div className="flex h-10 w-10 items-center justify-center rounded-lg bg-red-50 text-red-600">
              <AlertTriangle className="h-5 w-5" />
            </div>
          </div>
          <p className="mt-4 text-xs text-slate-500">Require immediate attention</p>
        </div>
        <div className="stat-card">
          <div className="flex items-start justify-between">
            <div>
              <p className="text-sm font-medium text-slate-500">Estimated Value</p>
              <h3 className="mt-1 text-3xl font-bold text-slate-950">${stats.totalValue.toLocaleString()}</h3>
            </div>
            <div className="flex h-10 w-10 items-center justify-center rounded-lg bg-amber-50 text-amber-700">
              <DollarSign className="h-5 w-5" />
            </div>
          </div>
          <p className="mt-4 text-xs text-slate-500">Current inventory MSRP</p>
        </div>
      </div>

      {/* Main Content: Table */}
      <div className="card-solid overflow-hidden rounded-lg">
        <div className="flex flex-col items-center justify-between gap-4 border-b border-slate-200 p-4 sm:flex-row sm:p-5">
          <div className="relative w-full sm:w-96">
            <Search className="absolute left-4 top-1/2 h-4 w-4 -translate-y-1/2 text-slate-500" />
            <input 
              type="text" 
              placeholder="Filter by name, ID or category..."
              value={searchQuery}
              onChange={(e) => setSearchQuery(e.target.value)}
              className="w-full rounded-lg border border-slate-300 bg-white py-2.5 pl-12 pr-4 text-sm text-slate-950 shadow-sm transition-all placeholder:text-slate-400 focus:border-brand-500 focus:outline-none focus:ring-4 focus:ring-brand-100"
            />
          </div>
          <div className="flex items-center gap-2">
            {productsQuery.isFetching && (
              <Loader2 className="h-4 w-4 animate-spin text-slate-400" />
            )}
            <button className="btn-premium px-3 py-2">
              <Filter className="h-4 w-4" /> Filters
            </button>
            <button className="btn-premium px-3 py-2">
              <ArrowUpDown className="h-4 w-4" /> Sort
            </button>
          </div>
        </div>

        {filteredProducts.length === 0 ? (
          <div className="space-y-4 p-12 text-center sm:p-20">
            <div className="mx-auto mb-6 flex h-16 w-16 items-center justify-center rounded-lg border border-slate-200 bg-slate-50">
              <Package className="h-8 w-8 text-slate-400" />
            </div>
            <h3 className="text-xl font-bold text-slate-950">No products found</h3>
            <p className="mx-auto max-w-xs text-sm text-slate-500">Try adjusting your search or add a new product to your inventory.</p>
            <button onClick={openAddModal} className="btn-brand mt-4">Add your first product</button>
          </div>
        ) : (
          <div className="overflow-x-auto">
            <table className="w-full text-left">
              <thead>
                <tr className="bg-slate-50 text-[10px] font-bold uppercase text-slate-500">
                  <th className="px-8 py-5">Product Details</th>
                  <th className="px-6 py-5">Inventory Status</th>
                  <th className="px-6 py-5">Stock</th>
                  <th className="px-6 py-5">Price</th>
                  <th className="px-8 py-5 text-right">Actions</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-slate-100">
                {filteredProducts.map((product) => (
                  <tr key={product.id} className="group transition-colors hover:bg-slate-50">
                    <td className="px-8 py-5">
                      <div className="flex items-center gap-4">
                        <div className="h-14 w-14 shrink-0 overflow-hidden rounded-lg border border-slate-200 bg-slate-100 transition-transform group-hover:scale-105">
                          {product.coverImageUrl ? (
                            <Image src={product.coverImageUrl} alt={product.name} width={56} height={56} className="h-full w-full object-cover" />
                          ) : (
                            <div className="h-full w-full flex items-center justify-center">
                              <Package className="h-6 w-6 text-slate-400" />
                            </div>
                          )}
                        </div>
                        <div className="min-w-0">
                          <p className="truncate text-sm font-bold text-slate-950 transition-colors group-hover:text-brand-700">{product.name}</p>
                          <p className="mt-1 text-xs font-medium text-slate-500">{product.category || 'General'}</p>
                        </div>
                      </div>
                    </td>
                    <td className="px-6 py-5">
                      <div className={`inline-flex items-center gap-1.5 rounded-full px-3 py-1 text-[10px] font-bold uppercase ${
                        product.stockQuantity > 0 
                          ? 'border border-emerald-200 bg-emerald-50 text-emerald-700' 
                          : 'border border-red-200 bg-red-50 text-red-700'
                      }`}>
                        <div className={`h-1.5 w-1.5 rounded-full ${product.stockQuantity > 0 ? 'bg-emerald-600' : 'bg-red-600'}`} />
                        {product.stockQuantity > 0 ? 'In Stock' : 'Out of Stock'}
                      </div>
                    </td>
                    <td className="px-6 py-5">
                      <span className="text-sm font-medium text-slate-950">{product.stockQuantity} <span className="ml-1 text-slate-500">units</span></span>
                    </td>
                    <td className="px-6 py-5">
                      <span className="text-sm font-bold text-slate-950">${product.price.toFixed(2)}</span>
                    </td>
                    <td className="px-8 py-5 text-right">
                      <div className="flex justify-end items-center gap-2">
                        <button 
                          onClick={() => openEditModal(product)}
                          className="flex h-10 w-10 items-center justify-center rounded-lg text-slate-500 transition-all hover:bg-slate-100 hover:text-slate-950"
                          aria-label={`Edit ${product.name}`}
                        >
                          <Pencil className="h-4 w-4" />
                        </button>
                        <button 
                          onClick={() => handleDelete(product.id)}
                          className="flex h-10 w-10 items-center justify-center rounded-lg text-slate-500 transition-all hover:bg-red-50 hover:text-red-600"
                          aria-label={`Delete ${product.name}`}
                        >
                          <Trash2 className="h-5 w-5" />
                        </button>
                      </div>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
        {totalPages > 1 && (
          <div className="flex flex-col gap-3 border-t border-slate-200 px-4 py-4 sm:flex-row sm:items-center sm:justify-between sm:px-6">
            <p className="text-sm font-medium text-slate-500">
              Page {currentPage + 1} of {totalPages} · {totalElements.toLocaleString()} products
            </p>
            <div className="flex items-center gap-2">
              <button
                type="button"
                onClick={() => setProductPage((page) => Math.max(0, page - 1))}
                disabled={currentPage === 0 || productsQuery.isFetching}
                className="btn-premium px-3 py-2 disabled:cursor-not-allowed disabled:opacity-50"
              >
                Previous
              </button>
              <button
                type="button"
                onClick={() => setProductPage((page) => page + 1)}
                disabled={productsQuery.data?.last || productsQuery.isFetching}
                className="btn-premium px-3 py-2 disabled:cursor-not-allowed disabled:opacity-50"
              >
                Next
              </button>
            </div>
          </div>
        )}
      </div>

      {/* Product Modal */}
      {isModalOpen && (
        <div className="fixed inset-0 z-[100] flex items-center justify-center p-4 sm:p-6">
          <div className="absolute inset-0 bg-slate-950/40 backdrop-blur-sm" onClick={closeModal} />
          <div className="animate-scale-in relative w-full max-w-2xl overflow-hidden rounded-lg border border-slate-200 bg-white shadow-2xl">
            <div className="flex items-center justify-between border-b border-slate-200 p-5">
              <h2 className="text-xl font-bold text-slate-950">{editingProductId ? 'Edit Product' : 'Add New Product'}</h2>
              <button onClick={closeModal} className="text-slate-500 hover:text-slate-950"><X className="h-6 w-6" /></button>
            </div>

            <div className="custom-scrollbar max-h-[70vh] space-y-6 overflow-y-auto p-6 sm:p-8">
              {/* Modal Error Message */}
              {modalError && (
                <div className="animate-fade-in-up flex items-start gap-3 rounded-lg border border-red-200 bg-red-50 px-4 py-3">
                  <AlertCircle className="mt-0.5 h-5 w-5 shrink-0 text-red-600" />
                  <div className="flex-1 min-w-0">
                    <p className="text-sm font-bold text-red-700">Failed to save product</p>
                    <p className="mt-1 text-xs text-red-600">{modalError}</p>
                  </div>
                  <button onClick={() => setModalError(null)} className="shrink-0 text-red-500 transition-colors hover:text-red-700">
                    <X className="h-4 w-4" />
                  </button>
                </div>
              )}

               <label className="block group relative">
                <input type="file" className="hidden" accept="image/*" onChange={handleImageChange} />
                <div className="relative flex aspect-video w-full cursor-pointer flex-col items-center justify-center gap-3 overflow-hidden rounded-lg border-2 border-dashed border-slate-300 bg-slate-50 transition-all group-hover:border-brand-400 group-hover:bg-brand-50/40">
                  {imagePreview ? (
                    <>
                      {/* eslint-disable-next-line @next/next/no-img-element */}
                      <img src={imagePreview} className="absolute inset-0 h-full w-full object-cover opacity-50" alt="Preview" />
                      <div className="relative z-10 flex flex-col items-center gap-2">
                        <div className="flex h-12 w-12 items-center justify-center rounded-full bg-white/90 shadow-sm">
                          <UploadCloud className="h-6 w-6 text-slate-800" />
                        </div>
                        <span className="rounded-full bg-white/90 px-3 py-1 text-sm font-bold text-slate-950 shadow-sm">Change Image</span>
                      </div>
                    </>
                  ) : (
                    <>
                      <UploadCloud className="h-10 w-10 text-slate-400 transition-colors group-hover:text-brand-600" />
                      <p className="text-sm font-semibold text-slate-700">Upload Product Image</p>
                      <p className="text-[10px] font-bold uppercase text-slate-500">Recommended: 1200x800px</p>
                    </>
                  )}
                </div>
              </label>

              <div className="grid grid-cols-1 md:grid-cols-2 gap-6">
                <div className="space-y-2">
                  <label className="text-xs font-bold uppercase text-slate-500">Product Name</label>
                  <input 
                    name="name" 
                    value={formData.name} 
                    onChange={handleInputChange} 
                    className="input-premium" 
                    placeholder="e.g. Premium Silk Scarf"
                  />
                </div>
                <div className="space-y-2">
                  <label className="text-xs font-bold uppercase text-slate-500">Category</label>
                  <select 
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
              </div>

              <div className="space-y-2">
                <label className="text-xs font-bold uppercase text-slate-500">Description</label>
                <textarea 
                  name="description" 
                  value={formData.description} 
                  onChange={handleInputChange} 
                  rows={3}
                  className="input-premium resize-none" 
                  placeholder="Tell your customers more about this item..."
                />
              </div>

              <div className="grid grid-cols-1 md:grid-cols-2 gap-6">
                <div className="space-y-2">
                  <label className="text-xs font-bold uppercase text-slate-500">Price (USD)</label>
                  <div className="relative">
                    <DollarSign className="absolute left-4 top-1/2 -translate-y-1/2 h-4 w-4 text-slate-500" />
                    <input 
                      type="number" 
                      name="price" 
                      value={formData.price} 
                      onChange={handleInputChange} 
                      className="input-premium pl-10" 
                      placeholder="0.00"
                    />
                  </div>
                </div>
                <div className="space-y-2">
                  <label className="text-xs font-bold uppercase text-slate-500">Stock Quantity</label>
                  <input 
                    type="number" 
                    name="stockQuantity" 
                    value={formData.stockQuantity} 
                    onChange={handleInputChange} 
                    className="input-premium" 
                    placeholder="0"
                  />
                </div>
              </div>
            </div>

            <div className="flex items-center justify-end gap-3 border-t border-slate-200 bg-slate-50 p-5">
              <button onClick={closeModal} className="btn-ghost">Cancel</button>
              <button 
                onClick={handleSubmit} 
                disabled={isSubmitting}
                className="btn-brand min-w-[140px]"
              >
                {isSubmitting ? <Loader2 className="h-5 w-5 animate-spin mx-auto" /> : (editingProductId ? 'Update Product' : 'Create Product')}
              </button>
            </div>
          </div>
        </div>
      )}

      {/* Bulk Import Modal */}
      {isImportModalOpen && (
        <div className="fixed inset-0 z-[100] flex items-center justify-center p-4">
          <div className="absolute inset-0 bg-slate-950/40 backdrop-blur-sm" onClick={() => setIsImportModalOpen(false)} />
          <div className="animate-scale-in relative w-full max-w-lg overflow-hidden rounded-lg border border-slate-200 bg-white shadow-2xl">
            <div className="flex items-center justify-between border-b border-slate-200 p-5">
              <h2 className="text-xl font-bold text-slate-950">Bulk Import</h2>
              <button onClick={() => setIsImportModalOpen(false)} className="text-slate-500 hover:text-slate-950"><X className="h-6 w-6" /></button>
            </div>
            
            <div className="space-y-6 p-6 sm:p-8">
              {/* Import Error Message */}
              {importError && (
                <div className="animate-fade-in-up flex items-start gap-3 rounded-lg border border-red-200 bg-red-50 px-4 py-3">
                  <AlertCircle className="mt-0.5 h-5 w-5 shrink-0 text-red-600" />
                  <div className="flex-1 min-w-0">
                    <p className="text-sm font-bold text-red-700">Import failed</p>
                    <p className="mt-1 text-xs text-red-600">{importError}</p>
                  </div>
                  <button onClick={() => setImportError(null)} className="shrink-0 text-red-500 transition-colors hover:text-red-700">
                    <X className="h-4 w-4" />
                  </button>
                </div>
              )}

              {importSuccessMsg && (
                <div className="rounded-lg border border-emerald-200 bg-emerald-50 p-4 text-center text-sm font-bold text-emerald-700">
                  {importSuccessMsg}
                </div>
              )}
              
              <div className="space-y-2">
                <p className="text-sm text-slate-600">Upload your product catalog in CSV format to update your inventory in seconds.</p>
                <button 
                  onClick={downloadCsvTemplate}
                  className="text-xs font-bold uppercase text-brand-700 underline underline-offset-4 transition-colors hover:text-brand-900"
                >
                  Download CSV Template
                </button>
              </div>

              <label className="block group">
                <input type="file" className="hidden" accept=".csv" onChange={handleCsvChange} />
                <div className="flex aspect-video cursor-pointer flex-col items-center justify-center gap-4 rounded-lg border-2 border-dashed border-slate-300 bg-slate-50 transition-all group-hover:border-brand-400 group-hover:bg-brand-50/40">
                   <UploadCloud className="h-10 w-10 text-slate-400 transition-colors group-hover:text-brand-600" />
                   {selectedCsvFile ? (
                     <div className="text-center">
                       <p className="text-sm font-bold text-slate-950">{selectedCsvFile.name}</p>
                       <p className="text-xs text-slate-500 mt-1">Ready for import</p>
                     </div>
                   ) : (
                     <p className="text-sm font-semibold text-slate-700">Click to select CSV file</p>
                   )}
                </div>
              </label>
            </div>

            <div className="flex items-center justify-end gap-3 border-t border-slate-200 bg-slate-50 p-5">
              <button onClick={() => setIsImportModalOpen(false)} className="btn-ghost">Cancel</button>
              <button 
                onClick={handleImportSubmit} 
                disabled={isSubmitting || !selectedCsvFile}
                className="btn-brand min-w-[140px]"
              >
                {isSubmitting ? <Loader2 className="h-5 w-5 animate-spin mx-auto" /> : 'Start Import'}
              </button>
            </div>
          </div>
        </div>
      )}
    </div>
  );
}
