'use client';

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

const fmtDay = (d: any) => {
  if (typeof d !== 'string') return String(d ?? '');
  try {
    const date = new Date(d);
    return date.toLocaleDateString('fr-FR', { weekday: 'short', day: 'numeric', timeZone: 'Africa/Casablanca' });
  } catch {
    return d;
  }
};

const fmtFullDay = (d: any) => {
  if (typeof d !== 'string') return String(d ?? '');
  try {
    const date = new Date(d);
    return date.toLocaleDateString('fr-FR', {
      weekday: 'long',
      day: 'numeric',
      month: 'short',
      timeZone: 'Africa/Casablanca',
    });
  } catch {
    return d;
  }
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
  const hasData = data && data.some((p) => p.orders > 0);

  return (
    <section aria-label="Évolution des commandes" className="ui-card commerce-orders-chart p-5 h-full flex flex-col">
      <header className="mb-4 flex flex-wrap items-start justify-between gap-3">
        <div>
          <h2 className="text-base font-semibold text-encre">
            Évolution des commandes
          </h2>
          <p className="text-xs text-muet mt-0.5">
            7 derniers jours · heure de Casablanca
          </p>
        </div>
        {trend != null && !unavailable && !loading && <div className="text-right" data-testid="metric-trend">
          <Badge tone={trend >= 0 ? 'success' : 'warning'}>
            {trend >= 0 ? <TrendingUp className="h-3.5 w-3.5" aria-hidden="true" /> : <TrendingDown className="h-3.5 w-3.5" aria-hidden="true" />}
            {trend >= 0 ? '+' : ''}{trend.toLocaleString('fr-FR', { maximumFractionDigits: 1 })} %
          </Badge>
          <p className="mt-1 text-xs text-muted-foreground">vs 7 jours précédents</p>
        </div>}
      </header>

      {loading ? (
        <Skeleton className="h-56 w-full rounded-lg" />
      ) : unavailable || !hasData ? (
        <div className="flex h-56 flex-col items-center justify-center gap-1.5 text-center text-muet">
          <p className="font-medium text-encre">{unavailable ? 'Commandes indisponibles' : 'Aucune commande sur la période'}</p>
          <p className="text-xs text-muet max-w-sm">
            {unavailable ? 'Réessayez le chargement des indicateurs ci-dessus.' : 'Les ventes confirmées apparaîtront ici, jour après jour.'}
          </p>
        </div>
      ) : (
        <div className="min-w-0 w-full">
          <ResponsiveContainer width="100%" height={240} minWidth={0}>
            <AreaChart data={data} margin={{ top: 8, right: 8, bottom: 0, left: -16 }}>
              <CartesianGrid strokeDasharray="3 3" stroke="hsl(var(--border))" vertical={false} />
              <XAxis
                dataKey="day"
                tickFormatter={fmtDay}
                stroke="hsl(var(--muted-foreground))"
                fontSize={12}
                tickLine={false}
                axisLine={{ stroke: 'hsl(var(--border))' }}
              />
              <YAxis
                allowDecimals={false}
                domain={[0, 'auto']}
                stroke="hsl(var(--muted-foreground))"
                fontSize={12}
                tickLine={false}
                axisLine={false}
              />
              <Tooltip
                formatter={(value: any, name: any) => [
                  value,
                  name === 'orders' ? 'Commandes confirmées' : 'Chiffre d’affaires (MAD)',
                ]}
                labelFormatter={fmtFullDay}
                contentStyle={{
                  backgroundColor: 'hsl(var(--card))',
                  borderColor: 'hsl(var(--border))',
                  borderRadius: '0.5rem',
                  fontSize: '12px',
                  color: 'hsl(var(--foreground))',
                  boxShadow: '0 4px 12px rgba(8, 42, 51, 0.08)',
                }}
              />
              <Area
                isAnimationActive={false}
                type="linear"
                dataKey="orders"
                stroke="hsl(var(--primary))"
                fill="hsl(var(--primary))"
                fillOpacity={0.06}
                strokeWidth={2}
                dot={{ r: 3, stroke: 'hsl(var(--primary))', strokeWidth: 2, fill: 'hsl(var(--card))' }}
                activeDot={{ r: 5, stroke: 'hsl(var(--primary))', strokeWidth: 2, fill: 'hsl(var(--card))' }}
              />
            </AreaChart>
          </ResponsiveContainer>
        </div>
      )}
      {!loading && !unavailable && data.length > 0 && <details className="commerce-chart-data">
        <summary>Voir les données quotidiennes<ChevronDown className="h-4 w-4" aria-hidden="true" /></summary>
        <table className="ui-table">
          <caption className="sr-only">Commandes confirmées par jour, heure de Casablanca</caption>
          <thead><tr><th scope="col">Jour</th><th scope="col" className="text-right">Commandes confirmées</th></tr></thead>
          <tbody>{data.map((point) => <tr key={point.day}><th scope="row">{fmtFullDay(point.day)}</th><td className="text-right tabular-nums">{point.orders.toLocaleString('fr-FR')}</td></tr>)}</tbody>
        </table>
      </details>}
    </section>
  );
}
