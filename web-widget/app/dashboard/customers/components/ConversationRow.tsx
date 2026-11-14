'use client';

import { useI18n } from '@/lib/i18n';
import React, { memo } from 'react';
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
  isChannelAiPaused = false,
  onSelect,
  onEditCustomer,
  onDeleteCustomer,
}: {
  conversation: ConversationSummary;
  isSelected: boolean;
  isChannelAiPaused?: boolean;
  onSelect: (conversation: ConversationSummary) => void;
  onEditCustomer?: (conversation: ConversationSummary) => void;
  onDeleteCustomer?: (conversation: ConversationSummary) => void;
}) {
  const { t, locale, formatNumber } = useI18n();
  const isInstagram = isInstagramConversation(conversation);
  const hasCustomerMenu = (!isInstagram && Boolean(conversation.customerPhone)) || (isInstagram && Boolean(onDeleteCustomer || conversation.instagramUsername));
  const senderLabel = conversation.lastMessageRole === 'AI'
    ? t("customers.ui.agent_ia")
    : conversation.lastMessageRole === 'CUSTOMER'
      ? t("customers.ui.client")
      : conversation.lastMessageRole === 'HUMAN'
        ? t("customers.ui.vous")
        : '';

  return (
    <div className={styles.row} data-has-menu={hasCustomerMenu}>
      <button
        type="button"
        onClick={() => onSelect(conversation)}
        aria-current={isSelected ? 'true' : undefined}
        className={`commerce-conversation ${styles.rowSelect} ${
          isSelected
            ? 'bg-slate-100/90 dark:bg-white/[0.06] border-s-[3px] border-s-[#0F3D3E] dark:border-s-emerald-400'
            : ''
        }`}
      >
        <CustomerAvatar
          name={conversation.customerName}
          phone={isInstagram ? null : conversation.customerPhone}
          avatarUrl={conversation.customerAvatarUrl}
          size="md"
        />
        <div className={styles.rowContent}>
          <div className={styles.rowHeading}>
            <span className={`${styles.rowName} text-start rtl:text-right ltr:text-left`}>
              {isInstagram && !conversation.customerName?.trim() && conversation.instagramUsername ? (
                <span dir="ltr" className="inline-block">@{conversation.instagramUsername}</span>
              ) : (
                <bdi>{conversationDisplayName(conversation, t)}</bdi>
              )}
            </span>
            <span className={styles.rowActivity}>
              <RelativeTime value={conversation.lastActivity} />
            </span>
          </div>
          <div className={styles.preview}>
            {conversation.lastMessage ? (
              <p className={styles.previewText}>
                {senderLabel && <><bdi className={styles.previewSource}>{senderLabel}:</bdi>{' '}</>}
                <bdi dir="auto" style={{ unicodeBidi: 'plaintext' }}>{conversation.lastMessage}</bdi>
              </p>
            ) : (
              <span className={styles.previewText}>{t("customers.ui.aucun_message")}</span>
            )}
          </div>
          <div className={styles.rowMetadata}>
            {isInstagram && (
              <span className="text-xs font-medium text-muted-foreground">
                {conversation.instagramUsername ? (
                  <span dir="ltr" className="inline-block">@{conversation.instagramUsername}</span>
                ) : (
                  'Instagram'
                )}
              </span>
            )}
            {isChannelAiPaused && conversation.status === 'AI_HANDLING' ? (
              <span className={`ui-badge ui-badge--neutral ${styles.listStatus}`} data-status="AI_HANDLING" data-presentation="dot">
                <span className="h-1.5 w-1.5 shrink-0 rounded-full bg-current opacity-60" aria-hidden="true" />
                {t("customers.ui.en_attente")}
              </span>
            ) : (
              <ConversationStatusBadge status={conversation.status} presentation="dot" className={styles.listStatus} />
            )}
            <span className={styles.rowIndicators}>
              {conversation.unreadCount > 0 && (
                <span className={styles.unread} aria-label={t(`customers.messages.unread.${new Intl.PluralRules(locale).select(conversation.unreadCount)}`, { count: conversation.unreadCount })}>
                  {conversation.unreadCount > 99 ? `${formatNumber(99)}+` : formatNumber(conversation.unreadCount)}
                </span>
              )}
            </span>
          </div>
        </div>
      </button>
      {hasCustomerMenu && (
        <div className={styles.rowMenu}>
          <ContextMenu
            phone={isInstagram ? null : conversation.customerPhone}
            customerName={conversation.customerName}
            channel={conversation.channel || 'WHATSAPP'}
            instagramUsername={conversation.instagramUsername}
            onEditCustomer={!isInstagram && onEditCustomer ? () => onEditCustomer(conversation) : undefined}
            onDeleteCustomer={onDeleteCustomer ? () => onDeleteCustomer(conversation) : undefined}
            onDeleteConversation={onDeleteCustomer ? () => onDeleteCustomer(conversation) : undefined}
          />
        </div>
      )}
    </div>
  );
});
