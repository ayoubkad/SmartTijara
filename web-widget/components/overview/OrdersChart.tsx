'use client';

import { useI18n } from '@/lib/i18n';
import React from 'react';
import Link from 'next/link';
import {
  Area,
  AreaChart,
  CartesianGrid,
  ResponsiveContainer,
  Tooltip,
  XAxis,
  YAxis,
} from 'recharts';
import { Skeleton } from '@/components/ui/skeleton';
import { Badge } from '@/components/ui/commerce';
import { BarChart3, ChevronDown, Minus, Plus, TrendingDown, TrendingUp } from 'lucide-react';
import type { DailyPoint } from '@/hooks/useDashboardOverview';

const AR_DAYS: Record<number, string> = {
  0: 'الأحد',
  1: 'الإثنين',
  2: 'الثلاثاء',
  3: 'الأربعاء',
  4: 'الخميس',
  5: 'الجمعة',
  6: 'السبت',
};

export function OrdersChart({
  data,
  loading,
  unavailable = false,
  trend,
  periodSubtitle,
  periodWindowLabel,
}: {
  data: DailyPoint[];
  loading: boolean;
  unavailable?: boolean;
  trend?: number | 'new' | null;
  periodSubtitle?: string;
  periodWindowLabel?: string;
}) {
  const { t, locale, formatDate, formatNumber } = useI18n();

  const getDayParts = (value: string) => {
    if (!value) return { name: '', num: '' };
    const dateObj = new Date(`${value.slice(0, 10)}T12:00:00Z`);
    if (!Number.isFinite(dateObj.getTime())) return { name: String(value), num: '' };
    if (locale === 'ar') {
      const name = AR_DAYS[dateObj.getUTCDay()] ?? '';
      const num = String(dateObj.getUTCDate());
      return { name, num };
    }
    const name = formatDate(dateObj, { weekday: 'short', timeZone: 'Africa/Casablanca' });
    const num = formatDate(dateObj, { day: 'numeric', timeZone: 'Africa/Casablanca' });
    return { name, num };
  };

  const fmtFullDay = (value: React.ReactNode) => {
    if (!value) return '';
    const raw = String(value);
    const dateObj = new Date(raw.length === 10 ? `${raw}T12:00:00Z` : raw);
    if (!Number.isFinite(dateObj.getTime())) return raw;
    if (locale === 'ar') {
      const name = AR_DAYS[dateObj.getUTCDay()] ?? '';
      const num = dateObj.getUTCDate();
      const month = new Intl.DateTimeFormat('ar-MA', { month: 'long', timeZone: 'Africa/Casablanca' }).format(dateObj);
      return `${name} ${num} ${month}`;
    }
    return formatDate(dateObj, { weekday: 'long', day: 'numeric', month: 'short', timeZone: 'Africa/Casablanca' });
  };

  const hasData = Boolean(data && data.some((p) => p.orders > 0));

  const renderXAxisTick = (props: any) => {
    const { x, y, payload } = props;
    const { name, num } = getDayParts(payload?.value);
    const width = 80;
    return (
      <foreignObject x={x - width / 2} y={y + 6} width={width} height={48} style={{ overflow: 'visible' }}>
        <div
          dir={locale === 'ar' ? 'rtl' : 'ltr'}
          className="flex flex-col items-center justify-center text-center select-none"
          style={{ letterSpacing: 0 }}
        >
          <span className="whitespace-nowrap text-xs font-medium text-muted-foreground tracking-normal leading-tight">
            {name}
          </span>
          <span className="whitespace-nowrap text-xs font-semibold tabular-nums text-foreground tracking-normal leading-tight mt-0.5">
            {num}
          </span>
        </div>
      </foreignObject>
    );
  };

  return (
    <section aria-label={t('chart.title')} className="ui-card commerce-orders-chart p-5 h-full flex flex-col">
      <header className="mb-4 flex flex-wrap items-start justify-between gap-3">
        <div>
          <h2 className="text-base font-semibold text-foreground">{t('chart.title')}</h2>
          <p className="text-xs text-muted-foreground mt-0.5">{periodSubtitle || t('chart.period')}</p>
        </div>
        {!unavailable && !loading && (
          <div className="text-end" data-testid="metric-trend">
            {trend === 'new' ? (
              <Badge tone="success">
                <TrendingUp className="h-3.5 w-3.5" aria-hidden="true" />
                <bdi>{t('overview.delta.new')}</bdi>
              </Badge>
            ) : typeof trend === 'number' ? (
              <Badge tone={trend >= 0 ? 'success' : 'warning'}>
                {trend >= 0 ? <TrendingUp className="h-3.5 w-3.5" aria-hidden="true" /> : <TrendingDown className="h-3.5 w-3.5" aria-hidden="true" />}
                <bdi dir="ltr">{formatNumber(trend / 100, { style: 'percent', maximumFractionDigits: 1, signDisplay: 'exceptZero' })}</bdi>
              </Badge>
            ) : (
              <Badge tone="neutral">
                <Minus className="h-3.5 w-3.5" aria-hidden="true" />
                <bdi>{t('overview.delta.none')}</bdi>
              </Badge>
            )}
            <p className="mt-1 text-xs text-muted-foreground">{t('chart.comparisonPeriod')}</p>
          </div>
        )}
      </header>

      {loading ? (
        <Skeleton className="h-60 w-full rounded-xl" />
      ) : unavailable ? (
        <div className="flex h-60 flex-col items-center justify-center gap-1.5 text-center text-muted-foreground">
          <p className="font-medium text-foreground">{t('metrics.ordersUnavailable')}</p>
          <p className="text-xs text-muted-foreground max-w-sm">{t('chart.retryHelp')}</p>
        </div>
      ) : !hasData ? (
        /* Designed Empty State: Brand Illustration + 1 Clear Sentence + CTA */
        <div className="flex flex-1 min-h-[240px] flex-col items-center justify-center rounded-xl border border-dashed border-border bg-muted/25 px-6 py-8 text-center">
          <div className="relative flex h-14 w-14 items-center justify-center rounded-2xl bg-accent text-primary ring-1 ring-primary/15 dark:bg-emerald-500/15 dark:text-emerald-400">
            <BarChart3 className="h-6 w-6" aria-hidden="true" />
          </div>
          <p className="mt-3.5 max-w-sm text-sm font-medium text-foreground">
            {periodWindowLabel ? t('chart.emptyPeriod', { window: periodWindowLabel }) : t('chart.empty7Days')}
          </p>
          <Link href="/dashboard/products?action=new" className="mt-4 ui-button ui-button--secondary text-xs">
            <Plus className="h-3.5 w-3.5" aria-hidden="true" />
            <span>{t('chart.emptyCta')}</span>
          </Link>
        </div>
      ) : (
        <div dir="ltr" className="relative min-w-0 w-full flex-1">
          <ResponsiveContainer width="100%" height={240} minWidth={0}>
            <AreaChart data={data} margin={{ top: 12, right: 24, bottom: 4, left: 24 }}>
              <defs>
                <linearGradient id="ordersAreaGradient" x1="0" y1="0" x2="0" y2="1">
                  <stop offset="0%" stopColor="#10B981" stopOpacity={0.25} />
                  <stop offset="100%" stopColor="#10B981" stopOpacity={0.0} />
                </linearGradient>
              </defs>
              <CartesianGrid strokeDasharray="3 3" stroke="rgba(148, 163, 184, 0.22)" vertical={false} />
              <XAxis
                dataKey="day"
                tick={renderXAxisTick}
                padding={{ left: 24, right: 24 }}
                stroke="rgba(148, 163, 184, 0.35)"
                fontSize={12}
                tickLine={false}
                axisLine={{ stroke: 'rgba(148, 163, 184, 0.28)' }}
                height={50}
              />
              <YAxis
                tickFormatter={(value) => formatNumber(value)}
                allowDecimals={false}
                domain={[0, 'auto']}
                stroke="#64748B"
                fontSize={12}
                tickLine={false}
                axisLine={false}
              />
              <Tooltip
                formatter={(value: any) => [
                  <span key="val" className="font-bold tabular-nums text-slate-900">{formatNumber(value)}</span>,
                  <span key="lbl" className="text-slate-600">{t('metrics.orders')}</span>,
                ]}
                labelFormatter={fmtFullDay}
                contentStyle={{
                  backgroundColor: '#FFFFFF',
                  borderColor: 'rgba(16, 185, 129, 0.24)',
                  borderRadius: '0.75rem',
                  fontSize: '12px',
                  color: '#0F172A',
                  boxShadow: '0 10px 28px -6px rgba(15, 23, 42, 0.14)',
                  padding: '8px 12px',
                }}
              />
              <Area
                isAnimationActive={false}
                type="monotone"
                dataKey="orders"
                stroke="#10B981"
                fill="url(#ordersAreaGradient)"
                strokeWidth={2.25}
                dot={{ r: 3.5, stroke: '#10B981', strokeWidth: 2, fill: '#FFFFFF' }}
                activeDot={{ r: 5.5, stroke: '#10B981', strokeWidth: 2.5, fill: '#FFFFFF' }}
              />
            </AreaChart>
          </ResponsiveContainer>
        </div>
      )}

      {!loading && !unavailable && data.length > 0 && (
        <details className="commerce-chart-data mt-auto pt-2">
          <summary>{t('chart.dailyData')}<ChevronDown className="h-4 w-4" aria-hidden="true" /></summary>
          <table className="ui-table">
            <caption className="sr-only">{t('chart.caption')}</caption>
            <thead><tr><th scope="col">{t('chart.day')}</th><th scope="col" className="text-end">{t('metrics.orders')}</th></tr></thead>
            <tbody>{data.map((point) => <tr key={point.day}><th scope="row">{fmtFullDay(point.day)}</th><td className="text-end tabular-nums">{formatNumber(point.orders)}</td></tr>)}</tbody>
          </table>
        </details>
      )}
    </section>
  );
}
