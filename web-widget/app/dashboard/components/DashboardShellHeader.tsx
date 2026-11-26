'use client';

import React from 'react';
import Link from 'next/link';
import {
  AlertTriangle,
  Bell,
  Check,
  CheckCheck,
  CheckCircle2,
  ChevronDown,
  ChevronRight,
  Flame,
  LogOut,
  Menu,
  Moon,
  Package,
  Search,
  Settings,
  ShoppingBag,
  Sun,
  User,
} from 'lucide-react';
import type { SellerNotificationDTO, SellerNotificationType } from '@/lib/api';
import { formatRelativeTime } from '@/lib/formatRelativeTime';
import { formatNotificationBody, formatNotificationTitle } from '@/lib/notificationPresentation';
import LanguageSelector from '@/components/LanguageSelector';
import { useI18n } from '@/lib/i18n';
import { useTheme } from '@/lib/theme';
import type { DashboardNavItem } from '../hooks/useDashboardShell';

interface DashboardShellHeaderProps {
  segment: string | null;
  isConversationWorkspace: boolean;
  isCollapsed: boolean;
  isMobileMenuOpen: boolean;
  mobileNavigationOpenerRef: React.RefObject<HTMLButtonElement>;
  allNavItems: DashboardNavItem[];
  attentionCount: number;
  requiresAttentionCount: number;
  hotLeadsCount: number;
  notifications: SellerNotificationDTO[];
  unreadNotificationCount: number;
  totalActiveNotifications?: number;
  isNotificationsLoading: boolean;
  isNotificationsOpen: boolean;
  isAccountOpen: boolean;
  notificationsRef: React.RefObject<HTMLDivElement>;
  accountMenuRef: React.RefObject<HTMLDivElement>;
  sellerName: string | null;
  sellerPlan: 'FREE' | 'STARTER' | 'PRO';
  onOpenMobileMenu: () => void;
  onToggleSidebar: () => void;
  onOpenCommand: () => void;
  onToggleNotifications: () => void;
  onCloseNotifications: () => void;
  onSelectNotification: (item: SellerNotificationDTO) => void;
  onMarkNotificationRead: (id: string) => void;
  onMarkAllNotificationsRead: () => void;
  onToggleAccount: () => void;
  onCloseAccount: () => void;
  onLogout: () => void;
}

const NOTIFICATION_BADGE_STYLE: Record<SellerNotificationType, { box: string; Icon: React.ElementType }> = {
  ORDER_CONFIRMED: {
    box: 'border-emerald-500/25 bg-emerald-500/12 text-emerald-600 dark:text-emerald-400',
    Icon: ShoppingBag,
  },
  URGENT_ESCALATION: {
    box: 'border-rose-500/25 bg-rose-500/12 text-rose-600 dark:text-rose-400',
    Icon: AlertTriangle,
  },
  LOW_STOCK: {
    box: 'border-amber-500/25 bg-amber-500/12 text-amber-600 dark:text-amber-400',
    Icon: Package,
  },
};

function NotificationTypeBadge({ type }: { type: SellerNotificationType }) {
  const { box, Icon } = NOTIFICATION_BADGE_STYLE[type];
  return (
    <span className={`mt-0.5 flex h-8 w-8 shrink-0 items-center justify-center rounded-lg border ${box}`}>
      <Icon className="h-4 w-4" aria-hidden="true" />
    </span>
  );
}

