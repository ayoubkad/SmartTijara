'use client';

import { useDialogFocus } from '@/hooks/useDialogFocus';
import React, { useEffect, useState } from 'react';
import { AlertCircle, Loader2, UserPlus, X } from 'lucide-react';
import { normalizePhone } from '@/lib/phone';
import { GlassSurface } from '@/components/ui/commerce';

export function NewCustomerDialog({
  onClose,
  onSubmit,
}: {
  onClose: () => void;
  onSubmit: (payload: { name?: string | null; phone: string }) => Promise<void>;
}) {
  const [name, setName] = useState('');
  const [phone, setPhone] = useState('');
  useDialogFocus('new-customer-title');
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
    if (!trimmedPhone) {
      setFormError('Le numéro de téléphone est requis.');
      return;
    }
    const normalizedPhone = normalizePhone(trimmedPhone);
    if (normalizedPhone.length < 8 || normalizedPhone.length > 15) {
      setFormError('Saisissez un numéro de 8 à 15 chiffres.');
      return;
    }
    try {
      setIsSubmitting(true);
      setFormError(null);
      await onSubmit({ name: trimmedName || null, phone: normalizedPhone });
    } catch {
      setFormError('Création impossible. Veuillez réessayer.');
    } finally {
      setIsSubmitting(false);
    }
  };

  return (
    <div className="ui-dialog-backdrop fixed inset-0 z-[80] flex items-center justify-center p-4" role="dialog" aria-modal="true" aria-labelledby="new-customer-title">
      <GlassSurface variant="dialog" className="w-full max-w-md overflow-hidden">
        <div className="flex items-center justify-between border-b border-border px-5 py-4">
          <div className="flex items-center gap-2">
            <div className="flex h-9 w-9 items-center justify-center rounded-lg bg-brand-50 text-brand-700">
              <UserPlus className="h-4 w-4" />
            </div>
            <div>
              <h3 id="new-customer-title" className="text-base font-semibold text-foreground">Nouveau client</h3>
              <p className="text-xs font-semibold text-muted-foreground">Ajoutez un client pour commencer un échange.</p>
            </div>
          </div>
          <button type="button" onClick={onClose} className="rounded-lg p-1 text-muted-foreground hover:bg-muted hover:text-foreground" aria-label="Fermer">
            <X className="h-5 w-5" />
          </button>
        </div>
        <form onSubmit={handleSubmit} className="space-y-4 px-5 py-5">
          <div>
            <label htmlFor="new-customer-name" className="text-xs font-bold uppercase tracking-wide text-muted-foreground">Nom</label>
            <input
              id="new-customer-name"
              type="text"
              value={name}
              onChange={(event) => setName(event.target.value)}
              className="input-premium mt-1.5 w-full"
              placeholder="Ex. : Salma Bouchikhi"
              autoComplete="name"
            />
          </div>
          <div>
            <label htmlFor="new-customer-phone" className="text-xs font-bold uppercase tracking-wide text-muted-foreground">Téléphone</label>
            <input
              id="new-customer-phone"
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
          </div>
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
              {isSubmitting ? <Loader2 className="h-4 w-4 animate-spin" /> : <UserPlus className="h-4 w-4" />}
              Créer le client
            </button>
          </div>
        </form>
      </GlassSurface>
    </div>
  );
}
