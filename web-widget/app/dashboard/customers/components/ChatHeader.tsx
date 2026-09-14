import React from 'react';
import { ArrowLeft, CheckCircle2, Clock3, Copy, Edit2, ExternalLink, Loader2, Phone, Trash2, UserCheck } from 'lucide-react';
import { ConversationSummary } from '@/lib/api';
import { toastError, toastSuccess } from '@/lib/appToast';
import { STATUS_META } from '../types';
import { maskPhone } from '@/lib/phone';
import { RelativeTime } from './RelativeTime';
import { CustomerAvatar } from './CustomerAvatar';

export function ChatHeader({
  conversation,
  onTakeover,
  onRelease,
  onResolve,
  onEditCustomer,
  onDeleteCustomer,
  onBack,
  isUpdating = false,
}: {
  conversation: ConversationSummary;
  onTakeover: () => void;
  onRelease: () => void;
  onResolve: () => void;
  onEditCustomer?: () => void;
  onDeleteCustomer?: () => void;
  onBack?: () => void;
  isUpdating?: boolean;
}) {
  const meta = STATUS_META[conversation.status];
  const displayName = conversation.customerName || maskPhone(conversation.customerPhone);

  const copyPhone = async () => {
    try {
      await navigator.clipboard.writeText(conversation.customerPhone);
      toastSuccess('Numéro de téléphone copié.');
    } catch {
      toastError('Impossible de copier le numéro.');
    }
  };

  const openWhatsApp = () => {
    const normalizedPhone = conversation.customerPhone.replace(/[^0-9]/g, '');
    window.open(`https://wa.me/${normalizedPhone}`, '_blank', 'noopener,noreferrer');
  };

  const primaryLabel = conversation.status === 'HUMAN_TAKEN'
    ? 'Rendre à l’IA'
    : conversation.status === 'RESOLVED'
      ? 'Rouvrir la conversation'
      : 'Prendre en charge';

  return (
    <header className="border-b border-slate-200 bg-white px-3 py-3 sm:px-5">
      <div className="flex flex-col gap-3 xl:flex-row xl:items-center xl:justify-between">
        <div className="flex min-w-0 items-center gap-3">
          {onBack && (
            <button type="button" onClick={onBack} className="flex h-9 w-9 shrink-0 items-center justify-center rounded-lg text-slate-500 transition-colors hover:bg-slate-100 hover:text-slate-900 lg:hidden" aria-label="Retour à la liste des conversations">
              <ArrowLeft className="h-5 w-5" />
            </button>
          )}
          <CustomerAvatar name={conversation.customerName} phone={conversation.customerPhone} size="md" />
          <div className="min-w-0">
            <div className="flex min-w-0 items-center gap-2">
              <h2 className="truncate text-base font-semibold tracking-tight text-slate-900 sm:text-lg">{displayName}</h2>
              <span className={`hidden shrink-0 items-center gap-1.5 rounded-full border px-2 py-1 text-[10px] font-bold sm:inline-flex ${meta.className}`}>
                <span className={`h-1.5 w-1.5 rounded-full ${meta.dotClass}`} />
                {meta.label}
              </span>
            </div>
            <div className="mt-1 flex flex-wrap items-center gap-x-3 gap-y-1 text-xs font-medium text-slate-500">
              <span className="inline-flex items-center gap-1.5"><Phone className="h-3.5 w-3.5" />{conversation.customerPhone || 'Unknown'}</span>
              <span className="inline-flex items-center gap-1.5"><Clock3 className="h-3.5 w-3.5" />Actif <RelativeTime value={conversation.lastActivity} /></span>
            </div>
          </div>
        </div>

        <div className="flex flex-wrap items-center gap-2">
          <span className={`inline-flex items-center gap-1.5 rounded-lg border px-2.5 py-2 text-xs font-bold sm:hidden ${meta.className}`}>
            <span className={`h-1.5 w-1.5 rounded-full ${meta.dotClass}`} /> {meta.label}
          </span>
          <button type="button" onClick={() => void copyPhone()} className="flex h-9 w-9 items-center justify-center rounded-lg border border-slate-200 text-slate-500 transition-colors hover:bg-slate-50 hover:text-slate-900" aria-label="Copier le numéro">
            <Copy className="h-4 w-4" />
          </button>
          <button type="button" onClick={openWhatsApp} className="flex h-9 w-9 items-center justify-center rounded-lg border border-slate-200 text-slate-500 transition-colors hover:bg-slate-50 hover:text-slate-900" aria-label="Ouvrir la conversation dans WhatsApp">
            <ExternalLink className="h-4 w-4" />
          </button>
          {onEditCustomer && (
            <button type="button" onClick={onEditCustomer} disabled={isUpdating} className="flex h-9 w-9 items-center justify-center rounded-lg border border-slate-200 text-slate-500 transition-colors hover:bg-slate-50 hover:text-slate-900 disabled:cursor-not-allowed disabled:opacity-50" aria-label="Modifier le client">
              <Edit2 className="h-4 w-4" />
            </button>
          )}
          {onDeleteCustomer && (
            <button type="button" onClick={onDeleteCustomer} disabled={isUpdating} className="flex h-9 w-9 items-center justify-center rounded-lg border border-slate-200 text-slate-500 transition-colors hover:border-red-200 hover:bg-red-50 hover:text-red-700 disabled:cursor-not-allowed disabled:opacity-50" aria-label="Supprimer le client">
              <Trash2 className="h-4 w-4" />
            </button>
          )}
          {conversation.status !== 'RESOLVED' && (
            <button type="button" onClick={onResolve} disabled={isUpdating} className="inline-flex items-center justify-center gap-2 rounded-lg border border-emerald-200 bg-emerald-50 px-3 py-2 text-sm font-semibold text-emerald-700 transition-colors hover:bg-emerald-100 disabled:cursor-not-allowed disabled:opacity-50">
              <CheckCircle2 className="h-4 w-4" /> Résoudre
            </button>
          )}
          <button type="button" onClick={conversation.status === 'HUMAN_TAKEN' ? onRelease : onTakeover} disabled={isUpdating} className="btn-brand px-3 py-2 disabled:cursor-not-allowed">
            {isUpdating ? <Loader2 className="h-4 w-4 animate-spin" /> : conversation.status === 'HUMAN_TAKEN' ? <CheckCircle2 className="h-4 w-4" /> : <UserCheck className="h-4 w-4" />}
            {primaryLabel}
          </button>
        </div>
      </div>
    </header>
  );
}
