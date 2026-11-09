'use client';

import { PageHeader, Table, Badge } from '@/components/ui/commerce';
import { Skeleton } from '@/components/ui/skeleton';
import { useI18n } from '@/lib/i18n';
import React, { useMemo } from 'react';
import { ConversationStatusBadge } from '@/components/ConversationStatusBadge';
import Link from 'next/link';
import {
  AlertTriangle,
  Info,
  Plus,
  ChevronRight,
  Loader2,
  ShoppingBag,
  MessageSquare,
  ArrowUpRight,
  Bot,
  CheckCircle2,
  Users,
} from 'lucide-react';
import { useQuery } from '@tanstack/react-query';
import { useDashboardOverview } from '@/hooks/useDashboardOverview';
import { StatsBar } from '@/components/overview/StatsBar';
import { OrdersChart } from '@/components/overview/OrdersChart';
import api, { listConversations, type ConversationSummary, type PageResponse } from '@/lib/api';
import { maskPhone } from '@/lib/phone';
import { formatRelativeTime } from '@/lib/formatRelativeTime';
import { CustomerAvatar } from '@/app/dashboard/customers/components/CustomerAvatar';
import { useWhatsAppStatus } from '@/hooks/useWhatsAppStatus';
import { getConnectivityLabel } from '@/lib/whatsappConnectivity';
import { useAuthSession } from '@/hooks/useAuthSession';

// ─── Product Interface ───────────────────────────────────────────────────────

interface Product {
  id: string;
  name: string;
  price: number;
  stockQuantity: number;
  coverImageUrl?: string;
  description?: string;
  category?: string;
}

// ─── Status Badge Formatter ──────────────────────────────────────────────────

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
  average_order_value: null,
  trend_percentage: null,
};

