'use client';

import type React from 'react';
import Link from 'next/link';
import { Bot, CheckCircle2, Loader2, PauseCircle, Send, UserCheck } from 'lucide-react';
import type { ConversationSummary } from '@/lib/api';
import { Button } from '@/components/ui/commerce';
import { useI18n } from '@/lib/i18n';
import { requestWhatsAppReconnect } from '@/lib/whatsappConnectivity';
import styles from '../customers.module.css';

interface MessageComposerProps {
  selectedConversation: ConversationSummary;
  isInstagram: boolean;
  isChannelAiPaused: boolean;
  canSend: boolean;
  isSending: boolean;
  isConversationActionPending: boolean;
  draft: string;
  composerInputRef: React.RefObject<HTMLTextAreaElement>;
  instagramLoading: boolean;
  instagramError: boolean;
  instagramStatus: string | undefined;
  whatsappLoading: boolean;
  whatsappError: boolean;
  setDraft: (value: string) => void;
  onDraftKeyDown: (event: React.KeyboardEvent<HTMLTextAreaElement>) => void;
  onSend: (event: React.FormEvent) => void;
  onTakeover: () => void;
  ComposerSurface: React.ComponentType<{ children: React.ReactNode }>;
}

function InstagramChannelWarning(props: { loading: boolean; error: boolean; status: string | undefined }) {
  const { t } = useI18n();
  const message = props.loading
    ? t('customers.ui.verification_dinstagram')
    : props.error
      ? t('customers.ui.connexion_instagram_indisponible_votre_brouillon_est_conserve')
      : props.status === 'CONNECTED'
        ? t('customers.ui.cette_conversation_appartient_a_une_autre_connexion_instagram')
        : t('customers.ui.reconnectez_instagram_pour_envoyer_de_nouveaux_messages');

  return (
    <>
      <span>{message}</span>
      <Link href="/dashboard/settings#instagram-integration" className="ui-button ui-button--ghost min-h-11 shrink-0">
        {t('customers.ui.parametres_instagram')}
      </Link>
    </>
  );
}

function WhatsAppChannelWarning(props: { loading: boolean; error: boolean }) {
  const { t } = useI18n();
  const message = props.loading
    ? t('customers.ui.verification_de_whatsapp')
    : props.error
      ? t('customers.ui.connexion_indisponible_votre_brouillon_est_conserve')
      : t('customers.ui.reconnectez_whatsapp_pour_envoyer_de_nouveaux_messages');

  return (
    <>
      <span>{message}</span>
      <Button type="button" variant="ghost" className="min-h-11 shrink-0" onClick={requestWhatsAppReconnect}>
        {t('customers.ui.reconnecter')}
      </Button>
    </>
  );
}

function ActiveComposerForm(props: MessageComposerProps) {
  const { t } = useI18n();
  const { ComposerSurface } = props;
  return (
    <form onSubmit={props.onSend} className={styles.composer}>
      <ComposerSurface>
        <textarea
          ref={props.composerInputRef}
          dir="auto"
          value={props.draft}
          onChange={(event) => props.setDraft(event.target.value)}
          onKeyDown={props.onDraftKeyDown}
          rows={1}
          aria-label={t('customers.ui.votre_message')}
          disabled={!props.canSend}
          aria-describedby={!props.canSend ? 'channel-composer-status' : undefined}
          className={styles.composerInput}
          placeholder={t('customers.ui.ecrire_un_message')}
        />
        <button
          type="submit"
          disabled={props.isSending || !props.draft.trim() || !props.canSend}
          className={styles.sendButton}
          aria-label={t('customers.ui.envoyer_le_message')}
        >
          {props.isSending ? <Loader2 className="h-5 w-5 animate-spin" /> : <Send className="h-5 w-5" />}
        </button>
      </ComposerSurface>
      {!props.canSend && (
        <div id="channel-composer-status" className="flex flex-wrap items-center justify-between gap-2 px-1 text-xs text-muted-foreground" role="status">
          {props.isInstagram ? (
            <InstagramChannelWarning loading={props.instagramLoading} error={props.instagramError} status={props.instagramStatus} />
          ) : (
            <WhatsAppChannelWarning loading={props.whatsappLoading} error={props.whatsappError} />
          )}
        </div>
      )}
    </form>
  );
}

