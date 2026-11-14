import type { OrderDTO, OrderItemDTO } from '@/lib/api';

export type OrderViewMode = 'table' | 'kanban' | 'phone';
export type PhoneDirectoryChip = 'all' | 'repeat' | 'cancelled' | 'merge';
export type OrderStatusFilter = 'ALL' | OrderDTO['status'];
export type OrderAction = 'SHIP' | 'DELIVER' | 'CANCEL';
export type OrderSortOption = 'newest' | 'oldest' | 'amountDesc' | 'amountAsc';

export const ORDER_STATUSES: OrderDTO['status'][] = [
  'CONFIRMED',
  'SHIPPED',
  'DELIVERED',
  'CANCELLED',
];

/**
 * Single source of truth for status-gated order actions across Table rows,
 * Kanban cards, Mobile cards, Order Detail Drawer, and the Bulk Selection Bar.
 */
export const ORDER_STATUS_ACTIONS: Record<OrderDTO['status'], readonly OrderAction[]> = {
  CONFIRMED: ['SHIP', 'CANCEL'],
  SHIPPED: ['DELIVER', 'CANCEL'],
  DELIVERED: [],
  CANCELLED: [],
};

export function getAllowedOrderActions(status: OrderDTO['status']): readonly OrderAction[] {
  return ORDER_STATUS_ACTIONS[status] ?? [];
}

/**
 * Merchant transitions: deliver, reopen as not-delivered, or cancel.
 * Reopening a shipped or delivered order returns it to CONFIRMED without restocking.
 */
export function isOrderTransitionAllowed(
  from: OrderDTO['status'],
  to: OrderDTO['status'],
): boolean {
  if (from === to) return false;
  if (to === 'DELIVERED') return from === 'CONFIRMED' || from === 'SHIPPED';
  if (to === 'CONFIRMED') return from === 'SHIPPED' || from === 'DELIVERED';
  if (to === 'CANCELLED') return from !== 'CANCELLED';
  if (to === 'SHIPPED') return from === 'CONFIRMED';
  return false;
}

export function getBulkActionSummary(selectedOrders: OrderDTO[]) {
  if (selectedOrders.length === 0) {
    return {
      shipEligible: [] as OrderDTO[],
      deliverEligible: [] as OrderDTO[],
      cancelEligible: [] as OrderDTO[],
      canShip: false,
      canDeliver: false,
      canCancel: false,
      allSameStatus: true,
      hasMixedStatuses: false,
      hasAnyAction: false,
    };
  }
  const uniqueStatuses = new Set(selectedOrders.map((o) => o.status));
  const allSameStatus = uniqueStatuses.size <= 1;
  const hasMixedStatuses = uniqueStatuses.size > 1;

  // Intersection only: an action is offered in the bulk bar ONLY if it is valid for EVERY selected order.
  const canShip = selectedOrders.every((o) =>
    getAllowedOrderActions(o.status).includes('SHIP'),
  );
  const canDeliver = selectedOrders.every((o) =>
    getAllowedOrderActions(o.status).includes('DELIVER'),
  );
  const canCancel = selectedOrders.every((o) =>
    getAllowedOrderActions(o.status).includes('CANCEL'),
  );

  const shipEligible = canShip ? selectedOrders : ([] as OrderDTO[]);
  const deliverEligible = canDeliver ? selectedOrders : ([] as OrderDTO[]);
  const cancelEligible = canCancel ? selectedOrders : ([] as OrderDTO[]);

  return {
    shipEligible,
    deliverEligible,
    cancelEligible,
    canShip,
    canDeliver,
    canCancel,
    allSameStatus,
    hasMixedStatuses,
    hasAnyAction: canShip || canDeliver || canCancel,
  };
}

export function statusBadgeTone(
  status: OrderDTO['status'],
): 'info' | 'warning' | 'success' | 'danger' {
  switch (status) {
    case 'CONFIRMED':
      return 'success';
    case 'SHIPPED':
      return 'warning';
    case 'DELIVERED':
      return 'success';
    case 'CANCELLED':
      return 'danger';
  }
}

