'use client';

import React, { useEffect, useLayoutEffect, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import {
  Check,
  CheckCircle2,
  Copy,
  Loader2,
  MapPin,
  MoreVertical,
  RotateCcw,
  Trash2,
  X,
} from 'lucide-react';
import type { OrderDTO } from '@/lib/api';
import { useDialogFocus } from '@/hooks/useDialogFocus';
import { useI18n } from '@/lib/i18n';
import { toastSuccess } from '@/lib/appToast';
import { Badge, Button } from '@/components/ui/commerce';
import {
  formatCityDisplay,
  formatMoroccanPhone,
  formatOrderFullDateTime,
  getOrderItemLineTotal,
  getOrderItemUnitPrice,
  isOrderTransitionAllowed,
  normalizePhoneKey,
  splitCurrencyParts,
  statusBadgeClasses,
  type PhoneCustomerGroup,
} from './orderUtils';

export function paymentBadgeClass(status: OrderDTO['status']): string {
  const base =
    'orders-payment-badge inline-flex items-center gap-1 rounded-md border px-2 py-0.5 text-xs font-medium leading-snug [text-decoration:none]';
  if (status === 'CANCELLED') {
    return `${base} border-rose-500/25 bg-rose-500/10 text-rose-700 dark:text-rose-300`;
  }
  if (status === 'DELIVERED') {
    return `${base} border-emerald-500/25 bg-emerald-500/10 text-emerald-800 dark:text-emerald-300`;
  }
  return `${base} border-border bg-card text-[var(--text-secondary)]`;
}

export function StripeCurrencyAmount({
  amount,
  formatCurrency,
  size = 'md',
  className = '',
}: {
  amount: number;
  formatCurrency: (val: number) => string;
  size?: 'sm' | 'md' | 'lg';
  className?: string;
}) {
  const formatted = formatCurrency(Number(amount) || 0);
  const { integerPart, suffixPart } = splitCurrencyParts(formatted);

  const intClass =
    size === 'lg'
      ? 'text-xl sm:text-2xl font-bold text-foreground'
      : size === 'sm'
        ? 'text-xs font-bold text-foreground'
        : 'text-sm font-bold text-foreground';

  const suffixClass =
    size === 'lg'
      ? 'text-xs sm:text-sm font-semibold text-muted-foreground'
      : 'text-[11px] font-medium text-muted-foreground';

  return (
    <span
      dir="ltr"
      className={`inline-flex items-baseline whitespace-nowrap tabular-nums [unicode-bidi:isolate] ${className}`}
    >
      <span className={intClass}>{integerPart}</span>
      {suffixPart && <span className={suffixClass}>{suffixPart}</span>}
    </span>
  );
}

interface OrderDetailDrawerProps {
  order: OrderDTO | null;
  isUpdating: boolean;
  onClose: () => void;
  onStatusChange: (orderId: string, nextStatus: OrderDTO['status']) => void;
  onRequestCancel: (order: OrderDTO) => void;
}

function receiptStatus(status: OrderDTO['status']): {
  tone: 'success' | 'danger' | 'warning';
  className: string;
} {
  if (status === 'DELIVERED') {
    return { tone: 'success', className: statusBadgeClasses('DELIVERED') };
  }
  if (status === 'CANCELLED') {
    return { tone: 'danger', className: statusBadgeClasses('CANCELLED') };
  }
  return { tone: 'warning', className: statusBadgeClasses('SHIPPED') };
}

export function OrderDetailDrawer({
  order,
  isUpdating,
  onClose,
  onStatusChange,
  onRequestCancel,
}: OrderDetailDrawerProps) {
  const { t, locale, formatNumber, formatCurrency } = useI18n();
  const [phoneCopied, setPhoneCopied] = useState(false);
  const isOpen = Boolean(order);
  useDialogFocus('order-detail-drawer-title', isOpen);

  useEffect(() => {
    if (!isOpen) return;
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key !== 'Escape' || isUpdating) return;
      if (document.getElementById('order-cancel-dialog-title')) return;
      event.preventDefault();
      onClose();
    };
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [isOpen, isUpdating, onClose]);

  useEffect(() => {
    if (!isOpen || typeof document === 'undefined') return;
    const { body } = document;
    const previousBodyOverflow = body.style.overflow;
    body.style.overflow = 'hidden';
    const main = document.getElementById('dashboard-main');
    const previousMainOverflow = main?.style.overflow ?? '';
    if (main) main.style.overflow = 'hidden';
    return () => {
      body.style.overflow = previousBodyOverflow;
      if (main) main.style.overflow = previousMainOverflow;
    };
  }, [isOpen]);

  useEffect(() => {
    setPhoneCopied(false);
  }, [order?.id]);

  if (!order || typeof document === 'undefined') return null;

  const customerName = order.deliveryName || t('overview.customer');
  const formattedPhone = formatMoroccanPhone(order.deliveryPhone);
  const formattedCity = formatCityDisplay(order.shippingCity);
  const fullDate = formatOrderFullDateTime(order.createdAt, locale);
  const badge = receiptStatus(order.status);
  const canDeliver = isOrderTransitionAllowed(order.status, 'DELIVERED');
  const canUndeliver = isOrderTransitionAllowed(order.status, 'CONFIRMED');
  const canDelete = isOrderTransitionAllowed(order.status, 'CANCELLED');
  const items = order.items ?? [];
  const computedSubtotal =
    typeof order.subtotalAmount === 'number' && order.subtotalAmount > 0
      ? order.subtotalAmount
      : items.reduce((sum, item) => sum + getOrderItemLineTotal(item), 0);
  const discountAmount = Number(order.discountAmount) || 0;

  const copyPhone = async () => {
    if (!formattedPhone) return;
    try {
      if (typeof navigator !== 'undefined' && navigator.clipboard?.writeText) {
        await navigator.clipboard.writeText(formattedPhone);
      }
      setPhoneCopied(true);
      toastSuccess('orders.toast.phoneCopied');
      if (typeof window !== 'undefined') {
        window.setTimeout(() => setPhoneCopied(false), 1800);
      }
    } catch {
      // Ignore clipboard permission errors silently
    }
  };

  return createPortal(
    <div
      className="fixed inset-0 z-[120] flex items-center justify-center p-4 sm:p-6 bg-black/60 backdrop-blur-xs"
      role="dialog"
      aria-modal="true"
      aria-labelledby="order-detail-drawer-title"
      onClick={(event) => {
        if (event.target === event.currentTarget && !isUpdating) onClose();
      }}
    >
      <div className="flex max-h-[calc(100dvh-2rem)] w-full max-w-lg flex-col overflow-hidden rounded-2xl border border-border bg-card text-foreground shadow-2xl">
        <header className="flex shrink-0 items-start justify-between gap-3 border-b border-border px-5 py-4">
          <div className="min-w-0 space-y-1.5">
            <h2
              id="order-detail-drawer-title"
              dir="ltr"
              className="font-mono text-base font-bold text-foreground"
            >
              <bdi>#{order.orderNumber}</bdi>
            </h2>
            <p className="text-xs tabular-nums text-muted-foreground">{fullDate}</p>
            <Badge tone={badge.tone} className={badge.className}>
              {order.status === 'DELIVERED'
                ? t('orders.status.DELIVERED')
                : order.status === 'CANCELLED'
                  ? t('orders.status.CANCELLED')
                  : t('orders.receipt.notDelivered')}
            </Badge>
          </div>
          <button
            type="button"
            onClick={onClose}
            disabled={isUpdating}
            aria-label={t('common.close')}
            className="inline-flex h-8 w-8 shrink-0 items-center justify-center rounded-lg border border-transparent text-muted-foreground hover:border-border hover:bg-muted hover:text-foreground"
          >
            <X className="h-4 w-4" aria-hidden="true" />
          </button>
        </header>

        <div className="min-h-0 flex-1 space-y-4 overflow-y-auto px-5 py-4">
          <section className="rounded-xl border border-border bg-muted/20 p-4">
            <dl className="grid grid-cols-[max-content_minmax(0,1fr)] items-baseline gap-x-3 gap-y-2.5 text-sm">
              <dt className="text-muted-foreground">{t('orders.csv.colCustomer')}</dt>
              <dd className="font-semibold text-foreground">
                <bdi>{customerName}</bdi>
              </dd>
              <dt className="text-muted-foreground">{t('orders.csv.colCity')}</dt>
              <dd className="text-foreground">
                <span className="inline-flex items-start gap-1.5">
                  <MapPin className="mt-0.5 h-3.5 w-3.5 shrink-0 text-muted-foreground" aria-hidden="true" />
                  <span className="min-w-0 break-words">
                    {formattedCity ? <bdi>{formattedCity}</bdi> : null}
                    {formattedCity && order.shippingAddress ? <span aria-hidden="true"> · </span> : null}
                    {order.shippingAddress ? <bdi dir="auto">{order.shippingAddress}</bdi> : null}
                    {!formattedCity && !order.shippingAddress ? <span>—</span> : null}
                  </span>
                </span>
              </dd>
              <dt className="text-muted-foreground">{t('orders.csv.colPhone')}</dt>
              <dd>
                <span className="inline-flex items-center gap-1.5">
                  <bdi dir="ltr" className="font-medium tabular-nums text-foreground [unicode-bidi:isolate]">
                    {formattedPhone || '—'}
                  </bdi>
                  {formattedPhone ? (
                    <button
                      type="button"
                      onClick={() => void copyPhone()}
                      aria-label={t('orders.drawer.copyPhone')}
                      className="inline-flex h-6 w-6 items-center justify-center rounded text-muted-foreground hover:bg-muted hover:text-foreground"
                    >
                      {phoneCopied ? (
                        <Check className="h-3.5 w-3.5 text-emerald-600 dark:text-emerald-400" aria-hidden="true" />
                      ) : (
                        <Copy className="h-3.5 w-3.5" aria-hidden="true" />
                      )}
                    </button>
                  ) : null}
                </span>
              </dd>
            </dl>
          </section>

          <section className="overflow-hidden rounded-xl border border-border">
            <div className="border-b border-border px-4 py-2.5 text-xs font-semibold text-muted-foreground">
              {t('orders.drawer.itemsSection')}
            </div>
            <div className="divide-y divide-border">
              {items.map((item, index) => {
                const unitPrice = getOrderItemUnitPrice(item);
                const lineTotal = getOrderItemLineTotal(item);
                const qty = Number(item.quantity) || 1;
                return (
                  <div
                    key={item.id || `${item.productName}-${index}`}
                    className="flex items-center justify-between gap-3 px-4 py-3 text-sm"
                  >
                    <div className="min-w-0 flex-1">
                      <p className="break-words font-medium text-foreground">
                        <bdi dir="auto">{item.productName}</bdi>
                      </p>
                      <p className="mt-1 text-xs text-muted-foreground">
                        <span className="me-2 inline-flex items-center rounded-md border border-border bg-muted/60 px-1.5 py-0.5 font-mono font-semibold text-foreground tabular-nums">
                          <bdi dir="ltr">×{formatNumber(qty)}</bdi>
                        </span>
                        <span dir="ltr" className="tabular-nums">
                          {formatCurrency(unitPrice)}
                        </span>
                      </p>
                    </div>
                    <StripeCurrencyAmount
                      amount={lineTotal}
                      formatCurrency={formatCurrency}
                      size="md"
                    />
                  </div>
                );
              })}
            </div>
            <div className="space-y-2 border-t border-border bg-muted/30 px-4 py-3.5">
              {discountAmount > 0 ? (
                <>
                  <div className="flex items-center justify-between text-xs text-muted-foreground">
                    <span>{t('orders.drawer.subtotal')}</span>
                    <span dir="ltr" className="tabular-nums">
                      {formatCurrency(computedSubtotal)}
                    </span>
                  </div>
                  <div className="flex items-center justify-between text-xs text-emerald-700 dark:text-emerald-400">
                    <span>{t('orders.drawer.discount')}</span>
                    <span dir="ltr" className="tabular-nums">
                      -{formatCurrency(discountAmount)}
                    </span>
                  </div>
                </>
              ) : null}
              <div className="flex items-center justify-between gap-3">
                <span className="text-sm font-semibold text-foreground">{t('orders.table.total')}</span>
                <StripeCurrencyAmount
                  amount={order.totalAmount || 0}
                  formatCurrency={formatCurrency}
                  size="lg"
                />
              </div>
            </div>
          </section>
        </div>

        {(canDeliver || canUndeliver || canDelete) && (
          <footer className="flex shrink-0 flex-wrap items-center gap-2 border-t border-border px-5 py-3.5">
            {canDelete ? (
              <button
                type="button"
                disabled={isUpdating}
                onClick={() => onRequestCancel(order)}
                className="inline-flex h-9 items-center gap-2 rounded-lg border border-rose-500/30 px-3 text-sm font-medium text-rose-600 hover:bg-rose-500/10 disabled:opacity-50 dark:text-rose-400"
              >
                <Trash2 className="h-4 w-4 shrink-0" aria-hidden="true" />
                <span>{t('orders.action.delete')}</span>
              </button>
            ) : null}
            <div className="ms-auto flex flex-wrap items-center justify-end gap-2">
              {canUndeliver ? (
                <Button
                  type="button"
                  variant={canDeliver ? 'secondary' : 'primary'}
                  disabled={isUpdating}
                  onClick={() => onStatusChange(order.id, 'CONFIRMED')}
                  className="!min-h-9 !px-3 !py-1.5 !text-xs"
                >
                  {isUpdating && !canDeliver ? (
                    <Loader2 className="h-3.5 w-3.5 animate-spin" aria-hidden="true" />
                  ) : (
                    <RotateCcw className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
                  )}
                  <span>{t('orders.action.markUndelivered')}</span>
                </Button>
              ) : null}
              {canDeliver ? (
                <Button
                  type="button"
                  variant="primary"
                  disabled={isUpdating}
                  onClick={() => onStatusChange(order.id, 'DELIVERED')}
                  className="!min-h-9 !px-3 !py-1.5 !text-xs"
                >
                  {isUpdating ? (
                    <Loader2 className="h-3.5 w-3.5 animate-spin" aria-hidden="true" />
                  ) : (
                    <CheckCircle2 className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
                  )}
                  <span>{t('orders.action.markDelivered')}</span>
                </Button>
              ) : null}
            </div>
          </footer>
        )}
      </div>
    </div>,
    document.body,
  );
}

