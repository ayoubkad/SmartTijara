'use client';

import { useEffect, useRef, useState } from 'react';
import { ChatMessage, ConversationSummary, conversationStreamUrl, authStorage } from '@/lib/api';
import { isConversationSummary, normalizeConversationSummary } from '../utils/isConversationSummary';
import { subscribeToEventStream } from '@/lib/eventStream';
import { markRealtime } from '@/lib/realtimeDiagnostics';
import { useAuthSession } from '@/hooks/useAuthSession';

export type StreamState = 'connecting' | 'live' | 'offline';

export interface StreamHandlers {
  onConversation?: (summary: ConversationSummary) => void;
  onMessage?: (conversationId: string, message: ChatMessage) => void;
}

export function useConversationStream(handlers: StreamHandlers): StreamState {
  const [state, setState] = useState<StreamState>('connecting');
  const handlersRef = useRef(handlers);
  const session = useAuthSession();

  useEffect(() => {
    handlersRef.current = handlers;
  }, [handlers]);

  useEffect(() => {
    setState('connecting');
    if (!session.sellerId || !session.token) {
      setState('offline');
      return;
    }
    const current = () => authStorage.isCurrentSession(session);
    return subscribeToEventStream(conversationStreamUrl(), {
      gracePeriodMs: 0,
      onOpen: () => { if (current()) setState('live'); },
      onError: () => { if (current()) setState('offline'); },
      events: {
        connected: () => { if (current()) setState('live'); },
        heartbeat: () => { if (current()) setState('live'); },
        conversation: (event) => {
          if (!current()) return;
          setState('live');
          try {
            const parsed: unknown = JSON.parse(event.data);
            if (isConversationSummary(parsed) && handlersRef.current.onConversation) {
              handlersRef.current.onConversation(normalizeConversationSummary(parsed));
            }
          } catch (error) {
            console.error('[SSE] Failed to process conversation event:', error);
          }
        },

        message: (event) => {
          if (!current()) return;
          setState('live');
          try {
            const parsed = JSON.parse(event.data);
            if (parsed.conversationId && parsed.message && handlersRef.current.onMessage) {
              markRealtime('event_received_at', parsed.message.id);
              handlersRef.current.onMessage(parsed.conversationId, parsed.message);
            }
          } catch (error) {
            console.error('[SSE] Failed to process message event:', error);
          }
        },
      },
    });
  }, [session]);

  return state;
}
