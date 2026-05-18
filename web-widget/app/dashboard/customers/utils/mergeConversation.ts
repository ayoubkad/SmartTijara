import { ConversationSummary, ConversationStatusFilter } from '@/lib/api';
import { sortConversations } from './sortConversations';

export function mergeConversation(
  current: ConversationSummary[],
  summary: ConversationSummary,
  activeStatus: ConversationStatusFilter
) {
  const shouldShow = activeStatus === 'ALL' || summary.status === activeStatus;
  const withoutCurrent = current.filter((conversation) => conversation.id !== summary.id);
  if (!shouldShow) {
    return withoutCurrent;
  }
  return sortConversations([summary, ...withoutCurrent]);
}
