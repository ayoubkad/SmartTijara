import { authStorage, AUTH_SESSION_CHANGE_EVENT } from './api';

let retryUntil = 0;
let generation = -1;
const listeners = new Set<() => void>();

export function getWhatsAppRetryUntil(): number {
  return generation === authStorage.getGeneration() ? retryUntil : 0;
}

/** Mutations are never replayed; the merchant explicitly retries after this deadline. */
export function recordWhatsAppRateLimit(error: unknown, now = Date.now()): boolean {
  const response = (error as { response?: { status?: number; headers?: Record<string, unknown> } })?.response;
  if (response?.status !== 429) return false;
  const value = String(response.headers?.['retry-after'] ?? '').trim();
  const requestedDelay = /^\d+$/.test(value) ? Number(value) * 1_000 : Date.parse(value) - now;
  const delay = Number.isFinite(requestedDelay) ? Math.max(1_000, requestedDelay) : 1_000;
  const currentGeneration = authStorage.getGeneration();
  retryUntil = Math.max(generation === currentGeneration ? retryUntil : 0, now + delay);
  generation = currentGeneration;
  listeners.forEach(listener => listener());
  return true;
}

export function subscribeWhatsAppCooldown(listener: () => void): () => void {
  listeners.add(listener);
  const sessionChanged = () => listener();
  if (typeof window !== 'undefined') window.addEventListener(AUTH_SESSION_CHANGE_EVENT, sessionChanged);
  return () => {
    listeners.delete(listener);
    if (typeof window !== 'undefined') window.removeEventListener(AUTH_SESSION_CHANGE_EVENT, sessionChanged);
  };
}
