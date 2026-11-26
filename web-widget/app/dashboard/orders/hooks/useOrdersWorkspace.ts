'use client';

import { useCallback, useDeferredValue, useEffect, useMemo, useState } from 'react';
import { useQuery, useQueryClient, type QueryClient } from '@tanstack/react-query';
import {
  authStorage,
  listOrders,
  updateOrderStatus,
  type OrderDTO,
  type PageResponse,
  type SessionSnapshot,
} from '@/lib/api';
import { useAuthSession } from '@/hooks/useAuthSession';
import { useDialogFocus } from '@/hooks/useDialogFocus';
import { useI18n } from '@/lib/i18n';
import { toastError, toastSuccess } from '@/lib/appToast';
import {
  extractCityFacets,
  isOrderTransitionAllowed,
  triggerCsvDownload,
  type OrderSortOption,
  type OrderStatusFilter,
  type OrderViewMode,
  type PhoneDirectoryChip,
} from '../orderUtils';
import {
  buildOrdersCsvPayload,
  computeOperationalKpis,
  computeOrderStatusCounts,
  filterAndSortOrders,
  filterPhoneGroups,
  groupOrdersByPhone,
  indexPhoneGroupsByKey,
} from '../utils/orderWorkspaceHelpers';

export interface MenuAnchor {
  orderId: string;
  top: number;
  right: number;
  bottom: number;
  left: number;
}

function isPlaceholderMatch(prevQuery: { queryKey: readonly unknown[] } | undefined, session: SessionSnapshot): boolean {
  if (!prevQuery) return false;
  return prevQuery.queryKey[2] === session.sellerId && prevQuery.queryKey[3] === session.generation;
}

function useOrdersListQuery(session: SessionSnapshot, page: number) {
  const ordersQueryKey = ['orders', 'merchant-list', session.sellerId, session.generation, page] as const;
  return useQuery<PageResponse<OrderDTO>>({
    queryKey: ordersQueryKey,
    queryFn: ({ signal }) => listOrders(page, 50, signal),
    placeholderData: (prev, prevQuery) => (isPlaceholderMatch(prevQuery, session) ? prev : undefined),
    enabled: Boolean(session.sellerId),
    staleTime: 15_000,
  });
}

function togglePhoneKeyInSet(prev: Set<string>, phoneKey: string): Set<string> {
  const next = new Set(prev);
  if (next.has(phoneKey)) next.delete(phoneKey);
  else next.add(phoneKey);
  return next;
}

function useCityFilterAutoReset(
  cityFilter: string,
  cityFacets: Array<{ key: string }>,
  setCityFilter: (city: string) => void,
) {
  useEffect(() => {
    if (cityFilter !== 'ALL' && !cityFacets.some((f) => f.key === cityFilter)) {
      setCityFilter('ALL');
    }
  }, [cityFilter, cityFacets, setCityFilter]);
}

