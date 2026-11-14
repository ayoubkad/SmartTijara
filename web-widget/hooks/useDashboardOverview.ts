import { useEffect } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import api, { authStorage, conversationStreamUrl } from '@/lib/api';
import { AI_API_BASE_URL } from '@/lib/aiApi';
import type { WhatsAppConnectivityState } from '@/lib/whatsappConnectivity';
import { subscribeToEventStream } from '@/lib/eventStream';
import { useAuthSession } from '@/hooks/useAuthSession';
import { createRefreshQueue, refreshQueriesAfterCurrentFetch } from '@/lib/refreshQueue';

export interface MetricSummary {
  requires_attention_count: number;
  hot_leads_count: number;
  ai_handling_count: number;
  resolved_today_count: number;
  converted_customers_count: number;
  whatsapp_conversations_count: number;
  confirmed_orders_count: number;
  orders_today_count: number;
  confirmed_revenue: number;
  revenue_today?: number;
  average_order_value: number | null;
  trend_percentage?: number | null;
}

export interface DailyPoint {
  day: string;
  orders: number;
  revenue: number;
}

export interface UrgentConversation {
  id: string;
  channel: 'WHATSAPP' | 'INSTAGRAM';
  providerExternalId: string | null;
  customerName: string;
  phone: string | null;
  lastMessageContent: string;
  classification: string;
  updatedAt: string;
}

export interface PerformanceWeeklySummary {
  conversations_count: number;
  hot_leads_count: number;
  resolved_count: number;
  orders_count: number;
  revenue: number;
}

export interface DashboardOverview {
  agent_online: boolean;
  whatsapp_connected: boolean;
  whatsapp_qrcode: string | null;
  connectivity_state: WhatsAppConnectivityState;
  state_revision: number;
  qr_updated_at: string | null;
  qr_stale: boolean;
  last_message_at: string | null;
  metrics: MetricSummary;
  performance_weekly: PerformanceWeeklySummary;
  orders_daily: DailyPoint[];
  customers_count: number;
  urgent_conversations: UrgentConversation[];
}

interface DashboardOverviewApiResponse {
  agent_online: boolean;
  whatsapp_connected: boolean;
  whatsapp_qrcode?: string | null;
  connectivity_state?: WhatsAppConnectivityState;
  state_revision?: number;
  qr_updated_at?: string | null;
  qr_stale?: boolean;
  last_message_at: string | null;
  metrics: {
    requires_attention_count: number;
    hot_leads_count: number;
    ai_handling_count: number;
    resolved_today_count: number;
    converted_customers_count?: number;
    whatsapp_conversations_count?: number;
    confirmed_orders_count?: number;
    orders_today_count?: number;
    confirmed_revenue?: number;
    revenue_today?: number;
    average_order_value?: number | null;
    trend_percentage?: number | null;
  };
  performance_weekly?: {
    conversations_count: number;
    hot_leads_count: number;
    resolved_count: number;
    orders_count?: number;
    revenue?: number;
  };
  orders_daily?: Array<{ day: string; orders: number; revenue: number }>;
  customers_count?: number;
  urgent_conversations?: Array<{
    id: string;
    channel?: 'WHATSAPP' | 'INSTAGRAM';
    provider_external_id?: string | null;
    customer_name: string | null;
    phone: string | null;
    last_message_content: string | null;
    classification: string;
    updated_at: string;
  }>;
}

