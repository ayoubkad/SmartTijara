'use client';

import React from 'react';
import { AlertCircle, Banknote, Columns3, Download, LayoutList, Package, Phone, ShoppingBag, Truck } from 'lucide-react';
import { useI18n } from '@/lib/i18n';
import { Button, Tabs } from '@/components/ui/commerce';
import type { OrderViewMode } from '../orderUtils';
import { StripeCurrencyAmount } from '../OrderDetailDrawer';

export function OrdersLoadErrorAlert({ onRetry }: { onRetry: () => void }) {
  const { t } = useI18n();
  return (
    <div
      role="alert"
      className="flex items-center justify-between gap-3 rounded-xl border border-destructive/25 bg-destructive/10 px-4 py-3 text-sm text-destructive"
    >
      <div className="flex items-center gap-2.5">
        <AlertCircle className="h-4.5 w-4.5 shrink-0" />
        <span>{t('orders.loadError')}</span>
      </div>
      <Button type="button" variant="secondary" onClick={onRetry}>
        {t('common.retry')}
      </Button>
    </div>
  );
}

export function OrdersPageHeader(props: {
  showControls: boolean;
  canExport?: boolean;
  viewMode?: OrderViewMode;
  onExport?: () => void;
  onChangeView?: (mode: OrderViewMode) => void;
}) {
  const { t } = useI18n();
  return (
    <header className="flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
      <div className="min-w-0">
        <h1 className="text-xl sm:text-2xl font-bold tracking-tight text-foreground">{t('orders.title')}</h1>
        <p className="mt-1 text-sm text-[var(--text-secondary)]">{t('orders.description')}</p>
      </div>
      {props.showControls && props.viewMode && props.onChangeView && (
        <div className="flex flex-wrap items-center gap-2.5 self-start sm:self-auto shrink-0">
          <Button
            type="button"
            variant="secondary"
            disabled={!props.canExport}
            onClick={props.onExport}
            className="!min-h-9 !px-3.5 !py-1.5 !text-xs"
          >
            <Download className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
            <span>{t('orders.export.csv')}</span>
          </Button>
          <Tabs<OrderViewMode>
            value={props.viewMode}
            onValueChange={props.onChangeView}
            ariaLabel={t('orders.view.label')}
            items={[
              { value: 'table', label: t('orders.view.table'), icon: LayoutList },
              { value: 'kanban', label: t('orders.view.kanban'), icon: Columns3 },
              { value: 'phone', label: t('orders.view.phone'), icon: Phone },
            ]}
          />
        </div>
      )}
    </header>
  );
}

function MetricStatCard(props: {
  title: string;
  subtitle: string;
  valueNode: React.ReactNode;
  iconBoxClass: string;
  icon: React.ReactNode;
}) {
  return (
    <div className="stat-card flex items-start justify-between gap-3 p-4">
      <div className="min-w-0">
        <p className="text-xs font-medium text-[var(--text-secondary)]">{props.title}</p>
        <div className="mt-1.5">{props.valueNode}</div>
        <p className="mt-1 text-xs text-[var(--text-secondary)]">{props.subtitle}</p>
      </div>
      <span className={props.iconBoxClass}>{props.icon}</span>
    </div>
  );
}

export function OrdersKpiStrip({
  kpis,
}: {
  kpis: { total: number; toShip: number; inTransit: number; codToCollect: number };
}) {
  const { t, formatNumber, formatCurrency } = useI18n();
  const neutralIconBox = 'flex h-9 w-9 shrink-0 items-center justify-center rounded-lg border border-border bg-muted/50 text-[var(--text-secondary)]';
  const shipIconBox = 'flex h-9 w-9 shrink-0 items-center justify-center rounded-lg border border-[var(--badge-success-border)] bg-[var(--badge-success-bg)] text-[var(--badge-success-text)]';
  const transitIconBox = 'flex h-9 w-9 shrink-0 items-center justify-center rounded-lg border border-amber-500/25 bg-amber-500/15 text-amber-700 dark:text-amber-400';

  return (
    <section className="grid grid-cols-2 gap-3 lg:grid-cols-4" aria-label={t('orders.title')}>
      <MetricStatCard
        title={t('orders.kpi.total')}
        subtitle={t('orders.kpi.totalSub')}
        valueNode={<p className="text-2xl font-bold tabular-nums text-foreground">{formatNumber(kpis.total)}</p>}
        iconBoxClass={neutralIconBox}
        icon={<ShoppingBag className="h-4 w-4" aria-hidden="true" />}
      />
      <MetricStatCard
        title={t('orders.kpi.toShip')}
        subtitle={t('orders.kpi.toShipSub')}
        valueNode={<p className="text-2xl font-bold tabular-nums text-foreground">{formatNumber(kpis.toShip)}</p>}
        iconBoxClass={shipIconBox}
        icon={<Package className="h-4 w-4" aria-hidden="true" />}
      />
      <MetricStatCard
        title={t('orders.kpi.inTransit')}
        subtitle={t('orders.kpi.inTransitSub')}
        valueNode={<p className="text-2xl font-bold tabular-nums text-foreground">{formatNumber(kpis.inTransit)}</p>}
        iconBoxClass={transitIconBox}
        icon={<Truck className="h-4 w-4" aria-hidden="true" />}
      />
      <MetricStatCard
        title={t('orders.kpi.codToCollect')}
        subtitle={t('orders.kpi.codToCollectSub')}
        valueNode={<StripeCurrencyAmount amount={kpis.codToCollect} formatCurrency={formatCurrency} size="lg" />}
        iconBoxClass={neutralIconBox}
        icon={<Banknote className="h-4 w-4" aria-hidden="true" />}
      />
    </section>
  );
}
