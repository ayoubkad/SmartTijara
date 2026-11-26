'use client';

import React from 'react';
import { AlertCircle, Banknote, ChevronDown, Loader2, X } from 'lucide-react';
import { GlassSurface } from '@/components/ui/commerce';
import { useI18n } from '@/lib/i18n';
import type { ProductFormValues } from '../hooks/useProductsCatalog';
import type { Product } from '../types';
import type { MediaSnapshot } from '../productMedia';
import { ProductMediaHandle, ProductMediaManager } from './ProductMediaManager';

interface ProductFormModalProps {
  isOpen: boolean;
  editingProductId: string | null;
  isSubmitting: boolean;
  modalError: string | null;
  formData: ProductFormValues;
  imagePreview: string | null;
  editingProduct?: Product | null;
  onClose: () => void;
  onDismissError: () => void;
  onImageChange: (e: React.ChangeEvent<HTMLInputElement>) => void;
  onInputChange: (e: React.ChangeEvent<HTMLInputElement | HTMLTextAreaElement | HTMLSelectElement>) => void;
  onSubmit: (media: MediaSnapshot | null, onProgress: (key: string, ratio: number | null) => void) => void;
}

function canInjectDocumentHeadLinks(): boolean {
  if (typeof document === 'undefined' || !document.head) return false;
  return typeof document.head.appendChild === 'function';
}

function ensureHeadLink(rel: string, href: string, crossOrigin?: string) {
  if (document.head.querySelector?.(`link[rel="${rel}"][href="${href}"]`)) return;
  const link = document.createElement('link');
  link.rel = rel;
  link.href = href;
  if (crossOrigin) link.crossOrigin = crossOrigin;
  document.head.appendChild(link);
}

function useCloudinaryPreconnectLinks(isOpen: boolean) {
  React.useEffect(() => {
    if (!isOpen || !canInjectDocumentHeadLinks()) return;
    ensureHeadLink('dns-prefetch', 'https://api.cloudinary.com');
    ensureHeadLink('preconnect', 'https://api.cloudinary.com', 'anonymous');
    ensureHeadLink('preconnect', 'https://res.cloudinary.com', 'anonymous');
  }, [isOpen]);
}

function ProductCoreFields({
  formData,
  onInputChange,
}: {
  formData: ProductFormValues;
  onInputChange: (e: React.ChangeEvent<HTMLInputElement | HTMLTextAreaElement | HTMLSelectElement>) => void;
}) {
  const { t } = useI18n();
  return (
    <div className="space-y-4">
      <div className="space-y-1.5">
        <label htmlFor="product-name" className="text-xs font-bold uppercase tracking-wider text-muted-foreground">{t('products.field.name')}</label>
        <input
          id="product-name"
          name="name"
          dir="auto"
          required
          value={formData.name}
          onChange={onInputChange}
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
            onChange={onInputChange}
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
              onChange={onInputChange}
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
            onChange={onInputChange}
            className="input-premium tabular-nums"
            placeholder="0"
            min="0"
            step="1"
            required
          />
        </div>
      </div>
    </div>
  );
}

function ProductModalErrorAlert({
  modalError,
  onDismissError,
}: {
  modalError: string;
  onDismissError: () => void;
}) {
  const { t } = useI18n();
  const displayError = modalError.startsWith('products.') ? t(modalError) : modalError;
  return (
    <div role="alert" className="animate-fade-in-up flex items-start gap-3 rounded-lg border border-destructive/20 bg-[hsl(var(--dash-red-soft))] px-4 py-3">
      <AlertCircle className="mt-0.5 h-5 w-5 shrink-0 text-destructive" />
      <div className="flex-1 min-w-0">
        <p className="text-sm font-bold text-destructive">{t('products.errors.saveTitle')}</p>
        <p className="mt-1 text-xs text-destructive">{displayError}</p>
      </div>
      <button type="button" onClick={onDismissError} aria-label={t('products.errors.dismissProduct')} className="shrink-0 text-destructive transition-colors hover:text-destructive">
        <X className="h-4 w-4" />
      </button>
    </div>
  );
}

