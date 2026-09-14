import React from 'react';
import { Zap } from 'lucide-react';
import { ConversationSummary } from '@/lib/api';
import { STATUS_META } from '../types';
import { RelativeTime } from './RelativeTime';
import { maskPhone } from '@/lib/phone';
import { truncate } from '../utils/truncate';
import { CustomerAvatar } from './CustomerAvatar';
import { ContextMenu } from './ContextMenu';

export function ConversationRow({
  conversation,
  isSelected,
  onSelect,
  onEditCustomer,
  onDeleteCustomer,
}: {
  conversation: ConversationSummary;
  isSelected: boolean;
  onSelect: () => void;
  onEditCustomer?: () => void;
  onDeleteCustomer?: () => void;
}) {
  const meta = STATUS_META[conversation.status];

  let rolePrefix = '';
  if (conversation.lastMessageRole === 'AI') {
    rolePrefix = 'AI: ';
  } else if (conversation.lastMessageRole === 'CUSTOMER') {
    rolePrefix = 'Client: ';
  } else if (conversation.lastMessageRole === 'HUMAN') {
    rolePrefix = 'Vous: ';
  }

  return (
    <div
      onClick={onSelect}
      role="button"
      tabIndex={0}
      onKeyDown={(e) => {
        if (e.key === 'Enter' || e.key === ' ') {
          e.preventDefault();
          onSelect();
        }
      }}
      aria-current={isSelected ? 'true' : undefined}
      className={`group relative flex w-full gap-3 border-b border-slate-100 px-4 py-4 text-left transition-colors outline-none ${
        isSelected ? 'bg-blue-50/80 shadow-[inset_3px_0_0_#2563eb]' : 'bg-white hover:bg-slate-50 focus-visible:bg-slate-50'
      }`}
    >
      <CustomerAvatar name={conversation.customerName} phone={conversation.customerPhone} size="md" />
      <div className="min-w-0 flex-1 relative">
        <div className="flex items-center justify-between gap-3">
          <div className="truncate pr-6 text-sm font-semibold text-slate-900">
            {conversation.customerName || maskPhone(conversation.customerPhone)}
          </div>
          <div className="shrink-0 text-xs font-semibold text-slate-400">
            <RelativeTime value={conversation.lastActivity} />
          </div>
        </div>
        <div className="mt-1 truncate text-sm text-slate-500 pr-4">
          {conversation.lastMessage ? (
            <div className="flex items-center gap-1.5 overflow-hidden">
              <span className="shrink-0 font-semibold text-slate-700" dir="ltr">
                {rolePrefix}
              </span>
              <bdi dir="auto" className="truncate">
                {truncate(conversation.lastMessage, 50)}
              </bdi>
            </div>
          ) : (
            'Aucun message'
          )}
        </div>
        <div className="mt-2 flex items-center justify-between gap-2 pr-6">
          <span className={`inline-flex items-center gap-1.5 rounded-full border px-2 py-0.5 text-[11px] font-bold ${meta.className}`}>
            <span className={`h-1.5 w-1.5 rounded-full ${meta.dotClass}`} />
            {meta.label}
          </span>
          {conversation.priorityScore > 0 && (
            <span
              className="inline-flex items-center gap-1 rounded-full bg-slate-100 px-2 py-0.5 text-[11px] font-bold text-slate-600"
              title={`Lead priority score: ${conversation.priorityScore}. Higher means more urgent (escalations and hot-lead signals).`}
            >
              <Zap className="h-3 w-3 text-amber-500" />
              {conversation.priorityScore}
            </span>
          )}
          {conversation.unreadCount > 0 && (
            <span className="inline-flex min-w-5 items-center justify-center rounded-full bg-blue-600 px-1.5 py-0.5 text-[11px] font-bold text-white" aria-label={`${conversation.unreadCount} message${conversation.unreadCount > 1 ? 's' : ''} non lu${conversation.unreadCount > 1 ? 's' : ''}`}>
              {conversation.unreadCount > 99 ? '99+' : conversation.unreadCount}
            </span>
          )}
        </div>
        <div className="absolute top-0 right-0 opacity-0 group-hover:opacity-100 focus-within:opacity-100 transition-opacity">
          <ContextMenu
            phone={conversation.customerPhone}
            onEditCustomer={onEditCustomer}
            onDeleteCustomer={onDeleteCustomer}
          />
        </div>
      </div>
    </div>
  );
}
