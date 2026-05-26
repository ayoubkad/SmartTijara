import { ConversationSummary, ConversationStatusFilter } from '@/lib/api';
import { normalizePhone } from '@/lib/phone';
import { conversationIdKey } from './conversationIdKey';
import { sortConversations } from './sortConversations';

export function mergeConversation(
  current: ConversationSummary[],
  summary: ConversationSummary,
  activeStatus: ConversationStatusFilter
) {
  const summaryId = conversationIdKey(summary.id);
  const summaryPhone = normalizePhone(summary.customerPhone);
  const shouldShow = activeStatus === 'ALL' || summary.status === activeStatus;
  const withoutCurrent = current.filter((conversation) => {
    if (conversationIdKey(conversation.id) === summaryId) {
      return false;
    }
    if (summaryPhone && normalizePhone(conversation.customerPhone) === summaryPhone) {
      return false;
    }
    return true;
  });
  if (!shouldShow) {
    return sortConversations(withoutCurrent);
  }
  return sortConversations([summary, ...withoutCurrent]);
}

export function mergeConversationLists(
  apiItems: ConversationSummary[],
  liveItems: ConversationSummary[],
  activeStatus: ConversationStatusFilter
): ConversationSummary[] {
  // Use a map to track IDs and phones to prevent duplicates
  const seenIds = new Set(apiItems.map((c) => conversationIdKey(c.id)));
  const seenPhones = new Set(
    apiItems.map((c) => normalizePhone(c.customerPhone)).filter(Boolean) as string[]
  );

  const uniqueLiveItems = liveItems.filter((c) => {
    const id = conversationIdKey(c.id);
    const phone = normalizePhone(c.customerPhone);
    if (seenIds.has(id)) return false;
    if (phone && seenPhones.has(phone)) return false;
    return true;
  });

  const combined = [...apiItems, ...uniqueLiveItems];
  const sorted = sortConversations(combined);
  if (activeStatus === 'ALL') {
    return sorted;
  }
  return sorted.filter((conversation) => conversation.status === activeStatus);
}