export function CustomerPhoneCluster({
  phone,
  group,
  onFilter,
  copyOnly = false,
  hideRepeatBadge = false,
}: {
  phone: string | null | undefined;
  group?: PhoneCustomerGroup | null;
  onFilter: (phoneKey: string) => void;
  copyOnly?: boolean;
  hideRepeatBadge?: boolean;
}) {
  const { t, locale, formatNumber } = useI18n();
  const [copied, setCopied] = useState(false);
  const formatted = formatMoroccanPhone(phone);
  const phoneKey = normalizePhoneKey(phone);
  if (!formatted || !phoneKey) return null;

  const repeatLabel = () => {
    if (!group || group.totalOrders < 2) return '';
    const category = new Intl.PluralRules(locale).select(group.totalOrders);
    return t(`orders.phone.repeatBadge.${category}`, { count: formatNumber(group.totalOrders) });
  };

  const copyPhone = async (event: React.MouseEvent) => {
    event.stopPropagation();
    try {
      if (typeof navigator !== 'undefined' && navigator.clipboard?.writeText) {
        await navigator.clipboard.writeText(formatted);
      }
      setCopied(true);
      toastSuccess('orders.toast.phoneCopied');
      if (typeof window !== 'undefined') {
        window.setTimeout(() => setCopied(false), 1800);
      }
    } catch {
      // Ignore clipboard permission errors silently
    }
  };

  const filter = (event: React.MouseEvent) => {
    event.stopPropagation();
    onFilter(phoneKey);
  };

  const repeatTone =
    group && group.cancelledCount > 0
      ? 'border-amber-500/40 bg-amber-500/15 text-amber-800 dark:text-amber-300'
      : 'border-border bg-muted/70 text-foreground';

  return (
    <span className="inline-flex w-full max-w-full flex-wrap items-center gap-1">
      {!copyOnly && (
        <button
          type="button"
          dir="ltr"
          onClick={filter}
          className="font-mono text-[13px] font-semibold leading-tight tabular-nums text-foreground [unicode-bidi:isolate] hover:text-primary hover:underline"
        >
          <bdi dir="ltr">{formatted}</bdi>
        </button>
      )}
      <button
        type="button"
        onClick={(event) => void copyPhone(event)}
        aria-label={t('orders.drawer.copyPhone')}
        className="inline-flex h-5 w-5 items-center justify-center rounded text-muted-foreground hover:bg-muted hover:text-foreground"
      >
        {copied ? (
          <Check className="h-3 w-3 text-emerald-600 dark:text-emerald-400" aria-hidden="true" />
        ) : (
          <Copy className="h-3 w-3" aria-hidden="true" />
        )}
      </button>
      {!copyOnly && !hideRepeatBadge && group && group.totalOrders > 1 && (
        <button
          type="button"
          onClick={filter}
          className={`inline-flex max-w-full shrink-0 items-center rounded-full border px-1.5 py-0.5 text-[11px] font-semibold leading-none ${repeatTone}`}
        >
          {repeatLabel()}
        </button>
      )}
    </span>
  );
}

