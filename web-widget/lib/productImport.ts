import { translate } from '@/lib/i18n';
import { longRunningApi } from './api';
import type { Product } from '@/app/dashboard/products/types';

export const PRODUCT_CSV_MAX_FILE_BYTES = 10 * 1024 * 1024;
export const PRODUCT_CSV_FIELDS = ['name', 'price', 'stock', 'category', 'description'] as const;
export type ProductCsvField = typeof PRODUCT_CSV_FIELDS[number];
export type ProductCsvMappings = Partial<Record<ProductCsvField, number>>;
// Keep field identifiers stable; display labels follow the active interface locale.
export function productCsvFieldLabel(field: ProductCsvField): string {
  return translate(`products.csv.field.${field}`);
}
export const PRODUCT_CSV_FIELD_LABELS = Object.fromEntries(
  PRODUCT_CSV_FIELDS.map(field => [field, '']),
) as Record<ProductCsvField, string>;
for (const field of PRODUCT_CSV_FIELDS) {
  Object.defineProperty(PRODUCT_CSV_FIELD_LABELS, field, { enumerable: true, get: () => productCsvFieldLabel(field) });
}

const PRODUCT_CSV_CODES = new Set(["CSV_EMPTY", "CSV_FILE_TOO_LARGE", "CSV_INVALID_ENCODING", "CSV_IMPORT_FAILED", "CSV_INVALID_FORMAT", "CSV_TOO_MANY_COLUMNS", "CSV_INVALID_SCHEMA", "CSV_INVALID_MAPPING", "CSV_TOO_MANY_ROWS", "CSV_NO_DATA_ROWS", "CSV_MAPPING_REQUIRED", "CSV_NO_VALID_ROWS", "CSV_READY", "CSV_ALREADY_IMPORTED", "CSV_IMPORTED", "CSV_INCONSISTENT_ROW", "CSV_DUPLICATE_ROW", "CSV_INVALID_PRICE", "CSV_NEGATIVE_PRICE", "CSV_PRICE_TOO_LARGE", "CSV_INVALID_STOCK", "CSV_NEGATIVE_STOCK", "CSV_STOCK_TOO_LARGE", "CSV_MISSING_NAME", "CSV_NAME_TOO_LONG", "CSV_CATEGORY_TOO_LONG"]);
export function productCsvMessageKey(code: unknown, fallback = 'products.csv.code.unknown'): string {
  const normalized = typeof code === 'string' && !code.startsWith('CSV_') ? `CSV_${code}` : code;
  return typeof normalized === 'string' && PRODUCT_CSV_CODES.has(normalized)
    ? `products.csv.code.${normalized}` : fallback;
}

export function productCsvWarningKey(warning: string): string {
  if (warning.startsWith('Les colonnes d’identifiants externes')) return 'products.csv.warning.externalIds';
  if (warning.startsWith('Les colonnes vendeur ou tenant')) return 'products.csv.warning.seller';
  if (warning.startsWith('Les 100 premières erreurs')) return 'products.csv.warning.truncated';
  return 'products.csv.warning.unknown';
}

export interface ProductCsvRowError { rowNumber: number; field: string; code: string; message: string }
export interface ProductCsvPreviewRow {
  rowNumber: number; name: string | null; description: string | null;
  price: string | null; stock: string | null; category: string | null;
  valid: boolean; errors: ProductCsvRowError[];
}
export interface ProductCsvAnalysis {
  status: 'READY_TO_IMPORT' | 'MAPPING_REQUIRED' | 'ERROR';
  code: string; message: string;
  headers: { index: number; original: string; normalized: string }[];
  detectedMappings: Partial<Record<ProductCsvField, {
    sourceIndex: number | null; confidence: number; requiresConfirmation: boolean; candidates: number[];
  }>>;
  mappings: ProductCsvMappings;
  requiredFields: ProductCsvField[]; missingFields: ProductCsvField[];
  officialTemplate: boolean; requiresConfirmation: boolean; canImport: boolean;
  encoding: string | null; bom: boolean; delimiter: string | null;
  rowCount: number; validRows: number; invalidRows: number;
  preview: ProductCsvPreviewRow[]; rowErrors: ProductCsvRowError[]; warnings: string[];
  limits: { maxFileSizeBytes: number; maxRows: number; maxColumns: number; previewRows: number; errorDetails: number; previewCellCharacters: number; maxHeaderCharacters: number };
}
export interface ProductCsvImportResult {
  status: 'SUCCESS' | 'PARTIAL_SUCCESS' | 'ERROR'; code: string; message: string;
  importedCount: number; rowCount: number; invalidRows: number;
  rowErrors: ProductCsvRowError[]; warnings: string[];
}

