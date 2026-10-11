import React, { memo } from 'react';
import {
  ArrowLeft,
  CheckCircle2,
  Loader2,
  PanelRight,
  UserCheck,
} from 'lucide-react';
import { ConversationSummary } from '@/lib/api';
import { conversationDisplayName, isInstagramConversation } from '../utils/conversationIdentity';
import { ConversationStatusBadge } from '@/components/ConversationStatusBadge';
import { PlatformLogo } from './PlatformLogo';
import { conversationChannel, channelLabel } from '../utils/channelNavigation';
import { CustomerAvatar } from './CustomerAvatar';
import { RelativeTime } from './RelativeTime';
import styles from './conversation-components.module.css';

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
  const primaryInMobileFooter = conversation.status !== 'HUMAN_TAKEN';
  const isInstagram = isInstagramConversation(conversation);

  return (
    <header className={styles.header}>
      <div className={styles.identity}>
        <button
          type="button"
          onClick={onBack}
          className={`${styles.iconButton} ${styles.back}`}
          aria-label="Retour à la liste des conversations"
        >
          <ArrowLeft className="h-5 w-5" aria-hidden="true" />
        </button>
        <CustomerAvatar
          name={conversation.customerName}
          phone={isInstagram ? null : conversation.customerPhone}
          size="md"
        />
        <div className={styles.identityText}>
          <h2
            className={styles.customerName}
            dir="auto"
            title={conversationDisplayName(conversation)}
          >
            {conversationDisplayName(conversation)}
          </h2>
          <p className={styles.activity}>
            <span className={styles.platformIdentity}><PlatformLogo channel={conversationChannel(conversation)} size={14} />{channelLabel(conversationChannel(conversation))}</span> · Dernière activité <RelativeTime value={conversation.lastActivity} />
          </p>
        </div>
        <button
          type="button"
          onClick={onShowContext}
          data-context-toggle
          className={`${styles.iconButton} ${styles.contextButton}`}
          aria-label="Afficher le contexte client"
          aria-haspopup="dialog"
        >
          <PanelRight className="h-5 w-5" aria-hidden="true" />
          <span className={styles.contextLabel}>Contexte client</span>
        </button>
      </div>
      <div className={`${styles.headerActions} ${conversation.status === 'RESOLVED' ? styles.resolvedActions : ''}`}>
        <ConversationStatusBadge status={conversation.status} className={styles.headerStatus} />
        {conversation.status !== 'RESOLVED' && (
          <button
            type="button"
            onClick={onResolve}
            disabled={isUpdating}
            className={styles.secondaryAction}
            aria-label="Résoudre"
            title="Résoudre la conversation"
          >
            <CheckCircle2 className="h-4 w-4" aria-hidden="true" />
            <span className={styles.resolveLabel}>Résoudre</span>
          </button>
        )}
        <button
          type="button"
          onClick={
            conversation.status === 'HUMAN_TAKEN' ? onRelease : onTakeover
          }
          disabled={isUpdating}
          className={`${styles.primaryAction} ${primaryInMobileFooter ? styles.desktopTakeover : ''}`}
        >
          {isUpdating ? (
            <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" />
          ) : (
            <UserCheck className="h-4 w-4" aria-hidden="true" />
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
