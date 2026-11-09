'use client';

import { useI18n } from '@/lib/i18n';
import React from 'react';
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
import { ChevronDown, TrendingUp, TrendingDown } from 'lucide-react';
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
}: {
  data: DailyPoint[];
  loading: boolean;
  unavailable?: boolean;
  trend?: number | null;
}) {
  const { t, locale, formatDate, formatNumber } = useI18n();

  const getDayParts = (value: string) => {
    if (!value) return { name: '', num: '' };
    const dateObj = new Date(value);
    if (!Number.isFinite(dateObj.getTime())) return { name: String(value), num: '' };
    if (locale === 'ar') {
      const name = AR_DAYS[dateObj.getDay()] ?? '';
      const num = String(dateObj.getDate());
      return { name, num };
    }
    const name = formatDate(value, { weekday: 'short', timeZone: 'Africa/Casablanca' });
    const num = formatDate(value, { day: 'numeric', timeZone: 'Africa/Casablanca' });
    return { name, num };
  };

  const fmtDay = (value: string) => {
    const { name, num } = getDayParts(value);
    return num ? `${name} ${num}` : name;
  };

  const fmtFullDay = (value: React.ReactNode) => {
    if (!value) return '';
    const dateObj = new Date(String(value));
    if (!Number.isFinite(dateObj.getTime())) return String(value);
    if (locale === 'ar') {
      const name = AR_DAYS[dateObj.getDay()] ?? '';
      const num = dateObj.getDate();
      const month = new Intl.DateTimeFormat('ar-MA', { month: 'long', timeZone: 'Africa/Casablanca' }).format(dateObj);
      return `${name} ${num} ${month}`;
    }
    return formatDate(String(value), { weekday: 'long', day: 'numeric', month: 'short', timeZone: 'Africa/Casablanca' });
  };

  const hasData = data && data.some((p) => p.orders > 0);

  const renderXAxisTick = (props: any) => {
    const { x, y, payload } = props;
    const { name, num } = getDayParts(payload?.value);
    const width = 80;
    return (
      <foreignObject
        x={x - width / 2}
        y={y + 6}
        width={width}
        height={48}
        style={{ overflow: 'visible' }}
      >
        <div
          dir={locale === 'ar' ? 'rtl' : 'ltr'}
          className="flex flex-col items-center justify-center text-center select-none"
          style={{ letterSpacing: 0 }}
        >
          <span className="whitespace-nowrap text-[11px] font-medium text-slate-500 tracking-normal leading-tight">
            {name}
          </span>
          <span className="whitespace-nowrap text-[11px] font-semibold tabular-nums text-slate-700 tracking-normal leading-tight mt-0.5">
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
          <h2 className="text-base font-semibold text-encre">
            {t('chart.title')}</h2>
          <p className="text-xs text-muet mt-0.5">
            {t('chart.period')}</p>
        </div>
        {trend != null && !unavailable && !loading && <div className="text-end" data-testid="metric-trend">
          <Badge tone={trend >= 0 ? 'success' : 'warning'}>
            {trend >= 0 ? <TrendingUp className="h-3.5 w-3.5" aria-hidden="true" /> : <TrendingDown className="h-3.5 w-3.5" aria-hidden="true" />}
            <bdi>{formatNumber(trend / 100, { style: 'percent', maximumFractionDigits: 1, signDisplay: 'exceptZero' })}</bdi>
          </Badge>
          <p className="mt-1 text-xs text-muted-foreground">{t('chart.comparison')}</p>
        </div>}
      </header>

      {loading ? (
        <Skeleton className="h-56 w-full rounded-lg" />
      ) : unavailable || !hasData ? (
        <div className="flex h-56 flex-col items-center justify-center gap-1.5 text-center text-muet">
          <p className="font-medium text-encre">{unavailable ? t('metrics.ordersUnavailable') : t('chart.empty')}</p>
          <p className="text-xs text-muet max-w-sm">
            {unavailable ? t('chart.retryHelp') : t('chart.emptyHelp')}
          </p>
        </div>
      ) : (
        <div dir="ltr" className="min-w-0 w-full">
          <ResponsiveContainer width="100%" height={240} minWidth={0}>
            <AreaChart data={data} margin={{ top: 12, right: 24, bottom: 4, left: 24 }}>
              <defs>
                <linearGradient id="ordersAreaGradient" x1="0" y1="0" x2="0" y2="1">
                  <stop offset="0%" stopColor="#0F3D3E" stopOpacity={0.14} />
                  <stop offset="100%" stopColor="#0F3D3E" stopOpacity={0.0} />
                </linearGradient>
              </defs>
              <CartesianGrid strokeDasharray="3 3" stroke="rgba(226, 232, 240, 0.7)" vertical={false} />
              <XAxis
                dataKey="day"
                tick={renderXAxisTick}
                padding={{ left: 24, right: 24 }}
                stroke="#DCE7E7"
                fontSize={12}
                tickLine={false}
                axisLine={{ stroke: '#DCE7E7' }}
                height={50}
              />
              <YAxis
                tickFormatter={(value) => formatNumber(value)}
                allowDecimals={false}
                domain={[0, 'auto']}
                stroke="#526E6E"
                fontSize={12}
                tickLine={false}
                axisLine={false}
              />
              <Tooltip
                formatter={(value: any) => [
                  <span key="val" className="font-bold tabular-nums text-foreground">{formatNumber(value)}</span>,
                  <span key="lbl" className="text-muted-foreground">{t('metrics.orders')}</span>,
                ]}
                labelFormatter={fmtFullDay}
                contentStyle={{
                  backgroundColor: '#FFFFFF',
                  borderColor: 'rgba(15, 61, 62, 0.12)',
                  borderRadius: '0.75rem',
                  fontSize: '12px',
                  color: '#0B292A',
                  boxShadow: '0 8px 24px -4px rgba(15, 61, 62, 0.12)',
                  padding: '8px 12px',
                }}
              />
              <Area
                isAnimationActive={false}
                type="monotone"
                dataKey="orders"
                stroke="#0F3D3E"
                fill="url(#ordersAreaGradient)"
                strokeWidth={2.5}
                dot={{ r: 3.5, stroke: '#0F3D3E', strokeWidth: 2, fill: '#FFFFFF' }}
                activeDot={{ r: 5.5, stroke: '#0F3D3E', strokeWidth: 2.5, fill: '#FFFFFF' }}
              />
            </AreaChart>
          </ResponsiveContainer>
        </div>
      )}
      {!loading && !unavailable && data.length > 0 && <details className="commerce-chart-data">
        <summary>{t('chart.dailyData')}<ChevronDown className="h-4 w-4" aria-hidden="true" /></summary>
        <table className="ui-table">
          <caption className="sr-only">{t('chart.caption')}</caption>
          <thead><tr><th scope="col">{t('chart.day')}</th><th scope="col" className="text-end">{t('metrics.orders')}</th></tr></thead>
          <tbody>{data.map((point) => <tr key={point.day}><th scope="row">{fmtFullDay(point.day)}</th><td className="text-end tabular-nums">{formatNumber(point.orders)}</td></tr>)}</tbody>
        </table>
      </details>}
    </section>
  );
}
