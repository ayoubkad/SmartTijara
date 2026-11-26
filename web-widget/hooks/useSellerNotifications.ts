'use client';

import { useCallback, useEffect, useMemo, useRef } from 'react';
import { useQuery, useQueryClient, type QueryClient } from '@tanstack/react-query';
import {
  authStorage,
  conversationStreamUrl,
  listNotifications,
  markAllNotificationsRead,
  markNotificationRead,
  type NotificationsResponse,
  type SellerNotificationDTO,
  type SessionSnapshot,
} from '@/lib/api';
import { subscribeToEventStream } from '@/lib/eventStream';
import { toastError, toastSuccess, toastWarning, type AppToastOptions } from '@/lib/appToast';
import { useAuthSession } from '@/hooks/useAuthSession';
import { resolveNotificationTargetUrl } from '@/lib/notificationPresentation';

const NOTIFICATION_LIMIT = 30;
const LIVE_TOAST_RECENCY_MS = 90_000;
const NOTIFICATION_TYPES = new Set<string>(['ORDER_CONFIRMED', 'URGENT_ESCALATION', 'LOW_STOCK']);
const REQUIRED_STRING_FIELDS = ['id', 'title', 'body', 'createdAt'] as const;

export function notificationsQueryKey(sellerId: string | null, generation: number) {
  return ['notifications', sellerId, generation] as const;
}

function isValidNotificationPayload(value: unknown): value is SellerNotificationDTO {
  if (!value || typeof value !== 'object') return false;
  const candidate = value as Record<string, unknown>;
  if (!NOTIFICATION_TYPES.has(String(candidate.type))) return false;
  return REQUIRED_STRING_FIELDS.every((field) => typeof candidate[field] === 'string');
}

function isRecentLiveArrival(createdAt: string): boolean {
  const ts = new Date(createdAt).getTime();
  return Number.isFinite(ts) && (Date.now() - ts) <= LIVE_TOAST_RECENCY_MS;
}

function countUnreadNotifications(items: SellerNotificationDTO[]): number {
  let count = 0;
  for (const item of items) {
    if (!item.isRead) count += 1;
  }
  return count;
}

function prependIncomingNotification(
  prev: NotificationsResponse | undefined,
  incoming: SellerNotificationDTO,
): { next: NotificationsResponse; addedUnread: boolean } {
  const existingList = prev?.notifications ?? [];
  const existingItem = existingList.find((item) => item.id === incoming.id);
  const nextList = [incoming, ...existingList.filter((item) => item.id !== incoming.id)].slice(0, NOTIFICATION_LIMIT);
  const addedUnread = !incoming.isRead && (!existingItem || existingItem.isRead);
  const unreadFloor = countUnreadNotifications(nextList);
  const nextUnread = Math.max((prev?.unreadCount ?? 0) + (addedUnread ? 1 : 0), unreadFloor);
  return { next: { notifications: nextList, unreadCount: nextUnread }, addedUnread };
}

function applyNotificationUpdate(
  prev: NotificationsResponse | undefined,
  update: { id?: string; isRead?: boolean; unreadCount?: number },
): NotificationsResponse | undefined {
  if (!prev || !update.id) return prev;
  const isRead = Boolean(update.isRead ?? true);
  const notifications = prev.notifications.map((n) => (n.id === update.id ? { ...n, isRead } : n));
  const unreadFloor = countUnreadNotifications(notifications);
  const unreadCount = typeof update.unreadCount === 'number'
    ? Math.max(update.unreadCount, unreadFloor)
    : unreadFloor;
  return { notifications, unreadCount };
}

function applyAllNotificationsRead(prev: NotificationsResponse | undefined): NotificationsResponse | undefined {
  if (!prev) return prev;
  return { notifications: prev.notifications.map((n) => ({ ...n, isRead: true })), unreadCount: 0 };
}