function NotificationListItem(props: {
  item: SellerNotificationDTO;
  onSelect: (item: SellerNotificationDTO) => void;
  onMarkRead: (id: string) => void;
}) {
  const { t, formatNumber } = useI18n();
  const { item } = props;
  const title = formatNotificationTitle(item, t);
  const body = formatNotificationBody(item, t, formatNumber);
  const rowBg = item.isRead
    ? 'hover:bg-muted/70'
    : 'bg-accent/55 hover:bg-accent/80 dark:bg-white/[0.04] dark:hover:bg-white/[0.07]';
  const dotColor = item.type === 'URGENT_ESCALATION' ? 'bg-rose-500' : 'bg-emerald-500';

  return (
    <div className={`group flex items-start gap-2.5 rounded-lg p-2.5 transition-colors ${rowBg}`}>
      <button type="button" onClick={() => props.onSelect(item)} className="flex min-w-0 flex-1 items-start gap-2.5 text-start">
        <NotificationTypeBadge type={item.type} />
        <div className="min-w-0 flex-1">
          <div className="flex items-center justify-between gap-2">
            <span className="inline-flex items-center gap-1.5 text-[11px] font-semibold text-muted-foreground">
              <span>{t(`notifications.category.${item.type}`)}</span>
              {!item.isRead && <span aria-hidden="true" className={`h-1.5 w-1.5 rounded-full ${dotColor}`} />}
            </span>
            <span className="shrink-0 text-[11px] tabular-nums text-muted-foreground">
              {formatRelativeTime(item.createdAt)}
            </span>
          </div>
          <p className="mt-0.5 truncate text-xs font-semibold text-foreground group-hover:text-primary transition-colors">
            <bdi dir="auto">{title}</bdi>
          </p>
          <p className="mt-0.5 line-clamp-2 text-[11.5px] leading-snug text-muted-foreground">
            <bdi dir="auto">{body}</bdi>
          </p>
        </div>
      </button>
      {!item.isRead && (
        <button
          type="button"
          onClick={(e) => {
            e.stopPropagation();
            props.onMarkRead(item.id);
          }}
          aria-label={t('notifications.markReadLabel')}
          title={t('notifications.markReadLabel')}
          className="mt-1 flex h-6 w-6 shrink-0 items-center justify-center rounded-md text-muted-foreground hover:bg-card hover:text-foreground transition-colors"
        >
          <Check className="h-3.5 w-3.5" aria-hidden="true" />
        </button>
      )}
    </div>
  );
}

function NotificationsPopoverHeader(props: {
  totalActiveCount: number;
  unreadCount: number;
  onMarkAllRead: () => void;
}) {
  const { t, formatNumber } = useI18n();
  return (
    <div className="flex items-center justify-between gap-2 border-b border-border pb-2.5 mb-2">
      <div className="flex items-center gap-2">
        <span className="text-xs font-semibold uppercase tracking-wider text-muted-foreground">
          {t('navigation.notifications')}
        </span>
        {props.totalActiveCount > 0 && (
          <span
            data-testid="notifications-popover-count"
            className="rounded-full bg-emerald-500/15 px-2 py-0.5 text-[11px] font-semibold tabular-nums text-emerald-700 dark:text-emerald-300"
          >
            {formatNumber(props.totalActiveCount)}
          </span>
        )}
      </div>
      {props.unreadCount > 0 && (
        <button
          type="button"
          onClick={props.onMarkAllRead}
          className="inline-flex items-center gap-1 rounded-md px-2 py-1 text-[11px] font-semibold text-primary hover:bg-accent transition-colors"
        >
          <CheckCheck className="h-3.5 w-3.5" aria-hidden="true" />
          <span>{t('notifications.markAllRead')}</span>
        </button>
      )}
    </div>
  );
}

