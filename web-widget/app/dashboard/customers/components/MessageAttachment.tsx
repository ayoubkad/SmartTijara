'use client';

import { useI18n } from '@/lib/i18n';
import React, { useCallback, useEffect, useId, useState } from 'react';
import { createPortal } from 'react-dom';
import { getConversationAttachmentAccess, MessageAttachmentAccess, MessageAttachmentDTO } from '@/lib/api';
import { toCloudinaryImageUrl, toCloudinaryVideoPosterUrl } from '@/lib/cloudinaryUrl';
import { useDialogFocus } from '@/hooks/useDialogFocus';
import styles from './conversation-components.module.css';

function hasNoUrlCredentialsAndStandardPort(url: URL): boolean {
  if (url.username || url.password) return false;
  return url.port === '' || url.port === '443';
}

function isAllowedCloudinaryHost(hostname: string, allowApiDownload: boolean): boolean {
  if (hostname === 'res.cloudinary.com') return true;
  return allowApiDownload && hostname === 'api.cloudinary.com';
}

function safeCloudinaryUrl(rawUrl: string, allowApiDownload: boolean): boolean {
  try {
    const url = new URL(rawUrl);
    if (url.protocol !== 'https:') return false;
    if (!isAllowedCloudinaryHost(url.hostname, allowApiDownload)) return false;
    return hasNoUrlCredentialsAndStandardPort(url);
  } catch {
    return false;
  }
}

function isFutureTimestamp(isoDate: string): boolean {
  const parsed = Date.parse(isoDate);
  return Number.isFinite(parsed) && parsed > Date.now();
}

function validAccess(access: MessageAttachmentAccess): boolean {
  if (!safeCloudinaryUrl(access.url, true)) return false;
  return isFutureTimestamp(access.expiresAt);
}

function hasReadyCatalogFields(attachment: MessageAttachmentDTO): attachment is MessageAttachmentDTO & { deliveryUrl: string } {
  if (attachment.status !== 'READY') return false;
  return Boolean(attachment.productId && attachment.deliveryUrl);
}

function directCatalogUrl(attachment: MessageAttachmentDTO): string | null {
  if (!hasReadyCatalogFields(attachment)) return null;
  return safeCloudinaryUrl(attachment.deliveryUrl, false) ? attachment.deliveryUrl : null;
}

const TERMINAL_STATUS_KEYS: Record<string, string> = {
  UNSUPPORTED: 'customers.ui.piece_jointe_non_prise_en_charge',
  EXPIRED: 'customers.ui.cette_image_nest_plus_conservee',
  FAILED: 'customers.ui.limage_na_pas_pu_etre_recuperee',
};

function isPendingAttachmentStatus(status: MessageAttachmentDTO['status'], loading: boolean): boolean {
  if (loading) return true;
  return status === 'PENDING' || status === 'PROCESSING';
}

function useLightboxEscapeAndScrollLock(open: boolean, onClose: () => void) {
  useEffect(() => {
    if (!open) return;
    const previousOverflow = document.body.style.overflow;
    document.body.style.overflow = 'hidden';
    const closeOnEscape = (event: KeyboardEvent) => {
      if (event.key === 'Escape') onClose();
    };
    window.addEventListener('keydown', closeOnEscape);
    return () => {
      document.body.style.overflow = previousOverflow;
      window.removeEventListener('keydown', closeOnEscape);
    };
  }, [open, onClose]);
}

function shouldSkipPrivateAccessFetch(
  status: MessageAttachmentDTO['status'],
  conversationId: string | undefined,
  directUrl: string | null,
): boolean {
  if (status !== 'READY') return true;
  return !conversationId || Boolean(directUrl);
}

