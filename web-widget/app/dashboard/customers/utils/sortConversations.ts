import { ConversationSummary } from '@/lib/api';

export function sortConversations(conversations: ConversationSummary[]) {
  return conversations
    .filter((conversation, index, all) => all.findIndex((item) => item.id === conversation.id) === index)
    .sort((a, b) => {
      if (b.priorityScore !== a.priorityScore) {
        return b.priorityScore - a.priorityScore;
      }
      return new Date(b.lastActivity).getTime() - new Date(a.lastActivity).getTime();
    });
}
