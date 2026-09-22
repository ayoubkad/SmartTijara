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
import type { DailyPoint } from '@/hooks/useDashboardOverview';

const fmtDay = (d: any) => {
  if (typeof d !== 'string') return String(d ?? '');
  try {
    const date = new Date(d);
    return date.toLocaleDateString('fr-FR', { weekday: 'short', day: 'numeric' });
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
    });
  } catch {
    return d;
  }
};

export function OrdersChart({
  data,
  loading,
}: {
  data: DailyPoint[];
  loading: boolean;
}) {
  const hasData = data && data.some((p) => p.orders > 0);

  return (
    <section aria-label="Évolution des commandes" className="rounded-xl border border-bordure bg-surface p-5 shadow-sm">
      <header className="mb-4 flex items-baseline justify-between">
        <div>
          <h2 className="text-base font-semibold text-encre">
            Commandes confirmées — 7 derniers jours
          </h2>
          <p className="text-xs text-muet mt-0.5">
            Jours calés sur minuit à Casablanca (calculés côté serveur)
          </p>
        </div>
      </header>

      {loading ? (
        <Skeleton className="h-56 w-full rounded-lg" />
      ) : !hasData ? (
        <div className="flex h-56 flex-col items-center justify-center gap-1.5 text-center text-muet">
          <p className="font-medium text-encre">Aucune commande sur la période</p>
          <p className="text-xs text-muet max-w-sm">
            Le graphique se remplira automatiquement dès la première vente confirmée enregistrée.
          </p>
        </div>
      ) : (
        <div className="h-56 w-full">
          <ResponsiveContainer width="100%" height={224}>
            <AreaChart data={data} margin={{ top: 8, right: 8, bottom: 0, left: -16 }}>
              <defs>
                <linearGradient id="orderAreaGradient" x1="0" y1="0" x2="0" y2="1">
                  <stop offset="5%" stopColor="#0E4A5A" stopOpacity={0.25} />
                  <stop offset="95%" stopColor="#0E4A5A" stopOpacity={0.0} />
                </linearGradient>
              </defs>
              <CartesianGrid strokeDasharray="3 3" stroke="#DFE6E5" vertical={false} />
              <XAxis
                dataKey="day"
                tickFormatter={fmtDay}
                stroke="#5A6B69"
                fontSize={12}
                tickLine={false}
                axisLine={{ stroke: '#DFE6E5' }}
              />
              <YAxis
                allowDecimals={false}
                stroke="#5A6B69"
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
                  backgroundColor: '#FFFFFF',
                  borderColor: '#DFE6E5',
                  borderRadius: '0.5rem',
                  fontSize: '12px',
                  color: '#082A33',
                  boxShadow: '0 4px 12px rgba(8, 42, 51, 0.08)',
                }}
              />
              <Area
                type="monotone"
                dataKey="orders"
                stroke="#0E4A5A"
                fill="url(#orderAreaGradient)"
                strokeWidth={2}
                activeDot={{ r: 4, stroke: '#0E4A5A', strokeWidth: 2, fill: '#FFFFFF' }}
              />
            </AreaChart>
          </ResponsiveContainer>
        </div>
      )}
    </section>
  );
}
