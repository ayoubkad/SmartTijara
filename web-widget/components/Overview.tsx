'use client';

import { PageHeader, Table, Badge } from '@/components/ui/commerce';
import { Skeleton } from '@/components/ui/skeleton';
import { useI18n } from '@/lib/i18n';
import React, { useEffect, useMemo, useState } from 'react';
import { ConversationStatusBadge } from '@/components/ConversationStatusBadge';
import Link from 'next/link';
import {
  AlertTriangle,
  ArrowUpRight,
  Bot,
  Calendar,
  ChevronRight,
  Flame,
  Info,
  Instagram,
  MessageCircle,
  MessageSquare,
  Plus,
  ShoppingBag,
} from 'lucide-react';
import { useQuery } from '@tanstack/react-query';
import { useDashboardOverview } from '@/hooks/useDashboardOverview';
import { StatsBar } from '@/components/overview/StatsBar';
import { OrdersChart } from '@/components/overview/OrdersChart';
import {
  computeOverviewPeriodData,
  shiftDayKey,
  toCasablancaDayKey,
  type DateRangeKey,
} from '@/components/overview/periodMetrics';
import api, {
  authStorage,
  listConversations,
  listOrders,
  type ConversationSummary,
  type OrderDTO,
  type PageResponse,
} from '@/lib/api';
import type { InstagramIntegration } from '@/lib/instagramIntegration';
import { fetchSellerProfile, getCachedSellerProfile, PROFILE_REFRESH_EVENT, type ProfileRefreshDetail } from '@/lib/sellerProfile';
import { maskPhone } from '@/lib/phone';
import { formatRelativeTime } from '@/lib/formatRelativeTime';
import { formatMoroccanPhone } from '@/app/dashboard/orders/orderUtils';
import { CustomerAvatar } from '@/app/dashboard/customers/components/CustomerAvatar';
import { useWhatsAppStatus } from '@/hooks/useWhatsAppStatus';
import { getConnectivityLabel } from '@/lib/whatsappConnectivity';
import { useAuthSession } from '@/hooks/useAuthSession';

interface Product {
  id: string;
  name: string;
  price: number;
  stockQuantity: number;
  coverImageUrl?: string;
  description?: string;
  category?: string;
}

const DEFAULT_METRICS = {
  requires_attention_count: 0,
  hot_leads_count: 0,
  ai_handling_count: 0,
  resolved_today_count: 0,
  converted_customers_count: 0,
  whatsapp_conversations_count: 0,
  confirmed_orders_count: 0,
  orders_today_count: 0,
  confirmed_revenue: 0,
  revenue_today: 0,
  average_order_value: null,
  trend_percentage: null,
};

