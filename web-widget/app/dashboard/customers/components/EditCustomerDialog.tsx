'use client';

import React, { useState } from 'react';
import { AlertCircle, Loader2, Edit2, X } from 'lucide-react';
import { normalizePhone } from '@/lib/phone';

export function EditCustomerDialog({
  initialName,
  initialPhone,
  onClose,
  onSubmit,
}: {
  initialName: string | null;
  initialPhone: string;
  onClose: () => void;
  onSubmit: (payload: { name?: string | null; phone: string }) => Promise<void>;
}) {
  const [name, setName] = useState(initialName || '');
  const [phone, setPhone] = useState(initialPhone || '');
  const [isSubmitting, setIsSubmitting] = useState(false);
  const [formError, setFormError] = useState<string | null>(null);

  const handleSubmit = async (event: React.FormEvent) => {
    event.preventDefault();
    const trimmedName = name.trim();
    const trimmedPhone = phone.trim();
    if (!trimmedPhone) {
      setFormError('Phone is required.');
      return;
    }
    const normalizedPhone = normalizePhone(trimmedPhone);
    if (normalizedPhone.length < 8 || normalizedPhone.length > 15) {
      setFormError('Phone must be 8-15 digits after normalization.');
      return;
    }
    try {
      setIsSubmitting(true);
      setFormError(null);
      await onSubmit({ name: trimmedName || null, phone: normalizedPhone });
    } catch {
      setFormError('Could not update the customer. Please try again.');
    } finally {
      setIsSubmitting(false);
    }
  };

  return (
    <div className="fixed inset-0 z-[80] flex items-center justify-center bg-slate-950/40 p-4 backdrop-blur-sm">
      <div className="w-full max-w-md rounded-xl border border-slate-200 bg-white shadow-2xl">
        <div className="flex items-center justify-between border-b border-slate-200 px-5 py-4">
          <div className="flex items-center gap-2">
            <div className="flex h-9 w-9 items-center justify-center rounded-lg bg-brand-50 text-brand-700">
              <Edit2 className="h-4 w-4" />
            </div>
            <div>
              <h3 className="text-base font-bold text-slate-950">Edit Customer</h3>
              <p className="text-xs font-semibold text-slate-500">Update customer details below.</p>
            </div>
          </div>
          <button onClick={onClose} className="text-slate-400 hover:text-slate-700">
            <X className="h-5 w-5" />
          </button>
        </div>
        <form onSubmit={handleSubmit} className="space-y-4 px-5 py-5">
          <div>
            <label className="text-xs font-bold uppercase tracking-wide text-slate-600">Name</label>
            <input
              type="text"
              value={name}
              onChange={(event) => setName(event.target.value)}
              className="input-premium mt-1.5 w-full"
              placeholder="e.g. Salma Bouchikhi"
              autoFocus
            />
          </div>
          <div>
            <label className="text-xs font-bold uppercase tracking-wide text-slate-600">Phone</label>
            <input
              type="tel"
              value={phone}
              onChange={(event) => setPhone(event.target.value)}
              className="input-premium mt-1.5 w-full"
              placeholder="0600000000 or +212600000000"
              inputMode="tel"
            />
            <p className="mt-1 text-[11px] font-semibold text-slate-400">
              Use international format. Morocco: +212 followed by the local number.
            </p>
          </div>
          {formError && (
            <div className="flex items-center gap-2 rounded-lg border border-red-200 bg-red-50 px-3 py-2 text-xs font-semibold text-red-700">
              <AlertCircle className="h-4 w-4 shrink-0" />
              {formError}
            </div>
          )}
          <div className="flex items-center justify-end gap-2 pt-2">
            <button type="button" onClick={onClose} className="btn-premium px-4 py-2.5">
              Cancel
            </button>
            <button type="submit" disabled={isSubmitting} className="btn-brand px-4 py-2.5">
              {isSubmitting ? <Loader2 className="h-4 w-4 animate-spin" /> : <Edit2 className="h-4 w-4" />}
              Save Changes
            </button>
          </div>
        </form>
      </div>
    </div>
  );
}