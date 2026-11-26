import { ConversationSummary, ConversationStatusFilter } from '@/lib/api';
import { conversationContactKey } from './conversationIdentity';
import { conversationIdKey } from './conversationIdKey';
import { sortConversations } from './sortConversations';

export function mergeConversation(
  current: ConversationSummary[],
  summary: ConversationSummary,
  activeStatus: ConversationStatusFilter
) {
  const summaryId = conversationIdKey(summary.id);
  const previous = current.find(item => conversationIdKey(item.id) === summaryId);
  // Reconnect replay and a late HTTP response must not undo a newer live preview.
  if (previous && new Date(previous.lastActivity).getTime() > new Date(summary.lastActivity).getTime()) return current;
  const summaryContact = conversationContactKey(summary);
  const shouldShow = activeStatus === 'ALL' || summary.status === activeStatus;
  const withoutCurrent = current.filter((conversation) => {
    if (conversationIdKey(conversation.id) === summaryId) {
      return false;
    }
    if (summaryContact && conversationContactKey(conversation) === summaryContact) {
      return false;
    }
    return true;
  });
  if (!shouldShow) {
    return sortConversations(withoutCurrent, activeStatus);
  }
  return sortConversations([summary, ...withoutCurrent], activeStatus);
}

export function mergeConversationLists(
  apiItems: ConversationSummary[],
  liveItems: ConversationSummary[],
  activeStatus: ConversationStatusFilter,
  newerLiveIds: ReadonlySet<string> = new Set()
): ConversationSummary[] {
  // Provider identity is scoped to its integration; phone-less threads stay distinct.
  const liveById = new Map(liveItems.map(item => [conversationIdKey(item.id), item]));
  const reconciled = apiItems.map(item => {
    const live = liveById.get(conversationIdKey(item.id));
    const liveTime = live ? new Date(live.lastActivity).getTime() : -Infinity;
    const apiTime = new Date(item.lastActivity).getTime();
    return live && (liveTime > apiTime || (liveTime === apiTime && newerLiveIds.has(conversationIdKey(item.id)))) ? live : item;
  });
  const seenIds = new Set(reconciled.map((c) => conversationIdKey(c.id)));
  const seenContacts = new Set(
    reconciled.map(conversationContactKey).filter(Boolean) as string[]
  );

  const uniqueLiveItems = liveItems.filter((c) => {
    const id = conversationIdKey(c.id);
    const contact = conversationContactKey(c);
    if (seenIds.has(id)) return false;
    if (contact && seenContacts.has(contact)) return false;
    return true;
  });

  const combined = [...reconciled, ...uniqueLiveItems];
  const sorted = sortConversations(combined, activeStatus);
  if (activeStatus === 'ALL') {
    return sorted;
  }
  return sorted.filter((conversation) => conversation.status === activeStatus);
}
