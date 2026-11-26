'use client';

import { useI18n, type Locale } from '@/lib/i18n';
import React from 'react';
import Link from 'next/link';
import { ArrowUpRight, CheckCircle2 } from 'lucide-react';
import { DashboardGlyph, type DashboardGlyphName } from '@/components/ui/dashboard-glyph';
import { Skeleton } from '@/components/ui/skeleton';
import { AnimatedNumber, KpiCard } from '@/components/ui/commerce';
import type { MetricSummary, DailyPoint } from '@/hooks/useDashboardOverview';

function CurrencyDisplay({
  value,
  format,
  large = false,
}: {
  value: number;
  format: (val: number) => string;
  large?: boolean;
}) {
  const formatted = format(value);
  const clean = formatted.replace(/[\u200E\u200F]/g, '').trim();
  const match = clean.match(/^([0-9.,\s]+?)(?:,(\d{1,2}))?\s*([^\d.,\s]+.*)?$/);
  if (!match) {
    return (
      <>
        <span className="sr-only">{formatted}</span>
        <span
          aria-hidden="true"
          className={`${large ? 'text-3xl sm:text-4xl' : 'text-xl sm:text-2xl'} font-bold tracking-tight text-foreground tabular-nums`}
        >
          <AnimatedNumber value={value} format={format} />
        </span>
      </>
    );
  }
  const integer = match[1];
  const decimal = match[2];
  const symbol = match[3];
  return (
    <>
      <span className="sr-only">{formatted}</span>
      <span aria-hidden="true" className="inline-flex items-baseline gap-1.5">
        <span dir="ltr" className="inline-block tabular-nums">
          <span className={`${large ? 'text-3xl sm:text-4xl' : 'text-xl sm:text-2xl'} font-bold tracking-tight text-foreground`}>
            {integer}
          </span>
          {decimal && (
            <span className={`${large ? 'text-lg' : 'text-sm'} font-semibold text-muted-foreground`}>,{decimal}</span>
          )}
        </span>
        {symbol && (
          <span className={`${large ? 'text-base' : 'text-xs sm:text-sm'} font-semibold text-muted-foreground`}>{symbol}</span>
        )}
      </span>
    </>
  );
}

export function getWhatsAppConversionRate(metrics: MetricSummary): number | null {
  if ((metrics.whatsapp_conversations_count ?? 0) <= 0) return null;
  const rate = ((metrics.converted_customers_count ?? 0) / metrics.whatsapp_conversations_count) * 100;
  return Math.min(100, Math.max(0, rate));
}

export function getAiHandledPercentage(metrics: MetricSummary): number | null {
  const aiCount = (metrics.ai_handling_count ?? 0) + (metrics.resolved_today_count ?? 0);
  const attention = metrics.requires_attention_count ?? 0;
  const total = aiCount + attention;
  if (total <= 0) return null;
  return Math.min(100, Math.max(0, (aiCount / total) * 100));
}

export function formatConversionDetail(
  convertedCount: number,
  conversationsCount: number,
  locale: Locale,
  t: (key: string, params?: Record<string, string | number>) => string,
  fmtInt: (val: number) => string,
): string {
  const buyerCategory = convertedCount === 0 ? 'zero' : new Intl.PluralRules(locale).select(convertedCount);
  const convCategory = conversationsCount === 0 ? 'zero' : new Intl.PluralRules(locale).select(conversationsCount);
  const buyers = t(`metrics.conversionBuyers.${buyerCategory}`, { count: fmtInt(convertedCount) });
  const conversations = t(`metrics.conversionConversations.${convCategory}`, { count: fmtInt(conversationsCount) });
  return t('metrics.conversionDetail', { buyers, conversations });
}

