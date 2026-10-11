'use client';

import { useRef } from 'react';
import { useQuery } from '@tanstack/react-query';
import api from '@/lib/api';
import { AI_API_BASE_URL } from '@/lib/aiApi';
import { fetchSellerProfile } from '@/lib/sellerProfile';
import {
  type WhatsAppConnectivityFields,
  type WhatsAppConnectivityState,
  connectivityFromProvisioning,
} from '@/lib/whatsappConnectivity';
import { useAuthSession } from '@/hooks/useAuthSession';

export type WhatsAppStatus = WhatsAppConnectivityFields;

export interface WhatsAppStatusApiResponse {
  whatsapp_connected: boolean;
  whatsapp_qrcode?: string | null;
  connectivity_state?: WhatsAppConnectivityState;
  state_revision?: number;
  qr_updated_at?: string | null;
  qr_stale?: boolean;
  last_connected_at?: string | null;
}

const DEFAULT_WHATSAPP_STATUS: WhatsAppStatus = {
  whatsappConnected: false,
  whatsappQrcode: null,
  connectivityState: 'DISCONNECTED',
  stateRevision: 0,
  qrUpdatedAt: null,
  qrStale: false,
};

const CONNECTED_POLL_INTERVAL_MS = 60_000;
const DISCONNECTED_POLL_INTERVAL_MS = 30_000;
const CONNECTING_POLL_INTERVAL_MS = 5_000;

async function fetchWhatsAppStatus(merchantId: string, signal: AbortSignal): Promise<WhatsAppStatus> {
  const [profile, response] = await Promise.all([fetchSellerProfile(false, { signal }), api.get<WhatsAppStatusApiResponse>(
    '/api/v1/settings/whatsapp-status',
    {
      baseURL: AI_API_BASE_URL,
      params: { merchant_id: merchantId },
      signal,
    },
  )]);
  if (!profile) throw new Error('Session indisponible');

  const data = response.data;
  const connectivityState = connectivityFromProvisioning(profile.whatsappStatus);
  const connected = connectivityState === 'CONNECTED';

  return {
    whatsappConnected: connected,
    whatsappQrcode: connected || connectivityState === 'DISCONNECTED_MANUAL' ? null : data.whatsapp_qrcode ?? null,
    connectivityState,
    stateRevision: data.state_revision ?? 0,
    qrUpdatedAt: data.qr_updated_at ?? null,
    qrStale: data.qr_stale ?? false,
    lastConnectedAt: profile.lastConnectedAt ?? null,
  };
}

export function useWhatsAppStatus() {
  const { sellerId, generation } = useAuthSession();
  const lastQrRef = useRef<string | null>(null);
  const qrGenerationRef = useRef(generation);
  if (qrGenerationRef.current !== generation) {
    qrGenerationRef.current = generation;
    lastQrRef.current = null;
  }

  const { data, isLoading, isError, error, isFetching } = useQuery<WhatsAppStatus, Error>({
    queryKey: ['settings', 'whatsapp-status', sellerId, generation],
    queryFn: ({ signal }) => fetchWhatsAppStatus(sellerId!, signal),
    enabled: !!sellerId,
    staleTime: 1_000,
    refetchInterval: (query) => {
      const state = query.state.data?.connectivityState;
      if (state === 'AWAITING_SCAN' || state === 'CONNECTING') return CONNECTING_POLL_INTERVAL_MS;
      if (state === 'CONNECTED' || state === 'DISCONNECTED_MANUAL') return CONNECTED_POLL_INTERVAL_MS;
      return DISCONNECTED_POLL_INTERVAL_MS;
    },
    refetchOnWindowFocus: true,
  });

  const base = data ?? DEFAULT_WHATSAPP_STATUS;

  if (base.connectivityState === 'DISCONNECTED_MANUAL' || base.whatsappConnected) {
    lastQrRef.current = null;
  } else if (base.whatsappQrcode) {
    lastQrRef.current = base.whatsappQrcode;
  }

  const displayQrcode = base.whatsappQrcode ?? lastQrRef.current;

  const whatsappStatus: WhatsAppStatus = {
    ...base,
    whatsappQrcode: displayQrcode,
  };

  return {
    whatsappStatus,
    isLoading: isLoading && !!sellerId,
    isFetching: isFetching && !!sellerId,
    isError: isError || !sellerId,
    error,
  };
}