export default function Overview() {
  const { t, locale, formatNumber, formatCurrency } = useI18n();
  const { sellerId, generation } = useAuthSession();
  const { whatsappStatus, isLoading: isWhatsAppLoading, isError: isWhatsAppError } = useWhatsAppStatus();
  // 1. Hook réactif temps réel connecté au flux SSE (zéro bouton actualiser)
  const {
    dashboardOverview,
    isLoading: isOverviewLoading,
    isError: isOverviewError,
    refetch: refetchOverview,
  } = useDashboardOverview();

  // 2. Dernières conversations depuis l'API Gateway
  const {
    data: recentConversationsData,
    isLoading: isConversationsLoading,
    isError: isConversationsError,
    refetch: refetchConversations,
  } = useQuery<PageResponse<ConversationSummary>>({
    queryKey: ['conversations', 'recent-overview', sellerId, generation],
    queryFn: () => listConversations('ALL', 0, 5),
    staleTime: 30_000,
    enabled: !!sellerId,
  });

  // 3. Produits catalogue depuis l'API Gateway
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
    staleTime: 60_000,
    enabled: !!sellerId,
  });

  const products = useMemo(() => productsData?.content ?? [], [productsData]);
  const recentConversations = useMemo(
    () => recentConversationsData?.content ?? [],
    [recentConversationsData]
  );

  const metrics = dashboardOverview?.metrics ?? DEFAULT_METRICS;
  const customersCount = dashboardOverview?.customers_count ?? 0;
  const ordersDaily = dashboardOverview?.orders_daily ?? [];

  return (
    <div className="ui-page commerce-overview text-encre">
      {/* ─── En-tête de Pilotage ─────────────────────────────────────────── */}
      <PageHeader title={t('overview.title')} description={t('overview.description')}
        status={<Link href="/dashboard/settings"><Badge tone={isWhatsAppLoading || isWhatsAppError || whatsappStatus.connectivityState === 'DISCONNECTED_MANUAL' ? 'neutral' : whatsappStatus.whatsappConnected ? 'communication' : 'warning'}>
          {whatsappStatus.whatsappConnected ? <MessageSquare className="h-3.5 w-3.5 rtl:rotate-180" aria-hidden="true" /> : whatsappStatus.connectivityState === 'DISCONNECTED_MANUAL' ? <Info className="h-3.5 w-3.5 rtl:rotate-180" aria-hidden="true" /> : <AlertTriangle className="h-3.5 w-3.5 rtl:rotate-180" aria-hidden="true" />}
          {isWhatsAppLoading ? t('overview.whatsappChecking') : isWhatsAppError ? t('overview.whatsappUnavailable') : getConnectivityLabel(whatsappStatus.connectivityState, t)}
        </Badge></Link>}
        actions={<Link href="/dashboard/products" className="btn-brand"><Plus className="h-4 w-4" />{t('overview.newProduct')}</Link>}
      />

      {/* ─── Bannière d'erreur résiliente avec CTA Retry ─────────────────── */}
      {isOverviewError && (
        <div
          role="alert"
          className="rounded-xl border border-danger/30 bg-danger-fond p-4 flex items-center justify-between gap-4 text-danger text-sm shadow-sm"
        >
          <div className="flex items-center gap-2.5">
            <AlertTriangle className="h-5 w-5 text-danger shrink-0" />
            <span>{t('overview.loadError')}</span>
          </div>
          <button
            type="button"
            onClick={() => void refetchOverview()}
            className="font-semibold text-danger hover:underline shrink-0 text-xs px-2.5 py-1 rounded border border-danger/30 hover:bg-danger/10 transition-colors"
          >
            {t('common.retry')}</button>
        </div>
      )}

      {/* ─── 1. Indicateurs Commerciaux Unifiés (StatsBar) ─────────────────── */}
      <StatsBar
        metrics={metrics}
        customersCount={customersCount}
        ordersDaily={ordersDaily}
        loading={isOverviewLoading}
        unavailable={!dashboardOverview && !isOverviewLoading}
      />

      {/* ─── 2. Analytique & Performance COD ──────────────────────────────── */}
      <section aria-label={t('overview.analytics')} className="commerce-overview-grid">
        {/* Graphique des commandes réelles sur 7 jours */}
        <div className="lg:col-span-2">
          <OrdersChart data={ordersDaily} loading={isOverviewLoading} unavailable={!dashboardOverview && !isOverviewLoading} trend={metrics.trend_percentage} />
        </div>

        <section className="ui-card commerce-activity" aria-labelledby="activity-title">
          <div className="commerce-panel-heading">
            <h2 id="activity-title">{t('overview.activity')}</h2>
            <p>{t('overview.channels')}</p>
          </div>
          <dl className="commerce-activity__list">
            {[
              { label: t('navigation.customers'), value: customersCount, icon: Users, helper: t('overview.registered') },
              { label: t('overview.aiManaged'), value: metrics.ai_handling_count, icon: Bot, helper: t('overview.ongoing') },
              { label: t('overview.resolvedToday'), value: metrics.resolved_today_count, icon: CheckCircle2, helper: t('overview.closed') },
            ].map(({ label, value, icon: Icon, helper }) => (
              <div key={label}>
                <Icon className="h-4 w-4 text-muted-foreground" aria-hidden="true" />
                <dt><span>{label}</span><small>{helper}</small></dt>
                <dd>{isOverviewLoading || !dashboardOverview ? '—' : formatNumber(value)}</dd>
              </div>
            ))}
          </dl>
          <p className="commerce-activity__note">{t('overview.deliveryUnavailable')}</p>
          <Link href="/dashboard/customers" className="commerce-panel-link">{t('overview.openConversations')}<ArrowUpRight className="h-4 w-4" aria-hidden="true" /></Link>
        </section>
      </section>

      {/* ─── 3. Opérations & Catalogue ────────────────────────────────────── */}
      <section aria-label={t('overview.operations')} className="commerce-overview-grid">
        {/* Tableau des Derniers Échanges */}
        <div className="lg:col-span-2 bg-white border border-slate-200/80 shadow-[0_1px_2px_rgba(15,23,42,0.03),0_1px_1px_rgba(15,23,42,0.02)] rounded-xl p-5 flex flex-col justify-between">
          <div>
            <div className="flex items-center justify-between mb-4">
              <div>
                <h2 className="text-base font-semibold text-encre">{t('overview.recent')}</h2>
                <p className="text-xs text-muet mt-0.5">
                  {t('overview.recentDescription')}</p>
              </div>
              <Link
                href="/dashboard/customers"
                className="text-xs font-semibold text-primaire hover:text-primaire-hover inline-flex items-center gap-1 transition-colors"
              >
                <span>{t('overview.viewAll')}</span>
                <ChevronRight className="h-3.5 w-3.5 rtl:rotate-180" />
              </Link>
            </div>

            <div className="overflow-x-auto">
              <Table>
                <thead>
                  <tr className="border-y border-slate-200/80 bg-slate-50/80 text-xs font-semibold uppercase tracking-wider text-slate-500">
                    <th scope="col" className="!bg-slate-50/80 !text-slate-500 py-3 px-3 text-start font-semibold text-xs uppercase tracking-wider">{t('overview.customer')}</th>
                    <th scope="col" className="!bg-slate-50/80 !text-slate-500 py-3 px-3 text-start font-semibold text-xs uppercase tracking-wider">{t('overview.lastMessage')}</th>
                    <th scope="col" className="!bg-slate-50/80 !text-slate-500 py-3 px-3 text-start font-semibold text-xs uppercase tracking-wider">{t('overview.lastActivity')}</th>
                    <th scope="col" className="!bg-slate-50/80 !text-slate-500 py-3 px-3 text-end font-semibold text-xs uppercase tracking-wider">{t('overview.status')}</th>
                  </tr>
                </thead>
                <tbody className="divide-y divide-slate-100">
                  {isConversationsLoading ? (
                    [0, 1, 2, 3].map((i) => (
                      <tr key={i} className="hover:bg-slate-50/50">
                        <td className="py-3 px-3">
                          <div className="flex items-center gap-2.5">
                            <Skeleton className="h-8 w-8 rounded-full" />
                            <Skeleton className="h-4 w-28 rounded-md" />
                          </div>
                        </td>
                        <td className="py-3 px-3">
                          <Skeleton className="h-3.5 w-44 rounded-md" />
                        </td>
                        <td className="py-3 px-3">
                          <Skeleton className="h-3 w-16 rounded-md" />
                        </td>
                        <td className="py-3 px-3 text-end">
                          <Skeleton className="h-5 w-20 rounded-full ms-auto" />
                        </td>
                      </tr>
                    ))
                  ) : isConversationsError && recentConversations.length === 0 ? (
                    <tr><td colSpan={4} className="py-8 text-center">
                      <p role="status" className="text-sm text-muted-foreground">{t('overview.conversationsUnavailable')}</p>
                      <button type="button" className="ui-button ui-button--secondary mt-3" onClick={() => void refetchConversations()}>{t('common.retry')}</button>
                    </td></tr>
                  ) : recentConversations.length === 0 ? (
                    <tr>
                      <td colSpan={4} className="py-8 text-center text-muet">
                        <div className="flex flex-col items-center justify-center gap-2">
                          <MessageSquare className="h-8 w-8 text-muet/40" />
                          <p className="text-sm font-medium text-encre">{t('overview.noConversations')}</p>
                          <p className="text-xs text-muet">
                            {t('overview.noConversationsHelp')}</p>
                        </div>
                      </td>
                    </tr>
                  ) : (
                    recentConversations.map((conv) => (
                      <tr key={conv.id} className="hover:bg-surface-hover transition-colors">
                        <td className="py-3.5 px-3">
                          <Link href={`/dashboard/customers?channel=${conv.channel === 'INSTAGRAM' ? 'INSTAGRAM' : 'WHATSAPP'}&selected=${encodeURIComponent(conv.id)}`} className="group flex items-center gap-3">
                            <CustomerAvatar
                              name={conv.customerName}
                              phone={conv.channel === 'INSTAGRAM' ? null : conv.customerPhone}
                              avatarUrl={conv.customerAvatarUrl}
                              size="md"
                            />
                            <div>
                              <div className="font-semibold text-encre group-hover:text-primaire transition-colors text-start">
                                {conv.customerName?.trim() ? (
                                  <bdi>{conv.customerName.trim()}</bdi>
                                ) : conv.channel === 'INSTAGRAM' ? (
                                  conv.instagramUsername ? (
                                    <span dir="ltr" className="inline-block">@{conv.instagramUsername}</span>
                                  ) : (
                                    t('overview.instagramCustomer')
                                  )
                                ) : conv.customerPhone ? (
                                  maskPhone(conv.customerPhone)
                                ) : (
                                  t('overview.customer')
                                )}
                              </div>
                              <div dir="ltr" className="text-xs text-muet font-mono mt-0.5">
                                {conv.channel === 'INSTAGRAM' ? (conv.instagramUsername ? <span dir="ltr" className="inline-block">@{conv.instagramUsername}</span> : 'Instagram') : conv.customerPhone ?? t('overview.noPhone')}
                              </div>
                            </div>
                          </Link>
                        </td>

                        <td className="py-3.5 px-3 max-w-[220px]">
                          <p dir="auto" className="truncate text-encre font-medium">
                            {conv.lastMessage || (conv.channel === 'INSTAGRAM' ? t('overview.newInstagram') : t('overview.newWhatsapp'))}
                          </p>
                        </td>

                        <td className="py-3.5 px-3">
                          <span className="text-muet font-medium">
                            {formatRelativeTime(conv.lastActivity)}
                          </span>
                        </td>

                        <td className="py-3.5 px-3 text-end">
                          <ConversationStatusBadge status={conv.status} />
                        </td>
                      </tr>
                    ))
                  )}
                </tbody>
              </Table>
            </div>
          </div>

          <div className="pt-3 border-t border-slate-100 flex items-center justify-between text-xs text-slate-500 mt-2">
            <span>
              {t(`overview.conversationCount.${new Intl.PluralRules(locale).select(recentConversations.length)}`, { count: recentConversations.length })}
            </span>
            <span>{t('overview.latest')}</span>
          </div>
        </div>

        {/* Actions Rapides & Top Produits */}
        <div className="lg:col-span-1 bg-white border border-slate-200/80 shadow-[0_1px_2px_rgba(15,23,42,0.03),0_1px_1px_rgba(15,23,42,0.02)] rounded-xl p-5 flex flex-col justify-between space-y-6">
          {/* Aperçu du catalogue */}
          <div className="min-w-0">
            <div className="flex items-center justify-between mb-3">
              <h3 className="text-base font-semibold text-encre">
                {t('overview.catalog')}</h3>
              <Link href="/dashboard/products" className="text-xs font-semibold text-primaire hover:underline">
                {t('overview.manage')}</Link>
            </div>

            <div className="space-y-2.5">
              {isProductsLoading ? (
                <div className="space-y-2.5 py-1">
                  {[0, 1, 2].map((i) => (
                    <div
                      key={i}
                      className="flex items-center justify-between p-2.5 rounded-lg bg-slate-50/50 border border-slate-200/70"
                    >
                      <div className="flex items-center gap-2.5 min-w-0">
                        <Skeleton className="h-8 w-8 rounded-lg shrink-0" />
                        <div className="space-y-1.5 min-w-0">
                          <Skeleton className="h-4 w-24 rounded-md" />
                          <Skeleton className="h-3 w-20 rounded-md" />
                        </div>
                      </div>
                    </div>
                  ))}
                </div>
              ) : isProductsError && products.length === 0 ? (
                <div className="py-4 text-center">
                  <p role="status" className="text-sm text-muted-foreground">{t('overview.catalogUnavailable')}</p>
                  <button type="button" className="ui-button ui-button--secondary mt-3" onClick={() => void refetchProducts()}>{t('common.retry')}</button>
                </div>
              ) : products.length === 0 ? (
                <div className="p-4 rounded-lg bg-fond border border-bordure text-center">
                  <ShoppingBag className="h-6 w-6 text-muet/40 mx-auto mb-1" />
                  <p className="text-xs font-medium text-encre">{t('overview.catalogEmpty')}</p>
                  <Link href="/dashboard/products" className="text-xs text-primaire font-semibold hover:underline mt-1 inline-block">
                    {t('overview.firstProduct')}</Link>
                </div>
              ) : (
                products.slice(0, 3).map((prod) => (
                  <div
                    key={prod.id}
                    className="flex items-center justify-between p-2.5 rounded-lg bg-slate-50/50 border border-slate-200/70 hover:border-slate-300 transition-colors"
                  >
                    <div className="flex items-center gap-2.5 min-w-0">
                      <ShoppingBag className="h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
                      <div className="min-w-0">
                        <p dir="auto" className="text-sm font-medium text-encre break-words">
                          {prod.name}
                        </p>
                        <p className="text-xs text-muet mt-0.5">
                          <bdi>{formatCurrency(prod.price)}</bdi> • {t('overview.stock', { stock: prod.stockQuantity == null ? t('overview.available') : formatNumber(prod.stockQuantity) })}
                        </p>
                      </div>
                    </div>

                  </div>
                ))
              )}
            </div>
          </div>

          {/* Statut Agent IA */}
          <div className="pt-3 border-t border-slate-100 flex items-center justify-between text-xs text-slate-500">
            <div className="flex items-center gap-1.5">
              <span
                className={`h-2 w-2 rounded-full ${dashboardOverview?.agent_online ? 'bg-ai' : 'bg-muet'}`}
              />
              <span className="font-medium text-encre">
                {!dashboardOverview ? t('overview.aiUnavailable') : dashboardOverview.agent_online ? t('overview.aiActive') : t('overview.aiPaused')}
              </span>
            </div>
            <Link
              href="/dashboard/personalization"
              className="text-primaire font-medium hover:underline text-xs"
            >
              {t('overview.personalize')}</Link>
          </div>
        </div>
      </section>
    </div>
  );
}
