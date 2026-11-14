'use client';

import LanguageSelector from '@/components/LanguageSelector';
import { CommandPalette } from '@/components/CommandPalette';
import { useI18n } from '@/lib/i18n';
import { useTheme } from '@/lib/theme';
import React, { useState, useEffect, useCallback, useRef } from 'react';
import { useRouter, useSelectedLayoutSegment } from 'next/navigation';
import Link from 'next/link';
import { authStorage, type ProfileResponse } from '@/lib/api';
import {
  fetchSellerProfile,
  getCachedSellerProfile,
  PROFILE_REFRESH_EVENT,
  type ProfileRefreshDetail,
} from '@/lib/sellerProfile';
import { useAuthSession } from '@/hooks/useAuthSession';
import { useWhatsAppEventStream } from '@/hooks/useWhatsAppEventStream';
import { useDashboardOverview, useDashboardRealtime } from '@/hooks/useDashboardOverview';
import { WhatsAppDegradedMode } from '@/components/WhatsAppDegradedMode';
import { useDialogFocus } from '@/hooks/useDialogFocus';
import { toastError } from '@/lib/appToast';
import {
  Bell,
  Bot,
  CheckCircle2,
  ChevronDown,
  ChevronLeft,
  ChevronRight,
  Flame,
  LayoutDashboard,
  LogOut,
  Menu,
  MessageSquare,
  Moon,
  Package,
  Search,
  Settings,
  ShoppingBag,
  Store,
  Sun,
  User,
  X,
  AlertTriangle,
} from 'lucide-react';

interface SidebarItemProps {
  icon: React.ElementType;
  label: string;
  href: string;
  isActive: boolean;
  isCollapsed: boolean;
  badgeCount?: number;
  onNavigate?: () => void;
}

const SidebarItem = ({ icon: Icon, label, href, isActive, isCollapsed, badgeCount, onNavigate }: SidebarItemProps) => (
  <Link
    href={href}
    onClick={onNavigate}
    className={`sidebar-item group ${isActive ? 'sidebar-item--active' : ''} ${isCollapsed ? 'justify-center px-0' : ''}`}
    aria-current={isActive ? 'page' : undefined}
    aria-label={isCollapsed ? label : undefined}
    title={isCollapsed ? label : undefined}
  >
    <Icon
      aria-hidden="true"
      strokeWidth={1.5}
      className={`h-4.5 w-4.5 shrink-0 transition-colors ${
        isActive ? 'text-emerald-400' : 'text-sidebar-foreground/65 group-hover:text-sidebar-accent-foreground'
      }`}
    />
    {!isCollapsed && <span className="truncate flex-1">{label}</span>}
    {!isCollapsed && typeof badgeCount === 'number' && badgeCount > 0 && (
      <span className="ms-auto inline-flex min-w-5 items-center justify-center rounded-full bg-emerald-400/20 px-1.5 py-0.5 text-xs font-semibold tabular-nums text-emerald-300">
        {badgeCount > 99 ? '99+' : badgeCount}
      </span>
    )}
    {isCollapsed && typeof badgeCount === 'number' && badgeCount > 0 && (
      <span aria-hidden="true" className="absolute end-2 top-2 h-2 w-2 rounded-full bg-emerald-400 ring-2 ring-sidebar" />
    )}
    {isCollapsed && (
      <span role="tooltip" className="sidebar-item__tooltip">
        {label}
      </span>
    )}
  </Link>
);

const SIDEBAR_COLLAPSED_KEY = 'smarttijara_sidebar_collapsed';

