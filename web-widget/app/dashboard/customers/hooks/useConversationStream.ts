'use client';

import { useEffect, useRef, useState } from 'react';
import { ConversationSummary, conversationStreamUrl } from '@/lib/api';
import { isConversationSummary } from '../utils/isConversationSummary';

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
        const parsed: unknown = JSON.parse((event as MessageEvent).data);
        if (!isConversationSummary(parsed)) {
          return;
        }
        onEventRef.current(parsed);
      } catch {
        setState('offline');
      }
    });
    source.onerror = () => setState('offline');

    return () => source.close();
  }, []);

  return state;
}
