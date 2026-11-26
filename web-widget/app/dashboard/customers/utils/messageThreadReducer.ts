import type { ChatMessage, ConversationSummary } from '@/lib/api';
import type { useI18n } from '@/lib/i18n';
import { markRealtime } from '@/lib/realtimeDiagnostics';
import { upsertDeliveryMessage, upsertMediaMessage } from './upsertDeliveryMessage';

const MAX_MESSAGES_IN_MEMORY = 200;
const UNKNOWN_MESSAGE_TIMESTAMP = Number.POSITIVE_INFINITY;

export type MessagesAction =
  | { type: 'INITIALIZE'; messages: ChatMessage[] }
  | { type: 'SET_MESSAGES'; messages: ChatMessage[] }
  | { type: 'UPSERT'; message: ChatMessage; conversationId: string }
  | { type: 'OPTIMISTIC_ADD'; message: ChatMessage }
  | { type: 'OPTIMISTIC_REMOVE'; id: string }
  | { type: 'CLEAR' };

export function getMessageTimestamp(createdAt: string | null | undefined): number {
  if (!createdAt) {
    return UNKNOWN_MESSAGE_TIMESTAMP;
  }
  const timestamp = new Date(createdAt).getTime();
  return Number.isFinite(timestamp) ? timestamp : UNKNOWN_MESSAGE_TIMESTAMP;
}

function findOldestMessageId(messagesMap: Map<string, ChatMessage>): string | null {
  let oldestId: string | null = null;
  let oldestTimestamp = UNKNOWN_MESSAGE_TIMESTAMP;
  for (const [id, message] of messagesMap.entries()) {
    const timestamp = getMessageTimestamp(message.createdAt);
    if (timestamp < oldestTimestamp) {
      oldestTimestamp = timestamp;
      oldestId = id;
    }
  }
  if (oldestId) {
    return oldestId;
  }
  const firstKey = messagesMap.keys().next().value;
  return typeof firstKey === 'string' ? firstKey : null;
}

function enforceMessagesCap(messagesMap: Map<string, ChatMessage>): void {
  while (messagesMap.size > MAX_MESSAGES_IN_MEMORY) {
    const oldestId = findOldestMessageId(messagesMap);
    if (!oldestId) {
      return;
    }
    messagesMap.delete(oldestId);
  }
}

export function formatMessageDate(
  dateStr: string | null,
  t: ReturnType<typeof useI18n>['t'],
  formatDate: ReturnType<typeof useI18n>['formatDate'],
): string {
  if (!dateStr) return t('customers.ui.unknown_date');
  const date = new Date(dateStr);
  const today = new Date();
  const yesterday = new Date(today);
  yesterday.setDate(yesterday.getDate() - 1);

  if (date.toDateString() === today.toDateString()) return t('customers.ui.aujourdhui');
  if (date.toDateString() === yesterday.toDateString()) return t('customers.ui.hier');
  return formatDate(date, { day: 'numeric', month: 'short', year: 'numeric' });
}

export function toChatRole(lastMessageRole: ConversationSummary['lastMessageRole'] | string | null | undefined): ChatMessage['role'] {
  if (!lastMessageRole) {
    return 'AI';
  }
  const normalizedRole = lastMessageRole.trim().toUpperCase();
  if (normalizedRole === 'CUSTOMER' || normalizedRole === 'USER') {
    return 'CUSTOMER';
  }
  if (normalizedRole === 'HUMAN' || normalizedRole === 'MERCHANT' || normalizedRole === 'SELLER') {
    return 'HUMAN';
  }
  return 'AI';
}

function normalizeMessageContent(content: string | undefined | null): string {
  return (content ?? '')
    .normalize('NFKC')
    .replace(/[\u200B-\u200D\uFEFF]/g, '')
    .trim()
    .replace(/\s+/g, ' ')
    .toLocaleLowerCase();
}

function isValidClientSideCorrelationId(value: string | null | undefined): value is string {
  return Boolean(value && value !== 'null');
}

function isOptimisticMessageId(id: string): boolean {
  return id.startsWith('temp-') || id.startsWith('stream-');
}

