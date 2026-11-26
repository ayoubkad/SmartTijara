'use client';

import { useI18n } from '@/lib/i18n';
import React, { memo } from 'react';
import {
  ArrowLeft,
  CheckCircle2,
  ExternalLink,
  Loader2,
  PanelRight,
  Trash2,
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
  onDeleteConversation,
  isUpdating = false,
  isChannelAiPaused = false,
}: {
  conversation: ConversationSummary;
  onTakeover: () => void;
  onRelease: () => void;
  onResolve: () => void;
  onBack: () => void;
  onShowContext: () => void;
  onDeleteConversation?: () => void;
  isUpdating?: boolean;
  isChannelAiPaused?: boolean;
}) {
  const { t } = useI18n();
  const primaryInMobileFooter = conversation.status !== 'HUMAN_TAKEN';
  const isInstagram = isInstagramConversation(conversation);
  const primaryLabel = conversation.status === 'HUMAN_TAKEN'
    ? t("customers.ui.rendre_a_lia")
    : conversation.status === 'RESOLVED'
      ? t("customers.ui.rouvrir_la_conversation")
      : t("customers.ui.prendre_en_charge");

  return (
    <header className={styles.header}>
      <div className={styles.identity}>
        <button
          type="button"
          onClick={onBack}
          className={`${styles.iconButton} ${styles.back}`}
          aria-label={t("customers.ui.retour_a_la_liste_des_conversations")}
        >
          <ArrowLeft className="h-5 w-5 rtl:rotate-180" aria-hidden="true" />
        </button>
        <CustomerAvatar
          name={conversation.customerName}
          phone={isInstagram ? null : conversation.customerPhone}
          avatarUrl={conversation.customerAvatarUrl}
          size="md"
        />
        <div className={styles.identityText}>
          <h2
            className={`${styles.customerName} text-start rtl:text-right ltr:text-left`}
            title={conversationDisplayName(conversation, t)}
          >
            {isInstagram && !conversation.customerName?.trim() && conversation.instagramUsername ? (
              <span dir="ltr" className="inline-block">@{conversation.instagramUsername}</span>
            ) : (
              <bdi>{conversationDisplayName(conversation, t)}</bdi>
            )}
          </h2>
          <p className={`${styles.activity} text-start rtl:text-right ltr:text-left`}>
            <span className={styles.platformIdentity}>
              <PlatformLogo channel={conversationChannel(conversation)} size={14} />
              {channelLabel(conversationChannel(conversation))}
              {isInstagram && conversation.instagramUsername && (
                <>
                  <span> · </span>
                  <span dir="ltr" className="inline-block">@{conversation.instagramUsername}</span>
                </>
              )}
            </span>
            <span aria-hidden="true"> · </span>
            <span className="sr-only">{t("customers.ui.derniere_activite_label")} </span>
            <RelativeTime value={conversation.lastActivity} />
          </p>
        </div>
      </div>
      <div className={`${styles.headerActions} ${conversation.status === 'RESOLVED' ? styles.resolvedActions : ''}`}>
        <ConversationStatusBadge status={conversation.status} presentation="dot" isChannelAiPaused={isChannelAiPaused} className={styles.headerStatus} />
        {isInstagram && (
          <a
            href={conversation.instagramUsername ? `https://ig.me/m/${encodeURIComponent(conversation.instagramUsername)}` : 'https://www.instagram.com/'}
            target="_blank"
            rel="noopener noreferrer"
            className={`${styles.iconButton}`}
            aria-label={t("customers.ui.ouvrir_sur_instagram")}
            title={t("customers.ui.ouvrir_sur_instagram")}
          >
            <ExternalLink className="h-5 w-5" aria-hidden="true" />
          </a>
        )}
        <button
          type="button"
          onClick={onShowContext}
          data-context-toggle
          className={`${styles.iconButton} ${styles.contextButton}`}
          aria-label={t("customers.ui.afficher_le_contexte_client")}
          title={t("customers.ui.contexte_client")}
          aria-haspopup="dialog"
        >
          <PanelRight className="h-5 w-5 rtl:rotate-180" aria-hidden="true" />
        </button>
        {onDeleteConversation && (
          <button
            type="button"
            onClick={onDeleteConversation}
            className={`${styles.iconButton} text-red-500 hover:text-red-600 hover:bg-red-500/10`}
            aria-label={t("customers.ui.supprimer_la_conversation")}
            title={t("customers.ui.supprimer_la_conversation")}
          >
            <Trash2 className="h-5 w-5" aria-hidden="true" />
          </button>
        )}
        {conversation.status !== 'RESOLVED' && (
          <button
            type="button"
            onClick={onResolve}
            disabled={isUpdating}
            className={styles.secondaryAction}
            aria-label={t("customers.ui.resoudre")}
            title={t("customers.ui.resoudre_la_conversation")}
          >
            <CheckCircle2 className="h-4 w-4" aria-hidden="true" />
            <span className={styles.resolveLabel}>{t("customers.ui.resoudre")}</span>
          </button>
        )}
        <button
          type="button"
          onClick={
            conversation.status === 'HUMAN_TAKEN' ? onRelease : onTakeover
          }
          disabled={isUpdating}
          className={`${styles.primaryAction} ${primaryInMobileFooter ? styles.desktopTakeover : ''} ${conversation.status !== 'HUMAN_TAKEN' ? styles.hiddenWhenAiHandling : ''}`}
          aria-label={primaryLabel}
          title={primaryLabel}
        >
          {isUpdating ? (
            <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" />
          ) : (
            <UserCheck className="h-4 w-4" aria-hidden="true" />
          )}
          <span className={styles.primaryLabel}>{primaryLabel}</span>
        </button>
      </div>
    </header>
  );
});
