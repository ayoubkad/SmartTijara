import re

with open('web-widget/app/dashboard/customers/page.tsx', 'r') as f:
    content = f.read()

parts = content.split('export default function CustomersPage() {')
import1 = parts[0]
wrong_component = parts[1]
correct_component = 'export default function CustomersPage() {' + parts[2]

new_reducer = '''
type MessagesAction =
    | { type: 'INITIALIZE'; messages: ChatMessage[] }
    | { type: 'SET_MESSAGES'; messages: ChatMessage[] }
    | { type: 'UPSERT'; message: ChatMessage; conversationId: string }
    | { type: 'OPTIMISTIC_ADD'; message: ChatMessage }
    | { type: 'OPTIMISTIC_REMOVE'; id: string }
    | { type: 'CLEAR' };

function messagesReducer(state: Map<string, ChatMessage>, action: MessagesAction): Map<string, ChatMessage> {
  switch (action.type) {
    case 'INITIALIZE': {
      const newMap = new Map<string, ChatMessage>();
      action.messages.forEach((msg) => {
        if (msg.id) newMap.set(msg.id, msg);
      });
      return newMap;
    }
    case 'SET_MESSAGES': {
      const newMap = new Map(state);
      action.messages.forEach((msg) => {
        if (msg.id) newMap.set(msg.id, msg);
      });
      return newMap;
    }
    case 'UPSERT': {
      const { message } = action;
      if (!message.id) return state;
      if (state.has(message.id)) return state;

      const newMap = new Map(state);
      
      // O(1) Exact ID replacement via clientSideCorrelationId
      if (message.clientSideCorrelationId && newMap.has(message.clientSideCorrelationId)) {
        newMap.delete(message.clientSideCorrelationId);
      } else {
        // Fallback cleanup
        const content = normalizeMessageContent(message.content);
        for (const [id, msg] of newMap.entries()) {
          if ((id.startsWith('temp-') || id.startsWith('stream-')) && 
              normalizeMessageContent(msg.content) === content) {
            newMap.delete(id);
          }
        }
      }
      
      newMap.set(message.id, {
        ...message,
        senderType: message.role === 'HUMAN' ? 'MERCHANT' : message.role,
      });

      // Memory limit (Cap at 200)
      if (newMap.size > 200) {
        const firstKey = newMap.keys().next().value;
        if (firstKey) newMap.delete(firstKey);
      }

      return newMap;
    }
    case 'OPTIMISTIC_ADD': {
      if (!action.message.id) return state;
      const newMap = new Map(state);
      newMap.set(action.message.id, action.message);
      return newMap;
    }
    case 'OPTIMISTIC_REMOVE': {
      if (!state.has(action.id)) return state;
      const newMap = new Map(state);
      newMap.delete(action.id);
      return newMap;
    }
    case 'CLEAR':
      return new Map();
    default:
      return state;
  }
}
'''

correct_component = correct_component.replace(
'''  const messages = useMemo(() => {
    return Array.from(messagesMap.values()).sort((a, b) => {
      const dateA = a.createdAt ? new Date(a.createdAt).getTime() : 0;
      const dateB = b.createdAt ? new Date(b.createdAt).getTime() : 0;
      return dateA - dateB;
    });
  }, [messagesMap]);''',
'''  const messages = useMemo(() => {
    return Array.from(messagesMap.values()).sort((a, b) => {
      const dateA = a.createdAt || '';
      const dateB = b.createdAt || '';
      return dateA.localeCompare(dateB);
    });
  }, [messagesMap]);'''
)

correct_component = correct_component.replace(
    'const summary = await sendConversationMessage(selectedConversation.id, message);',
    'const summary = await sendConversationMessage(selectedConversation.id, message, optimisticId);'
)

final_content = import1 + new_reducer + '\n' + correct_component

with open('web-widget/app/dashboard/customers/page.tsx', 'w') as f:
    f.write(final_content)
