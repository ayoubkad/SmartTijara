'use client';

import React from 'react';
import Link from 'next/link';
import { ChevronLeft, LogOut, Store, User } from 'lucide-react';
import { useI18n } from '@/lib/i18n';
import type { DashboardNavItem } from '../hooks/useDashboardShell';

interface SidebarItemProps extends DashboardNavItem {
  isActive: boolean;
  isCollapsed: boolean;
  onNavigate?: () => void;
}

export function hasActiveBadgeCount(badgeCount: number | undefined): badgeCount is number {
  return typeof badgeCount === 'number' && Number.isFinite(badgeCount) && badgeCount > 0;
}

export function SidebarBadge({ isCollapsed, badgeCount }: { isCollapsed: boolean; badgeCount: number | undefined }) {
  if (!hasActiveBadgeCount(badgeCount)) return null;
  if (isCollapsed) {
    return (
      <span
        data-testid="sidebar-customer-dot"
        aria-hidden="true"
        className="pointer-events-none absolute end-2 top-2 z-10 h-2 w-2 rounded-full bg-emerald-400 ring-2 ring-sidebar"
      />
    );
  }
  return (
    <span
      data-testid="sidebar-customer-badge"
      className="ms-auto inline-flex min-w-5 items-center justify-center rounded-full bg-emerald-400/20 px-1.5 py-0.5 text-xs font-semibold tabular-nums text-emerald-300"
    >
      {badgeCount > 99 ? '99+' : badgeCount}
    </span>
  );
}

export function SidebarItem({ icon: Icon, label, href, isActive, isCollapsed, badgeCount, onNavigate }: SidebarItemProps) {
  const iconColor = isActive ? 'text-emerald-400' : 'text-sidebar-foreground/65 group-hover:text-sidebar-accent-foreground';
  return (
    <Link
      href={href}
      onClick={onNavigate}
      className={`sidebar-item group ${isActive ? 'sidebar-item--active' : ''} ${isCollapsed ? 'justify-center px-0' : ''}`}
      aria-current={isActive ? 'page' : undefined}
      aria-label={isCollapsed ? label : undefined}
      title={isCollapsed ? label : undefined}
    >
      <Icon aria-hidden="true" strokeWidth={1.5} className={`h-4.5 w-4.5 shrink-0 transition-colors ${iconColor}`} />
      {!isCollapsed && <span className="truncate flex-1">{label}</span>}
      <SidebarBadge isCollapsed={isCollapsed} badgeCount={badgeCount} />
      {isCollapsed && <span role="tooltip" className="sidebar-item__tooltip">{label}</span>}
    </Link>
  );
}

function resolvePlanLabel(plan: 'FREE' | 'STARTER' | 'PRO', t: (key: string) => string): string {
  if (plan === 'PRO') return t('navigation.pro');
  if (plan === 'STARTER') return t('navigation.starter');
  return t('navigation.free');
}

function SidebarBrandHeader({ isCollapsed, onToggleCollapse }: { isCollapsed: boolean; onToggleCollapse: () => void }) {
  const { t } = useI18n();
  const headerPad = isCollapsed ? 'justify-center px-2' : 'px-4 justify-between';
  const brandCursor = isCollapsed ? 'cursor-pointer hover:opacity-85' : 'cursor-default';
  return (
    <div className={`flex h-14 items-center border-b border-sidebar-border/60 ${headerPad}`}>
      <button
        type="button"
        onClick={isCollapsed ? onToggleCollapse : undefined}
        className={`flex items-center gap-2.5 text-start min-w-0 transition-opacity ${brandCursor}`}
        aria-label={isCollapsed ? t('navigation.expand') : undefined}
        title={isCollapsed ? t('navigation.expand') : undefined}
        tabIndex={isCollapsed ? 0 : -1}
      >
        <div className="flex h-9 w-9 shrink-0 items-center justify-center rounded-xl border border-emerald-400/20 bg-gradient-to-br from-emerald-500/25 to-emerald-950/60 shadow-xs">
          <Store className="h-5 w-5 text-emerald-400" strokeWidth={1.75} />
        </div>
        {!isCollapsed && <span className="truncate text-base font-semibold tracking-tight text-sidebar-foreground">SmartTijara</span>}
      </button>
      {!isCollapsed && (
        <button type="button" onClick={onToggleCollapse} className="commerce-sidebar-header-toggle" aria-label={t('navigation.collapse')} title={t('navigation.collapse')}>
          <ChevronLeft className="h-4 w-4 rtl:rotate-180" aria-hidden="true" />
        </button>
      )}
    </div>
  );
}

function SidebarNavSection(props: {
  heading: string;
  items: DashboardNavItem[];
  isCollapsed: boolean;
  isRouteActive: (href: string) => boolean;
  bordered?: boolean;
}) {
  return (
    <div className={props.bordered ? 'space-y-1 border-t border-sidebar-border/40 pt-4' : 'space-y-1'}>
      {!props.isCollapsed && (
        <p className="sidebar-section-heading px-3 pb-1 text-xs font-medium uppercase tracking-wider">{props.heading}</p>
      )}
      {props.items.map((item) => (
        <SidebarItem key={item.href} {...item} isActive={props.isRouteActive(item.href)} isCollapsed={props.isCollapsed} />
      ))}
    </div>
  );
}

