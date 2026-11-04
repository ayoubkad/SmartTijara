'use client';

import LanguageSelector from '@/components/LanguageSelector';
import { useI18n } from '@/lib/i18n';
import React, { useState, useEffect, useCallback, useRef } from 'react';
import { useRouter, useSelectedLayoutSegment } from 'next/navigation';
import Link from 'next/link';
import { authStorage, type ProfileResponse } from '@/lib/api';
import {
  fetchSellerProfile,
  PROFILE_REFRESH_EVENT,
  type ProfileRefreshDetail,
} from '@/lib/sellerProfile';
import { useAuthSession } from '@/hooks/useAuthSession';
import { useWhatsAppEventStream } from '@/hooks/useWhatsAppEventStream';
import { WhatsAppDegradedMode } from '@/components/WhatsAppDegradedMode';
import { useDialogFocus } from '@/hooks/useDialogFocus';
import { toastError } from '@/lib/appToast';
import {
  LayoutDashboard,
  Package,
  Settings,
  Bot,
  LogOut,
  ChevronLeft,
  ChevronRight,
  Store,
  Menu,
  X,
  User,
  Users
} from 'lucide-react';

interface SidebarItemProps {
  icon: React.ElementType;
  label: string;
  href: string;
  isActive: boolean;
  isCollapsed: boolean;
  onNavigate?: () => void;
}

const SidebarItem = ({ icon: Icon, label, href, isActive, isCollapsed, onNavigate }: SidebarItemProps) => (
  <Link
    href={href}
    onClick={onNavigate}
    className={`sidebar-item group ${isActive ? 'sidebar-item--active' : ''} ${isCollapsed ? 'justify-center px-2' : ''}`}
    aria-current={isActive ? 'page' : undefined}
    aria-label={isCollapsed ? label : undefined}
    title={isCollapsed ? label : undefined}
  >
    <Icon aria-hidden="true" strokeWidth={1.75} className={`h-5 w-5 shrink-0 ${isActive ? 'text-sidebar-primary-foreground' : 'text-sidebar-foreground/65 group-hover:text-sidebar-accent-foreground'}`} />
    {!isCollapsed && <span className="truncate">{label}</span>}
    {isActive && !isCollapsed && (
      <span className="ms-auto h-1.5 w-1.5 rounded-full bg-white/80" />
    )}
  </Link>
);

const SIDEBAR_COLLAPSED_KEY = 'smarttijara_sidebar_collapsed';

