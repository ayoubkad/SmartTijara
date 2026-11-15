'use client';

import React from 'react';
import { ChevronDown, MapPin, Package } from 'lucide-react';
import type { OrderDTO } from '@/lib/api';
import { useI18n } from '@/lib/i18n';
import { Badge } from '@/components/ui/commerce';
import {
  formatCityDisplay,
  formatOrderDateParts,
  getOrderTotalQuantity,
  normalizePhoneKey,
  ORDER_STATUSES,
  paymentLabelKey,
  statusBadgeClasses,
  statusBadgeTone,
  type PhoneCustomerGroup,
} from '../orderUtils';
import { CustomerPhoneCluster, paymentBadgeClass, StripeCurrencyAmount } from '../OrderDetailDrawer';

function shouldIgnoreCardClick(target: EventTarget | null): boolean {
  if (!(target instanceof Element)) return false;
  return Boolean(target.closest('button, a, input, label, [role="checkbox"], [role="combobox"]'));
}

function KanbanCardFooter(props: {
  order: OrderDTO;
  formatCurrency: (v: number) => string;
  renderOrderMenu: (order: OrderDTO) => React.ReactNode;
}) {
  const { t } = useI18n();
  return (
    <div className="flex flex-wrap items-center justify-between gap-2 pt-2 border-t border-border/60">
      <div className="min-w-0 space-y-1">
        <StripeCurrencyAmount amount={props.order.totalAmount || 0} formatCurrency={props.formatCurrency} size="md" />
        <span className={paymentBadgeClass(props.order.status)}>
          <bdi>{t(paymentLabelKey(props.order.status))}</bdi>
        </span>
      </div>
      {props.renderOrderMenu(props.order)}
    </div>
  );
}

function KanbanOrderCard(props: {
  order: OrderDTO;
  phoneGroup: PhoneCustomerGroup | undefined;
  hideRepeatBadge: boolean;
  onApplyPhoneFilter: (phoneKey: string) => void;
  onOpenOrder: (orderId: string) => void;
  renderOrderMenu: (order: OrderDTO) => React.ReactNode;
}) {
  const { t, locale, formatNumber, formatCurrency } = useI18n();
  const { order } = props;
  const totalQty = getOrderTotalQuantity(order);
  const { dayMonth, time } = formatOrderDateParts(order.createdAt, locale);
  const formattedCity = formatCityDisplay(order.shippingCity);
  const firstProductName = order.items?.[0]?.productName ?? '—';
  const customerLabel = order.deliveryName || t('overview.customer');

  return (
    <div
      onClick={(e) => { if (!shouldIgnoreCardClick(e.target)) props.onOpenOrder(order.id); }}
      className="ui-card ui-card--interactive p-3.5 space-y-2.5 cursor-pointer"
    >
      <div className="flex items-center justify-between gap-2">
        <button
          type="button"
          onClick={() => props.onOpenOrder(order.id)}
          aria-label={t('orders.drawer.openDetails', { number: String(order.orderNumber) })}
          className="font-mono text-xs font-bold text-foreground hover:text-primary hover:underline whitespace-nowrap tabular-nums"
        >
          <bdi dir="ltr" className="[unicode-bidi:isolate]">#{order.orderNumber}</bdi>
        </button>
        <span className="text-xs text-[var(--text-secondary)] whitespace-nowrap tabular-nums">
          {dayMonth}
          {time ? ` · ${time}` : ''}
        </span>
      </div>

      <div className="space-y-1">
        <p className="truncate text-sm font-semibold text-foreground" title={customerLabel}>
          <bdi>{customerLabel}</bdi>
        </p>
        <div className="flex flex-col items-start gap-1 text-xs text-[var(--text-secondary)]">
          {formattedCity && (
            <span className="inline-flex items-center gap-1 truncate max-w-full" title={formattedCity}>
              <MapPin className="h-3 w-3 shrink-0" aria-hidden="true" />
              <bdi className="truncate">{formattedCity}</bdi>
            </span>
          )}
          <CustomerPhoneCluster
            phone={order.deliveryPhone}
            group={props.phoneGroup}
            hideRepeatBadge={props.hideRepeatBadge}
            onFilter={props.onApplyPhoneFilter}
          />
        </div>
      </div>

      <div className="flex items-center justify-between gap-2 rounded-lg border border-border/60 bg-muted/35 px-2.5 py-1.5 text-xs">
        <span className="truncate font-medium text-foreground min-w-0" title={firstProductName}>
          <bdi dir="auto">{firstProductName}</bdi>
        </span>
        <span className="shrink-0 rounded border border-border bg-card px-1.5 py-0.2 font-mono font-semibold text-foreground tabular-nums">
          <bdi dir="ltr">×{formatNumber(totalQty)}</bdi>
        </span>
      </div>

      <KanbanCardFooter order={order} formatCurrency={formatCurrency} renderOrderMenu={props.renderOrderMenu} />
    </div>
  );
}