export function statusBadgeClasses(status: OrderDTO['status']): string {
  switch (status) {
    case 'CONFIRMED':
    case 'DELIVERED':
      return 'font-semibold';
    case 'SHIPPED':
      return '!bg-amber-500/15 !text-amber-700 dark:!text-amber-400 !border-amber-500/25 font-semibold';
    case 'CANCELLED':
      return '!bg-rose-500/15 !text-rose-700 dark:!text-rose-400 !border-rose-500/25 font-semibold';
  }
}

/**
 * Canonical Moroccan digit key: `0658957078`, `+212 658-957078` and `212658957078`
 * all collapse to `212658957078`.
 */
export function normalizePhoneKey(raw: string | null | undefined): string {
  if (!raw) return '';
  let digits = String(raw).replace(/\D/g, '');
  if (!digits) return '';
  if (digits.startsWith('00')) digits = digits.slice(2);
  if (digits.startsWith('212')) {
    return digits.length >= 12 ? digits.slice(0, 12) : digits;
  }
  if (digits.startsWith('0') && digits.length >= 10) {
    return `212${digits.slice(1, 10)}`;
  }
  if (digits.length === 9 && /^[567]/.test(digits)) {
    return `212${digits}`;
  }
  return digits;
}

export function formatMoroccanPhone(raw: string | null | undefined): string {
  if (!raw) return '';
  const key = normalizePhoneKey(raw);
  if (key.startsWith('212') && key.length === 12) {
    return `+212 ${key.slice(3, 6)}-${key.slice(6, 12)}`;
  }
  return raw.trim();
}

/**
 * Checks whether a user search query matches an order's phone number (or canonical phone key),
 * normalizing both sides with `normalizePhoneKey` so queries like `+212 658-657078`,
 * `0658657078`, `212658657078`, `658657078`, or partial digit/formatted fragments match reliably.
 */
export function matchesOrderPhoneSearch(
  rawPhone: string | null | undefined,
  rawQuery: string,
): boolean {
  const q = rawQuery.trim();
  if (!q || !rawPhone) return false;

  const storedPhoneKey = normalizePhoneKey(rawPhone);
  const formattedPhone = formatMoroccanPhone(rawPhone);
  const queryLower = q.toLocaleLowerCase();

  if (
    rawPhone.toLocaleLowerCase().includes(queryLower) ||
    formattedPhone.toLocaleLowerCase().includes(queryLower)
  ) {
    return true;
  }

  // Only treat the query as a phone query when it has no letters (digits + phone punctuation only)
  if (/[^\d+\s().-]/.test(q)) {
    return false;
  }

  const queryPhoneKey = normalizePhoneKey(q);
  const queryDigits = q.replace(/\D/g, '');
  if (!queryDigits || !storedPhoneKey) return false;

  if (queryPhoneKey && storedPhoneKey.includes(queryPhoneKey)) {
    return true;
  }

  const strippedLeadingZero =
    queryDigits.startsWith('0') && queryDigits.length > 1 ? queryDigits.slice(1) : queryDigits;

  return (
    storedPhoneKey.includes(queryDigits) ||
    (strippedLeadingZero.length >= 3 && storedPhoneKey.includes(strippedLeadingZero))
  );
}

export interface PhoneCustomerGroup {
  phoneKey: string;
  displayPhone: string;
  primaryName: string;
  nameAliases: string[];
  primaryCity: string;
  orders: OrderDTO[];
  totalOrders: number;
  confirmedCount: number;
  shippedCount: number;
  deliveredCount: number;
  cancelledCount: number;
  totalSpent: number;
  lastOrderDate: string;
  hasMultiplePendingToShip: boolean;
}

function customerNameKey(name: string): string {
  return name.trim().replace(/\s+/g, ' ').toLocaleLowerCase();
}

