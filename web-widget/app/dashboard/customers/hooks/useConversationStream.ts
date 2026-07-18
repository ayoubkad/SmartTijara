'use client';

import { useEffect, useRef, useState } from 'react';
import { ChatMessage, ConversationSummary, conversationStreamUrl } from '@/lib/api';
import { isConversationSummary, normalizeConversationSummary } from '../utils/isConversationSummary';

export type StreamState = 'connecting' | 'live' | 'offline';

export interface StreamHandlers {
  onConversation?: (summary: ConversationSummary) => void;
  onMessage?: (conversationId: string, message: ChatMessage) => void;
}

export function useConversationStream(handlers: StreamHandlers): StreamState {
  const [state, setState] = useState<StreamState>('connecting');
  const handlersRef = useRef(handlers);

  useEffect(() => {
    handlersRef.current = handlers;
  }, [handlers]);

  useEffect(() => {
    setState('connecting');
    const source = new EventSource(conversationStreamUrl());

    source.addEventListener('connected', () => setState('live'));
    source.addEventListener('heartbeat', () => setState('live'));

    source.addEventListener('conversation', (event) => {
      setState('live');
      try {
        const parsed: unknown = JSON.parse((event as MessageEvent).data);
        if (isConversationSummary(parsed) && handlersRef.current.onConversation) {
          handlersRef.current.onConversation(normalizeConversationSummary(parsed));
        }
      } catch (error) {
        console.error("[SSE] Failed to process conversation event:", error);
      }
    });

    source.addEventListener('message', (event) => {
      setState('live');
      try {
        const parsed = JSON.parse((event as MessageEvent).data);
        if (parsed.conversationId && parsed.message && handlersRef.current.onMessage) {
          handlersRef.current.onMessage(parsed.conversationId, parsed.message);
        }
      } catch (error) {
        console.error("[SSE] Failed to process message event:", error);
      }
    });

    source.onerror = () => setState('offline');

    return () => {
      source.close();
    };
  }, []);

  return state;
}