function NotificationsFollowUpSection(props: {
  hasNotifications: boolean;
  requiresAttentionCount: number;
  hotLeadsCount: number;
  onClose: () => void;
}) {
  const { t, formatNumber } = useI18n();
  return (
    <div className={`${props.hasNotifications ? 'border-t border-border pt-2' : ''} space-y-1`}>
      <p className="px-1.5 text-[11px] font-semibold uppercase tracking-wider text-muted-foreground">
        {t('notifications.followUpSection')}
      </p>
      {props.requiresAttentionCount > 0 && (
        <Link href="/dashboard/customers?status=REQUIRES_ATTENTION" onClick={props.onClose} className="flex items-center justify-between gap-2 rounded-lg p-2 text-xs hover:bg-muted transition-colors">
          <span className="flex items-center gap-2 font-medium text-foreground">
            <AlertTriangle className="h-3.5 w-3.5 shrink-0 text-rose-500" aria-hidden="true" />
            {t('metrics.intervention')}
          </span>
          <span className="font-bold tabular-nums text-rose-600 dark:text-rose-400">
            {formatNumber(props.requiresAttentionCount)}
          </span>
        </Link>
      )}
      {props.hotLeadsCount > 0 && (
        <Link href="/dashboard/customers?status=HOT_LEAD" onClick={props.onClose} className="flex items-center justify-between gap-2 rounded-lg p-2 text-xs hover:bg-muted transition-colors">
          <span className="flex items-center gap-2 font-medium text-foreground">
            <Flame className="h-3.5 w-3.5 shrink-0 text-amber-500" aria-hidden="true" />
            {t('metrics.hotLeads')}
          </span>
          <span className="font-bold tabular-nums text-amber-600 dark:text-amber-400">
            {formatNumber(props.hotLeadsCount)}
          </span>
        </Link>
      )}
    </div>
  );
}

function NotificationsPopoverContent(props: {
  notifications: SellerNotificationDTO[];
  isLoading: boolean;
  attentionCount: number;
  requiresAttentionCount: number;
  hotLeadsCount: number;
  onSelectNotification: (item: SellerNotificationDTO) => void;
  onMarkRead: (id: string) => void;
  onClose: () => void;
}) {
  const { t } = useI18n();
  const hasNotifications = props.notifications.length > 0;

  if (props.isLoading && !hasNotifications) {
    return <div className="py-6 text-center text-xs text-muted-foreground">{t('common.loading')}</div>;
  }
  if (!hasNotifications && props.attentionCount === 0) {
    return (
      <div className="flex items-center gap-2.5 py-5 px-2 text-xs text-muted-foreground">
        <CheckCircle2 className="h-4 w-4 shrink-0 text-emerald-500" aria-hidden="true" />
        <span>{t('navigation.notificationsEmpty')}</span>
      </div>
    );
  }
  return (
    <div className="space-y-2">
      {hasNotifications && (
        <div className="custom-scrollbar max-h-80 space-y-1 overflow-y-auto pe-0.5">
          {props.notifications.map((item) => (
            <NotificationListItem key={item.id} item={item} onSelect={props.onSelectNotification} onMarkRead={props.onMarkRead} />
          ))}
        </div>
      )}
      {props.attentionCount > 0 && (
        <NotificationsFollowUpSection
          hasNotifications={hasNotifications}
          requiresAttentionCount={props.requiresAttentionCount}
          hotLeadsCount={props.hotLeadsCount}
          onClose={props.onClose}
        />
      )}
    </div>
  );
}

function countUnreadItems(notifications: SellerNotificationDTO[]): number {
  let count = 0;
  for (const item of notifications) {
    if (!item.isRead) count += 1;
  }
  return count;
}

export function resolveActiveNotificationCounts(params: {
  notifications: SellerNotificationDTO[];
  unreadCount: number;
  attentionCount: number;
  requiresAttentionCount: number;
  hotLeadsCount: number;
  totalActiveCount?: number;
}): { effectiveUnreadCount: number; effectiveAttentionCount: number; totalActiveCount: number } {
  const effectiveUnreadCount = Math.max(0, params.unreadCount, countUnreadItems(params.notifications));
  const followUpSum = Math.max(0, params.requiresAttentionCount) + Math.max(0, params.hotLeadsCount);
  const effectiveAttentionCount = Math.max(0, params.attentionCount, followUpSum);
  const computedTotal = effectiveUnreadCount + effectiveAttentionCount;
  const totalActiveCount = typeof params.totalActiveCount === 'number'
    ? Math.max(params.totalActiveCount, computedTotal)
    : computedTotal;
  return { effectiveUnreadCount, effectiveAttentionCount, totalActiveCount };
}

