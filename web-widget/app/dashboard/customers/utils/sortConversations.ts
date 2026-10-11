import { ConversationSummary, ConversationStatusFilter } from '@/lib/api';
import { conversationContactKey } from './conversationIdentity';
import { conversationIdKey } from './conversationIdKey';

function isNewer(a: ConversationSummary, b: ConversationSummary): boolean {
  return new Date(a.lastActivity).getTime() >= new Date(b.lastActivity).getTime();
}

export function sortConversations(conversations: ConversationSummary[], status?: ConversationStatusFilter): ConversationSummary[] {
  const byId = new Map<string, ConversationSummary>();
  for (const conversation of conversations) {
    const key = conversationIdKey(conversation.id);
    const existing = byId.get(key);
    if (!existing || isNewer(conversation, existing)) {
      byId.set(key, conversation);
    }
  }

  const byContact = new Map<string, ConversationSummary>();
  const withoutContact: ConversationSummary[] = [];
  for (const conversation of byId.values()) {
    const contactKey = conversationContactKey(conversation);
    if (!contactKey) {
      withoutContact.push(conversation);
      continue;
    }
    const existing = byContact.get(contactKey);
    if (!existing || isNewer(conversation, existing)) {
      byContact.set(contactKey, conversation);
    }
  }

  const unique = [...byContact.values(), ...withoutContact];

  return unique.sort((a, b) => {
    // ALL follows the server's activity ordering; filtered queues prioritize urgency.
    if (status !== 'ALL' && b.priorityScore !== a.priorityScore) {
      return b.priorityScore - a.priorityScore;
    }
    const activity = new Date(b.lastActivity).getTime() - new Date(a.lastActivity).getTime();
    return activity || b.id.localeCompare(a.id);
  });
}
