'use client';

import { useDialogFocus } from '@/hooks/useDialogFocus';
import React, { useEffect, useState } from 'react';
import { AlertCircle, Loader2, Trash2, X } from 'lucide-react';
import { GlassSurface } from '@/components/ui/commerce';

export function ConfirmDeleteDialog({
  customerName,
  customerPhone,
  onClose,
  onConfirm,
}: {
  customerName: string | null;
  customerPhone: string;
  onClose: () => void;
  onConfirm: () => Promise<void>;
}) {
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
      setFormError('Suppression impossible. Veuillez réessayer.');
      setIsSubmitting(false); // only stop submitting if error occurs, otherwise dialog unmounts
    }
  };

  const displayName = customerName ? `${customerName} (${customerPhone})` : customerPhone;

  return (
    <div className="ui-dialog-backdrop fixed inset-0 z-[80] flex items-center justify-center p-4" role="alertdialog" aria-modal="true" aria-labelledby="delete-customer-title">
      <GlassSurface variant="dialog" className="w-full max-w-md overflow-hidden">
        <div className="flex items-center justify-between border-b border-border px-5 py-4">
          <div className="flex items-center gap-2">
            <div className="flex h-9 w-9 items-center justify-center rounded-lg bg-destructive/10 text-red-600">
              <Trash2 className="h-4 w-4" />
            </div>
            <div>
              <h3 id="delete-customer-title" className="text-base font-semibold text-foreground">Supprimer le client</h3>
            </div>
          </div>
          <button type="button" onClick={onClose} className="rounded-lg p-1 text-muted-foreground hover:bg-muted hover:text-foreground" aria-label="Fermer">
            <X className="h-5 w-5" />
          </button>
        </div>
        <div className="space-y-4 px-5 py-5">
          <p className="text-sm font-medium text-muted-foreground">
            Voulez-vous supprimer <strong className="text-foreground">{displayName}</strong>?
          </p>
          <p className="text-xs font-semibold text-muted-foreground">
            Cette action est irréversible. Les conversations et leur historique seront supprimés.
          </p>
          
          {formError && (
            <div className="flex items-center gap-2 rounded-lg border border-destructive/20 bg-destructive/10 px-3 py-2 text-xs font-semibold text-destructive" role="alert">
              <AlertCircle className="h-4 w-4 shrink-0" />
              {formError}
            </div>
          )}
          <div className="flex items-center justify-end gap-2 pt-2">
            <button type="button" onClick={onClose} className="btn-premium px-4 py-2.5">
              Annuler
            </button>
            <button
              type="button"
              onClick={handleConfirm}
              disabled={isSubmitting}
              className="inline-flex items-center gap-2 rounded-lg bg-red-600 px-4 py-2.5 text-sm font-bold text-white shadow-sm hover:bg-red-700 focus:ring-4 focus:ring-red-600/20 disabled:opacity-50 transition-colors"
            >
              {isSubmitting ? <Loader2 className="h-4 w-4 animate-spin" /> : <Trash2 className="h-4 w-4" />}
              Supprimer
            </button>
          </div>
        </div>
      </GlassSurface>
    </div>
  );
}
