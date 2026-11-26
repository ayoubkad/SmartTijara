'use client';

import React from 'react';
import { RotateCcw, ShoppingBag } from 'lucide-react';
import type { OrderDTO } from '@/lib/api';
import { Button, Card } from '@/components/ui/commerce';
import { EmptyState } from '@/components/EmptyState';
import OrdersLoading from './loading';
import { OrderActionsMenu, OrderDetailDrawer, OrderMenuTrigger } from './OrderDetailDrawer';
import { useOrdersWorkspace } from './hooks/useOrdersWorkspace';
import { OrdersKpiStrip, OrdersLoadErrorAlert, OrdersPageHeader } from './components/OrdersKpiStrip';
import { OrdersToolbar } from './components/OrdersToolbar';
import { OrdersTableView } from './components/OrdersTableView';
import { OrdersKanbanView, OrdersPhoneDirectoryView } from './components/OrdersBoardAndPhoneViews';
import { OrderCancelDialog } from './components/OrderCancelDialog';

type OrdersWs = ReturnType<typeof useOrdersWorkspace>;

function OrdersNoResultsState({ ws }: { ws: OrdersWs }) {
  const { t } = ws;
  if (ws.orders.length === 0) {
    return (
      <EmptyState icon={ShoppingBag} title={t('orders.empty.title')} description={t('orders.empty.description')} className="border-0 shadow-none py-14" />
    );
  }
  return (
    <div className="py-12 px-6 text-center space-y-3">
      <p className="text-sm font-medium text-muted-foreground">{t('orders.empty.search')}</p>
      {ws.hasActiveFilters && (
        <Button type="button" variant="secondary" onClick={ws.resetAllFilters} className="!min-h-8 !px-3 !py-1 !text-xs">
          <RotateCcw className="h-3.5 w-3.5" aria-hidden="true" />
          <span>{t('orders.filter.reset')}</span>
        </Button>
      )}
    </div>
  );
}

function OrdersCardContent({ ws }: { ws: OrdersWs }) {
  const showEmpty = ws.hasLoadedOrdersOnce && !ws.ordersQuery.isError && ws.filteredOrders.length === 0;
  if (showEmpty) return <OrdersNoResultsState ws={ws} />;

  const renderOrderMenu = (order: OrderDTO) => (
    <OrderMenuTrigger
      order={order}
      isUpdating={ws.pendingOrderIds.has(order.id)}
      expanded={ws.menuAnchor?.orderId === order.id}
      onToggle={ws.setMenuAnchor}
    />
  );

  if (ws.viewMode === 'table') {
    return (
      <OrdersTableView
        filteredOrders={ws.filteredOrders}
        phoneGroupByKey={ws.phoneGroupByKey}
        activePhoneFilter={ws.activePhoneFilter}
        highlightedOrderId={ws.highlightedOrderId}
        onApplyPhoneFilter={ws.applyPhoneFilter}
        onOpenOrder={ws.openOrder}
        renderOrderMenu={renderOrderMenu}
      />
    );
  }
  if (ws.viewMode === 'kanban') {
    return (
      <OrdersKanbanView
        filteredOrders={ws.filteredOrders}
        phoneGroupByKey={ws.phoneGroupByKey}
        activePhoneFilter={ws.activePhoneFilter}
        onApplyPhoneFilter={ws.applyPhoneFilter}
        onOpenOrder={ws.openOrder}
        renderOrderMenu={renderOrderMenu}
      />
    );
  }
  return (
    <OrdersPhoneDirectoryView
      groups={ws.visiblePhoneGroups}
      expandedPhoneKeys={ws.expandedPhoneKeys}
      onToggleGroup={ws.togglePhoneGroup}
      onApplyPhoneFilter={ws.applyPhoneFilter}
      onFilterInTable={ws.filterPhoneInTable}
      onOpenOrder={ws.openOrder}
      renderOrderMenu={renderOrderMenu}
    />
  );
}