export type OrderMenuAnchor = {
  orderId: string;
  top: number;
  right: number;
  bottom: number;
  left: number;
};

function placeOrderMenu(
  rect: Pick<OrderMenuAnchor, 'top' | 'right' | 'bottom' | 'left'>,
  width: number,
  height: number,
) {
  const margin = 8;
  let top = rect.bottom + 6;
  if (top + height > window.innerHeight - margin) {
    const above = rect.top - height - 6;
    top = above >= margin ? above : Math.max(margin, window.innerHeight - height - margin);
  }
  const rtl = document.documentElement.dir === 'rtl';
  let left = rtl ? rect.left : rect.right - width;
  left = Math.min(Math.max(margin, left), window.innerWidth - width - margin);
  return { top, left };
}

function visibleTriggerRect(orderId: string): Pick<OrderMenuAnchor, 'top' | 'right' | 'bottom' | 'left'> | null {
  const nodes = document.querySelectorAll(`[data-order-menu-trigger="${CSS.escape(orderId)}"]`);
  for (const node of nodes) {
    if (!(node instanceof HTMLElement) || node.offsetParent === null) continue;
    const rect = node.getBoundingClientRect();
    return { top: rect.top, right: rect.right, bottom: rect.bottom, left: rect.left };
  }
  return null;
}

