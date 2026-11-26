/** Opt-in local audit only; records stable IDs and timestamps, never message content. */
export function markRealtime(stage: string, messageId: string): void {
  if (process.env.NODE_ENV !== 'development' || typeof window === 'undefined') return;
  if (!(window as Window & { __SMARTTIJARA_REALTIME_DIAGNOSTICS__?: boolean }).__SMARTTIJARA_REALTIME_DIAGNOSTICS__) return;
  performance.mark(`smarttijara:${stage}`, { detail: { messageId, epochMillis: Date.now() } });
}

/** Conversation timing marks are available only when a local audit opts in. */
export function markConversationRealtime(stage: string, conversationId: string): void {
  if (process.env.NODE_ENV !== 'development' || typeof window === 'undefined') return;
  if (!(window as Window & { __SMARTTIJARA_REALTIME_DIAGNOSTICS__?: boolean }).__SMARTTIJARA_REALTIME_DIAGNOSTICS__) return;
  performance.mark(`smarttijara:${stage}`, { detail: { conversationId, epochMillis: Date.now() } });
}