function applyOptimisticOneRead(
  prev: NotificationsResponse | undefined,
  notificationId: string,
): NotificationsResponse | undefined {
  if (!prev) return prev;
  const target = prev.notifications.find((n) => n.id === notificationId);
  const wasUnread = Boolean(target && !target.isRead);
  return {
    notifications: prev.notifications.map((n) => (n.id === notificationId ? { ...n, isRead: true } : n)),
    unreadCount: wasUnread ? Math.max(0, prev.unreadCount - 1) : prev.unreadCount,
  };
}

function invalidateNotificationSideEffects(
  queryClient: QueryClient,
  sellerId: string | null,
  type: SellerNotificationDTO['type'],
) {
  void queryClient.invalidateQueries({ queryKey: ['dashboard', 'overview', sellerId] });
  if (type === 'ORDER_CONFIRMED') {
    void queryClient.invalidateQueries({ queryKey: ['orders', 'merchant-list', sellerId] });
  }
  if (type === 'ORDER_CONFIRMED' || type === 'LOW_STOCK') {
    void queryClient.invalidateQueries({ queryKey: ['products', sellerId] });
  }
}

function stringField(meta: Record<string, unknown> | null | undefined, key: string): string {
  const value = meta?.[key];
  return typeof value === 'string' ? value.trim() : '';
}

function buildToastAction(
  item: SellerNotificationDTO,
  onNavigate?: (href: string) => void,
): AppToastOptions | undefined {
  if (!onNavigate) return undefined;
  const targetUrl = resolveNotificationTargetUrl(item);
  return { actionLabelKey: 'notifications.toast.view', onAction: () => onNavigate(targetUrl) };
}

function emitOrderToast(item: SellerNotificationDTO, options?: AppToastOptions) {
  const orderNumber = stringField(item.metadata, 'orderNumber');
  const customer = stringField(item.metadata, 'customerName');
  if (customer && orderNumber) {
    toastSuccess('notifications.toast.newOrderWithCustomer', { orderNumber, customer }, options);
    return;
  }
  if (orderNumber) {
    toastSuccess('notifications.toast.newOrder', { orderNumber }, options);
    return;
  }
  toastSuccess(item.title, undefined, options);
}

function emitEscalationToast(item: SellerNotificationDTO, options?: AppToastOptions) {
  const customer = stringField(item.metadata, 'customerName') || stringField(item.metadata, 'customerPhone');
  if (customer) {
    toastWarning('notifications.toast.urgentEscalation', { customer }, options);
    return;
  }
  toastWarning('notifications.toast.urgentEscalationGeneric', undefined, options);
}

function emitLiveArrivalToast(item: SellerNotificationDTO, onNavigate?: (href: string) => void) {
  if (!isRecentLiveArrival(item.createdAt) || item.isRead) return;
  const options = buildToastAction(item, onNavigate);
  if (item.type === 'ORDER_CONFIRMED') {
    emitOrderToast(item, options);
    return;
  }
  if (item.type === 'URGENT_ESCALATION') {
    emitEscalationToast(item, options);
  }
}

function parseJsonObject<T>(raw: string): T | null {
  try {
    return JSON.parse(raw) as T;
  } catch {
    return null;
  }
}

