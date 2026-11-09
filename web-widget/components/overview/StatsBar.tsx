'use client';

import { useI18n } from '@/lib/i18n';
import React from 'react';
import Link from 'next/link';
import { ArrowUpRight } from 'lucide-react';
import { DashboardGlyph, type DashboardGlyphName } from '@/components/ui/dashboard-glyph';
import { Skeleton } from '@/components/ui/skeleton';
import type { MetricSummary, DailyPoint } from '@/hooks/useDashboardOverview';

interface MetricCellProps {
  label: string;
  value: number | null | undefined;
  format?: (value: number) => string;
  isCurrency?: boolean;
  emptyLabel: string;
  helper: string;
  icon: DashboardGlyphName;
  loading: boolean;
  testId: string;
}

function CurrencyDisplay({ formatted }: { formatted: string }) {
  const clean = formatted.replace(/[\u200E\u200F]/g, '').trim();
  const match = clean.match(/^([0-9.,\s]+?)(?:,(\d{1,2}))?\s*([^\d.,\s]+.*)?$/);
  if (!match) {
    return (
      <>
        <span className="sr-only">{formatted}</span>
        <span aria-hidden="true" className="text-2xl sm:text-3xl font-bold tracking-tight text-foreground tabular-nums">{formatted}</span>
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
          <span className="text-2xl sm:text-3xl font-bold tracking-tight text-foreground">{integer}</span>
          {decimal && (
            <span className="text-base font-semibold text-muted-foreground/80">,{decimal}</span>
          )}
        </span>
        {symbol && (
          <span className="text-sm sm:text-base font-semibold text-muted-foreground">{symbol}</span>
        )}
      </span>
    </>
  );
}

function MetricCell({ label, value, format, isCurrency, emptyLabel, helper, icon, loading, testId }: MetricCellProps) {
  const formatted = value != null && format ? format(value) : null;
  return (
    <div className="commerce-metric" data-testid={testId}>
      <div className="commerce-metric__heading">
        <span className="font-medium text-muted-foreground">{label}</span>
        <span className="commerce-metric__icon"><DashboardGlyph name={icon} className="h-4 w-4" /></span>
      </div>
      {loading ? <Skeleton className="my-2 h-9 w-24 rounded-md" /> : (
        <div className="commerce-metric__value" aria-label={value == null ? emptyLabel : formatted ?? undefined}>
          {value == null ? (
            <span className="text-2xl sm:text-3xl font-bold tracking-tight text-muted-foreground">—</span>
          ) : isCurrency && formatted ? (
            <CurrencyDisplay formatted={formatted} />
          ) : (
            <span className="text-2xl sm:text-3xl font-bold tracking-tight text-foreground tabular-nums">
              {formatted ?? value}
            </span>
          )}
        </div>
      )}
      <p className="commerce-metric__helper">{!loading && value == null ? emptyLabel : helper}</p>
    </div>
  );
}

export function getWhatsAppConversionRate(metrics: MetricSummary): number | null {
  if (metrics.whatsapp_conversations_count <= 0) return null;
  const rate = (metrics.converted_customers_count / metrics.whatsapp_conversations_count) * 100;
  return Math.min(100, Math.max(0, rate));
}

export function StatsBar({ metrics, loading, unavailable = false }: {
  metrics: MetricSummary;
  customersCount: number;
  ordersDaily: DailyPoint[];
  loading: boolean;
  unavailable?: boolean;
}) {
  const { t, formatNumber: fmtInt, formatCurrency: fmtMAD } = useI18n();
  const conversion = getWhatsAppConversionRate(metrics);
  const followUps = [
    { label: t('metrics.intervention'), value: metrics.requires_attention_count, status: 'REQUIRES_ATTENTION', icon: 'alert' as const, tone: 'danger', helper: t('metrics.callback'), testId: 'metric-intervention' },
    { label: t('metrics.hotLeads'), value: metrics.hot_leads_count, status: 'HOT_LEAD', icon: 'lead' as const, tone: 'warning', helper: t('metrics.intent'), testId: 'metric-leads' },
  ];

  return (
    <>
      <section aria-label={t('metrics.followupCustomers')} className="commerce-followups">
        <div className="commerce-followups__intro">
          <h2>{t('metrics.followups')}</h2>
          <p>{t('overview.channels')}</p>
        </div>
        {followUps.map((item) => (
          <div className="commerce-followup" data-tone={item.value > 0 ? item.tone : 'neutral'} data-testid={item.testId} key={item.status}>
            <span className="commerce-followup__icon"><DashboardGlyph name={item.icon} className="h-5 w-5" /></span>
            <div className="min-w-0 flex-1">
              <div className="flex flex-wrap items-baseline gap-x-2">
                {loading ? <Skeleton className="h-6 w-8" /> : <strong className="text-xl tabular-nums">{unavailable ? '—' : fmtInt(item.value)}</strong>}
                <h3 className="text-sm font-semibold">{item.label}</h3>
              </div>
              <p className="text-xs text-muted-foreground">{unavailable ? t('common.unavailable') : item.helper}</p>
              <div className="commerce-followup__links flex flex-wrap gap-2 pt-1" aria-label={t('metrics.byChannel', { label: item.label })}>
                {['WHATSAPP', 'INSTAGRAM'].map((channel) => (
                  <Link
                    key={channel}
                    href={`/dashboard/customers?channel=${channel}&status=${item.status}`}
                    aria-label={t('metrics.onChannel', { label: item.label, channel: channel === 'WHATSAPP' ? 'WhatsApp' : 'Instagram' })}
                    className="inline-flex items-center gap-1 px-2.5 py-1 rounded-md bg-slate-100 hover:bg-[#E0F2F0] text-xs font-medium text-slate-700 hover:text-[#0F3D3E] transition-colors border border-slate-200/60 hover:border-[#0F3D3E]/20"
                  >
                    {channel === 'WHATSAPP' ? 'WhatsApp' : 'Instagram'}<ArrowUpRight className="h-3 w-3 rtl:rotate-180" aria-hidden="true" />
                  </Link>
                ))}
              </div>
            </div>
          </div>
        ))}
      </section>

      <section aria-label={t('metrics.heading')} className="commerce-kpis">
        <MetricCell loading={loading} testId="metric-revenue" icon="revenue" label={t('metrics.revenue')} value={unavailable ? null : metrics.confirmed_revenue} format={fmtMAD} isCurrency emptyLabel={t('metrics.revenueUnavailable')} helper={t('metrics.ordersTotal')} />
        <MetricCell loading={loading} testId="metric-orders" icon="orders" label={t('metrics.orders')} value={unavailable ? null : metrics.confirmed_orders_count} format={fmtInt} emptyLabel={t('metrics.ordersUnavailable')} helper={metrics.orders_today_count > 0 ? t('metrics.today', { count: metrics.orders_today_count }) : t('metrics.allTime')} />
        <MetricCell loading={loading} testId="metric-basket" icon="basket" label={t('metrics.basket')} value={unavailable ? null : metrics.average_order_value} format={fmtMAD} isCurrency emptyLabel={unavailable ? t('metrics.basketUnavailable') : t('metrics.firstOrder')} helper={t('metrics.perOrder')} />
        <MetricCell loading={loading} testId="metric-conversion" icon="conversation" label={t('metrics.conversion')} value={unavailable ? null : conversion} format={(value) => fmtInt(value / 100, { style: 'percent', maximumFractionDigits: 1 })} emptyLabel={unavailable ? t('metrics.conversionUnavailable') : t('metrics.noWhatsapp')} helper={t('metrics.conversionHelp')} />
      </section>
    </>
  );
}