/**
 * Aggregates orders by canonical phone so a merchant can see repeat buyers,
 * cancellations, and confirmed parcels that can ship together.
 */
export function groupOrdersByPhone(orders: OrderDTO[]): PhoneCustomerGroup[] {
  const buckets = new Map<string, OrderDTO[]>();
  for (const order of orders) {
    const phoneKey = normalizePhoneKey(order.deliveryPhone);
    if (!phoneKey) continue;
    const existing = buckets.get(phoneKey);
    if (existing) existing.push(order);
    else buckets.set(phoneKey, [order]);
  }

  const groups: PhoneCustomerGroup[] = [];
  for (const [phoneKey, list] of buckets) {
    const sorted = [...list].sort((a, b) => {
      const timeA = new Date(a.createdAt).getTime() || 0;
      const timeB = new Date(b.createdAt).getTime() || 0;
      return timeB - timeA;
    });

    const names: string[] = [];
    const seenNames = new Set<string>();
    for (const order of sorted) {
      const rawName = (order.deliveryName || '').trim().replace(/\s+/g, ' ');
      if (!rawName) continue;
      const key = customerNameKey(rawName);
      if (seenNames.has(key)) continue;
      seenNames.add(key);
      names.push(rawName);
    }

    let primaryCity = '';
    for (const order of sorted) {
      const city = formatCityDisplay(order.shippingCity);
      if (city) {
        primaryCity = city;
        break;
      }
    }

    let confirmedCount = 0;
    let shippedCount = 0;
    let deliveredCount = 0;
    let cancelledCount = 0;
    let totalSpent = 0;
    for (const order of sorted) {
      if (order.status === 'CONFIRMED') confirmedCount += 1;
      else if (order.status === 'SHIPPED') shippedCount += 1;
      else if (order.status === 'DELIVERED') deliveredCount += 1;
      else if (order.status === 'CANCELLED') cancelledCount += 1;
      if (order.status !== 'CANCELLED') {
        totalSpent += Number(order.totalAmount) || 0;
      }
    }

    const samplePhone = sorted.find((order) => order.deliveryPhone)?.deliveryPhone;
    groups.push({
      phoneKey,
      displayPhone: formatMoroccanPhone(samplePhone) || `+${phoneKey}`,
      primaryName: names[0] ?? '',
      nameAliases: names.slice(1),
      primaryCity,
      orders: sorted,
      totalOrders: sorted.length,
      confirmedCount,
      shippedCount,
      deliveredCount,
      cancelledCount,
      totalSpent,
      lastOrderDate: sorted[0]?.createdAt ?? '',
      hasMultiplePendingToShip: confirmedCount >= 2,
    });
  }

  groups.sort((a, b) => {
    const timeA = new Date(a.lastOrderDate).getTime() || 0;
    const timeB = new Date(b.lastOrderDate).getTime() || 0;
    return timeB - timeA;
  });
  return groups;
}

export function paymentLabelKey(
  status: OrderDTO['status'],
): 'orders.cod.pending' | 'orders.cod.collected' | 'orders.cod.void' {
  if (status === 'DELIVERED') return 'orders.cod.collected';
  if (status === 'CANCELLED') return 'orders.cod.void';
  return 'orders.cod.pending';
}

export function formatOrderDateParts(
  value: string | number | Date,
  locale: string,
): { dayMonth: string; time: string } {
  const date = value instanceof Date ? value : new Date(value);
  if (!Number.isFinite(date.getTime())) {
    return { dayMonth: '—', time: '' };
  }
  const tag = locale === 'ar' ? 'ar-MA' : 'fr-MA';
  const dayMonth = new Intl.DateTimeFormat(tag, {
    day: 'numeric',
    month: 'short',
  }).format(date);
  const time = new Intl.DateTimeFormat(tag, {
    hour: '2-digit',
    minute: '2-digit',
    hour12: false,
  }).format(date);
  return { dayMonth, time };
}

