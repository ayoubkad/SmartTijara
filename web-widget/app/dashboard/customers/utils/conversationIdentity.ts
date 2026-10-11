import type { ConversationSummary } from '@/lib/api';
import { normalizePhone } from '@/lib/phone';

/** Legacy summaries without a channel belong to the existing WhatsApp inbox. */
export function isInstagramConversation(conversation: ConversationSummary | null): boolean {
  return conversation?.channel === 'INSTAGRAM';
}

export function conversationContactKey(conversation: ConversationSummary): string | null {
  if (isInstagramConversation(conversation)) {
    return conversation.integrationId && conversation.providerExternalId
      ? `instagram:${conversation.integrationId}:${conversation.providerExternalId}`
      : null;
  }
  const phone = normalizePhone(conversation.customerPhone ?? '');
  return phone ? `whatsapp:${phone}` : null;
}

export function conversationDisplayName(conversation: ConversationSummary): string {
  if (conversation.customerName?.trim()) return conversation.customerName.trim();
  if (isInstagramConversation(conversation)) return 'Client Instagram';
  return conversation.customerPhone ? `Client • ${conversation.customerPhone.slice(-4)}` : 'Client';
}
