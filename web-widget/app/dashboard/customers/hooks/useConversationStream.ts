'use client';

import { useEffect, useRef, useState } from 'react';
import { ConversationSummary, conversationStreamUrl } from '@/lib/api';
import { isConversationSummary, normalizeConversationSummary } from '../utils/isConversationSummary';

export type StreamState = 'connecting' | 'live' | 'offline';

export function useConversationStream(onEvent: (summary: ConversationSummary) => void): StreamState {
  const [state, setState] = useState<StreamState>('connecting');
  const onEventRef = useRef(onEvent);

  useEffect(() => {
    onEventRef.current = onEvent;
  }, [onEvent]);

  useEffect(() => {
    setState('connecting');
    const source = new EventSource(conversationStreamUrl());

    source.addEventListener('connected', () => setState('live'));
    source.addEventListener('heartbeat', () => setState('live'));
    source.addEventListener('conversation', (event) => {
      setState('live');
      try {
        console.log(`[SSE] Received "conversation" event at ${new Date().toISOString()}`, event);
        const parsed: unknown = JSON.parse((event as MessageEvent).data);
        console.log("[SSE] Parsed event payload:", parsed);
        if (!isConversationSummary(parsed)) {
          console.warn("[SSE] Event payload is not a valid ConversationSummary:", parsed);
          return;
        }
        onEventRef.current(normalizeConversationSummary(parsed));
      } catch (error) {
        console.error("[SSE] Failed to process conversation event:", error);
        setState('offline');
      }
    });
    source.onerror = () => setState('offline');

    return () => source.close();
  }, []);

  return state;
}
