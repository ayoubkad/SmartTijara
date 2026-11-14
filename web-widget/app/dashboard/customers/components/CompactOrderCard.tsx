'use client';

import { useI18n } from '@/lib/i18n';
import { Badge, type BadgeTone } from '@/components/ui/commerce';
import React, { memo } from 'react';
import { CheckCircle2, ChevronDown, CircleHelp, PackageCheck, Truck, XCircle } from 'lucide-react';
import { OrderDTO } from '@/lib/api';
import { getContactPhone } from '@/lib/customerContact';

const STATUS = {
  CONFIRMED: { label: "customers.ui.confirmee", tone: 'success', icon: CheckCircle2 },
  SHIPPED: { label: "customers.ui.expediee", tone: 'info', icon: Truck },
  DELIVERED: { label: "customers.ui.livree", tone: 'success', icon: PackageCheck },
  CANCELLED: { label: "customers.ui.annulee", tone: 'danger', icon: XCircle },
};

export function OrderStatusBadge({ status }: { status: OrderDTO['status'] }) {
  const { t, formatCurrency, formatDate, formatNumber } = useI18n();
  const meta = STATUS[status] ?? {
    label: "customers.ui.en_attente",
    tone: 'neutral',
    icon: CircleHelp,
  };
  const Icon = meta.icon;
  return (
    <Badge tone={meta.tone as BadgeTone}>
      <Icon className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
      {t(meta.label)}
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
  const { t, formatCurrency, formatDate, formatNumber } = useI18n();
  const money = (value: number) =>
    formatCurrency(value || 0, order.currency || 'MAD');
  const productSummary =
    order.items
      ?.map((item) => `${formatNumber(item.quantity)} × ${item.productName}`)
      .join(', ') || t("customers.ui.article_standard");
  const deliveryPhone = getContactPhone(order.deliveryPhone);
  return (
    <details className="group rounded-lg border border-slate-200/80 dark:border-white/10 bg-slate-50 dark:bg-white/[0.04] open:border-primary/30">
      <summary className="cursor-pointer list-none rounded-lg p-3 focus-visible:outline focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-primaire [&::-webkit-details-marker]:hidden">
        <div className="flex items-center justify-between gap-2">
          <span
            className="truncate whitespace-nowrap tabular-nums text-sm font-semibold text-foreground"
            title={t("customers.order.number", { number: String(order.orderNumber) })}
          >
            {t("customers.order.number", { number: "" })}<bdi dir="ltr" className="[unicode-bidi:isolate]">{order.orderNumber}</bdi>
          </span>
          <OrderStatusBadge status={order.status} />
        </div>
        <div className="mt-1.5 flex items-baseline justify-between gap-2">
          <span className="min-w-0 break-words text-sm text-foreground">
            <span className="text-xs text-muted-foreground">{t("customers.ui.total")} </span>
            <span className="font-semibold tabular-nums">{money(order.totalAmount)}</span>
          </span>
          <time
            dateTime={order.createdAt}
            className="shrink-0 text-xs text-muted-foreground"
          >
            {formatDate(order.createdAt, {
              day: 'numeric',
              month: 'short',
              year: 'numeric',
            })}
          </time>
        </div>
        <p
          dir="auto" className="mt-1.5 truncate text-xs leading-5 text-muted-foreground"
          title={productSummary}
        >
          {productSummary}
        </p>
        <span className="mt-2 flex items-center gap-1 text-xs font-medium text-primaire">
          <ChevronDown className="h-3 w-3 transition-transform group-open:rotate-180" />
          <span className="group-open:hidden">{t("customers.ui.voir_les_details")}</span>
          <span className="hidden group-open:inline">{t("customers.ui.masquer_les_details")}</span>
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
                      <bdi>{item.productName}</bdi>
                    </p>
                    <div className="mt-1 flex flex-wrap items-center gap-1.5 text-xs text-muted-foreground">
                      <span className="inline-flex items-center rounded bg-muted px-1.5 py-0.5 text-xs font-semibold text-foreground">
                        {t("customers.ui.qte")} {formatNumber(item.quantity)}
                      </span>
                      <span aria-hidden>·</span>
                      <span>{money(item.agreedUnitPrice)} {t("customers.ui.unite")}</span>
                    </div>
                  </div>
                  <div className="shrink-0 text-end">
                    <span className="block text-xs text-muted-foreground">{t("customers.ui.total_ligne")}</span>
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
              <dt className="text-muted-foreground">{t("customers.ui.sous_total")}</dt>
              <dd className="tabular-nums">{money(order.subtotalAmount)}</dd>
            </div>
            {Number(order.discountAmount) > 0 && (
              <div className="flex justify-between gap-2 text-success">
                <dt>{t("customers.ui.remise")}</dt>
                <dd className="tabular-nums">−{money(order.discountAmount)}</dd>
              </div>
            )}
            <div className="flex justify-between gap-2 border-t border-border/60 pt-1 font-semibold text-foreground">
              <dt>{t("customers.ui.total_commande")}</dt>
              <dd className="tabular-nums">{money(order.totalAmount)}</dd>
            </div>
          </dl>
        </div>

        {/* 3. Delivery & 4. Address */}
        <div className="space-y-2.5 rounded-md border border-slate-200/80 dark:border-white/10 bg-white dark:bg-white/[0.03] p-2.5">
          <div className="space-y-1">
            <span className="block text-xs font-semibold uppercase tracking-wider text-primaire">
              {t("customers.ui.livraison")}</span>
            <p className="font-medium text-foreground">
              {t("customers.ui.paiement_a_la_livraison_cod")}</p>
            {(order.deliveryName || deliveryPhone) && (
              <div className="flex flex-wrap items-center gap-x-2 text-muted-foreground">
                {order.deliveryName && (
                  <span className="font-medium text-foreground"><bdi>{order.deliveryName}</bdi></span>
                )}
                {deliveryPhone && (
                  <span dir="ltr" className="whitespace-nowrap tabular-nums [unicode-bidi:isolate] text-muted-foreground">
                    {deliveryPhone.display}
                  </span>
                )}
              </div>
            )}
          </div>

          <div className="border-t border-border/50 pt-2 space-y-1">
            <span className="block text-xs font-semibold uppercase tracking-wider text-primaire">
              {t("customers.ui.adresse_de_livraison")}</span>
            <p dir="auto" className="break-words text-foreground leading-relaxed">
              {order.shippingAddress || t("customers.ui.adresse_non_renseignee")}
              {order.shippingCity && (
                <span className="block font-medium text-foreground">{order.shippingCity}</span>
              )}
            </p>
          </div>

          {order.cancellationReason && (
            <div className="border-t border-destructive/20 pt-2 text-destructive">
              <span className="block text-xs font-semibold uppercase tracking-wider">
                {t("customers.ui.motif_dannulation")}</span>
              <p dir="auto" className="mt-0.5">{order.cancellationReason}</p>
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
                className="rounded-lg border border-border bg-muted px-3 py-2 font-semibold text-foreground hover:bg-accent focus-visible:outline focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-primaire disabled:opacity-50"
              >
                {t("customers.ui.expedier")}</button>
            )}
            <button
              type="button"
              disabled={isUpdating}
              onClick={() => onUpdateStatus(order.id, 'DELIVERED')}
              className="rounded-lg border border-success/20 bg-success/10 px-3 py-2 font-semibold text-success hover:bg-success/20 focus-visible:outline focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-success disabled:opacity-50"
            >
              {t("customers.ui.livrer")}</button>
          </div>
        )}
      </div>
    </details>
  );
});
