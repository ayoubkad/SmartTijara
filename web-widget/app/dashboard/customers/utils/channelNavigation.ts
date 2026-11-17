import type { ConversationChannel, ConversationStatusFilter, ConversationSummary } from '@/lib/api';

export const CHANNELS: readonly ConversationChannel[] = ['WHATSAPP', 'INSTAGRAM'];
export const channelLabel = (channel: ConversationChannel): string => channel === 'INSTAGRAM' ? 'Instagram' : 'WhatsApp';
export const conversationChannel = (conversation: ConversationSummary): ConversationChannel => conversation.channel === 'INSTAGRAM' ? 'INSTAGRAM' : 'WHATSAPP';

export function readChannelNavigation(search: string) {
  const params = new URLSearchParams(search);
  const channel = params.get('channel');
  const rawStatus = params.get('status') ?? params.get('filter');
  const normalized = rawStatus?.trim().toUpperCase();
  const status = normalized === 'HOT_LEADS' ? 'HOT_LEAD' : normalized;
  const statuses: ConversationStatusFilter[] = ['ALL', 'AI_HANDLING', 'HOT_LEAD', 'ORDER_CONFIRMED', 'HUMAN_TAKEN', 'REQUIRES_ATTENTION', 'RESOLVED'];
  return {
    channel: CHANNELS.includes(channel as ConversationChannel) ? channel as ConversationChannel : null,
    status: statuses.includes(status as ConversationStatusFilter) ? status as ConversationStatusFilter : null,
    selectedId: params.get('selected') || null,
  };
}

export function channelNavigationUrl(href: string, channel: ConversationChannel, status: ConversationStatusFilter, selectedId: string | null): string {
  const url = new URL(href);
  url.searchParams.set('channel', channel);
  url.searchParams.set('status', status);
  if (selectedId) url.searchParams.set('selected', selectedId);
  else url.searchParams.delete('selected');
  return `${url.pathname}${url.search}${url.hash}`;
}
