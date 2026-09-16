'use client';

import React, { useState } from 'react';
import {
  CalendarDays,
  ShoppingBag,
  Wallet,
  ChevronDown,
  ChevronUp,
  Package,
  Clock,
  CheckCircle2,
  Truck,
  XCircle,
  Loader2,
} from 'lucide-react';
import { useQuery, useMutation, useQueryClient } from '@tanstack/react-query';
import { getCustomerOrders, updateOrderStatus, type OrderDTO } from '@/lib/api';

interface CustomerStatsStripProps {
  customerPhone?: string;
  conversationId?: string;
}

function renderOrderStatusBadge(status: OrderDTO['status']) {
  switch (status) {
    case 'CONFIRMED':
      return (
        <span className="inline-flex items-center gap-1 rounded-full bg-emerald-50 px-2 py-0.5 text-[11px] font-bold text-emerald-700 border border-emerald-200">
          <CheckCircle2 className="h-3 w-3 text-emerald-600" />
          Confirmée
        </span>
      );
    case 'SHIPPED':
      return (
        <span className="inline-flex items-center gap-1 rounded-full bg-blue-50 px-2 py-0.5 text-[11px] font-bold text-blue-700 border border-blue-200">
          <Truck className="h-3 w-3 text-blue-600" />
          Expédiée
        </span>
      );
    case 'DELIVERED':
      return (
        <span className="inline-flex items-center gap-1 rounded-full bg-purple-50 px-2 py-0.5 text-[11px] font-bold text-purple-700 border border-purple-200">
          <CheckCircle2 className="h-3 w-3 text-purple-600" />
          Livrée
        </span>
      );
    case 'CANCELLED':
      return (
        <span className="inline-flex items-center gap-1 rounded-full bg-red-50 px-2 py-0.5 text-[11px] font-bold text-red-700 border border-red-200">
          <XCircle className="h-3 w-3 text-red-600" />
          Annulée
        </span>
      );
    default:
      return (
        <span className="inline-flex items-center gap-1 rounded-full bg-slate-50 px-2 py-0.5 text-[11px] font-bold text-slate-700 border border-slate-200">
          {status}
        </span>
      );
  }
}

