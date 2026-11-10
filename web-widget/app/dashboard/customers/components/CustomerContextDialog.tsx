'use client';

import { useI18n } from '@/lib/i18n';

import { useEffect, useId, useRef } from 'react';
import { X } from 'lucide-react';
import { ConversationSummary } from '@/lib/api';
import { GlassSurface } from '@/components/ui/commerce';
import { CustomerAvatar } from './CustomerAvatar';
import { CustomerContextPanel } from './CustomerContextPanel';
import { maskPhone } from '@/lib/phone';
import { getContactPhone } from '@/lib/customerContact';
import styles from '../customers.module.css';

export function CustomerContextDialog({ conversation, onClose, onEditCustomer, onDeleteCustomer, isChannelAiPaused = false }: {
  conversation: ConversationSummary;
  onClose: () => void;
  onEditCustomer: () => void;
  onDeleteCustomer: () => void;
  isChannelAiPaused?: boolean;
}) {
  const { t } = useI18n();
  const dialogRef = useRef<HTMLDialogElement>(null);
  const titleId = useId();
  const whatsapp = conversation.channel === 'INSTAGRAM' ? null : getContactPhone(conversation.customerPhone);

  useEffect(() => {
    const dialog = dialogRef.current;
    const opener = document.activeElement as HTMLElement | null;
    dialog?.showModal();
    return () => {
      dialog?.close();
      if (opener?.isConnected) opener.focus();
    };
  }, []);

  return (
    <dialog ref={dialogRef} aria-labelledby={titleId} className={styles.contextDialog}
      onKeyDown={(event) => {
        if (event.key !== 'Tab') return;
        const controls = Array.from(event.currentTarget.querySelectorAll<HTMLElement>(
          'button:not(:disabled), input:not(:disabled), textarea:not(:disabled), select:not(:disabled), a[href], summary, [tabindex="0"]',
        )).filter(element => element.tabIndex >= 0 && element.getClientRects().length > 0);
        const first = controls[0];
        const last = controls[controls.length - 1];
        if (event.shiftKey && document.activeElement === first) {
          event.preventDefault();
          last?.focus();
        } else if (!event.shiftKey && document.activeElement === last) {
          event.preventDefault();
          first?.focus();
        }
      }}
      onCancel={(event) => { event.preventDefault(); onClose(); }}>
      <GlassSurface variant="dialog" className="flex h-[min(720px,calc(100dvh-32px))] flex-col overflow-hidden">
        <div className="flex shrink-0 items-center justify-between gap-3 border-b border-border px-4 py-4 sm:px-5">
          <div className="flex min-w-0 items-center gap-3">
            <CustomerAvatar
              name={conversation.customerName}
              phone={whatsapp?.canonical ?? ''}
              avatarUrl={conversation.customerAvatarUrl}
              size="md"
            />
            <div className="min-w-0">
              <h2 id={titleId} className="text-base font-semibold text-foreground text-start rtl:text-right ltr:text-left">{t("customers.ui.contexte_client")}</h2>
              <p className="break-words text-sm text-muted-foreground text-start rtl:text-right ltr:text-left">
                {conversation.customerName ? (
                  <>
                    <bdi>{conversation.customerName}</bdi>
                    {conversation.channel === 'INSTAGRAM' && conversation.instagramUsername && (
                      <>
                        <span> · </span>
                        <span dir="ltr" className="inline-block">@{conversation.instagramUsername}</span>
                      </>
                    )}
                  </>
                ) : conversation.channel === 'INSTAGRAM' ? (
                  conversation.instagramUsername ? (
                    <span dir="ltr" className="inline-block">@{conversation.instagramUsername}</span>
                  ) : (
                    t("customers.ui.client_instagram")
                  )
                ) : whatsapp ? (
                  <span dir="ltr" className="inline-block">{maskPhone(whatsapp.canonical)}</span>
                ) : (
                  t("customers.ui.client")
                )}
              </p>
            </div>
          </div>
          <button type="button" autoFocus onClick={onClose} aria-label={t("customers.ui.retour_a_la_conversation")}
            className="flex h-11 w-11 shrink-0 items-center justify-center rounded-xl text-muted-foreground hover:bg-muted">
            <X className="h-5 w-5" />
          </button>
        </div>
        <CustomerContextPanel conversation={conversation} isChannelAiPaused={isChannelAiPaused} onEditCustomer={onEditCustomer} onDeleteCustomer={onDeleteCustomer} />
      </GlassSurface>
    </dialog>
  );
}