function KanbanColumn(props: {
  status: OrderDTO['status'];
  colOrders: OrderDTO[];
  phoneGroupByKey: Map<string, PhoneCustomerGroup>;
  hideRepeatBadge: boolean;
  onApplyPhoneFilter: (phoneKey: string) => void;
  onOpenOrder: (orderId: string) => void;
  renderOrderMenu: (order: OrderDTO) => React.ReactNode;
}) {
  const { t, formatNumber, formatCurrency } = useI18n();
  const colTotalMad = props.colOrders.reduce((sum, ord) => sum + (Number(ord.totalAmount) || 0), 0);

  return (
    <div className="flex flex-col shrink-0 w-[290px] sm:w-[320px] xl:w-auto snap-start min-h-[280px] max-h-[540px] xl:max-h-full rounded-xl border border-border bg-muted/30 overflow-hidden">
      <div className="sticky top-0 z-10 flex items-center justify-between gap-2 border-b border-border/70 bg-slate-100/90 dark:bg-[var(--surface-2)] px-3.5 py-3 backdrop-blur-xs shrink-0">
        <div className="flex items-center gap-2 min-w-0">
          <Badge tone={statusBadgeTone(props.status)} className={statusBadgeClasses(props.status)}>
            <span aria-hidden="true" className="h-1.5 w-1.5 shrink-0 rounded-full bg-current" />
            <span>{t(`orders.status.${props.status}`)}</span>
          </Badge>
          <span className="inline-flex items-center justify-center rounded-full border border-border bg-card px-2 py-0.2 text-xs font-bold tabular-nums text-foreground">
            {formatNumber(props.colOrders.length)}
          </span>
        </div>
        <StripeCurrencyAmount amount={colTotalMad} formatCurrency={formatCurrency} size="sm" />
      </div>

      {props.colOrders.length === 0 ? (
        <div className="flex flex-1 items-center justify-center p-4">
          <div className="flex w-full flex-col items-center justify-center gap-1.5 rounded-lg border border-dashed border-border/70 p-6 text-center text-xs text-[var(--text-secondary)]">
            <Package className="h-4 w-4 text-muted-foreground/60" aria-hidden="true" />
            <span>{t('orders.kanban.empty')}</span>
          </div>
        </div>
      ) : (
        <div className="flex-1 overflow-y-auto custom-scrollbar p-3 space-y-2.5">
          {props.colOrders.map((order) => (
            <KanbanOrderCard
              key={order.id}
              order={order}
              phoneGroup={props.phoneGroupByKey.get(normalizePhoneKey(order.deliveryPhone))}
              hideRepeatBadge={props.hideRepeatBadge}
              onApplyPhoneFilter={props.onApplyPhoneFilter}
              onOpenOrder={props.onOpenOrder}
              renderOrderMenu={props.renderOrderMenu}
            />
          ))}
        </div>
      )}
    </div>
  );
}

export function OrdersKanbanView(props: {
  filteredOrders: OrderDTO[];
  phoneGroupByKey: Map<string, PhoneCustomerGroup>;
  activePhoneFilter: string | null;
  onApplyPhoneFilter: (phoneKey: string) => void;
  onOpenOrder: (orderId: string) => void;
  renderOrderMenu: (order: OrderDTO) => React.ReactNode;
}) {
  const { t } = useI18n();
  return (
    <div className="space-y-2 p-4">
      <p className="text-xs text-muted-foreground xl:hidden">{t('orders.kanban.scrollHint')}</p>
      <div className="flex gap-4 overflow-x-auto pb-3 snap-x snap-mandatory custom-scrollbar xl:grid xl:grid-cols-4 xl:overflow-x-visible xl:pb-4 xl:h-[calc(100dvh-290px)] xl:min-h-[480px] xl:max-h-[740px]">
        {ORDER_STATUSES.map((colStatus) => (
          <KanbanColumn
            key={colStatus}
            status={colStatus}
            colOrders={props.filteredOrders.filter((o) => o.status === colStatus)}
            phoneGroupByKey={props.phoneGroupByKey}
            hideRepeatBadge={Boolean(props.activePhoneFilter)}
            onApplyPhoneFilter={props.onApplyPhoneFilter}
            onOpenOrder={props.onOpenOrder}
            renderOrderMenu={props.renderOrderMenu}
          />
        ))}
      </div>
    </div>
  );
}

