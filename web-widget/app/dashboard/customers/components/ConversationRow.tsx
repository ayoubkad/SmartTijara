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

type TranslateFn = ReturnType<typeof useI18n>['t'];
type FormatNumberFn = ReturnType<typeof useI18n>['formatNumber'];

function shouldShowCustomerMenu(
  conversation: ConversationSummary,
  isInstagram: boolean,
  hasDeleteAction: boolean,
): boolean {
  if (isInstagram) {
    return hasDeleteAction || Boolean(conversation.instagramUsername);
  }
  return Boolean(conversation.customerPhone);
}

function resolveSenderLabel(
  role: ConversationSummary['lastMessageRole'],
  t: TranslateFn,
): string {
  switch (role) {
    case 'AI':
      return t('customers.ui.agent_ia');
    case 'CUSTOMER':
      return t('customers.ui.client');
    case 'HUMAN':
      return t('customers.ui.vous');
    default:
      return '';
  }
}

function formatUnreadAriaLabel(
  unreadCount: number,
  locale: string,
  t: TranslateFn,
): string {
  const pluralCategory = new Intl.PluralRules(locale).select(unreadCount);
  return t(`customers.messages.unread.${pluralCategory}`, { count: unreadCount });
}

function ConversationDisplayName({
  conversation,
  isInstagram,
  t,
}: {
  conversation: ConversationSummary;
  isInstagram: boolean;
  t: TranslateFn;
}) {
  const hasBlankName = !conversation.customerName?.trim();
  if (isInstagram && hasBlankName && conversation.instagramUsername) {
    return <span dir="ltr" className="inline-block">@{conversation.instagramUsername}</span>;
  }
  return <bdi>{conversationDisplayName(conversation, t)}</bdi>;
}

function ConversationMessagePreview({
  lastMessage,
  senderLabel,
  t,
}: {
  lastMessage?: string | null;
  senderLabel: string;
  t: TranslateFn;
}) {
  if (!lastMessage) {
    return <span className={styles.previewText}>{t('customers.ui.aucun_message')}</span>;
  }
  return (
    <p className={styles.previewText}>
      {senderLabel && <><bdi className={styles.previewSource}>{senderLabel}:</bdi>{' '}</>}
      <bdi dir="auto" style={{ unicodeBidi: 'plaintext' }}>{lastMessage}</bdi>
    </p>
  );
}

function ConversationRowStatus({
  status,
  isChannelAiPaused,
  t,
}: {
  status: ConversationSummary['status'];
  isChannelAiPaused: boolean;
  t: TranslateFn;
}) {
  if (isChannelAiPaused && status === 'AI_HANDLING') {
    return (
      <span className={`ui-badge ui-badge--neutral ${styles.listStatus}`} data-status="AI_HANDLING" data-presentation="dot">
        <span className="h-1.5 w-1.5 shrink-0 rounded-full bg-current opacity-60" aria-hidden="true" />
        {t('customers.ui.en_attente')}
      </span>
    );
  }
  return <ConversationStatusBadge status={status} presentation="dot" className={styles.listStatus} />;
}

function InstagramChannelBadge({ instagramUsername }: { instagramUsername?: string | null }) {
  return (
    <span className="text-xs font-medium text-muted-foreground">
      {instagramUsername ? (
        <span dir="ltr" className="inline-block">@{instagramUsername}</span>
      ) : (
        'Instagram'
      )}
    </span>
  );
}

function UnreadCountBadge({
  unreadCount,
  locale,
  t,
  formatNumber,
}: {
  unreadCount: number;
  locale: string;
  t: TranslateFn;
  formatNumber: FormatNumberFn;
}) {
  if (unreadCount <= 0) {
    return null;
  }
  const displayCount = unreadCount > 99 ? `${formatNumber(99)}+` : formatNumber(unreadCount);
  return (
    <span className={styles.unread} aria-label={formatUnreadAriaLabel(unreadCount, locale, t)}>
      {displayCount}
    </span>
  );
}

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
  const hasCustomerMenu = shouldShowCustomerMenu(conversation, isInstagram, Boolean(onDeleteCustomer));
  const senderLabel = resolveSenderLabel(conversation.lastMessageRole, t);
  const selectedClassName = isSelected
    ? 'bg-slate-100/90 dark:bg-white/[0.06] border-s-[3px] border-s-[#0F3D3E] dark:border-s-emerald-400'
    : '';
  const contactPhone = isInstagram ? null : conversation.customerPhone;
  const editHandler = !isInstagram && onEditCustomer ? () => onEditCustomer(conversation) : undefined;
  const deleteHandler = onDeleteCustomer ? () => onDeleteCustomer(conversation) : undefined;

  return (
    <div className={styles.row} data-has-menu={hasCustomerMenu}>
      <button
        type="button"
        onClick={() => onSelect(conversation)}
        aria-current={isSelected ? 'true' : undefined}
        className={`commerce-conversation ${styles.rowSelect} ${selectedClassName}`}
      >
        <CustomerAvatar
          name={conversation.customerName}
          phone={contactPhone}
          avatarUrl={conversation.customerAvatarUrl}
          size="md"
        />
        <div className={styles.rowContent}>
          <div className={styles.rowHeading}>
            <span className={`${styles.rowName} text-start rtl:text-right ltr:text-left`}>
              <ConversationDisplayName conversation={conversation} isInstagram={isInstagram} t={t} />
            </span>
            <span className={styles.rowActivity}>
              <RelativeTime value={conversation.lastActivity} />
            </span>
          </div>
          <div className={styles.preview}>
            <ConversationMessagePreview lastMessage={conversation.lastMessage} senderLabel={senderLabel} t={t} />
          </div>
          <div className={styles.rowMetadata}>
            {isInstagram && <InstagramChannelBadge instagramUsername={conversation.instagramUsername} />}
            <ConversationRowStatus status={conversation.status} isChannelAiPaused={isChannelAiPaused} t={t} />
            <span className={styles.rowIndicators}>
              <UnreadCountBadge
                unreadCount={conversation.unreadCount}
                locale={locale}
                t={t}
                formatNumber={formatNumber}
              />
            </span>
          </div>
        </div>
      </button>
      {hasCustomerMenu && (
        <div className={styles.rowMenu}>
          <ContextMenu
            phone={contactPhone}
            customerName={conversation.customerName}
            channel={conversation.channel || 'WHATSAPP'}
            instagramUsername={conversation.instagramUsername}
            onEditCustomer={editHandler}
            onDeleteCustomer={deleteHandler}
            onDeleteConversation={deleteHandler}
          />
        </div>
      )}
    </div>
  );
});
