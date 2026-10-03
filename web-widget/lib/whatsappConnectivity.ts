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

export function getConnectivityLabel(state: WhatsAppConnectivityState): string {
  switch (state) {
    case 'CONNECTED': return 'WhatsApp connecté';
    case 'DISCONNECTED_MANUAL': return 'WhatsApp déconnecté par vous';
    case 'AWAITING_SCAN': return 'Scannez le QR code pour reconnecter WhatsApp';
    case 'CONNECTING': return 'Connexion WhatsApp en cours';
    case 'ERROR': return 'Connexion WhatsApp indisponible';
    default: return 'Connexion WhatsApp perdue';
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
): string {
  if (fields.whatsappConnected) {
    return '';
  }
  if (options?.isFetching && fields.whatsappQrcode) {
    return 'Actualisation du QR code…';
  }
  if (fields.qrStale) {
    return 'Le QR code a expiré. Utilisez « Régénérer » ou attendez le prochain code.';
  }
  if (!fields.whatsappQrcode) {
    if (fields.connectivityState === 'DISCONNECTED') {
      return 'En attente du QR code depuis Evolution API…';
    }
    return 'Génération du QR code en cours…';
  }
  return 'Le code se renouvelle automatiquement toutes les quelques secondes.';
}