export function NotificationsPopover(props: {
  notifications: SellerNotificationDTO[];
  unreadCount: number;
  totalActiveCount?: number;
  isLoading: boolean;
  attentionCount: number;
  requiresAttentionCount: number;
  hotLeadsCount: number;
  onSelectNotification: (item: SellerNotificationDTO) => void;
  onMarkRead: (id: string) => void;
  onMarkAllRead: () => void;
  onClose: () => void;
}) {
  const { t } = useI18n();
  const counts = resolveActiveNotificationCounts(props);

  return (
    <div
      role="region"
      aria-label={t('navigation.notifications')}
      className="absolute end-0 top-full mt-2 z-[90] w-[20rem] sm:w-[23rem] rounded-xl border border-border bg-card p-3 text-card-foreground shadow-2xl"
    >
      <NotificationsPopoverHeader
        totalActiveCount={counts.totalActiveCount}
        unreadCount={counts.effectiveUnreadCount}
        onMarkAllRead={props.onMarkAllRead}
      />
      <NotificationsPopoverContent
        notifications={props.notifications}
        isLoading={props.isLoading}
        attentionCount={counts.effectiveAttentionCount}
        requiresAttentionCount={props.requiresAttentionCount}
        hotLeadsCount={props.hotLeadsCount}
        onSelectNotification={props.onSelectNotification}
        onMarkRead={props.onMarkRead}
        onClose={props.onClose}
      />
    </div>
  );
}

export function NotificationBellControl(props: {
  notificationsRef: React.RefObject<HTMLDivElement>;
  notifications: SellerNotificationDTO[];
  unreadCount: number;
  totalActiveCount?: number;
  isLoading: boolean;
  isOpen: boolean;
  attentionCount: number;
  requiresAttentionCount: number;
  hotLeadsCount: number;
  onToggle: () => void;
  onClose: () => void;
  onSelectNotification: (item: SellerNotificationDTO) => void;
  onMarkRead: (id: string) => void;
  onMarkAllRead: () => void;
}) {
  const { t } = useI18n();
  const counts = resolveActiveNotificationCounts(props);
  const hasNotifications = counts.totalActiveCount > 0;

  return (
    <div ref={props.notificationsRef} className="relative">
      <button
        type="button"
        onClick={props.onToggle}
        aria-label={t('navigation.notifications')}
        aria-expanded={props.isOpen}
        className="relative flex h-9 w-9 items-center justify-center rounded-lg border border-border bg-card text-muted-foreground hover:bg-muted hover:text-foreground transition-colors"
      >
        <Bell className="h-4 w-4" aria-hidden="true" />
        {hasNotifications && (
          <span
            data-testid="notification-bell-dot"
            aria-hidden="true"
            className="pointer-events-none absolute end-1.5 top-1.5 z-10 h-2 w-2 rounded-full bg-emerald-500 ring-2 ring-card"
          />
        )}
      </button>
      {props.isOpen && (
        <NotificationsPopover
          notifications={props.notifications}
          unreadCount={counts.effectiveUnreadCount}
          totalActiveCount={counts.totalActiveCount}
          isLoading={props.isLoading}
          attentionCount={counts.effectiveAttentionCount}
          requiresAttentionCount={props.requiresAttentionCount}
          hotLeadsCount={props.hotLeadsCount}
          onSelectNotification={props.onSelectNotification}
          onMarkRead={props.onMarkRead}
          onMarkAllRead={props.onMarkAllRead}
          onClose={props.onClose}
        />
      )}
    </div>
  );
}

