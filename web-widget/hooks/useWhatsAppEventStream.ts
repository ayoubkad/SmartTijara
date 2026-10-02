'use client';

import { useEffect } from 'react';
import { useQueryClient } from '@tanstack/react-query';
import { authStorage } from '@/lib/api';
import { subscribeToEventStream } from '@/lib/eventStream';

const AI_API_BASE = process.env.NEXT_PUBLIC_AI_API_URL ?? 'http://localhost:8001';

/**
 * Subscribes to Redis pub/sub bridged via FastAPI SSE and invalidates WhatsApp queries.
 */
export function useWhatsAppEventStream() {
  const queryClient = useQueryClient();
  const sellerId = authStorage.getSellerId();

  useEffect(() => {
    if (!sellerId || typeof window === 'undefined') {
      return;
    }

    const url = `${AI_API_BASE}/api/v1/settings/whatsapp-events?merchant_id=${encodeURIComponent(sellerId)}`;

    let timer: ReturnType<typeof setTimeout> | undefined;
    const invalidate = () => {
      clearTimeout(timer);
      timer = setTimeout(() => {
        void queryClient.invalidateQueries({ queryKey: ['settings', 'whatsapp-status', sellerId] });
        void queryClient.invalidateQueries({ queryKey: ['dashboard', 'overview', sellerId] });
      }, 500);
    };

    const stop = subscribeToEventStream(url, {
      scope: sellerId,
      events: {
        'state-change': invalidate,
        ready: invalidate,
      },
    });

    return () => {
      clearTimeout(timer);
      stop();
    };
  }, [queryClient, sellerId]);
}
