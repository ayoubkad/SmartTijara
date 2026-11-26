import { translate } from '@/lib/i18n';
export type WhatsAppConnectivityState = 'CONNECTED' | 'AWAITING_SCAN' | 'CONNECTING' | 'DISCONNECTED' | 'DISCONNECTED_MANUAL' | 'ERROR';

/** PostgreSQL seller profile is canonical; Redis supplies ephemeral QR artifacts. */
export function connectivityFromProvisioning(status: string | null): WhatsAppConnectivityState {
  switch (status) {
    case 'READY': return 'CONNECTED';
    case 'DISCONNECTED_MANUAL': return 'DISCONNECTED_MANUAL';
    case 'PENDING': case 'PENDING_ONBOARDING': case 'PROVISIONING': return 'CONNECTING';
    case 'AWAITING_SCAN': return 'AWAITING_SCAN';
    case 'FAILED': return 'ERROR';
    default: return 'DISCONNECTED';
  }
}

export interface WhatsAppConnectivityFields {
  whatsappConnected: boolean;
  whatsappQrcode: string | null;
  connectivityState: WhatsAppConnectivityState;
  stateRevision: number;
  qrUpdatedAt: string | null;
  qrStale: boolean;
  lastConnectedAt?: string | null;
}

export function getConnectivityLabel(state: WhatsAppConnectivityState, t: typeof translate = translate): string {
  switch (state) {
    case 'CONNECTED': return t('integrations.whatsapp.connected');
    case 'DISCONNECTED_MANUAL': return t('integrations.whatsapp.manual');
    case 'AWAITING_SCAN': return t('integrations.whatsapp.awaitScan');
    case 'CONNECTING': return t('integrations.whatsapp.connecting');
    case 'ERROR': return t('integrations.whatsapp.unavailable');
    default: return t('integrations.whatsapp.lost');
  }
}

export const WHATSAPP_RECONNECT_EVENT = 'smarttijara:whatsapp-reconnect';

export function requestWhatsAppReconnect(): void {
  window.dispatchEvent(new Event(WHATSAPP_RECONNECT_EVENT));
}

export const QR_DISPLAY_STALE_MS = 130_000;

export function toQrImageSrc(qrcode: string): string {
  return qrcode.startsWith('data:image/') ? qrcode : `data:image/png;base64,${qrcode}`;
}

/** Keep last QR visible during polling gaps (stale-while-revalidate). */
export function resolveDisplayQrcode(
  current: string | null,
  previous: string | null,
): string | null {
  return current ?? previous;
}

export function getQrStatusMessage(
  fields: Pick<
    WhatsAppConnectivityFields,
    'whatsappConnected' | 'whatsappQrcode' | 'qrStale' | 'connectivityState'
  >,
  options?: { isFetching?: boolean },
  t: typeof translate = translate,
): string {
  if (fields.whatsappConnected) {
    return '';
  }
  if (options?.isFetching && fields.whatsappQrcode) {
    return t('integrations.qr.refreshing');
  }
  if (fields.qrStale) {
    return t('integrations.qr.stale');
  }
  if (!fields.whatsappQrcode) {
    if (fields.connectivityState === 'DISCONNECTED') {
      return t('integrations.qr.providerWaiting');
    }
    return t('integrations.qr.generatingFull');
  }
  return t('integrations.qr.renews');
}
