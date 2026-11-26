import type { SellerNotificationDTO } from '@/lib/api';
import type { TranslationParams } from '@/lib/i18n/core';

type TranslateFn = (key: string, params?: TranslationParams) => string;
type FormatNumberFn = (val: number | bigint | string, options?: Intl.NumberFormatOptions) => string;

const ESCALATION_MOTIFS = new Set(['TAKEOVER', 'COMPLAINT', 'TECHNICAL_ERROR', 'GENERAL']);
const CONVERSATION_CHANNELS = new Set(['WHATSAPP', 'INSTAGRAM']);

function stringMeta(meta: Record<string, unknown> | null | undefined, key: string): string {
  const value = meta?.[key];
  return typeof value === 'string' ? value.trim() : '';
}

function numberMeta(meta: Record<string, unknown> | null | undefined, key: string): number | null {
  const value = meta?.[key];
  return typeof value === 'number' && Number.isFinite(value) ? value : null;
}

function resolveOrderTargetUrl(item: SellerNotificationDTO): string {
  if (!item.referenceId) return '/dashboard/orders';
  return `/dashboard/orders?orderId=${encodeURIComponent(item.referenceId)}`;
}

function resolveEscalationTargetUrl(item: SellerNotificationDTO): string {
  if (!item.referenceId) return '/dashboard/customers?status=REQUIRES_ATTENTION';
  const params = new URLSearchParams();
  if (item.channel && CONVERSATION_CHANNELS.has(item.channel)) {
    params.set('channel', item.channel);
  }
  params.set('selected', item.referenceId);
  return `/dashboard/customers?${params.toString()}`;
}

function resolveStockTargetUrl(item: SellerNotificationDTO): string {
  const stockFilter = item.metadata?.outOfStock === true ? 'OUT_OF_STOCK' : 'LOW_STOCK';
  const params = new URLSearchParams({ stock: stockFilter });
  if (item.referenceId) params.set('highlight', item.referenceId);
  return `/dashboard/products?${params.toString()}`;
}

export function resolveNotificationTargetUrl(item: SellerNotificationDTO): string {
  if (item.type === 'ORDER_CONFIRMED') return resolveOrderTargetUrl(item);
  if (item.type === 'URGENT_ESCALATION') return resolveEscalationTargetUrl(item);
  return resolveStockTargetUrl(item);
}

function formatOrderTitle(item: SellerNotificationDTO, t: TranslateFn): string {
  const orderNumber = stringMeta(item.metadata, 'orderNumber');
  return orderNumber ? t('notifications.item.orderTitle', { orderNumber }) : item.title;
}

function formatLowStockTitle(item: SellerNotificationDTO, t: TranslateFn): string {
  const productName = stringMeta(item.metadata, 'productName');
  if (!productName) return item.title;
  const key = item.metadata?.outOfStock === true
    ? 'notifications.item.outOfStockTitle'
    : 'notifications.item.lowStockTitle';
  return t(key, { productName });
}

function formatEscalationTitle(item: SellerNotificationDTO, t: TranslateFn): string {
  const motif = stringMeta(item.metadata, 'motif').toUpperCase();
  return ESCALATION_MOTIFS.has(motif) ? t(`notifications.item.escalationTitle.${motif}`) : item.title;
}

export function formatNotificationTitle(item: SellerNotificationDTO, t: TranslateFn): string {
  if (item.type === 'ORDER_CONFIRMED') return formatOrderTitle(item, t);
  if (item.type === 'LOW_STOCK') return formatLowStockTitle(item, t);
  if (item.type === 'URGENT_ESCALATION') return formatEscalationTitle(item, t);
  return item.title;
}

export function formatNotificationBody(
  item: SellerNotificationDTO,
  t: TranslateFn,
  formatNumber: FormatNumberFn,
): string {
  if (item.type !== 'LOW_STOCK') return item.body;
  const qty = numberMeta(item.metadata, 'stockQuantity');
  if (qty === null) return item.body;
  return qty <= 0
    ? t('notifications.item.outOfStockBody')
    : t('notifications.item.lowStockBody', { count: formatNumber(qty) });
}
