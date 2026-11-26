import type { Product } from '../types';

export type StockFilter = 'ALL' | 'IN_STOCK' | 'LOW_STOCK' | 'OUT_OF_STOCK';
export type ProductSort = 'NAME' | 'PRICE_ASC' | 'PRICE_DESC' | 'STOCK_DESC';

export interface ProductFormValues {
  name: string;
  description: string;
  price: string;
  category: string;
  stockQuantity: string;
}

export interface ProductCatalogStats {
  total: number;
  inStock: number;
  lowStock: number;
  outOfStock: number;
  totalValue: number;
}

export interface ProductPayload {
  name: string;
  description: string;
  price: number;
  category: string;
  stockQuantity: number;
}

export const INITIAL_PRODUCT_FORM_DATA: ProductFormValues = {
  name: '',
  description: '',
  price: '',
  category: 'General',
  stockQuantity: '',
};

const PRODUCT_COMPARATORS: Record<ProductSort, (left: Product, right: Product) => number> = {
  NAME: (left, right) => left.name.localeCompare(right.name),
  PRICE_ASC: (left, right) => left.price - right.price,
  PRICE_DESC: (left, right) => right.price - left.price,
  STOCK_DESC: (left, right) => right.stockQuantity - left.stockQuantity,
};

const STOCK_PREDICATES: Record<StockFilter, (qty: number) => boolean> = {
  ALL: () => true,
  IN_STOCK: (qty) => qty > 5,
  LOW_STOCK: (qty) => qty > 0 && qty <= 5,
  OUT_OF_STOCK: (qty) => qty === 0,
};

function matchesProductSearch(ctx: { product: Product; normalizedSearch: string }): boolean {
  if (!ctx.normalizedSearch) return true;
  const q = ctx.normalizedSearch;
  if (ctx.product.name.toLocaleLowerCase().includes(q)) return true;
  if (ctx.product.id.toLocaleLowerCase().includes(q)) return true;
  return (ctx.product.category ?? '').toLocaleLowerCase().includes(q);
}

export function filterAndSortProducts(ctx: {
  products: Product[];
  searchQuery: string;
  stockFilter: StockFilter;
  sortBy: ProductSort;
}): Product[] {
  const normalizedSearch = ctx.searchQuery.trim().toLocaleLowerCase();
  const stockCheck = STOCK_PREDICATES[ctx.stockFilter];
  const matching = ctx.products.filter((product) => (
    matchesProductSearch({ product, normalizedSearch }) && stockCheck(product.stockQuantity ?? 0)
  ));
  return [...matching].sort(PRODUCT_COMPARATORS[ctx.sortBy]);
}

export function computeProductStats(ctx: { products: Product[]; totalElements: number }): ProductCatalogStats {
  const inStock = ctx.products.filter((p) => p.stockQuantity > 0).length;
  const lowStock = ctx.products.filter((p) => p.stockQuantity > 0 && p.stockQuantity <= 5).length;
  const totalValue = ctx.products.reduce((acc, p) => acc + (p.price * p.stockQuantity), 0);
  return {
    total: ctx.totalElements,
    inStock,
    lowStock,
    outOfStock: ctx.products.length - inStock,
    totalValue,
  };
}

function parseNonNegativePrice(rawPrice: string): number | null {
  const normalized = String(rawPrice).trim().replace(/\s+/g, '').replace(',', '.');
  const parsed = normalized.length > 0 ? Number(normalized) : NaN;
  return Number.isFinite(parsed) && parsed >= 0 ? parsed : null;
}

function parseNonNegativeInteger(rawQuantity: string): number | null {
  const parsed = Number(rawQuantity);
  return Number.isInteger(parsed) && parsed >= 0 ? parsed : null;
}

export function parseProductFormValues(formData: ProductFormValues): ProductPayload | null {
  if (!formData.name.trim()) return null;
  const price = parseNonNegativePrice(formData.price);
  const stockQuantity = parseNonNegativeInteger(formData.stockQuantity);
  if (price === null || stockQuantity === null) return null;
  return {
    name: formData.name,
    description: formData.description,
    price,
    category: formData.category,
    stockQuantity,
  };
}

export function buildProductFormData(ctx: { payload: ProductPayload; selectedImage?: File | null }): FormData {
  const data = new FormData();
  data.append('product', new Blob([JSON.stringify(ctx.payload)], { type: 'application/json' }));
  if (ctx.selectedImage) data.append('image', ctx.selectedImage);
  return data;
}

export function buildEditFormValues(product: Product): ProductFormValues {
  const priceText = product.price != null ? product.price.toFixed(2).replace('.', ',') : '';
  const stockText = product.stockQuantity == null ? '' : product.stockQuantity.toString();
  return {
    name: product.name,
    description: product.description || '',
    price: priceText,
    category: product.category || 'General',
    stockQuantity: stockText,
  };
}

export function isValidInlineStockChange(ctx: { nextQty: number; currentStock: number | undefined }): boolean {
  if (!Number.isInteger(ctx.nextQty) || ctx.nextQty < 0) return false;
  return ctx.nextQty !== (ctx.currentStock ?? 0);
}
