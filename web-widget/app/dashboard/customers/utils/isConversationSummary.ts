import { ConversationSummary } from '@/lib/api';

const STATUSES = new Set([
  'REQUIRES_ATTENTION',
  'HOT_LEAD',
  'AI_HANDLING',
  'ORDER_CONFIRMED',
  'HUMAN_TAKEN',
  'RESOLVED',
]);

function coerceId(value: unknown): string | null {
  if (typeof value === 'string' && value.trim()) {
    return value.trim();
  }
  if (typeof value === 'number' && Number.isFinite(value)) {
    return String(value);
  }
  return null;
}

function coerceLastActivity(value: unknown): string | null {
  if (typeof value === 'string' && value.trim()) {
    return value.trim();
  }
  if (typeof value === 'number' && Number.isFinite(value)) {
    return new Date(value).toISOString();
  }
  return null;
}

export function isConversationSummary(value: unknown): value is ConversationSummary {
  if (typeof value !== 'object' || value === null) {
    return false;
  }
  const v = value as Record<string, unknown>;
  const id = coerceId(v.id);
  const lastActivity = coerceLastActivity(v.lastActivity);
  const priorityScore = v.priorityScore;
  const unreadCount = v.unreadCount;

  return (
    id !== null &&
    (typeof v.customerPhone === 'string' || (v.channel === 'INSTAGRAM' && v.customerPhone === null)) &&
    (v.channel === undefined || v.channel === 'WHATSAPP' || v.channel === 'INSTAGRAM') &&
    (v.integrationId === null || v.integrationId === undefined || typeof v.integrationId === 'string') &&
    (v.providerExternalId === null || v.providerExternalId === undefined || typeof v.providerExternalId === 'string') &&
    (v.customerName === null || v.customerName === undefined || typeof v.customerName === 'string') &&
    (v.lastMessage === null || v.lastMessage === undefined || typeof v.lastMessage === 'string') &&
    (v.lastMessageRole === null || v.lastMessageRole === undefined || typeof v.lastMessageRole === 'string') &&
    typeof v.status === 'string' &&
    STATUSES.has(v.status) &&
    (priorityScore === null || priorityScore === undefined || typeof priorityScore === 'number') &&
    (unreadCount === null || unreadCount === undefined || typeof unreadCount === 'number') &&
    lastActivity !== null
  );
}

export function normalizeConversationSummary(value: ConversationSummary): ConversationSummary {
  return {
    ...value,
    id: coerceId(value.id) ?? String(value.id),
    lastActivity: coerceLastActivity(value.lastActivity) ?? value.lastActivity,
    priorityScore: value.priorityScore ?? 0,
    unreadCount: value.unreadCount ?? 0,
  };
}
