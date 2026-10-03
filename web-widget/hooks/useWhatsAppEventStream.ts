'use client';

import { useEffect } from 'react';
import { useQueryClient } from '@tanstack/react-query';
import { authStorage } from '@/lib/api';
import { subscribeToEventStream } from '@/lib/eventStream';
import { fetchSellerProfile, invalidateSellerProfileCache } from '@/lib/sellerProfile';
import { createRefreshQueue, refreshQueriesAfterCurrentFetch } from '@/lib/refreshQueue';
import { useAuthSession } from '@/hooks/useAuthSession';

const AI_API_BASE = process.env.NEXT_PUBLIC_AI_API_URL ?? 'http://localhost:8001';

/**
 * Subscribes to Redis pub/sub bridged via FastAPI SSE and invalidates WhatsApp queries.
 */
export function useWhatsAppEventStream() {
  const queryClient = useQueryClient();
  const session = useAuthSession();
  const { sellerId, generation } = session;

  useEffect(() => {
    if (!sellerId || typeof window === 'undefined') {
      return;
    }

    const url = `${AI_API_BASE}/api/v1/settings/whatsapp-events?merchant_id=${encodeURIComponent(sellerId)}`;

    const refreshes = createRefreshQueue(async () => {
      if (!authStorage.isCurrentSession(session)) return;
      invalidateSellerProfileCache();
      await Promise.all([
        fetchSellerProfile(true),
        refreshQueriesAfterCurrentFetch(queryClient, ['settings', 'whatsapp-status', sellerId, generation]),
        refreshQueriesAfterCurrentFetch(queryClient, ['dashboard', 'overview', sellerId, generation]),
      ]);
    });
    const invalidate = () => {
      if (authStorage.isCurrentSession(session)) void refreshes.request().catch(() => {});
    };

    const stop = subscribeToEventStream(url, {
      gracePeriodMs: 0,
      events: {
        'state-change': invalidate,
        ready: invalidate,
      },
    });

    return () => {
      stop();
      refreshes.dispose();
    };
  }, [queryClient, sellerId, generation, session]);
}