export default function DashboardLayout({ children }: { children: React.ReactNode }) {
  const { t, locale } = useI18n();
  const router = useRouter();
  const segment = useSelectedLayoutSegment();
  const isConversationWorkspace = segment === 'customers';
  const [isCollapsed, setIsCollapsed] = useState(false);
  const [isMobileMenuOpen, setIsMobileMenuOpen] = useState(false);
  const [sellerName, setSellerName] = useState<string | null>(null);
  const [sellerPlan, setSellerPlan] = useState<'FREE' | 'STARTER' | 'PRO'>('FREE');
  const [mounted, setMounted] = useState(false);
  const [onboardingChecked, setOnboardingChecked] = useState(false);
  const mobileNavigationRef = useRef<HTMLElement | null>(null);
  const mobileNavigationOpenerRef = useRef<HTMLButtonElement | null>(null);
  const previousMobileMenuOpenRef = useRef(false);
  const session = useAuthSession();
  useWhatsAppEventStream();

  useDialogFocus('mobile-navigation-title', isMobileMenuOpen);

  useEffect(() => {
    if (!isMobileMenuOpen) return;
    const opener = mobileNavigationOpenerRef.current;
    // The mounted drawer can still be hidden during its first render frame.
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
    setOnboardingChecked(false);
    if (!session.token) {
      router.replace('/auth/login');
      return;
    }
    void fetchSellerProfile(false).then((profile) => {
      if (!active || !authStorage.isCurrentSession(session)) return;
      if (profile) applyProfile(profile);
      else router.replace('/auth/login');
    }).catch(() => {
      if (active && authStorage.isCurrentSession(session)) setOnboardingChecked(true);
    });
    return () => { active = false; };
  }, [mounted, session, applyProfile, router]);

  useEffect(() => {
    setMounted(true);
  }, []);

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

  const navItems = [
    { icon: LayoutDashboard, label: t('navigation.dashboard'), href: '/dashboard' },
    { label: t('navigation.customers'), href: '/dashboard/customers', icon: Users },
    { icon: Package, label: t('navigation.products'), href: '/dashboard/products' },
    { icon: Bot, label: t('navigation.agent'), href: '/dashboard/personalization' },
    { icon: Settings, label: t('navigation.settings'), href: '/dashboard/settings' },
  ];

  if (!onboardingChecked) {
    return (
      <div lang={locale} dir={locale === 'ar' ? 'rtl' : 'ltr'} className="flex min-h-screen items-center justify-center bg-background text-muted-foreground">
        <p className="text-sm font-medium">{t('navigation.loading')}</p>
      </div>
    );
  }

  return (
    <div lang={locale} dir={locale === 'ar' ? 'rtl' : 'ltr'} className="commerce-app flex min-h-screen overflow-hidden bg-background text-foreground">
      <a href="#dashboard-main" className="skip-link">{t('navigation.skip')}</a>
      {/* Sidebar - Desktop */}
      <aside
        className={`commerce-sidebar relative z-40 hidden shrink-0 flex-col border-e border-sidebar-border bg-sidebar text-sidebar-foreground lg:flex ${
          isCollapsed ? 'w-20' : 'w-60'
        }`}
      >
        <div className={`p-5 flex items-center gap-3 ${isCollapsed ? 'justify-center' : ''}`}>
          <div className="flex h-10 w-10 shrink-0 items-center justify-center rounded-xl border border-white/10 bg-sidebar-primary shadow-sm">
            <Store className="h-6 w-6 text-white" />
          </div>
          {!isCollapsed && (
            <span className="text-xl font-semibold tracking-tight text-sidebar-foreground">SmartTijara</span>
          )}
        </div>

        <nav className="min-h-0 flex-1 overflow-y-auto px-3 py-4 space-y-1" aria-label={t('navigation.main')}>
          {!isCollapsed && <p className="commerce-nav-label">{t('navigation.commerce')}</p>}
          {navItems.map((item) => {
            const itemSegment = item.href === '/dashboard'
              ? null
              : item.href.replace('/dashboard/', '');
            const isActive = mounted && (itemSegment === null ? segment === null : segment === itemSegment);

            return (
              <React.Fragment key={item.href}>
                {item.href === '/dashboard/personalization' && !isCollapsed && <p className="commerce-nav-label commerce-nav-label--section">{t('navigation.configuration')}</p>}
                <SidebarItem
                  icon={item.icon}
                  label={item.label}
                  href={item.href}
                  isActive={isActive}
                  isCollapsed={isCollapsed}
                />
              </React.Fragment>
            );
          })}
        </nav>

        <button
          onClick={toggleSidebar}
          className="commerce-sidebar-toggle"
          aria-label={isCollapsed ? t('navigation.expand') : t('navigation.collapse')}
          aria-pressed={isCollapsed}
        >
          {isCollapsed ? <ChevronRight className="h-4 w-4 rtl:rotate-180" aria-hidden="true" /> : <><ChevronLeft className="h-4 w-4 rtl:rotate-180" aria-hidden="true" /><span>{t('navigation.collapse')}</span></>}
        </button>

        <div className="space-y-2 border-t border-sidebar-border p-4">
          <button
            onClick={handleLogout}
            aria-label={t('navigation.logout')}
            className={`sidebar-item min-h-11 w-full hover:bg-destructive/15 hover:text-red-100 ${isCollapsed ? 'justify-center' : ''}`}
          >
            <LogOut className="h-5 w-5 shrink-0" />
            {!isCollapsed && <span>{t('navigation.logout')}</span>}
          </button>

          <div className={`flex items-center gap-3 rounded-lg border border-sidebar-border bg-sidebar-accent/70 p-2 ${isCollapsed ? 'justify-center' : ''}`}>
            <div className="flex h-8 w-8 shrink-0 items-center justify-center rounded-md bg-white/10 text-sidebar-foreground shadow-sm">
              <User className="h-4 w-4" />
            </div>
            {!isCollapsed && (
              <div className="flex-1 min-w-0">
                {sellerName ? (
                  <p className="truncate text-sm font-semibold text-sidebar-foreground">{sellerName || t('navigation.admin')}</p>
                ) : (
                  <p className="truncate text-sm font-semibold opacity-0" aria-hidden="true">SmartTijara</p>
                )}
                <p className="truncate text-xs text-sidebar-foreground/75">
                  {t('navigation.plan')}{' '}<bdi>{t(sellerPlan === 'PRO' ? 'settings.plan.pro' : sellerPlan === 'STARTER' ? 'settings.plan.starter' : 'settings.plan.free')}</bdi>
                </p>
              </div>
            )}
          </div>
        </div>


      </aside>

      <button
        type="button"
        className="commerce-nav-backdrop fixed inset-0 z-[60] bg-slate-950/40 lg:hidden"
        data-open={isMobileMenuOpen}
        onClick={() => setIsMobileMenuOpen(false)}
        aria-label={t('navigation.close')}
        aria-hidden={!isMobileMenuOpen}
        tabIndex={-1}
        ref={(node) => { if (node) node.inert = !isMobileMenuOpen; }}
      />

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
        className="commerce-nav-drawer fixed inset-y-0 start-0 z-[70] flex w-72 max-w-[calc(100vw-1rem)] flex-col border-e border-sidebar-border bg-sidebar text-sidebar-foreground shadow-xl lg:hidden"
      >
        <div className="p-6 flex shrink-0 items-center justify-between">
          <div className="flex items-center gap-3">
            <div className="flex h-10 w-10 items-center justify-center rounded-lg bg-sidebar-primary">
              <Store className="h-6 w-6 text-white" />
            </div>
            <span id="mobile-navigation-title" className="text-xl font-bold text-sidebar-foreground">SmartTijara</span>
          </div>
          <button
            type="button"
            onClick={() => setIsMobileMenuOpen(false)}
            className="flex h-11 w-11 shrink-0 items-center justify-center rounded-lg text-sidebar-foreground/70 hover:text-sidebar-foreground"
            aria-label={t('navigation.close')}
          >
            <X className="h-6 w-6" />
          </button>
        </div>
        <nav className="min-h-0 flex-1 overflow-y-auto px-3 py-4 space-y-1" aria-label={t('navigation.mobile')}>
          {navItems.map((item) => {
            const itemSegment = item.href === '/dashboard'
              ? null
              : item.href.replace('/dashboard/', '');
            const isActive = mounted && (itemSegment === null ? segment === null : segment === itemSegment);

            return (
              <SidebarItem
                key={item.href}
                icon={item.icon}
                label={item.label}
                href={item.href}
                isActive={isActive}
                isCollapsed={false}
                onNavigate={() => setIsMobileMenuOpen(false)}
              />
            );
          })}
        </nav>
        <div className="w-full shrink-0 border-t border-sidebar-border p-4">
          <button
            onClick={handleLogout}
            aria-label={t('navigation.logout')}
            className="sidebar-item mb-4 min-h-11 w-full hover:bg-destructive/15 hover:text-red-100"
          >
            <LogOut className="h-5 w-5 shrink-0" />
            <span>{t('navigation.logout')}</span>
          </button>
          <Link href="/dashboard/settings" aria-label={t('navigation.storeSettings')} className="flex items-center gap-3 rounded-lg border border-sidebar-border bg-sidebar-accent/70 p-3">
            <div className="flex h-10 w-10 shrink-0 items-center justify-center rounded-md bg-white/10 text-sidebar-foreground shadow-sm">
              <User className="h-5 w-5" />
            </div>
            <div className="flex-1 min-w-0">
              {sellerName ? (
                <p className="truncate text-sm font-semibold text-sidebar-foreground">{sellerName || t('navigation.admin')}</p>
              ) : (
                <p className="truncate text-sm font-semibold opacity-0" aria-hidden="true">SmartTijara</p>
              )}
              <p className="text-xs text-sidebar-foreground/75">
                {sellerPlan === 'PRO' ? t('navigation.pro') : sellerPlan === 'STARTER' ? t('navigation.starter') : t('navigation.free')}
              </p>
            </div>
          </Link>
        </div>
      </aside>

      <div
        className="flex-1 flex flex-col min-w-0 overflow-hidden"
        style={{ '--shell-header-height': 'calc(56px + var(--whatsapp-banner-height, 0px))' } as React.CSSProperties}
        ref={(node) => { if (node) node.inert = isMobileMenuOpen; }}
      >
        <header className={`commerce-shell-header z-30 flex h-14 shrink-0 items-center justify-between border-b border-border bg-card ${isConversationWorkspace ? 'commerce-shell-header--conversation gap-2 px-3 lg:px-6' : 'px-4 lg:px-8'}`}>
          <div className="flex min-w-0 items-center gap-2 sm:gap-4">
            <button
              ref={mobileNavigationOpenerRef}
              onClick={() => setIsMobileMenuOpen(true)}
              className="flex h-11 w-11 shrink-0 items-center justify-center rounded-lg text-muted-foreground hover:text-foreground lg:hidden"
              aria-label={t('navigation.open')}
              aria-controls="mobile-navigation"
              aria-expanded={isMobileMenuOpen}
            >
              <Menu className="h-6 w-6" />
            </button>
            <div className="flex min-w-0 items-center gap-2 text-sm text-muted-foreground">
              <span className={`hidden shrink-0 ${isConversationWorkspace ? 'md:inline' : 'sm:inline'}`}>{t('navigation.workspace')}<span aria-hidden="true" className="ms-2">/</span></span>
              {isConversationWorkspace ? <h1 className="truncate text-sm font-semibold text-foreground">{t('customers.ui.conversations')}</h1> : <span className="truncate font-medium text-foreground">{navItems.find(item => item.href === (segment ? `/dashboard/${segment}` : '/dashboard'))?.label}</span>}
            </div>
          </div>

          <div className={`flex items-center ${isConversationWorkspace ? 'shrink-0 gap-1 sm:gap-3' : 'gap-2 sm:gap-4'}`}>
            {isConversationWorkspace && <div id="dashboard-page-actions" className="contents" />}
            <LanguageSelector />
            <Link href="/dashboard/settings" aria-label={t('navigation.storeSettings')} className={`${isConversationWorkspace ? 'hidden sm:flex' : 'flex'} min-h-11 items-center gap-3 rounded-lg ps-2 group cursor-pointer`}>
              <div className={`${isConversationWorkspace ? 'hidden' : 'hidden sm:block'} text-end`}>
                {sellerName ? (
                  <p className="max-w-40 truncate text-sm font-semibold text-foreground transition-colors group-hover:text-primaire">{sellerName || t('navigation.admin')}</p>
                ) : (
                  <p className="text-sm font-semibold opacity-0" aria-hidden="true">SmartTijara</p>
                )}
                <p className="text-xs text-muted-foreground">{t('navigation.store')}</p>
              </div>
              <div className="flex h-9 w-9 items-center justify-center rounded-full border border-bordure bg-muted text-primaire">
                <User className="h-5 w-5" />
              </div>
            </Link>
          </div>
        </header>

        <WhatsAppDegradedMode />

        <main id="dashboard-main" tabIndex={-1} className="custom-scrollbar relative flex-1 overflow-y-auto bg-background focus:outline-none">
          {children}
        </main>
      </div>
    </div>
  );
}
