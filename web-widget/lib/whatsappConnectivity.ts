export type WhatsAppConnectivityState = 'CONNECTED' | 'AWAITING_SCAN' | 'DISCONNECTED';

export interface WhatsAppConnectivityFields {
  whatsappConnected: boolean;
  whatsappQrcode: string | null;
  connectivityState: WhatsAppConnectivityState;
  stateRevision: number;
  qrUpdatedAt: string | null;
  qrStale: boolean;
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