export function OrderMenuTrigger({
  order,
  isUpdating,
  expanded,
  onToggle,
}: {
  order: OrderDTO;
  isUpdating: boolean;
  expanded: boolean;
  onToggle: (anchor: OrderMenuAnchor | null) => void;
}) {
  const { t } = useI18n();
  const canDeliver = isOrderTransitionAllowed(order.status, 'DELIVERED');
  const canUndeliver = isOrderTransitionAllowed(order.status, 'CONFIRMED');
  const canDelete = isOrderTransitionAllowed(order.status, 'CANCELLED');
  const hasActions = canDeliver || canUndeliver || canDelete;

  return (
    <button
      type="button"
      data-order-menu-trigger={order.id}
      aria-haspopup="menu"
      aria-expanded={expanded}
      disabled={!hasActions || isUpdating}
      aria-label={t('orders.menu.label', { number: String(order.orderNumber) })}
      onClick={(event) => {
        event.stopPropagation();
        if (!hasActions) return;
        if (expanded) {
          onToggle(null);
          return;
        }
        const rect = event.currentTarget.getBoundingClientRect();
        onToggle({
          orderId: order.id,
          top: rect.top,
          right: rect.right,
          bottom: rect.bottom,
          left: rect.left,
        });
      }}
      className="inline-flex h-8 w-8 items-center justify-center rounded-lg border border-transparent text-muted-foreground hover:border-border hover:bg-muted hover:text-foreground disabled:opacity-50"
    >
      {isUpdating ? (
        <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" />
      ) : (
        <MoreVertical className="h-4 w-4" aria-hidden="true" />
      )}
    </button>
  );
}

