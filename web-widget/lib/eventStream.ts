export interface StreamOptions {
  events: Record<string, (event: MessageEvent) => void>;
  onOpen?: () => void;
  onError?: () => void;
  gracePeriodMs?: number;
}

interface SharedStreamEntry {
  url: string;
  source?: EventSource;
  refCount: number;
  subscribers: Map<number, StreamOptions>;
  reconnectTimer?: ReturnType<typeof setTimeout>;
  graceTimer?: ReturnType<typeof setTimeout>;
  failures: number;
  registeredEvents: Set<string>;
  lastEventId?: string;
}

const sharedStreams = new Map<string, SharedStreamEntry>();
let nextSubId = 0;

function dispatchEvent(entry: SharedStreamEntry, name: string, event: MessageEvent) {
  if (event?.lastEventId) {
    const incoming = event.lastEventId.match(/^(\d+)-(\d+)$/);
    const previous = entry.lastEventId?.match(/^(\d+)-(\d+)$/);
    // A replay may interleave with live delivery. Preserve the furthest cursor
    // when recreating EventSource, while still allowing message reconciliation.
    if (!previous || !incoming || BigInt(incoming[1]) > BigInt(previous[1])
      || (BigInt(incoming[1]) === BigInt(previous[1]) && BigInt(incoming[2]) >= BigInt(previous[2]))) entry.lastEventId = event.lastEventId;
  }
  for (const sub of Array.from(entry.subscribers.values())) {
    try {
      sub.events[name]?.(event);
    } catch {
      console.warn('[SSE] Subscriber event ignored: handler failed.');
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
  sharedStreams.delete(entry.url);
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
    // Recreated EventSource instances do not preserve native Last-Event-ID.
    const reconnectUrl = entry.lastEventId
      ? `${entry.url}${entry.url.includes('?') ? '&' : '?'}lastEventId=${encodeURIComponent(entry.lastEventId)}`
      : entry.url;
    const current = new EventSource(reconnectUrl, { withCredentials: true });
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
 * Multiple subscribers to the same URL share a single underlying EventSource.
 */
export function subscribeToEventStream(url: string, options: StreamOptions): () => void {
  const gracePeriodMs = options.gracePeriodMs ?? 200;
  let entry = sharedStreams.get(url);

  if (!entry) {
    entry = {
      url,
      refCount: 0,
      subscribers: new Map(),
      failures: 0,
      registeredEvents: new Set(),
    };
    sharedStreams.set(url, entry);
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
        const current = entry.source;
        current.addEventListener(name, (event) => {
          if (entry?.source === current && entry.refCount > 0) {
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

export function _resetSharedStreamsForTesting(): void {
  for (const entry of sharedStreams.values()) {
    if (entry.graceTimer) clearTimeout(entry.graceTimer);
    if (entry.reconnectTimer) clearTimeout(entry.reconnectTimer);
    if (entry.source) {
      try {
        entry.source.close();
      } catch {}
    }
  }
  sharedStreams.clear();
}
