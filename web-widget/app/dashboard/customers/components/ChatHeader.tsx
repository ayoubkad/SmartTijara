import React from 'react';
import { CheckCircle2, Clock3, Edit2, Phone, Trash2, UserCheck } from 'lucide-react';
import { ConversationSummary } from '@/lib/api';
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
}: {
  conversation: ConversationSummary;
  onTakeover: () => void;
  onRelease: () => void;
  onResolve: () => void;
  onEditCustomer?: () => void;
  onDeleteCustomer?: () => void;
}) {
  const meta = STATUS_META[conversation.status];
  return (
    <div className="border-b border-slate-200 bg-white px-4 py-4 sm:px-6">
      <div className="flex flex-col gap-4 md:flex-row md:items-center md:justify-between">
        <div className="min-w-0">
          <div className="flex items-center gap-3">
            <CustomerAvatar name={conversation.customerName} phone={conversation.customerPhone} size="md" />
            <div className="min-w-0">
              <h2 className="truncate text-lg font-bold text-slate-950">
                {conversation.customerName || maskPhone(conversation.customerPhone)}
              </h2>
              <div className="mt-1 flex flex-wrap items-center gap-x-3 gap-y-1 text-xs font-semibold text-slate-500">
                <span className="inline-flex items-center gap-1.5">
                  <Phone className="h-3.5 w-3.5" />
                  {conversation.customerPhone || 'Unknown'}
                </span>
                <span className="inline-flex items-center gap-1.5">
                  <Clock3 className="h-3.5 w-3.5" />
                  <RelativeTime value={conversation.lastActivity} />
                </span>
              </div>
            </div>
          </div>
        </div>
        <div className="flex flex-wrap items-center gap-2">
          <span className={`inline-flex items-center gap-1.5 rounded-lg border px-3 py-2 text-xs font-bold ${meta.className}`}>
            <span className={`h-2 w-2 rounded-full ${meta.dotClass}`} />
            {meta.label}
          </span>
          {onEditCustomer && (
            <button
              onClick={onEditCustomer}
              className="btn-premium px-3 py-2.5 text-slate-500 hover:text-slate-900"
              title="Edit Customer"
            >
              <Edit2 className="h-4 w-4" />
            </button>
          )}
          {onDeleteCustomer && (
            <button
              onClick={onDeleteCustomer}
              className="btn-premium px-3 py-2.5 text-red-500 hover:text-red-700 hover:bg-red-50"
              title="Delete Customer"
            >
              <Trash2 className="h-4 w-4" />
            </button>
          )}
          {conversation.status !== 'RESOLVED' && (
            <button
              onClick={onResolve}
              className="inline-flex items-center justify-center gap-2 rounded-lg border border-emerald-200 bg-emerald-50 px-4 py-2.5 text-sm font-bold text-emerald-700 shadow-sm transition-colors hover:bg-emerald-100"
            >
              <CheckCircle2 className="h-4 w-4" />
              Mark resolved
            </button>
          )}
          {conversation.status === 'HUMAN_TAKEN' ? (
            <button onClick={onRelease} className="btn-premium px-4 py-2.5">
              <CheckCircle2 className="h-4 w-4" />
              Release to AI
            </button>
          ) : (
            <button onClick={onTakeover} className="btn-brand px-4 py-2.5">
              <UserCheck className="h-4 w-4" />
              Take Over
            </button>
          )}
        </div>
      </div>
    </div>
  );
}