export default function DashboardLayout({ children }: { children: React.ReactNode }) {
  const { t, locale, formatNumber } = useI18n();
  const { resolvedTheme, toggleTheme } = useTheme();
  const router = useRouter();
  const segment = useSelectedLayoutSegment();
  const isConversationWorkspace = segment === 'customers';
  const [isCollapsed, setIsCollapsed] = useState<boolean>(() => {
    if (typeof window === 'undefined') return false;
    try {
      return localStorage.getItem(SIDEBAR_COLLAPSED_KEY) === 'true';
    } catch {
      return false;
    }
  });
  const [isMobileMenuOpen, setIsMobileMenuOpen] = useState(false);
  const [isCommandOpen, setIsCommandOpen] = useState(false);
  const [isNotificationsOpen, setIsNotificationsOpen] = useState(false);
  const [isAccountOpen, setIsAccountOpen] = useState(false);
  const [sellerName, setSellerName] = useState<string | null>(() => getCachedSellerProfile()?.name ?? null);
  const [sellerPlan, setSellerPlan] = useState<'FREE' | 'STARTER' | 'PRO'>(() => getCachedSellerProfile()?.plan ?? 'FREE');
  const [mounted, setMounted] = useState(false);
  const [onboardingChecked, setOnboardingChecked] = useState(false);
  const previousSegmentRef = useRef<string | null | undefined>(segment);
  const mobileNavigationRef = useRef<HTMLElement | null>(null);
  const mobileNavigationOpenerRef = useRef<HTMLButtonElement | null>(null);
  const previousMobileMenuOpenRef = useRef(false);
  const notificationsRef = useRef<HTMLDivElement | null>(null);
  const accountMenuRef = useRef<HTMLDivElement | null>(null);
  const session = useAuthSession();
  useWhatsAppEventStream();
  useDashboardRealtime(session.sellerId, session.generation);
  const { dashboardOverview } = useDashboardOverview();

  const attentionCount = (dashboardOverview?.metrics?.requires_attention_count ?? 0) + (dashboardOverview?.metrics?.hot_leads_count ?? 0);

  useDialogFocus('mobile-navigation-title', isMobileMenuOpen);

  useEffect(() => {
    const onGlobalKeyDown = (event: KeyboardEvent) => {
      if ((event.metaKey || event.ctrlKey) && event.key.toLowerCase() === 'k') {
        event.preventDefault();
        setIsCommandOpen((prev) => !prev);
      }
    };
    window.addEventListener('keydown', onGlobalKeyDown);
    return () => window.removeEventListener('keydown', onGlobalKeyDown);
  }, []);

  useEffect(() => {
    if (!isNotificationsOpen && !isAccountOpen) return;
    const onPointerDown = (event: MouseEvent) => {
      const target = event.target as Node;
      if (isNotificationsOpen && notificationsRef.current && !notificationsRef.current.contains(target)) {
        setIsNotificationsOpen(false);
      }
      if (isAccountOpen && accountMenuRef.current && !accountMenuRef.current.contains(target)) {
        setIsAccountOpen(false);
      }
    };
    const onEscape = (event: KeyboardEvent) => {
      if (event.key === 'Escape') {
        setIsNotificationsOpen(false);
        setIsAccountOpen(false);
      }
    };
    document.addEventListener('mousedown', onPointerDown);
    document.addEventListener('keydown', onEscape);
    return () => {
      document.removeEventListener('mousedown', onPointerDown);
      document.removeEventListener('keydown', onEscape);
    };
  }, [isNotificationsOpen, isAccountOpen]);

  useEffect(() => {
    if (!isMobileMenuOpen) return;
    const opener = mobileNavigationOpenerRef.current;
    let focusFrame = 0;
    const focusVisibleDrawer = () => {
      const drawer = mobileNavigationRef.current;
      const closeButton = drawer?.querySelector<HTMLButtonElement>('button');
      if (!drawer || !closeButton || drawer.contains(document.activeElement)) return;
      if (window.getComputedStyle(closeButton).visibility === 'hidden') {
        focusFrame = window.requestAnimationFrame(focusVisibleDrawer);
        return;
      }
      closeButton.focus();
    };
    focusFrame = window.requestAnimationFrame(focusVisibleDrawer);
    const closeOnEscape = (event: KeyboardEvent) => {
      if (event.key !== 'Escape') return;
      event.preventDefault();
      setIsMobileMenuOpen(false);
    };
    document.addEventListener('keydown', closeOnEscape);
    return () => {
      window.cancelAnimationFrame(focusFrame);
      document.removeEventListener('keydown', closeOnEscape);
      if (opener?.isConnected && opener.getClientRects().length > 0) opener.focus();
    };
  }, [isMobileMenuOpen]);

  useEffect(() => {
    const desktop = window.matchMedia('(min-width: 1024px)');
    const closeOnDesktop = () => {
      if (desktop.matches) setIsMobileMenuOpen(false);
    };
    desktop.addEventListener('change', closeOnDesktop);
    return () => desktop.removeEventListener('change', closeOnDesktop);
  }, []);

  useEffect(() => {
    if (previousMobileMenuOpenRef.current === isMobileMenuOpen) return;
    previousMobileMenuOpenRef.current = isMobileMenuOpen;
    const drawer = mobileNavigationRef.current;
    if (!drawer || window.matchMedia('(prefers-reduced-motion: reduce)').matches) return;
    drawer.style.willChange = 'transform';
    const timeout = window.setTimeout(() => { drawer.style.willChange = ''; }, 320);
    return () => {
      window.clearTimeout(timeout);
      drawer.style.willChange = '';
    };
  }, [isMobileMenuOpen]);

  const applyProfile = useCallback((profile: ProfileResponse) => {
    if (profile.phoneCompletionRequired) {
      router.replace('/auth/phone');
      return;
    }
    if (profile.name) setSellerName(profile.name);
    if (profile.plan) setSellerPlan(profile.plan);
    setOnboardingChecked(true);
  }, [router]);

  useEffect(() => {
    if (!mounted) return;
    let active = true;
    if (!session.sellerId) {
      setOnboardingChecked(false);
      router.replace('/auth/login');
      return;
    }
    const cached = getCachedSellerProfile();
    if (cached && !cached.phoneCompletionRequired) {
      applyProfile(cached);
    } else if (!cached) {
      // Keep the persistent dashboard shell mounted immediately if authenticated;
      // background verification redirects only if phone completion or login is required.
      setOnboardingChecked(true);
    }
    void fetchSellerProfile(false).then((profile) => {
      if (!active || !authStorage.isCurrentSession(session)) return;
      if (profile) applyProfile(profile);
      else router.replace('/auth/login');
    }).catch(() => {
      if (active && authStorage.isCurrentSession(session)) setOnboardingChecked(true);
    });
    return () => { active = false; };
    // Depend on primitive session identity fields so metadata refreshes never unmount the shell.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [mounted, session.token, session.sellerId, session.generation, applyProfile, router]);

  useEffect(() => {
    setMounted(true);
  }, []);

  useEffect(() => {
    if (previousSegmentRef.current !== segment) {
      previousSegmentRef.current = segment;
      document.getElementById('dashboard-main')?.scrollTo(0, 0);
    }
    setIsNotificationsOpen(false);
    setIsAccountOpen(false);
  }, [segment]);

  useEffect(() => {
    if (!mounted) return;
    const onProfileRefresh = (event: Event) => {
      const detail = (event as CustomEvent<ProfileRefreshDetail>).detail;
      if (!detail?.profile || detail.generation !== authStorage.getGeneration()
        || detail.sellerId !== authStorage.getSellerId()) return;
      applyProfile(detail.profile);
    };

    window.addEventListener(PROFILE_REFRESH_EVENT, onProfileRefresh);
    return () => window.removeEventListener(PROFILE_REFRESH_EVENT, onProfileRefresh);
  }, [mounted, applyProfile]);

  useEffect(() => {
    const updateName = () => {
      const name = localStorage.getItem('seller_name');
      setSellerName(name);
    };

    updateName();

    window.addEventListener('storage', updateName);
    window.addEventListener('profileUpdate', updateName);

    return () => {
      window.removeEventListener('storage', updateName);
      window.removeEventListener('profileUpdate', updateName);
    };
  }, []);

  useEffect(() => {
    const readCollapsed = () => {
      try {
        const saved = localStorage.getItem(SIDEBAR_COLLAPSED_KEY);
        if (saved !== null) {
          setIsCollapsed(saved === 'true');
        }
      } catch {}
    };

    readCollapsed();

    const onStorage = (e: StorageEvent) => {
      if (e.key === SIDEBAR_COLLAPSED_KEY && e.newValue !== null) {
        setIsCollapsed(e.newValue === 'true');
      }
    };

    window.addEventListener('storage', onStorage);
    return () => window.removeEventListener('storage', onStorage);
  }, []);

  const toggleSidebar = useCallback(() => {
    setIsCollapsed((prev) => {
      const next = !prev;
      try {
        localStorage.setItem(SIDEBAR_COLLAPSED_KEY, String(next));
      } catch {}
      return next;
    });
  }, []);

  const handleLogout = useCallback(() => {
    import('@/lib/api')
      .then(async ({ default: api, authStorage }) => {
        await api.post('/api/auth/logout');
        authStorage.clearSession();
        router.replace('/auth/login');
      })
      .catch(() => {
        toastError('navigation.logoutError');
      });
  }, [router]);

  const workspaceGroup = [
    { icon: LayoutDashboard, label: t('navigation.dashboard'), href: '/dashboard' },
    { icon: MessageSquare, label: t('navigation.customers'), href: '/dashboard/customers', badgeCount: attentionCount > 0 ? attentionCount : undefined },
    { icon: ShoppingBag, label: t('navigation.orders'), href: '/dashboard/orders' },
    { icon: Package, label: t('navigation.products'), href: '/dashboard/products' },
  ];

  const systemGroup = [
    { icon: Bot, label: t('navigation.agent'), href: '/dashboard/personalization' },
    { icon: Settings, label: t('navigation.settings'), href: '/dashboard/settings' },
  ];

  const allNavItems = [...workspaceGroup, ...systemGroup];

  const isRouteActive = (href: string) => {
    const itemSegment = href === '/dashboard' ? null : href.replace('/dashboard/', '');
    return mounted && (itemSegment === null ? segment === null : segment === itemSegment);
  };

  if (!onboardingChecked) {
    return (
      <div lang={locale} dir={locale === 'ar' ? 'rtl' : 'ltr'} className="flex min-h-screen items-center justify-center bg-background text-muted-foreground">
        <p className="text-sm font-medium">{t('navigation.loading')}</p>
      </div>
    );
  }

  return (
    <div
      lang={locale}
      dir={locale === 'ar' ? 'rtl' : 'ltr'}
      data-sidebar={isCollapsed ? 'collapsed' : 'expanded'}
      className="commerce-app flex h-dvh min-h-0 overflow-hidden bg-background text-foreground"
    >
      <a href="#dashboard-main" className="skip-link">{t('navigation.skip')}</a>

      {/* Sidebar - Desktop */}
      <aside
        className="commerce-sidebar relative z-40 hidden shrink-0 flex-col border-e border-sidebar-border bg-sidebar text-sidebar-foreground lg:flex"
      >
        <div className={`flex h-14 items-center border-b border-sidebar-border/60 ${isCollapsed ? 'justify-center px-2' : 'px-4 justify-between'}`}>
          <button
            type="button"
            onClick={isCollapsed ? toggleSidebar : undefined}
            className={`flex items-center gap-2.5 text-start min-w-0 transition-opacity ${isCollapsed ? 'cursor-pointer hover:opacity-85' : 'cursor-default'}`}
            aria-label={isCollapsed ? t('navigation.expand') : undefined}
            title={isCollapsed ? t('navigation.expand') : undefined}
            tabIndex={isCollapsed ? 0 : -1}
          >
            <div className="flex h-9 w-9 shrink-0 items-center justify-center rounded-xl border border-emerald-400/20 bg-gradient-to-br from-emerald-500/25 to-emerald-950/60 shadow-xs">
              <Store className="h-5 w-5 text-emerald-400" strokeWidth={1.75} />
            </div>
            {!isCollapsed && (
              <span className="truncate text-base font-semibold tracking-tight text-sidebar-foreground">SmartTijara</span>
            )}
          </button>
          {!isCollapsed && (
            <button
              type="button"
              onClick={toggleSidebar}
              className="commerce-sidebar-header-toggle"
              aria-label={t('navigation.collapse')}
              title={t('navigation.collapse')}
            >
              <ChevronLeft className="h-4 w-4 rtl:rotate-180" aria-hidden="true" />
            </button>
          )}
        </div>

        <nav className={`min-h-0 flex-1 overflow-y-auto overflow-x-visible py-4 space-y-5 ${isCollapsed ? 'px-2' : 'px-3'}`} aria-label={t('navigation.main')}>
          <div className="space-y-1">
            {!isCollapsed && (
              <p className="sidebar-section-heading px-3 pb-1 text-xs font-medium uppercase tracking-wider">
                {t('navigation.groupWorkspace')}
              </p>
            )}
            {workspaceGroup.map((item) => (
              <SidebarItem
                key={item.href}
                icon={item.icon}
                label={item.label}
                href={item.href}
                isActive={isRouteActive(item.href)}
                isCollapsed={isCollapsed}
                badgeCount={item.badgeCount}
              />
            ))}
          </div>

          <div className="space-y-1 border-t border-sidebar-border/40 pt-4">
            {!isCollapsed && (
              <p className="sidebar-section-heading px-3 pb-1 text-xs font-medium uppercase tracking-wider">
                {t('navigation.groupSystem')}
              </p>
            )}
            {systemGroup.map((item) => (
              <SidebarItem
                key={item.href}
                icon={item.icon}
                label={item.label}
                href={item.href}
                isActive={isRouteActive(item.href)}
                isCollapsed={isCollapsed}
              />
            ))}
          </div>
        </nav>

        <div className={`space-y-2 border-t border-sidebar-border/60 ${isCollapsed ? 'p-2' : 'p-3'}`}>
          <button
            onClick={handleLogout}
            aria-label={t('navigation.logout')}
            title={isCollapsed ? t('navigation.logout') : undefined}
            className={`sidebar-item min-h-10 w-full hover:bg-destructive/15 hover:text-rose-200 ${isCollapsed ? 'justify-center px-0' : ''}`}
          >
            <LogOut className="h-4.5 w-4.5 shrink-0" strokeWidth={1.5} />
            {!isCollapsed && <span>{t('navigation.logout')}</span>}
            {isCollapsed && (
              <span role="tooltip" className="sidebar-item__tooltip">
                {t('navigation.logout')}
              </span>
            )}
          </button>

          <Link
            href="/dashboard/settings"
            aria-label={isCollapsed ? (sellerName || t('navigation.storeSettings')) : undefined}
            title={isCollapsed ? (sellerName || t('navigation.storeSettings')) : undefined}
            className={`flex items-center gap-2.5 rounded-xl border border-sidebar-border/80 bg-sidebar-accent/50 p-2 transition-colors hover:bg-sidebar-accent ${isCollapsed ? 'justify-center' : ''}`}
          >
            <div className="flex h-8 w-8 shrink-0 items-center justify-center rounded-lg bg-emerald-400/15 text-emerald-300">
              <User className="h-4 w-4" strokeWidth={1.5} />
            </div>
            {!isCollapsed && (
              <div className="flex-1 min-w-0">
                {sellerName ? (
                  <p className="truncate text-xs font-semibold text-sidebar-foreground">{sellerName || t('navigation.admin')}</p>
                ) : (
                  <p className="truncate text-xs font-semibold opacity-0" aria-hidden="true">SmartTijara</p>
                )}
                <p className="truncate text-xs text-sidebar-foreground/65">
                  {sellerPlan === 'PRO' ? t('navigation.pro') : sellerPlan === 'STARTER' ? t('navigation.starter') : t('navigation.free')}
                </p>
              </div>
            )}
          </Link>
        </div>
      </aside>

      {/* Mobile Drawer Backdrop */}
      <button
        type="button"
        className="commerce-nav-backdrop fixed inset-0 z-[60] bg-slate-950/50 lg:hidden"
        data-open={isMobileMenuOpen}
        onClick={() => setIsMobileMenuOpen(false)}
        aria-label={t('navigation.close')}
        aria-hidden={!isMobileMenuOpen}
        tabIndex={-1}
        ref={(node) => { if (node) node.inert = !isMobileMenuOpen; }}
      />

      {/* Mobile Drawer */}
      <aside
        id="mobile-navigation"
        role="dialog"
        aria-modal={isMobileMenuOpen ? true : undefined}
        aria-labelledby="mobile-navigation-title"
        aria-hidden={!isMobileMenuOpen}
        data-open={isMobileMenuOpen}
        ref={(node) => {
          mobileNavigationRef.current = node;
          if (node) node.inert = !isMobileMenuOpen;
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
            onClick={() => setIsMobileMenuOpen(false)}
            className="flex h-10 w-10 shrink-0 items-center justify-center rounded-lg text-sidebar-foreground/70 hover:text-sidebar-foreground"
            aria-label={t('navigation.close')}
          >
            <X className="h-5 w-5" />
          </button>
        </div>

        <nav className="min-h-0 flex-1 overflow-y-auto px-3 py-4 space-y-5" aria-label={t('navigation.mobile')}>
          <div className="space-y-1">
            <p className="sidebar-section-heading px-3 pb-1 text-xs font-medium uppercase tracking-wider">
              {t('navigation.groupWorkspace')}
            </p>
            {workspaceGroup.map((item) => (
              <SidebarItem
                key={item.href}
                icon={item.icon}
                label={item.label}
                href={item.href}
                isActive={isRouteActive(item.href)}
                isCollapsed={false}
                badgeCount={item.badgeCount}
                onNavigate={() => setIsMobileMenuOpen(false)}
              />
            ))}
          </div>
          <div className="space-y-1 border-t border-sidebar-border/40 pt-4">
            <p className="sidebar-section-heading px-3 pb-1 text-xs font-medium uppercase tracking-wider">
              {t('navigation.groupSystem')}
            </p>
            {systemGroup.map((item) => (
              <SidebarItem
                key={item.href}
                icon={item.icon}
                label={item.label}
                href={item.href}
                isActive={isRouteActive(item.href)}
                isCollapsed={false}
                onNavigate={() => setIsMobileMenuOpen(false)}
              />
            ))}
          </div>
        </nav>

        <div className="w-full shrink-0 border-t border-sidebar-border/60 p-4 space-y-2">
          <button
            onClick={handleLogout}
            aria-label={t('navigation.logout')}
            className="sidebar-item min-h-11 w-full hover:bg-destructive/15 hover:text-rose-200"
          >
            <LogOut className="h-4.5 w-4.5 shrink-0" />
            <span>{t('navigation.logout')}</span>
          </button>
          <Link
            href="/dashboard/settings"
            onClick={() => setIsMobileMenuOpen(false)}
            aria-label={t('navigation.storeSettings')}
            className="flex items-center gap-3 rounded-xl border border-sidebar-border bg-sidebar-accent/60 p-3"
          >
            <div className="flex h-9 w-9 shrink-0 items-center justify-center rounded-lg bg-emerald-400/15 text-emerald-300">
              <User className="h-4.5 w-4.5" />
            </div>
            <div className="flex-1 min-w-0">
              {sellerName ? (
                <p className="truncate text-sm font-semibold text-sidebar-foreground">{sellerName || t('navigation.admin')}</p>
              ) : (
                <p className="truncate text-sm font-semibold opacity-0" aria-hidden="true">SmartTijara</p>
              )}
              <p className="text-xs text-sidebar-foreground/70">
                {sellerPlan === 'PRO' ? t('navigation.pro') : sellerPlan === 'STARTER' ? t('navigation.starter') : t('navigation.free')}
              </p>
            </div>
          </Link>
        </div>
      </aside>

      {/* Main Content Shell */}
      <div
        className="flex-1 flex flex-col min-w-0 min-h-0 overflow-hidden"
        style={{ '--shell-header-height': 'calc(56px + var(--whatsapp-banner-height, 0px))' } as React.CSSProperties}
        ref={(node) => { if (node) node.inert = isMobileMenuOpen; }}
      >
        <header className="commerce-shell-header sticky top-0 z-30 flex h-14 shrink-0 items-center justify-between gap-3 border-b border-border bg-card px-4 lg:px-6">
          {/* Start: Mobile Menu + Breadcrumbs */}
          <div className="flex min-w-0 items-center gap-2 sm:gap-3">
            <button
              ref={mobileNavigationOpenerRef}
              onClick={() => setIsMobileMenuOpen(true)}
              className="flex h-10 w-10 shrink-0 items-center justify-center rounded-lg text-muted-foreground hover:bg-muted hover:text-foreground lg:hidden"
              aria-label={t('navigation.open')}
              aria-controls="mobile-navigation"
              aria-expanded={isMobileMenuOpen}
            >
              <Menu className="h-5 w-5" />
            </button>

            {isCollapsed && (
              <button
                type="button"
                onClick={toggleSidebar}
                aria-label={t('navigation.expand')}
                title={t('navigation.expand')}
                className="hidden lg:inline-flex h-8 w-8 shrink-0 items-center justify-center rounded-lg border border-border bg-card text-muted-foreground hover:bg-muted hover:text-foreground transition-colors"
              >
                <ChevronRight className="h-4 w-4 rtl:rotate-180" aria-hidden="true" />
              </button>
            )}

            <div className="flex min-w-0 items-center gap-2 text-sm text-muted-foreground">
              <span className={`hidden shrink-0 ${isConversationWorkspace ? 'md:inline' : 'sm:inline'}`}>
                {t('navigation.workspace')}
                <span aria-hidden="true" className="ms-2 text-border">/</span>
              </span>
              {isConversationWorkspace ? (
                <h1 className="truncate text-sm font-semibold text-foreground">{t('customers.ui.conversations')}</h1>
              ) : (
                <span className="truncate font-semibold text-foreground">
                  {allNavItems.find((item) => item.href === (segment ? `/dashboard/${segment}` : '/dashboard'))?.label ?? t('navigation.dashboard')}
                </span>
              )}
            </div>
          </div>

          {/* End: Global Search (⌘K), Notifications, Theme Toggle, Language, Account Menu */}
          <div className="flex items-center gap-1.5 sm:gap-2">
            {/* Global Search / Command Palette Trigger */}
            <button
              type="button"
              onClick={() => setIsCommandOpen(true)}
              aria-label={t('navigation.searchShortcut')}
              className="inline-flex h-9 items-center gap-2 rounded-lg border border-border bg-muted/50 px-2.5 sm:px-3 text-xs text-muted-foreground hover:border-input hover:bg-muted hover:text-foreground transition-colors"
            >
              <Search className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
              <span className="hidden md:inline max-w-36 truncate">{t('navigation.searchPlaceholder')}</span>
              <kbd dir="ltr" className="hidden sm:inline-flex items-center rounded border border-border bg-card px-1.5 py-0.2 font-mono text-xs text-muted-foreground" style={{ unicodeBidi: 'isolate', direction: 'ltr' }}>
                {'\u2066'}{t('command.shortcut')}{'\u2069'}
              </kbd>
            </button>

            {/* Notifications Bell */}
            <div ref={notificationsRef} className="relative">
              <button
                type="button"
                onClick={() => {
                  setIsNotificationsOpen((prev) => !prev);
                  setIsAccountOpen(false);
                }}
                aria-label={t('navigation.notifications')}
                aria-expanded={isNotificationsOpen}
                className="relative flex h-9 w-9 items-center justify-center rounded-lg border border-border bg-card text-muted-foreground hover:bg-muted hover:text-foreground transition-colors"
              >
                <Bell className="h-4 w-4" aria-hidden="true" />
                {attentionCount > 0 && (
                  <span aria-hidden="true" className="absolute end-1.5 top-1.5 h-2 w-2 rounded-full bg-emerald-500 ring-2 ring-card" />
                )}
              </button>

              {isNotificationsOpen && (
                <div className="absolute end-0 top-full mt-2 z-[90] w-72 sm:w-80 rounded-xl border border-border bg-card p-3 text-card-foreground shadow-2xl">
                  <div className="flex items-center justify-between border-b border-border pb-2 mb-2">
                    <span className="text-xs font-semibold uppercase tracking-wider text-muted-foreground">
                      {t('navigation.notifications')}
                    </span>
                    {attentionCount > 0 && (
                      <span className="rounded-full bg-emerald-500/15 px-2 py-0.5 text-xs font-semibold tabular-nums text-emerald-700 dark:text-emerald-300">
                        {formatNumber(attentionCount)}
                      </span>
                    )}
                  </div>
                  {attentionCount === 0 ? (
                    <div className="flex items-center gap-2.5 py-4 px-2 text-xs text-muted-foreground">
                      <CheckCircle2 className="h-4 w-4 shrink-0 text-emerald-500" aria-hidden="true" />
                      <span>{t('navigation.notificationsEmpty')}</span>
                    </div>
                  ) : (
                    <div className="space-y-1.5">
                      {(dashboardOverview?.metrics?.requires_attention_count ?? 0) > 0 && (
                        <Link
                          href="/dashboard/customers?status=REQUIRES_ATTENTION"
                          onClick={() => setIsNotificationsOpen(false)}
                          className="flex items-center justify-between gap-2 rounded-lg p-2.5 text-xs hover:bg-muted transition-colors"
                        >
                          <span className="flex items-center gap-2 font-medium text-foreground">
                            <AlertTriangle className="h-4 w-4 shrink-0 text-rose-500" aria-hidden="true" />
                            {t('metrics.intervention')}
                          </span>
                          <span className="font-bold tabular-nums text-rose-600 dark:text-rose-400">
                            {formatNumber(dashboardOverview?.metrics?.requires_attention_count ?? 0)}
                          </span>
                        </Link>
                      )}
                      {(dashboardOverview?.metrics?.hot_leads_count ?? 0) > 0 && (
                        <Link
                          href="/dashboard/customers?status=HOT_LEAD"
                          onClick={() => setIsNotificationsOpen(false)}
                          className="flex items-center justify-between gap-2 rounded-lg p-2.5 text-xs hover:bg-muted transition-colors"
                        >
                          <span className="flex items-center gap-2 font-medium text-foreground">
                            <Flame className="h-4 w-4 shrink-0 text-amber-500" aria-hidden="true" />
                            {t('metrics.hotLeads')}
                          </span>
                          <span className="font-bold tabular-nums text-amber-600 dark:text-amber-400">
                            {formatNumber(dashboardOverview?.metrics?.hot_leads_count ?? 0)}
                          </span>
                        </Link>
                      )}
                    </div>
                  )}
                </div>
              )}
            </div>

            {/* Theme Toggle */}
            <button
              type="button"
              onClick={toggleTheme}
              aria-label={t('navigation.themeToggle')}
              title={resolvedTheme === 'dark' ? t('navigation.themeLight') : t('navigation.themeDark')}
              className="flex h-9 w-9 items-center justify-center rounded-lg border border-border bg-card text-muted-foreground hover:bg-muted hover:text-foreground transition-colors"
            >
              {resolvedTheme === 'dark' ? (
                <Sun className="h-4 w-4 text-amber-400" aria-hidden="true" />
              ) : (
                <Moon className="h-4 w-4" aria-hidden="true" />
              )}
            </button>

            {/* Language Selector */}
            <LanguageSelector />

            {/* Account Menu Dropdown */}
            <div ref={accountMenuRef} className="relative">
              <button
                type="button"
                onClick={() => {
                  setIsAccountOpen((prev) => !prev);
                  setIsNotificationsOpen(false);
                }}
                aria-label={t('navigation.accountMenu')}
                aria-expanded={isAccountOpen}
                className="flex h-9 items-center gap-2 rounded-lg border border-border bg-card px-2 text-start hover:bg-muted transition-colors"
              >
                <div className="flex h-6 w-6 items-center justify-center rounded-md bg-accent text-primary dark:bg-emerald-500/20 dark:text-emerald-300">
                  <User className="h-3.5 w-3.5" aria-hidden="true" />
                </div>
                <span className="hidden xl:inline max-w-28 truncate text-xs font-semibold text-foreground">
                  {sellerName || t('navigation.store')}
                </span>
                <ChevronDown className="hidden sm:inline h-3 w-3 text-muted-foreground" aria-hidden="true" />
              </button>

              {isAccountOpen && (
                <div className="absolute end-0 top-full mt-2 z-[90] w-56 rounded-xl border border-border bg-[var(--surface-1,#FFFFFF)] dark:bg-[var(--surface-2,#17211E)] p-1.5 text-popover-foreground shadow-2xl animate-scale-in">
                  <div className="border-b border-border px-3 py-2">
                    <p className="truncate text-xs font-semibold text-foreground">{sellerName || t('navigation.admin')}</p>
                    <p className="mt-0.5 text-xs text-muted-foreground">
                      {sellerPlan === 'PRO' ? t('navigation.pro') : sellerPlan === 'STARTER' ? t('navigation.starter') : t('navigation.free')}
                    </p>
                  </div>
                  <div className="py-1 space-y-0.5">
                    <Link
                      href="/dashboard/settings"
                      onClick={() => setIsAccountOpen(false)}
                      className="flex w-full items-center gap-2 rounded-lg px-3 py-2 text-xs font-medium text-foreground hover:bg-muted transition-colors"
                    >
                      <Settings className="h-3.5 w-3.5 text-muted-foreground" aria-hidden="true" />
                      <span>{t('navigation.storeSettings')}</span>
                    </Link>
                    <button
                      type="button"
                      onClick={handleLogout}
                      className="flex w-full items-center gap-2 rounded-lg px-3 py-2 text-xs font-medium text-destructive hover:bg-destructive/10 transition-colors"
                    >
                      <LogOut className="h-3.5 w-3.5" aria-hidden="true" />
                      <span>{t('navigation.logout')}</span>
                    </button>
                  </div>
                </div>
              )}
            </div>
          </div>
        </header>

        <WhatsAppDegradedMode />

        <main
          id="dashboard-main"
          tabIndex={-1}
          className={`custom-scrollbar relative flex-1 min-h-0 bg-background focus:outline-none ${
            isConversationWorkspace ? 'flex flex-col overflow-hidden pb-0' : 'overflow-y-auto overflow-x-hidden pb-6 lg:pb-10'
          }`}
        >
          <div className={isConversationWorkspace ? 'flex flex-1 flex-col min-h-0' : 'animate-page-enter'}>
            {children}
          </div>
        </main>

        {/* Mobile Bottom Navigation Bar (scrollable pages) */}
        {!isConversationWorkspace && (
          <nav
            aria-label={t('navigation.mobile')}
            className="commerce-mobile-bottom-nav flex h-14 shrink-0 items-center justify-around border-t border-border bg-card px-1 pb-[env(safe-area-inset-bottom)] lg:hidden"
          >
            {[
              { icon: LayoutDashboard, label: t('navigation.dashboard'), href: '/dashboard' },
              { icon: MessageSquare, label: t('navigation.customers'), href: '/dashboard/customers' },
              { icon: ShoppingBag, label: t('navigation.orders'), href: '/dashboard/orders' },
              { icon: Package, label: t('navigation.products'), href: '/dashboard/products' },
              { icon: Bot, label: t('navigation.agent'), href: '/dashboard/personalization' },
              { icon: Settings, label: t('navigation.settings'), href: '/dashboard/settings' },
            ].map((item) => {
              const Icon = item.icon;
              const active = isRouteActive(item.href);
              return (
                <Link
                  key={item.href}
                  href={item.href}
                  aria-current={active ? 'page' : undefined}
                  className={`flex min-w-0 flex-1 flex-col items-center justify-center gap-0.5 py-1 text-[11px] sm:text-xs font-medium transition-colors ${
                    active ? 'text-primary font-semibold' : 'text-muted-foreground hover:text-foreground'
                  }`}
                >
                  <Icon className="h-4 w-4 sm:h-4.5 sm:w-4.5 shrink-0" strokeWidth={1.5} aria-hidden="true" />
                  <span className="max-w-full truncate px-0.5">{item.label}</span>
                </Link>
              );
            })}
          </nav>
        )}
      </div>

      <CommandPalette open={isCommandOpen} onClose={() => setIsCommandOpen(false)} />
    </div>
  );
}
