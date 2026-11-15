'use client';

import React from 'react';
import { AlertTriangle, Loader2, Trash2, XCircle } from 'lucide-react';
import type { OrderDTO } from '@/lib/api';
import { useI18n } from '@/lib/i18n';
import { Button, GlassSurface } from '@/components/ui/commerce';

interface OrderCancelDialogProps {
  orders: OrderDTO[];
  isConfirming: boolean;
  onClose: () => void;
  onConfirm: () => void;
}

function hasShippedOrDelivered(orders: OrderDTO[]): boolean {
  return orders.some((o) => o.status === 'SHIPPED' || o.status === 'DELIVERED');
}

function resolveWarningKey(orders: OrderDTO[], isRisky: boolean): string {
  if (orders.length === 1) {
    return isRisky ? 'orders.cancelDialog.warningShipped' : 'orders.cancelDialog.warningConfirmed';
  }
  return isRisky ? 'orders.cancelDialog.warningBulkShipped' : 'orders.cancelDialog.warningBulkConfirmed';
}

export function OrderCancelDialog({ orders, isConfirming, onClose, onConfirm }: OrderCancelDialogProps) {
  const { t } = useI18n();
  const isSingle = orders.length === 1;
  const isRisky = hasShippedOrDelivered(orders);
  const warningClass = isRisky
    ? 'border-amber-500/35 bg-amber-500/10 text-amber-800 dark:text-amber-300 font-medium'
    : 'border-rose-500/25 bg-rose-500/8 text-[var(--text-secondary)]';

  return (
    <div className="fixed inset-0 z-[140] flex items-center justify-center p-4" role="dialog" aria-modal="true" aria-labelledby="order-cancel-dialog-title">
      <button
        type="button"
        className="ui-dialog-backdrop absolute inset-0"
        onClick={() => { if (!isConfirming) onClose(); }}
        aria-label={t('orders.cancelDialog.back')}
      />
      <GlassSurface variant="dialog" className="animate-scale-in relative z-10 w-full max-w-md overflow-hidden p-6 space-y-4">
        <div className="flex items-start gap-3.5">
          <div className="flex h-11 w-11 shrink-0 items-center justify-center rounded-xl border border-rose-500/30 bg-rose-500/10 text-rose-600 dark:text-rose-400">
            {isRisky ? <AlertTriangle className="h-5 w-5" aria-hidden="true" /> : <XCircle className="h-5 w-5" aria-hidden="true" />}
          </div>
          <div className="min-w-0 flex-1">
            <h2 id="order-cancel-dialog-title" className="text-base font-semibold text-foreground">
              {isSingle ? t('orders.cancelDialog.titleSingle') : t('orders.cancelDialog.titleBulk')}
            </h2>
            {isSingle ? (
              <p className="mt-1 flex flex-wrap items-center gap-1.5 text-sm font-medium text-foreground">
                <span className="font-mono font-bold tabular-nums"><bdi dir="ltr">#{orders[0].orderNumber}</bdi></span>
                <span aria-hidden="true" className="text-muted-foreground">·</span>
                <span><bdi>{orders[0].deliveryName || t('overview.customer')}</bdi></span>
              </p>
            ) : (
              <p className="mt-1 text-xs font-mono text-[var(--text-secondary)] break-words">
                {orders.map((o) => `#${o.orderNumber}`).join(', ')}
              </p>
            )}
          </div>
        </div>

        <div className={`rounded-xl border p-3.5 text-xs sm:text-sm leading-relaxed ${warningClass}`}>
          {t(resolveWarningKey(orders, isRisky))}
        </div>

        <div className="flex items-center justify-end gap-2.5 pt-2">
          <Button type="button" variant="secondary" disabled={isConfirming} onClick={onClose}>
            {t('orders.cancelDialog.back')}
          </Button>
          <Button type="button" variant="danger" disabled={isConfirming} onClick={onConfirm}>
            {isConfirming ? <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" /> : <Trash2 className="h-4 w-4" aria-hidden="true" />}
            <span>{isSingle ? t('orders.cancelDialog.confirm') : t('orders.cancelDialog.confirmBulk')}</span>
          </Button>
        </div>
      </GlassSurface>
    </div>
  );
}