export function formatOrderFullDateTime(value: string | number | Date, locale: string): string {
  const date = value instanceof Date ? value : new Date(value);
  if (!Number.isFinite(date.getTime())) {
    return '—';
  }
  const tag = locale === 'ar' ? 'ar-MA' : 'fr-MA';
  return new Intl.DateTimeFormat(tag, {
    day: 'numeric',
    month: 'short',
    year: 'numeric',
    hour: '2-digit',
    minute: '2-digit',
    hour12: false,
  }).format(date);
}

const CITY_CANONICAL_ALIASES: Record<string, { key: string; display: string }> = {
  casa: { key: 'casablanca', display: 'Casablanca' },
  casablanca: { key: 'casablanca', display: 'Casablanca' },
  'dar el beida': { key: 'casablanca', display: 'Casablanca' },
  kech: { key: 'marrakech', display: 'Marrakech' },
  marrakesh: { key: 'marrakech', display: 'Marrakech' },
  marrakech: { key: 'marrakech', display: 'Marrakech' },
  fez: { key: 'fes', display: 'Fès' },
  fes: { key: 'fes', display: 'Fès' },
  'fès': { key: 'fes', display: 'Fès' },
  meknes: { key: 'meknes', display: 'Meknès' },
  'meknès': { key: 'meknes', display: 'Meknès' },
  tangier: { key: 'tanger', display: 'Tanger' },
  tanger: { key: 'tanger', display: 'Tanger' },
  sale: { key: 'sale', display: 'Salé' },
  'salé': { key: 'sale', display: 'Salé' },
  tetouan: { key: 'tetouan', display: 'Tétouan' },
  'tétouan': { key: 'tetouan', display: 'Tétouan' },
  laayoune: { key: 'laayoune', display: 'Laâyoune' },
  'laâyoune': { key: 'laayoune', display: 'Laâyoune' },
};

/**
 * Normalizes a raw city string into a grouping key (handles case/whitespace/aliases
 * while preserving Arabic script city names intact).
 */
export function normalizeCityKey(rawCity: string | null | undefined): string {
  if (!rawCity) return '';
  const collapsed = rawCity.trim().replace(/\s+/g, ' ');
  if (!collapsed) return '';
  const lower = collapsed.toLocaleLowerCase();
  const alias = CITY_CANONICAL_ALIASES[lower];
  if (alias) return alias.key;
  return lower;
}

/**
 * Formats a raw city string for clean UI presentation:
 * - Preserves Arabic script strings (e.g., "الراشدية", "واد زم")
 * - Resolves common Moroccan aliases ("casa" -> "Casablanca")
 * - Title-cases Latin city names ("oued zem" -> "Oued Zem")
 */
export function formatCityDisplay(rawCity: string | null | undefined): string {
  if (!rawCity) return '';
  const collapsed = rawCity.trim().replace(/\s+/g, ' ');
  if (!collapsed) return '';
  const lower = collapsed.toLocaleLowerCase();
  const alias = CITY_CANONICAL_ALIASES[lower];
  if (alias) return alias.display;
  if (/[\u0600-\u06FF]/.test(collapsed)) {
    return collapsed;
  }
  return collapsed
    .split(' ')
    .map((word) => (word.length > 0 ? word[0].toLocaleUpperCase() + word.slice(1).toLocaleLowerCase() : ''))
    .join(' ');
}

export interface CityFacet {
  key: string;
  label: string;
  count: number;
}

export function extractCityFacets(orders: OrderDTO[]): CityFacet[] {
  const map = new Map<string, { label: string; count: number }>();
  for (const order of orders) {
    const key = normalizeCityKey(order.shippingCity);
    if (!key) continue;
    const existing = map.get(key);
    if (existing) {
      existing.count += 1;
    } else {
      map.set(key, {
        label: formatCityDisplay(order.shippingCity),
        count: 1,
      });
    }
  }
  return Array.from(map.entries())
    .map(([key, val]) => ({ key, label: val.label, count: val.count }))
    .sort((a, b) => b.count - a.count || a.label.localeCompare(b.label));
}

