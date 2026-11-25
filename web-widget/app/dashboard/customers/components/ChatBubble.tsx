'use client';

import { useI18n } from '@/lib/i18n';
import React, { memo } from 'react';
import { ChatMessage } from '@/lib/api';
import { MarkdownText } from './MarkdownText';
import { MessageAttachment } from './MessageAttachment';
import { ProductMediaCarousel } from './ProductMediaCarousel';
import styles from './conversation-components.module.css';

function MessageMedia({ attachments, conversationId }: {
  attachments: ChatMessage['attachments'];
  conversationId?: string;
}) {
  const items = attachments ?? [];
  const videos = items.filter((attachment) => attachment.mediaType === 'video');
  const images = items.filter((attachment) => attachment.mediaType !== 'video');
  return (
    <div className={styles.messageAttachments}>
      {images.length > 1 ? (
        <ProductMediaCarousel attachments={images} conversationId={conversationId} />
      ) : images.map((attachment) => (
        <MessageAttachment key={`${conversationId ?? ''}:${attachment.id}`} attachment={attachment} conversationId={conversationId} />
      ))}
      {videos.map((attachment) => (
        <MessageAttachment key={`${conversationId ?? ''}:${attachment.id}`} attachment={attachment} conversationId={conversationId} />
      ))}
    </div>
  );
}

export const ChatBubble = memo(function ChatBubble({
  message,
  conversationId,
  continuation = false,
  groupEnd = true,
}: {
  message: ChatMessage;
  conversationId?: string;
  continuation?: boolean;
  groupEnd?: boolean;
}) {
  const { t, formatDate } = useI18n();
  const isCustomer = message.role === 'CUSTOMER';
  const isHuman = message.role === 'HUMAN' || message.senderType === 'MERCHANT';
  const isAi = !isCustomer && !isHuman;
  const senderLabel = isCustomer ? t("customers.ui.client") : isHuman ? t("customers.ui.vous") : t("customers.ui.agent_ia");
  const tone = isCustomer
    ? styles.customerBubble
    : isHuman
      ? styles.humanBubble
      : `${styles.aiBubble} bg-slate-100/90 border border-slate-200/80 text-slate-900 dark:bg-slate-800/70 dark:border-white/10 dark:text-slate-100`;
  const deliveryLabel = isCustomer ? null : message.deliveryStatus === 'SENDING' ? t("customers.ui.envoi_en_cours")
    : message.deliveryStatus === 'SENT' ? t("customers.ui.envoye")
    : message.deliveryStatus === 'FAILED' ? t("customers.ui.echec_de_lenvoi")
    : null;

  return (
    <div
      className={`${styles.message} ${isCustomer ? styles.incoming : styles.outgoing} ${continuation ? styles.continuation : ''}`}
      aria-label={t("customers.message.from", { sender: senderLabel })}
      data-continuation={continuation}
      data-group-end={groupEnd}
      data-message-role={message.role}
      data-message-id={message.id}
    >
      <div className={`${styles.bubble} ${tone} ${continuation ? styles.continuationBubble : ''} ${!groupEnd ? styles.groupContinues : ''}`}>
        {message.attachments && message.attachments.length > 0 && (
          <MessageMedia attachments={[...message.attachments].sort((previous, current) => previous.position - current.position)} conversationId={conversationId} />
        )}
        <div dir="auto" style={{ unicodeBidi: 'plaintext' }} className={styles.messageContent}>
          <MarkdownText content={message.content} />
        </div>
        <div className={styles.messageMetadata}>
          <span dir="auto" className={`${styles.senderLabel} ${isAi ? 'text-slate-500 dark:text-slate-400' : ''}`}>{senderLabel}</span>
          {deliveryLabel && <span role="status" className={message.deliveryStatus === 'FAILED' ? styles.deliveryFailed : undefined}>{deliveryLabel}</span>}
          {message.createdAt && (
            <time dir="auto" dateTime={message.createdAt} className={styles.messageTime}>
              {formatDate(message.createdAt, { hour: '2-digit', minute: '2-digit' })}
            </time>
          )}
        </div>
      </div>
    </div>
  );
});