export function CustomerStatsStrip({ customerPhone, conversationId }: CustomerStatsStripProps) {
  const [isExpanded, setIsExpanded] = useState(false);
  const queryClient = useQueryClient();

  const { data: orders = [], isLoading } = useQuery<OrderDTO[]>({
    queryKey: ['customer-orders', conversationId, customerPhone],
    queryFn: () => {
      if (!conversationId && !customerPhone) return Promise.resolve([]);
      return getCustomerOrders({ conversationId, phone: customerPhone });
    },
    enabled: !!conversationId || !!customerPhone,
    staleTime: 5_000,
    refetchInterval: 10_000,
  });

  const updateStatusMutation = useMutation({
    mutationFn: ({ orderId, status }: { orderId: string; status: OrderDTO['status'] }) =>
      updateOrderStatus(orderId, status),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: ['customer-orders'] });
      queryClient.invalidateQueries({ queryKey: ['dashboard'] });
    },
  });

  const activeOrders = orders.filter((o) => o.status !== 'CANCELLED');
  const totalOrdersCount = orders.length;
  const totalSpent = activeOrders.reduce((sum, o) => sum + Number(o.totalAmount || 0), 0);
  const avgBasket = activeOrders.length > 0 ? Math.round(totalSpent / activeOrders.length) : 0;

  const latestOrder = orders.length > 0 ? orders[0] : null;
  const latestOrderDate = latestOrder?.createdAt
    ? new Date(latestOrder.createdAt).toLocaleDateString('fr-FR', {
        day: 'numeric',
        month: 'short',
        year: 'numeric',
      })
    : '—';

  return (
    <div className="border-b border-slate-200 bg-white">
      {/* 3 Metrics Cards */}
      <div className="grid grid-cols-1 gap-2.5 px-4 py-2.5 sm:grid-cols-3 sm:px-6">
        {/* Total Orders */}
        <div className="flex items-center justify-between rounded-lg border border-slate-200/90 bg-slate-50/70 px-3 py-2">
          <div className="flex items-center gap-2.5">
            <div className="flex h-8 w-8 shrink-0 items-center justify-center rounded-md bg-white text-slate-700 shadow-sm ring-1 ring-slate-200">
              <ShoppingBag className="h-4 w-4 text-[#163A5F]" />
            </div>
            <div className="min-w-0">
              <div className="text-[10px] font-bold uppercase tracking-wider text-slate-500">
                Commandes
              </div>
              <div className="truncate text-sm font-bold text-slate-900">
                {isLoading ? '…' : `${totalOrdersCount} commande${totalOrdersCount > 1 ? 's' : ''}`}
              </div>
            </div>
          </div>
          {totalOrdersCount > 0 && (
            <button
              type="button"
              onClick={() => setIsExpanded(!isExpanded)}
              className="inline-flex items-center gap-1 rounded px-1.5 py-1 text-[11px] font-semibold text-[#2563EB] hover:bg-blue-50 transition-colors"
            >
              <span>{isExpanded ? 'Masquer' : 'Détails'}</span>
              {isExpanded ? <ChevronUp className="h-3 w-3" /> : <ChevronDown className="h-3 w-3" />}
            </button>
          )}
        </div>

        {/* Total Spent */}
        <div className="flex items-center gap-2.5 rounded-lg border border-slate-200/90 bg-slate-50/70 px-3 py-2">
          <div className="flex h-8 w-8 shrink-0 items-center justify-center rounded-md bg-white text-slate-700 shadow-sm ring-1 ring-slate-200">
            <Wallet className="h-4 w-4 text-emerald-600" />
          </div>
          <div className="min-w-0">
            <div className="text-[10px] font-bold uppercase tracking-wider text-slate-500">
              Total Dépensé
            </div>
            <div className="truncate text-sm font-bold text-slate-900">
              {isLoading ? '…' : `${totalSpent.toLocaleString('fr-FR')} MAD`}
            </div>
          </div>
          {avgBasket > 0 && (
            <div className="ml-auto text-[10px] font-medium text-slate-400">
              Moy. {avgBasket.toLocaleString('fr-FR')} MAD
            </div>
          )}
        </div>

        {/* Latest Order */}
        <div className="flex items-center gap-2.5 rounded-lg border border-slate-200/90 bg-slate-50/70 px-3 py-2">
          <div className="flex h-8 w-8 shrink-0 items-center justify-center rounded-md bg-white text-slate-700 shadow-sm ring-1 ring-slate-200">
            <CalendarDays className="h-4 w-4 text-amber-600" />
          </div>
          <div className="min-w-0">
            <div className="text-[10px] font-bold uppercase tracking-wider text-slate-500">
              Dernière Commande
            </div>
            <div className="truncate text-sm font-bold text-slate-900">
              {isLoading ? '…' : latestOrder ? `#${latestOrder.orderNumber}` : 'Aucune'}
            </div>
          </div>
          {latestOrder && (
            <div className="ml-auto">
              {renderOrderStatusBadge(latestOrder.status)}
            </div>
          )}
        </div>
      </div>

      {/* Expandable Orders List */}
      {isExpanded && orders.length > 0 && (
        <div className="border-t border-slate-200 bg-slate-50/90 px-4 py-3 sm:px-6">
          <div className="flex items-center justify-between mb-2">
            <h4 className="text-xs font-bold uppercase tracking-wider text-slate-600 flex items-center gap-1.5">
              <Package className="h-3.5 w-3.5 text-slate-500" />
              Historique des commandes ({orders.length})
            </h4>
            <span className="text-[11px] text-slate-400 font-medium">Paiement à la livraison (COD)</span>
          </div>

          <div className="space-y-2 max-h-56 overflow-y-auto pr-1">
            {orders.map((order) => (
              <div
                key={order.id}
                className="flex flex-col sm:flex-row sm:items-center justify-between gap-2 rounded-lg border border-slate-200 bg-white p-3 shadow-2xs"
              >
                <div className="min-w-0">
                  <div className="flex items-center gap-2">
                    <span className="font-mono text-xs font-bold text-[#163A5F]">
                      #{order.orderNumber}
                    </span>
                    {renderOrderStatusBadge(order.status)}
                    <span className="flex items-center gap-1 text-[11px] text-slate-400">
                      <Clock className="h-3 w-3" />
                      {new Date(order.createdAt).toLocaleDateString('fr-FR', {
                        day: 'numeric',
                        month: 'short',
                        hour: '2-digit',
                        minute: '2-digit',
                      })}
                    </span>
                  </div>

                  {/* Items summary */}
                  <div className="mt-1 text-xs text-slate-700 font-medium truncate">
                    {order.items && order.items.length > 0
                      ? order.items.map((it) => `${it.quantity}x ${it.productName}`).join(', ')
                      : 'Article standard'}
                    {order.shippingCity ? ` • ${order.shippingCity}` : ''}
                  </div>

                  {/* Phone & Delivery details */}
                  {order.customerPhone && (
                    <div className="mt-1.5 flex flex-wrap items-center gap-2 text-[11px]">
                      {customerPhone && order.customerPhone !== customerPhone ? (
                        <>
                          <span
                            className="inline-flex items-center gap-1 rounded bg-slate-100 px-1.5 py-0.5 text-slate-600 font-medium"
                            title="Numéro WhatsApp de contact"
                          >
                            <span>📱 WhatsApp:</span>
                            <span className="font-mono" dir="ltr">{customerPhone}</span>
                          </span>
                          <span
                            className="inline-flex items-center gap-1 rounded bg-amber-50 px-1.5 py-0.5 text-amber-800 font-semibold border border-amber-200"
                            title="Numéro de livraison renseigné par le client pour le livreur"
                          >
                            <span>🚚 Livraison:</span>
                            <span className="font-mono" dir="ltr">{order.customerPhone}</span>
                          </span>
                        </>
                      ) : (
                        <span className="inline-flex items-center gap-1 text-slate-500 font-medium">
                          <span>📞 Tél:</span>
                          <span className="font-mono" dir="ltr">{order.customerPhone}</span>
                        </span>
                      )}

                      {order.shippingAddress && (
                        <span className="text-slate-400 truncate max-w-xs" title={order.shippingAddress}>
                          📍 {order.shippingAddress}
                        </span>
                      )}
                    </div>
                  )}
                </div>

                <div className="flex items-center justify-between sm:justify-end gap-3 shrink-0 pt-1 sm:pt-0 border-t sm:border-t-0 border-slate-100">
                  <div className="text-right">
                    <div className="text-sm font-bold text-slate-900">
                      {Number(order.totalAmount).toLocaleString('fr-FR')} {order.currency || 'MAD'}
                    </div>
                    {Number(order.discountAmount || 0) > 0 && (
                      <div className="text-[10px] text-emerald-600 font-medium">
                        Remise: -{Number(order.discountAmount).toLocaleString('fr-FR')} MAD
                      </div>
                    )}
                  </div>

                  {/* Quick status actions */}
                  {order.status === 'CONFIRMED' && (
                    <div className="flex items-center gap-1">
                      <button
                        type="button"
                        disabled={updateStatusMutation.isPending}
                        onClick={() =>
                          updateStatusMutation.mutate({
                            orderId: order.id,
                            status: 'SHIPPED',
                          })
                        }
                        className="rounded border border-blue-200 bg-blue-50 px-2 py-1 text-[11px] font-semibold text-blue-700 hover:bg-blue-100 transition-colors"
                        title="Marquer comme expédiée"
                      >
                        Expédier
                      </button>
                      <button
                        type="button"
                        disabled={updateStatusMutation.isPending}
                        onClick={() =>
                          updateStatusMutation.mutate({
                            orderId: order.id,
                            status: 'DELIVERED',
                          })
                        }
                        className="rounded border border-emerald-200 bg-emerald-50 px-2 py-1 text-[11px] font-semibold text-emerald-700 hover:bg-emerald-100 transition-colors"
                        title="Marquer comme livrée"
                      >
                        Livrer
                      </button>
                    </div>
                  )}
                  {order.status === 'SHIPPED' && (
                    <button
                      type="button"
                      disabled={updateStatusMutation.isPending}
                      onClick={() =>
                        updateStatusMutation.mutate({
                          orderId: order.id,
                          status: 'DELIVERED',
                        })
                      }
                      className="rounded border border-emerald-200 bg-emerald-50 px-2 py-1 text-[11px] font-semibold text-emerald-700 hover:bg-emerald-100 transition-colors"
                    >
                      Livrer
                    </button>
                  )}
                </div>
              </div>
            ))}
          </div>
        </div>
      )}
    </div>
  );
}
