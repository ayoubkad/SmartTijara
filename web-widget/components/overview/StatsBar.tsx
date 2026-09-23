'use client';

import React from 'react';
import { Skeleton } from '@/components/ui/skeleton';
import type { MetricSummary, DailyPoint } from '@/hooks/useDashboardOverview';

interface MetricCellProps {
  label: string;
  value: number | null | undefined;
  format: (v: number) => string;
  emptyLabel: string;
  helper?: string;
  tone?: 'succes' | 'danger' | 'or';
  loading: boolean;
  testId: string;
}

/* ── Cellule honnête : le cœur de la confiance ─────────────────────
   0        = donnée réelle (0 commande aujourd'hui) → on affiche 0
   null     = non mesurable / pas encore de données → « — » + helper
   loading  → skeleton, JAMAIS 0 (O3)                              */
function MetricCell({
  label,
  value,
  format,
  emptyLabel,
  helper,
  tone,
  loading,
  testId,
}: MetricCellProps) {
  const toneClass =
    tone === 'succes' ? 'text-succes' :
    tone === 'danger' ? 'text-danger' :
    tone === 'or'     ? 'text-or-encre' : 'text-encre';

  return (
    <div className="flex min-w-0 flex-col gap-1 border-b border-r border-bordure px-5 py-4" data-testid={testId}>
      <span className="text-xs font-medium text-muet">{label}</span>
      {loading ? (
        <Skeleton className="h-8 w-24 rounded-md" />
      ) : value === null || value === undefined ? (
        <>
          <span className="text-2xl font-semibold text-muet" aria-label={emptyLabel}>—</span>
          <span className="text-xs text-muet">{emptyLabel}</span>
        </>
      ) : (
        <>
          <span className={`text-2xl font-semibold tabular-nums break-words ${toneClass}`} data-value={value}>
            {format(value)}
          </span>
          {helper && <span className="text-xs text-muet">{helper}</span>}
        </>
      )}
    </div>
  );
}

const fmtMAD = (v: number) =>
  `${v.toLocaleString('fr-FR', { maximumFractionDigits: 2 })} MAD`;
const fmtInt = (v: number) => v.toLocaleString('fr-FR');

export function getWhatsAppConversionRate(metrics: MetricSummary): number | null {
  if (metrics.whatsapp_conversations_count <= 0) return null;

  const rate = (metrics.converted_customers_count / metrics.whatsapp_conversations_count) * 100;
  return Math.min(100, Math.max(0, rate));
}

export function StatsBar({
  metrics,
  customersCount,
  ordersDaily,
  loading,
}: {
  metrics: MetricSummary;
  customersCount: number;
  ordersDaily: DailyPoint[];
  loading: boolean;
}) {
  // Un client ayant passé plusieurs commandes ne compte qu'une fois.
  const conversion = getWhatsAppConversionRate(metrics);

  // Tendance 7 j : calculée sur deux périodes adjacentes strictes de 7 jours (168 h) côté serveur
  const trend = metrics.trend_percentage ?? null;

  return (
    <section
      aria-label="Indicateurs commerciaux"
      className="grid grid-cols-2 xl:grid-cols-3 2xl:grid-cols-4 items-stretch overflow-hidden rounded-xl border border-bordure bg-surface shadow-sm"
    >
      <MetricCell
        loading={loading}
        testId="metric-intervention"
        label="Intervention requise"
        value={metrics.requires_attention_count}
        format={fmtInt}
        emptyLabel="Aucun client en attente"
        tone={metrics.requires_attention_count > 0 ? 'danger' : undefined}
        helper={metrics.requires_attention_count > 0 ? 'Client(s) à rappeler' : undefined}
      />
      <MetricCell
        loading={loading}
        testId="metric-leads"
        label="Leads chauds"
        value={metrics.hot_leads_count}
        format={fmtInt}
        emptyLabel="Aucune opportunité active"
        tone="or" // or = STRICTEMENT réservé au signal IA / hot
        helper="Intention d'achat élevée"
      />
      <MetricCell
        loading={loading}
        testId="metric-orders"
        label="Commandes confirmées"
        value={metrics.confirmed_orders_count}
        format={fmtInt}
        emptyLabel="Aucune commande pour l'instant"
        tone="succes"
        helper={metrics.orders_today_count > 0 ? `+${metrics.orders_today_count} aujourd'hui` : undefined}
      />
      <MetricCell
        loading={loading}
        testId="metric-revenue"
        label="Chiffre d'affaires"
        value={metrics.confirmed_revenue}
        format={fmtMAD}
        emptyLabel="Aucune vente enregistrée"
        tone="succes"
        helper="Somme réelle des commandes confirmées"
      />
      <MetricCell
        loading={loading}
        testId="metric-basket"
        label="Panier moyen"
        value={metrics.average_order_value}
        format={fmtMAD}
        emptyLabel="Disponible à la première commande"
      />
      <MetricCell
        loading={loading}
        testId="metric-conversion"
        label="Taux de conversion"
        value={conversion}
        format={(v) => `${v.toLocaleString('fr-FR', { maximumFractionDigits: 1 })} %`}
        emptyLabel="Aucune conversation WhatsApp"
        tone="succes"
        helper="Clients acheteurs / conversations WhatsApp"
      />
      {trend !== null && (
        <MetricCell
          loading={loading}
          testId="metric-trend"
          label="Tendance 7 j"
          value={trend}
          format={(v) => `${v >= 0 ? '+' : ''}${v.toFixed(1)} %`}
          emptyLabel=""
          tone={trend >= 0 ? 'succes' : 'danger'}
          helper="vs 7 j précédents"
        />
      )}
    </section>
  );
}