function PhoneGroupOrderRow(props: {
  order: OrderDTO;
  onOpenOrder: (orderId: string) => void;
  renderOrderMenu: (order: OrderDTO) => React.ReactNode;
}) {
  const { t, locale, formatNumber, formatCurrency } = useI18n();
  const { order } = props;
  const totalQty = getOrderTotalQuantity(order);
  const firstProductName = order.items?.[0]?.productName ?? '—';
  const { dayMonth } = formatOrderDateParts(order.createdAt, locale);

  return (
    <div
      onClick={(event) => { if (!shouldIgnoreCardClick(event.target)) props.onOpenOrder(order.id); }}
      className="flex flex-wrap items-center justify-between gap-3 rounded-xl border border-border bg-card px-3 py-2.5 cursor-pointer"
    >
      <div className="min-w-0 space-y-1">
        <div className="flex flex-wrap items-center gap-2">
          <span className="font-mono text-xs font-bold tabular-nums"><bdi dir="ltr">#{order.orderNumber}</bdi></span>
          <span className="text-xs text-[var(--text-secondary)] tabular-nums">{dayMonth}</span>
          <Badge tone={statusBadgeTone(order.status)} className={statusBadgeClasses(order.status)}>
            <span>{t(`orders.status.${order.status}`)}</span>
          </Badge>
          <span className={paymentBadgeClass(order.status)}>
            <bdi>{t(paymentLabelKey(order.status))}</bdi>
          </span>
        </div>
        <p className="truncate text-sm text-foreground">
          <bdi dir="auto">{firstProductName}</bdi>
          <span className="ms-2 text-xs text-muted-foreground tabular-nums">
            <bdi dir="ltr">×{formatNumber(totalQty)}</bdi>
          </span>
        </p>
      </div>
      <div className="flex items-center gap-2">
        <StripeCurrencyAmount amount={order.totalAmount || 0} formatCurrency={formatCurrency} size="sm" />
        {props.renderOrderMenu(order)}
      </div>
    </div>
  );
}

function PhoneGroupBadges(props: {
  group: PhoneCustomerGroup;
  plural: (family: 'orderCount' | 'deliveredCount' | 'cancelledCount' | 'merge', count: number) => string;
}) {
  const { group, plural } = props;
  const cancelledClass = group.cancelledCount > 0
    ? 'border-rose-500/40 bg-rose-500/15 text-rose-700 dark:text-rose-300'
    : 'border-border bg-card text-muted-foreground';

  return (
    <div className="mt-2 flex w-full min-w-0 flex-wrap items-center gap-1.5">
      <span className="inline-flex items-center rounded-full border border-border bg-muted/70 px-2 py-0.5 text-[11px] font-semibold text-foreground">{plural('orderCount', group.totalOrders)}</span>
      <span className="inline-flex items-center rounded-full border border-emerald-500/30 bg-emerald-500/10 px-2 py-0.5 text-[11px] font-semibold text-emerald-700 dark:text-emerald-400">{plural('deliveredCount', group.deliveredCount)}</span>
      <span className={`inline-flex items-center rounded-full border px-2 py-0.5 text-[11px] font-semibold ${cancelledClass}`}>{plural('cancelledCount', group.cancelledCount)}</span>
      {group.hasMultiplePendingToShip && (
        <span className="inline-flex items-center rounded-full border border-amber-500/40 bg-amber-500/15 px-2 py-0.5 text-[11px] font-semibold text-amber-800 dark:text-amber-300">{plural('merge', group.confirmedCount)}</span>
      )}
    </div>
  );
}