function SidebarFooterAccount(props: {
  isCollapsed: boolean;
  sellerName: string | null;
  sellerPlan: 'FREE' | 'STARTER' | 'PRO';
  onLogout: () => void;
}) {
  const { t } = useI18n();
  const { isCollapsed, sellerName, sellerPlan } = props;
  const accountLabel = sellerName || t('navigation.storeSettings');

  return (
    <div className={`space-y-2 border-t border-sidebar-border/60 ${isCollapsed ? 'p-2' : 'p-3'}`}>
      <button
        onClick={props.onLogout}
        aria-label={t('navigation.logout')}
        title={isCollapsed ? t('navigation.logout') : undefined}
        className={`sidebar-item min-h-10 w-full hover:bg-destructive/15 hover:text-rose-200 ${isCollapsed ? 'justify-center px-0' : ''}`}
      >
        <LogOut className="h-4.5 w-4.5 shrink-0" strokeWidth={1.5} />
        {!isCollapsed && <span>{t('navigation.logout')}</span>}
        {isCollapsed && <span role="tooltip" className="sidebar-item__tooltip">{t('navigation.logout')}</span>}
      </button>

      <Link
        href="/dashboard/settings"
        aria-label={isCollapsed ? accountLabel : undefined}
        title={isCollapsed ? accountLabel : undefined}
        className={`flex items-center gap-2.5 rounded-xl border border-sidebar-border/80 bg-sidebar-accent/50 p-2 transition-colors hover:bg-sidebar-accent ${isCollapsed ? 'justify-center' : ''}`}
      >
        <div className="flex h-8 w-8 shrink-0 items-center justify-center rounded-lg bg-emerald-400/15 text-emerald-300">
          <User className="h-4 w-4" strokeWidth={1.5} />
        </div>
        {!isCollapsed && (
          <div className="flex-1 min-w-0">
            {sellerName ? (
              <p className="truncate text-xs font-semibold text-sidebar-foreground">{sellerName}</p>
            ) : (
              <p className="truncate text-xs font-semibold opacity-0" aria-hidden="true">SmartTijara</p>
            )}
            <p className="truncate text-xs text-sidebar-foreground/65">{resolvePlanLabel(sellerPlan, t)}</p>
          </div>
        )}
      </Link>
    </div>
  );
}

interface DashboardSidebarProps {
  isCollapsed: boolean;
  sellerName: string | null;
  sellerPlan: 'FREE' | 'STARTER' | 'PRO';
  workspaceGroup: DashboardNavItem[];
  systemGroup: DashboardNavItem[];
  isRouteActive: (href: string) => boolean;
  onToggleCollapse: () => void;
  onLogout: () => void;
}

export function DashboardSidebar(props: DashboardSidebarProps) {
  const { t } = useI18n();
  return (
    <aside className="commerce-sidebar relative z-40 hidden shrink-0 flex-col border-e border-sidebar-border bg-sidebar text-sidebar-foreground lg:flex">
      <SidebarBrandHeader isCollapsed={props.isCollapsed} onToggleCollapse={props.onToggleCollapse} />
      <nav className={`min-h-0 flex-1 overflow-y-auto overflow-x-visible py-4 space-y-5 ${props.isCollapsed ? 'px-2' : 'px-3'}`} aria-label={t('navigation.main')}>
        <SidebarNavSection heading={t('navigation.groupWorkspace')} items={props.workspaceGroup} isCollapsed={props.isCollapsed} isRouteActive={props.isRouteActive} />
        <SidebarNavSection heading={t('navigation.groupSystem')} items={props.systemGroup} isCollapsed={props.isCollapsed} isRouteActive={props.isRouteActive} bordered />
      </nav>
      <SidebarFooterAccount isCollapsed={props.isCollapsed} sellerName={props.sellerName} sellerPlan={props.sellerPlan} onLogout={props.onLogout} />
    </aside>
  );
}

export function MobileBottomNav(props: {
  items: DashboardNavItem[];
  isRouteActive: (href: string) => boolean;
}) {
  const { t } = useI18n();
  return (
    <nav
      aria-label={t('navigation.mobile')}
      className="commerce-mobile-bottom-nav flex h-14 shrink-0 items-center justify-around border-t border-border bg-card px-1 pb-[env(safe-area-inset-bottom)] lg:hidden"
    >
      {props.items.map((item) => {
        const Icon = item.icon;
        const active = props.isRouteActive(item.href);
        return (
          <Link
            key={item.href}
            href={item.href}
            aria-current={active ? 'page' : undefined}
            className={`flex min-w-0 flex-1 flex-col items-center justify-center gap-0.5 py-1 text-[11px] sm:text-xs font-medium transition-colors ${
              active ? 'text-primary font-semibold' : 'text-muted-foreground hover:text-foreground'
            }`}
          >
            <div className="relative">
              <Icon className="h-4 w-4 sm:h-4.5 sm:w-4.5 shrink-0" strokeWidth={1.5} aria-hidden="true" />
              {hasActiveBadgeCount(item.badgeCount) && (
                <span
                  data-testid="mobile-bottom-nav-dot"
                  aria-hidden="true"
                  className="pointer-events-none absolute -end-1 -top-1 z-10 h-2 w-2 rounded-full bg-emerald-400 ring-2 ring-card"
                />
              )}
            </div>
            <span className="max-w-full truncate px-0.5">{item.label}</span>
          </Link>
        );
      })}
    </nav>
  );
}
