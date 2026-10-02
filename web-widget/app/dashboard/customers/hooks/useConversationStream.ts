'use client';

import { useEffect, useRef, useState } from 'react';
import { authStorage, ChatMessage, ConversationSummary, conversationStreamUrl } from '@/lib/api';
import { isConversationSummary, normalizeConversationSummary } from '../utils/isConversationSummary';
import { subscribeToEventStream } from '@/lib/eventStream';

export type StreamState = 'connecting' | 'live' | 'offline';

export interface StreamHandlers {
  onConversation?: (summary: ConversationSummary) => void;
  onMessage?: (conversationId: string, message: ChatMessage) => void;
}

export function useConversationStream(handlers: StreamHandlers): StreamState {
  const sellerId = authStorage.getSellerId();
  const [state, setState] = useState<StreamState>('connecting');
  const handlersRef = useRef(handlers);

  useEffect(() => {
    handlersRef.current = handlers;
  }, [handlers]);

  useEffect(() => {
    if (!sellerId) return;
    setState('connecting');
    return subscribeToEventStream(conversationStreamUrl(), {
      scope: sellerId,
      onOpen: () => setState('live'),
      onError: () => setState('offline'),
      events: {
        connected: () => setState('live'),
        heartbeat: () => setState('live'),
        conversation: (event) => {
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
          setState('live');
          try {
            const parsed = JSON.parse(event.data);
            if (parsed.conversationId && parsed.message && handlersRef.current.onMessage) {
              handlersRef.current.onMessage(parsed.conversationId, parsed.message);
            }
          } catch (error) {
            console.error('[SSE] Failed to process message event:', error);
          }
        },
      },
    });
  }, [sellerId]);

  return state;
}
