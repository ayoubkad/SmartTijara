export interface StreamOptions {
  /** Non-sensitive account identity; never appended to the network URL. */
  scope?: string;
  events: Record<string, (event: MessageEvent) => void>;
  onOpen?: () => void;
  onError?: () => void;
  gracePeriodMs?: number;
}

interface SharedStreamEntry {
  key: string;
  url: string;
  source?: EventSource;
  refCount: number;
  subscribers: Map<number, StreamOptions>;
  reconnectTimer?: ReturnType<typeof setTimeout>;
  graceTimer?: ReturnType<typeof setTimeout>;
  failures: number;
  registeredEvents: Set<string>;
}

const sharedStreams = new Map<string, SharedStreamEntry>();
let nextSubId = 0;

function dispatchEvent(entry: SharedStreamEntry, name: string, event: MessageEvent) {
  for (const sub of Array.from(entry.subscribers.values())) {
    try {
      sub.events[name]?.(event);
    } catch (err) {
      console.error(`[SSE] Error in subscriber handler for event '${name}':`, err);
    }
  }
}

function disposeEntry(entry: SharedStreamEntry) {
  if (entry.refCount > 0) return;
  if (entry.graceTimer) {
    clearTimeout(entry.graceTimer);
    entry.graceTimer = undefined;
  }
  if (entry.reconnectTimer) {
    clearTimeout(entry.reconnectTimer);
    entry.reconnectTimer = undefined;
  }
  if (entry.source) {
    try {
      entry.source.close();
    } catch {}
    entry.source = undefined;
  }
  entry.subscribers.clear();
  entry.registeredEvents.clear();
  if (sharedStreams.get(entry.key) === entry) sharedStreams.delete(entry.key);
}

function handleError(entry: SharedStreamEntry) {
  // If no active subscribers, do not reconnect
  if (entry.refCount <= 0) {
    disposeEntry(entry);
    return;
  }

  // Close the broken EventSource before reconnecting
  if (entry.source) {
    try {
      entry.source.close();
    } catch {}
    entry.source = undefined;
  }

  // Clear any existing reconnect timer to guarantee at most one timer per URL
  if (entry.reconnectTimer) {
    clearTimeout(entry.reconnectTimer);
    entry.reconnectTimer = undefined;
  }

  // Notify active subscribers
  for (const sub of Array.from(entry.subscribers.values())) {
    sub.onError?.();
  }

  // Exponential backoff: 1s, 2s, 4s, 8s, ... max 30s + small jitter
  const baseDelay = Math.min(1000 * (2 ** Math.min(entry.failures, 10)), 30_000);
  entry.failures++;
  const jitter = Math.floor(Math.random() * 500);
  const totalDelay = baseDelay + jitter;

  entry.reconnectTimer = setTimeout(() => {
    entry.reconnectTimer = undefined;
    connect(entry);
  }, totalDelay);
}

function connect(entry: SharedStreamEntry) {
  if (entry.refCount <= 0) {
    disposeEntry(entry);
    return;
  }

  if (entry.reconnectTimer) {
    clearTimeout(entry.reconnectTimer);
    entry.reconnectTimer = undefined;
  }

  if (entry.source) {
    try {
      entry.source.close();
    } catch {}
    entry.source = undefined;
  }

  try {
    const current = new EventSource(entry.url, { withCredentials: true });
    entry.source = current;

    current.onopen = () => {
      if (entry.source !== current || entry.refCount <= 0) return;
      entry.failures = 0;
      if (entry.reconnectTimer) {
        clearTimeout(entry.reconnectTimer);
        entry.reconnectTimer = undefined;
      }
      for (const sub of Array.from(entry.subscribers.values())) {
        sub.onOpen?.();
      }
    };

    current.onerror = () => {
      if (entry.source !== current || entry.refCount <= 0) return;
      handleError(entry);
    };

    // Attach all registered event types
    for (const name of entry.registeredEvents) {
      current.addEventListener(name, (event) => {
        if (entry.source !== current || entry.refCount <= 0) return;
        dispatchEvent(entry, name, event as MessageEvent);
      });
    }
  } catch {
    handleError(entry);
  }
}

/**
 * Shared singleton / ref-counted EventSource manager.
 * Subscribers share a connection only within the same URL and account scope.
 */
export function subscribeToEventStream(url: string, options: StreamOptions): () => void {
  const gracePeriodMs = options.gracePeriodMs ?? 200;
  const key = JSON.stringify([url, options.scope ?? null]);
  let entry = sharedStreams.get(key);

  if (!entry) {
    entry = {
      key,
      url,
      refCount: 0,
      subscribers: new Map(),
      failures: 0,
      registeredEvents: new Set(),
    };
    sharedStreams.set(key, entry);
  }

  // Cancel any pending grace period disposal
  if (entry.graceTimer) {
    clearTimeout(entry.graceTimer);
    entry.graceTimer = undefined;
  }

  const subId = ++nextSubId;
  entry.refCount++;
  entry.subscribers.set(subId, options);

  // Register any new event listeners on the shared stream
  for (const name of Object.keys(options.events)) {
    if (!entry.registeredEvents.has(name)) {
      entry.registeredEvents.add(name);
      if (entry.source) {
        entry.source.addEventListener(name, (event) => {
          if (entry?.source && entry.refCount > 0) {
            dispatchEvent(entry, name, event as MessageEvent);
          }
        });
      }
    }
  }

  // Connect if not already connected or connecting
  if (!entry.source && !entry.reconnectTimer) {
    connect(entry);
  } else if (entry.source && (entry.source as any).readyState === 1) { // OPEN
    options.onOpen?.();
  }

  return () => {
    if (!entry) return;
    entry.subscribers.delete(subId);
    entry.refCount = Math.max(0, entry.refCount - 1);

    if (entry.refCount === 0) {
      if (entry.reconnectTimer) {
        clearTimeout(entry.reconnectTimer);
        entry.reconnectTimer = undefined;
      }
      if (gracePeriodMs > 0) {
        if (entry.graceTimer) clearTimeout(entry.graceTimer);
        entry.graceTimer = setTimeout(() => {
          disposeEntry(entry!);
        }, gracePeriodMs);
      } else {
        disposeEntry(entry);
      }
    }
  };
}

/** Auth transitions must end connections opened under the previous cookie. */
export function closeEventStreams(): void {
  for (const entry of Array.from(sharedStreams.values())) {
    entry.refCount = 0;
    disposeEntry(entry);
  }
}

export function _resetSharedStreamsForTesting(): void {
  closeEventStreams();
}