function useOrderFiltersState(orders: OrderDTO[]) {
  const [viewMode, setViewMode] = useState<OrderViewMode>('table');
  const [statusFilter, setStatusFilter] = useState<OrderStatusFilter>('ALL');
  const [cityFilter, setCityFilter] = useState<string>('ALL');
  const [sortOption, setSortOption] = useState<OrderSortOption>('newest');
  const [searchQuery, setSearchQuery] = useState('');
  const [activePhoneFilter, setActivePhoneFilter] = useState<string | null>(null);
  const [phoneChip, setPhoneChip] = useState<PhoneDirectoryChip>('all');
  const [expandedPhoneKeys, setExpandedPhoneKeys] = useState<Set<string>>(new Set());

  const cityFacets = useMemo(() => extractCityFacets(orders), [orders]);
  const phoneGroups = useMemo(() => groupOrdersByPhone(orders), [orders]);
  const phoneGroupByKey = useMemo(() => indexPhoneGroupsByKey(phoneGroups), [phoneGroups]);
  const deferredSearch = useDeferredValue(searchQuery);

  useCityFilterAutoReset(cityFilter, cityFacets, setCityFilter);

  const filteredOrders = useMemo(
    () => filterAndSortOrders(orders, { statusFilter, cityFilter, activePhoneFilter, searchQuery: deferredSearch, sortOption }),
    [orders, statusFilter, cityFilter, activePhoneFilter, deferredSearch, sortOption],
  );
  const visiblePhoneGroups = useMemo(
    () => filterPhoneGroups(phoneGroups, { activePhoneFilter, phoneChip, statusFilter, cityFilter, searchQuery: deferredSearch }),
    [phoneGroups, activePhoneFilter, phoneChip, statusFilter, cityFilter, deferredSearch],
  );
  const hasActiveFilters = Boolean(statusFilter !== 'ALL' || cityFilter !== 'ALL' || searchQuery.trim() || activePhoneFilter);

  const resetAllFilters = useCallback(() => {
    setStatusFilter('ALL');
    setCityFilter('ALL');
    setSearchQuery('');
    setActivePhoneFilter(null);
    setPhoneChip('all');
  }, []);

  const applyPhoneFilter = useCallback((phoneKey: string) => {
    if (!phoneKey) return;
    setActivePhoneFilter(phoneKey);
    setExpandedPhoneKeys((prev) => new Set(prev).add(phoneKey));
  }, []);

  const togglePhoneGroup = useCallback((phoneKey: string) => {
    setExpandedPhoneKeys((prev) => togglePhoneKeyInSet(prev, phoneKey));
  }, []);

  const filterPhoneInTable = useCallback((phoneKey: string) => {
    setActivePhoneFilter(phoneKey);
    setViewMode('table');
  }, []);

  return {
    viewMode, setViewMode, statusFilter, setStatusFilter, cityFilter, setCityFilter,
    sortOption, setSortOption, searchQuery, setSearchQuery, activePhoneFilter, setActivePhoneFilter,
    phoneChip, setPhoneChip, expandedPhoneKeys, togglePhoneGroup, filterPhoneInTable, cityFacets,
    phoneGroupByKey, filteredOrders, visiblePhoneGroups, hasActiveFilters, resetAllFilters, applyPhoneFilter,
  };
}

function patchOrdersCacheStatus(
  queryClient: QueryClient,
  sellerId: string | null,
  statusByOrderId: Map<string, OrderDTO['status']>,
) {
  if (statusByOrderId.size === 0) return;
  queryClient.setQueriesData<PageResponse<OrderDTO>>(
    { queryKey: ['orders', 'merchant-list', sellerId] },
    (prev) => {
      if (!prev) return prev;
      return {
        ...prev,
        content: prev.content.map((ord) => {
          const nextStatus = statusByOrderId.get(ord.id);
          return nextStatus ? { ...ord, status: nextStatus } : ord;
        }),
      };
    },
  );
}

function setPendingOrderFlag(prev: Set<string>, orderId: string, pending: boolean): Set<string> {
  const next = new Set(prev);
  if (pending) next.add(orderId);
  else next.delete(orderId);
  return next;
}

function invalidateOrderRelatedQueries(queryClient: QueryClient, session: SessionSnapshot) {
  void queryClient.invalidateQueries({ queryKey: ['orders', 'merchant-list', session.sellerId, session.generation] });
  void queryClient.invalidateQueries({ queryKey: ['dashboard', 'overview', session.sellerId] });
}