function ResolvedConversationBar(props: { pending: boolean; onTakeover: () => void }) {
  const { t } = useI18n();
  return (
    <div className={`${styles.bottomBar} bg-slate-50/90 dark:bg-white/[0.03] border border-slate-200/80 dark:border-white/10`}>
      <div className={`${styles.desktopAiHint} text-success`}>
        <CheckCircle2 className="h-4 w-4 shrink-0" aria-hidden="true" />
        {t('customers.ui.conversation_resolue')}
      </div>
      <Button variant="primary" type="button" onClick={props.onTakeover} disabled={props.pending} className={styles.mobileTakeover}>
        {props.pending ? <Loader2 className="h-4 w-4 animate-spin" /> : <UserCheck className="h-4 w-4" />}
        {t('customers.ui.rouvrir_la_conversation')}
      </Button>
    </div>
  );
}

function PausedAiConversationBar(props: { isInstagram: boolean; pending: boolean; onTakeover: () => void }) {
  const { t } = useI18n();
  const settingsHref = props.isInstagram ? '/dashboard/settings#instagram-integration' : '/dashboard/settings#whatsapp-integration';
  return (
    <div className={`${styles.bottomBar} ${styles.bottomBarPaused}`} role="status">
      <div className={styles.desktopAiHint}>
        <PauseCircle className="h-4 w-4 shrink-0 text-amber-700" aria-hidden="true" />
        <span>{t('customers.ui.ai_paused_banner')}</span>
      </div>
      <div className={styles.bottomBarActions}>
        <Button variant="secondary" type="button" onClick={props.onTakeover} disabled={props.pending} className={styles.mobileTakeover}>
          {props.pending ? <Loader2 className="h-4 w-4 animate-spin" /> : <UserCheck className="h-4 w-4" />}
          {t('customers.ui.prendre_en_charge')}
        </Button>
        <Link href={settingsHref} className={`ui-button ui-button--primary ${styles.mobileTakeover}`}>
          {t('customers.ui.reactiver_lia')}
        </Link>
      </div>
    </div>
  );
}

function ActiveAiConversationBar(props: { needsManualTakeover: boolean; pending: boolean; onTakeover: () => void }) {
  const { t } = useI18n();
  return (
    <div className={`${styles.bottomBar} bg-slate-50/90 dark:bg-white/[0.03] border border-slate-200/80 dark:border-white/10`}>
      <div className={styles.desktopAiHint}>
        {props.needsManualTakeover ? (
          <>
            <UserCheck className="h-4 w-4 shrink-0" aria-hidden="true" />
            {t('customers.ui.prenez_en_charge_cette_conversation_pour_repondre')}
          </>
        ) : (
          <>
            <Bot className="h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
            {t('customers.ui.lia_gere_actuellement_cette_conversation')}
          </>
        )}
      </div>
      <Button variant="primary" type="button" onClick={props.onTakeover} disabled={props.pending} className={styles.mobileTakeover}>
        {props.pending ? <Loader2 className="h-4 w-4 animate-spin" /> : <UserCheck className="h-4 w-4" />}
        {t('customers.ui.prendre_en_charge')}
      </Button>
    </div>
  );
}

export function MessageComposer(props: MessageComposerProps) {
  const { selectedConversation } = props;
  if (selectedConversation.status === 'HUMAN_TAKEN') {
    return <ActiveComposerForm {...props} />;
  }
  if (selectedConversation.status === 'RESOLVED') {
    return <ResolvedConversationBar pending={props.isConversationActionPending} onTakeover={props.onTakeover} />;
  }
  const showPausedBanner = props.isChannelAiPaused && !(props.isInstagram && selectedConversation.status !== 'AI_HANDLING');
  if (showPausedBanner) {
    return (
      <PausedAiConversationBar
        isInstagram={props.isInstagram}
        pending={props.isConversationActionPending}
        onTakeover={props.onTakeover}
      />
    );
  }
  return (
    <ActiveAiConversationBar
      needsManualTakeover={props.isInstagram && selectedConversation.status !== 'AI_HANDLING'}
      pending={props.isConversationActionPending}
      onTakeover={props.onTakeover}
    />
  );
}