function importForm(file: File, mappings?: ProductCsvMappings): FormData {
  const form = new FormData();
  form.append('file', file);
  if (mappings !== undefined) {
    form.append('options', new Blob([JSON.stringify({ mappings })], { type: 'application/json' }));
  }
  return form;
}

export async function analyzeProductCsv(file: File, mappings?: ProductCsvMappings, signal?: AbortSignal): Promise<ProductCsvAnalysis> {
  const { data } = await longRunningApi.post<ProductCsvAnalysis>('/api/products/import/analyze', importForm(file, mappings), {
    signal, headers: { 'Content-Type': 'multipart/form-data' },
  });
  return data;
}

export async function executeProductCsvImport(file: File, mappings: ProductCsvMappings, signal?: AbortSignal): Promise<ProductCsvImportResult> {
  const { data } = await longRunningApi.post<ProductCsvImportResult>('/api/products/bulk-import', importForm(file, mappings), {
    signal, headers: { 'Content-Type': 'multipart/form-data' },
  });
  return data;
}

export function downloadCsvBlob(blob: Blob, filename: string): void {
  const url = URL.createObjectURL(blob);
  const link = document.createElement('a');
  link.href = url;
  link.download = filename;
  document.body.appendChild(link);
  link.click();
  link.remove();
  URL.revokeObjectURL(url);
}

export async function downloadProductCsvTemplate(signal?: AbortSignal): Promise<Blob> {
  const { data } = await longRunningApi.get<Blob>('/api/products/import/template', { responseType: 'blob', signal });
  return data;
}

export function productCsvError(error: unknown, fallback: string): { message: string; messageKey: string; analysis: ProductCsvAnalysis | null; result: ProductCsvImportResult | null } {
  const data = (error as { response?: { data?: Record<string, unknown> } })?.response?.data;
  const candidate = data?.analysis ?? data;
  const analysis = candidate && typeof candidate === 'object' && Array.isArray((candidate as ProductCsvAnalysis).headers)
    ? candidate as ProductCsvAnalysis : null;
  const messageKey = productCsvMessageKey(data?.code ?? analysis?.code, fallback);
  const result = data && typeof data.importedCount === 'number' && Array.isArray(data.rowErrors) ? data as unknown as ProductCsvImportResult : null;
  return { message: translate(messageKey), messageKey, analysis, result };
}

export function missingProductCsvMappings(analysis: ProductCsvAnalysis, mappings: ProductCsvMappings): ProductCsvField[] {
  return analysis.requiredFields.filter(field => !Number.isInteger(mappings[field])
    || !analysis.headers.some(header => header.index === mappings[field]));
}

export function productCsvResultPhase(result: ProductCsvImportResult): 'SUCCESS' | 'PARTIAL_SUCCESS' | 'ERROR' {
  if (result.status === 'ERROR' || !Number.isInteger(result.importedCount) || result.importedCount <= 0) return 'ERROR';
  return result.invalidRows > 0 || result.status === 'PARTIAL_SUCCESS' ? 'PARTIAL_SUCCESS' : 'SUCCESS';
}

function safeCsvCell(value: string | number): string {
  const raw = String(value);
  // CSV quoting protects structure; the apostrophe separately protects merchants
  // opening formulas as cells in spreadsheet software.
  const safe = /^[\s]*[=+\-@]/.test(raw) || /^[\t\r]/.test(raw) ? `'${raw}` : raw;
  return `"${safe.replace(/"/g, '""')}"`;
}

export function buildProductsExportCsv(products: Product[]): string {
  const headers = 'Name,Price,Stock Quantity,Category,Description';
  return [headers, ...products.map(product => [product.name, product.price,
    product.stockQuantity, product.category || 'General', product.description || ''].map(safeCsvCell).join(','))].join('\n');
}
