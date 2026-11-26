'use client';

import { useI18n } from '@/lib/i18n';

import { Tab } from '@/components/ui/commerce';
import React, { memo, useId, useMemo, useState } from 'react';
import { ChevronRight } from 'lucide-react';
import { ConversationSummary, OrderDTO } from '@/lib/api';
import { CustomerSummaryChips } from './CustomerSummaryChips';
import { OrdersTab } from './OrdersTab';
import { CustomerInfoTab } from './CustomerInfoTab';
import { OrderStatusBadge } from './CompactOrderCard';
import { ConversationStatusBadge } from '@/components/ConversationStatusBadge';
import { CustomerPhoneNumbers } from './CustomerPhoneNumbers';
import { useCustomerOrders } from '../hooks/useCustomerOrders';

const EMPTY_ORDERS: OrderDTO[] = [];
const TABS = [
  { id: 'overview', label: "customers.ui.apercu" },
  { id: 'orders', label: "customers.ui.commandes" },
  { id: 'info', label: "customers.ui.infos_client" },
] as const;

export const CustomerContextPanel = memo(function CustomerContextPanel({
  conversation,
  onEditCustomer,
  onDeleteCustomer,
  isChannelAiPaused = false,
}: {
  conversation: ConversationSummary;
  onEditCustomer: () => void;
  onDeleteCustomer: () => void;
  isChannelAiPaused?: boolean;
}) {
  const { t, locale, formatNumber } = useI18n();
  const [activeTab, setActiveTab] =
    useState<(typeof TABS)[number]['id']>('overview');
  const id = useId();
  const isInstagram = conversation.channel === 'INSTAGRAM';
  // One observer stays mounted across tab changes; SSE invalidates this same key.
  const {
    data = EMPTY_ORDERS,
    isLoading,
    isError,
    refetch,
  } = useCustomerOrders(conversation.id);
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
        aria-label={t("customers.ui.contexte_client")}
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
              if (event.key === (locale === 'ar' ? 'ArrowLeft' : 'ArrowRight')) next = (index + 1) % TABS.length;
              else if (event.key === (locale === 'ar' ? 'ArrowRight' : 'ArrowLeft'))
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
            {t(tab.label)}
          </Tab>
        ))}
      </div>
      <div className="custom-scrollbar min-h-0 flex-1 overflow-y-auto p-3">
        {isError && activeTab !== 'info' && (
          <div
            role="alert"
            className="mb-4 rounded-lg bg-destructive/10 p-3 text-xs text-destructive"
          >
            {t("customers.ui.impossible_dactualiser_les_commandes")}{' '}
            <button
              type="button"
              onClick={() => void refetch()}
              className="font-semibold underline"
            >
              {t("customers.ui.reessayer")}</button>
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
                  channel={isInstagram ? 'INSTAGRAM' : 'WHATSAPP'}
                  whatsappPhone={conversation.customerPhone}
                  deliveryOrder={latestOrder}
                  isLoading={isLoading}
                  isError={isError}
                />
                <div>
                  <h3 className="mb-2 text-xs font-semibold uppercase tracking-wider text-muted-foreground">
                    {t("customers.ui.relation_client")}</h3>
                  {!isError || data.length > 0 ? (
                    <CustomerSummaryChips
                      orders={orders}
                      isLoading={isLoading}
                    />
                  ) : (
                    <p className="text-sm text-muted-foreground">
                      {t("customers.ui.statistiques_indisponibles")}</p>
                  )}
                </div>
                <div className="space-y-2">
                  <h3 className="text-xs font-semibold uppercase tracking-wider text-muted-foreground">
                    {t("customers.ui.suivi_de_la_conversation")}</h3>
                  <ConversationStatusBadge status={conversation.status} isChannelAiPaused={isChannelAiPaused} />
                  {Number.isFinite(conversation.priorityScore) && (
                    <p className="text-xs text-muted-foreground" data-customer-score>
                      {t('customers.score.value', { score: formatNumber(conversation.priorityScore) })}
                    </p>
                  )}
                </div>
                {latestOrder && (
                  <div>
                    <h3 className="mb-2 text-xs font-semibold uppercase tracking-wider text-muted-foreground">
                      {t("customers.ui.derniere_commande")}</h3>
                    <button
                      type="button"
                      onClick={() => {
                        setActiveTab('orders');
                        document.getElementById(`${id}-orders-tab`)?.focus();
                      }}
                      className="w-full rounded-lg border border-slate-200/80 dark:border-white/10 bg-slate-50 dark:bg-white/[0.04] p-2.5 text-start text-slate-900 dark:text-slate-100 hover:bg-muted focus-visible:outline focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-primaire"
                    >
                      <div className="flex items-center justify-between gap-2">
                        <span className="truncate whitespace-nowrap tabular-nums text-sm font-semibold">
                          <bdi dir="ltr" className="[unicode-bidi:isolate]">#{latestOrder.orderNumber}</bdi>
                        </span>
                        <OrderStatusBadge status={latestOrder.status} />
                      </div>
                      <span className="mt-2 flex items-center justify-between text-xs text-muted-foreground">
                        {t("customers.ui.voir_les_commandes")}<ChevronRight className="h-4 w-4 rtl:rotate-180" />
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