export function OrderActionsMenu({
  order,
  anchor,
  isUpdating,
  onClose,
  onDeliver,
  onUndeliver,
  onDelete,
}: {
  order: OrderDTO | null;
  anchor: OrderMenuAnchor | null;
  isUpdating: boolean;
  onClose: () => void;
  onDeliver: () => void;
  onUndeliver: () => void;
  onDelete: () => void;
}) {
  const { t } = useI18n();
  const menuRef = useRef<HTMLDivElement>(null);
  const [box, setBox] = useState<{ key: string; top: number; left: number } | null>(null);
  const open = Boolean(order && anchor);
  const anchorKey = anchor
    ? `${anchor.orderId}:${anchor.top}:${anchor.right}:${anchor.bottom}:${anchor.left}`
    : '';

  useLayoutEffect(() => {
    if (!open || !order || !anchor) {
      setBox(null);
      return;
    }
    const key = `${anchor.orderId}:${anchor.top}:${anchor.right}:${anchor.bottom}:${anchor.left}`;
    const place = () => {
      const rect = visibleTriggerRect(order.id) ?? anchor;
      const menu = menuRef.current;
      const width = menu?.offsetWidth || 256;
      const height = menu?.offsetHeight || 148;
      const next = placeOrderMenu(rect, width, height);
      setBox({ key, top: next.top, left: next.left });
    };
    place();
    const onKey = (event: KeyboardEvent) => {
      if (event.key !== 'Escape') return;
      event.preventDefault();
      onClose();
    };
    const onPointer = (event: MouseEvent) => {
      const target = event.target;
      if (!(target instanceof Node)) return;
      if (menuRef.current?.contains(target)) return;
      if (target instanceof Element && target.closest('[data-order-menu-trigger]')) return;
      onClose();
    };
    window.addEventListener('keydown', onKey);
    window.addEventListener('mousedown', onPointer);
    window.addEventListener('resize', place);
    window.addEventListener('scroll', place, true);
    return () => {
      window.removeEventListener('keydown', onKey);
      window.removeEventListener('mousedown', onPointer);
      window.removeEventListener('resize', place);
      window.removeEventListener('scroll', place, true);
    };
  }, [open, order, anchor, onClose]);

  if (!order || !anchor || typeof document === 'undefined') return null;

  const canDeliver = isOrderTransitionAllowed(order.status, 'DELIVERED');
  const canUndeliver = isOrderTransitionAllowed(order.status, 'CONFIRMED');
  const canDelete = isOrderTransitionAllowed(order.status, 'CANCELLED');
  if (!canDeliver && !canUndeliver && !canDelete) return null;

  const estimate = placeOrderMenu(anchor, 256, 148);
  const position = box?.key === anchorKey ? box : { top: estimate.top, left: estimate.left };
  const run = (action: () => void) => {
    onClose();
    action();
  };

  return createPortal(
    <div
      ref={menuRef}
      role="menu"
      aria-label={t('orders.menu.label', { number: String(order.orderNumber) })}
      style={{
        position: 'fixed',
        top: position.top,
        left: position.left,
        width: 256,
        zIndex: 90,
      }}
      className="overflow-hidden rounded-xl border border-border bg-card py-1 text-foreground shadow-lg"
    >
      {canDeliver ? (
        <button
          type="button"
          role="menuitem"
          disabled={isUpdating}
          className="flex w-full items-center gap-2 px-3 py-2 text-start text-sm hover:bg-muted disabled:opacity-50"
          onClick={() => run(onDeliver)}
        >
          <CheckCircle2 className="h-4 w-4 shrink-0 text-emerald-600 dark:text-emerald-400" aria-hidden="true" />
          <span>{t('orders.action.markDelivered')}</span>
        </button>
      ) : null}
      {canUndeliver ? (
        <button
          type="button"
          role="menuitem"
          disabled={isUpdating}
          className="flex w-full items-center gap-2 px-3 py-2 text-start text-sm hover:bg-muted disabled:opacity-50"
          onClick={() => run(onUndeliver)}
        >
          <RotateCcw className="h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
          <span>{t('orders.action.markUndelivered')}</span>
        </button>
      ) : null}
      {canDelete ? (
        <>
          {(canDeliver || canUndeliver) && <div className="my-1 border-t border-border" role="separator" />}
          <button
            type="button"
            role="menuitem"
            disabled={isUpdating}
            className="flex w-full items-center gap-2 px-3 py-2 text-start text-sm font-medium text-rose-600 hover:bg-rose-500/10 disabled:opacity-50 dark:text-rose-400"
            onClick={() => run(onDelete)}
          >
            <Trash2 className="h-4 w-4 shrink-0" aria-hidden="true" />
            <span>{t('orders.action.delete')}</span>
          </button>
        </>
      ) : null}
    </div>,
    document.body,
  );
}
