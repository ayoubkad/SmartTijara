import React, { memo, useMemo } from 'react';
import { OrderDTO } from '@/lib/api';

export const CustomerSummaryChips = memo(function CustomerSummaryChips({
  orders,
  isLoading,
}: {
  orders: OrderDTO[];
  isLoading: boolean;
}) {
  const summary = useMemo(() => {
    const valid = orders.filter((order) => order.status !== 'CANCELLED');
    const total = valid.reduce(
      (sum, order) => sum + Number(order.totalAmount || 0),
      0,
    );
    return {
      count: valid.length,
      total,
      average: valid.length ? total / valid.length : null,
    };
  }, [orders]);
  return (
    <dl className="grid grid-cols-2 gap-2">
      <div className="rounded-xl bg-white p-3">
        <dt className="text-xs text-muted-foreground">Commandes</dt>
        <dd className="mt-1 text-lg font-semibold text-foreground">
          {isLoading ? '…' : summary.count}
        </dd>
      </div>
      <div className="min-w-0 rounded-xl bg-white p-3">
        <dt className="text-xs text-muted-foreground">Total dépensé</dt>
        <dd className="mt-1 break-words text-lg font-semibold text-foreground">
          {isLoading
            ? '…'
            : summary.total.toLocaleString('fr-FR', {
                maximumFractionDigits: 2,
              })}
          <span className="ml-1 text-xs font-normal text-muted-foreground">MAD</span>
        </dd>
      </div>
      <div className="col-span-2 flex justify-between gap-3 px-1 text-xs text-muted-foreground">
        <dt>Panier moyen · hors annulations</dt>
        <dd className="shrink-0">
          {isLoading
            ? '…'
            : summary.average === null
              ? '—'
              : `${summary.average.toLocaleString('fr-FR', { maximumFractionDigits: 2 })} MAD`}
        </dd>
      </div>
    </dl>
  );
});