export function sortOrders(orders: OrderDTO[], sortOption: OrderSortOption): OrderDTO[] {
  const copy = [...orders];
  copy.sort((a, b) => {
    if (sortOption === 'amountDesc') {
      const diff = (Number(b.totalAmount) || 0) - (Number(a.totalAmount) || 0);
      if (diff !== 0) return diff;
    } else if (sortOption === 'amountAsc') {
      const diff = (Number(a.totalAmount) || 0) - (Number(b.totalAmount) || 0);
      if (diff !== 0) return diff;
    }
    const timeA = new Date(a.createdAt).getTime() || 0;
    const timeB = new Date(b.createdAt).getTime() || 0;
    return sortOption === 'oldest' ? timeA - timeB : timeB - timeA;
  });
  return copy;
}

export interface SplitCurrencyResult {
  integerPart: string;
  suffixPart: string;
}

/**
 * Splits a formatted currency string (e.g. "360,00 MAD", "1 250,00 د.م.", "360.00 MAD")
 * into its main integer value and the fractional + currency suffix for Stripe-style hierarchy.
 */
export function splitCurrencyParts(formatted: string): SplitCurrencyResult {
  const clean = (formatted ?? '').trim();
  const match = clean.match(/^([+-]?[\d\s\u00A0\u202F.,]+?)([.,]\d{2}(?:\s*\S.*)?|\s+[^\d\s].*)$/);
  if (match) {
    return {
      integerPart: match[1].trim(),
      suffixPart: match[2],
    };
  }
  return {
    integerPart: clean,
    suffixPart: '',
  };
}

export function getOrderTotalQuantity(order: OrderDTO): number {
  const items = order.items ?? [];
  const sum = items.reduce((acc, item) => acc + (Number(item.quantity) || 0), 0);
  return sum || items.length || 0;
}

export function getOrderItemUnitPrice(item: OrderItemDTO): number {
  if (typeof item.agreedUnitPrice === 'number' && Number.isFinite(item.agreedUnitPrice)) {
    return item.agreedUnitPrice;
  }
  if (typeof item.unitPrice === 'number' && Number.isFinite(item.unitPrice)) {
    return item.unitPrice;
  }
  if (typeof item.catalogUnitPrice === 'number' && Number.isFinite(item.catalogUnitPrice)) {
    return item.catalogUnitPrice;
  }
  return 0;
}

export function getOrderItemLineTotal(item: OrderItemDTO): number {
  if (typeof item.lineTotal === 'number' && Number.isFinite(item.lineTotal)) {
    return item.lineTotal;
  }
  if (typeof item.subtotal === 'number' && Number.isFinite(item.subtotal)) {
    return item.subtotal;
  }
  return (Number(item.quantity) || 1) * getOrderItemUnitPrice(item);
}

export function buildCourierSummaryText(
  order: OrderDTO,
  options: {
    customerFallback: string;
    formattedTotal: string;
    paymentLabel: string;
  },
): string {
  const orderRef = `#${order.orderNumber}`;
  const customerName = (order.deliveryName || options.customerFallback).trim();
  const city = formatCityDisplay(order.shippingCity);
  const address = (order.shippingAddress || '').trim();
  const locationPart = [city, address].filter(Boolean).join(' - ') || '—';
  const phone = formatMoroccanPhone(order.deliveryPhone) || order.deliveryPhone || '—';
  const itemsPart =
    (order.items ?? [])
      .map((it) => `${it.productName} (×${it.quantity || 1})`)
      .join(', ') || '—';
  return `📦 ${orderRef} | 👤 ${customerName} | 📍 ${locationPart} | 📞 ${phone} | 🛍️ ${itemsPart} | 💰 ${options.formattedTotal} (${options.paymentLabel})`;
}

