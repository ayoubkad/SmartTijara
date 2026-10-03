import axios, { type AxiosInstance, type InternalAxiosRequestConfig } from 'axios';

const MAX_RETRIES = 2;
const MAX_WAIT_MS = 120_000;
type RetryConfig = InternalAxiosRequestConfig & { rateLimitRetries?: number };

export interface RateLimitRetryOptions {
  isCurrentRequest?: (config: InternalAxiosRequestConfig) => boolean;
  getSessionKey?: (config: InternalAxiosRequestConfig) => string;
  subscribeSessionChange?: (listener: () => void) => () => void;
}

// Shared by the ordinary and long-running clients; sessions and API origins stay isolated.
const cooldowns = new Map<string, number>();

export function rateLimitDelay(retryAfter: unknown, attempt: number, now = Date.now()): number | null {
  const fallback = 1_000 * 2 ** attempt;
  if (typeof retryAfter !== 'string' || !retryAfter.trim()) return fallback;
  const value = retryAfter.trim();
  const delay = /^\d+$/.test(value)
    ? Number(value) * 1_000
    : Date.parse(value) - now;
  if (!Number.isFinite(delay)) return fallback;
  // Never retry earlier than the server asks. Long limits are left to the UI.
  if (delay > MAX_WAIT_MS) return null;
  return Math.max(fallback, delay);
}

function assertCurrentRequest(config: RetryConfig, options: RateLimitRetryOptions): void {
  if (config.signal?.aborted || options.isCurrentRequest?.(config) === false) {
    throw new axios.CanceledError('Request session changed or request cancelled');
  }
}

function waitForRetry(delay: number, config: RetryConfig, options: RateLimitRetryOptions): Promise<void> {
  return new Promise((resolve, reject) => {
    let timer: ReturnType<typeof setTimeout> | undefined;
    let unsubscribe: (() => void) | undefined;
    const cleanup = () => {
      if (timer !== undefined) clearTimeout(timer);
      config.signal?.removeEventListener?.('abort', cancel);
      unsubscribe?.();
    };
    const cancel = () => {
      cleanup();
      reject(new axios.CanceledError('Request session changed or request cancelled'));
    };
    const sessionChanged = () => {
      if (options.isCurrentRequest?.(config) === false) cancel();
    };
    config.signal?.addEventListener?.('abort', cancel);
    unsubscribe = options.subscribeSessionChange?.(sessionChanged);
    timer = setTimeout(() => {
      cleanup();
      try {
        assertCurrentRequest(config, options);
        resolve();
      } catch (error) {
        reject(error);
      }
    }, delay);
    try {
      assertCurrentRequest(config, options);
    } catch {
      cancel();
    }
  });
}

function cooldownKey(config: RetryConfig, options: RateLimitRetryOptions): string {
  let origin: string;
  try {
    origin = new URL(config.url ?? '/', config.baseURL ?? 'http://localhost').origin;
  } catch {
    origin = config.baseURL ?? 'relative';
  }
  return `${origin}|${options.getSessionKey?.(config) ?? 'anonymous'}`;
}

/** Recover transient throttling on reads only; never replay a mutation. */
export function installReadRateLimitRetry(instance: AxiosInstance, options: RateLimitRetryOptions = {}): void {
  instance.interceptors.request.use(async (config: RetryConfig) => {
    assertCurrentRequest(config, options);
    if (config.method?.toLowerCase() !== 'get') return config;
    const key = cooldownKey(config, options);
    let deadline = cooldowns.get(key) ?? 0;
    while (deadline > Date.now()) {
      // Spread clients at the end of the server's cooldown without shortening Retry-After.
      await waitForRetry(deadline - Date.now() + Math.floor(Math.random() * 251), config, options);
      const extendedDeadline = cooldowns.get(key) ?? 0;
      // Another response can extend the shared wait while this request sleeps.
      if (extendedDeadline <= deadline) break;
      deadline = extendedDeadline;
    }
    if ((cooldowns.get(key) ?? 0) <= Date.now()) cooldowns.delete(key);
    assertCurrentRequest(config, options);
    return config;
  });

  instance.interceptors.response.use(undefined, async (error: unknown) => {
    if (!axios.isAxiosError(error) || error.response?.status !== 429 || !error.config) throw error;
    const config: RetryConfig = error.config;
    const attempt = config.rateLimitRetries ?? 0;
    if (config.method?.toLowerCase() !== 'get') throw error;
    assertCurrentRequest(config, options);
    const delay = rateLimitDelay(error.response.headers['retry-after'], attempt);
    if (delay === null) throw error;
    const now = Date.now();
    for (const [key, deadline] of cooldowns) {
      if (deadline <= now) cooldowns.delete(key);
    }
    const key = cooldownKey(config, options);
    cooldowns.set(key, Math.max(cooldowns.get(key) ?? 0, now + delay));
    if (attempt >= MAX_RETRIES) throw error;
    config.rateLimitRetries = attempt + 1;
    return instance.request(config);
  });
}
