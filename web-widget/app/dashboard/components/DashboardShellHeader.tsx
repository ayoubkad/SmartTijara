'use client';

import React from 'react';
import Link from 'next/link';
import {
  AlertTriangle,
  Bell,
  CheckCircle2,
  ChevronDown,
  ChevronRight,
  Flame,
  LogOut,
  Menu,
  Moon,
  Search,
  Settings,
  Sun,
  User,
} from 'lucide-react';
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
  onToggleAccount: () => void;
  onCloseAccount: () => void;
  onLogout: () => void;
}

function NotificationsPopover(props: {
  attentionCount: number;
  requiresAttentionCount: number;
  hotLeadsCount: number;
  onClose: () => void;
}) {
  const { t, formatNumber } = useI18n();
  return (
    <div className="absolute end-0 top-full mt-2 z-[90] w-72 sm:w-80 rounded-xl border border-border bg-card p-3 text-card-foreground shadow-2xl">
      <div className="flex items-center justify-between border-b border-border pb-2 mb-2">
        <span className="text-xs font-semibold uppercase tracking-wider text-muted-foreground">{t('navigation.notifications')}</span>
        {props.attentionCount > 0 && (
          <span className="rounded-full bg-emerald-500/15 px-2 py-0.5 text-xs font-semibold tabular-nums text-emerald-700 dark:text-emerald-300">
            {formatNumber(props.attentionCount)}
          </span>
        )}
      </div>
      {props.attentionCount === 0 ? (
        <div className="flex items-center gap-2.5 py-4 px-2 text-xs text-muted-foreground">
          <CheckCircle2 className="h-4 w-4 shrink-0 text-emerald-500" aria-hidden="true" />
          <span>{t('navigation.notificationsEmpty')}</span>
        </div>
      ) : (
        <div className="space-y-1.5">
          {props.requiresAttentionCount > 0 && (
            <Link href="/dashboard/customers?status=REQUIRES_ATTENTION" onClick={props.onClose} className="flex items-center justify-between gap-2 rounded-lg p-2.5 text-xs hover:bg-muted transition-colors">
              <span className="flex items-center gap-2 font-medium text-foreground">
                <AlertTriangle className="h-4 w-4 shrink-0 text-rose-500" aria-hidden="true" />
                {t('metrics.intervention')}
              </span>
              <span className="font-bold tabular-nums text-rose-600 dark:text-rose-400">{formatNumber(props.requiresAttentionCount)}</span>
            </Link>
          )}
          {props.hotLeadsCount > 0 && (
            <Link href="/dashboard/customers?status=HOT_LEAD" onClick={props.onClose} className="flex items-center justify-between gap-2 rounded-lg p-2.5 text-xs hover:bg-muted transition-colors">
              <span className="flex items-center gap-2 font-medium text-foreground">
                <Flame className="h-4 w-4 shrink-0 text-amber-500" aria-hidden="true" />
                {t('metrics.hotLeads')}
              </span>
              <span className="font-bold tabular-nums text-amber-600 dark:text-amber-400">{formatNumber(props.hotLeadsCount)}</span>
            </Link>
          )}
        </div>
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

        <div ref={props.notificationsRef} className="relative">
          <button
            type="button"
            onClick={props.onToggleNotifications}
            aria-label={t('navigation.notifications')}
            aria-expanded={props.isNotificationsOpen}
            className="relative flex h-9 w-9 items-center justify-center rounded-lg border border-border bg-card text-muted-foreground hover:bg-muted hover:text-foreground transition-colors"
          >
            <Bell className="h-4 w-4" aria-hidden="true" />
            {props.attentionCount > 0 && (
              <span aria-hidden="true" className="absolute end-1.5 top-1.5 h-2 w-2 rounded-full bg-emerald-500 ring-2 ring-card" />
            )}
          </button>
          {props.isNotificationsOpen && (
            <NotificationsPopover
              attentionCount={props.attentionCount}
              requiresAttentionCount={props.requiresAttentionCount}
              hotLeadsCount={props.hotLeadsCount}
              onClose={props.onCloseNotifications}
            />
          )}
        </div>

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