export default function Overview() {
  const { t, locale, formatNumber, formatCurrency } = useI18n();
  const session = useAuthSession();
  const { sellerId, generation } = session;
  const { whatsappStatus, isLoading: isWhatsAppLoading, isError: isWhatsAppError } = useWhatsAppStatus();
  const cachedProfile = typeof getCachedSellerProfile === 'function' ? getCachedSellerProfile() : null;
  const [selectedPeriod, setSelectedPeriod] = useState<DateRangeKey>('7d');
  const [customStart, setCustomStart] = useState<string>(() => shiftDayKey(toCasablancaDayKey(new Date()), -6));
  const [customEnd, setCustomEnd] = useState<string>(() => toCasablancaDayKey(new Date()));
  const [sellerDisplayName, setSellerDisplayName] = useState<string | null>(cachedProfile?.name ?? null);
  const [channelAiState, setChannelAiState] = useState<{ whatsappAiEnabled: boolean; instagramAiEnabled: boolean }>({
    whatsappAiEnabled: cachedProfile?.whatsappAiEnabled ?? true,
    instagramAiEnabled: cachedProfile?.instagramAiEnabled ?? true,
  });

  useEffect(() => {
    const controller = typeof AbortController !== 'undefined' ? new AbortController() : null;
    void fetchSellerProfile(false, controller ? { signal: controller.signal } : {})
      .then((profile) => {
        if (controller?.signal.aborted || !profile) return;
        if (typeof authStorage?.isCurrentSession === 'function' && !authStorage.isCurrentSession(session)) return;
        if (profile.name) setSellerDisplayName(profile.name);
        setChannelAiState({
          whatsappAiEnabled: profile.whatsappAiEnabled ?? true,
          instagramAiEnabled: profile.instagramAiEnabled ?? true,
        });
      })
      .catch(() => {});

    if (typeof window === 'undefined' || typeof window.addEventListener !== 'function') {
      return () => controller?.abort();
    }
    const onProfileRefresh = (event: Event) => {
      const refresh = (event as CustomEvent<ProfileRefreshDetail>).detail;
      if (!refresh?.profile || refresh.generation !== generation || refresh.sellerId !== sellerId) return;
      if (refresh.profile.name) setSellerDisplayName(refresh.profile.name);
      setChannelAiState({
        whatsappAiEnabled: refresh.profile.whatsappAiEnabled ?? true,
        instagramAiEnabled: refresh.profile.instagramAiEnabled ?? true,
      });
    };
    window.addEventListener(PROFILE_REFRESH_EVENT, onProfileRefresh);
    return () => {
      controller?.abort();
      window.removeEventListener(PROFILE_REFRESH_EVENT, onProfileRefresh);
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [sellerId, generation]);

  const { data: instagramData } = useQuery<InstagramIntegration | null>({
    queryKey: ['settings', 'instagram', sellerId, generation],
    queryFn: async ({ signal }) => {
      if (typeof api?.get !== 'function') return null;
      return (await api.get<InstagramIntegration>('/api/integrations/instagram', { signal })).data;
    },
    staleTime: 5_000,
    enabled: !!sellerId,
  });
  const isInstagramConnected = instagramData?.status === 'CONNECTED';

  const {
    dashboardOverview,
    isLoading: isOverviewLoading,
    isError: isOverviewError,
    refetch: refetchOverview,
  } = useDashboardOverview();

  const {
    data: recentConversationsData,
    isLoading: isConversationsLoading,
    isError: isConversationsError,
    refetch: refetchConversations,
  } = useQuery<PageResponse<ConversationSummary>>({
    queryKey: ['conversations', 'recent-overview', sellerId, generation],
    queryFn: () => listConversations('ALL', 0, 5),
    placeholderData: (prev) => prev,
    staleTime: 30_000,
    enabled: !!sellerId,
  });

  const {
    data: productsData,
    isLoading: isProductsLoading,
    isError: isProductsError,
    refetch: refetchProducts,
  } = useQuery<PageResponse<Product>>({
    queryKey: ['products', 'top-overview', sellerId, generation],
    queryFn: async ({ signal }) => {
      const res = await api.get<PageResponse<Product>>('/api/products', {
        params: { page: 0, size: 5 },
        signal,
      });
      return res.data;
    },
    placeholderData: (prev) => prev,
    staleTime: 60_000,
    enabled: !!sellerId,
  });

  const products = useMemo(() => productsData?.content ?? [], [productsData]);
  const recentConversations = useMemo(
    () => recentConversationsData?.content ?? [],
    [recentConversationsData],
  );

  // Fetch merchant orders so 30d, custom date ranges, and previous-window deltas use real order history
  const { data: merchantOrdersData } = useQuery<OrderDTO[]>({
    queryKey: ['orders', 'overview-history', sellerId, generation],
    queryFn: async () => {
      if (typeof listOrders !== 'function') return [];
      const firstPage = await listOrders(0, 100);
      const collected = [...(firstPage?.content ?? [])];
      const totalPages = Math.min(firstPage?.totalPages ?? 1, 5);
      for (let p = 1; p < totalPages; p += 1) {
        const nextPage = await listOrders(p, 100);
        if (nextPage?.content?.length) collected.push(...nextPage.content);
      }
      return collected;
    },
    staleTime: 30_000,
    enabled: Boolean(sellerId),
  });

  const metrics = dashboardOverview?.metrics ?? DEFAULT_METRICS;
  const customersCount = dashboardOverview?.customers_count ?? 0;

  const periodComputed = useMemo(
    () =>
      computeOverviewPeriodData({
        selection: {
          period: selectedPeriod,
          customStart,
          customEnd,
        },
        metrics,
        performanceWeekly: dashboardOverview?.performance_weekly ?? null,
        ordersDaily: dashboardOverview?.orders_daily ?? [],
        merchantOrders: merchantOrdersData ?? null,
      }),
    [
      selectedPeriod,
      customStart,
      customEnd,
      metrics,
      dashboardOverview?.performance_weekly,
      dashboardOverview?.orders_daily,
      merchantOrdersData,
    ],
  );

  const ordersDaily = periodComputed.dailyPoints;

  const formatShortDay = (dayKey: string) => {
    const d = new Date(`${dayKey}T12:00:00Z`);
    if (!Number.isFinite(d.getTime())) return dayKey;
    return new Intl.DateTimeFormat(locale === 'ar' ? 'ar-MA' : 'fr-MA', {
      day: 'numeric',
      month: 'short',
      timeZone: 'Africa/Casablanca',
    }).format(d);
  };

  const periodSubtitle = useMemo(() => {
    const startFormatted = formatShortDay(periodComputed.startDay);
    const endFormatted = formatShortDay(periodComputed.endDay);
    if (selectedPeriod === 'today') {
      return t('overview.period.summary.today', { date: endFormatted });
    }
    if (selectedPeriod === '7d') {
      return t('overview.period.summary.7d', { start: startFormatted, end: endFormatted });
    }
    if (selectedPeriod === '30d') {
      return t('overview.period.summary.30d', { start: startFormatted, end: endFormatted });
    }
    return t('overview.period.summary.custom', { start: startFormatted, end: endFormatted });
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [selectedPeriod, periodComputed.startDay, periodComputed.endDay, locale, t]);

  const periodWindowShort = useMemo(() => {
    const startFormatted = formatShortDay(periodComputed.startDay);
    const endFormatted = formatShortDay(periodComputed.endDay);
    if (selectedPeriod === 'today') {
      return `${t('overview.period.today')} (${endFormatted})`;
    }
    return `${startFormatted} – ${endFormatted}`;
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [selectedPeriod, periodComputed.startDay, periodComputed.endDay, locale, t]);

  const greetingTitle = sellerDisplayName
    ? t('overview.greeting', { name: sellerDisplayName.split(' ')[0] })
    : t('overview.title');

  const resolveCustomerLabel = (conv: ConversationSummary) => {
    if (conv.customerName?.trim()) return <bdi>{conv.customerName.trim()}</bdi>;
    if (conv.channel === 'INSTAGRAM') {
      return conv.instagramUsername ? (
        <span dir="ltr" className="inline-block">@{conv.instagramUsername}</span>
      ) : (
        t('overview.instagramCustomer')
      );
    }
    return conv.customerPhone ? <bdi>{t('customers.identity.phone', { digits: conv.customerPhone.slice(-4) })}</bdi> : t('overview.customer');
  };

  return (
    <div className="ui-page commerce-overview text-foreground">
      {/* ─── Greeting + Channel Pills + Period Selector + Primary CTA ─────── */}
      <div className="flex flex-col gap-4">
        <PageHeader
          title={greetingTitle}
          description={t('overview.description')}
          status={
            <div className="flex flex-wrap items-center gap-2">
              <Link href="/dashboard/settings#whatsapp-integration">
                {whatsappStatus.whatsappConnected && !isWhatsAppLoading && !isWhatsAppError ? (
                  <span className="inline-flex items-center gap-1.5 rounded-full border border-emerald-200/80 bg-emerald-50 px-2.5 py-0.5 text-xs font-medium text-emerald-700 hover:bg-emerald-100/70 dark:border-emerald-500/25 dark:bg-emerald-500/15 dark:text-emerald-300 transition-colors">
                    <span aria-hidden="true" className="h-1.5 w-1.5 shrink-0 rounded-full bg-emerald-500" />
                    {t('overview.whatsappConnected')}
                  </span>
                ) : (
                  <Badge tone={isWhatsAppLoading || isWhatsAppError || whatsappStatus.connectivityState === 'DISCONNECTED_MANUAL' ? 'neutral' : 'warning'}>
                    {whatsappStatus.connectivityState === 'DISCONNECTED_MANUAL' ? <Info className="h-3.5 w-3.5 rtl:rotate-180" aria-hidden="true" /> : <AlertTriangle className="h-3.5 w-3.5 rtl:rotate-180" aria-hidden="true" />}
                    {isWhatsAppLoading ? t('overview.whatsappChecking') : isWhatsAppError ? t('overview.whatsappUnavailable') : getConnectivityLabel(whatsappStatus.connectivityState, t)}
                  </Badge>
                )}
              </Link>
              {isInstagramConnected && (
                <Link href="/dashboard/settings#instagram-integration">
                  <span className="inline-flex items-center gap-1.5 rounded-full border border-emerald-200/80 bg-emerald-50 px-2.5 py-0.5 text-xs font-medium text-emerald-700 hover:bg-emerald-100/70 dark:border-emerald-500/25 dark:bg-emerald-500/15 dark:text-emerald-300 transition-colors">
                    <Instagram className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
                    {t('overview.instagramConnected')}
                  </span>
                </Link>
              )}
            </div>
          }
          actions={
            <Link href="/dashboard/products?action=new" className="btn-brand">
              <Plus className="h-4 w-4" />
              {t('overview.newProduct')}
            </Link>
          }
        />

        {/* Period Toolbar */}
        <div className="flex flex-wrap items-center justify-between gap-3">
          <div className="flex flex-wrap items-center gap-2.5">
            <div
              role="group"
              aria-label={t('overview.period.label')}
              className="inline-flex items-center gap-1 rounded-lg border border-border bg-card p-1 shadow-2xs"
            >
              <Calendar className="ms-2 me-1 h-3.5 w-3.5 text-muted-foreground" aria-hidden="true" />
              {(
                [
                  { id: 'today', label: t('overview.period.today') },
                  { id: '7d', label: t('overview.period.7d') },
                  { id: '30d', label: t('overview.period.30d') },
                  { id: 'custom', label: t('overview.period.custom') },
                ] as const
              ).map((p) => (
                <button
                  key={p.id}
                  type="button"
                  aria-pressed={selectedPeriod === p.id}
                  onClick={() => setSelectedPeriod(p.id)}
                  className={`rounded-md px-2.5 py-1 text-xs font-medium transition-colors ${
                    selectedPeriod === p.id
                      ? 'bg-accent text-accent-foreground font-semibold'
                      : 'text-muted-foreground hover:bg-muted hover:text-foreground'
                  }`}
                >
                  {p.label}
                </button>
              ))}
            </div>

            {selectedPeriod === 'custom' && (
              <div className="flex flex-wrap items-center gap-2 rounded-lg border border-border bg-card px-2.5 py-1 text-xs">
                <label className="inline-flex items-center gap-1.5 text-muted-foreground">
                  <span>{t('overview.period.customFrom')}</span>
                  <input
                    type="date"
                    dir="ltr"
                    value={customStart}
                    max={customEnd}
                    onChange={(e) => setCustomStart(e.target.value)}
                    aria-label={t('overview.period.customFrom')}
                    className="rounded border border-border bg-background px-2 py-0.5 font-mono text-xs text-foreground tabular-nums focus:outline-none focus:ring-1 focus:ring-ring"
                  />
                </label>
                <label className="inline-flex items-center gap-1.5 text-muted-foreground">
                  <span>{t('overview.period.customTo')}</span>
                  <input
                    type="date"
                    dir="ltr"
                    value={customEnd}
                    min={customStart}
                    onChange={(e) => setCustomEnd(e.target.value)}
                    aria-label={t('overview.period.customTo')}
                    className="rounded border border-border bg-background px-2 py-0.5 font-mono text-xs text-foreground tabular-nums focus:outline-none focus:ring-1 focus:ring-ring"
                  />
                </label>
              </div>
            )}
          </div>
          <p className="text-xs text-muted-foreground">
            <bdi>{periodSubtitle}</bdi> · {t('overview.comparedToPrevious')}
          </p>
        </div>
      </div>

      {/* ─── Error Banner ────────────────────────────────────────────────── */}
      {isOverviewError && (
        <div
          role="alert"
          className="flex items-center justify-between gap-4 rounded-xl border border-destructive/30 bg-destructive/10 p-4 text-sm text-destructive"
        >
          <div className="flex items-center gap-2.5">
            <AlertTriangle className="h-5 w-5 shrink-0" />
            <span>{t('overview.loadError')}</span>
          </div>
          <button
            type="button"
            onClick={() => void refetchOverview()}
            className="shrink-0 rounded-lg border border-destructive/30 px-3 py-1.5 text-xs font-semibold hover:bg-destructive/15 transition-colors"
          >
            {t('common.retry')}
          </button>
        </div>
      )}

      {/* ─── 1. Hero KPI + Secondary KPIs + Needs Attention ──────────────── */}
      <StatsBar
        metrics={metrics}
        customersCount={customersCount}
        ordersDaily={ordersDaily}
        periodRevenue={periodComputed.periodRevenue}
        periodOrdersCount={periodComputed.periodOrdersCount}
        periodAverageOrderValue={periodComputed.periodAverageOrderValue}
        revenueDelta={periodComputed.revenueDelta}
        ordersDelta={periodComputed.ordersDelta}
        periodWindowLabel={periodWindowShort}
        loading={isOverviewLoading && !dashboardOverview}
        unavailable={!dashboardOverview && !isOverviewLoading}
      />

      {/* ─── 2. Orders Chart + Right-Column Live Activity Feed ───────────── */}
      <section aria-label={t('overview.analytics')} className="commerce-overview-grid">
        <div>
          <OrdersChart
            data={ordersDaily}
            loading={isOverviewLoading && !dashboardOverview}
            unavailable={!dashboardOverview && !isOverviewLoading}
            trend={periodComputed.ordersDelta}
            periodSubtitle={periodSubtitle}
            periodWindowLabel={periodWindowShort}
          />
        </div>

        {/* Live Activity Feed */}
        <section className="ui-card flex flex-col justify-between p-5" aria-labelledby="activity-feed-title">
          <div>
            <div className="flex items-center justify-between gap-2 mb-4">
              <div>
                <h2 id="activity-feed-title" className="text-base font-semibold text-foreground">
                  {t('overview.liveFeed')}
                </h2>
                <p className="mt-0.5 text-xs text-muted-foreground">{t('overview.liveFeedHint')}</p>
              </div>
              <span aria-hidden="true" className="h-2 w-2 rounded-full bg-emerald-500 animate-pulse-soft" />
            </div>

            {(!sellerId || (isConversationsLoading && !recentConversationsData)) ? (
              <div className="space-y-3">
                {[0, 1, 2, 3].map((idx) => (
                  <div key={idx} className="flex items-center gap-3 py-1.5">
                    <Skeleton className="h-8 w-8 rounded-lg shrink-0" />
                    <div className="flex-1 space-y-1.5">
                      <Skeleton className="h-3.5 w-32 rounded" />
                      <Skeleton className="h-3 w-24 rounded" />
                    </div>
                  </div>
                ))}
              </div>
            ) : recentConversations.length === 0 ? (
              <p className="py-10 text-center text-xs text-muted-foreground">{t('overview.feedEmpty')}</p>
            ) : (
              <ul className="divide-y divide-border/70">
                {recentConversations.slice(0, 4).map((conv) => {
                  const isIg = conv.channel === 'INSTAGRAM';
                  const isUrgent = conv.status === 'REQUIRES_ATTENTION';
                  const isLead = conv.status === 'HOT_LEAD';
                  const eventDesc = isUrgent
                    ? t('overview.feedCustomerWaiting')
                    : isLead
                      ? t('overview.feedHotLead')
                      : t('overview.feedAiActive');
                  return (
                    <li key={`feed-${conv.id}`} className="py-2.5 first:pt-0 last:pb-0">
                      <Link
                        href={`/dashboard/customers?channel=${isIg ? 'INSTAGRAM' : 'WHATSAPP'}&selected=${encodeURIComponent(conv.id)}`}
                        className="group flex items-start gap-3 rounded-lg p-1.5 -mx-1.5 hover:bg-muted/60 transition-colors"
                      >
                        <span
                          className={`mt-0.5 flex h-8 w-8 shrink-0 items-center justify-center rounded-lg border ${
                            isUrgent
                              ? 'border-rose-500/20 bg-rose-500/10 text-rose-600 dark:text-rose-400'
                              : isLead
                                ? 'border-amber-500/20 bg-amber-500/10 text-amber-600 dark:text-amber-400'
                                : 'border-emerald-500/20 bg-emerald-500/10 text-emerald-600 dark:text-emerald-400'
                          }`}
                        >
                          {isUrgent ? (
                            <AlertTriangle className="h-4 w-4" aria-hidden="true" />
                          ) : isLead ? (
                            <Flame className="h-4 w-4" aria-hidden="true" />
                          ) : (
                            <Bot className="h-4 w-4" aria-hidden="true" />
                          )}
                        </span>
                        <div className="min-w-0 flex-1">
                          <div className="flex items-center justify-between gap-2">
                            <span className="truncate text-xs font-semibold text-foreground group-hover:text-primary transition-colors">
                              {resolveCustomerLabel(conv)}
                            </span>
                            <span className="shrink-0 text-xs tabular-nums text-muted-foreground">
                              {formatRelativeTime(conv.lastActivity)}
                            </span>
                          </div>
                          <div className="mt-0.5 flex items-center gap-1.5 text-xs text-muted-foreground">
                            {isIg ? (
                              <Instagram className="h-3 w-3 shrink-0" aria-hidden="true" />
                            ) : (
                              <MessageCircle className="h-3 w-3 shrink-0" aria-hidden="true" />
                            )}
                            <span className="truncate">{eventDesc}</span>
                          </div>
                        </div>
                      </Link>
                    </li>
                  );
                })}
              </ul>
            )}
          </div>

          <Link href="/dashboard/customers" className="commerce-panel-link border-t border-border mt-4 pt-3">
            <span>{t('overview.openConversations')}</span>
            <ArrowUpRight className="h-4 w-4 rtl:rotate-180" aria-hidden="true" />
          </Link>
        </section>
      </section>

      {/* ─── 3. Recent Conversations Table + Catalog Preview ──────────────── */}
      <section aria-label={t('overview.operations')} className="commerce-overview-grid">
        <div className="ui-card flex flex-col justify-between p-5">
          <div>
            <div className="mb-4 flex items-center justify-between">
              <div>
                <h2 className="text-base font-semibold text-foreground">{t('overview.recent')}</h2>
                <p className="mt-0.5 text-xs text-muted-foreground">{t('overview.recentDescription')}</p>
              </div>
              <Link
                href="/dashboard/customers"
                className="inline-flex items-center gap-1 text-xs font-semibold text-primary hover:underline"
              >
                <span>{t('overview.viewAll')}</span>
                <ChevronRight className="h-3.5 w-3.5 rtl:rotate-180" />
              </Link>
            </div>

            <div className="overflow-x-auto">
              <Table>
                <thead>
                  <tr className="border-y border-border bg-muted/60 text-xs font-semibold uppercase tracking-wider text-muted-foreground">
                    <th scope="col" className="!bg-transparent py-3 px-3 text-start">{t('overview.customer')}</th>
                    <th scope="col" className="!bg-transparent py-3 px-3 text-start">{t('overview.lastMessage')}</th>
                    <th scope="col" className="!bg-transparent py-3 px-3 text-start">{t('overview.lastActivity')}</th>
                    <th scope="col" className="!bg-transparent py-3 px-3 text-end">{t('overview.status')}</th>
                  </tr>
                </thead>
                <tbody className="divide-y divide-border/60">
                  {(!sellerId || (isConversationsLoading && !recentConversationsData)) ? (
                    [0, 1, 2, 3].map((i) => (
                      <tr key={i}>
                        <td className="py-3 px-3">
                          <div className="flex items-center gap-2.5">
                            <Skeleton className="h-8 w-8 rounded-full" />
                            <Skeleton className="h-4 w-28 rounded-md" />
                          </div>
                        </td>
                        <td className="py-3 px-3"><Skeleton className="h-3.5 w-44 rounded-md" /></td>
                        <td className="py-3 px-3"><Skeleton className="h-3 w-16 rounded-md" /></td>
                        <td className="py-3 px-3 text-end"><Skeleton className="ms-auto h-5 w-20 rounded-full" /></td>
                      </tr>
                    ))
                  ) : isConversationsError && recentConversations.length === 0 ? (
                    <tr>
                      <td colSpan={4} className="py-8 text-center">
                        <p role="status" className="text-sm text-muted-foreground">{t('overview.conversationsUnavailable')}</p>
                        <button type="button" className="ui-button ui-button--secondary mt-3" onClick={() => void refetchConversations()}>
                          {t('common.retry')}
                        </button>
                      </td>
                    </tr>
                  ) : recentConversations.length === 0 ? (
                    <tr>
                      <td colSpan={4} className="py-10 text-center text-muted-foreground">
                        <div className="flex flex-col items-center justify-center gap-2">
                          <MessageSquare className="h-8 w-8 opacity-40" />
                          <p className="text-sm font-medium text-foreground">{t('overview.noConversations')}</p>
                          <p className="text-xs text-muted-foreground">{t('overview.noConversationsHelp')}</p>
                        </div>
                      </td>
                    </tr>
                  ) : (
                    recentConversations.map((conv) => {
                      const isIg = conv.channel === 'INSTAGRAM';
                      const convHref = `/dashboard/customers?channel=${isIg ? 'INSTAGRAM' : 'WHATSAPP'}&selected=${encodeURIComponent(conv.id)}`;
                      return (
                        <tr key={conv.id} className="group hover:bg-muted/50 transition-colors">
                          <td className="py-3 px-3">
                            <Link href={convHref} className="flex items-center gap-3">
                              <CustomerAvatar
                                name={conv.customerName}
                                phone={isIg ? null : conv.customerPhone}
                                avatarUrl={conv.customerAvatarUrl}
                                size="md"
                              />
                              <div className="min-w-0">
                                <div className="font-semibold text-foreground group-hover:text-primary transition-colors text-start">
                                  {resolveCustomerLabel(conv)}
                                </div>
                                <div className="mt-0.5 inline-flex items-center gap-1 text-[13.5px] text-[var(--text-secondary)]">
                                  {isIg ? (
                                    <Instagram className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
                                  ) : (
                                    <MessageCircle className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
                                  )}
                                  {isIg ? (
                                    <span dir="ltr" className="font-mono tabular-nums [unicode-bidi:isolate]">
                                      {conv.instagramUsername ? `@${conv.instagramUsername}` : 'Instagram'}
                                    </span>
                                  ) : formatMoroccanPhone(conv.customerPhone) ? (
                                    <bdi dir="ltr" className="font-mono tabular-nums [unicode-bidi:isolate]">
                                      {formatMoroccanPhone(conv.customerPhone)}
                                    </bdi>
                                  ) : (
                                    <span>{t('overview.noPhone')}</span>
                                  )}
                                </div>
                              </div>
                            </Link>
                          </td>

                          <td className="py-3 px-3 max-w-[220px]">
                            <p dir="auto" className="truncate text-sm text-[var(--text-secondary)] font-medium">
                              {conv.lastMessage || (isIg ? t('overview.newInstagram') : t('overview.newWhatsapp'))}
                            </p>
                          </td>

                          <td className="py-3 px-3">
                            <span className="text-[13.5px] text-[var(--text-secondary)] tabular-nums">
                              {formatRelativeTime(conv.lastActivity)}
                            </span>
                          </td>

                          <td className="py-3 px-3 text-end">
                            <div className="inline-flex items-center justify-end gap-2">
                              <ConversationStatusBadge
                                status={conv.status}
                                isChannelAiPaused={isIg ? !channelAiState.instagramAiEnabled : !channelAiState.whatsappAiEnabled}
                              />
                              <Link
                                href={convHref}
                                className="opacity-0 group-hover:opacity-100 focus-visible:opacity-100 inline-flex items-center gap-1 rounded-md border border-border bg-card px-2 py-1 text-xs font-medium text-foreground hover:bg-accent hover:text-accent-foreground transition-all"
                              >
                                <span>{t('overview.openChat')}</span>
                                <ArrowUpRight className="h-3 w-3 rtl:rotate-180" aria-hidden="true" />
                              </Link>
                            </div>
                          </td>
                        </tr>
                      );
                    })
                  )}
                </tbody>
              </Table>
            </div>
          </div>

          <div className="mt-3 flex items-center justify-between border-t border-border/70 pt-3 text-xs text-muted-foreground">
            <span>
              {t(`overview.conversationCount.${new Intl.PluralRules(locale).select(recentConversations.length)}`, {
                count: recentConversations.length,
              })}
            </span>
            <span>{t('overview.latest')}</span>
          </div>
        </div>

        {/* Catalog Snapshot + AI Status Footer */}
        <div className="ui-card flex flex-col justify-between space-y-6 p-5">
          <div className="min-w-0">
            <div className="mb-3 flex items-center justify-between">
              <h3 className="text-base font-semibold text-foreground">{t('overview.catalog')}</h3>
              <Link href="/dashboard/products" className="text-xs font-semibold text-primary hover:underline">
                {t('overview.manage')}
              </Link>
            </div>

            <div className="space-y-2.5">
              {isProductsLoading && products.length === 0 ? (
                <div className="space-y-2.5 py-1">
                  {[0, 1, 2].map((i) => (
                    <div key={i} className="flex items-center gap-2.5 rounded-lg border border-border/70 bg-muted/35 p-2.5">
                      <Skeleton className="h-8 w-8 rounded-lg shrink-0" />
                      <div className="space-y-1.5 min-w-0">
                        <Skeleton className="h-4 w-24 rounded-md" />
                        <Skeleton className="h-3 w-20 rounded-md" />
                      </div>
                    </div>
                  ))}
                </div>
              ) : isProductsError && products.length === 0 ? (
                <div className="py-4 text-center">
                  <p role="status" className="text-sm text-muted-foreground">{t('overview.catalogUnavailable')}</p>
                  <button type="button" className="ui-button ui-button--secondary mt-3" onClick={() => void refetchProducts()}>
                    {t('common.retry')}
                  </button>
                </div>
              ) : products.length === 0 ? (
                <div className="rounded-xl border border-dashed border-border bg-muted/25 p-5 text-center">
                  <ShoppingBag className="mx-auto mb-1.5 h-6 w-6 text-muted-foreground/60" />
                  <p className="text-xs font-medium text-foreground">{t('overview.catalogEmpty')}</p>
                  <Link href="/dashboard/products?action=new" className="mt-1.5 inline-block text-xs font-semibold text-primary hover:underline">
                    {t('overview.firstProduct')}
                  </Link>
                </div>
              ) : (
                products.slice(0, 3).map((prod) => (
                  <div
                    key={prod.id}
                    className="flex items-center justify-between rounded-lg border border-border/70 bg-muted/30 p-2.5 hover:border-border transition-colors"
                  >
                    <div className="flex items-center gap-2.5 min-w-0">
                      <div className="flex h-8 w-8 shrink-0 items-center justify-center rounded-lg bg-card border border-border/80 text-muted-foreground">
                        <ShoppingBag className="h-4 w-4" aria-hidden="true" />
                      </div>
                      <div className="min-w-0">
                        <p dir="auto" className="truncate text-sm font-medium text-foreground">
                          {prod.name}
                        </p>
                        <p className="mt-0.5 text-xs text-muted-foreground tabular-nums">
                          <bdi>{formatCurrency(prod.price)}</bdi> ·{' '}
                          {t('overview.stock', {
                            stock: prod.stockQuantity == null ? t('overview.available') : formatNumber(prod.stockQuantity),
                          })}
                        </p>
                      </div>
                    </div>
                  </div>
                ))
              )}
            </div>
          </div>

          <div className="flex items-center justify-between gap-2 border-t border-border/70 pt-3 text-xs text-muted-foreground">
            <div className="flex items-center gap-1.5 min-w-0">
              <span
                className={`h-2 w-2 shrink-0 rounded-full ${
                  !dashboardOverview
                    ? 'bg-slate-400'
                    : !channelAiState.whatsappAiEnabled || !channelAiState.instagramAiEnabled
                      ? 'bg-amber-500'
                      : dashboardOverview.agent_online
                        ? 'bg-emerald-500'
                        : 'bg-slate-400'
                }`}
              />
              <span className="truncate font-medium text-foreground">
                {!dashboardOverview
                  ? t('overview.aiUnavailable')
                  : !channelAiState.whatsappAiEnabled && !channelAiState.instagramAiEnabled
                    ? t('overview.aiPaused')
                    : !channelAiState.whatsappAiEnabled
                      ? t('overview.aiWhatsappPaused')
                      : !channelAiState.instagramAiEnabled
                        ? t('overview.aiInstagramPaused')
                        : dashboardOverview.agent_online
                          ? t('overview.aiActive')
                          : t('overview.aiPaused')}
              </span>
            </div>
            <Link
              href={!channelAiState.whatsappAiEnabled || !channelAiState.instagramAiEnabled ? '/dashboard/settings#channel-connections' : '/dashboard/personalization'}
              className="shrink-0 font-medium text-primary hover:underline text-xs"
            >
              {t('overview.personalize')}
            </Link>
          </div>
        </div>
      </section>
    </div>
  );
}
