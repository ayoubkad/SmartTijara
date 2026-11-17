'use client';

import React from 'react';
import Link from 'next/link';
import { Banknote, MapPin } from 'lucide-react';
import type { OrderDTO } from '@/lib/api';
import { useI18n } from '@/lib/i18n';
import { Badge, Table } from '@/components/ui/commerce';
import {
  formatCityDisplay,
  formatOrderDateParts,
  getOrderTotalQuantity,
  normalizePhoneKey,
  paymentLabelKey,
  statusBadgeClasses,
  statusBadgeTone,
  type PhoneCustomerGroup,
} from '../orderUtils';
import { CustomerPhoneCluster, paymentBadgeClass, StripeCurrencyAmount } from '../OrderDetailDrawer';

interface OrdersTableViewProps {
  filteredOrders: OrderDTO[];
  phoneGroupByKey: Map<string, PhoneCustomerGroup>;
  activePhoneFilter: string | null;
  highlightedOrderId?: string | null;
  onApplyPhoneFilter: (phoneKey: string) => void;
  onOpenOrder: (orderId: string) => void;
  renderOrderMenu: (order: OrderDTO) => React.ReactNode;
}

function shouldIgnoreRowClick(target: EventTarget | null): boolean {
  if (!(target instanceof Element)) return false;
  return Boolean(target.closest('button, a, input, label, [role="checkbox"], [role="combobox"]'));
}

function codFullLabelKey(status: OrderDTO['status']): string {
  if (status === 'DELIVERED') return 'orders.cod.collectedFull';
  if (status === 'CANCELLED') return 'orders.cod.voidFull';
  return 'orders.cod.pendingFull';
}

function OrderCustomerCell(props: {
  order: OrderDTO;
  phoneGroup: PhoneCustomerGroup | undefined;
  hideRepeatBadge: boolean;
  onApplyPhoneFilter: (phoneKey: string) => void;
}) {
  const { t } = useI18n();
  const { order } = props;
  const customerDisplayName = order.deliveryName || t('overview.customer');
  const formattedCity = formatCityDisplay(order.shippingCity);

  return (
    <td className="w-[210px] max-w-[210px] px-3 py-3.5 align-middle">
      <div className="truncate font-medium text-foreground whitespace-nowrap" title={customerDisplayName}>
        {order.conversationId ? (
          <Link href={`/dashboard/customers?selected=${encodeURIComponent(order.conversationId)}`} onClick={(e) => e.stopPropagation()} className="hover:text-primary hover:underline">
            <bdi>{customerDisplayName}</bdi>
          </Link>
        ) : (
          <bdi>{customerDisplayName}</bdi>
        )}
      </div>
      {formattedCity && (
        <div className="mt-0.5 flex items-center gap-1 text-[13.5px] leading-tight text-[var(--text-secondary)] min-w-0" title={formattedCity}>
          <MapPin className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
          <span className="truncate whitespace-nowrap"><bdi>{formattedCity}</bdi></span>
        </div>
      )}
      <div className="mt-0.5">
        <CustomerPhoneCluster
          phone={order.deliveryPhone}
          group={props.phoneGroup}
          hideRepeatBadge={props.hideRepeatBadge}
          onFilter={props.onApplyPhoneFilter}
        />
      </div>
    </td>
  );
}

