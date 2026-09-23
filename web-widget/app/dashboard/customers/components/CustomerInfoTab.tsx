import React, { memo } from 'react';
import { Copy, ExternalLink, Pencil, Trash2 } from 'lucide-react';
import { ConversationSummary } from '@/lib/api';
import { toastError, toastSuccess } from '@/lib/appToast';
import { RelativeTime } from './RelativeTime';

export const CustomerInfoTab = memo(function CustomerInfoTab({
  conversation,
  onEditCustomer,
  onDeleteCustomer,
}: {
  conversation: ConversationSummary;
  onEditCustomer: () => void;
  onDeleteCustomer: () => void;
}) {
  const copyPhone = async () => {
    try {
      await navigator.clipboard.writeText(conversation.customerPhone);
      toastSuccess('Numéro de téléphone copié.');
    } catch {
      toastError('Impossible de copier le numéro.');
    }
  };
  return (
    <div className="space-y-4">
      <div>
        <h3 className="text-sm font-semibold text-foreground">Coordonnées</h3>
        <dl className="mt-3 space-y-3 text-sm">
          <div>
            <dt className="text-xs text-muted-foreground">Nom du client</dt>
            <dd className="mt-1 break-words font-medium text-foreground">
              {conversation.customerName || 'Non renseigné'}
            </dd>
          </div>
          <div>
            <dt className="text-xs text-muted-foreground">Téléphone</dt>
            <dd className="mt-1 flex min-h-10 items-center gap-2 rounded-lg border border-border bg-white py-1 pl-3 pr-1">
              <span className="min-w-0 flex-1 break-all tabular-nums" dir="ltr">
                {conversation.customerPhone}
              </span>
              <button
                type="button"
                onClick={() => void copyPhone()}
                aria-label="Copier le numéro"
                className="flex h-8 w-8 shrink-0 items-center justify-center rounded-md text-muted-foreground hover:bg-muted focus-visible:outline focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-primaire"
              >
                <Copy className="h-4 w-4" />
              </button>
            </dd>
          </div>
          <div>
            <dt className="text-xs text-muted-foreground">Dernière activité</dt>
            <dd className="mt-1">
              <RelativeTime value={conversation.lastActivity} />
            </dd>
          </div>
        </dl>
      </div>
      <div className="flex flex-wrap gap-2 border-t border-border pt-3">
        <a
          href={`https://wa.me/${conversation.customerPhone.replace(/[^0-9]/g, '')}`}
          target="_blank"
          rel="noopener noreferrer"
          className="inline-flex min-h-10 flex-1 items-center justify-center gap-2 whitespace-nowrap rounded-lg border border-border bg-white px-2 py-2 text-sm font-semibold text-primaire hover:bg-muted focus-visible:outline focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-primaire"
        >
          <ExternalLink className="h-4 w-4" />
          Ouvrir WhatsApp
        </a>
        <button
          type="button"
          onClick={onEditCustomer}
          className="inline-flex min-h-10 flex-1 items-center justify-center gap-2 whitespace-nowrap rounded-lg border border-border bg-white px-2 py-2 text-sm font-semibold text-foreground hover:bg-muted focus-visible:outline focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-primaire"
        >
          <Pencil className="h-4 w-4" />
          Modifier le client
        </button>
        <button
          type="button"
          onClick={onDeleteCustomer}
          className="inline-flex min-h-10 w-full items-center justify-center gap-2 rounded-lg border border-destructive/20 px-3 py-2 text-sm font-semibold text-destructive hover:bg-destructive/10 focus-visible:outline focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-destructive"
        >
          <Trash2 className="h-4 w-4" />
          Supprimer le client
        </button>
      </div>
    </div>
  );
});
