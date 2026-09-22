import axios, { type AxiosInstance, type InternalAxiosRequestConfig } from 'axios';

const MAX_RETRIES = 2;
const MAX_WAIT_MS = 120_000;
type RetryConfig = InternalAxiosRequestConfig & { rateLimitRetries?: number };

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

function waitForRetry(delay: number, config: RetryConfig): Promise<void> {
  return new Promise((resolve, reject) => {
    const signal = config.signal;
    const cancel = () => {
      clearTimeout(timer);
      signal?.removeEventListener?.('abort', cancel);
      reject(new axios.CanceledError());
    };
    const timer = setTimeout(() => {
      signal?.removeEventListener?.('abort', cancel);
      resolve();
    }, delay);
    signal?.addEventListener?.('abort', cancel);
    if (signal?.aborted) cancel();
  });
}

/** Recover transient throttling on reads only; never replay a mutation. */
export function installReadRateLimitRetry(instance: AxiosInstance): void {
  instance.interceptors.response.use(undefined, async (error: unknown) => {
    if (!axios.isAxiosError(error) || error.response?.status !== 429 || !error.config) throw error;
    const config: RetryConfig = error.config;
    const attempt = config.rateLimitRetries ?? 0;
    if (config.method?.toLowerCase() !== 'get' || attempt >= MAX_RETRIES) throw error;
    const delay = rateLimitDelay(error.response.headers['retry-after'], attempt);
    if (delay === null) throw error;
    config.rateLimitRetries = attempt + 1;
    await waitForRetry(delay, config);
    return instance.request(config);
  });
}
