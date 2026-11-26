'use client';

import { useI18n } from '@/lib/i18n';
import React, { memo, useCallback } from 'react';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { Package } from 'lucide-react';
import { OrderDTO, updateOrderStatus } from '@/lib/api';
import { CompactOrderCard } from './CompactOrderCard';
import { useAuthSession } from '@/hooks/useAuthSession';
import { authStorage } from '@/lib/api';
import { customerOrderQueryKey } from '@/lib/customerOrders';

export const OrdersTab = memo(function OrdersTab({
  conversationId,
  orders,
  isLoading,
}: {
  conversationId: string;
  orders: OrderDTO[];
  isLoading: boolean;
}) {
  const { t, formatNumber } = useI18n();
  const queryClient = useQueryClient();
  const session = useAuthSession();
  const { mutate, isPending, isError } = useMutation({
    mutationFn: ({
      orderId,
      status,
    }: {
      orderId: string;
      status: OrderDTO['status'];
    }) => updateOrderStatus(orderId, status),
    onSuccess: () => {
      if (!authStorage.isCurrentSession(session)) return;
      void queryClient.invalidateQueries({
        queryKey: customerOrderQueryKey(session, conversationId),
      });
      void queryClient.invalidateQueries({ queryKey: ['dashboard'] });
    },
  });
  const handleUpdate = useCallback(
    (orderId: string, status: OrderDTO['status']) =>
      mutate({ orderId, status }),
    [mutate],
  );
  if (isLoading)
    return (
      <p className="py-8 text-center text-sm text-muted-foreground" role="status">
        {t("customers.ui.chargement_des_commandes")}</p>
    );
  return (
    <div className="space-y-3">
      <div className="flex items-center justify-between">
        <h3 className="text-sm font-semibold text-foreground">
          {t("customers.ui.historique_des_commandes")}</h3>
        <span className="text-xs text-muted-foreground">{formatNumber(orders.length)}</span>
      </div>
      {isError && (
        <p
          role="alert"
          className="rounded-lg bg-destructive/10 p-3 text-xs text-destructive"
        >
          {t("customers.ui.impossible_de_modifier_le_statut_reessayez")}</p>
      )}
      {orders.length ? (
        orders.map((order) => (
          <CompactOrderCard
            key={order.id}
            order={order}
            isUpdating={isPending}
            onUpdateStatus={handleUpdate}
          />
        ))
      ) : (
        <div className="py-10 text-center text-sm text-muted-foreground">
          <Package className="mx-auto mb-3 h-6 w-6 text-muted-foreground" />
          {t("customers.ui.aucune_commande_pour_ce_client")}</div>
      )}
    </div>
  );
});