function PhoneGroupSection(props: {
  group: PhoneCustomerGroup;
  expanded: boolean;
  onToggle: () => void;
  onApplyPhoneFilter: (phoneKey: string) => void;
  onFilterInTable: (phoneKey: string) => void;
  onOpenOrder: (orderId: string) => void;
  renderOrderMenu: (order: OrderDTO) => React.ReactNode;
}) {
  const { t, locale, formatNumber, formatCurrency } = useI18n();
  const { group } = props;
  const lastParts = formatOrderDateParts(group.lastOrderDate, locale);
  const plural = (family: 'orderCount' | 'deliveredCount' | 'cancelledCount' | 'merge', count: number) =>
    t(`orders.phone.${family}.${new Intl.PluralRules(locale).select(count)}`, { count: formatNumber(count) });

  return (
    <section className="bg-card">
      <div className="flex items-start gap-3 px-4 py-4">
        <button
          type="button"
          aria-expanded={props.expanded}
          aria-label={t('orders.phone.toggle', { phone: group.displayPhone })}
          onClick={props.onToggle}
          className="mt-0.5 inline-flex h-8 w-8 shrink-0 items-center justify-center rounded-lg border border-border text-muted-foreground hover:bg-muted"
        >
          <ChevronDown className={`h-4 w-4 transition-transform ${props.expanded ? 'rotate-180' : ''}`} aria-hidden="true" />
        </button>

        <div className="min-w-0 flex-1 cursor-pointer" onClick={props.onToggle}>
          <div className="flex min-w-0 flex-wrap items-center gap-2">
            <bdi dir="ltr" className="font-mono text-sm font-semibold tabular-nums text-foreground [unicode-bidi:isolate]">{group.displayPhone}</bdi>
            <CustomerPhoneCluster phone={group.displayPhone} group={group} copyOnly onFilter={props.onApplyPhoneFilter} />
          </div>
          <PhoneGroupBadges group={group} plural={plural} />
          <div className="mt-1.5 flex flex-wrap items-center gap-x-2 gap-y-1 text-sm">
            <bdi className="font-semibold text-foreground">{group.primaryName || t('overview.customer')}</bdi>
            {group.primaryCity && (
              <span className="inline-flex items-center gap-1 text-xs text-[var(--text-secondary)]">
                <MapPin className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
                <bdi>{group.primaryCity}</bdi>
              </span>
            )}
          </div>
          {group.nameAliases.length > 0 && (
            <p className="mt-1 text-xs text-muted-foreground"><bdi>{t('orders.phone.aliases', { names: group.nameAliases.join(' · ') })}</bdi></p>
          )}
          <div className="mt-2 flex flex-wrap items-center gap-x-3 gap-y-1 text-xs text-[var(--text-secondary)]">
            <span className="inline-flex items-center gap-1">
              <span>{t('orders.phone.spent')}</span>
              <StripeCurrencyAmount amount={group.totalSpent} formatCurrency={formatCurrency} size="sm" />
            </span>
            <span>{t('orders.phone.lastOrder')} · <span className="tabular-nums">{lastParts.dayMonth}</span></span>
          </div>
        </div>
      </div>

      {props.expanded && (
        <div className="orders-phone-panel border-t border-border bg-muted/30 px-4 py-3 space-y-2">
          {group.orders.map((order) => (
            <PhoneGroupOrderRow key={order.id} order={order} onOpenOrder={props.onOpenOrder} renderOrderMenu={props.renderOrderMenu} />
          ))}
          <div className="flex justify-end pt-1">
            <button
              type="button"
              onClick={() => props.onFilterInTable(group.phoneKey)}
              className="inline-flex min-h-8 items-center rounded-lg border border-border bg-card px-3 py-1.5 text-xs font-semibold text-foreground hover:bg-muted"
            >
              {t('orders.phone.filterInTable')}
            </button>
          </div>
        </div>
      )}
    </section>
  );
}

export function OrdersPhoneDirectoryView(props: {
  groups: PhoneCustomerGroup[];
  expandedPhoneKeys: Set<string>;
  onToggleGroup: (phoneKey: string) => void;
  onApplyPhoneFilter: (phoneKey: string) => void;
  onFilterInTable: (phoneKey: string) => void;
  onOpenOrder: (orderId: string) => void;
  renderOrderMenu: (order: OrderDTO) => React.ReactNode;
}) {
  const { t } = useI18n();
  if (props.groups.length === 0) {
    return (
      <div className="py-12 px-6 text-center">
        <p className="text-sm font-medium text-muted-foreground">{t('orders.phone.empty')}</p>
      </div>
    );
  }
  return (
    <div className="divide-y divide-border">
      {props.groups.map((group) => (
        <PhoneGroupSection
          key={group.phoneKey}
          group={group}
          expanded={props.expandedPhoneKeys.has(group.phoneKey)}
          onToggle={() => props.onToggleGroup(group.phoneKey)}
          onApplyPhoneFilter={props.onApplyPhoneFilter}
          onFilterInTable={props.onFilterInTable}
          onOpenOrder={props.onOpenOrder}
          renderOrderMenu={props.renderOrderMenu}
        />
      ))}
    </div>
  );
}
