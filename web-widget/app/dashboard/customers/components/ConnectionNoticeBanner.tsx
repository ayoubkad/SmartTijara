'use client';

import Link from 'next/link';
import { AlertCircle } from 'lucide-react';
import type { ConversationChannel } from '@/lib/api';
import { useI18n } from '@/lib/i18n';
import { channelLabel } from '../utils/channelNavigation';
import styles from '../customers.module.css';

interface ConnectionNoticeBannerProps {
  ready: boolean;
  activeChannel: ConversationChannel;
  instagramStatus: string | undefined;
  instagramLoading: boolean;
  instagramError: boolean;
  canSendWhatsApp: boolean;
  whatsappLoading: boolean;
  whatsappError: boolean;
}

function isDisconnectedForChannel(props: ConnectionNoticeBannerProps): boolean {
  if (!props.ready) {
    return false;
  }
  if (props.activeChannel === 'INSTAGRAM') {
    return !props.instagramLoading && (props.instagramError || props.instagramStatus !== 'CONNECTED');
  }
  return !props.whatsappLoading && (!props.canSendWhatsApp || props.whatsappError);
}

export function ConnectionNoticeBanner(props: ConnectionNoticeBannerProps) {
  const { t } = useI18n();
  if (!isDisconnectedForChannel(props)) {
    return null;
  }
  const isInstagram = props.activeChannel === 'INSTAGRAM';
  const expired = isInstagram && props.instagramStatus === 'TOKEN_EXPIRED';
  const statusText = expired ? t('customers.ui.a_expire') : t('customers.ui.est_deconnecte');
  const href = isInstagram ? '/dashboard/settings#instagram-integration' : '/dashboard/settings#whatsapp-integration';

  return (
    <div className={styles.connectionNotice} role="status">
      <AlertCircle className="h-4 w-4 shrink-0" aria-hidden="true" />
      <span>
        {channelLabel(props.activeChannel)} {statusText}
        {t('customers.ui.lhistorique_reste_disponible')}
      </span>
      <Link href={href}>{t('customers.ui.reconnecter')}</Link>
    </div>
  );
}
