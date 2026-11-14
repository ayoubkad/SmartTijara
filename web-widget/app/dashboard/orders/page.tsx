'use client';

import React, { useDeferredValue, useEffect, useMemo, useState } from 'react';
import Link from 'next/link';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import {
  AlertCircle,
  AlertTriangle,
  ArrowUpDown,
  Banknote,
  ChevronDown,
  Columns3,
  Download,
  LayoutList,
  Loader2,
  MapPin,
  Package,
  Phone,
  RotateCcw,
  Search,
  ShoppingBag,
  Trash2,
  Truck,
  X,
  XCircle,
} from 'lucide-react';
import {
  authStorage,
  listOrders,
  updateOrderStatus,
  type OrderDTO,
  type PageResponse,
} from '@/lib/api';
import { useAuthSession } from '@/hooks/useAuthSession';
import { useDialogFocus } from '@/hooks/useDialogFocus';
import { useI18n } from '@/lib/i18n';
import { toastError, toastSuccess } from '@/lib/appToast';
import {
  Badge,
  Button,
  Card,
  GlassSurface,
  Select,
  Table,
  Tabs,
} from '@/components/ui/commerce';
import { EmptyState } from '@/components/EmptyState';
import OrdersLoading from './loading';
import {
  extractCityFacets,
  formatCityDisplay,
  formatOrderDateParts,
  generateOrdersCsv,
  getOrderTotalQuantity,
  groupOrdersByPhone,
  isOrderTransitionAllowed,
  matchesOrderPhoneSearch,
  normalizeCityKey,
  normalizePhoneKey,
  ORDER_STATUSES,
  paymentLabelKey,
  sortOrders,
  statusBadgeClasses,
  statusBadgeTone,
  triggerCsvDownload,
  type OrderSortOption,
  type OrderStatusFilter,
  type OrderViewMode,
  type PhoneCustomerGroup,
  type PhoneDirectoryChip,
} from './orderUtils';
import {
  CustomerPhoneCluster,
  OrderActionsMenu,
  OrderDetailDrawer,
  OrderMenuTrigger,
  StripeCurrencyAmount,
  paymentBadgeClass,
} from './OrderDetailDrawer';