function AccountPopover(props: {
  sellerName: string | null;
  sellerPlan: 'FREE' | 'STARTER' | 'PRO';
  onClose: () => void;
  onLogout: () => void;
}) {
  const { t } = useI18n();
  const planLabel = props.sellerPlan === 'PRO'
    ? t('navigation.pro')
    : props.sellerPlan === 'STARTER'
      ? t('navigation.starter')
      : t('navigation.free');

  return (
    <div className="absolute end-0 top-full mt-2 z-[90] w-56 rounded-xl border border-border bg-[var(--surface-1,#FFFFFF)] dark:bg-[var(--surface-2,#17211E)] p-1.5 text-popover-foreground shadow-2xl animate-scale-in">
      <div className="border-b border-border px-3 py-2">
        <p className="truncate text-xs font-semibold text-foreground">{props.sellerName || t('navigation.admin')}</p>
        <p className="mt-0.5 text-xs text-muted-foreground">{planLabel}</p>
      </div>
      <div className="py-1 space-y-0.5">
        <Link href="/dashboard/settings" onClick={props.onClose} className="flex w-full items-center gap-2 rounded-lg px-3 py-2 text-xs font-medium text-foreground hover:bg-muted transition-colors">
          <Settings className="h-3.5 w-3.5 text-muted-foreground" aria-hidden="true" />
          <span>{t('navigation.storeSettings')}</span>
        </Link>
        <button type="button" onClick={props.onLogout} className="flex w-full items-center gap-2 rounded-lg px-3 py-2 text-xs font-medium text-destructive hover:bg-destructive/10 transition-colors">
          <LogOut className="h-3.5 w-3.5" aria-hidden="true" />
          <span>{t('navigation.logout')}</span>
        </button>
      </div>
    </div>
  );
}

function HeaderBreadcrumbs(props: {
  isConversationWorkspace: boolean;
  activeRouteLabel: string;
}) {
  const { t } = useI18n();
  const hideClass = props.isConversationWorkspace ? 'md:inline' : 'sm:inline';
  return (
    <div className="flex min-w-0 items-center gap-2 text-sm text-muted-foreground">
      <span className={`hidden shrink-0 ${hideClass}`}>
        {t('navigation.workspace')}
        <span aria-hidden="true" className="ms-2 text-border">/</span>
      </span>
      {props.isConversationWorkspace ? (
        <h1 className="truncate text-sm font-semibold text-foreground">{t('customers.ui.conversations')}</h1>
      ) : (
        <span className="truncate font-semibold text-foreground">{props.activeRouteLabel}</span>
      )}
    </div>
  );
}

function ThemeToggleButton() {
  const { t } = useI18n();
  const { resolvedTheme, toggleTheme } = useTheme();
  const isDark = resolvedTheme === 'dark';
  return (
    <button
      type="button"
      onClick={toggleTheme}
      aria-label={t('navigation.themeToggle')}
      title={isDark ? t('navigation.themeLight') : t('navigation.themeDark')}
      className="flex h-9 w-9 items-center justify-center rounded-lg border border-border bg-card text-muted-foreground hover:bg-muted hover:text-foreground transition-colors"
    >
      {isDark ? <Sun className="h-4 w-4 text-amber-400" aria-hidden="true" /> : <Moon className="h-4 w-4" aria-hidden="true" />}
    </button>
  );
}

