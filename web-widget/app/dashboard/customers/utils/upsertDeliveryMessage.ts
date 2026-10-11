import type { ChatMessage } from '@/lib/api';

const DELIVERY_STATES = new Set(['SENDING', 'SENT', 'FAILED']);

/** Reconcile the durable AI reply while its temporary ID becomes the provider ID. */
export function upsertDeliveryMessage(
  messages: Map<string, ChatMessage>,
  incoming: ChatMessage,
): Map<string, ChatMessage> | null {
  if (!incoming.id || incoming.role === 'CUSTOMER' || !DELIVERY_STATES.has(incoming.deliveryStatus ?? '')) return null;

  const correlation = incoming.clientSideCorrelationId;
  const prior = messages.get(incoming.id) ?? (correlation && correlation !== 'null'
    ? Array.from(messages.values()).find(message => message.role === incoming.role
      && message.clientSideCorrelationId === correlation && message.deliveryStatus)
    : undefined);
  // A delayed SENDING event or replay must not undo a completed send outcome.
  if (prior?.deliveryStatus === 'SENT' || prior?.deliveryStatus === 'FAILED') return messages;

  const next = new Map(messages);
  if (prior?.id && prior.id !== incoming.id) next.delete(prior.id);
  next.set(incoming.id, {
    ...prior,
    ...incoming,
    senderType: incoming.role === 'HUMAN' ? 'MERCHANT' : incoming.role,
  });
  return next;
}