function useOrderStatusMutation(session: SessionSnapshot, orders: OrderDTO[], queryClient: QueryClient) {
  const [pendingOrderIds, setPendingOrderIds] = useState<Set<string>>(new Set());

  const handleStatusChange = useCallback(async (spec: { orderId: string; nextStatus: OrderDTO['status'] }) => {
    if (!authStorage.isCurrentSession(session)) return;
    const targetOrder = orders.find((o) => o.id === spec.orderId);
    if (targetOrder && !isOrderTransitionAllowed(targetOrder.status, spec.nextStatus)) return;
    const previousStatus = targetOrder?.status;
    setPendingOrderIds((prev) => setPendingOrderFlag(prev, spec.orderId, true));
    patchOrdersCacheStatus(queryClient, session.sellerId, new Map([[spec.orderId, spec.nextStatus]]));
    try {
      await updateOrderStatus(spec.orderId, spec.nextStatus);
      toastSuccess('orders.updatedToast');
      invalidateOrderRelatedQueries(queryClient, session);
    } catch {
      if (previousStatus) patchOrdersCacheStatus(queryClient, session.sellerId, new Map([[spec.orderId, previousStatus]]));
      toastError('orders.loadError');
    } finally {
      setPendingOrderIds((prev) => setPendingOrderFlag(prev, spec.orderId, false));
    }
  }, [session, orders, queryClient]);

  return { pendingOrderIds, handleStatusChange };
}

function useCancelDialogEscape(opts: {
  isOpen: boolean;
  isConfirming: boolean;
  onDismiss: () => void;
}) {
  useDialogFocus('order-cancel-dialog-title', opts.isOpen);

  useEffect(() => {
    if (!opts.isOpen) return;
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === 'Escape' && !opts.isConfirming) {
        event.preventDefault();
        opts.onDismiss();
      }
    };
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [opts]);
}

function useCancelOrderDialogState(
  handleStatusChange: (spec: { orderId: string; nextStatus: OrderDTO['status'] }) => Promise<void>,
) {
  const [cancelDialogOrders, setCancelDialogOrders] = useState<OrderDTO[] | null>(null);
  const [isConfirmingCancel, setIsConfirmingCancel] = useState(false);
  const isCancelDialogOpen = Boolean(cancelDialogOrders && cancelDialogOrders.length > 0);
  const dismiss = useCallback(() => setCancelDialogOrders(null), []);

  useCancelDialogEscape({ isOpen: isCancelDialogOpen, isConfirming: isConfirmingCancel, onDismiss: dismiss });

  const confirmCancelOrders = useCallback(async () => {
    if (!cancelDialogOrders?.length || isConfirmingCancel) return;
    const target = cancelDialogOrders.find((ord) => isOrderTransitionAllowed(ord.status, 'CANCELLED'));
    if (!target) {
      setCancelDialogOrders(null);
      return;
    }
    setIsConfirmingCancel(true);
    try {
      await handleStatusChange({ orderId: target.id, nextStatus: 'CANCELLED' });
      setCancelDialogOrders(null);
    } finally {
      setIsConfirmingCancel(false);
    }
  }, [cancelDialogOrders, isConfirmingCancel, handleStatusChange]);

  return { cancelDialogOrders, setCancelDialogOrders, isConfirmingCancel, isCancelDialogOpen, confirmCancelOrders };
}

function getMenuActionOrder(menuAnchor: MenuAnchor | null, orders: OrderDTO[]): OrderDTO | null {
  if (!menuAnchor) return null;
  return orders.find((order) => order.id === menuAnchor.orderId) ?? null;
}

function getDrawerActiveOrder(drawerOrderId: string | null, orders: OrderDTO[]): OrderDTO | null {
  if (!drawerOrderId) return null;
  return orders.find((order) => order.id === drawerOrderId) ?? null;
}

function readOrderIdQueryParam(): string | null {
  if (typeof window === 'undefined' || !window.location?.search) return null;
  const raw = new URLSearchParams(window.location.search).get('orderId');
  return raw && raw.trim() ? raw.trim() : null;
}

