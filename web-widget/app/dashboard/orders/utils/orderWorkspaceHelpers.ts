import type { OrderDTO } from '@/lib/api';
import {
  formatCityDisplay,
  generateOrdersCsv,
  groupOrdersByPhone,
  matchesOrderPhoneSearch,
  normalizeCityKey,
  normalizePhoneKey,
  sortOrders,
  type OrderSortOption,
  type OrderStatusFilter,
  type PhoneCustomerGroup,
  type PhoneDirectoryChip,
} from '../orderUtils';

export interface OrderFilterCriteria {
  statusFilter: OrderStatusFilter;
  cityFilter: string;
  activePhoneFilter: string | null;
  searchQuery: string;
  sortOption: OrderSortOption;
}

export interface PhoneGroupFilterCriteria {
  activePhoneFilter: string | null;
  phoneChip: PhoneDirectoryChip;
  statusFilter: OrderStatusFilter;
  cityFilter: string;
  searchQuery: string;
}

export function computeOrderStatusCounts(orders: OrderDTO[]): Record<OrderStatusFilter, number> {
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
}

export function computeOperationalKpis(
  orders: OrderDTO[],
  totalElements: number | undefined,
  statusCounts: Record<OrderStatusFilter, number>,
) {
  const total = totalElements ?? orders.length;
  const toShip = statusCounts.CONFIRMED;
  const inTransit = statusCounts.SHIPPED;
  const codToCollect = orders.reduce((sum, ord) => {
    if (ord.status === 'CONFIRMED' || ord.status === 'SHIPPED') {
      return sum + (Number(ord.totalAmount) || 0);
    }
    return sum;
  }, 0);
  return { total, toShip, inTransit, codToCollect };
}

function matchesOrderFacetFilters(order: OrderDTO, criteria: OrderFilterCriteria): boolean {
  if (criteria.statusFilter !== 'ALL' && order.status !== criteria.statusFilter) return false;
  if (criteria.cityFilter !== 'ALL' && normalizeCityKey(order.shippingCity) !== criteria.cityFilter) return false;
  if (criteria.activePhoneFilter && normalizePhoneKey(order.deliveryPhone) !== criteria.activePhoneFilter) return false;
  return true;
}

function matchesOrderSearchQuery(order: OrderDTO, rawQuery: string): boolean {
  if (!rawQuery) return true;
  if (matchesOrderPhoneSearch(order.deliveryPhone, rawQuery)) return true;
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
  return haystack.includes(rawQuery.toLocaleLowerCase());
}

export function filterAndSortOrders(orders: OrderDTO[], criteria: OrderFilterCriteria): OrderDTO[] {
  const rawQ = criteria.searchQuery.trim();
  const matching = orders.filter(
    (order) => matchesOrderFacetFilters(order, criteria) && matchesOrderSearchQuery(order, rawQ),
  );
  return sortOrders(matching, criteria.sortOption);
}

function matchesPhoneChipOption(group: PhoneCustomerGroup, phoneChip: PhoneDirectoryChip): boolean {
  if (phoneChip === 'repeat') return group.totalOrders >= 2;
  if (phoneChip === 'cancelled') return group.cancelledCount > 0;
  if (phoneChip === 'merge') return group.hasMultiplePendingToShip;
  return true;
}

function matchesOrderToolbarFilter(order: OrderDTO, criteria: PhoneGroupFilterCriteria): boolean {
  if (criteria.statusFilter !== 'ALL' && order.status !== criteria.statusFilter) return false;
  return criteria.cityFilter === 'ALL' || normalizeCityKey(order.shippingCity) === criteria.cityFilter;
}

function matchesPhoneGroupChips(group: PhoneCustomerGroup, criteria: PhoneGroupFilterCriteria): boolean {
  if (criteria.activePhoneFilter && group.phoneKey !== criteria.activePhoneFilter) return false;
  if (!matchesPhoneChipOption(group, criteria.phoneChip)) return false;
  return group.orders.some((order) => matchesOrderToolbarFilter(order, criteria));
}

function matchesPhoneGroupPhones(group: PhoneCustomerGroup, rawQuery: string): boolean {
  if (matchesOrderPhoneSearch(group.displayPhone, rawQuery)) return true;
  if (matchesOrderPhoneSearch(group.phoneKey, rawQuery)) return true;
  return group.orders.some((order) => matchesOrderPhoneSearch(order.deliveryPhone, rawQuery));
}

function matchesPhoneGroupSearch(group: PhoneCustomerGroup, rawQuery: string): boolean {
  if (!rawQuery) return true;
  if (matchesPhoneGroupPhones(group, rawQuery)) return true;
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
  return haystack.includes(rawQuery.toLocaleLowerCase());
}

export function filterPhoneGroups(
  phoneGroups: PhoneCustomerGroup[],
  criteria: PhoneGroupFilterCriteria,
): PhoneCustomerGroup[] {
  const rawQ = criteria.searchQuery.trim();
  return phoneGroups.filter(
    (group) => matchesPhoneGroupChips(group, criteria) && matchesPhoneGroupSearch(group, rawQ),
  );
}

export function indexPhoneGroupsByKey(phoneGroups: PhoneCustomerGroup[]): Map<string, PhoneCustomerGroup> {
  const map = new Map<string, PhoneCustomerGroup>();
  for (const group of phoneGroups) {
    map.set(group.phoneKey, group);
  }
  return map;
}

export function buildOrdersCsvPayload(
  targetOrders: OrderDTO[],
  t: (key: string) => string,
): string {
  return generateOrdersCsv(targetOrders, {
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
}

export { groupOrdersByPhone };
