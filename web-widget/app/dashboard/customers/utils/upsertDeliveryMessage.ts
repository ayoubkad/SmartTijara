import type { ChatMessage } from '@/lib/api';

const DELIVERY_STATES = new Set(['SENDING', 'SENT', 'FAILED']);

function revision(message: ChatMessage): number {
  return Number.isSafeInteger(message.mediaRevision) && (message.mediaRevision ?? 0) >= 0
    ? message.mediaRevision ?? 0 : 0;
}

export function upsertMediaMessage(
  messages: Map<string, ChatMessage>,
  incoming: ChatMessage,
): Map<string, ChatMessage> | null {
  if (!incoming.id) return null;
  const prior = messages.get(incoming.id);
  if (!prior || (prior.mediaRevision === undefined && incoming.mediaRevision === undefined)) return null;
  if (revision(incoming) <= revision(prior) || !Array.isArray(incoming.attachments)) return messages;
  const next = new Map(messages);
  next.set(incoming.id, { ...prior, attachments: incoming.attachments, mediaRevision: incoming.mediaRevision });
  return next;
}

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
  if (prior?.deliveryStatus === 'SENT' || prior?.deliveryStatus === 'FAILED') {
    return upsertMediaMessage(messages, { ...incoming, id: prior.id }) ?? messages;
  }

  const next = new Map(messages);
  if (prior?.id && prior.id !== incoming.id) next.delete(prior.id);
  next.set(incoming.id, {
    ...prior,
    ...incoming,
    ...(prior && revision(prior) > revision(incoming)
      ? { attachments: prior.attachments, mediaRevision: prior.mediaRevision } : {}),
    senderType: incoming.role === 'HUMAN' ? 'MERCHANT' : incoming.role,
  });
  return next;
}
