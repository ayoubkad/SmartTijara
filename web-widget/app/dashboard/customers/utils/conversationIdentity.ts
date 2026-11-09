import { translate as t } from '@/lib/i18n';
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

export function conversationDisplayName(conversation: ConversationSummary, translate = t): string {
  if (conversation.customerName?.trim()) return conversation.customerName.trim();
  if (isInstagramConversation(conversation)) {
    if (conversation.instagramUsername?.trim()) return `@${conversation.instagramUsername.trim()}`;
    return translate("customers.ui.client_instagram");
  }
  return conversation.customerPhone ? translate("customers.identity.phone", { digits: conversation.customerPhone.slice(-4) }) : translate("customers.ui.client");
}
