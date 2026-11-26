import type { SessionSnapshot } from './api';

/** Order history belongs to an authenticated seller session and a conversation. */
export function customerOrderQueryKey(session: Pick<SessionSnapshot, 'sellerId' | 'generation'>, conversationId: string) {
  return ['customer-orders', session.sellerId, session.generation, conversationId] as const;
}
