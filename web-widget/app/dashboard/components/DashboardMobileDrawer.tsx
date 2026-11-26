'use client';

import React from 'react';
import Link from 'next/link';
import { LogOut, Store, User, X } from 'lucide-react';
import { useI18n } from '@/lib/i18n';
import type { DashboardNavItem } from '../hooks/useDashboardShell';
import { SidebarItem } from './DashboardSidebar';

interface DashboardMobileDrawerProps {
  isOpen: boolean;
  mobileNavigationRef: React.MutableRefObject<HTMLElement | null>;
  sellerName: string | null;
  sellerPlan: 'FREE' | 'STARTER' | 'PRO';
  workspaceGroup: DashboardNavItem[];
  systemGroup: DashboardNavItem[];
  isRouteActive: (href: string) => boolean;
  onClose: () => void;
  onLogout: () => void;
}

function resolvePlanLabel(plan: 'FREE' | 'STARTER' | 'PRO', t: (key: string) => string): string {
  if (plan === 'PRO') return t('navigation.pro');
  if (plan === 'STARTER') return t('navigation.starter');
  return t('navigation.free');
}

export function DashboardMobileDrawer(props: DashboardMobileDrawerProps) {
  const { t } = useI18n();
  const { isOpen, sellerName, sellerPlan } = props;

  return (
    <>
      <button
        type="button"
        className="commerce-nav-backdrop fixed inset-0 z-[60] bg-slate-950/50 lg:hidden"
        data-open={isOpen}
        onClick={props.onClose}
        aria-label={t('navigation.close')}
        aria-hidden={!isOpen}
        tabIndex={-1}
        ref={(node) => { if (node) node.inert = !isOpen; }}
      />

      <aside
        id="mobile-navigation"
        role="dialog"
        aria-modal={isOpen ? true : undefined}
        aria-labelledby="mobile-navigation-title"
        aria-hidden={!isOpen}
        data-open={isOpen}
        ref={(node) => {
          props.mobileNavigationRef.current = node;
          if (node) node.inert = !isOpen;
        }}
        className="commerce-nav-drawer fixed inset-y-0 start-0 z-[70] flex w-72 max-w-[calc(100vw-1rem)] flex-col border-e border-sidebar-border bg-sidebar text-sidebar-foreground shadow-2xl lg:hidden"
      >
        <div className="flex shrink-0 items-center justify-between border-b border-sidebar-border/60 p-5">
          <div className="flex items-center gap-2.5">
            <div className="flex h-9 w-9 items-center justify-center rounded-xl border border-emerald-400/20 bg-emerald-500/20">
              <Store className="h-5 w-5 text-emerald-400" strokeWidth={1.75} />
            </div>
            <span id="mobile-navigation-title" className="text-lg font-semibold text-sidebar-foreground">SmartTijara</span>
          </div>
          <button
            type="button"
            onClick={props.onClose}
            className="flex h-10 w-10 shrink-0 items-center justify-center rounded-lg text-sidebar-foreground/70 hover:text-sidebar-foreground"
            aria-label={t('navigation.close')}
          >
            <X className="h-5 w-5" />
          </button>
        </div>

        <nav className="min-h-0 flex-1 overflow-y-auto px-3 py-4 space-y-5" aria-label={t('navigation.mobile')}>
          <div className="space-y-1">
            <p className="sidebar-section-heading px-3 pb-1 text-xs font-medium uppercase tracking-wider">{t('navigation.groupWorkspace')}</p>
            {props.workspaceGroup.map((item) => (
              <SidebarItem key={item.href} {...item} isActive={props.isRouteActive(item.href)} isCollapsed={false} onNavigate={props.onClose} />
            ))}
          </div>
          <div className="space-y-1 border-t border-sidebar-border/40 pt-4">
            <p className="sidebar-section-heading px-3 pb-1 text-xs font-medium uppercase tracking-wider">{t('navigation.groupSystem')}</p>
            {props.systemGroup.map((item) => (
              <SidebarItem key={item.href} {...item} isActive={props.isRouteActive(item.href)} isCollapsed={false} onNavigate={props.onClose} />
            ))}
          </div>
        </nav>

        <div className="w-full shrink-0 border-t border-sidebar-border/60 p-4 space-y-2">
          <button
            onClick={props.onLogout}
            aria-label={t('navigation.logout')}
            className="sidebar-item min-h-11 w-full hover:bg-destructive/15 hover:text-rose-200"
          >
            <LogOut className="h-4.5 w-4.5 shrink-0" />
            <span>{t('navigation.logout')}</span>
          </button>
          <Link
            href="/dashboard/settings"
            onClick={props.onClose}
            aria-label={t('navigation.storeSettings')}
            className="flex items-center gap-3 rounded-xl border border-sidebar-border bg-sidebar-accent/60 p-3"
          >
            <div className="flex h-9 w-9 shrink-0 items-center justify-center rounded-lg bg-emerald-400/15 text-emerald-300">
              <User className="h-4.5 w-4.5" />
            </div>
            <div className="flex-1 min-w-0">
              {sellerName ? (
                <p className="truncate text-sm font-semibold text-sidebar-foreground">{sellerName}</p>
              ) : (
                <p className="truncate text-sm font-semibold opacity-0" aria-hidden="true">SmartTijara</p>
              )}
              <p className="text-xs text-sidebar-foreground/70">{resolvePlanLabel(sellerPlan, t)}</p>
            </div>
          </Link>
        </div>
      </aside>
    </>
  );
}
