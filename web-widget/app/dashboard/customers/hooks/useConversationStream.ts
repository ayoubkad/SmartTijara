'use client';

import { useEffect, useRef, useState } from 'react';
import { ChatMessage, ConversationSummary, conversationStreamUrl, authStorage } from '@/lib/api';
import { isConversationSummary, normalizeConversationSummary } from '../utils/isConversationSummary';
import { subscribeToEventStream } from '@/lib/eventStream';
import { markRealtime, markConversationRealtime } from '@/lib/realtimeDiagnostics';
import { useAuthSession } from '@/hooks/useAuthSession';

export type StreamState = 'connecting' | 'live' | 'offline';

export interface StreamHandlers {
  onConversation?: (summary: ConversationSummary) => void;
  onMessage?: (conversationId: string, message: ChatMessage) => void;
  onConnected?: () => void;
  onOrder?: (event: { orderId: string; conversationId?: string }, type: 'order.created' | 'order.updated') => void;
}

export function useConversationStream(handlers: StreamHandlers): StreamState {
  const [state, setState] = useState<StreamState>('connecting');
  const handlersRef = useRef(handlers);
  const session = useAuthSession();

  handlersRef.current = handlers;

  useEffect(() => {
    setState('connecting');
    if (!session.sellerId || !session.token) {
      setState('offline');
      return;
    }
    const current = () => authStorage.isCurrentSession(session);
    let connected = false;
    const onConnected = () => {
      if (!current()) return;
      setState('live');
      if (!connected) {
        connected = true;
        handlersRef.current.onConnected?.();
      }
    };
    const onOrder = (type: 'order.created' | 'order.updated') => (event: MessageEvent<string>) => {
      if (!current()) return;
      try {
        const parsed: unknown = JSON.parse(event.data);
        if (!parsed || typeof parsed !== 'object') return;
        const value = parsed as Record<string, unknown>;
        if (typeof value.orderId !== 'string' || !value.orderId.trim()) return;
        if (value.conversationId !== undefined && typeof value.conversationId !== 'string') return;
        setState('live');
        handlersRef.current.onOrder?.({ orderId: value.orderId,
          ...(typeof value.conversationId === 'string' ? { conversationId: value.conversationId } : {}) }, type);
      } catch {
        console.warn('[SSE] Order event ignored: invalid data.');
      }
    };
    return subscribeToEventStream(conversationStreamUrl(), {
      gracePeriodMs: 0,
      onOpen: onConnected,
      onError: () => { connected = false; if (current()) setState('offline'); },
      events: {
        connected: onConnected,
        heartbeat: () => { if (current()) setState('live'); },
        'order.created': onOrder('order.created'),
        'order.updated': onOrder('order.updated'),
        conversation: (event) => {
          if (!current()) return;
          setState('live');
          try {
            const parsed: unknown = JSON.parse(event.data);
            if (isConversationSummary(parsed) && handlersRef.current.onConversation) {
              markConversationRealtime('SSE_RECEIVED', String(parsed.id));
              markConversationRealtime('SSE_ROUTED', String(parsed.id));
              handlersRef.current.onConversation(normalizeConversationSummary(parsed));
            }
          } catch {
            // JSON errors can contain private payload fragments in some browsers.
            console.warn('[SSE] Conversation event ignored: invalid data.');
          }
        },

        message: (event) => {
          if (!current()) return;
          setState('live');
          try {
            const parsed = JSON.parse(event.data);
            if (typeof parsed.conversationId === 'string' && parsed.message && typeof parsed.message.id === 'string'
              && typeof parsed.message.content === 'string' && ['CUSTOMER', 'AI', 'HUMAN'].includes(parsed.message.role)
              && handlersRef.current.onMessage) {
              markRealtime('event_received_at', parsed.message.id);
              markConversationRealtime('SSE_RECEIVED', parsed.conversationId);
              markConversationRealtime('SSE_ROUTED', parsed.conversationId);
              handlersRef.current.onMessage(parsed.conversationId, parsed.message);
            }
          } catch {
            console.warn('[SSE] Message event ignored: invalid data.');
          }
        },
      },
    });
  }, [session]);

  return state;
}
