import type { QueryClient, QueryKey } from '@tanstack/react-query';

/**
 * An invalidation with cancelRefetch:false joins an existing fetch. Reconcile
 * once more after that fetch so a mid-flight state event cannot be lost.
 */
export async function refreshQueriesAfterCurrentFetch(client: QueryClient, queryKey: QueryKey) {
  const filters = { queryKey };
  const wasFetching = client.isFetching(filters) > 0;
  await client.invalidateQueries(filters, { cancelRefetch: false });
  if (wasFetching) await client.invalidateQueries(filters, { cancelRefetch: false });
}

/** Coalesces a burst of refreshes and permits only one request at a time. */
export function createRefreshQueue(refresh: () => Promise<unknown>, delayMs = 100) {
  let disposed = false;
  let running = false;
  let timer: ReturnType<typeof setTimeout> | undefined;
  let pending: Array<{ resolve: () => void; reject: (reason: unknown) => void }> = [];

  const schedule = () => {
    if (disposed || running || timer || pending.length === 0) return;
    timer = setTimeout(() => {
      timer = undefined;
      void flush();
    }, delayMs);
  };

  const flush = async () => {
    if (disposed || running || pending.length === 0) return;
    running = true;
    const current = pending;
    pending = [];
    try {
      await refresh();
      current.forEach(({ resolve }) => resolve());
    } catch (error) {
      current.forEach(({ reject }) => reject(error));
    } finally {
      running = false;
      // All arrivals during the previous request become one trailing refresh.
      schedule();
    }
  };

  return {
    request(): Promise<void> {
      if (disposed) return Promise.resolve();
      const result = new Promise<void>((resolve, reject) => pending.push({ resolve, reject }));
      schedule();
      return result;
    },
    dispose() {
      disposed = true;
      if (timer) clearTimeout(timer);
      timer = undefined;
      pending.forEach(({ resolve }) => resolve());
      pending = [];
    },
  };
}
