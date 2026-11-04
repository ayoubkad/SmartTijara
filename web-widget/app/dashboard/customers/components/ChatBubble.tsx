import React, { memo } from 'react';
import { ChatMessage } from '@/lib/api';
import { formatTime } from '../utils/formatTime';
import { isRtlText } from '../utils/isRtlText';
import { MarkdownText } from './MarkdownText';
import { MessageAttachment } from './MessageAttachment';
import styles from './conversation-components.module.css';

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
  const isCustomer = message.role === 'CUSTOMER';
  const isHuman = message.role === 'HUMAN' || message.senderType === 'MERCHANT';
  const isRtl = isRtlText(message.content);
  const senderLabel = isCustomer ? 'Client' : isHuman ? 'Vous' : 'Agent IA';
  const tone = isCustomer ? styles.customerBubble : isHuman ? styles.humanBubble : styles.aiBubble;
  const isAi = !isCustomer && !isHuman;
  const compact = !message.attachments?.length && !message.content.includes('\n') && message.content.length <= 80;
  const deliveryLabel = isCustomer ? null : message.deliveryStatus === 'SENDING' ? 'Envoi en cours…'
    : message.deliveryStatus === 'SENT' ? 'Envoyé'
    : message.deliveryStatus === 'FAILED' ? 'Échec de l’envoi'
    : null;

  return (
    <div
      className={`${styles.message} ${isCustomer ? styles.incoming : styles.outgoing} ${continuation ? styles.continuation : ''}`}
      aria-label={`Message de ${senderLabel}`}
      data-continuation={continuation}
      data-group-end={groupEnd}
    >
      <div className={`${styles.bubble} ${tone} ${compact && !deliveryLabel ? styles.compactBubble : ''} ${continuation ? styles.continuationBubble : ''} ${!groupEnd ? styles.groupContinues : ''}`}>
        <span className={styles.senderLabel}>{senderLabel}</span>
        {message.attachments && message.attachments.length > 0 && (
          <div className={styles.messageAttachments}>
            {[...message.attachments].sort((previous, current) => previous.position - current.position).map(attachment => (
              <MessageAttachment key={`${conversationId ?? ''}:${attachment.id}`} attachment={attachment} conversationId={conversationId} />
            ))}
          </div>
        )}
        <div dir="auto" className={`${styles.messageContent} ${isRtl ? styles.rtl : ''}`}>
          <MarkdownText content={message.content} isRtl={isRtl} />
        </div>
        <div className={styles.messageMetadata} dir="ltr">
          {isAi && <span className={styles.aiLabel} aria-hidden="true">IA</span>}
          {deliveryLabel && <span role="status" className={message.deliveryStatus === 'FAILED' ? styles.deliveryFailed : undefined}>{deliveryLabel}</span>}
          {message.createdAt && (
            <time dateTime={message.createdAt} className={styles.messageTime}>
              {formatTime(message.createdAt)}
            </time>
          )}
        </div>
        {groupEnd && (
          <svg className={styles.bubbleTail} viewBox="0 0 14 14" aria-hidden="true" focusable="false">
            <path d="M0 0C0 6 4 11 12 14H0Z" className={styles.tailFill} />
            <path d="M.5 0C.5 6 4.5 11 12.5 13.5H0" className={styles.tailEdge} />
          </svg>
        )}
      </div>
    </div>
  );
});
