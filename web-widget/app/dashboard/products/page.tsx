'use client';

import React, { useEffect, useState } from 'react';
import { useRouter } from 'next/navigation';
import api from '@/lib/api';
import { Plus, Package, Loader2, AlertCircle, Search, MoreHorizontal, LayoutGrid, LayoutList, X, UploadCloud, LogOut, Trash2 } from 'lucide-react';
import { AxiosError } from 'axios';

interface Product {
  id: string;
  name: string;
  price: number;
  stockQuantity: number;
  coverImageUrl?: string;
}

interface PageResponse<T> {
  content: T[];
}

export default function ProductsPage() {
  const router = useRouter();
  const [products, setProducts] = useState<Product[]>([]);
  const [isLoading, setIsLoading] = useState<boolean>(true);
  const [error, setError] = useState<string | null>(null);
  const [isModalOpen, setIsModalOpen] = useState<boolean>(false);
  const [isSubmitting, setIsSubmitting] = useState<boolean>(false);
  const [formData, setFormData] = useState({
    name: '',
    description: '',
    price: '',
    category: 'General', // Default category
    stockQuantity: '',
  });
  const [selectedImage, setSelectedImage] = useState<File | null>(null);

  const handleLogout = () => {
    localStorage.removeItem('token');
    router.replace('/auth/login');
  };

  const handleInputChange = (e: React.ChangeEvent<HTMLInputElement | HTMLTextAreaElement>) => {
    const { name, value } = e.target;
    setFormData((prev) => ({ ...prev, [name]: value }));
  };

  const handleImageChange = (e: React.ChangeEvent<HTMLInputElement>) => {
    if (e.target.files && e.target.files[0]) {
      setSelectedImage(e.target.files[0]);
    }
  };

  const handleDelete = async (productId: string) => {
    if (!confirm('Are you sure you want to delete this product? It will be removed from your inventory and AI search.')) {
      return;
    }

    try {
      setIsLoading(true);
      await api.delete(`/api/products/${productId}`);
      
      // Refresh list
      const response = await api.get<PageResponse<Product>>('/api/products');
      setProducts(response.data.content);
    } catch (err) {
      const axiosError = err as AxiosError<{ detail: string }>;
      setError(axiosError.response?.data?.detail || 'Failed to delete product. Please try again.');
    } finally {
      setIsLoading(false);
    }
  };

  const handleSubmit = async () => {
    try {
      setIsSubmitting(true);
      setError(null);

      const data = new FormData();
      data.append(
        'product',
        new Blob(
          [
            JSON.stringify({
              name: formData.name,
              description: formData.description,
              price: parseFloat(formData.price),
              category: formData.category,
              stockQuantity: parseInt(formData.stockQuantity, 10),
            }),
          ],
          { type: 'application/json' }
        )
      );

      if (selectedImage) {
        data.append('image', selectedImage);
      }

      await api.post('/api/products', data, {
        headers: {
          'Content-Type': 'multipart/form-data',
        },
      });

      // Refresh list
      const response = await api.get<PageResponse<Product>>('/api/products');
      setProducts(response.data.content);
      
      setIsModalOpen(false);
      setFormData({
        name: '',
        description: '',
        price: '',
        category: 'General',
        stockQuantity: '',
      });
      setSelectedImage(null);
    } catch (err) {
      const axiosError = err as AxiosError<{ detail: string }>;
      setError(axiosError.response?.data?.detail || 'Failed to save product. Please try again.');
    } finally {
      setIsSubmitting(false);
    }
  };

  useEffect(() => {
    const token = localStorage.getItem('token');
    if (!token) {
      router.replace('/auth/register');
      return;
    }

    const fetchProducts = async () => {
      try {
        setIsLoading(true);
        const response = await api.get<PageResponse<Product>>('/api/products');
        setProducts(response.data.content);
      } catch (err) {
        const axiosError = err as AxiosError<{ detail: string }>;
        setError(axiosError.response?.data?.detail || 'Failed to load products. Please try again.');
      } finally {
        setIsLoading(false);
      }
    };

    fetchProducts();
  }, [router]);

  if (isLoading) {
    return (
      <div className="min-h-screen bg-slate-50 flex flex-col justify-center items-center">
        <div className="relative">
          <div className="absolute inset-0 bg-brand-400 rounded-full blur-xl opacity-20 animate-pulse-slow"></div>
          <div className="glass-panel p-6 rounded-3xl relative">
            <Loader2 className="h-10 w-10 text-brand-600 animate-spin" />
          </div>
        </div>
        <p className="mt-4 text-slate-500 font-medium animate-pulse">Loading workspace...</p>
      </div>
    );
  }

  return (
    <div className="min-h-screen bg-slate-50 text-slate-900 pb-12">
      {/* Top Navbar Simulation */}
      <header className="bg-white/80 backdrop-blur-md border-b border-slate-200 sticky top-0 z-30">
        <div className="max-w-7xl mx-auto px-4 sm:px-6 lg:px-8 h-16 flex items-center justify-between">
          <div className="flex items-center gap-2">
            <div className="h-8 w-8 bg-gradient-to-br from-brand-400 to-brand-600 rounded-lg flex items-center justify-center">
              <Package className="h-5 w-5 text-white" />
            </div>
            <span className="font-bold text-xl tracking-tight text-slate-900">SmartTijara</span>
          </div>
          <div className="flex items-center gap-4">
            <button
              onClick={handleLogout}
              className="px-3 py-1.5 text-sm font-medium text-slate-600 hover:text-red-600 hover:bg-red-50 rounded-lg flex items-center gap-2 transition-colors"
            >
              <LogOut className="h-4 w-4" />
              Log out
            </button>
            <div className="h-9 w-9 rounded-full bg-brand-100 flex items-center justify-center border-2 border-white shadow-sm">
              <span className="text-sm font-bold text-brand-700">A</span>
            </div>
          </div>
        </div>
      </header>

      <div className="max-w-7xl mx-auto px-4 sm:px-6 lg:px-8 py-8 animate-fade-in-up">
        {/* Header Section */}
        <div className="sm:flex sm:items-center sm:justify-between mb-8">
          <div>
            <h1 className="text-3xl font-extrabold tracking-tight text-slate-900">Products</h1>
            <p className="mt-2 text-base text-slate-500">
              Manage your inventory, pricing, and view product performance.
            </p>
          </div>
          <div className="mt-4 sm:mt-0 flex gap-3">
            <button className="btn-premium flex items-center bg-white text-slate-700 border border-slate-200 hover:bg-slate-50">
              Export
            </button>
            <button
              onClick={() => setIsModalOpen(true)}
              className="btn-brand flex items-center"
            >
              <Plus className="-ml-1 mr-2 h-5 w-5" />
              Add Product
            </button>
          </div>
        </div>

        {/* Error Alert */}
        {error && (
          <div className="mb-8 bg-red-50/80 backdrop-blur-md border border-red-200 rounded-2xl p-4 flex items-start shadow-sm">
            <AlertCircle className="h-5 w-5 text-red-600 mt-0.5 mr-3 flex-shrink-0" />
            <p className="text-sm text-red-800 font-medium">{error}</p>
          </div>
        )}

        {/* Main Content Area */}
        <div className="glass-panel rounded-3xl overflow-hidden shadow-sm border border-slate-200/60">
          
          {/* Controls Bar */}
          <div className="p-4 border-b border-slate-100 bg-white/50 flex flex-col sm:flex-row justify-between items-center gap-4">
            <div className="relative w-full sm:max-w-xs">
              <div className="absolute inset-y-0 left-0 pl-3 flex items-center pointer-events-none">
                <Search className="h-4 w-4 text-slate-400" />
              </div>
              <input
                type="text"
                placeholder="Search products..."
                className="block w-full pl-10 pr-3 py-2 border border-slate-200 rounded-xl leading-5 bg-white placeholder-slate-400 focus:outline-none focus:ring-2 focus:ring-brand-500/30 focus:border-brand-500 sm:text-sm transition-all duration-300"
              />
            </div>
            
            <div className="flex items-center gap-2 bg-slate-100/80 p-1 rounded-xl">
              <button className="p-2 rounded-lg bg-white shadow-sm text-brand-600">
                <LayoutList className="h-4 w-4" />
              </button>
              <button className="p-2 rounded-lg text-slate-500 hover:text-slate-700 hover:bg-white/50 transition-colors">
                <LayoutGrid className="h-4 w-4" />
              </button>
            </div>
          </div>

          {/* Empty State vs List */}
          {products.length === 0 && !error ? (
            <div className="text-center py-24 px-6">
              <div className="mx-auto w-24 h-24 bg-slate-50 rounded-full flex items-center justify-center mb-6 ring-8 ring-slate-50/50">
                <Package className="h-10 w-10 text-slate-300" />
              </div>
              <h3 className="text-xl font-bold text-slate-900 mb-2">No products yet</h3>
              <p className="text-slate-500 max-w-sm mx-auto mb-8">
                Your inventory is currently empty. Start by adding your first product to see it appear here.
              </p>
              <button
                onClick={() => setIsModalOpen(true)}
                className="btn-brand inline-flex items-center shadow-brand-500/20"
              >
                <Plus className="-ml-1 mr-2 h-5 w-5" />
                Add your first product
              </button>
            </div>
          ) : (
            <div className="overflow-x-auto">
              <table className="w-full text-left border-collapse">
                <thead>
                  <tr className="bg-slate-50/80 border-b border-slate-100 text-xs uppercase tracking-wider text-slate-500 font-semibold">
                    <th className="px-6 py-4">Product Name</th>
                    <th className="px-6 py-4">Status</th>
                    <th className="px-6 py-4">Inventory</th>
                    <th className="px-6 py-4">Price</th>
                    <th className="px-6 py-4 text-right">Actions</th>
                  </tr>
                </thead>
                <tbody className="divide-y divide-slate-100 bg-white/40">
                  {products.map((product) => (
                    <tr key={product.id} className="hover:bg-brand-50/30 transition-colors group">
                      <td className="px-6 py-4">
                        <div className="flex items-center">
                          {product.coverImageUrl ? (
                            <img src={product.coverImageUrl} alt={product.name} className="h-10 w-10 rounded-xl object-cover border border-slate-200" />
                          ) : (
                            <div className="h-10 w-10 rounded-xl bg-slate-100 flex items-center justify-center border border-slate-200">
                              <Package className="h-5 w-5 text-slate-400" />
                            </div>
                          )}
                          <div className="ml-4">
                            <div className="text-sm font-bold text-slate-900">{product.name}</div>
                            <div className="text-xs text-slate-500">ID: {product.id}</div>
                          </div>
                        </div>
                      </td>
                      <td className="px-6 py-4">
                        <span className={`inline-flex items-center px-2.5 py-0.5 rounded-full text-xs font-medium ${product.stockQuantity > 0 ? 'bg-emerald-100 text-emerald-800' : 'bg-red-100 text-red-800'}`}>
                          {product.stockQuantity > 0 ? 'In Stock' : 'Out of Stock'}
                        </span>
                      </td>
                      <td className="px-6 py-4 text-sm text-slate-600 font-medium">
                        {product.stockQuantity} units
                      </td>
                      <td className="px-6 py-4 text-sm font-bold text-slate-900">
                        ${product.price.toFixed(2)}
                      </td>
                      <td className="px-6 py-4 text-right text-sm font-medium">
                        <div className="flex justify-end gap-2">
                          <button 
                            onClick={() => handleDelete(product.id)}
                            className="text-slate-400 hover:text-red-600 transition-colors p-2 rounded-lg hover:bg-red-50"
                            title="Delete Product"
                          >
                            <Trash2 className="h-5 w-5" />
                          </button>
                          <button className="text-slate-400 hover:text-brand-600 transition-colors p-2 rounded-lg hover:bg-brand-50">
                            <MoreHorizontal className="h-5 w-5" />
                          </button>
                        </div>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </div>
      </div>

      {isModalOpen && (
        <div className="fixed inset-0 z-50 bg-gray-900/40 backdrop-blur-sm flex items-center justify-center p-4">
          <div className="w-full max-w-lg rounded-2xl bg-white shadow-xl border border-slate-200 overflow-hidden">
            <div className="flex items-center justify-between px-6 py-4 border-b border-slate-100">
              <h2 className="text-lg font-bold text-slate-900">Add New Product</h2>
              <button
                onClick={() => setIsModalOpen(false)}
                className="p-2 rounded-lg text-slate-500 hover:text-slate-700 hover:bg-slate-100 transition-colors"
                aria-label="Close modal"
              >
                <X className="h-5 w-5" />
              </button>
            </div>

            <div className="px-6 py-5 space-y-4">
              <label className="block border-2 border-dashed border-slate-200 rounded-xl p-6 text-center hover:border-teal-500/60 transition-colors cursor-pointer bg-slate-50/60">
                <input type="file" className="hidden" accept="image/*" onChange={handleImageChange} />
                <UploadCloud className="h-8 w-8 text-slate-400 mx-auto mb-2" />
                <p className="text-sm font-medium text-slate-700">Upload Product Image</p>
                <p className="text-xs text-slate-500 mt-1">PNG, JPG up to 5MB</p>
                {selectedImage && <p className="text-sm text-teal-600 mt-2 font-medium">{selectedImage.name}</p>}
              </label>

              <div>
                <label className="block text-sm font-semibold text-slate-700 mb-2">Product Name</label>
                <input
                  type="text"
                  name="name"
                  value={formData.name}
                  onChange={handleInputChange}
                  placeholder="e.g. Handmade Leather Bag"
                  className="w-full rounded-xl border border-slate-200 px-4 py-2.5 text-sm text-slate-900 placeholder-slate-400 focus:outline-none focus:ring-2 focus:ring-teal-500/30 focus:border-teal-500 transition-all"
                />
              </div>

              <div>
                <label className="block text-sm font-semibold text-slate-700 mb-2">Description</label>
                <textarea
                  name="description"
                  value={formData.description}
                  onChange={handleInputChange}
                  rows={4}
                  placeholder="Write a short product description..."
                  className="w-full rounded-xl border border-slate-200 px-4 py-2.5 text-sm text-slate-900 placeholder-slate-400 focus:outline-none focus:ring-2 focus:ring-teal-500/30 focus:border-teal-500 transition-all resize-none"
                />
              </div>

              <div className="grid grid-cols-1 sm:grid-cols-2 gap-4">
                <div>
                  <label className="block text-sm font-semibold text-slate-700 mb-2">Price (MAD)</label>
                  <input
                    type="number"
                    name="price"
                    value={formData.price}
                    onChange={handleInputChange}
                    min="0"
                    step="0.01"
                    placeholder="0.00"
                    className="w-full rounded-xl border border-slate-200 px-4 py-2.5 text-sm text-slate-900 placeholder-slate-400 focus:outline-none focus:ring-2 focus:ring-teal-500/30 focus:border-teal-500 transition-all"
                  />
                </div>
                <div>
                  <label className="block text-sm font-semibold text-slate-700 mb-2">Stock Quantity</label>
                  <input
                    type="number"
                    name="stockQuantity"
                    value={formData.stockQuantity}
                    onChange={handleInputChange}
                    min="0"
                    step="1"
                    placeholder="0"
                    className="w-full rounded-xl border border-slate-200 px-4 py-2.5 text-sm text-slate-900 placeholder-slate-400 focus:outline-none focus:ring-2 focus:ring-teal-500/30 focus:border-teal-500 transition-all"
                  />
                </div>
              </div>
            </div>

            <div className="px-6 py-4 border-t border-slate-100 bg-slate-50/70 flex items-center justify-end gap-3">
              <button
                onClick={() => setIsModalOpen(false)}
                disabled={isSubmitting}
                className="px-4 py-2 rounded-xl border border-slate-200 bg-white text-slate-700 text-sm font-semibold hover:bg-slate-100 transition-colors disabled:opacity-50"
              >
                Cancel
              </button>
              <button
                onClick={handleSubmit}
                disabled={isSubmitting}
                className="px-4 py-2 rounded-xl text-white text-sm font-semibold bg-[#0D9488] hover:bg-[#0B7E74] transition-colors disabled:opacity-50 flex items-center"
              >
                {isSubmitting ? (
                  <>
                    <Loader2 className="h-4 w-4 mr-2 animate-spin" />
                    Saving...
                  </>
                ) : (
                  'Save Product'
                )}
              </button>
            </div>
          </div>
        </div>
      )}
    </div>
  );
}