export function useSellerNotifications(onNavigate?: (href: string) => void) {
  const queryClient = useQueryClient();
  const session = useAuthSession();
  const { sellerId, generation } = session;
  const sessionRef = useRef<SessionSnapshot>(session);
  sessionRef.current = session;
  const queryKey = useMemo(
    () => notificationsQueryKey(sellerId, generation),
    [sellerId, generation],
  );
  const seenLiveIdsRef = useRef<Set<string>>(new Set());
  const onNavigateRef = useRef(onNavigate);
  onNavigateRef.current = onNavigate;

  useEffect(() => {
    seenLiveIdsRef.current.clear();
  }, [sellerId, generation]);

  const query = useQuery<NotificationsResponse>({
    queryKey,
    queryFn: ({ signal }) => listNotifications(NOTIFICATION_LIMIT, signal),
    enabled: Boolean(sellerId),
    staleTime: 15_000,
  });

  useEffect(() => {
    if (!sellerId || typeof window === 'undefined') return;
    const isCurrent = () => authStorage.isCurrentSession(sessionRef.current);
    const onCreated = (event: MessageEvent) => {
      if (!isCurrent()) return;
      const parsed = parseJsonObject<unknown>(event.data);
      if (!isValidNotificationPayload(parsed)) return;
      let shouldToast = false;
      queryClient.setQueryData<NotificationsResponse>(queryKey, (prev) => {
        const { next, addedUnread } = prependIncomingNotification(prev, parsed);
        shouldToast = addedUnread && !seenLiveIdsRef.current.has(parsed.id);
        return next;
      });
      if (shouldToast) {
        seenLiveIdsRef.current.add(parsed.id);
        emitLiveArrivalToast(parsed, onNavigateRef.current);
      }
      invalidateNotificationSideEffects(queryClient, sellerId, parsed.type);
    };
    const onUpdated = (event: MessageEvent) => {
      if (!isCurrent()) return;
      const parsed = parseJsonObject<{ id?: string; isRead?: boolean; unreadCount?: number }>(event.data);
      if (parsed?.id) {
        queryClient.setQueryData<NotificationsResponse>(queryKey, (prev) => applyNotificationUpdate(prev, parsed));
      }
    };
    const onReadAll = () => {
      if (isCurrent()) queryClient.setQueryData<NotificationsResponse>(queryKey, applyAllNotificationsRead);
    };

    return subscribeToEventStream(conversationStreamUrl(), {
      gracePeriodMs: 0,
      onOpen: () => { if (isCurrent()) void queryClient.invalidateQueries({ queryKey }); },
      events: {
        'notification.created': onCreated,
        'notification.updated': onUpdated,
        'notifications.read-all': onReadAll,
      },
    });
  }, [sellerId, generation, queryClient, queryKey]);

  const markAsRead = useCallback(async (notificationId: string) => {
    const activeSession = sessionRef.current;
    if (!authStorage.isCurrentSession(activeSession)) return;
    const previous = queryClient.getQueryData<NotificationsResponse>(queryKey);
    queryClient.setQueryData<NotificationsResponse>(queryKey, (prev) => applyOptimisticOneRead(prev, notificationId));
    try {
      const response = await markNotificationRead(notificationId);
      if (!authStorage.isCurrentSession(activeSession)) return;
      queryClient.setQueryData<NotificationsResponse>(queryKey, (prev) => {
        if (!prev) return prev;
        const notifications = prev.notifications.map((n) => (n.id === notificationId ? response.notification : n));
        return {
          notifications,
          unreadCount: Math.max(response.unreadCount, countUnreadNotifications(notifications)),
        };
      });
    } catch {
      if (!authStorage.isCurrentSession(activeSession)) return;
      queryClient.setQueryData(queryKey, previous);
      toastError('notifications.markReadError');
    }
  }, [queryClient, queryKey]);

  const markAllAsRead = useCallback(async () => {
    const activeSession = sessionRef.current;
    if (!authStorage.isCurrentSession(activeSession)) return;
    const previous = queryClient.getQueryData<NotificationsResponse>(queryKey);
    queryClient.setQueryData<NotificationsResponse>(queryKey, applyAllNotificationsRead);
    try {
      await markAllNotificationsRead();
    } catch {
      if (!authStorage.isCurrentSession(activeSession)) return;
      queryClient.setQueryData(queryKey, previous);
      toastError('notifications.markReadError');
    }
  }, [queryClient, queryKey]);

  const notifications = query.data?.notifications ?? [];
  const unreadNotificationCount = Math.max(
    query.data?.unreadCount ?? 0,
    countUnreadNotifications(notifications),
  );

  return {
    notifications,
    unreadNotificationCount,
    isNotificationsLoading: query.isLoading && Boolean(sellerId),
    markAsRead,
    markAllAsRead,
  };
}
