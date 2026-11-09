'use client';

import { useI18n } from '@/lib/i18n';

import { useDialogFocus } from '@/hooks/useDialogFocus';
import React, { useEffect, useState } from 'react';
import { AlertCircle, Loader2, Trash2, X } from 'lucide-react';
import { GlassSurface } from '@/components/ui/commerce';

export function ConfirmDeleteDialog({
  customerName,
  customerPhone,
  title,
  description,
  onClose,
  onConfirm,
}: {
  customerName: string | null;
  customerPhone?: string | null;
  title?: string;
  description?: string;
  onClose: () => void;
  onConfirm: () => Promise<void>;
}) {
  const { t } = useI18n();
  useDialogFocus('delete-customer-title');
  const [isSubmitting, setIsSubmitting] = useState(false);
  const [formError, setFormError] = useState<string | null>(null);

  useEffect(() => {
    const closeOnEscape = (event: KeyboardEvent) => {
      if (event.key === 'Escape' && !isSubmitting) onClose();
    };
    window.addEventListener('keydown', closeOnEscape);
    return () => window.removeEventListener('keydown', closeOnEscape);
  }, [isSubmitting, onClose]);

  const handleConfirm = async () => {
    try {
      setIsSubmitting(true);
      setFormError(null);
      await onConfirm();
    } catch {
      setFormError("customers.ui.suppression_impossible_veuillez_reessayer");
      setIsSubmitting(false); // only stop submitting if error occurs, otherwise dialog unmounts
    }
  };

  const displayName = customerName
    ? (customerPhone ? `${customerName} (${customerPhone})` : customerName)
    : (customerPhone || '');
  const dialogTitle = title || t("customers.ui.supprimer_la_conversation");
  const dialogDescription = description || t("customers.ui.confirmation_suppression_conversation");
  const prompt = t("customers.ui.voulez_vous_supprimer");
  const [promptBefore, promptAfter] = prompt.includes('{name}')
    ? prompt.split('{name}')
    : [prompt + ' ', '?'];

  return (
    <div className="ui-dialog-backdrop fixed inset-0 z-[80] flex items-center justify-center p-4" role="alertdialog" aria-modal="true" aria-labelledby="delete-customer-title">
      <GlassSurface variant="dialog" className="w-full max-w-md overflow-hidden">
        <div className="flex items-center justify-between border-b border-border px-5 py-4">
          <div className="flex items-center gap-2">
            <div className="flex h-9 w-9 items-center justify-center rounded-lg bg-destructive/10 text-red-600">
              <Trash2 className="h-4 w-4" />
            </div>
            <div>
              <h3 id="delete-customer-title" className="text-base font-semibold text-foreground">{dialogTitle}</h3>
            </div>
          </div>
          <button type="button" onClick={onClose} className="rounded-lg p-1 text-muted-foreground hover:bg-muted hover:text-foreground" aria-label={t("customers.ui.fermer")}>
            <X className="h-5 w-5" />
          </button>
        </div>
        <div className="space-y-4 px-5 py-5">
          <p className="text-sm font-medium text-muted-foreground">
            {promptBefore}
            <strong className="text-foreground">
              <bdi>{displayName}</bdi>
            </strong>
            {promptAfter}
          </p>
          <p className="text-xs font-semibold text-muted-foreground">
            {dialogDescription}
          </p>
          
          {formError && (
            <div className="flex items-center gap-2 rounded-lg border border-destructive/20 bg-destructive/10 px-3 py-2 text-xs font-semibold text-destructive" role="alert">
              <AlertCircle className="h-4 w-4 shrink-0" />
              {t(formError)}
            </div>
          )}
          <div className="flex items-center justify-end gap-2 pt-2">
            <button type="button" onClick={onClose} className="btn-premium px-4 py-2.5">
              {t("customers.ui.annuler")}</button>
            <button
              type="button"
              onClick={handleConfirm}
              disabled={isSubmitting}
              className="inline-flex items-center gap-2 rounded-lg bg-red-600 px-4 py-2.5 text-sm font-bold text-white shadow-sm hover:bg-red-700 focus:ring-4 focus:ring-red-600/20 disabled:opacity-50 transition-colors"
            >
              {isSubmitting ? <Loader2 className="h-4 w-4 animate-spin" /> : <Trash2 className="h-4 w-4" />}
              {t("customers.ui.supprimer")}</button>
          </div>
        </div>
      </GlassSurface>
    </div>
  );
}
