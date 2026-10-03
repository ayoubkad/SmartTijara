'use client';

import { Tab } from '@/components/ui/commerce';
import React, { memo, useId, useMemo, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { ChevronRight, Zap } from 'lucide-react';
import { ConversationSummary, getCustomerOrders, OrderDTO } from '@/lib/api';
import { CustomerSummaryChips } from './CustomerSummaryChips';
import { OrdersTab } from './OrdersTab';
import { CustomerInfoTab } from './CustomerInfoTab';
import { OrderStatusBadge } from './CompactOrderCard';
import { ConversationStatusBadge } from '@/components/ConversationStatusBadge';
import { CustomerPhoneNumbers } from './CustomerPhoneNumbers';

const EMPTY_ORDERS: OrderDTO[] = [];
const TABS = [
  { id: 'overview', label: 'Aperçu' },
  { id: 'orders', label: 'Commandes' },
  { id: 'info', label: 'Infos client' },
] as const;

export const CustomerContextPanel = memo(function CustomerContextPanel({
  conversation,
  onEditCustomer,
  onDeleteCustomer,
}: {
  conversation: ConversationSummary;
  onEditCustomer: () => void;
  onDeleteCustomer: () => void;
}) {
  const [activeTab, setActiveTab] =
    useState<(typeof TABS)[number]['id']>('overview');
  const id = useId();
  // One observer stays mounted across tab changes; SSE invalidates this same key.
  const {
    data = EMPTY_ORDERS,
    isLoading,
    isError,
    refetch,
  } = useQuery({
    queryKey: ['customer-orders', conversation.id],
    queryFn: () => getCustomerOrders({ conversationId: conversation.id }),
    enabled: !!conversation.id,
    staleTime: 5_000,
    refetchInterval: 10_000,
  });
  const orders = useMemo(
    () =>
      [...data].sort(
        (a, b) =>
          new Date(b.createdAt).getTime() - new Date(a.createdAt).getTime(),
      ),
    [data],
  );
  const latestOrder = orders[0];

  return (
    <>
      <div
        role="tablist"
        aria-label="Contexte client"
        className="flex shrink-0 gap-1 border-b border-border px-3"
      >
        {TABS.map((tab, index) => (
          <Tab
            key={tab.id}
            type="button"
            id={`${id}-${tab.id}-tab`}
            role="tab"
            aria-selected={activeTab === tab.id}
            aria-controls={`${id}-${tab.id}-panel`}
            tabIndex={activeTab === tab.id ? 0 : -1}
            onClick={() => setActiveTab(tab.id)}
            onKeyDown={(event) => {
              let next: number;
              if (event.key === 'ArrowRight') next = (index + 1) % TABS.length;
              else if (event.key === 'ArrowLeft')
                next = (index + TABS.length - 1) % TABS.length;
              else if (event.key === 'Home') next = 0;
              else if (event.key === 'End') next = TABS.length - 1;
              else return;
              event.preventDefault();
              setActiveTab(TABS[next].id);
              document.getElementById(`${id}-${TABS[next].id}-tab`)?.focus();
            }}
            className="flex-1 !py-2"
          >
            {tab.label}
          </Tab>
        ))}
      </div>
      <div className="custom-scrollbar min-h-0 flex-1 overflow-y-auto p-3">
        {isError && activeTab !== 'info' && (
          <div
            role="alert"
            className="mb-4 rounded-lg bg-destructive/10 p-3 text-xs text-destructive"
          >
            Impossible d’actualiser les commandes.{' '}
            <button
              type="button"
              onClick={() => void refetch()}
              className="font-semibold underline"
            >
              Réessayer
            </button>
          </div>
        )}
        {TABS.map((tab) => (
          <div
            key={tab.id}
            id={`${id}-${tab.id}-panel`}
            role="tabpanel"
            aria-labelledby={`${id}-${tab.id}-tab`}
            hidden={activeTab !== tab.id}
            tabIndex={0}
            className="focus-visible:outline-primaire"
          >
            {tab.id === 'overview' && (
              <div className="space-y-4">
                <CustomerPhoneNumbers
                  whatsappPhone={conversation.customerPhone}
                  deliveryOrder={latestOrder}
                  isLoading={isLoading}
                  isError={isError}
                />
                <div>
                  <h3 className="mb-2 text-xs font-semibold uppercase tracking-wider text-muted-foreground">
                    Relation client
                  </h3>
                  {!isError || data.length > 0 ? (
                    <CustomerSummaryChips
                      orders={orders}
                      isLoading={isLoading}
                    />
                  ) : (
                    <p className="text-sm text-muted-foreground">
                      Statistiques indisponibles.
                    </p>
                  )}
                </div>
                <div className="space-y-2">
                  <h3 className="text-xs font-semibold uppercase tracking-wider text-muted-foreground">
                    Suivi de la conversation
                  </h3>
                  <ConversationStatusBadge status={conversation.status} />
                  {conversation.priorityScore > 0 && (
                    <p className="flex items-center gap-2 text-xs text-muted-foreground">
                      <Zap className="h-3.5 w-3.5 text-warning" />
                      Score de priorité : {conversation.priorityScore}
                    </p>
                  )}
                </div>
                {latestOrder && (
                  <div>
                    <h3 className="mb-2 text-xs font-semibold uppercase tracking-wider text-muted-foreground">
                      Dernière commande
                    </h3>
                    <button
                      type="button"
                      onClick={() => {
                        setActiveTab('orders');
                        document.getElementById(`${id}-orders-tab`)?.focus();
                      }}
                      className="w-full rounded-lg border border-border bg-white p-2.5 text-left hover:bg-muted focus-visible:outline focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-primaire"
                    >
                      <div className="flex items-center justify-between gap-2">
                        <span className="truncate text-sm font-semibold">
                          #{latestOrder.orderNumber}
                        </span>
                        <OrderStatusBadge status={latestOrder.status} />
                      </div>
                      <span className="mt-2 flex items-center justify-between text-xs text-muted-foreground">
                        Voir les commandes
                        <ChevronRight className="h-4 w-4" />
                      </span>
                    </button>
                  </div>
                )}
              </div>
            )}
            {tab.id === 'orders' && (!isError || data.length > 0) && (
              <OrdersTab
                conversationId={conversation.id}
                orders={orders}
                isLoading={isLoading}
              />
            )}
            {tab.id === 'info' && (
              <CustomerInfoTab
                conversation={conversation}
                deliveryOrder={latestOrder}
                isLoadingOrders={isLoading}
                isErrorOrders={isError}
                onEditCustomer={onEditCustomer}
                onDeleteCustomer={onDeleteCustomer}
              />
            )}
          </div>
        ))}
      </div>
    </>
  );
});
