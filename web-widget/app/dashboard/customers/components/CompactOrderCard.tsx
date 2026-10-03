import { Badge, type BadgeTone } from '@/components/ui/commerce';
import React, { memo } from 'react';
import { CheckCircle2, ChevronDown, CircleHelp, PackageCheck, Truck, XCircle } from 'lucide-react';
import { OrderDTO } from '@/lib/api';
import { getContactPhone } from '@/lib/customerContact';

const STATUS = {
  CONFIRMED: { label: 'Confirmée', tone: 'success', icon: CheckCircle2 },
  SHIPPED: { label: 'Expédiée', tone: 'info', icon: Truck },
  DELIVERED: { label: 'Livrée', tone: 'success', icon: PackageCheck },
  CANCELLED: { label: 'Annulée', tone: 'danger', icon: XCircle },
};

export function OrderStatusBadge({ status }: { status: OrderDTO['status'] }) {
  const meta = STATUS[status] ?? {
    label: status,
    tone: 'neutral',
    icon: CircleHelp,
  };
  const Icon = meta.icon;
  return (
    <Badge tone={meta.tone as BadgeTone}>
      <Icon className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
      {meta.label}
    </Badge>
  );
}

export const CompactOrderCard = memo(function CompactOrderCard({
  order,
  isUpdating,
  onUpdateStatus,
}: {
  order: OrderDTO;
  isUpdating: boolean;
  onUpdateStatus: (orderId: string, status: OrderDTO['status']) => void;
}) {
  const money = (value: number) =>
    `${Number(value || 0).toLocaleString('fr-FR')} ${order.currency || 'MAD'}`;
  const productSummary =
    order.items
      ?.map((item) => `${item.quantity} × ${item.productName}`)
      .join(', ') || 'Article standard';
  const deliveryPhone = getContactPhone(order.deliveryPhone);
  return (
    <details className="group rounded-lg border border-border bg-white open:border-primary/30">
      <summary className="cursor-pointer list-none rounded-lg p-3 focus-visible:outline focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-primaire [&::-webkit-details-marker]:hidden">
        <div className="flex items-center justify-between gap-2">
          <span
            className="truncate text-sm font-semibold text-foreground"
            title={`Commande #${order.orderNumber}`}
          >
            Commande #{order.orderNumber}
          </span>
          <OrderStatusBadge status={order.status} />
        </div>
        <div className="mt-1.5 flex items-baseline justify-between gap-2">
          <span className="min-w-0 break-words text-sm text-foreground">
            <span className="text-xs text-muted-foreground">Total · </span>
            <span className="font-semibold tabular-nums">{money(order.totalAmount)}</span>
          </span>
          <time
            dateTime={order.createdAt}
            className="shrink-0 text-xs text-muted-foreground"
          >
            {new Date(order.createdAt).toLocaleDateString('fr-FR', {
              day: 'numeric',
              month: 'short',
              year: 'numeric',
            })}
          </time>
        </div>
        <p
          className="mt-1.5 truncate text-xs leading-5 text-muted-foreground"
          title={productSummary}
        >
          {productSummary}
        </p>
        <span className="mt-2 flex items-center gap-1 text-xs font-medium text-primaire">
          <ChevronDown className="h-3 w-3 transition-transform group-open:rotate-180" />
          <span className="group-open:hidden">Voir les détails</span>
          <span className="hidden group-open:inline">Masquer les détails</span>
        </span>
      </summary>
      <div className="space-y-3 border-t border-border px-3 pb-3 pt-2.5 text-xs text-muted-foreground">
        {/* 1. Articles */}
        <div className="space-y-1.5">
          <ul className="space-y-2">
            {order.items?.map((item) => {
              const lineTotal =
                item.lineTotal ??
                item.subtotal ??
                Number(item.quantity || 1) * Number(item.agreedUnitPrice || 0);

              return (
                <li
                  key={item.id}
                  className="flex items-start justify-between gap-3 rounded-md border border-border/60 bg-muted/30 p-2.5"
                >
                  <div className="min-w-0 flex-1">
                    <p className="break-words font-medium leading-snug text-foreground">
                      {item.productName}
                    </p>
                    <div className="mt-1 flex flex-wrap items-center gap-1.5 text-xs text-muted-foreground">
                      <span className="inline-flex items-center rounded bg-muted px-1.5 py-0.5 text-xs font-semibold text-foreground">
                        Qté : {item.quantity}
                      </span>
                      <span aria-hidden>·</span>
                      <span>{money(item.agreedUnitPrice)} / unité</span>
                    </div>
                  </div>
                  <div className="shrink-0 text-right">
                    <span className="block text-xs text-muted-foreground">Total ligne</span>
                    <span className="block font-semibold tabular-nums text-foreground">
                      {money(lineTotal)}
                    </span>
                  </div>
                </li>
              );
            })}
          </ul>
        </div>

        {/* 2. Totals */}
        <div className="rounded-md border border-border/60 bg-muted/40 p-2.5">
          <dl className="space-y-1.5">
            <div className="flex justify-between gap-2">
              <dt className="text-muted-foreground">Sous-total</dt>
              <dd className="tabular-nums">{money(order.subtotalAmount)}</dd>
            </div>
            {Number(order.discountAmount) > 0 && (
              <div className="flex justify-between gap-2 text-success">
                <dt>Remise</dt>
                <dd className="tabular-nums">−{money(order.discountAmount)}</dd>
              </div>
            )}
            <div className="flex justify-between gap-2 border-t border-border/60 pt-1 font-semibold text-foreground">
              <dt>Total commande</dt>
              <dd className="tabular-nums">{money(order.totalAmount)}</dd>
            </div>
          </dl>
        </div>

        {/* 3. Delivery & 4. Address */}
        <div className="space-y-2.5 rounded-md border border-border/60 bg-white p-2.5">
          <div className="space-y-1">
            <span className="block text-xs font-semibold uppercase tracking-wider text-primaire">
              Livraison
            </span>
            <p className="font-medium text-foreground">
              Paiement à la livraison (COD)
            </p>
            {(order.deliveryName || deliveryPhone) && (
              <div className="flex flex-wrap items-center gap-x-2 text-muted-foreground">
                {order.deliveryName && (
                  <span className="font-medium text-foreground">{order.deliveryName}</span>
                )}
                {deliveryPhone && (
                  <span dir="ltr" className="break-words tabular-nums text-muted-foreground">
                    {deliveryPhone.display}
                  </span>
                )}
              </div>
            )}
          </div>

          <div className="border-t border-border/50 pt-2 space-y-1">
            <span className="block text-xs font-semibold uppercase tracking-wider text-primaire">
              Adresse de livraison
            </span>
            <p className="break-words text-foreground leading-relaxed">
              {order.shippingAddress || 'Adresse non renseignée'}
              {order.shippingCity && (
                <span className="block font-medium text-foreground">{order.shippingCity}</span>
              )}
            </p>
          </div>

          {order.cancellationReason && (
            <div className="border-t border-destructive/20 pt-2 text-destructive">
              <span className="block text-xs font-semibold uppercase tracking-wider">
                Motif d’annulation
              </span>
              <p className="mt-0.5">{order.cancellationReason}</p>
            </div>
          )}
        </div>

        {/* Status update actions */}
        {(order.status === 'CONFIRMED' || order.status === 'SHIPPED') && (
          <div className="flex gap-2 pt-0.5">
            {order.status === 'CONFIRMED' && (
              <button
                type="button"
                disabled={isUpdating}
                onClick={() => onUpdateStatus(order.id, 'SHIPPED')}
                className="rounded-lg border border-border bg-muted px-3 py-2 font-semibold text-foreground hover:bg-white focus-visible:outline focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-primaire disabled:opacity-50"
              >
                Expédier
              </button>
            )}
            <button
              type="button"
              disabled={isUpdating}
              onClick={() => onUpdateStatus(order.id, 'DELIVERED')}
              className="rounded-lg border border-success/20 bg-success/10 px-3 py-2 font-semibold text-success hover:bg-success/20 focus-visible:outline focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-success disabled:opacity-50"
            >
              Livrer
            </button>
          </div>
        )}
      </div>
    </details>
  );
});
