'use client';

import React from 'react';
import { AlertCircle, Banknote, ChevronDown, Loader2, UploadCloud, X } from 'lucide-react';
import { GlassSurface } from '@/components/ui/commerce';
import { useI18n } from '@/lib/i18n';
import type { ProductFormValues } from '../hooks/useProductsCatalog';

interface ProductFormModalProps {
  isOpen: boolean;
  editingProductId: string | null;
  isSubmitting: boolean;
  modalError: string | null;
  formData: ProductFormValues;
  imagePreview: string | null;
  onClose: () => void;
  onDismissError: () => void;
  onImageChange: (e: React.ChangeEvent<HTMLInputElement>) => void;
  onInputChange: (e: React.ChangeEvent<HTMLInputElement | HTMLTextAreaElement | HTMLSelectElement>) => void;
  onSubmit: () => void;
}

function ProductImageUploader({
  imagePreview,
  onImageChange,
}: {
  imagePreview: string | null;
  onImageChange: (e: React.ChangeEvent<HTMLInputElement>) => void;
}) {
  const { t } = useI18n();
  return (
    <div className="flex flex-col">
      <span className="mb-1.5 text-xs font-bold uppercase tracking-wider text-muted-foreground">{t('products.field.visual')}</span>
      <label htmlFor="product-image" className="group relative block flex-1 cursor-pointer">
        <input id="product-image" type="file" className="sr-only" accept="image/*" onChange={onImageChange} aria-label={t('products.image.add')} />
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
  );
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

export function ProductFormModal(props: ProductFormModalProps) {
  const { t } = useI18n();
  if (!props.isOpen) return null;

  return (
    <div className="product-edit-dialog fixed inset-0 z-[100] flex items-center justify-center p-3 sm:p-6" role="dialog" aria-modal="true" aria-labelledby="product-modal-title">
      <button type="button" className="ui-dialog-backdrop absolute inset-0" onClick={props.onClose} aria-label={t('products.modal.close')} />
      <GlassSurface variant="dialog" className="animate-scale-in relative flex max-h-[calc(100dvh-1.5rem)] w-full max-w-2xl flex-col overflow-hidden">
        <div className="flex shrink-0 items-center justify-between border-b border-border px-5 py-4">
          <h2 id="product-modal-title" className="text-xl font-semibold tracking-tight text-foreground">
            {props.editingProductId ? t('products.actions.editProduct') : t('products.actions.add')}
          </h2>
          <button type="button" onClick={props.onClose} className="rounded-lg p-1 text-muted-foreground hover:bg-muted hover:text-foreground" aria-label={t('products.actions.close')}>
            <X className="h-6 w-6" />
          </button>
        </div>

        <div className="custom-scrollbar min-h-0 flex-1 space-y-5 overflow-y-auto p-5 sm:p-7">
          {props.modalError && (
            <div role="alert" className="animate-fade-in-up flex items-start gap-3 rounded-lg border border-destructive/20 bg-[hsl(var(--dash-red-soft))] px-4 py-3">
              <AlertCircle className="mt-0.5 h-5 w-5 shrink-0 text-destructive" />
              <div className="flex-1 min-w-0">
                <p className="text-sm font-bold text-destructive">{t('products.errors.saveTitle')}</p>
                <p className="mt-1 text-xs text-destructive">{t(props.modalError)}</p>
              </div>
              <button type="button" onClick={props.onDismissError} aria-label={t('products.errors.dismissProduct')} className="shrink-0 text-destructive transition-colors hover:text-destructive">
                <X className="h-4 w-4" />
              </button>
            </div>
          )}

          <div className="grid grid-cols-1 gap-5 md:grid-cols-[190px_minmax(0,1fr)]">
            <ProductImageUploader imagePreview={props.imagePreview} onImageChange={props.onImageChange} />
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

        <div className="flex shrink-0 items-center justify-end gap-3 border-t border-border bg-muted px-5 py-4">
          <button type="button" onClick={props.onClose} className="btn-ghost">{t('products.actions.cancel')}</button>
          <button type="button" onClick={props.onSubmit} disabled={props.isSubmitting} className="btn-brand min-w-[140px]">
            {props.isSubmitting ? <Loader2 className="h-5 w-5 animate-spin mx-auto" /> : (props.editingProductId ? t('products.actions.save') : t('products.actions.create'))}
          </button>
        </div>
      </GlassSurface>
    </div>
  );
}