function OrderDesktopRow(props: {
  order: OrderDTO;
  phoneGroup: PhoneCustomerGroup | undefined;
  hideRepeatBadge: boolean;
  isHighlighted: boolean;
  onApplyPhoneFilter: (phoneKey: string) => void;
  onOpenOrder: (orderId: string) => void;
  renderOrderMenu: (order: OrderDTO) => React.ReactNode;
}) {
  const { t, locale, formatNumber, formatCurrency } = useI18n();
  const { order } = props;
  const totalQty = getOrderTotalQuantity(order);
  const { dayMonth, time } = formatOrderDateParts(order.createdAt, locale);
  const firstProductName = order.items?.[0]?.productName ?? '—';
  const itemsLabel = t(`orders.itemsCount.${new Intl.PluralRules(locale).select(totalQty)}`, { count: formatNumber(totalQty) });

  return (
    <tr
      data-selected={props.isHighlighted ? 'true' : undefined}
      onClick={(e) => { if (!shouldIgnoreRowClick(e.target)) props.onOpenOrder(order.id); }}
      className="group min-h-[72px] cursor-pointer transition-colors hover:bg-slate-50/70 dark:hover:bg-white/[0.04]"
    >
      <td className="w-[112px] px-3 py-3.5 align-middle">
        <button
          type="button"
          onClick={(e) => { e.stopPropagation(); props.onOpenOrder(order.id); }}
          aria-label={t('orders.drawer.openDetails', { number: String(order.orderNumber) })}
          className="font-mono text-xs font-bold text-foreground hover:text-primary hover:underline whitespace-nowrap tabular-nums text-start"
        >
          <bdi dir="ltr" className="[unicode-bidi:isolate]">#{order.orderNumber}</bdi>
        </button>
        <div className="mt-0.5 text-[13.5px] leading-tight text-[var(--text-secondary)] whitespace-nowrap tabular-nums">{dayMonth}</div>
        {time && (
          <div dir="ltr" className="text-xs leading-tight text-[var(--text-secondary)] whitespace-nowrap tabular-nums [unicode-bidi:isolate] text-start">
            {time}
          </div>
        )}
      </td>

      <OrderCustomerCell
        order={order}
        phoneGroup={props.phoneGroup}
        hideRepeatBadge={props.hideRepeatBadge}
        onApplyPhoneFilter={props.onApplyPhoneFilter}
      />

      <td className="min-w-[125px] px-3 py-3.5 align-middle text-start">
        <div className="flex flex-col items-start min-w-0 max-w-full">
          <div className="max-w-full truncate text-sm font-medium text-foreground whitespace-nowrap" title={firstProductName}>
            <bdi dir="auto">{firstProductName}</bdi>
          </div>
          <div className="mt-0.5 inline-flex items-center gap-1.5 text-[13px] leading-tight text-[var(--text-secondary)] whitespace-nowrap tabular-nums">
            <span className="inline-flex items-center rounded border border-border bg-muted/60 px-1.5 py-0.2 font-mono text-xs font-semibold text-foreground tabular-nums">
              <bdi dir="ltr">×{formatNumber(totalQty)}</bdi>
            </span>
            <span>{itemsLabel}</span>
          </div>
        </div>
      </td>

      <td className="w-[168px] px-3 py-3.5 align-middle">
        <span title={t(codFullLabelKey(order.status))} className={paymentBadgeClass(order.status)}>
          <Banknote className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
          <bdi>{t(paymentLabelKey(order.status))}</bdi>
        </span>
      </td>

      <td className="w-[156px] min-w-[156px] px-3 py-3.5 align-middle text-end whitespace-nowrap">
        <StripeCurrencyAmount amount={order.totalAmount || 0} formatCurrency={formatCurrency} size="md" />
      </td>

      <td className="w-[120px] min-w-[120px] px-3 py-3.5 align-middle whitespace-nowrap">
        <Badge tone={statusBadgeTone(order.status)} className={`${statusBadgeClasses(order.status)} whitespace-nowrap`}>
          <span aria-hidden="true" className="h-1.5 w-1.5 shrink-0 rounded-full bg-current" />
          <span className="whitespace-nowrap">{t(`orders.status.${order.status}`)}</span>
        </Badge>
      </td>

      <td className="commerce-orders-sticky-action w-[64px] min-w-[64px] px-2 py-3.5 align-middle text-end whitespace-nowrap">
        {props.renderOrderMenu(order)}
      </td>
    </tr>
  );
}