export function escapeCsvCell(value: string | number | null | undefined): string {
  const raw = value === null || value === undefined ? '' : String(value);
  const sanitized = /^[=+\-@]/.test(raw) ? `'${raw}` : raw;
  if (/[",\r\n]/.test(sanitized)) {
    return `"${sanitized.replace(/"/g, '""')}"`;
  }
  return sanitized;
}

export interface OrderCsvLabels {
  headers: [string, string, string, string, string, string, string, string, string];
  customerFallback: string;
  statusLabels: Record<OrderDTO['status'], string>;
}

/**
 * Generates an Excel-compatible UTF-8 with BOM (\uFEFF) CSV string for Moroccan
 * delivery companies, preserving Arabic names and cities without mojibake.
 */
export function generateOrdersCsv(orders: OrderDTO[], labels: OrderCsvLabels): string {
  const headerLine = labels.headers.map(escapeCsvCell).join(',');
  const rows = orders.map((order) => {
    const itemsSummary = (order.items ?? [])
      .map((it) => `${it.productName} (x${it.quantity || 1})`)
      .join(' + ');
    const totalQty = getOrderTotalQuantity(order);
    const totalAmount = (Number(order.totalAmount) || 0).toFixed(2);
    const createdDate = order.createdAt ? new Date(order.createdAt) : null;
    const isoDate =
      createdDate && Number.isFinite(createdDate.getTime())
        ? createdDate.toISOString().slice(0, 16).replace('T', ' ')
        : String(order.createdAt ?? '');

    return [
      `#${order.orderNumber}`,
      isoDate,
      order.deliveryName || labels.customerFallback,
      formatMoroccanPhone(order.deliveryPhone) || order.deliveryPhone || '',
      formatCityDisplay(order.shippingCity),
      itemsSummary,
      totalQty,
      totalAmount,
      labels.statusLabels[order.status] ?? order.status,
    ]
      .map(escapeCsvCell)
      .join(',');
  });

  return `\uFEFF${[headerLine, ...rows].join('\r\n')}`;
}

export function triggerCsvDownload(csvWithBom: string, filename: string): void {
  if (typeof window === 'undefined' || typeof document === 'undefined') return;
  const content = csvWithBom.startsWith('\uFEFF') ? csvWithBom : `\uFEFF${csvWithBom}`;
  const blob = new Blob([content], { type: 'text/csv;charset=utf-8;' });
  const url = URL.createObjectURL(blob);
  const anchor = document.createElement('a');
  anchor.href = url;
  anchor.download = filename;
  anchor.style.display = 'none';
  document.body.appendChild(anchor);
  anchor.click();
  document.body.removeChild(anchor);
  window.setTimeout(() => URL.revokeObjectURL(url), 1000);
}

/**
 * Computes the next Set of selected order IDs when selecting/deselecting a row
 * with optional Shift+Click range selection across filteredOrders.
 */
export function computeContiguousSelection(
  filteredOrders: OrderDTO[],
  currentSelectedIds: Set<string>,
  anchorIndex: number | null,
  targetIndex: number,
  shiftKey: boolean,
): Set<string> {
  const next = new Set(currentSelectedIds);
  const targetOrder = filteredOrders[targetIndex];
  if (!targetOrder) return next;

  const shouldSelect = !next.has(targetOrder.id);

  if (
    shiftKey &&
    anchorIndex !== null &&
    anchorIndex >= 0 &&
    anchorIndex < filteredOrders.length
  ) {
    const start = Math.min(anchorIndex, targetIndex);
    const end = Math.max(anchorIndex, targetIndex);
    for (let i = start; i <= end; i += 1) {
      const id = filteredOrders[i]?.id;
      if (!id) continue;
      if (shouldSelect) next.add(id);
      else next.delete(id);
    }
  } else {
    if (shouldSelect) next.add(targetOrder.id);
    else next.delete(targetOrder.id);
  }

  return next;
}