function loadPrivateAttachmentAccess(opts: {
  conversationId: string;
  attachmentId: string;
  signal: AbortSignal;
  onSuccess: (access: MessageAttachmentAccess) => void;
  onError: () => void;
  onSettled: () => void;
}) {
  const { conversationId, attachmentId, signal, onSuccess, onError, onSettled } = opts;
  void getConversationAttachmentAccess(conversationId, attachmentId, signal)
    .then((value) => {
      if (signal.aborted) return;
      if (!validAccess(value)) throw new Error('MEDIA_ACCESS_UNAVAILABLE');
      onSuccess(value);
    })
    .catch(() => {
      if (!signal.aborted) onError();
    })
    .finally(() => {
      if (!signal.aborted) onSettled();
    });
}

function isPreviewAccessValid(directUrl: string | null, access: MessageAttachmentAccess | null): boolean {
  if (directUrl) return true;
  if (!access) return false;
  return isFutureTimestamp(access.expiresAt);
}

function resolveActiveAttachmentUrl(directUrl: string | null, access: MessageAttachmentAccess | null): string | null {
  if (directUrl) return directUrl;
  return access ? access.url : null;
}

function isAttachmentUnavailable(
  state: { error: boolean; activeUrl: string | null },
  conversationId?: string,
): boolean {
  if (state.error || !conversationId) return true;
  return !state.activeUrl;
}

function useAttachmentResolution(attachment: MessageAttachmentDTO, conversationId?: string) {
  const [access, setAccess] = useState<MessageAttachmentAccess | null>(null);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState(false);
  const [open, setOpen] = useState(false);
  const [attempt, setAttempt] = useState(0);
  const directUrl = attempt === 0 ? directCatalogUrl(attachment) : null;

  useEffect(() => {
    setAccess(null);
    setError(false);
    setOpen(false);
    if (shouldSkipPrivateAccessFetch(attachment.status, conversationId, directUrl)) {
      setLoading(false);
      return;
    }
    const controller = new AbortController();
    setLoading(true);
    loadPrivateAttachmentAccess({
      conversationId: conversationId!,
      attachmentId: attachment.id,
      signal: controller.signal,
      onSuccess: setAccess,
      onError: () => setError(true),
      onSettled: () => setLoading(false),
    });
    return () => controller.abort();
  }, [attachment.id, attachment.status, attachment.revision, conversationId, attempt, directUrl]);

  const markFailed = useCallback(() => {
    setAccess(null);
    setError(true);
    setOpen(false);
  }, []);

  const openPreview = useCallback(() => {
    if (!isPreviewAccessValid(directUrl, access)) {
      setAccess(null);
      setError(true);
      return;
    }
    setOpen(true);
  }, [access, directUrl]);

  const closePreview = useCallback(() => setOpen(false), []);
  const retry = useCallback(() => setAttempt((current) => current + 1), []);

  return {
    activeUrl: resolveActiveAttachmentUrl(directUrl, access),
    directUrl,
    loading,
    error,
    open,
    markFailed,
    openPreview,
    closePreview,
    retry,
  };
}

function VideoAttachmentPlayer({
  attachment,
  activeUrl,
  directUrl,
}: {
  attachment: MessageAttachmentDTO;
  activeUrl: string;
  directUrl: string | null;
}) {
  const { t } = useI18n();
  const hasPublicThumb = Boolean(attachment.thumbnailUrl?.startsWith('https://res.cloudinary.com/'));
  const rawPoster = hasPublicThumb ? attachment.thumbnailUrl : directUrl;
  const poster = rawPoster ? toCloudinaryVideoPosterUrl(rawPoster, 640) : undefined;
  return (
    <video
      controls
      playsInline
      preload="metadata"
      poster={poster}
      src={activeUrl}
      className={styles.attachmentVideo}
      aria-label={t('customers.media.video')}
    />
  );
}

