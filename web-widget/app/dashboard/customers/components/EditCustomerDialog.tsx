'use client';

import { useDialogFocus } from '@/hooks/useDialogFocus';
import React, { useEffect, useState } from 'react';
import { AlertCircle, Loader2, Edit2, X } from 'lucide-react';
import { normalizePhone } from '@/lib/phone';
import { GlassSurface } from '@/components/ui/commerce';
import type { UpdateCustomerRequest } from '@/lib/api';

export function EditCustomerDialog({
  initialName,
  initialPhone,
  channel = 'WHATSAPP',
  onClose,
  onSubmit,
}: {
  initialName: string | null;
  initialPhone: string | null;
  channel?: 'WHATSAPP' | 'INSTAGRAM';
  onClose: () => void;
  onSubmit: (payload: UpdateCustomerRequest) => Promise<void>;
}) {
  const [name, setName] = useState(initialName || '');
  const [phone, setPhone] = useState(initialPhone || '');
  const isInstagram = channel === 'INSTAGRAM';
  useDialogFocus('edit-customer-title');
  const [isSubmitting, setIsSubmitting] = useState(false);
  const [formError, setFormError] = useState<string | null>(null);

  useEffect(() => {
    const closeOnEscape = (event: KeyboardEvent) => {
      if (event.key === 'Escape' && !isSubmitting) onClose();
    };
    window.addEventListener('keydown', closeOnEscape);
    return () => window.removeEventListener('keydown', closeOnEscape);
  }, [isSubmitting, onClose]);

  const handleSubmit = async (event: React.FormEvent) => {
    event.preventDefault();
    const trimmedName = name.trim();
    const trimmedPhone = phone.trim();
    if (!isInstagram && !trimmedPhone) {
      setFormError('Le numéro de téléphone est requis.');
      return;
    }
    const normalizedPhone = normalizePhone(trimmedPhone);
    if (!isInstagram && (normalizedPhone.length < 8 || normalizedPhone.length > 15)) {
      setFormError('Saisissez un numéro de 8 à 15 chiffres.');
      return;
    }
    try {
      setIsSubmitting(true);
      setFormError(null);
      await onSubmit(isInstagram ? { name: trimmedName || null } : { name: trimmedName || null, phone: normalizedPhone });
    } catch {
      setFormError('Modification impossible. Veuillez réessayer.');
    } finally {
      setIsSubmitting(false);
    }
  };

  return (
    <div className="ui-dialog-backdrop fixed inset-0 z-[80] flex items-center justify-center p-4" role="dialog" aria-modal="true" aria-labelledby="edit-customer-title">
      <GlassSurface variant="dialog" className="w-full max-w-md overflow-hidden">
        <div className="flex items-center justify-between border-b border-border px-5 py-4">
          <div className="flex items-center gap-2">
            <div className="flex h-9 w-9 items-center justify-center rounded-lg bg-brand-50 text-brand-700">
              <Edit2 className="h-4 w-4" />
            </div>
            <div>
              <h3 id="edit-customer-title" className="text-base font-semibold text-foreground">Modifier le client</h3>
              <p className="text-xs font-semibold text-muted-foreground">{isInstagram ? 'Modifiez le nom du client Instagram.' : 'Modifiez les coordonnées du client.'}</p>
            </div>
          </div>
          <button type="button" onClick={onClose} className="rounded-lg p-1 text-muted-foreground hover:bg-muted hover:text-foreground" aria-label="Fermer">
            <X className="h-5 w-5" />
          </button>
        </div>
        <form onSubmit={handleSubmit} className="space-y-4 px-5 py-5">
          <div>
            <label htmlFor="edit-customer-name" className="text-xs font-bold uppercase tracking-wide text-muted-foreground">Nom</label>
            <input
              id="edit-customer-name"
              type="text"
              value={name}
              onChange={(event) => setName(event.target.value)}
              className="input-premium mt-1.5 w-full"
              placeholder="Ex. : Salma Bouchikhi"
              autoComplete="name"
            />
          </div>
          {!isInstagram && <div>
            <label htmlFor="edit-customer-phone" className="text-xs font-bold uppercase tracking-wide text-muted-foreground">Téléphone</label>
            <input
              id="edit-customer-phone"
              type="tel"
              value={phone}
              onChange={(event) => setPhone(event.target.value)}
              className="input-premium mt-1.5 w-full"
              placeholder="0600000000 ou +212600000000"
              inputMode="tel"
              autoComplete="tel"
            />
            <p className="mt-1 text-xs font-semibold text-muted-foreground">
              Format international : +212 suivi du numéro sans le zéro initial.
            </p>
          </div>}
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
            <button type="submit" disabled={isSubmitting} className="btn-brand px-4 py-2.5">
              {isSubmitting ? <Loader2 className="h-4 w-4 animate-spin" /> : <Edit2 className="h-4 w-4" />}
              Enregistrer
            </button>
          </div>
        </form>
      </GlassSurface>
    </div>
  );
}