function OrdersPaginationFooter({ ws }: { ws: OrdersWs }) {
  const totalPages = ws.ordersQuery.data?.totalPages ?? 1;
  if (totalPages <= 1) return null;
  return (
    <div className="flex items-center justify-end gap-2 border-t border-border px-4 py-3">
      <Button type="button" variant="secondary" disabled={ws.page === 0 || ws.ordersQuery.isFetching} onClick={() => ws.setPage((p) => Math.max(0, p - 1))}>
        {ws.t('products.actions.previous')}
      </Button>
      <Button type="button" variant="secondary" disabled={ws.ordersQuery.data?.last || ws.ordersQuery.isFetching} onClick={() => ws.setPage((p) => p + 1)}>
        {ws.t('products.actions.next')}
      </Button>
    </div>
  );
}

function OrdersOverlays({ ws }: { ws: OrdersWs }) {
  return (
    <>
      <OrderActionsMenu
        order={ws.menuOrder}
        anchor={ws.menuAnchor}
        isUpdating={Boolean(ws.menuOrder && ws.pendingOrderIds.has(ws.menuOrder.id))}
        onClose={ws.closeMenu}
        onDeliver={() => { if (ws.menuOrder) void ws.handleStatusChange({ orderId: ws.menuOrder.id, nextStatus: 'DELIVERED' }); }}
        onUndeliver={() => { if (ws.menuOrder) void ws.handleStatusChange({ orderId: ws.menuOrder.id, nextStatus: 'CONFIRMED' }); }}
        onDelete={() => { if (ws.menuOrder) ws.setCancelDialogOrders([ws.menuOrder]); }}
      />

      <OrderDetailDrawer
        order={ws.activeDrawerOrder}
        isUpdating={Boolean(ws.activeDrawerOrder && ws.pendingOrderIds.has(ws.activeDrawerOrder.id))}
        onClose={ws.closeDrawer}
        onStatusChange={(orderId, nextStatus) => void ws.handleStatusChange({ orderId, nextStatus })}
        onRequestCancel={(order) => ws.setCancelDialogOrders([order])}
      />

      {ws.isCancelDialogOpen && ws.cancelDialogOrders && (
        <OrderCancelDialog
          orders={ws.cancelDialogOrders}
          isConfirming={ws.isConfirmingCancel}
          onClose={() => ws.setCancelDialogOrders(null)}
          onConfirm={() => void ws.confirmCancelOrders()}
        />
      )}
    </>
  );
}

export default function OrdersPage() {
  const ws = useOrdersWorkspace();
  if (ws.isLoadingInitial) return <OrdersLoading />;
  if (ws.isInitialError) {
    return (
      <div className="ui-page pb-12">
        <OrdersPageHeader showControls={false} />
        <OrdersLoadErrorAlert onRetry={() => void ws.ordersQuery.refetch()} />
      </div>
    );
  }

  return (
    <div className="ui-page pb-12">
      <OrdersPageHeader
        showControls
        canExport={ws.filteredOrders.length > 0}
        viewMode={ws.viewMode}
        onExport={() => ws.handleExportCsv(ws.filteredOrders)}
        onChangeView={ws.setViewMode}
      />
      <OrdersKpiStrip kpis={ws.operationalKpis} />
      {ws.ordersQuery.isError && <OrdersLoadErrorAlert onRetry={() => void ws.ordersQuery.refetch()} />}

      <Card className="overflow-hidden">
        <OrdersToolbar
          viewMode={ws.viewMode}
          searchQuery={ws.searchQuery}
          statusFilter={ws.statusFilter}
          cityFilter={ws.cityFilter}
          sortOption={ws.sortOption}
          statusCounts={ws.statusCounts}
          cityFacets={ws.cityFacets}
          hasActiveFilters={ws.hasActiveFilters}
          filteredCount={ws.filteredOrders.length}
          totalCount={ws.orders.length}
          phoneChip={ws.phoneChip}
          activePhoneFilter={ws.activePhoneFilter}
          activePhoneGroup={ws.activePhoneGroup}
          onSearchChange={ws.setSearchQuery}
          onStatusChange={ws.setStatusFilter}
          onCityChange={ws.setCityFilter}
          onSortChange={ws.setSortOption}
          onResetFilters={ws.resetAllFilters}
          onPhoneChipChange={ws.setPhoneChip}
          onClearPhoneFilter={() => ws.setActivePhoneFilter(null)}
        />
        <OrdersCardContent ws={ws} />
        <OrdersPaginationFooter ws={ws} />
      </Card>

      <OrdersOverlays ws={ws} />
    </div>
  );
}