async function fetchDashboardOverview(merchantId: string, signal: AbortSignal): Promise<DashboardOverview> {
  const response = await api.get<DashboardOverviewApiResponse>('/api/v1/dashboard/overview', {
    baseURL: AI_API_BASE_URL,
    params: { merchant_id: merchantId },
    signal,
  });

  const data = response.data;

  // O7 : refuser les anciens payloads sans les compteurs du contrat v5.
  if (
    typeof data?.metrics?.confirmed_orders_count !== 'number'
    || typeof data.metrics.converted_customers_count !== 'number'
    || typeof data.metrics.whatsapp_conversations_count !== 'number'
  ) {
    throw new Error('PAYLOAD_STALE');
  }

  const confirmedOrders = Number(data.metrics.confirmed_orders_count ?? 0);
  const confirmedRev = Number(data.metrics.confirmed_revenue ?? 0);

  return {
    agent_online: Boolean(data.agent_online),
    whatsapp_connected: Boolean(data.whatsapp_connected),
    whatsapp_qrcode: data.whatsapp_qrcode ?? null,
    connectivity_state: data.connectivity_state ?? (data.whatsapp_connected ? 'CONNECTED' : 'DISCONNECTED'),
    state_revision: data.state_revision ?? 0,
    qr_updated_at: data.qr_updated_at ?? null,
    qr_stale: Boolean(data.qr_stale),
    last_message_at: data.last_message_at,
    metrics: {
      requires_attention_count: Number(data.metrics.requires_attention_count ?? 0),
      hot_leads_count: Number(data.metrics.hot_leads_count ?? 0),
      ai_handling_count: Number(data.metrics.ai_handling_count ?? 0),
      resolved_today_count: Number(data.metrics.resolved_today_count ?? 0),
      converted_customers_count: Number(data.metrics.converted_customers_count),
      whatsapp_conversations_count: Number(data.metrics.whatsapp_conversations_count),
      confirmed_orders_count: confirmedOrders,
      orders_today_count: Number(data.metrics.orders_today_count ?? 0),
      confirmed_revenue: confirmedRev,
      revenue_today: data.metrics.revenue_today !== undefined && data.metrics.revenue_today !== null
        ? Number(data.metrics.revenue_today)
        : undefined,
      average_order_value: confirmedOrders > 0
        ? (data.metrics.average_order_value !== undefined && data.metrics.average_order_value !== null
            ? Number(data.metrics.average_order_value)
            : Math.round((confirmedRev / confirmedOrders) * 100) / 100)
        : null,
      trend_percentage: data.metrics.trend_percentage !== undefined && data.metrics.trend_percentage !== null
        ? Number(data.metrics.trend_percentage)
        : null,
    },
    performance_weekly: {
      conversations_count: Number(data.performance_weekly?.conversations_count ?? 0),
      hot_leads_count: Number(data.performance_weekly?.hot_leads_count ?? 0),
      resolved_count: Number(data.performance_weekly?.resolved_count ?? 0),
      orders_count: Number(data.performance_weekly?.orders_count ?? 0),
      revenue: Number(data.performance_weekly?.revenue ?? 0),
    },
    orders_daily: (data.orders_daily ?? []).map((p) => ({
      day: p.day,
      orders: Number(p.orders ?? 0),
      revenue: Number(p.revenue ?? 0),
    })),
    customers_count: Number(data.customers_count ?? 0),
    urgent_conversations: (data.urgent_conversations ?? []).map((c) => ({
      id: c.id,
      channel: c.channel ?? 'WHATSAPP',
      providerExternalId: c.provider_external_id ?? null,
      customerName: c.customer_name?.trim() || (c.channel === 'INSTAGRAM' ? '' : c.phone || ''),
      phone: c.channel === 'INSTAGRAM' ? null : c.phone,
      lastMessageContent: c.last_message_content || '',
      classification: c.classification,
      updatedAt: c.updated_at,
    })),
  };
}

/**
 * O1 / O2 : Zéro bouton Actualiser, réactivité par événements SSE debouncés (500 ms)
 */
export function useDashboardRealtime(sellerId: string | null, generation?: number) {
  const qc = useQueryClient();

  // Keep subscriptions tied to the seller, not to a callback recreated on each
  // render. onopen invalidates queries, so an unstable dependency reconnects forever.
  useEffect(() => {
    if (!sellerId || typeof window === 'undefined') return;

    const session = authStorage.getSessionSnapshot();
    const refreshes = createRefreshQueue(async () => {
      if (!authStorage.isCurrentSession(session)) return;
      await Promise.all([
        refreshQueriesAfterCurrentFetch(qc, ['dashboard', 'overview', sellerId, generation]),
        refreshQueriesAfterCurrentFetch(qc, ['conversations', 'recent-overview', sellerId, generation]),
      ]);
    }, 500);
    const invalidate = () => {
      if (authStorage.isCurrentSession(session)) void refreshes.request().catch(() => {});
    };

    const stopConversations = subscribeToEventStream(conversationStreamUrl(), {
      gracePeriodMs: 0,
      // Redis replay is bounded; every connection reconciles authoritative data.
      onOpen: invalidate,
      events: {
        'order.created': invalidate,
        'order.updated': invalidate,
        conversation: invalidate,
        message: invalidate,
      },
    });

    return () => {
      refreshes.dispose();
      stopConversations();
    };
  }, [sellerId, generation, qc]);
}

export function useDashboardOverview() {
  const { sellerId, generation } = useAuthSession();

  const { data, isLoading, isError, error, refetch } = useQuery<DashboardOverview, Error>({
    queryKey: ['dashboard', 'overview', sellerId, generation],
    queryFn: ({ signal }) => fetchDashboardOverview(sellerId!, signal),
    enabled: !!sellerId,
    staleTime: 30_000,
    refetchOnWindowFocus: true,
    // Filet de sécurité basse fréquence (5 min) en cas d'onglet en veille ou proxy coupant le SSE
    refetchInterval: 300_000,
    // Inherit the shared retry policy (Axios already handles HTTP 429 reads).
    // O3 : AUCUN placeholderData fabriqué — pendant le chargement, skeletons réels
  });

  return {
    dashboardOverview: data ?? null,
    isLoading: isLoading && !!sellerId,
    isError: isError || !sellerId,
    error,
    refetch,
  };
}
