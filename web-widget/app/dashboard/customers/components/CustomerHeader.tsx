import React, { memo } from 'react';
import {
  ArrowLeft,
  CheckCircle2,
  Loader2,
  PanelRight,
  UserCheck,
} from 'lucide-react';
import { ConversationSummary } from '@/lib/api';
import { maskPhone } from '@/lib/phone';
import { STATUS_META } from '../types';
import { CustomerAvatar } from './CustomerAvatar';
import { RelativeTime } from './RelativeTime';

export const CustomerHeader = memo(function CustomerHeader({
  conversation,
  onTakeover,
  onRelease,
  onResolve,
  onBack,
  onShowContext,
  isUpdating = false,
}: {
  conversation: ConversationSummary;
  onTakeover: () => void;
  onRelease: () => void;
  onResolve: () => void;
  onBack: () => void;
  onShowContext: () => void;
  isUpdating?: boolean;
}) {
  const meta = STATUS_META[conversation.status];
  return (
    <header className="sticky top-0 z-10 shrink-0 bg-white px-4 py-3 border-b border-border">
      <div className="flex min-w-0 items-center gap-3">
        <button
          type="button"
          onClick={onBack}
          className="rounded-lg p-2 text-muted-foreground hover:bg-muted lg:hidden"
          aria-label="Retour à la liste des conversations"
        >
          <ArrowLeft className="h-5 w-5" />
        </button>
        <CustomerAvatar
          name={conversation.customerName}
          phone={conversation.customerPhone}
          size="md"
        />
        <div className="min-w-0 flex-1">
          <h2
            className="truncate text-lg font-semibold tracking-tight text-foreground"
            title={conversation.customerName || conversation.customerPhone}
          >
            {conversation.customerName || maskPhone(conversation.customerPhone)}
          </h2>
          <p className="mt-0.5 truncate text-xs text-muted-foreground">
            Actif <RelativeTime value={conversation.lastActivity} />
          </p>
        </div>
        <button
          type="button"
          onClick={onShowContext} data-context-toggle
          className="inline-flex shrink-0 items-center gap-2 rounded-lg p-2 text-sm font-medium text-muted-foreground hover:bg-muted"
          aria-label="Afficher le contexte client"
          aria-haspopup="dialog"
        >
          <PanelRight className="h-4 w-4" />
          <span className="hidden sm:inline">Contexte client</span>
        </button>
      </div>
      <div className="mt-3 flex flex-wrap items-center gap-2">
        <span
          className={`mr-auto inline-flex items-center gap-1.5 rounded-full px-2 py-1 text-xs font-medium ${meta.className}`}
        >
          <span
            className={`h-1.5 w-1.5 shrink-0 rounded-full ${meta.dotClass}`}
          />
          {meta.label}
        </span>
        {conversation.status !== 'RESOLVED' && (
          <button
            type="button"
            onClick={onResolve}
            disabled={isUpdating}
            className="inline-flex items-center gap-1.5 rounded-lg px-2.5 py-2 text-xs font-semibold text-muted-foreground hover:bg-muted disabled:opacity-50"
          >
            <CheckCircle2 className="h-4 w-4" />
            Résoudre
          </button>
        )}
        <button
          type="button"
          onClick={
            conversation.status === 'HUMAN_TAKEN' ? onRelease : onTakeover
          }
          disabled={isUpdating}
          className="btn-brand px-3 py-2 text-xs disabled:opacity-50"
        >
          {isUpdating ? (
            <Loader2 className="h-4 w-4 animate-spin" />
          ) : (
            <UserCheck className="h-4 w-4" />
          )}
          {conversation.status === 'HUMAN_TAKEN'
            ? 'Rendre à l’IA'
            : conversation.status === 'RESOLVED'
              ? 'Rouvrir la conversation'
              : 'Prendre en charge'}
        </button>
      </div>
    </header>
  );
});