export function DashboardShellHeader(props: DashboardShellHeaderProps) {
  const { t } = useI18n();
  const activeRouteLabel = props.allNavItems.find(
    (item) => item.href === (props.segment ? `/dashboard/${props.segment}` : '/dashboard'),
  )?.label ?? t('navigation.dashboard');

  return (
    <header className="commerce-shell-header sticky top-0 z-30 flex h-14 shrink-0 items-center justify-between gap-3 border-b border-border bg-card px-4 lg:px-6">
      <div className="flex min-w-0 items-center gap-2 sm:gap-3">
        <button
          ref={props.mobileNavigationOpenerRef}
          onClick={props.onOpenMobileMenu}
          className="flex h-10 w-10 shrink-0 items-center justify-center rounded-lg text-muted-foreground hover:bg-muted hover:text-foreground lg:hidden"
          aria-label={t('navigation.open')}
          aria-controls="mobile-navigation"
          aria-expanded={props.isMobileMenuOpen}
        >
          <Menu className="h-5 w-5" />
        </button>

        {props.isCollapsed && (
          <button
            type="button"
            onClick={props.onToggleSidebar}
            aria-label={t('navigation.expand')}
            title={t('navigation.expand')}
            className="hidden lg:inline-flex h-8 w-8 shrink-0 items-center justify-center rounded-lg border border-border bg-card text-muted-foreground hover:bg-muted hover:text-foreground transition-colors"
          >
            <ChevronRight className="h-4 w-4 rtl:rotate-180" aria-hidden="true" />
          </button>
        )}

        <HeaderBreadcrumbs isConversationWorkspace={props.isConversationWorkspace} activeRouteLabel={activeRouteLabel} />
      </div>

      <div className="flex items-center gap-1.5 sm:gap-2">
        <button
          type="button"
          onClick={props.onOpenCommand}
          aria-label={t('navigation.searchShortcut')}
          className="inline-flex h-9 items-center gap-2 rounded-lg border border-border bg-muted/50 px-2.5 sm:px-3 text-xs text-muted-foreground hover:border-input hover:bg-muted hover:text-foreground transition-colors"
        >
          <Search className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
          <span className="hidden md:inline max-w-36 truncate">{t('navigation.searchPlaceholder')}</span>
          <kbd dir="ltr" className="hidden sm:inline-flex items-center rounded border border-border bg-card px-1.5 py-0.2 font-mono text-xs text-muted-foreground" style={{ unicodeBidi: 'isolate', direction: 'ltr' }}>
            {'\u2066'}{t('command.shortcut')}{'\u2069'}
          </kbd>
        </button>

        <NotificationBellControl
          notificationsRef={props.notificationsRef}
          notifications={props.notifications}
          unreadCount={props.unreadNotificationCount}
          totalActiveCount={props.totalActiveNotifications}
          isLoading={props.isNotificationsLoading}
          isOpen={props.isNotificationsOpen}
          attentionCount={props.attentionCount}
          requiresAttentionCount={props.requiresAttentionCount}
          hotLeadsCount={props.hotLeadsCount}
          onToggle={props.onToggleNotifications}
          onClose={props.onCloseNotifications}
          onSelectNotification={props.onSelectNotification}
          onMarkRead={props.onMarkNotificationRead}
          onMarkAllRead={props.onMarkAllNotificationsRead}
        />

        <ThemeToggleButton />
        <LanguageSelector />

        <div ref={props.accountMenuRef} className="relative">
          <button
            type="button"
            onClick={props.onToggleAccount}
            aria-label={t('navigation.accountMenu')}
            aria-expanded={props.isAccountOpen}
            className="flex h-9 items-center gap-2 rounded-lg border border-border bg-card px-2 text-start hover:bg-muted transition-colors"
          >
            <div className="flex h-6 w-6 items-center justify-center rounded-md bg-accent text-primary dark:bg-emerald-500/20 dark:text-emerald-300">
              <User className="h-3.5 w-3.5" aria-hidden="true" />
            </div>
            <span className="hidden xl:inline max-w-28 truncate text-xs font-semibold text-foreground">
              {props.sellerName || t('navigation.store')}
            </span>
            <ChevronDown className="hidden sm:inline h-3 w-3 text-muted-foreground" aria-hidden="true" />
          </button>
          {props.isAccountOpen && (
            <AccountPopover
              sellerName={props.sellerName}
              sellerPlan={props.sellerPlan}
              onClose={props.onCloseAccount}
              onLogout={props.onLogout}
            />
          )}
        </div>
      </div>
    </header>
  );
}