export default function OrdersPage() {
  const { t, locale, formatNumber, formatCurrency } = useI18n();
  const session = useAuthSession();
  const queryClient = useQueryClient();

  const [viewMode, setViewMode] = useState<OrderViewMode>('table');
  const [statusFilter, setStatusFilter] = useState<OrderStatusFilter>('ALL');
  const [cityFilter, setCityFilter] = useState<string>('ALL');
  const [sortOption, setSortOption] = useState<OrderSortOption>('newest');
  const [searchQuery, setSearchQuery] = useState('');
  const [page, setPage] = useState(0);
  const [pendingOrderIds, setPendingOrderIds] = useState<Set<string>>(new Set());
  const [cancelDialogOrders, setCancelDialogOrders] = useState<OrderDTO[] | null>(null);
  const [isConfirmingCancel, setIsConfirmingCancel] = useState(false);
  const [drawerOrderId, setDrawerOrderId] = useState<string | null>(null);
  const [activePhoneFilter, setActivePhoneFilter] = useState<string | null>(null);
  const [phoneChip, setPhoneChip] = useState<PhoneDirectoryChip>('all');
  const [expandedPhoneKeys, setExpandedPhoneKeys] = useState<Set<string>>(new Set());
  const [menuAnchor, setMenuAnchor] = useState<{
    orderId: string;
    top: number;
    right: number;
    bottom: number;
    left: number;
  } | null>(null);

  const isCancelDialogOpen = Boolean(cancelDialogOrders && cancelDialogOrders.length > 0);
  useDialogFocus('order-cancel-dialog-title', isCancelDialogOpen);

  useEffect(() => {
    if (!isCancelDialogOpen) return;
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === 'Escape' && !isConfirmingCancel) {
        event.preventDefault();
        setCancelDialogOrders(null);
      }
    };
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [isCancelDialogOpen, isConfirmingCancel]);

  const deferredSearch = useDeferredValue(searchQuery);

  const ordersQueryKey = [
    'orders',
    'merchant-list',
    session.sellerId,
    session.generation,
    page,
  ] as const;

  const ordersQuery = useQuery<PageResponse<OrderDTO>>({
    queryKey: ordersQueryKey,
    queryFn: ({ signal }) => listOrders(page, 50, signal),
    placeholderData: (prev, prevQuery) =>
      prevQuery?.queryKey[2] === session.sellerId &&
      prevQuery?.queryKey[3] === session.generation
        ? prev
        : undefined,
    enabled: Boolean(session.sellerId && session.token),
    staleTime: 15_000,
  });

  const orders = useMemo(() => ordersQuery.data?.content ?? [], [ordersQuery.data?.content]);
  const hasLoadedOrdersOnce = ordersQuery.data !== undefined;

  const cityFacets = useMemo(() => extractCityFacets(orders), [orders]);
  const phoneGroups = useMemo(() => groupOrdersByPhone(orders), [orders]);
  const phoneGroupByKey = useMemo(() => {
    const map = new Map<string, PhoneCustomerGroup>();
    for (const group of phoneGroups) map.set(group.phoneKey, group);
    return map;
  }, [phoneGroups]);

  useEffect(() => {
    if (cityFilter !== 'ALL' && !cityFacets.some((f) => f.key === cityFilter)) {
      setCityFilter('ALL');
    }
  }, [cityFilter, cityFacets]);

  const statusCounts = useMemo(() => {
    const counts: Record<OrderStatusFilter, number> = {
      ALL: orders.length,
      CONFIRMED: 0,
      SHIPPED: 0,
      DELIVERED: 0,
      CANCELLED: 0,
    };
    for (const order of orders) {
      if (counts[order.status] !== undefined) counts[order.status] += 1;
    }
    return counts;
  }, [orders]);

  const operationalKpis = useMemo(() => {
    const total = ordersQuery.data?.totalElements ?? orders.length;
    const toShip = statusCounts.CONFIRMED;
    const inTransit = statusCounts.SHIPPED;
    const codToCollect = orders.reduce((sum, ord) => {
      if (ord.status === 'CONFIRMED' || ord.status === 'SHIPPED') {
        return sum + (Number(ord.totalAmount) || 0);
      }
      return sum;
    }, 0);
    return { total, toShip, inTransit, codToCollect };
  }, [orders, ordersQuery.data?.totalElements, statusCounts]);

  const filteredOrders = useMemo(() => {
    const rawQ = deferredSearch.trim();
    const q = rawQ.toLocaleLowerCase();
    const matching = orders.filter((order) => {
      const matchesStatus = statusFilter === 'ALL' || order.status === statusFilter;
      if (!matchesStatus) return false;
      if (cityFilter !== 'ALL' && normalizeCityKey(order.shippingCity) !== cityFilter) {
        return false;
      }
      if (activePhoneFilter && normalizePhoneKey(order.deliveryPhone) !== activePhoneFilter) {
        return false;
      }
      if (!q) return true;
      if (matchesOrderPhoneSearch(order.deliveryPhone, rawQ)) {
        return true;
      }
      const haystack = [
        String(order.orderNumber ?? ''),
        order.deliveryName ?? '',
        order.shippingCity ?? '',
        formatCityDisplay(order.shippingCity),
        order.shippingAddress ?? '',
        ...(order.items ?? []).map((it) => it.productName),
      ]
        .join(' ')
        .toLocaleLowerCase();
      return haystack.includes(q);
    });
    return sortOrders(matching, sortOption);
  }, [orders, statusFilter, cityFilter, activePhoneFilter, deferredSearch, sortOption]);

  const visiblePhoneGroups = useMemo(() => {
    const rawQ = deferredSearch.trim();
    const q = rawQ.toLocaleLowerCase();
    return phoneGroups.filter((group) => {
      if (activePhoneFilter && group.phoneKey !== activePhoneFilter) return false;
      if (phoneChip === 'repeat' && group.totalOrders < 2) return false;
      if (phoneChip === 'cancelled' && group.cancelledCount <= 0) return false;
      if (phoneChip === 'merge' && !group.hasMultiplePendingToShip) return false;
      const matchesToolbar = group.orders.some((order) => {
        if (statusFilter !== 'ALL' && order.status !== statusFilter) return false;
        if (cityFilter !== 'ALL' && normalizeCityKey(order.shippingCity) !== cityFilter) return false;
        return true;
      });
      if (!matchesToolbar) return false;
      if (!q) return true;
      if (
        matchesOrderPhoneSearch(group.displayPhone, rawQ) ||
        matchesOrderPhoneSearch(group.phoneKey, rawQ) ||
        group.orders.some((order) => matchesOrderPhoneSearch(order.deliveryPhone, rawQ))
      ) {
        return true;
      }
      const haystack = [
        group.primaryName,
        ...group.nameAliases,
        group.primaryCity,
        ...group.orders.flatMap((order) => [
          String(order.orderNumber ?? ''),
          order.deliveryName ?? '',
          order.shippingAddress ?? '',
          ...(order.items ?? []).map((item) => item.productName),
        ]),
      ]
        .join(' ')
        .toLocaleLowerCase();
      return haystack.includes(q);
    });
  }, [phoneGroups, activePhoneFilter, phoneChip, statusFilter, cityFilter, deferredSearch]);

  const hasActiveFilters =
    statusFilter !== 'ALL' ||
    cityFilter !== 'ALL' ||
    searchQuery.trim().length > 0 ||
    Boolean(activePhoneFilter);

  const resetAllFilters = () => {
    setStatusFilter('ALL');
    setCityFilter('ALL');
    setSearchQuery('');
    setActivePhoneFilter(null);
    setPhoneChip('all');
  };

  const applyPhoneFilter = (phoneKey: string) => {
    if (!phoneKey) return;
    setActivePhoneFilter(phoneKey);
    setExpandedPhoneKeys((prev) => {
      const next = new Set(prev);
      next.add(phoneKey);
      return next;
    });
  };

  const activeDrawerOrder = useMemo(
    () => (drawerOrderId ? orders.find((o) => o.id === drawerOrderId) ?? null : null),
    [orders, drawerOrderId],
  );
  const menuOrder = useMemo(
    () => (menuAnchor ? orders.find((order) => order.id === menuAnchor.orderId) ?? null : null),
    [orders, menuAnchor],
  );

  useEffect(() => {
    if (menuAnchor && !menuOrder) setMenuAnchor(null);
  }, [menuAnchor, menuOrder]);

  const formatItemsCountLabel = (count: number) => {
    const pluralCat = new Intl.PluralRules(locale).select(count);
    return t(`orders.itemsCount.${pluralCat}`, { count: formatNumber(count) });
  };

  const applyOptimisticStatusMap = (statusByOrderId: Map<string, OrderDTO['status']>) => {
    if (statusByOrderId.size === 0) return;
    queryClient.setQueriesData<PageResponse<OrderDTO>>(
      { queryKey: ['orders', 'merchant-list', session.sellerId] },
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
  };

  const handleStatusChange = async (orderId: string, nextStatus: OrderDTO['status']) => {
    if (!authStorage.isCurrentSession(session)) return;
    const targetOrder = orders.find((o) => o.id === orderId);
    if (targetOrder && !isOrderTransitionAllowed(targetOrder.status, nextStatus)) return;
    const previousStatus = targetOrder?.status;
    setPendingOrderIds((prev) => new Set(prev).add(orderId));
    applyOptimisticStatusMap(new Map([[orderId, nextStatus]]));
    try {
      await updateOrderStatus(orderId, nextStatus);
      toastSuccess('orders.updatedToast');
      void queryClient.invalidateQueries({
        queryKey: ['orders', 'merchant-list', session.sellerId, session.generation],
      });
      void queryClient.invalidateQueries({
        queryKey: ['dashboard', 'overview', session.sellerId],
      });
    } catch {
      if (previousStatus) {
        applyOptimisticStatusMap(new Map([[orderId, previousStatus]]));
      }
      toastError('orders.loadError');
    } finally {
      setPendingOrderIds((prev) => {
        const next = new Set(prev);
        next.delete(orderId);
        return next;
      });
    }
  };

  const confirmCancelOrders = async () => {
    if (!cancelDialogOrders || cancelDialogOrders.length === 0 || isConfirmingCancel) return;
    const target = cancelDialogOrders.find((ord) =>
      isOrderTransitionAllowed(ord.status, 'CANCELLED'),
    );
    if (!target) {
      setCancelDialogOrders(null);
      return;
    }
    setIsConfirmingCancel(true);
    try {
      await handleStatusChange(target.id, 'CANCELLED');
      setCancelDialogOrders(null);
    } finally {
      setIsConfirmingCancel(false);
    }
  };

  const handleExportCsv = (targetOrders: OrderDTO[]) => {
    if (targetOrders.length === 0) return;
    const csvContent = generateOrdersCsv(targetOrders, {
      headers: [
        t('orders.csv.colOrder'),
        t('orders.csv.colDate'),
        t('orders.csv.colCustomer'),
        t('orders.csv.colPhone'),
        t('orders.csv.colCity'),
        t('orders.csv.colItems'),
        t('orders.csv.colQuantity'),
        t('orders.csv.colAmount'),
        t('orders.csv.colStatus'),
      ],
      customerFallback: t('overview.customer'),
      statusLabels: {
        CONFIRMED: t('orders.status.CONFIRMED'),
        SHIPPED: t('orders.status.SHIPPED'),
        DELIVERED: t('orders.status.DELIVERED'),
        CANCELLED: t('orders.status.CANCELLED'),
      },
    });
    const dateStamp = new Date().toISOString().slice(0, 10);
    triggerCsvDownload(csvContent, `smarttijara-orders-${dateStamp}.csv`);
    toastSuccess('orders.toast.csvExported');
  };

  const pluralText = (
    family: 'orderCount' | 'deliveredCount' | 'cancelledCount' | 'merge',
    count: number,
  ) => {
    const category = new Intl.PluralRules(locale).select(count);
    const params = { count: formatNumber(count) };
    if (family === 'orderCount') return t(`orders.phone.orderCount.${category}`, params);
    if (family === 'deliveredCount') return t(`orders.phone.deliveredCount.${category}`, params);
    if (family === 'cancelledCount') return t(`orders.phone.cancelledCount.${category}`, params);
    return t(`orders.phone.merge.${category}`, params);
  };

  const openOrder = (orderId: string) => {
    setMenuAnchor(null);
    setDrawerOrderId(orderId);
  };

  const renderOrderMenu = (order: OrderDTO) => (
    <OrderMenuTrigger
      order={order}
      isUpdating={pendingOrderIds.has(order.id)}
      expanded={menuAnchor?.orderId === order.id}
      onToggle={setMenuAnchor}
    />
  );

  const shouldIgnoreRowClick = (target: EventTarget | null): boolean => {
    if (!(target instanceof Element)) return false;
    return Boolean(target.closest('button, a, input, label, [role="checkbox"], [role="combobox"]'));
  };

  if (
    (!session.sellerId || !session.token || ordersQuery.isLoading || (!hasLoadedOrdersOnce && !ordersQuery.isError)) &&
    orders.length === 0 &&
    !ordersQuery.isError
  ) {
    return <OrdersLoading />;
  }

  if (ordersQuery.isError && !hasLoadedOrdersOnce) {
    return (
      <div className="ui-page pb-12">
        <header className="flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
          <div className="min-w-0">
            <h1 className="text-xl sm:text-2xl font-bold tracking-tight text-foreground">
              {t('orders.title')}
            </h1>
            <p className="mt-1 text-sm text-[var(--text-secondary)]">
              {t('orders.description')}
            </p>
          </div>
        </header>

        <div
          role="alert"
          className="flex items-center justify-between gap-3 rounded-xl border border-destructive/25 bg-destructive/10 px-4 py-3 text-sm text-destructive"
        >
          <div className="flex items-center gap-2.5">
            <AlertCircle className="h-4.5 w-4.5 shrink-0" />
            <span>{t('orders.loadError')}</span>
          </div>
          <Button type="button" variant="secondary" onClick={() => void ordersQuery.refetch()}>
            {t('common.retry')}
          </Button>
        </div>
      </div>
    );
  }

  const codLabel = (status: OrderDTO['status']) => t(paymentLabelKey(status));

  const codFullLabel = (status: OrderDTO['status']) => {
    if (status === 'DELIVERED') return t('orders.cod.collectedFull');
    if (status === 'CANCELLED') return t('orders.cod.voidFull');
    return t('orders.cod.pendingFull');
  };

  const activePhoneGroup = activePhoneFilter
    ? phoneGroupByKey.get(activePhoneFilter) ?? null
    : null;

  const totalPages = ordersQuery.data?.totalPages ?? 1;

  const citySelectOptions = [
    { value: 'ALL', label: t('orders.filter.allCities') },
    ...cityFacets.map((f) => ({
      value: f.key,
      label: `${f.label} (${formatNumber(f.count)})`,
    })),
  ];

  const sortSelectOptions: { value: OrderSortOption; label: string }[] = [
    { value: 'newest', label: t('orders.sort.newest') },
    { value: 'oldest', label: t('orders.sort.oldest') },
    { value: 'amountDesc', label: t('orders.sort.amountDesc') },
    { value: 'amountAsc', label: t('orders.sort.amountAsc') },
  ];

  return (
    <div className="ui-page pb-12">
      {/* 1. Unified Page Header Row (Title + Subtitle on Start, CSV Export + View Switcher on End) */}
      <header className="flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
        <div className="min-w-0">
          <h1 className="text-xl sm:text-2xl font-bold tracking-tight text-foreground">
            {t('orders.title')}
          </h1>
          <p className="mt-1 text-sm text-[var(--text-secondary)]">
            {t('orders.description')}
          </p>
        </div>
        <div className="flex flex-wrap items-center gap-2.5 self-start sm:self-auto shrink-0">
          <Button
            type="button"
            variant="secondary"
            disabled={filteredOrders.length === 0}
            onClick={() => handleExportCsv(filteredOrders)}
            className="!min-h-9 !px-3.5 !py-1.5 !text-xs"
          >
            <Download className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
            <span>{t('orders.export.csv')}</span>
          </Button>
          <Tabs<OrderViewMode>
            value={viewMode}
            onValueChange={setViewMode}
            ariaLabel={t('orders.view.label')}
            items={[
              { value: 'table', label: t('orders.view.table'), icon: LayoutList },
              { value: 'kanban', label: t('orders.view.kanban'), icon: Columns3 },
              { value: 'phone', label: t('orders.view.phone'), icon: Phone },
            ]}
          />
        </div>
      </header>

      {/* 2. Compact 4-metric operational strip */}
      <section className="grid grid-cols-2 gap-3 lg:grid-cols-4" aria-label={t('orders.title')}>
        <div className="stat-card flex items-start justify-between gap-3 p-4">
          <div className="min-w-0">
            <p className="text-xs font-medium text-[var(--text-secondary)]">
              {t('orders.kpi.total')}
            </p>
            <p className="mt-1.5 text-2xl font-bold tabular-nums text-foreground">
              {formatNumber(operationalKpis.total)}
            </p>
            <p className="mt-1 text-xs text-[var(--text-secondary)]">
              {t('orders.kpi.totalSub')}
            </p>
          </div>
          <span className="flex h-9 w-9 shrink-0 items-center justify-center rounded-lg border border-border bg-muted/50 text-[var(--text-secondary)]">
            <ShoppingBag className="h-4 w-4" aria-hidden="true" />
          </span>
        </div>

        <div className="stat-card flex items-start justify-between gap-3 p-4">
          <div className="min-w-0">
            <p className="text-xs font-medium text-[var(--text-secondary)]">
              {t('orders.kpi.toShip')}
            </p>
            <p className="mt-1.5 text-2xl font-bold tabular-nums text-foreground">
              {formatNumber(operationalKpis.toShip)}
            </p>
            <p className="mt-1 text-xs text-[var(--text-secondary)]">
              {t('orders.kpi.toShipSub')}
            </p>
          </div>
          <span className="flex h-9 w-9 shrink-0 items-center justify-center rounded-lg border border-[var(--badge-success-border)] bg-[var(--badge-success-bg)] text-[var(--badge-success-text)]">
            <Package className="h-4 w-4" aria-hidden="true" />
          </span>
        </div>

        <div className="stat-card flex items-start justify-between gap-3 p-4">
          <div className="min-w-0">
            <p className="text-xs font-medium text-[var(--text-secondary)]">
              {t('orders.kpi.inTransit')}
            </p>
            <p className="mt-1.5 text-2xl font-bold tabular-nums text-foreground">
              {formatNumber(operationalKpis.inTransit)}
            </p>
            <p className="mt-1 text-xs text-[var(--text-secondary)]">
              {t('orders.kpi.inTransitSub')}
            </p>
          </div>
          <span className="flex h-9 w-9 shrink-0 items-center justify-center rounded-lg border border-amber-500/25 bg-amber-500/15 text-amber-700 dark:text-amber-400">
            <Truck className="h-4 w-4" aria-hidden="true" />
          </span>
        </div>

        <div className="stat-card flex items-start justify-between gap-3 p-4">
          <div className="min-w-0">
            <p className="text-xs font-medium text-[var(--text-secondary)]">
              {t('orders.kpi.codToCollect')}
            </p>
            <div className="mt-1.5">
              <StripeCurrencyAmount
                amount={operationalKpis.codToCollect}
                formatCurrency={formatCurrency}
                size="lg"
              />
            </div>
            <p className="mt-1 text-xs text-[var(--text-secondary)]">
              {t('orders.kpi.codToCollectSub')}
            </p>
          </div>
          <span className="flex h-9 w-9 shrink-0 items-center justify-center rounded-lg border border-border bg-muted/50 text-[var(--text-secondary)]">
            <Banknote className="h-4 w-4" aria-hidden="true" />
          </span>
        </div>
      </section>

      {ordersQuery.isError && (
        <div
          role="alert"
          className="flex items-center justify-between gap-3 rounded-xl border border-destructive/25 bg-destructive/10 px-4 py-3 text-sm text-destructive"
        >
          <div className="flex items-center gap-2.5">
            <AlertCircle className="h-4.5 w-4.5 shrink-0" />
            <span>{t('orders.loadError')}</span>
          </div>
          <Button type="button" variant="secondary" onClick={() => void ordersQuery.refetch()}>
            {t('common.retry')}
          </Button>
        </div>
      )}

      {/* Search + Status Filter Chips + City Facets + Sort Controls + In-Flow Bulk Selection Bar */}
      <Card className="overflow-hidden">
        <div className="border-b border-border p-4 space-y-3">
          {/* Primary Toolbar Row: Search + Status Chips */}
          <div className="flex flex-col gap-3 lg:flex-row lg:items-center lg:justify-between">
            <div className="relative w-full sm:w-80 sm:max-w-sm">
              <Search
                aria-hidden="true"
                className="pointer-events-none absolute top-1/2 h-4 w-4 -translate-y-1/2 text-muted-foreground"
                style={{ insetInlineStart: '0.875rem' }}
              />
              <input
                type="text"
                dir="auto"
                value={searchQuery}
                onChange={(e) => setSearchQuery(e.target.value)}
                placeholder={t('orders.search.placeholder')}
                aria-label={t('orders.search.placeholder')}
                className="ui-input ps-10 pe-10 h-9 text-xs text-ellipsis"
                style={{ paddingInlineStart: '2.5rem' }}
              />
              {searchQuery && (
                <button
                  type="button"
                  onClick={() => setSearchQuery('')}
                  aria-label={t('common.close')}
                  className="absolute end-2 top-1/2 -translate-y-1/2 rounded p-1 text-muted-foreground hover:text-foreground"
                >
                  <X className="h-3.5 w-3.5" />
                </button>
              )}
            </div>

            <div className="flex flex-wrap items-center gap-1.5">
              {(['ALL', ...ORDER_STATUSES] as const).map((st) => {
                const active = statusFilter === st;
                const label = st === 'ALL' ? t('orders.filter.all') : t(`orders.status.${st}`);
                return (
                  <button
                    key={st}
                    type="button"
                    aria-pressed={active}
                    onClick={() => setStatusFilter(st)}
                    className={`inline-flex items-center gap-1.5 rounded-full border px-3 py-1 text-xs font-medium transition-colors ${
                      active
                        ? 'border-primary/30 bg-accent text-accent-foreground font-semibold'
                        : 'border-border bg-card text-muted-foreground hover:bg-muted hover:text-foreground'
                    }`}
                  >
                    <span>{label}</span>
                    <span className="tabular-nums opacity-75">
                      {formatNumber(statusCounts[st])}
                    </span>
                  </button>
                );
              })}
            </div>
          </div>

          {/* Secondary Toolbar Row: City Filter + Sort Selector + Active Filter Summary */}
          <div className="flex flex-wrap items-center justify-between gap-2.5 pt-2 border-t border-border/60">
            <div className="flex flex-wrap items-center gap-2">
              {/* City Facet Selector */}
              <div className="flex items-center gap-1.5">
                <MapPin className="h-3.5 w-3.5 text-muted-foreground shrink-0" aria-hidden="true" />
                <Select<string>
                  value={cityFilter}
                  options={citySelectOptions}
                  onValueChange={setCityFilter}
                  ariaLabel={t('orders.filter.cityLabel')}
                  className="min-w-[170px] !text-xs"
                />
              </div>

              {/* Sort Selector */}
              <div className="flex items-center gap-1.5">
                <ArrowUpDown
                  className="h-3.5 w-3.5 text-muted-foreground shrink-0"
                  aria-hidden="true"
                />
                <Select<OrderSortOption>
                  value={sortOption}
                  options={sortSelectOptions}
                  onValueChange={setSortOption}
                  ariaLabel={t('orders.sort.label')}
                  className="min-w-[195px] !text-xs"
                />
              </div>
            </div>

            {hasActiveFilters && (
              <div className="flex flex-wrap items-center gap-2.5 text-xs text-[var(--text-secondary)]">
                <span className="tabular-nums font-medium">
                  {t('orders.filter.activeSummary', {
                    shown: formatNumber(filteredOrders.length),
                    total: formatNumber(orders.length),
                  })}
                </span>
                <button
                  type="button"
                  onClick={resetAllFilters}
                  className="inline-flex items-center gap-1 rounded-lg border border-border bg-card px-2.5 py-1 text-xs font-semibold text-foreground hover:bg-muted transition-colors"
                >
                  <RotateCcw className="h-3 w-3 shrink-0" aria-hidden="true" />
                  <span>{t('orders.filter.reset')}</span>
                </button>
              </div>
            )}
          </div>
        </div>

        {viewMode === 'phone' && (
          <div
            className="flex flex-wrap items-center gap-1.5 border-b border-border px-4 py-3"
            role="toolbar"
            aria-label={t('orders.phone.chipLabel')}
          >
            {([
              ['all', 'orders.phone.chip.all'],
              ['repeat', 'orders.phone.chip.repeat'],
              ['cancelled', 'orders.phone.chip.cancelled'],
              ['merge', 'orders.phone.chip.merge'],
            ] as const).map(([value, labelKey]) => {
              const active = phoneChip === value;
              return (
                <button
                  key={value}
                  type="button"
                  aria-pressed={active}
                  onClick={() => setPhoneChip(value)}
                  className={`inline-flex items-center rounded-full border px-3 py-1 text-xs font-medium transition-colors ${
                    active
                      ? 'border-primary/30 bg-accent text-accent-foreground font-semibold'
                      : 'border-border bg-card text-muted-foreground hover:bg-muted hover:text-foreground'
                  }`}
                >
                  {t(labelKey)}
                </button>
              );
            })}
          </div>
        )}

        {activePhoneFilter && (
          <div
            role="status"
            className="flex flex-wrap items-center justify-between gap-3 border-b border-amber-500/30 bg-amber-500/[0.08] px-4 py-2.5"
          >
            <div className="min-w-0 flex-1 space-y-0.5">
              <div className="flex flex-wrap items-center gap-x-2 gap-y-1 text-sm">
                <Phone className="h-4 w-4 shrink-0 text-amber-700 dark:text-amber-300" aria-hidden="true" />
                <bdi
                  dir="ltr"
                  className="font-mono text-sm font-semibold tabular-nums text-foreground [unicode-bidi:isolate]"
                >
                  {activePhoneGroup?.displayPhone || activePhoneFilter}
                </bdi>
                {activePhoneGroup && (
                  <>
                    <span aria-hidden="true" className="text-muted-foreground">·</span>
                    <bdi className="font-semibold text-foreground">
                      {activePhoneGroup.primaryName || t('overview.customer')}
                    </bdi>
                  </>
                )}
              </div>
              {activePhoneGroup && (
                <div className="flex flex-wrap items-center gap-x-2 gap-y-1 text-xs text-[var(--text-secondary)]">
                  <span className="font-medium text-foreground">
                    {pluralText('orderCount', activePhoneGroup.totalOrders)}
                  </span>
                  <span aria-hidden="true" className="text-muted-foreground">·</span>
                  <span className="font-medium text-emerald-700 dark:text-emerald-400">
                    {pluralText('deliveredCount', activePhoneGroup.deliveredCount)}
                  </span>
                  <span aria-hidden="true" className="text-muted-foreground">·</span>
                  <span
                    className={
                      activePhoneGroup.cancelledCount > 0
                        ? 'font-semibold text-rose-600 dark:text-rose-400'
                        : 'text-muted-foreground'
                    }
                  >
                    {pluralText('cancelledCount', activePhoneGroup.cancelledCount)}
                  </span>
                  <span aria-hidden="true" className="text-muted-foreground">·</span>
                  <span className="inline-flex items-center gap-1">
                    <span>{t('orders.phone.spent')}</span>
                    <StripeCurrencyAmount
                      amount={activePhoneGroup.totalSpent}
                      formatCurrency={formatCurrency}
                      size="sm"
                    />
                  </span>
                </div>
              )}
            </div>
            <button
              type="button"
              onClick={() => setActivePhoneFilter(null)}
              className="inline-flex min-h-9 shrink-0 items-center gap-1.5 rounded-lg border border-border bg-card px-3 py-1.5 text-xs font-semibold text-foreground hover:bg-muted transition-colors"
            >
              <X className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
              <span>{t('orders.phone.clearFilter')}</span>
            </button>
          </div>
        )}

        {orders.length === 0 && hasLoadedOrdersOnce && !ordersQuery.isError ? (
          <EmptyState
            icon={ShoppingBag}
            title={t('orders.empty.title')}
            description={t('orders.empty.description')}
            className="border-0 shadow-none py-14"
          />
        ) : filteredOrders.length === 0 && hasLoadedOrdersOnce && !ordersQuery.isError ? (
          <div className="py-12 px-6 text-center space-y-3">
            <p className="text-sm font-medium text-muted-foreground">
              {t('orders.empty.search')}
            </p>
            {hasActiveFilters && (
              <Button
                type="button"
                variant="secondary"
                onClick={resetAllFilters}
                className="!min-h-8 !px-3 !py-1 !text-xs"
              >
                <RotateCcw className="h-3.5 w-3.5" aria-hidden="true" />
                <span>{t('orders.filter.reset')}</span>
              </Button>
            )}
          </div>
        ) : viewMode === 'table' ? (
          <>
            {/* Desktop Table with Bounded Scroll & Sticky Header */}
            <div className="hidden md:block max-h-[calc(100dvh-280px)] min-h-[380px] overflow-auto custom-scrollbar">
              <Table className="commerce-orders-table table-fixed w-full min-w-[1040px]">
                <colgroup>
                  <col className="w-[112px]" />
                  <col className="w-[210px]" />
                  <col className="min-w-[140px]" />
                  <col className="w-[168px]" />
                  <col className="w-[156px]" />
                  <col className="w-[120px]" />
                  <col className="w-[64px]" />
                </colgroup>
                <thead className="sticky top-0 z-20 bg-card shadow-[0_1px_0_0_hsl(var(--border))]">
                  <tr className="border-b border-border bg-slate-50/95 dark:bg-[var(--surface-2)] text-xs font-semibold uppercase tracking-wider text-muted-foreground">
                    <th
                      scope="col"
                      className="!bg-inherit w-[112px] px-3 py-3 text-start whitespace-nowrap"
                    >
                      {t('orders.table.order')}
                    </th>
                    <th
                      scope="col"
                      className="!bg-inherit w-[210px] px-3 py-3 text-start whitespace-nowrap"
                    >
                      {t('orders.table.customer')}
                    </th>
                    <th
                      scope="col"
                      className="!bg-inherit min-w-[140px] px-3 py-3 text-start whitespace-nowrap"
                    >
                      {t('orders.table.items')}
                    </th>
                    <th
                      scope="col"
                      className="!bg-inherit w-[168px] px-3 py-3 text-start whitespace-nowrap"
                    >
                      {t('orders.table.cod')}
                    </th>
                    <th
                      scope="col"
                      className="!bg-inherit w-[156px] min-w-[156px] px-3 py-3 text-end whitespace-nowrap"
                    >
                      {t('orders.table.total')}
                    </th>
                    <th
                      scope="col"
                      className="!bg-inherit w-[120px] min-w-[120px] px-3 py-3 text-start whitespace-nowrap"
                    >
                      {t('orders.table.status')}
                    </th>
                    <th
                      scope="col"
                      className="commerce-orders-sticky-action w-[64px] min-w-[64px] px-3 py-3 text-end whitespace-nowrap"
                    >
                      {t('orders.table.actions')}
                    </th>
                  </tr>
                </thead>
                <tbody className="divide-y divide-border/60">
                  {filteredOrders.map((order) => {
                    const totalQty = getOrderTotalQuantity(order);
                    const { dayMonth, time } = formatOrderDateParts(order.createdAt, locale);
                    const customerDisplayName = order.deliveryName || t('overview.customer');
                    const firstProductName = order.items?.[0]?.productName ?? '—';
                    const formattedCity = formatCityDisplay(order.shippingCity);
                    const phoneGroup = phoneGroupByKey.get(normalizePhoneKey(order.deliveryPhone));
                    const codTooltip = codFullLabel(order.status);
                    return (
                      <tr
                        key={order.id}
                        onClick={(e) => {
                          if (!shouldIgnoreRowClick(e.target)) {
                            openOrder(order.id);
                          }
                        }}
                        className="group min-h-[72px] cursor-pointer transition-colors hover:bg-slate-50/70 dark:hover:bg-white/[0.04]"
                      >
                        <td className="w-[112px] px-3 py-3.5 align-middle">
                          <button
                            type="button"
                            onClick={(e) => {
                              e.stopPropagation();
                              openOrder(order.id);
                            }}
                            aria-label={t('orders.drawer.openDetails', {
                              number: String(order.orderNumber),
                            })}
                            className="font-mono text-xs font-bold text-foreground hover:text-primary hover:underline whitespace-nowrap tabular-nums text-start"
                          >
                            <bdi dir="ltr" className="[unicode-bidi:isolate]">
                              #{order.orderNumber}
                            </bdi>
                          </button>
                          <div className="mt-0.5 text-[13.5px] leading-tight text-[var(--text-secondary)] whitespace-nowrap tabular-nums">
                            {dayMonth}
                          </div>
                          {time && (
                            <div
                              dir="ltr"
                              className="text-xs leading-tight text-[var(--text-secondary)] whitespace-nowrap tabular-nums [unicode-bidi:isolate] text-start"
                            >
                              {time}
                            </div>
                          )}
                        </td>
                        <td className="w-[210px] max-w-[210px] px-3 py-3.5 align-middle">
                          <div
                            className="truncate font-medium text-foreground whitespace-nowrap"
                            title={customerDisplayName}
                          >
                            {order.conversationId ? (
                              <Link
                                href={`/dashboard/customers?selected=${encodeURIComponent(order.conversationId)}`}
                                onClick={(e) => e.stopPropagation()}
                                className="hover:text-primary hover:underline"
                              >
                                <bdi>{customerDisplayName}</bdi>
                              </Link>
                            ) : (
                              <bdi>{customerDisplayName}</bdi>
                            )}
                          </div>
                          {formattedCity && (
                            <div
                              className="mt-0.5 flex items-center gap-1 text-[13.5px] leading-tight text-[var(--text-secondary)] min-w-0"
                              title={formattedCity}
                            >
                              <MapPin className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
                              <span className="truncate whitespace-nowrap">
                                <bdi>{formattedCity}</bdi>
                              </span>
                            </div>
                          )}
                          <div className="mt-0.5">
                            <CustomerPhoneCluster
                              phone={order.deliveryPhone}
                              group={phoneGroup}
                              hideRepeatBadge={Boolean(activePhoneFilter)}
                              onFilter={applyPhoneFilter}
                            />
                          </div>
                        </td>
                        {/* Cohesive Start-Aligned Products Cell */}
                        <td className="min-w-[125px] px-3 py-3.5 align-middle text-start">
                          <div className="flex flex-col items-start min-w-0 max-w-full">
                            <div
                              className="max-w-full truncate text-sm font-medium text-foreground whitespace-nowrap"
                              title={firstProductName}
                            >
                              <bdi dir="auto">{firstProductName}</bdi>
                            </div>
                            <div className="mt-0.5 inline-flex items-center gap-1.5 text-[13px] leading-tight text-[var(--text-secondary)] whitespace-nowrap tabular-nums">
                              <span className="inline-flex items-center rounded border border-border bg-muted/60 px-1.5 py-0.2 font-mono text-xs font-semibold text-foreground tabular-nums">
                                <bdi dir="ltr">×{formatNumber(totalQty)}</bdi>
                              </span>
                              <span>{formatItemsCountLabel(totalQty)}</span>
                            </div>
                          </div>
                        </td>
                        <td className="w-[168px] px-3 py-3.5 align-middle">
                          <span title={codTooltip} className={paymentBadgeClass(order.status)}>
                            <Banknote className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
                            <bdi>{codLabel(order.status)}</bdi>
                          </span>
                        </td>
                        <td className="w-[156px] min-w-[156px] px-3 py-3.5 align-middle text-end whitespace-nowrap">
                          <StripeCurrencyAmount
                            amount={order.totalAmount || 0}
                            formatCurrency={formatCurrency}
                            size="md"
                          />
                        </td>
                        <td className="w-[120px] min-w-[120px] px-3 py-3.5 align-middle whitespace-nowrap">
                          <Badge
                            tone={statusBadgeTone(order.status)}
                            className={`${statusBadgeClasses(order.status)} whitespace-nowrap`}
                          >
                            <span
                              aria-hidden="true"
                              className="h-1.5 w-1.5 shrink-0 rounded-full bg-current"
                            />
                            <span className="whitespace-nowrap">
                              {t(`orders.status.${order.status}`)}
                            </span>
                          </Badge>
                        </td>
                        <td className="commerce-orders-sticky-action w-[64px] min-w-[64px] px-2 py-3.5 align-middle text-end whitespace-nowrap">
                          {renderOrderMenu(order)}
                        </td>
                      </tr>
                    );
                  })}
                </tbody>
              </Table>
            </div>

            {/* Mobile Order Cards */}
            <div className="divide-y divide-border md:hidden">
              {filteredOrders.map((order) => {
                const totalQty = getOrderTotalQuantity(order);
                const formattedCity = formatCityDisplay(order.shippingCity);
                const phoneGroup = phoneGroupByKey.get(normalizePhoneKey(order.deliveryPhone));
                return (
                  <div
                    key={order.id}
                    onClick={(e) => {
                      if (!shouldIgnoreRowClick(e.target)) {
                        openOrder(order.id);
                      }
                    }}
                    className="p-4 space-y-2.5 cursor-pointer hover:bg-slate-50/70 dark:hover:bg-white/[0.03]"
                  >
                    <div className="flex items-center justify-between gap-2">
                      <button
                        type="button"
                        onClick={() => openOrder(order.id)}
                        className="font-mono text-xs font-bold text-foreground hover:text-primary hover:underline tabular-nums"
                      >
                        <bdi dir="ltr">#{order.orderNumber}</bdi>
                      </button>
                      <div className="flex items-center gap-2">
                        <Badge
                        tone={statusBadgeTone(order.status)}
                        className={statusBadgeClasses(order.status)}
                      >
                        <span
                          aria-hidden="true"
                          className="h-1.5 w-1.5 shrink-0 rounded-full bg-current"
                        />
                        <span>{t(`orders.status.${order.status}`)}</span>
                        </Badge>
                        {renderOrderMenu(order)}
                      </div>
                    </div>
                    <div className="flex items-center justify-between gap-2">
                      <span className="text-sm font-semibold text-foreground">
                        <bdi>{order.deliveryName || t('overview.customer')}</bdi>
                      </span>
                      <StripeCurrencyAmount
                        amount={order.totalAmount || 0}
                        formatCurrency={formatCurrency}
                        size="md"
                      />
                    </div>
                    <div className="flex flex-wrap items-center justify-between gap-2 text-xs text-[var(--text-secondary)]">
                      <span>
                        {codLabel(order.status)} · {formatItemsCountLabel(totalQty)}
                      </span>
                      <div className="flex flex-wrap items-center gap-2">
                        {formattedCity && <bdi>{formattedCity}</bdi>}
                        <CustomerPhoneCluster
                          phone={order.deliveryPhone}
                          group={phoneGroup}
                          hideRepeatBadge={Boolean(activePhoneFilter)}
                          onFilter={applyPhoneFilter}
                        />
                      </div>
                    </div>
                  </div>
                );
              })}
            </div>
          </>
        ) : viewMode === 'kanban' ? (
          /* Kanban board */
          <div className="space-y-2 p-4">
          <p className="text-xs text-muted-foreground xl:hidden">{t('orders.kanban.scrollHint')}</p>
          <div className="flex gap-4 overflow-x-auto pb-3 snap-x snap-mandatory custom-scrollbar xl:grid xl:grid-cols-4 xl:overflow-x-visible xl:pb-4 xl:h-[calc(100dvh-290px)] xl:min-h-[480px] xl:max-h-[740px]">
            {ORDER_STATUSES.map((colStatus) => {
              const colOrders = filteredOrders.filter((o) => o.status === colStatus);
              const colTotalMad = colOrders.reduce(
                (sum, ord) => sum + (Number(ord.totalAmount) || 0),
                0,
              );
              return (
                <div
                  key={colStatus}
                  className="flex flex-col shrink-0 w-[290px] sm:w-[320px] xl:w-auto snap-start min-h-[280px] max-h-[540px] xl:max-h-full rounded-xl border border-border bg-muted/30 overflow-hidden"
                >
                  {/* Sticky Column Header */}
                  <div className="sticky top-0 z-10 flex items-center justify-between gap-2 border-b border-border/70 bg-slate-100/90 dark:bg-[var(--surface-2)] px-3.5 py-3 backdrop-blur-xs shrink-0">
                    <div className="flex items-center gap-2 min-w-0">
                      <Badge
                        tone={statusBadgeTone(colStatus)}
                        className={statusBadgeClasses(colStatus)}
                      >
                        <span
                          aria-hidden="true"
                          className="h-1.5 w-1.5 shrink-0 rounded-full bg-current"
                        />
                        <span>{t(`orders.status.${colStatus}`)}</span>
                      </Badge>
                      <span className="inline-flex items-center justify-center rounded-full border border-border bg-card px-2 py-0.2 text-xs font-bold tabular-nums text-foreground">
                        {formatNumber(colOrders.length)}
                      </span>
                    </div>
                    <StripeCurrencyAmount
                      amount={colTotalMad}
                      formatCurrency={formatCurrency}
                      size="sm"
                    />
                  </div>

                  {/* Independent Scrollable Column Body */}
                  {colOrders.length === 0 ? (
                    <div className="flex flex-1 items-center justify-center p-4">
                      <div className="flex w-full flex-col items-center justify-center gap-1.5 rounded-lg border border-dashed border-border/70 p-6 text-center text-xs text-[var(--text-secondary)]">
                        <Package
                          className="h-4 w-4 text-muted-foreground/60"
                          aria-hidden="true"
                        />
                        <span>{t('orders.kanban.empty')}</span>
                      </div>
                    </div>
                  ) : (
                    <div className="flex-1 overflow-y-auto custom-scrollbar p-3 space-y-2.5">
                      {colOrders.map((order) => {
                        const totalQty = getOrderTotalQuantity(order);
                        const { dayMonth, time } = formatOrderDateParts(
                          order.createdAt,
                          locale,
                        );
                        const formattedCity = formatCityDisplay(order.shippingCity);
                        const phoneGroup = phoneGroupByKey.get(normalizePhoneKey(order.deliveryPhone));
                        const firstProductName = order.items?.[0]?.productName ?? '—';
                        return (
                          <div
                            key={order.id}
                            onClick={(e) => {
                              if (!shouldIgnoreRowClick(e.target)) {
                                openOrder(order.id);
                              }
                            }}
                            className="ui-card ui-card--interactive p-3.5 space-y-2.5 cursor-pointer"
                          >
                            {/* Top Row: Order ID + Date */}
                            <div className="flex items-center justify-between gap-2">
                              <button
                                type="button"
                                onClick={() => openOrder(order.id)}
                                aria-label={t('orders.drawer.openDetails', {
                                  number: String(order.orderNumber),
                                })}
                                className="font-mono text-xs font-bold text-foreground hover:text-primary hover:underline whitespace-nowrap tabular-nums"
                              >
                                <bdi dir="ltr" className="[unicode-bidi:isolate]">
                                  #{order.orderNumber}
                                </bdi>
                              </button>
                              <span className="text-xs text-[var(--text-secondary)] whitespace-nowrap tabular-nums">
                                {dayMonth}
                                {time ? ` · ${time}` : ''}
                              </span>
                            </div>

                            {/* Customer Name + City + Phone */}
                            <div className="space-y-1">
                              <p
                                className="truncate text-sm font-semibold text-foreground"
                                title={order.deliveryName || t('overview.customer')}
                              >
                                <bdi>{order.deliveryName || t('overview.customer')}</bdi>
                              </p>
                              <div className="flex flex-col items-start gap-1 text-xs text-[var(--text-secondary)]">
                                {formattedCity && (
                                  <span
                                    className="inline-flex items-center gap-1 truncate max-w-full"
                                    title={formattedCity}
                                  >
                                    <MapPin className="h-3 w-3 shrink-0" aria-hidden="true" />
                                    <bdi className="truncate">{formattedCity}</bdi>
                                  </span>
                                )}
                                <CustomerPhoneCluster
                                  phone={order.deliveryPhone}
                                  group={phoneGroup}
                                  hideRepeatBadge={Boolean(activePhoneFilter)}
                                  onFilter={applyPhoneFilter}
                                />
                              </div>
                            </div>

                            {/* Product Name + Quantity Pill */}
                            <div className="flex items-center justify-between gap-2 rounded-lg border border-border/60 bg-muted/35 px-2.5 py-1.5 text-xs">
                              <span
                                className="truncate font-medium text-foreground min-w-0"
                                title={firstProductName}
                              >
                                <bdi dir="auto">{firstProductName}</bdi>
                              </span>
                              <span className="shrink-0 rounded border border-border bg-card px-1.5 py-0.2 font-mono font-semibold text-foreground tabular-nums">
                                <bdi dir="ltr">×{formatNumber(totalQty)}</bdi>
                              </span>
                            </div>

                            <div className="flex flex-wrap items-center justify-between gap-2 pt-2 border-t border-border/60">
                              <div className="min-w-0 space-y-1">
                                <StripeCurrencyAmount
                                  amount={order.totalAmount || 0}
                                  formatCurrency={formatCurrency}
                                  size="md"
                                />
                                <span className={paymentBadgeClass(order.status)}>
                                  <bdi>{codLabel(order.status)}</bdi>
                                </span>
                              </div>
                              {renderOrderMenu(order)}
                            </div>
                          </div>
                        );
                      })}
                    </div>
                  )}
                </div>
              );
            })}
          </div>
          </div>
        ) : visiblePhoneGroups.length === 0 ? (
          <div className="py-12 px-6 text-center">
            <p className="text-sm font-medium text-muted-foreground">{t('orders.phone.empty')}</p>
          </div>
        ) : (
          <div className="divide-y divide-border">
            {visiblePhoneGroups.map((group) => {
              const expanded = expandedPhoneKeys.has(group.phoneKey);
              const lastParts = formatOrderDateParts(group.lastOrderDate, locale);
              const toggleGroup = () => {
                setExpandedPhoneKeys((prev) => {
                  const next = new Set(prev);
                  if (next.has(group.phoneKey)) next.delete(group.phoneKey);
                  else next.add(group.phoneKey);
                  return next;
                });
              };
              return (
                <section key={group.phoneKey} className="bg-card">
                  <div className="flex items-start gap-3 px-4 py-4">
                    <button
                      type="button"
                      aria-expanded={expanded}
                      aria-label={t('orders.phone.toggle', { phone: group.displayPhone })}
                      onClick={toggleGroup}
                      className="mt-0.5 inline-flex h-8 w-8 shrink-0 items-center justify-center rounded-lg border border-border text-muted-foreground hover:bg-muted"
                    >
                      <ChevronDown
                        className={`h-4 w-4 transition-transform ${expanded ? 'rotate-180' : ''}`}
                        aria-hidden="true"
                      />
                    </button>
                    <div
                      className="min-w-0 flex-1 cursor-pointer"
                      onClick={toggleGroup}
                    >
                      <div className="flex min-w-0 flex-wrap items-center gap-2">
                        <bdi
                          dir="ltr"
                          className="font-mono text-sm font-semibold tabular-nums text-foreground [unicode-bidi:isolate]"
                        >
                          {group.displayPhone}
                        </bdi>
                        <CustomerPhoneCluster
                          phone={group.displayPhone}
                          group={group}
                          copyOnly
                          onFilter={applyPhoneFilter}
                        />
                      </div>
                      <div className="mt-2 flex w-full min-w-0 flex-wrap items-center gap-1.5">
                        <span className="inline-flex items-center rounded-full border border-border bg-muted/70 px-2 py-0.5 text-[11px] font-semibold text-foreground">
                          {pluralText('orderCount', group.totalOrders)}
                        </span>
                        <span className="inline-flex items-center rounded-full border border-emerald-500/30 bg-emerald-500/10 px-2 py-0.5 text-[11px] font-semibold text-emerald-700 dark:text-emerald-400">
                          {pluralText('deliveredCount', group.deliveredCount)}
                        </span>
                        <span
                          className={`inline-flex items-center rounded-full border px-2 py-0.5 text-[11px] font-semibold ${
                            group.cancelledCount > 0
                              ? 'border-rose-500/40 bg-rose-500/15 text-rose-700 dark:text-rose-300'
                              : 'border-border bg-card text-muted-foreground'
                          }`}
                        >
                          {pluralText('cancelledCount', group.cancelledCount)}
                        </span>
                        {group.hasMultiplePendingToShip && (
                          <span className="inline-flex items-center rounded-full border border-amber-500/40 bg-amber-500/15 px-2 py-0.5 text-[11px] font-semibold text-amber-800 dark:text-amber-300">
                            {pluralText('merge', group.confirmedCount)}
                          </span>
                        )}
                      </div>
                      <div className="mt-1.5 flex flex-wrap items-center gap-x-2 gap-y-1 text-sm">
                        <bdi className="font-semibold text-foreground">
                          {group.primaryName || t('overview.customer')}
                        </bdi>
                        {group.primaryCity && (
                          <span className="inline-flex items-center gap-1 text-xs text-[var(--text-secondary)]">
                            <MapPin className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
                            <bdi>{group.primaryCity}</bdi>
                          </span>
                        )}
                      </div>
                      {group.nameAliases.length > 0 && (
                        <p className="mt-1 text-xs text-muted-foreground">
                          <bdi>{t('orders.phone.aliases', { names: group.nameAliases.join(' · ') })}</bdi>
                        </p>
                      )}
                      <div className="mt-2 flex flex-wrap items-center gap-x-3 gap-y-1 text-xs text-[var(--text-secondary)]">
                        <span className="inline-flex items-center gap-1">
                          <span>{t('orders.phone.spent')}</span>
                          <StripeCurrencyAmount
                            amount={group.totalSpent}
                            formatCurrency={formatCurrency}
                            size="sm"
                          />
                        </span>
                        <span>
                          {t('orders.phone.lastOrder')}
                          {' · '}
                          <span className="tabular-nums">{lastParts.dayMonth}</span>
                        </span>
                      </div>
                    </div>
                  </div>
                  {expanded && (
                    <div className="orders-phone-panel border-t border-border bg-muted/30 px-4 py-3 space-y-2">
                      {group.orders.map((order) => {
                        const totalQty = getOrderTotalQuantity(order);
                        const firstProductName = order.items?.[0]?.productName ?? '—';
                        const { dayMonth } = formatOrderDateParts(order.createdAt, locale);
                        return (
                          <div
                            key={order.id}
                            onClick={(event) => {
                              if (!shouldIgnoreRowClick(event.target)) openOrder(order.id);
                            }}
                            className="flex flex-wrap items-center justify-between gap-3 rounded-xl border border-border bg-card px-3 py-2.5 cursor-pointer"
                          >
                            <div className="min-w-0 space-y-1">
                              <div className="flex flex-wrap items-center gap-2">
                                <span className="font-mono text-xs font-bold tabular-nums">
                                  <bdi dir="ltr">#{order.orderNumber}</bdi>
                                </span>
                                <span className="text-xs text-[var(--text-secondary)] tabular-nums">
                                  {dayMonth}
                                </span>
                                <Badge
                                  tone={statusBadgeTone(order.status)}
                                  className={statusBadgeClasses(order.status)}
                                >
                                  <span>{t(`orders.status.${order.status}`)}</span>
                                </Badge>
                                <span className={paymentBadgeClass(order.status)}>
                                  <bdi>{codLabel(order.status)}</bdi>
                                </span>
                              </div>
                              <p className="truncate text-sm text-foreground">
                                <bdi dir="auto">{firstProductName}</bdi>
                                <span className="ms-2 text-xs text-muted-foreground tabular-nums">
                                  <bdi dir="ltr">×{formatNumber(totalQty)}</bdi>
                                </span>
                              </p>
                            </div>
                            <div className="flex items-center gap-2">
                              <StripeCurrencyAmount
                                amount={order.totalAmount || 0}
                                formatCurrency={formatCurrency}
                                size="sm"
                              />
                              {renderOrderMenu(order)}
                            </div>
                          </div>
                        );
                      })}
                      <div className="flex justify-end pt-1">
                        <button
                          type="button"
                          onClick={() => {
                            setActivePhoneFilter(group.phoneKey);
                            setViewMode('table');
                          }}
                          className="inline-flex min-h-8 items-center rounded-lg border border-border bg-card px-3 py-1.5 text-xs font-semibold text-foreground hover:bg-muted"
                        >
                          {t('orders.phone.filterInTable')}
                        </button>
                      </div>
                    </div>
                  )}
                </section>
              );
            })}
          </div>
        )}

        {totalPages > 1 && (
          <div className="flex items-center justify-end gap-2 border-t border-border px-4 py-3">
            <Button
              type="button"
              variant="secondary"
              disabled={page === 0 || ordersQuery.isFetching}
              onClick={() => setPage((p) => Math.max(0, p - 1))}
            >
              {t('products.actions.previous')}
            </Button>
            <Button
              type="button"
              variant="secondary"
              disabled={ordersQuery.data?.last || ordersQuery.isFetching}
              onClick={() => setPage((p) => p + 1)}
            >
              {t('products.actions.next')}
            </Button>
          </div>
        )}
      </Card>

      {/* Interactive Order Detail Slide-Over Drawer */}
      <OrderActionsMenu
        order={menuOrder}
        anchor={menuAnchor}
        isUpdating={Boolean(menuOrder && pendingOrderIds.has(menuOrder.id))}
        onClose={() => setMenuAnchor(null)}
        onDeliver={() => {
          if (!menuOrder) return;
          void handleStatusChange(menuOrder.id, 'DELIVERED');
        }}
        onUndeliver={() => {
          if (!menuOrder) return;
          void handleStatusChange(menuOrder.id, 'CONFIRMED');
        }}
        onDelete={() => {
          if (!menuOrder) return;
          setCancelDialogOrders([menuOrder]);
        }}
      />

      <OrderDetailDrawer
        order={activeDrawerOrder}
        isUpdating={Boolean(activeDrawerOrder && pendingOrderIds.has(activeDrawerOrder.id))}
        onClose={() => setDrawerOrderId(null)}
        onStatusChange={(orderId, nextStatus) => void handleStatusChange(orderId, nextStatus)}
        onRequestCancel={(order) => setCancelDialogOrders([order])}
      />

      {/* Required Order Cancellation Confirmation Dialog */}
      {isCancelDialogOpen && cancelDialogOrders && (
        <div
          className="fixed inset-0 z-[140] flex items-center justify-center p-4"
          role="dialog"
          aria-modal="true"
          aria-labelledby="order-cancel-dialog-title"
        >
          <button
            type="button"
            className="ui-dialog-backdrop absolute inset-0"
            onClick={() => {
              if (!isConfirmingCancel) setCancelDialogOrders(null);
            }}
            aria-label={t('orders.cancelDialog.back')}
          />
          <GlassSurface
            variant="dialog"
            className="animate-scale-in relative z-10 w-full max-w-md overflow-hidden p-6 space-y-4"
          >
            <div className="flex items-start gap-3.5">
              <div className="flex h-11 w-11 shrink-0 items-center justify-center rounded-xl border border-rose-500/30 bg-rose-500/10 text-rose-600 dark:text-rose-400">
                {cancelDialogOrders.some((o) => o.status === 'SHIPPED' || o.status === 'DELIVERED') ? (
                  <AlertTriangle className="h-5 w-5" aria-hidden="true" />
                ) : (
                  <XCircle className="h-5 w-5" aria-hidden="true" />
                )}
              </div>
              <div className="min-w-0 flex-1">
                <h2
                  id="order-cancel-dialog-title"
                  className="text-base font-semibold text-foreground"
                >
                  {cancelDialogOrders.length === 1
                    ? t('orders.cancelDialog.titleSingle')
                    : t('orders.cancelDialog.titleBulk')}
                </h2>

                {cancelDialogOrders.length === 1 ? (
                  <p className="mt-1 flex flex-wrap items-center gap-1.5 text-sm font-medium text-foreground">
                    <span className="font-mono font-bold tabular-nums">
                      <bdi dir="ltr">#{cancelDialogOrders[0].orderNumber}</bdi>
                    </span>
                    <span aria-hidden="true" className="text-muted-foreground">
                      ·
                    </span>
                    <span>
                      <bdi>{cancelDialogOrders[0].deliveryName || t('overview.customer')}</bdi>
                    </span>
                  </p>
                ) : (
                  <p className="mt-1 text-xs font-mono text-[var(--text-secondary)] break-words">
                    {cancelDialogOrders.map((o) => `#${o.orderNumber}`).join(', ')}
                  </p>
                )}
              </div>
            </div>

            <div
              className={`rounded-xl border p-3.5 text-xs sm:text-sm leading-relaxed ${
                cancelDialogOrders.some((o) => o.status === 'SHIPPED' || o.status === 'DELIVERED')
                  ? 'border-amber-500/35 bg-amber-500/10 text-amber-800 dark:text-amber-300 font-medium'
                  : 'border-rose-500/25 bg-rose-500/8 text-[var(--text-secondary)]'
              }`}
            >
              {cancelDialogOrders.length === 1
                ? cancelDialogOrders[0].status === 'SHIPPED' || cancelDialogOrders[0].status === 'DELIVERED'
                  ? t('orders.cancelDialog.warningShipped')
                  : t('orders.cancelDialog.warningConfirmed')
                : cancelDialogOrders.some((o) => o.status === 'SHIPPED' || o.status === 'DELIVERED')
                  ? t('orders.cancelDialog.warningBulkShipped')
                  : t('orders.cancelDialog.warningBulkConfirmed')}
            </div>

            <div className="flex items-center justify-end gap-2.5 pt-2">
              <Button
                type="button"
                variant="secondary"
                disabled={isConfirmingCancel}
                onClick={() => setCancelDialogOrders(null)}
              >
                {t('orders.cancelDialog.back')}
              </Button>
              <Button
                type="button"
                variant="danger"
                disabled={isConfirmingCancel}
                onClick={() => void confirmCancelOrders()}
              >
                {isConfirmingCancel ? (
                  <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" />
                ) : (
                  <Trash2 className="h-4 w-4" aria-hidden="true" />
                )}
                <span>
                  {cancelDialogOrders.length === 1
                    ? t('orders.cancelDialog.confirm')
                    : t('orders.cancelDialog.confirmBulk')}
                </span>
              </Button>
            </div>
          </GlassSurface>
        </div>
      )}
    </div>
  );
}