export function StatsBar({
  metrics,
  ordersDaily = [],
  periodRevenue,
  periodOrdersCount,
  periodAverageOrderValue,
  revenueDelta,
  ordersDelta,
  periodWindowLabel,
  loading,
  unavailable = false,
}: {
  metrics: MetricSummary;
  customersCount: number;
  ordersDaily: DailyPoint[];
  periodRevenue?: number;
  periodOrdersCount?: number;
  periodAverageOrderValue?: number | null;
  revenueDelta?: number | 'new' | null;
  ordersDelta?: number | 'new' | null;
  periodWindowLabel?: string;
  loading: boolean;
  unavailable?: boolean;
}) {
  const { t, locale, formatNumber: fmtInt, formatCurrency: fmtMAD } = useI18n();
  const effectiveLocale: Locale =
    locale ?? (/[\u0600-\u06FF]/.test(t('metrics.conversion')) ? 'ar' : 'fr');
  const conversion = getWhatsAppConversionRate(metrics);
  const aiRate = getAiHandledPercentage(metrics);

  const attentionCount = (metrics.requires_attention_count ?? 0) + (metrics.hot_leads_count ?? 0);
  const followUps: Array<{
    label: string;
    value: number;
    status: string;
    icon: DashboardGlyphName;
    tone: 'danger' | 'warning';
    helper: string;
    testId: string;
  }> = [
    {
      label: t('metrics.intervention'),
      value: metrics.requires_attention_count ?? 0,
      status: 'REQUIRES_ATTENTION',
      icon: 'alert',
      tone: 'danger',
      helper: t('metrics.callback'),
      testId: 'metric-intervention',
    },
    {
      label: t('metrics.hotLeads'),
      value: metrics.hot_leads_count ?? 0,
      status: 'HOT_LEAD',
      icon: 'lead',
      tone: 'warning',
      helper: t('metrics.intent'),
      testId: 'metric-leads',
    },
  ];

  const displayedRevenue = periodRevenue !== undefined ? periodRevenue : (metrics.confirmed_revenue ?? 0);
  const displayedOrders = periodOrdersCount !== undefined ? periodOrdersCount : (metrics.confirmed_orders_count ?? 0);
  const displayedAov =
    periodAverageOrderValue !== undefined
      ? periodAverageOrderValue
      : metrics.average_order_value;

  const sparklineValues =
    ordersDaily.length > 0
      ? ordersDaily.map((d) => d.revenue ?? d.orders ?? 0)
      : [0, displayedRevenue];

  const rawRevDelta =
    revenueDelta !== undefined ? revenueDelta : (!unavailable && !loading ? (metrics.trend_percentage ?? null) : null);

  const effectiveRevDelta =
    !unavailable && !loading
      ? typeof rawRevDelta === 'number'
        ? rawRevDelta
        : rawRevDelta === 'new'
          ? 1
          : 0
      : null;

  const formattedRevDelta =
    !unavailable && !loading
      ? typeof rawRevDelta === 'number'
        ? fmtInt(rawRevDelta / 100, { style: 'percent', maximumFractionDigits: 1, signDisplay: 'exceptZero' })
        : rawRevDelta === 'new'
          ? t('overview.delta.new')
          : t('overview.delta.none')
      : undefined;

  const effectiveOrdersDelta =
    !unavailable && !loading && ordersDelta !== undefined
      ? typeof ordersDelta === 'number'
        ? ordersDelta
        : ordersDelta === 'new'
          ? 1
          : 0
      : null;

  const formattedOrdersDelta =
    !unavailable && !loading && ordersDelta !== undefined
      ? typeof ordersDelta === 'number'
        ? fmtInt(ordersDelta / 100, { style: 'percent', maximumFractionDigits: 1, signDisplay: 'exceptZero' })
        : ordersDelta === 'new'
          ? t('overview.delta.new')
          : t('overview.delta.none')
      : undefined;

  const windowText = periodWindowLabel || t('metrics.allTime');

  return (
    <>
      {/* ─── Needs Attention (Non-zero) OR Compact "All Caught Up ✓" Banner ─── */}
      {!loading && !unavailable && attentionCount === 0 ? (
        <section
          aria-label={t('metrics.followupCustomers')}
          className="flex flex-wrap items-center justify-between gap-3 rounded-xl border border-emerald-500/20 bg-emerald-500/8 px-4 py-3 text-sm"
        >
          <div className="flex items-center gap-2.5 min-w-0">
            <CheckCircle2 className="h-4.5 w-4.5 shrink-0 text-emerald-600 dark:text-emerald-400" aria-hidden="true" />
            <span className="font-semibold text-foreground">{t('overview.allCaughtUp')}</span>
            <span className="hidden sm:inline text-xs text-muted-foreground">· {t('overview.allCaughtUpHint')}</span>
          </div>
          <Link
            href="/dashboard/customers"
            className="inline-flex items-center gap-1 text-xs font-semibold text-primary hover:underline shrink-0"
          >
            <span>{t('overview.openConversations')}</span>
            <ArrowUpRight className="h-3.5 w-3.5 rtl:rotate-180" aria-hidden="true" />
          </Link>
        </section>
      ) : (
        <section aria-label={t('metrics.followupCustomers')} className="commerce-followups">
          <div className="commerce-followups__intro">
            <h2>{t('metrics.followups')}</h2>
            <p>{t('overview.channels')}</p>
          </div>
          {followUps.map((item) => (
            <div
              className="commerce-followup"
              data-tone={item.value > 0 ? item.tone : 'neutral'}
              data-testid={item.testId}
              key={item.status}
            >
              <span className="commerce-followup__icon">
                <DashboardGlyph name={item.icon} className="h-5 w-5" />
              </span>
              <div className="min-w-0 flex-1">
                <div className="flex flex-wrap items-baseline gap-x-2">
                  {loading ? (
                    <Skeleton className="h-6 w-8" />
                  ) : (
                    <strong className="text-xl tabular-nums">{unavailable ? '—' : fmtInt(item.value)}</strong>
                  )}
                  <h3 className="text-sm font-semibold">{item.label}</h3>
                </div>
                <p className="text-xs text-muted-foreground">{unavailable ? t('common.unavailable') : item.helper}</p>
                <div className="commerce-followup__links flex flex-wrap gap-2 pt-1.5" aria-label={t('metrics.byChannel', { label: item.label })}>
                  {['WHATSAPP', 'INSTAGRAM'].map((channel) => (
                    <Link
                      key={channel}
                      href={`/dashboard/customers?channel=${channel}&status=${item.status}`}
                      aria-label={t('metrics.onChannel', {
                        label: item.label,
                        channel: channel === 'WHATSAPP' ? 'WhatsApp' : 'Instagram',
                      })}
                      className="inline-flex items-center gap-1 rounded-md border border-border bg-muted/70 px-2.5 py-1 text-xs font-medium text-foreground hover:border-primary/30 hover:bg-accent hover:text-accent-foreground transition-colors"
                    >
                      {channel === 'WHATSAPP' ? 'WhatsApp' : 'Instagram'}
                      <ArrowUpRight className="h-3 w-3 rtl:rotate-180" aria-hidden="true" />
                    </Link>
                  ))}
                </div>
              </div>
            </div>
          ))}
        </section>
      )}

      {/* ─── Hero Revenue KPI + 4 Secondary KPIs ─────────────────────────────── */}
      <section aria-label={t('metrics.heading')} className="grid grid-cols-1 gap-4 xl:grid-cols-12">
        <KpiCard
          variant="hero"
          testId="metric-revenue"
          label={t('metrics.revenue')}
          icon={<DashboardGlyph name="revenue" className="h-4 w-4" />}
          delta={effectiveRevDelta}
          deltaLabel={formattedRevDelta}
          helper={periodWindowLabel ? t('metrics.ordersPeriod', { window: windowText }) : t('metrics.ordersTotal')}
          sparkline={!loading && !unavailable ? sparklineValues : undefined}
          className="xl:col-span-4"
        >
          {loading ? (
            <Skeleton className="my-1 h-10 w-36 rounded-md" />
          ) : unavailable || displayedRevenue == null ? (
            <span className="text-3xl font-bold text-muted-foreground" aria-label={t('metrics.revenueUnavailable')}>—</span>
          ) : (
            <CurrencyDisplay value={displayedRevenue} format={fmtMAD} large />
          )}
        </KpiCard>

        <div className="grid grid-cols-1 gap-4 sm:grid-cols-2 xl:grid-cols-4 xl:col-span-8">
          <KpiCard
            testId="metric-orders"
            label={t('metrics.orders')}
            icon={<DashboardGlyph name="orders" className="h-4 w-4" />}
            delta={effectiveOrdersDelta}
            deltaLabel={formattedOrdersDelta}
            helper={
              periodWindowLabel
                ? `${windowText} · ${t('metrics.allTimeCumul', { count: fmtInt(metrics.confirmed_orders_count ?? 0) })}`
                : (metrics.orders_today_count ?? 0) > 0
                  ? t('metrics.today', { count: metrics.orders_today_count })
                  : t('metrics.allTime')
            }
          >
            {loading ? (
              <Skeleton className="my-1 h-8 w-16 rounded-md" />
            ) : unavailable || displayedOrders == null ? (
              <span className="text-xl sm:text-2xl font-bold text-muted-foreground">—</span>
            ) : (
              <AnimatedNumber
                value={displayedOrders}
                format={(v) => fmtInt(Math.round(v))}
                className="text-xl sm:text-2xl font-bold tracking-tight text-foreground"
              />
            )}
          </KpiCard>

          <KpiCard
            testId="metric-basket"
            label={t('metrics.basket')}
            icon={<DashboardGlyph name="basket" className="h-4 w-4" />}
            helper={
              !loading && !unavailable && displayedAov == null
                ? t('metrics.firstOrder')
                : periodWindowLabel
                  ? t('metrics.perOrderPeriod', { window: windowText })
                  : t('metrics.perOrder')
            }
          >
            {loading ? (
              <Skeleton className="my-1 h-8 w-20 rounded-md" />
            ) : unavailable || displayedAov == null ? (
              <span className="text-xl sm:text-2xl font-bold text-muted-foreground">—</span>
            ) : (
              <CurrencyDisplay value={displayedAov} format={fmtMAD} />
            )}
          </KpiCard>

          <KpiCard
            testId="metric-conversion"
            label={t('metrics.conversion')}
            icon={<DashboardGlyph name="conversation" className="h-4 w-4" />}
            helper={
              !loading && !unavailable && conversion == null
                ? t('metrics.noWhatsapp')
                : formatConversionDetail(
                    metrics.converted_customers_count ?? 0,
                    metrics.whatsapp_conversations_count ?? 0,
                    effectiveLocale,
                    t,
                    fmtInt,
                  )
            }
          >
            {loading ? (
              <Skeleton className="my-1 h-8 w-16 rounded-md" />
            ) : unavailable || conversion == null ? (
              <span className="text-xl sm:text-2xl font-bold text-muted-foreground">—</span>
            ) : (
              <AnimatedNumber
                value={conversion}
                format={(v) => fmtInt(v / 100, { style: 'percent', maximumFractionDigits: 1 })}
                className="text-xl sm:text-2xl font-bold tracking-tight text-foreground"
              />
            )}
          </KpiCard>

          <KpiCard
            testId="metric-ai-rate"
            label={t('overview.aiRate')}
            icon={<DashboardGlyph name="catalog" className="h-4 w-4" />}
            helper={`${t('overview.aiRateHelper')} · ${t('metrics.allTime')}`}
          >
            {loading ? (
              <Skeleton className="my-1 h-8 w-16 rounded-md" />
            ) : unavailable || aiRate == null ? (
              <span className="text-xl sm:text-2xl font-bold text-muted-foreground">—</span>
            ) : (
              <AnimatedNumber
                value={aiRate}
                format={(v) => fmtInt(v / 100, { style: 'percent', maximumFractionDigits: 0 })}
                className="text-xl sm:text-2xl font-bold tracking-tight text-emerald-600 dark:text-emerald-400"
              />
            )}
          </KpiCard>
        </div>
      </section>
    </>
  );
}
