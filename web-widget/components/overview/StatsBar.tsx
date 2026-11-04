'use client';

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

const fmtMAD = (value: number) => `${value.toLocaleString('fr-FR', { maximumFractionDigits: 2 })} MAD`;
const fmtInt = (value: number) => value.toLocaleString('fr-FR');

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
  const conversion = getWhatsAppConversionRate(metrics);
  const followUps = [
    { label: 'Intervention requise', value: metrics.requires_attention_count, status: 'REQUIRES_ATTENTION', icon: 'alert' as const, tone: 'danger', helper: 'Clients à rappeler', testId: 'metric-intervention' },
    { label: 'Leads chauds', value: metrics.hot_leads_count, status: 'HOT_LEAD', icon: 'lead' as const, tone: 'warning', helper: 'Intentions d’achat à suivre', testId: 'metric-leads' },
  ];

  return (
    <>
      <section aria-label="Clients à suivre" className="commerce-followups">
        <div className="commerce-followups__intro">
          <h2>À suivre</h2>
          <p>WhatsApp et Instagram</p>
        </div>
        {followUps.map((item) => (
          <div className="commerce-followup" data-tone={item.value > 0 ? item.tone : 'neutral'} data-testid={item.testId} key={item.status}>
            <span className="commerce-followup__icon"><DashboardGlyph name={item.icon} className="h-5 w-5" /></span>
            <div className="min-w-0 flex-1">
              <div className="flex flex-wrap items-baseline gap-x-2">
                {loading ? <Skeleton className="h-6 w-8" /> : <strong className="text-xl tabular-nums">{unavailable ? '—' : fmtInt(item.value)}</strong>}
                <h3 className="text-sm font-semibold">{item.label}</h3>
              </div>
              <p className="text-xs text-muted-foreground">{unavailable ? 'Données indisponibles' : item.helper}</p>
              <div className="commerce-followup__links" aria-label={`${item.label} par canal`}>
                {['WHATSAPP', 'INSTAGRAM'].map((channel) => (
                  <Link key={channel} href={`/dashboard/customers?channel=${channel}&status=${item.status}`} aria-label={`${item.label} sur ${channel === 'WHATSAPP' ? 'WhatsApp' : 'Instagram'}`}>
                    {channel === 'WHATSAPP' ? 'WhatsApp' : 'Instagram'}<ArrowUpRight className="h-3 w-3" aria-hidden="true" />
                  </Link>
                ))}
              </div>
            </div>
          </div>
        ))}
      </section>

      <section aria-label="Indicateurs commerciaux" className="commerce-kpis">
        <MetricCell loading={loading} testId="metric-revenue" icon="revenue" label="Chiffre d’affaires" value={unavailable ? null : metrics.confirmed_revenue} format={fmtMAD} emptyLabel="Chiffre d’affaires indisponible" helper="Commandes confirmées · total" />
        <MetricCell loading={loading} testId="metric-orders" icon="orders" label="Commandes confirmées" value={unavailable ? null : metrics.confirmed_orders_count} format={fmtInt} emptyLabel="Commandes indisponibles" helper={metrics.orders_today_count > 0 ? `${metrics.orders_today_count} aujourd’hui · total cumulé` : 'Depuis le début'} />
        <MetricCell loading={loading} testId="metric-basket" icon="basket" label="Panier moyen" value={unavailable ? null : metrics.average_order_value} format={fmtMAD} emptyLabel={unavailable ? 'Panier moyen indisponible' : 'Disponible à la première commande'} helper="Par commande confirmée · total" />
        <MetricCell loading={loading} testId="metric-conversion" icon="conversation" label="Conversion WhatsApp" value={unavailable ? null : conversion} format={(value) => `${value.toLocaleString('fr-FR', { maximumFractionDigits: 1 })} %`} emptyLabel={unavailable ? 'Conversion indisponible' : 'Aucune conversation WhatsApp'} helper="Clients acheteurs / conversations" />
      </section>
    </>
  );
}
