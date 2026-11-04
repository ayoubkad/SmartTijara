'use client';

import { useI18n } from '@/lib/i18n';

import React, { useEffect, useId, useState } from 'react';
import { createPortal } from 'react-dom';
import { getConversationAttachmentAccess, MessageAttachmentAccess, MessageAttachmentDTO } from '@/lib/api';
import { useDialogFocus } from '@/hooks/useDialogFocus';
import styles from './conversation-components.module.css';

function validAccess(access: MessageAttachmentAccess): boolean {
  try {
    const url = new URL(access.url);
    return url.protocol === 'https:' && ['res.cloudinary.com', 'api.cloudinary.com'].includes(url.hostname)
      && !url.username && !url.password && (url.port === '' || url.port === '443')
      && Number.isFinite(Date.parse(access.expiresAt)) && Date.parse(access.expiresAt) > Date.now();
  } catch {
    return false;
  }
}

export function MessageAttachment({ attachment, conversationId }: {
  attachment: MessageAttachmentDTO;
  conversationId?: string;
}) {
  const { t } = useI18n();
  const [access, setAccess] = useState<MessageAttachmentAccess | null>(null);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState(false);
  const [open, setOpen] = useState(false);
  const [attempt, setAttempt] = useState(0);
  const titleId = useId();
  useDialogFocus(titleId, open);

  useEffect(() => {
    setAccess(null);
    setError(false);
    setOpen(false);
    if (attachment.status !== 'READY' || !conversationId) {
      setLoading(false);
      return;
    }
    const controller = new AbortController();
    setLoading(true);
    void getConversationAttachmentAccess(conversationId, attachment.id, controller.signal).then(value => {
      if (controller.signal.aborted) return;
      if (!validAccess(value)) throw new Error('MEDIA_ACCESS_UNAVAILABLE');
      setAccess(value);
    }).catch(() => {
      if (!controller.signal.aborted) setError(true);
    }).finally(() => {
      if (!controller.signal.aborted) setLoading(false);
    });
    return () => controller.abort();
  }, [attachment.id, attachment.status, attachment.revision, conversationId, attempt]);

  useEffect(() => {
    if (!open) return;
    const previousOverflow = document.body.style.overflow;
    document.body.style.overflow = 'hidden';
    const closeOnEscape = (event: KeyboardEvent) => {
      if (event.key === 'Escape') setOpen(false);
    };
    window.addEventListener('keydown', closeOnEscape);
    return () => {
      document.body.style.overflow = previousOverflow;
      window.removeEventListener('keydown', closeOnEscape);
    };
  }, [open]);

  const imageFailed = () => {
    setAccess(null);
    setError(true);
    setOpen(false);
  };
  const openImage = () => {
    if (!access || Date.parse(access.expiresAt) <= Date.now()) {
      setAccess(null);
      setError(true);
      return;
    }
    setOpen(true);
  };
  const pending = attachment.status === 'PENDING' || attachment.status === 'PROCESSING' || loading;
  if (pending) return (
    <div className={styles.attachmentSkeleton} role="status" aria-label={t("customers.ui.chargement_de_limage")}>
      <span>{t("customers.ui.chargement_de_limage_label")}</span>
    </div>
  );
  if (attachment.status === 'UNSUPPORTED') return (
    <div className={styles.attachmentNotice} role="status">{t("customers.ui.piece_jointe_non_prise_en_charge")}</div>
  );
  if (attachment.status === 'EXPIRED') return (
    <div className={styles.attachmentNotice} role="status">{t("customers.ui.cette_image_nest_plus_conservee")}</div>
  );
  if (attachment.status === 'FAILED') return (
    <div className={styles.attachmentNotice} role="status">{t("customers.ui.limage_na_pas_pu_etre_recuperee")}</div>
  );
  if (error || !conversationId || !access) return (
    <div className={styles.attachmentNotice}>
      <span role="status">{t("customers.ui.apercu_indisponible_lacces_a_limage_a_peut_etre_expire")}</span>
      {conversationId && <button type="button" className={styles.attachmentRetry} onClick={() => setAttempt(current => current + 1)}>{t("customers.ui.recharger_limage")}</button>}
    </div>
  );

  return (
    <>
      <button type="button" className={styles.attachmentPreview} onClick={openImage} aria-label={t("customers.ui.ouvrir_limage_en_grand")}>
        <picture><img src={access.url} alt={t("customers.ui.image_jointe_a_la_conversation")} onError={imageFailed} referrerPolicy="no-referrer" loading="lazy" decoding="async" /></picture>
      </button>
      {open && createPortal(
        <div className={styles.attachmentLightbox} role="dialog" aria-modal="true" aria-labelledby={titleId}>
          <div className={styles.attachmentLightboxHeader}>
            <h2 id={titleId}>{t("customers.ui.image_de_la_conversation")}</h2>
            <button type="button" onClick={() => setOpen(false)} className={styles.attachmentClose} aria-label={t("customers.ui.fermer_limage")}>{t("customers.ui.fermer")}</button>
          </div>
          <picture><img src={access.url} alt={t("customers.ui.image_jointe_en_plein_ecran")} onError={imageFailed} referrerPolicy="no-referrer" /></picture>
        </div>, document.body
      )}
    </>
  );
}
