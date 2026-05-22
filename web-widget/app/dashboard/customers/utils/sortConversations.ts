import { ConversationSummary } from '@/lib/api';
import { normalizePhone } from '@/lib/phone';
import { conversationIdKey } from './conversationIdKey';

function isNewer(a: ConversationSummary, b: ConversationSummary): boolean {
  return new Date(a.lastActivity).getTime() >= new Date(b.lastActivity).getTime();
}

export function sortConversations(conversations: ConversationSummary[]): ConversationSummary[] {
  const byId = new Map<string, ConversationSummary>();
  for (const conversation of conversations) {
    const key = conversationIdKey(conversation.id);
    const existing = byId.get(key);
    if (!existing || isNewer(conversation, existing)) {
      byId.set(key, conversation);
    }
  }

  const byPhone = new Map<string, ConversationSummary>();
  for (const conversation of byId.values()) {
    const phoneKey = normalizePhone(conversation.customerPhone);
    if (!phoneKey) {
      continue;
    }
    const existing = byPhone.get(phoneKey);
    if (!existing || isNewer(conversation, existing)) {
      byPhone.set(phoneKey, conversation);
    }
  }

  const unique = byPhone.size > 0 ? [...byPhone.values()] : [...byId.values()];

  return unique.sort((a, b) => {
    if (b.priorityScore !== a.priorityScore) {
      return b.priorityScore - a.priorityScore;
    }
    return new Date(b.lastActivity).getTime() - new Date(a.lastActivity).getTime();
  });
}