function OrderMobileCard(props: {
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
  const formattedCity = formatCityDisplay(order.shippingCity);
  const itemsLabel = t(`orders.itemsCount.${new Intl.PluralRules(locale).select(totalQty)}`, { count: formatNumber(totalQty) });

  return (
    <div
      onClick={(e) => { if (!shouldIgnoreRowClick(e.target)) props.onOpenOrder(order.id); }}
      className="p-4 space-y-2.5 cursor-pointer hover:bg-slate-50/70 dark:hover:bg-white/[0.03]"
    >
      <div className="flex items-center justify-between gap-2">
        <button type="button" onClick={() => props.onOpenOrder(order.id)} className="font-mono text-xs font-bold text-foreground hover:text-primary hover:underline tabular-nums">
          <bdi dir="ltr">#{order.orderNumber}</bdi>
        </button>
        <div className="flex items-center gap-2">
          <Badge tone={statusBadgeTone(order.status)} className={statusBadgeClasses(order.status)}>
            <span aria-hidden="true" className="h-1.5 w-1.5 shrink-0 rounded-full bg-current" />
            <span>{t(`orders.status.${order.status}`)}</span>
          </Badge>
          {props.renderOrderMenu(order)}
        </div>
      </div>

      <div className="flex items-center justify-between gap-2">
        <span className="text-sm font-semibold text-foreground"><bdi>{order.deliveryName || t('overview.customer')}</bdi></span>
        <StripeCurrencyAmount amount={order.totalAmount || 0} formatCurrency={formatCurrency} size="md" />
      </div>

      <div className="flex flex-wrap items-center justify-between gap-2 text-xs text-[var(--text-secondary)]">
        <span>{t(paymentLabelKey(order.status))} · {itemsLabel}</span>
        <div className="flex flex-wrap items-center gap-2">
          {formattedCity && <bdi>{formattedCity}</bdi>}
          <CustomerPhoneCluster
            phone={order.deliveryPhone}
            group={props.phoneGroup}
            hideRepeatBadge={props.hideRepeatBadge}
            onFilter={props.onApplyPhoneFilter}
          />
        </div>
      </div>
    </div>
  );
}

export function OrdersTableView(props: OrdersTableViewProps) {
  const { t } = useI18n();
  const hideRepeatBadge = Boolean(props.activePhoneFilter);

  return (
    <>
      <div className="hidden md:block max-h-[calc(100dvh-280px)] min-h-[380px] overflow-auto custom-scrollbar">
        <Table className="commerce-orders-table table-fixed w-full min-w-[1040px]">
          <colgroup>
            <col className="w-[112px]" />
            <col className="w-[210px]" />
            <col className="min-w-[140px]" />
            <col className="w-[168px]" />
            <col className="w-[156px]" />
            <col className="w-[120px]" />
            <col className="w-[64px]" />
          </colgroup>
          <thead className="sticky top-0 z-20 bg-card shadow-[0_1px_0_0_hsl(var(--border))]">
            <tr className="border-b border-border bg-slate-50/95 dark:bg-[var(--surface-2)] text-xs font-semibold uppercase tracking-wider text-muted-foreground">
              <th scope="col" className="!bg-inherit w-[112px] px-3 py-3 text-start whitespace-nowrap">{t('orders.table.order')}</th>
              <th scope="col" className="!bg-inherit w-[210px] px-3 py-3 text-start whitespace-nowrap">{t('orders.table.customer')}</th>
              <th scope="col" className="!bg-inherit min-w-[140px] px-3 py-3 text-start whitespace-nowrap">{t('orders.table.items')}</th>
              <th scope="col" className="!bg-inherit w-[168px] px-3 py-3 text-start whitespace-nowrap">{t('orders.table.cod')}</th>
              <th scope="col" className="!bg-inherit w-[156px] min-w-[156px] px-3 py-3 text-end whitespace-nowrap">{t('orders.table.total')}</th>
              <th scope="col" className="!bg-inherit w-[120px] min-w-[120px] px-3 py-3 text-start whitespace-nowrap">{t('orders.table.status')}</th>
              <th scope="col" className="commerce-orders-sticky-action w-[64px] min-w-[64px] px-3 py-3 text-end whitespace-nowrap">{t('orders.table.actions')}</th>
            </tr>
          </thead>
          <tbody className="divide-y divide-border/60">
            {props.filteredOrders.map((order) => (
              <OrderDesktopRow
                key={order.id}
                order={order}
                phoneGroup={props.phoneGroupByKey.get(normalizePhoneKey(order.deliveryPhone))}
                hideRepeatBadge={hideRepeatBadge}
                isHighlighted={props.highlightedOrderId === order.id}
                onApplyPhoneFilter={props.onApplyPhoneFilter}
                onOpenOrder={props.onOpenOrder}
                renderOrderMenu={props.renderOrderMenu}
              />
            ))}
          </tbody>
        </Table>
      </div>

      <div className="divide-y divide-border md:hidden">
        {props.filteredOrders.map((order) => (
          <OrderMobileCard
            key={order.id}
            order={order}
            phoneGroup={props.phoneGroupByKey.get(normalizePhoneKey(order.deliveryPhone))}
            hideRepeatBadge={hideRepeatBadge}
            onApplyPhoneFilter={props.onApplyPhoneFilter}
            onOpenOrder={props.onOpenOrder}
            renderOrderMenu={props.renderOrderMenu}
          />
        ))}
      </div>
    </>
  );
}