function AttachmentLightbox({
  titleId,
  imageUrl,
  onClose,
  onImageError,
}: {
  titleId: string;
  imageUrl: string;
  onClose: () => void;
  onImageError: () => void;
}) {
  const { t } = useI18n();
  return createPortal(
    <div className={styles.attachmentLightbox} role="dialog" aria-modal="true" aria-labelledby={titleId}>
      <div className={styles.attachmentLightboxHeader}>
        <h2 id={titleId}>{t('customers.ui.image_de_la_conversation')}</h2>
        <button type="button" onClick={onClose} className={styles.attachmentClose} aria-label={t('customers.ui.fermer_limage')}>
          {t('customers.ui.fermer')}
        </button>
      </div>
      <picture>
        <img src={imageUrl} alt={t('customers.ui.image_jointe_en_plein_ecran')} onError={onImageError} referrerPolicy="no-referrer" />
      </picture>
    </div>,
    document.body,
  );
}

function ImageAttachmentBubble({
  activeUrl,
  open,
  titleId,
  onOpen,
  onClose,
  onImageError,
}: {
  activeUrl: string;
  open: boolean;
  titleId: string;
  onOpen: () => void;
  onClose: () => void;
  onImageError: () => void;
}) {
  const { t } = useI18n();
  const bubbleImageUrl = toCloudinaryImageUrl(activeUrl, { width: 560 });
  const lightboxImageUrl = toCloudinaryImageUrl(activeUrl, { width: 1440 });

  return (
    <>
      <button type="button" className={styles.attachmentPreview} onClick={onOpen} aria-label={t('customers.ui.ouvrir_limage_en_grand')}>
        <picture>
          <img
            src={bubbleImageUrl}
            alt={t('customers.ui.image_jointe_a_la_conversation')}
            onError={onImageError}
            referrerPolicy="no-referrer"
            loading="lazy"
            decoding="async"
          />
        </picture>
      </button>
      {open && (
        <AttachmentLightbox
          titleId={titleId}
          imageUrl={lightboxImageUrl}
          onClose={onClose}
          onImageError={onImageError}
        />
      )}
    </>
  );
}

function UnavailableAttachmentNotice({ conversationId, onRetry }: { conversationId?: string; onRetry: () => void }) {
  const { t } = useI18n();
  return (
    <div className={styles.attachmentNotice}>
      <span role="status">{t('customers.ui.apercu_indisponible_lacces_a_limage_a_peut_etre_expire')}</span>
      {conversationId && (
        <button type="button" className={styles.attachmentRetry} onClick={onRetry}>
          {t('customers.ui.recharger_limage')}
        </button>
      )}
    </div>
  );
}

export function MessageAttachment({ attachment, conversationId }: {
  attachment: MessageAttachmentDTO;
  conversationId?: string;
}) {
  const { t } = useI18n();
  const titleId = useId();
  const state = useAttachmentResolution(attachment, conversationId);
  useDialogFocus(titleId, state.open);
  useLightboxEscapeAndScrollLock(state.open, state.closePreview);

  if (isPendingAttachmentStatus(attachment.status, state.loading)) {
    return (
      <div className={styles.attachmentSkeleton} role="status" aria-label={t('customers.ui.chargement_de_limage')}>
        <span>{t('customers.ui.chargement_de_limage_label')}</span>
      </div>
    );
  }
  const terminalKey = TERMINAL_STATUS_KEYS[attachment.status];
  if (terminalKey) {
    return <div className={styles.attachmentNotice} role="status">{t(terminalKey)}</div>;
  }
  if (isAttachmentUnavailable(state, conversationId)) {
    return <UnavailableAttachmentNotice conversationId={conversationId} onRetry={state.retry} />;
  }
  const activeUrl = state.activeUrl!;
  if (attachment.mediaType === 'video') {
    return <VideoAttachmentPlayer attachment={attachment} activeUrl={activeUrl} directUrl={state.directUrl} />;
  }
  return (
    <ImageAttachmentBubble
      activeUrl={activeUrl}
      open={state.open}
      titleId={titleId}
      onOpen={state.openPreview}
      onClose={state.closePreview}
      onImageError={state.markFailed}
    />
  );
}
