'use client';

import { useRef } from 'react';
import { useQuery, keepPreviousData } from '@tanstack/react-query';
import api, { authStorage } from '@/lib/api';
import {
  type WhatsAppConnectivityFields,
  type WhatsAppConnectivityState,
} from '@/lib/whatsappConnectivity';
import { useWhatsAppEventStream } from '@/hooks/useWhatsAppEventStream';

export type WhatsAppStatus = WhatsAppConnectivityFields;

export interface WhatsAppStatusApiResponse {
  whatsapp_connected: boolean;
  whatsapp_qrcode?: string | null;
  connectivity_state?: WhatsAppConnectivityState;
  state_revision?: number;
  qr_updated_at?: string | null;
  qr_stale?: boolean;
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
const DISCONNECTED_POLL_INTERVAL_MS = 5_000;

async function fetchWhatsAppStatus(merchantId: string): Promise<WhatsAppStatus> {
  const response = await api.get<WhatsAppStatusApiResponse>(
    '/api/v1/settings/whatsapp-status',
    {
      baseURL: process.env.NEXT_PUBLIC_AI_API_URL ?? 'http://localhost:8001',
      params: { merchant_id: merchantId },
    },
  );

  const data = response.data;

  return {
    whatsappConnected: data.whatsapp_connected,
    whatsappQrcode: data.whatsapp_qrcode ?? null,
    connectivityState: data.connectivity_state ?? (data.whatsapp_connected ? 'CONNECTED' : 'DISCONNECTED'),
    stateRevision: data.state_revision ?? 0,
    qrUpdatedAt: data.qr_updated_at ?? null,
    qrStale: data.qr_stale ?? false,
  };
}

export function useWhatsAppStatus() {
  const sellerId = authStorage.getSellerId();
  const lastQrRef = useRef<string | null>(null);

  useWhatsAppEventStream();

  const { data, isLoading, isError, error, isFetching } = useQuery<WhatsAppStatus, Error>({
    queryKey: ['settings', 'whatsapp-status', sellerId],
    queryFn: () => fetchWhatsAppStatus(sellerId!),
    enabled: !!sellerId,
    placeholderData: keepPreviousData,
    refetchInterval: (query) => {
      const connected = query.state.data?.whatsappConnected ?? false;
      return connected ? CONNECTED_POLL_INTERVAL_MS : DISCONNECTED_POLL_INTERVAL_MS;
    },
    refetchOnWindowFocus: true,
    retry: 1,
  });

  const base = data ?? DEFAULT_WHATSAPP_STATUS;

  if (base.whatsappQrcode) {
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
