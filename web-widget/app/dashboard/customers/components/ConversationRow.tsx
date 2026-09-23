import React, { memo } from 'react';
import { Zap } from 'lucide-react';
import { ConversationSummary } from '@/lib/api';
import { STATUS_META } from '../types';
import { RelativeTime } from './RelativeTime';
import { maskPhone } from '@/lib/phone';
import { CustomerAvatar } from './CustomerAvatar';
import { ContextMenu } from './ContextMenu';

export const ConversationRow = memo(function ConversationRow({
  conversation,
  isSelected,
  onSelect,
  onEditCustomer,
  onDeleteCustomer,
}: {
  conversation: ConversationSummary;
  isSelected: boolean;
  onSelect: (conversation: ConversationSummary) => void;
  onEditCustomer?: (conversation: ConversationSummary) => void;
  onDeleteCustomer?: (conversation: ConversationSummary) => void;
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
      onClick={() => onSelect(conversation)}
      role="button"
      tabIndex={0}
      onKeyDown={(e) => {
        if (e.target !== e.currentTarget) return;
        if (e.key === 'Enter' || e.key === ' ') {
          e.preventDefault();
          onSelect(conversation);
        }
      }}
      aria-current={isSelected ? 'true' : undefined}
      className={`group relative flex w-full gap-3 px-4 py-3.5 text-left transition-colors focus-visible:ring-2 focus-visible:ring-inset focus-visible:ring-primaire outline-none ${
        isSelected ? 'bg-primaire/[0.05] shadow-[inset_3px_0_0_#0E4A5A]' : 'bg-white hover:bg-muted focus-visible:bg-muted'
      }`}
    >
      <CustomerAvatar name={conversation.customerName} phone={conversation.customerPhone} size="md" />
      <div className="min-w-0 flex-1 relative">
        <div className="flex items-center justify-between gap-2 pr-5">
          <div className="truncate text-sm font-semibold text-foreground">
            {conversation.customerName || maskPhone(conversation.customerPhone)}
          </div>
          <div className="shrink-0 text-xs font-medium text-muted-foreground">
            <RelativeTime value={conversation.lastActivity} />
          </div>
        </div>
        <div className="mt-1 truncate text-sm text-muted-foreground pr-4">
          {conversation.lastMessage ? (
            <div className="flex items-center gap-1.5 overflow-hidden">
              <span className="shrink-0 font-semibold text-foreground" dir="ltr">
                {rolePrefix}
              </span>
              <bdi dir="auto" className="truncate">
                {conversation.lastMessage}
              </bdi>
            </div>
          ) : (
            'Aucun message'
          )}
        </div>
        <div className="mt-2 flex items-center justify-between gap-2 pr-6">
          <span className={`inline-flex items-center gap-1.5 rounded-full px-2 py-0.5 text-xs font-bold ${meta.className}`}>
            <span className={`h-1.5 w-1.5 rounded-full ${meta.dotClass}`} />
            {meta.label}
          </span>
          {conversation.priorityScore > 0 && (
            <span
              className="inline-flex items-center gap-1 rounded-full bg-muted px-2 py-0.5 text-xs font-bold text-muted-foreground"
              title={`Lead priority score: ${conversation.priorityScore}. Higher means more urgent (escalations and hot-lead signals).`}
            >
              <Zap className="h-3 w-3 text-amber-500" />
              {conversation.priorityScore}
            </span>
          )}
          {conversation.unreadCount > 0 && (
            <span className="inline-flex min-w-5 items-center justify-center rounded-full bg-primaire px-1.5 py-0.5 text-xs font-bold text-white" aria-label={`${conversation.unreadCount} message${conversation.unreadCount > 1 ? 's' : ''} non lu${conversation.unreadCount > 1 ? 's' : ''}`}>
              {conversation.unreadCount > 99 ? '99+' : conversation.unreadCount}
            </span>
          )}
        </div>
        <div className="absolute top-0 right-0 opacity-0 group-hover:opacity-100 focus-within:opacity-100 transition-opacity">
          <ContextMenu
            phone={conversation.customerPhone}
            onEditCustomer={onEditCustomer ? () => onEditCustomer(conversation) : undefined}
            onDeleteCustomer={onDeleteCustomer ? () => onDeleteCustomer(conversation) : undefined}
          />
        </div>
      </div>
    </div>
  );
});