function removeReplacedOptimisticMessage(newMap: Map<string, ChatMessage>, message: ChatMessage): void {
  if (isValidClientSideCorrelationId(message.clientSideCorrelationId) && newMap.has(message.clientSideCorrelationId)) {
    newMap.delete(message.clientSideCorrelationId);
    return;
  }
  const normalizedContent = normalizeMessageContent(message.content);
  for (const [id, existing] of newMap.entries()) {
    if (isOptimisticMessageId(id) && normalizeMessageContent(existing.content) === normalizedContent) {
      newMap.delete(id);
      return;
    }
  }
}

function mergeBatchMessages(
  state: Map<string, ChatMessage>,
  messages: ChatMessage[],
  prefix: 'msg-init' | 'msg-page',
): Map<string, ChatMessage> {
  let nextMap = new Map(state);
  messages.forEach((msg, idx) => {
    const id = msg.id || `${prefix}-${idx}-${msg.createdAt || Date.now()}`;
    const candidate = { ...msg, id };
    const reconciled = upsertDeliveryMessage(nextMap, candidate) ?? upsertMediaMessage(nextMap, candidate);
    if (reconciled) {
      nextMap = reconciled;
      return;
    }
    nextMap.set(id, candidate);
  });
  return nextMap;
}

function upsertStreamMessage(state: Map<string, ChatMessage>, message: ChatMessage): Map<string, ChatMessage> {
  if (!message.id) return state;
  const reconciled = upsertDeliveryMessage(state, message) ?? upsertMediaMessage(state, message);
  if (reconciled) {
    if (reconciled === state) return state;
    markRealtime('state_updated_at', message.id);
    enforceMessagesCap(reconciled);
    return reconciled;
  }
  if (state.has(message.id)) return state;
  markRealtime('state_updated_at', message.id);
  const nextMap = new Map(state);
  removeReplacedOptimisticMessage(nextMap, message);
  nextMap.set(message.id, {
    ...message,
    senderType: message.role === 'HUMAN' ? 'MERCHANT' : message.role,
  });
  enforceMessagesCap(nextMap);
  return nextMap;
}

function addOptimisticMessage(state: Map<string, ChatMessage>, message: ChatMessage): Map<string, ChatMessage> {
  if (!message.id) return state;
  const nextMap = new Map(state);
  nextMap.set(message.id, message);
  return nextMap;
}

function removeOptimisticMessage(state: Map<string, ChatMessage>, id: string): Map<string, ChatMessage> {
  if (!state.has(id)) return state;
  const nextMap = new Map(state);
  nextMap.delete(id);
  return nextMap;
}

export function messagesReducer(state: Map<string, ChatMessage>, action: MessagesAction): Map<string, ChatMessage> {
  switch (action.type) {
    case 'INITIALIZE':
      return mergeBatchMessages(state, action.messages, 'msg-init');
    case 'SET_MESSAGES':
      return mergeBatchMessages(state, action.messages, 'msg-page');
    case 'UPSERT':
      return upsertStreamMessage(state, action.message);
    case 'OPTIMISTIC_ADD':
      return addOptimisticMessage(state, action.message);
    case 'OPTIMISTIC_REMOVE':
      return removeOptimisticMessage(state, action.id);
    case 'CLEAR':
      return new Map();
    default:
      return state;
  }
}

export function sortMessagesChronologically(messagesMap: Map<string, ChatMessage>): ChatMessage[] {
  return Array.from(messagesMap.values())
    .map((message, index) => ({ message, index }))
    .sort((a, b) => {
      const timestampA = getMessageTimestamp(a.message.createdAt);
      const timestampB = getMessageTimestamp(b.message.createdAt);
      if (timestampA !== timestampB) {
        return timestampA < timestampB ? -1 : 1;
      }
      const idComparison = (a.message.id ?? '').localeCompare(b.message.id ?? '');
      return idComparison !== 0 ? idComparison : a.index - b.index;
    })
    .map(({ message }) => message);
}

export function filterConversationsByQuery(
  conversations: ConversationSummary[],
  queryText: string,
): ConversationSummary[] {
  const query = queryText.trim().toLowerCase();
  if (!query) {
    return conversations;
  }
  return conversations.filter((conversation) => {
    const haystack = [
      conversation.customerName ?? '',
      conversation.customerPhone ?? '',
      conversation.lastMessage ?? '',
    ]
      .join(' ')
      .toLowerCase();
    return haystack.includes(query);
  });
}
