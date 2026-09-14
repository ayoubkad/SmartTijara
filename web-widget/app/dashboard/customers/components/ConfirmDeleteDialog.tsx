'use client';

import React, { useEffect, useState } from 'react';
import { AlertCircle, Loader2, Trash2, X } from 'lucide-react';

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
      setFormError('Could not delete the customer. Please try again.');
      setIsSubmitting(false); // only stop submitting if error occurs, otherwise dialog unmounts
    }
  };

  const displayName = customerName ? `${customerName} (${customerPhone})` : customerPhone;

  return (
    <div className="fixed inset-0 z-[80] flex items-center justify-center bg-slate-950/40 p-4 backdrop-blur-sm" role="alertdialog" aria-modal="true" aria-labelledby="delete-customer-title">
      <div className="w-full max-w-md rounded-xl border border-slate-200 bg-white shadow-2xl">
        <div className="flex items-center justify-between border-b border-slate-200 px-5 py-4">
          <div className="flex items-center gap-2">
            <div className="flex h-9 w-9 items-center justify-center rounded-lg bg-red-50 text-red-600">
              <Trash2 className="h-4 w-4" />
            </div>
            <div>
              <h3 id="delete-customer-title" className="text-base font-semibold text-slate-900">Delete Customer</h3>
            </div>
          </div>
          <button type="button" onClick={onClose} className="rounded-lg p-1 text-slate-400 hover:bg-slate-100 hover:text-slate-700" aria-label="Fermer">
            <X className="h-5 w-5" />
          </button>
        </div>
        <div className="space-y-4 px-5 py-5">
          <p className="text-sm font-medium text-slate-600">
            Are you sure you want to delete <strong className="text-slate-900">{displayName}</strong>?
          </p>
          <p className="text-xs font-semibold text-slate-500">
            This action cannot be undone. All related conversations and history will be permanently deleted.
          </p>
          
          {formError && (
            <div className="flex items-center gap-2 rounded-lg border border-red-200 bg-red-50 px-3 py-2 text-xs font-semibold text-red-700" role="alert">
              <AlertCircle className="h-4 w-4 shrink-0" />
              {formError}
            </div>
          )}
          <div className="flex items-center justify-end gap-2 pt-2">
            <button type="button" onClick={onClose} className="btn-premium px-4 py-2.5">
              Cancel
            </button>
            <button
              type="button"
              onClick={handleConfirm}
              disabled={isSubmitting}
              className="inline-flex items-center gap-2 rounded-lg bg-red-600 px-4 py-2.5 text-sm font-bold text-white shadow-sm hover:bg-red-700 focus:ring-4 focus:ring-red-600/20 disabled:opacity-50 transition-colors"
            >
              {isSubmitting ? <Loader2 className="h-4 w-4 animate-spin" /> : <Trash2 className="h-4 w-4" />}
              Yes, Delete
            </button>
          </div>
        </div>
      </div>
    </div>
  );
}
