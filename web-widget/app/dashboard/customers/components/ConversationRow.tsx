import React, { memo } from 'react';
import { Zap } from 'lucide-react';
import { ConversationSummary } from '@/lib/api';
import { ConversationStatusBadge } from '@/components/ConversationStatusBadge';
import { RelativeTime } from './RelativeTime';
import { conversationDisplayName, isInstagramConversation } from '../utils/conversationIdentity';
import { CustomerAvatar } from './CustomerAvatar';
import { ContextMenu } from './ContextMenu';
import styles from './conversation-components.module.css';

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
  const senderLabel = conversation.lastMessageRole === 'AI'
    ? 'Agent IA'
    : conversation.lastMessageRole === 'CUSTOMER'
      ? 'Client'
      : conversation.lastMessageRole === 'HUMAN'
        ? 'Vous'
        : '';

  return (
    <div className={styles.row}>
      <button
        type="button"
        onClick={() => onSelect(conversation)}
        aria-current={isSelected ? 'true' : undefined}
        className={`commerce-conversation ${styles.rowSelect}`}
      >
        <CustomerAvatar name={conversation.customerName} phone={isInstagramConversation(conversation) ? null : conversation.customerPhone} size="md" />
        <div className={styles.rowContent}>
          <div className={styles.rowHeading}>
            <span className={styles.rowName} dir="auto">
              {conversationDisplayName(conversation)}
            </span>
            <span className={styles.rowActivity}>
              <RelativeTime value={conversation.lastActivity} />
            </span>
          </div>
          <div className={styles.preview}>
            {conversation.lastMessage ? (
              <>
                {senderLabel && <span className={styles.previewSource} dir="ltr">{senderLabel}</span>}
                <bdi dir="auto" className={styles.previewText}>{conversation.lastMessage}</bdi>
              </>
            ) : (
              <span className={styles.previewText}>Aucun message</span>
            )}
          </div>
          <div className={styles.rowMetadata}>
            {isInstagramConversation(conversation) && <span className="text-xs font-medium text-muted-foreground">Instagram</span>}
            <ConversationStatusBadge status={conversation.status} />
            <span className={styles.rowIndicators}>
              {conversation.priorityScore > 0 && (
                <span
                  className={styles.priority}
                  title={`Priorité du client : ${conversation.priorityScore}. Un score élevé indique une intervention plus urgente.`}
                >
                  <Zap className="h-3.5 w-3.5 text-warning" aria-hidden="true" />
                  {conversation.priorityScore}
                </span>
              )}
              {conversation.unreadCount > 0 && (
                <span className={styles.unread} aria-label={`${conversation.unreadCount} message${conversation.unreadCount > 1 ? 's' : ''} non lu${conversation.unreadCount > 1 ? 's' : ''}`}>
                  {conversation.unreadCount > 99 ? '99+' : conversation.unreadCount}
                </span>
              )}
            </span>
          </div>
        </div>
      </button>
      {!isInstagramConversation(conversation) && conversation.customerPhone && <div className={styles.rowMenu}>
        <ContextMenu
          phone={conversation.customerPhone}
          customerName={conversation.customerName}
          onEditCustomer={onEditCustomer ? () => onEditCustomer(conversation) : undefined}
          onDeleteCustomer={onDeleteCustomer ? () => onDeleteCustomer(conversation) : undefined}
        />
      </div>}
    </div>
  );
});
