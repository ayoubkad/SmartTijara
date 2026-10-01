import type { ChatMessage } from '@/lib/api';

function authorOf(message: ChatMessage): 'customer' | 'human' | 'ai' {
  if (message.role === 'CUSTOMER') return 'customer';
  return message.role === 'HUMAN' || message.senderType === 'MERCHANT' ? 'human' : 'ai';
}

function belongsToSameGroup(previous: ChatMessage | undefined, current: ChatMessage | undefined): boolean {
  if (!previous || !current || !previous.createdAt || !current.createdAt || authorOf(previous) !== authorOf(current)) {
    return false;
  }

  const previousDate = new Date(previous.createdAt);
  const currentDate = new Date(current.createdAt);
  const elapsed = currentDate.getTime() - previousDate.getTime();

  return Number.isFinite(elapsed)
    && elapsed >= 0
    && elapsed <= 5 * 60 * 1000
    && previousDate.getFullYear() === currentDate.getFullYear()
    && previousDate.getMonth() === currentDate.getMonth()
    && previousDate.getDate() === currentDate.getDate();
}

/** Grouping changes only the presentation; every message retains its own content and time. */
export function getMessagePresentation(messages: readonly ChatMessage[], index: number) {
  return {
    continuation: belongsToSameGroup(messages[index - 1], messages[index]),
    groupEnd: !belongsToSameGroup(messages[index], messages[index + 1]),
  };
}
