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
  const combined = [...apiItems, ...liveItems];
  const sorted = sortConversations(combined);
  if (activeStatus === 'ALL') {
    return sorted;
  }
  return sorted.filter((conversation) => conversation.status === activeStatus);
}
