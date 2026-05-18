import { ConversationSummary } from '@/lib/api';

const STATUSES = new Set([
  'REQUIRES_ATTENTION',
  'HOT_LEAD',
  'AI_HANDLING',
  'HUMAN_TAKEN',
  'RESOLVED',
]);

export function isConversationSummary(value: unknown): value is ConversationSummary {
  if (typeof value !== 'object' || value === null) {
    return false;
  }
  const v = value as Record<string, unknown>;
  return (
    typeof v.id === 'string' &&
    typeof v.customerPhone === 'string' &&
    (v.customerName === null || typeof v.customerName === 'string') &&
    (v.lastMessage === null || typeof v.lastMessage === 'string') &&
    typeof v.status === 'string' &&
    STATUSES.has(v.status) &&
    typeof v.priorityScore === 'number' &&
    typeof v.unreadCount === 'number' &&
    typeof v.lastActivity === 'string'
  );
}
