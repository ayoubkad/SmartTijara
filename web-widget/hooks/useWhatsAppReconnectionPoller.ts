'use client';

import { useEffect, useRef } from 'react';
import api, { type ProfileResponse } from '@/lib/api';
import { isWhatsAppReady, PROFILE_REFRESH_EVENT } from '@/lib/sellerProfile';
import { toastSuccess } from '@/lib/appToast';
import type { WhatsAppProvisioningStatus } from '@/lib/api';

const RECONNECTION_POLL_INTERVAL_MS = 4000;

/**
 * Lightweight background poller that monitors the authoritative PostgreSQL-backed
 * profile endpoint for WhatsApp status transitions (DISCONNECTED → READY).
 *
 * Uses a direct API call (not fetchSellerProfile) during routine polling to avoid
 * cascading PROFILE_REFRESH_EVENT dispatches that would trigger redundant
 * layout re-evaluations on every tick.
 *
 * When the seller's WhatsApp session drops:
 *  - The dashboard continues rendering (no redirect).
 *  - This hook polls GET /api/auth/profile every 4 seconds.
 *  - On detecting a READY transition it immediately:
 *    1. Clears the polling interval (memory-leak safe).
 *    2. Dispatches PROFILE_REFRESH_EVENT so layout guards pick up the new state.
 *    3. Fires a success toast.
 *
 * @param currentStatus — the profile.whatsappStatus returned from the latest
 *                        profile fetch or context state.
 */
export function useWhatsAppReconnectionPoller(
  currentStatus: WhatsAppProvisioningStatus | null | undefined,
): void {
  const intervalRef = useRef<ReturnType<typeof setInterval> | null>(null);
  const isPollingRef = useRef(false);

  useEffect(() => {
    const shouldPoll =
      currentStatus === 'DISCONNECTED' || currentStatus === 'AWAITING_SCAN';

    if (!shouldPoll) {
      // Status is already READY (or not in a reconnect-eligible state) — nothing to do.
      return;
    }

    const poll = async () => {
      // Flight guard: if a poll is already in flight (e.g. previous tick
      // hasn't completed due to network latency), skip this tick to prevent
      // concurrent requests stacking up behind a slow API.
      if (isPollingRef.current) return;

      isPollingRef.current = true;
      try {
        const response = await api.get<ProfileResponse>('/api/auth/profile', {
          headers: { 'Cache-Control': 'no-cache', Pragma: 'no-cache' },
        });

        const profile = response.data;
        if (!profile) return;

        if (isWhatsAppReady(profile.whatsappStatus)) {
          // Transition detected: stop polling immediately.
          if (intervalRef.current !== null) {
            clearInterval(intervalRef.current);
            intervalRef.current = null;
          }

          // Push the fresh profile state through the global event bus
          // so the layout guard and sibling components re-evaluate.
          if (typeof window !== 'undefined') {
            window.dispatchEvent(new Event(PROFILE_REFRESH_EVENT));
          }

          toastSuccess('Canal WhatsApp reconnecté avec succès !');
        }
      } catch {
        // Silently ignore transient network errors — next tick will retry.
      } finally {
        isPollingRef.current = false;
      }
    };

    // Initial fetch immediately, then poll on the configured cadence.
    void poll();
    intervalRef.current = setInterval(() => {
      void poll();
    }, RECONNECTION_POLL_INTERVAL_MS);

    return () => {
      if (intervalRef.current !== null) {
        clearInterval(intervalRef.current);
        intervalRef.current = null;
      }
    };
  }, [currentStatus]);
}