function useOrderSelectionControls(orders: OrderDTO[], resetFiltersForDeepLink?: () => void) {
  const [drawerOrderId, setDrawerOrderId] = useState<string | null>(readOrderIdQueryParam);
  const [highlightedOrderId, setHighlightedOrderId] = useState<string | null>(readOrderIdQueryParam);
  const [menuAnchor, setMenuAnchor] = useState<MenuAnchor | null>(null);

  useEffect(() => {
    const syncFromUrl = () => {
      const targetOrderId = readOrderIdQueryParam();
      if (!targetOrderId) return;
      resetFiltersForDeepLink?.();
      setHighlightedOrderId(targetOrderId);
      setDrawerOrderId(targetOrderId);
    };
    syncFromUrl();
    if (typeof window === 'undefined' || typeof window.addEventListener !== 'function') return;
    window.addEventListener('popstate', syncFromUrl);
    window.addEventListener('smarttijara:query-sync', syncFromUrl);
    return () => {
      window.removeEventListener('popstate', syncFromUrl);
      window.removeEventListener('smarttijara:query-sync', syncFromUrl);
    };
  }, [resetFiltersForDeepLink]);

  const activeDrawerOrder = useMemo(() => getDrawerActiveOrder(drawerOrderId, orders), [orders, drawerOrderId]);
  const menuOrder = useMemo(() => getMenuActionOrder(menuAnchor, orders), [orders, menuAnchor]);
  useEffect(() => {
    if (menuAnchor && !menuOrder) setMenuAnchor(null);
  }, [menuAnchor, menuOrder]);

  const openOrder = useCallback((orderId: string) => {
    setMenuAnchor(null);
    setHighlightedOrderId(orderId);
    setDrawerOrderId(orderId);
  }, []);

  const closeMenu = useCallback(() => setMenuAnchor(null), []);
  const closeDrawer = useCallback(() => setDrawerOrderId(null), []);

  return { activeDrawerOrder, highlightedOrderId, closeDrawer, menuOrder, menuAnchor, setMenuAnchor, closeMenu, openOrder };
}

export function shouldShowInitialOrdersLoading(
  session: SessionSnapshot,
  ordersQuery: { isLoading: boolean; isError: boolean },
  hasLoadedOrdersOnce: boolean,
  ordersLength: number,
): boolean {
  if (ordersLength > 0 || ordersQuery.isError) return false;
  return !session.sellerId || ordersQuery.isLoading || !hasLoadedOrdersOnce;
}

export function useOrdersWorkspace() {
  const { t, locale, formatNumber, formatCurrency } = useI18n();
  const session = useAuthSession();
  const queryClient = useQueryClient();
  const [page, setPage] = useState(0);

  const ordersQuery = useOrdersListQuery(session, page);
  const orders = useMemo(() => ordersQuery.data?.content ?? [], [ordersQuery.data?.content]);
  const hasLoadedOrdersOnce = ordersQuery.data !== undefined;

  const filters = useOrderFiltersState(orders);
  const statusCounts = useMemo(() => computeOrderStatusCounts(orders), [orders]);
  const operationalKpis = useMemo(
    () => computeOperationalKpis(orders, ordersQuery.data?.totalElements, statusCounts),
    [orders, ordersQuery.data?.totalElements, statusCounts],
  );
  const selection = useOrderSelectionControls(orders, filters.resetAllFilters);
  const mutations = useOrderStatusMutation(session, orders, queryClient);
  const cancelDialog = useCancelOrderDialogState(mutations.handleStatusChange);

  const handleExportCsv = useCallback((targetOrders: OrderDTO[]) => {
    if (targetOrders.length === 0) return;
    const csvContent = buildOrdersCsvPayload(targetOrders, t);
    triggerCsvDownload(csvContent, `smarttijara-orders-${new Date().toISOString().slice(0, 10)}.csv`);
    toastSuccess('orders.toast.csvExported');
  }, [t]);

  const activePhoneGroup = filters.activePhoneFilter
    ? filters.phoneGroupByKey.get(filters.activePhoneFilter) ?? null
    : null;

  return {
    t, locale, formatNumber, formatCurrency, page, setPage, ordersQuery, orders, hasLoadedOrdersOnce,
    isLoadingInitial: shouldShowInitialOrdersLoading(session, ordersQuery, hasLoadedOrdersOnce, orders.length),
    isInitialError: ordersQuery.isError && !hasLoadedOrdersOnce,
    statusCounts, operationalKpis, activePhoneGroup, handleExportCsv,
    ...selection, ...filters, ...mutations, ...cancelDialog,
  };
}
