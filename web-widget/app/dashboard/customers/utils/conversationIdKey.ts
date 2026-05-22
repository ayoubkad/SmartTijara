export function conversationIdKey(id: unknown): string {
  return String(id ?? '').trim().toLowerCase();
}