function ProductModalFooter({
  editingProductId,
  isSubmitting,
  onClose,
  onConfirm,
}: {
  editingProductId: string | null;
  isSubmitting: boolean;
  onClose: () => void;
  onConfirm: () => void;
}) {
  const { t } = useI18n();
  const submitLabel = editingProductId ? t('products.actions.save') : t('products.actions.create');
  return (
    <div className="flex shrink-0 items-center justify-end gap-3 border-t border-border bg-muted px-5 py-4">
      <button type="button" onClick={onClose} className="btn-ghost">{t('products.actions.cancel')}</button>
      <button type="button" onClick={onConfirm} disabled={isSubmitting} className="btn-brand min-w-[140px]">
        {isSubmitting ? <Loader2 className="h-5 w-5 animate-spin mx-auto" /> : submitLabel}
      </button>
    </div>
  );
}

export function ProductFormModal(props: ProductFormModalProps) {
  const { t } = useI18n();
  const mediaRef = React.useRef<ProductMediaHandle>(null);

  useCloudinaryPreconnectLinks(props.isOpen);

  if (!props.isOpen) return null;

  const heading = props.editingProductId ? t('products.actions.editProduct') : t('products.actions.add');

  return (
    <div className="product-edit-dialog fixed inset-0 z-[100] flex overflow-y-auto" role="dialog" aria-modal="true" aria-labelledby="product-modal-title">
      <button type="button" className="ui-dialog-backdrop fixed inset-0" onClick={props.onClose} aria-label={t('products.modal.close')} />
      <GlassSurface variant="dialog" className="animate-scale-in relative z-10 m-auto flex max-h-[90vh] w-[min(100%-1.5rem,48rem)] flex-col overflow-hidden">
        <div className="flex shrink-0 items-center justify-between border-b border-border px-5 py-4">
          <h2 id="product-modal-title" className="text-xl font-semibold tracking-tight text-foreground">{heading}</h2>
          <button type="button" onClick={props.onClose} className="rounded-lg p-1 text-muted-foreground hover:bg-muted hover:text-foreground" aria-label={t('products.actions.close')}>
            <X className="h-6 w-6" />
          </button>
        </div>

        <div className="custom-scrollbar min-h-0 flex-1 space-y-5 overflow-y-auto p-5 sm:p-7">
          {props.modalError && (
            <ProductModalErrorAlert modalError={props.modalError} onDismissError={props.onDismissError} />
          )}

          <div className="grid grid-cols-1 gap-5 md:grid-cols-[minmax(240px,300px)_minmax(0,1fr)]">
            <ProductMediaManager ref={mediaRef} key={props.editingProductId ?? 'new'} product={props.editingProduct ?? null} />
            <ProductCoreFields formData={props.formData} onInputChange={props.onInputChange} />
          </div>

          <div className="space-y-1.5">
            <label htmlFor="product-description" className="text-xs font-bold uppercase tracking-wider text-muted-foreground">{t('products.field.description')}</label>
            <textarea
              id="product-description"
              name="description"
              dir="auto"
              value={props.formData.description}
              onChange={props.onInputChange}
              rows={3}
              className="input-premium min-h-[84px] h-auto resize-none"
              placeholder={t('products.field.descriptionPlaceholder')}
            />
          </div>
        </div>

        <ProductModalFooter
          editingProductId={props.editingProductId}
          isSubmitting={props.isSubmitting}
          onClose={props.onClose}
          onConfirm={() => props.onSubmit(
            mediaRef.current?.snapshot() ?? null,
            (key, ratio) => mediaRef.current?.setProgress(key, ratio),
          )}
        />
      </GlassSurface>
    </div>
  );
}
