import type { ConversationSummary } from './api';

export interface InstagramIntegration {
  enabled: boolean;
  status: 'CONNECTED' | 'TOKEN_EXPIRED' | 'PERMISSION_REVOKED' | 'DISCONNECTED' | 'ERROR';
  integrationId: string | null;
  accountId: string | null;
  username: string | null;
  accountType: string | null;
  tokenExpiresAt: string | null;
  scopes: string[];
  apiVersion: string | null;
  storiesEnabled?: boolean;
}

export interface InstagramMedia {
  id: string;
  mediaType: string;
  mediaUrl: string | null;
  thumbnailUrl: string | null;
  permalink: string | null;
  timestamp: string | null;
  children: InstagramMedia[];
  source: 'FEED' | 'STORY';
  childrenPartial: boolean;
}

export interface InstagramMediaPage { items: InstagramMedia[]; nextCursor: string | null }
export interface InstagramImportResult {
  status: 'COMPLETE' | 'PARTIAL';
  imported: number;
  pages: number;
  nextCursor: string | null;
  reason: string | null;
}

export function instagramMediaLabel(media: InstagramMedia): string {
  const type = media.mediaType === 'IMAGE' ? 'Photo' : media.mediaType === 'VIDEO' ? 'Vidéo'
    : media.mediaType === 'CAROUSEL_ALBUM' ? 'Carrousel' : 'Publication';
  return media.source === 'STORY' ? `Story · ${type}` : type;
}

export function instagramPermalink(value: string | null): string | null {
  if (!value) return null;
  try {
    const url = new URL(value);
    return url.protocol === 'https:' && ['www.instagram.com', 'instagram.com'].includes(url.hostname)
      && !url.username && !url.password ? url.href : null;
  } catch { return null; }
}

const OUTCOME_MESSAGES: Record<string, string> = {
  denied: 'La connexion a été annulée. Vous pouvez réessayer quand vous le souhaitez.',
  invalid_state: 'Cette demande de connexion a expiré. Relancez la connexion Instagram.',
  missing_permission: 'Les autorisations nécessaires n’ont pas été accordées. Relancez la connexion et acceptez les permissions demandées.',
  ineligible_account: 'Ce compte Instagram n’est pas éligible. Utilisez un compte professionnel Business ou Creator.',
  account_in_use: 'Ce compte Instagram est déjà associé à une autre boutique SmartTijara.',
  account_mismatch: 'Choisissez le compte Instagram déjà associé à cette boutique.',
  provider_error: 'Impossible de connecter Instagram pour le moment. Veuillez réessayer.',
};

export function instagramOutcomeMessage(outcome: string | null): string | null {
  return outcome ? OUTCOME_MESSAGES[outcome] ?? null : null;
}

export function instagramStatusLabel(integration: InstagramIntegration): string {
  if (!integration.enabled) return 'Connexion indisponible pour le moment';
  switch (integration.status) {
    case 'CONNECTED': return 'Connecté';
    case 'TOKEN_EXPIRED': return 'Connexion expirée — reconnectez Instagram';
    case 'PERMISSION_REVOKED': return 'Autorisation retirée — reconnectez Instagram';
    case 'ERROR': return 'Connexion interrompue — reconnectez Instagram';
    default: return 'Non connecté';
  }
}

export function isInstagramAuthorizationUrl(value: string): boolean {
  try {
    const url = new URL(value);
    return url.protocol === 'https:' && url.hostname === 'www.instagram.com'
      && url.pathname === '/oauth/authorize' && !url.username && !url.password;
  } catch { return false; }
}

export function canReplyOnInstagram(conversation: ConversationSummary | null, integration: InstagramIntegration | undefined): boolean {
  return conversation?.channel === 'INSTAGRAM' && !!integration?.enabled && integration.status === 'CONNECTED'
    && !!conversation.integrationId && conversation.integrationId === integration.integrationId;
}

export function instagramSendErrorMessage(error: unknown): string | null {
  const response = (error as { response?: { data?: { code?: string; detail?: string } } } | null)?.response?.data;
  const code = response?.code ?? response?.detail;
  if (code === 'INSTAGRAM_REPLY_WINDOW_CLOSED') return 'Le délai de réponse Instagram de 24 heures est dépassé. Attendez un nouveau message du client. Votre brouillon est conservé.';
  if (code === 'INSTAGRAM_MESSAGE_TOO_LONG') return 'Message trop long pour Instagram (1 000 octets maximum). Raccourcissez-le et réessayez. Votre brouillon est conservé.';
  return null;
}
