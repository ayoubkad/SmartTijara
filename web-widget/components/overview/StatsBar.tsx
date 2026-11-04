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
  format: (value: number) => string;
  emptyLabel: string;
  helper: string;
  icon: DashboardGlyphName;
  loading: boolean;
  testId: string;
}

function MetricCell({ label, value, format, emptyLabel, helper, icon, loading, testId }: MetricCellProps) {
  return (
    <div className="commerce-metric" data-testid={testId}>
      <div className="commerce-metric__heading">
        <span>{label}</span>
        <span className="commerce-metric__icon"><DashboardGlyph name={icon} className="h-4 w-4" /></span>
      </div>
      {loading ? <Skeleton className="my-2 h-9 w-24 rounded-md" /> : (
        <p className="commerce-metric__value" aria-label={value == null ? emptyLabel : undefined}>
          {value == null ? '—' : format(value)}
        </p>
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
              <div className="commerce-followup__links" aria-label={t('metrics.byChannel', { label: item.label })}>
                {['WHATSAPP', 'INSTAGRAM'].map((channel) => (
                  <Link key={channel} href={`/dashboard/customers?channel=${channel}&status=${item.status}`} aria-label={t('metrics.onChannel', { label: item.label, channel: channel === 'WHATSAPP' ? 'WhatsApp' : 'Instagram' })}>
                    {channel === 'WHATSAPP' ? 'WhatsApp' : 'Instagram'}<ArrowUpRight className="h-3 w-3" aria-hidden="true" />
                  </Link>
                ))}
              </div>
            </div>
          </div>
        ))}
      </section>

      <section aria-label={t('metrics.heading')} className="commerce-kpis">
        <MetricCell loading={loading} testId="metric-revenue" icon="revenue" label={t('metrics.revenue')} value={unavailable ? null : metrics.confirmed_revenue} format={fmtMAD} emptyLabel={t('metrics.revenueUnavailable')} helper={t('metrics.ordersTotal')} />
        <MetricCell loading={loading} testId="metric-orders" icon="orders" label={t('metrics.orders')} value={unavailable ? null : metrics.confirmed_orders_count} format={fmtInt} emptyLabel={t('metrics.ordersUnavailable')} helper={metrics.orders_today_count > 0 ? t('metrics.today', { count: metrics.orders_today_count }) : t('metrics.allTime')} />
        <MetricCell loading={loading} testId="metric-basket" icon="basket" label={t('metrics.basket')} value={unavailable ? null : metrics.average_order_value} format={fmtMAD} emptyLabel={unavailable ? t('metrics.basketUnavailable') : t('metrics.firstOrder')} helper={t('metrics.perOrder')} />
        <MetricCell loading={loading} testId="metric-conversion" icon="conversation" label={t('metrics.conversion')} value={unavailable ? null : conversion} format={(value) => fmtInt(value / 100, { style: 'percent', maximumFractionDigits: 1 })} emptyLabel={unavailable ? t('metrics.conversionUnavailable') : t('metrics.noWhatsapp')} helper={t('metrics.conversionHelp')} />
      </section>
    </>
  );
}
