import { useRef } from 'react';
import { useQuery, keepPreviousData } from '@tanstack/react-query';
import api, { authStorage } from '@/lib/api';
import type { WhatsAppConnectivityState } from '@/lib/whatsappConnectivity';
import { useWhatsAppEventStream } from '@/hooks/useWhatsAppEventStream';

export interface UrgentConversationSummary {
  id: string;
  customerName: string;
  phone: string;
  lastMessageContent: string;
  classification: string;
  updatedAt: string;
}

export interface MetricSummary {
  requiresAttentionCount: number;
  hotLeadsCount: number;
  aiHandlingCount: number;
  resolvedTodayCount: number;
  ordersTodayCount: number;
  revenueToday: number;
}

export interface PerformanceWeeklySummary {
  conversationsCount: number;
  hotLeadsCount: number;
  resolvedCount: number;
  ordersCount: number;
  revenue: number;
}

export interface DashboardSummary {
  agentOnline: boolean;
  whatsappConnected: boolean;
  whatsappQrcode: string | null;
  connectivityState: WhatsAppConnectivityState;
  stateRevision: number;
  qrUpdatedAt: string | null;
  qrStale: boolean;
  lastMessageAt: string | null;
  metrics: MetricSummary;
  performanceWeekly: PerformanceWeeklySummary;
  urgentConversations: UrgentConversationSummary[];
}

export interface UrgentConversationApi {
  id: string;
  customer_name: string | null;
  phone: string;
  last_message_content: string | null;
  classification: string;
  updated_at: string;
}

export interface MetricSummaryApi {
  requires_attention_count: number;
  hot_leads_count: number;
  ai_handling_count: number;
  resolved_today_count: number;
  orders_today_count?: number;
  revenue_today?: number;
}

export interface PerformanceWeeklySummaryApi {
  conversations_count: number;
  hot_leads_count: number;
  resolved_count: number;
  orders_count?: number;
  revenue?: number;
}

export interface DashboardOverviewApiResponse {
  agent_online: boolean;
  whatsapp_connected: boolean;
  whatsapp_qrcode?: string | null;
  connectivity_state?: WhatsAppConnectivityState;
  state_revision?: number;
  qr_updated_at?: string | null;
  qr_stale?: boolean;
  last_message_at: string | null;
  metrics: MetricSummaryApi;
  performance_weekly?: PerformanceWeeklySummaryApi;
  urgent_conversations: UrgentConversationApi[];
}

const DEFAULT_DASHBOARD_SUMMARY: DashboardSummary = {
  agentOnline: false,
  whatsappConnected: false,
  whatsappQrcode: null,
  connectivityState: 'DISCONNECTED',
  stateRevision: 0,
  qrUpdatedAt: null,
  qrStale: false,
  lastMessageAt: new Date().toISOString(),
  metrics: {
    requiresAttentionCount: 0,
    hotLeadsCount: 0,
    aiHandlingCount: 0,
    resolvedTodayCount: 0,
    ordersTodayCount: 0,
    revenueToday: 0,
  },
  performanceWeekly: {
    conversationsCount: 0,
    hotLeadsCount: 0,
    resolvedCount: 0,
    ordersCount: 0,
    revenue: 0,
  },
  urgentConversations: [],
};

async function fetchDashboardOverview(merchantId: string): Promise<DashboardSummary> {
  const response = await api.get<DashboardOverviewApiResponse>('/api/v1/dashboard/overview', {
    baseURL: process.env.NEXT_PUBLIC_AI_API_URL ?? 'http://localhost:8001',
    params: { merchant_id: merchantId },
  });

  const data = response.data;

  return {
    agentOnline: data.agent_online,
    whatsappConnected: data.whatsapp_connected,
    whatsappQrcode: data.whatsapp_qrcode ?? null,
    connectivityState: data.connectivity_state ?? (data.whatsapp_connected ? 'CONNECTED' : 'DISCONNECTED'),
    stateRevision: data.state_revision ?? 0,
    qrUpdatedAt: data.qr_updated_at ?? null,
    qrStale: data.qr_stale ?? false,
    lastMessageAt: data.last_message_at,
    metrics: {
      requiresAttentionCount: data.metrics.requires_attention_count,
      hotLeadsCount: data.metrics.hot_leads_count,
      aiHandlingCount: data.metrics.ai_handling_count,
      resolvedTodayCount: data.metrics.resolved_today_count,
      ordersTodayCount: data.metrics.orders_today_count ?? 0,
      revenueToday: Number(data.metrics.revenue_today ?? 0),
    },
    performanceWeekly: {
      conversationsCount: data.performance_weekly?.conversations_count ?? 0,
      hotLeadsCount: data.performance_weekly?.hot_leads_count ?? 0,
      resolvedCount: data.performance_weekly?.resolved_count ?? 0,
      ordersCount: data.performance_weekly?.orders_count ?? 0,
      revenue: Number(data.performance_weekly?.revenue ?? 0),
    },
    urgentConversations: (data.urgent_conversations ?? []).map((c) => ({
      id: c.id,
      customerName: c.customer_name || c.phone || 'Client Inconnu',
      phone: c.phone,
      lastMessageContent: c.last_message_content || '',
      classification: c.classification,
      updatedAt: c.updated_at,
    })),
  };
}

const CONNECTED_POLL_INTERVAL_MS = 60_000;
const DISCONNECTED_POLL_INTERVAL_MS = 5_000;

export function useDashboardOverview() {
  const sellerId = authStorage.getSellerId();
  const lastQrRef = useRef<string | null>(null);

  useWhatsAppEventStream();

  const { data, isLoading, isError, error, refetch } = useQuery<DashboardSummary, Error>({
    queryKey: ['dashboard', 'overview', sellerId],
    queryFn: () => fetchDashboardOverview(sellerId!),
    enabled: !!sellerId,
    placeholderData: keepPreviousData,
    refetchInterval: (query) => {
      const connected = query.state.data?.whatsappConnected ?? false;
      return connected ? CONNECTED_POLL_INTERVAL_MS : DISCONNECTED_POLL_INTERVAL_MS;
    },
    refetchOnWindowFocus: true,
    retry: 1,
  });

  const base = data ?? DEFAULT_DASHBOARD_SUMMARY;

  if (base.whatsappQrcode) {
    lastQrRef.current = base.whatsappQrcode;
  }

  const dashboardSummary: DashboardSummary = {
    ...base,
    whatsappQrcode: base.whatsappQrcode ?? lastQrRef.current,
  };

  return {
    dashboardSummary,
    isLoading: isLoading && !!sellerId,
    isError: isError || !sellerId,
    error,
    refetch,
  };
}
