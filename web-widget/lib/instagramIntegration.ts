import { translate } from '@/lib/i18n';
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
  connectionMode?: 'INSTAGRAM_LOGIN' | 'UNIFIED_LOGIN';
  unifiedEnabled?: boolean;
  migration?: {
    status: 'UNIFIED_PENDING' | 'UNIFIED_VERIFIED' | 'UNIFIED_ACTIVE' | 'MIGRATION_FAILED';
    accountId: string;
    username: string | null;
    webhookVerified: boolean;
    identityVerified: boolean;
    canActivate: boolean;
    canRollback: boolean;
    failure: string | null;
  } | null;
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

export function instagramMediaLabel(media: InstagramMedia, t: typeof translate = translate): string {
  const type = media.mediaType === 'IMAGE' ? t('integrations.media.photo') : media.mediaType === 'VIDEO' ? t('integrations.media.video')
    : media.mediaType === 'CAROUSEL_ALBUM' ? t('integrations.media.carousel') : t('integrations.media.publication');
  return media.source === 'STORY' ? t('integrations.media.story', { type }) : type;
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
  denied: 'integrations.instagram.outcome.denied',
  invalid_state: 'integrations.instagram.outcome.invalid_state',
  missing_permission: 'integrations.instagram.outcome.missing_permission',
  ineligible_account: 'integrations.instagram.outcome.ineligible_account',
  account_in_use: 'integrations.instagram.outcome.account_in_use',
  account_mismatch: 'integrations.instagram.outcome.account_mismatch',
  provider_error: 'integrations.instagram.outcome.provider_error',
  no_accounts: 'integrations.instagram.outcome.no_accounts',
  ambiguous_accounts: 'integrations.instagram.outcome.ambiguous_accounts',
  identity_unverified: 'integrations.instagram.outcome.identity_unverified',
};

export function instagramOutcomeMessage(outcome: string | null, t: typeof translate = translate): string | null {
  const key = outcome ? OUTCOME_MESSAGES[outcome] : null;
  return key ? t(key) : null;
}

export function instagramStatusLabel(integration: InstagramIntegration, t: typeof translate = translate): string {
  if (!integration.enabled) return t('integrations.instagram.unavailable');
  switch (integration.status) {
    case 'CONNECTED': return t('integrations.instagram.status.connected');
    case 'TOKEN_EXPIRED': return t('integrations.instagram.status.expired');
    case 'PERMISSION_REVOKED': return t('integrations.instagram.status.revoked');
    case 'ERROR': return t('integrations.instagram.status.error');
    default: return t('integrations.instagram.status.disconnected');
  }
}

export function isInstagramAuthorizationUrl(value: string): boolean {
  try {
    const url = new URL(value);
    const destination = (url.hostname === 'www.instagram.com' && url.pathname === '/oauth/authorize')
      || (url.hostname === 'www.facebook.com' && url.pathname === '/dialog/oauth');
    return url.protocol === 'https:' && destination && !url.port && !url.username && !url.password;
  } catch { return false; }
}

export function canReplyOnInstagram(conversation: ConversationSummary | null, integration: InstagramIntegration | undefined): boolean {
  return conversation?.channel === 'INSTAGRAM' && !!integration?.enabled && integration.status === 'CONNECTED'
    && !!conversation.integrationId && conversation.integrationId === integration.integrationId;
}

export function instagramSendErrorMessage(error: unknown, t: typeof translate = translate): string | null {
  const response = (error as { response?: { data?: { code?: string; detail?: string } } } | null)?.response?.data;
  const code = response?.code ?? response?.detail;
  if (code === 'INSTAGRAM_REPLY_WINDOW_CLOSED') return t('integrations.instagram.replyWindow');
  if (code === 'INSTAGRAM_MESSAGE_TOO_LONG') return t('integrations.instagram.tooLong');
  return null;
}
