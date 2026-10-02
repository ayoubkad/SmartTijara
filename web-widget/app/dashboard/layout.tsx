'use client';

import React, { useState, useEffect, useCallback, useRef } from 'react';
import { isAxiosError } from 'axios';
import { useRouter, useSelectedLayoutSegment } from 'next/navigation';
import Link from 'next/link';
import { buildOnboardingRedirectUrl, type WhatsAppProvisioningStatus } from '@/lib/api';
import {
  fetchSellerProfile,
  isWhatsAppReady,
  PROFILE_REFRESH_EVENT,
} from '@/lib/sellerProfile';
import { useWhatsAppReconnectionPoller } from '@/hooks/useWhatsAppReconnectionPoller';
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
  >
    <Icon className={`h-5 w-5 shrink-0 ${isActive ? 'text-sidebar-primary-foreground' : 'text-sidebar-foreground/65 group-hover:text-sidebar-accent-foreground'}`} />
    {!isCollapsed && <span className="truncate">{label}</span>}
    {isActive && !isCollapsed && (
      <span className="ml-auto h-1.5 w-1.5 rounded-full bg-white/80" />
    )}
  </Link>
);

const SIDEBAR_COLLAPSED_KEY = 'smarttijara_sidebar_collapsed';

export default function DashboardLayout({ children }: { children: React.ReactNode }) {
  const router = useRouter();
  const segment = useSelectedLayoutSegment();
  const [isCollapsed, setIsCollapsed] = useState(false);
  const [isMobileMenuOpen, setIsMobileMenuOpen] = useState(false);
  const [sellerName, setSellerName] = useState<string | null>(null);
  const [sellerPlan, setSellerPlan] = useState<'FREE' | 'STARTER' | 'PRO'>('FREE');
  const [whatsappStatus, setWhatsappStatus] = useState<WhatsAppProvisioningStatus | null>(null);
  const [mounted, setMounted] = useState(false);
  const [onboardingChecked, setOnboardingChecked] = useState(false);
  const mobileNavigationRef = useRef<HTMLElement | null>(null);
  const mobileNavigationOpenerRef = useRef<HTMLButtonElement | null>(null);
  const previousMobileMenuOpenRef = useRef(false);

  useDialogFocus('mobile-navigation-title', isMobileMenuOpen);

  useEffect(() => {
    if (!isMobileMenuOpen) return;
    const opener = mobileNavigationOpenerRef.current;
    const closeOnEscape = (event: KeyboardEvent) => {
      if (event.key !== 'Escape') return;
      event.preventDefault();
      setIsMobileMenuOpen(false);
    };
    document.addEventListener('keydown', closeOnEscape);
    return () => {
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

  // ── Flight guard: prevents concurrent / re-entrant profile fetches ──────
  // When true, any call to validateLiveProfile() returns immediately.
  // This breaks the PROFILE_REFRESH_EVENT → validateLiveProfile →
  // fetchSellerProfile → PROFILE_REFRESH_EVENT infinite cascade.
  const isProfileFetchingRef = useRef(false);

  // Background reconnection poller: monitors the authoritative profile endpoint
  // every 4s when DISCONNECTED / AWAITING_SCAN and auto-transitions the UI on READY.
  useWhatsAppReconnectionPoller(whatsappStatus);

  const validateLiveProfile = useCallback(async () => {
    // Flight guard: if a profile fetch is already in progress (invoked by
    // this layout or by a PROFILE_REFRESH_EVENT listener), short-circuit
    // immediately. This prevents the self-perpetuating dispatch loop.
    if (isProfileFetchingRef.current) return;

    isProfileFetchingRef.current = true;
    try {
      const profile = await fetchSellerProfile();

      if (!profile) {
        router.replace('/auth/login');
        return;
      }

      if (profile.phoneCompletionRequired) {
        router.replace('/auth/phone');
        return;
      }

      const status = profile.whatsappStatus;
      setWhatsappStatus(status);

      if (!isWhatsAppReady(status)) {
        // Allow merchants with a dropped session to stay on the dashboard
        // so they can see the reconnection widget and QR scanner.
        // Only redirect truly uninitialized or failed onboarding states.
        const shouldRedirect =
          status === 'PENDING_ONBOARDING' ||
          status === 'FAILED';

        if (shouldRedirect) {
          router.replace(buildOnboardingRedirectUrl());
          return;
        }

        // DISCONNECTED / AWAITING_SCAN: let them through.
        // The reconnection poller will detect READY and refresh automatically.
      }

      if (profile.name) {
        setSellerName(profile.name);
      }
      if (profile.plan) {
        setSellerPlan(profile.plan);
      }

      setOnboardingChecked(true);
    } catch (error) {
      if (isAxiosError(error) && error.response?.status === 401) {
        router.replace('/auth/login');
        return;
      }
      // Fail-open only on transient errors so merchants are not locked out offline.
      setOnboardingChecked(true);
    } finally {
      isProfileFetchingRef.current = false;
    }
  }, [router]);

  useEffect(() => {
    setMounted(true);
  }, []);

  useEffect(() => {
    if (!mounted) return;
    void validateLiveProfile();
  }, [mounted, validateLiveProfile]);

  useEffect(() => {
    if (!mounted) return;

    const onProfileRefresh = () => {
      // If a fetch is already in-flight (e.g. from this layout's own
      // validateLiveProfile call that just dispatched the event), skip
      // to break the self-perpetuating dispatch loop.
      if (isProfileFetchingRef.current) return;
      void validateLiveProfile();
    };

    window.addEventListener(PROFILE_REFRESH_EVENT, onProfileRefresh);
    return () => window.removeEventListener(PROFILE_REFRESH_EVENT, onProfileRefresh);
  }, [mounted, validateLiveProfile]);

  useEffect(() => {
    const updateName = () => {
      const name = localStorage.getItem('seller_name') || 'Admin';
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
        toastError('Impossible de vous déconnecter. Veuillez réessayer.');
      });
  }, [router]);

  const navItems = [
    { icon: LayoutDashboard, label: 'Pilotage', href: '/dashboard' },
    { label: 'Clients', href: '/dashboard/customers', icon: Users },
    { icon: Package, label: 'Produits', href: '/dashboard/products' },
    { icon: Bot, label: 'Agent IA', href: '/dashboard/personalization' },
    { icon: Settings, label: 'Paramètres', href: '/dashboard/settings' },
  ];

  if (!onboardingChecked) {
    return (
      <div lang="fr" dir="ltr" className="flex min-h-screen items-center justify-center bg-background text-muted-foreground">
        <p className="text-sm font-medium">Chargement de votre espace…</p>
      </div>
    );
  }

  return (
    <div lang="fr" dir="ltr" className="commerce-app flex min-h-screen overflow-hidden bg-background text-foreground">
      <a href="#dashboard-main" className="skip-link">Aller au contenu principal</a>
      {/* Sidebar - Desktop */}
      <aside
        className={`relative z-40 hidden flex-col border-r border-sidebar-border bg-sidebar text-sidebar-foreground transition-[width,background-color,border-color] duration-200 ease-in-out lg:flex ${
          isCollapsed ? 'w-20' : 'w-56'
        }`}
      >
        <div className={`p-5 flex items-center gap-3 ${isCollapsed ? 'justify-center' : ''}`}>
          <div className="flex h-10 w-10 shrink-0 items-center justify-center rounded-xl border border-white/10 bg-sidebar-primary shadow-sm">
            <Store className="h-6 w-6 text-white" />
          </div>
          {!isCollapsed && (
            <span className="animate-fade-in-up text-xl font-semibold tracking-tight text-sidebar-foreground">SmartTijara</span>
          )}
        </div>

        <nav className="flex-1 px-3 py-4 space-y-1" aria-label="Navigation principale">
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
                isCollapsed={isCollapsed}
              />
            );
          })}
        </nav>

        <div className="space-y-2 border-t border-sidebar-border p-4">
          <button
            onClick={handleLogout}
            aria-label="Déconnexion"
            className={`sidebar-item min-h-11 w-full hover:bg-destructive/15 hover:text-red-100 ${isCollapsed ? 'justify-center' : ''}`}
          >
            <LogOut className="h-5 w-5 shrink-0" />
            {!isCollapsed && <span>Déconnexion</span>}
          </button>

          <div className={`flex items-center gap-3 rounded-lg border border-sidebar-border bg-sidebar-accent/70 p-2 ${isCollapsed ? 'justify-center' : ''}`}>
            <div className="flex h-8 w-8 shrink-0 items-center justify-center rounded-md bg-white/10 text-sidebar-foreground shadow-sm">
              <User className="h-4 w-4" />
            </div>
            {!isCollapsed && (
              <div className="flex-1 min-w-0">
                {sellerName ? (
                  <p className="truncate text-sm font-semibold text-sidebar-foreground">{sellerName}</p>
                ) : (
                  <p className="truncate text-sm font-semibold opacity-0" aria-hidden="true">Placeholder</p>
                )}
                <p className={`truncate text-xs font-bold uppercase ${sellerPlan === 'PRO' ? 'text-emerald-400' : sellerPlan === 'STARTER' ? 'text-or' : 'text-muted-foreground'}`}>
                  Plan {sellerPlan}
                </p>
              </div>
            )}
          </div>
        </div>

        <button
          onClick={toggleSidebar}
          className="absolute -right-[22px] top-1/2 z-50 flex h-11 w-11 items-center justify-center rounded-full text-sidebar-foreground group"
          aria-label={isCollapsed ? 'Développer la navigation' : 'Réduire la navigation'}
          aria-pressed={isCollapsed}
        >
          <span className="ui-glass-control flex h-6 w-6 items-center justify-center rounded-full border transition-colors group-hover:bg-sidebar-accent group-hover:text-sidebar-accent-foreground">
            {isCollapsed ? <ChevronRight className="h-3 w-3" /> : <ChevronLeft className="h-3 w-3" />}
          </span>
        </button>
      </aside>

      <button
        type="button"
        className="commerce-nav-backdrop fixed inset-0 z-[60] bg-slate-950/40 lg:hidden"
        data-open={isMobileMenuOpen}
        onClick={() => setIsMobileMenuOpen(false)}
        aria-label="Fermer la navigation"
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
        className="commerce-nav-drawer fixed inset-y-0 left-0 z-[70] flex w-72 max-w-[calc(100vw-1rem)] flex-col border-r border-sidebar-border bg-sidebar text-sidebar-foreground shadow-xl lg:hidden"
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
            aria-label="Fermer la navigation"
          >
            <X className="h-6 w-6" />
          </button>
        </div>
        <nav className="min-h-0 flex-1 overflow-y-auto px-3 py-4 space-y-1" aria-label="Navigation principale mobile">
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
            aria-label="Déconnexion"
            className="sidebar-item mb-4 min-h-11 w-full hover:bg-destructive/15 hover:text-red-100"
          >
            <LogOut className="h-5 w-5 shrink-0" />
            <span>Déconnexion</span>
          </button>
          <div className="flex items-center gap-3 rounded-lg border border-sidebar-border bg-sidebar-accent/70 p-3">
            <div className="flex h-10 w-10 shrink-0 items-center justify-center rounded-md bg-white/10 text-sidebar-foreground shadow-sm">
              <User className="h-5 w-5" />
            </div>
            <div className="flex-1 min-w-0">
              {sellerName ? (
                <p className="truncate text-sm font-semibold text-sidebar-foreground">{sellerName}</p>
              ) : (
                <p className="truncate text-sm font-semibold opacity-0" aria-hidden="true">Placeholder</p>
              )}
              <p className={`text-xs font-semibold ${sellerPlan === 'PRO' ? 'text-emerald-400' : sellerPlan === 'STARTER' ? 'text-or' : 'text-muted-foreground'}`}>
                {sellerPlan === 'PRO' ? 'Membre Pro' : sellerPlan === 'STARTER' ? 'Membre Starter' : 'Membre Gratuit'}
              </p>
            </div>
          </div>
        </div>
      </aside>

      <div
        className="flex-1 flex flex-col min-w-0 overflow-hidden"
        ref={(node) => { if (node) node.inert = isMobileMenuOpen; }}
      >
        <header className="z-30 flex h-14 shrink-0 items-center justify-between border-b border-border bg-card px-4 lg:px-6">
          <div className="flex items-center gap-4">
            <button
              ref={mobileNavigationOpenerRef}
              onClick={() => setIsMobileMenuOpen(true)}
              className="flex h-11 w-11 shrink-0 items-center justify-center rounded-lg text-muted-foreground hover:text-foreground lg:hidden"
              aria-label="Ouvrir la navigation"
              aria-controls="mobile-navigation"
              aria-expanded={isMobileMenuOpen}
            >
              <Menu className="h-6 w-6" />
            </button>
            <span className="text-sm font-medium text-muted-foreground">Espace marchand <span aria-hidden="true" className="mx-2 text-border">/</span> <span className="text-foreground">{navItems.find(item => item.href === (segment ? `/dashboard/${segment}` : "/dashboard"))?.label}</span></span>
          </div>

          <div className="flex items-center gap-2 sm:gap-4">
            <Link href="/dashboard/settings" className="flex items-center gap-3 pl-2 group cursor-pointer">
              <div className="hidden sm:block text-right">
                {sellerName ? (
                  <p className="text-sm font-semibold text-foreground transition-colors group-hover:text-primaire">{sellerName}</p>
                ) : (
                  <p className="text-sm font-semibold opacity-0" aria-hidden="true">Placeholder</p>
                )}
                <p className="text-xs text-muted-foreground">Votre boutique</p>
              </div>
              <div className="flex h-10 w-10 items-center justify-center rounded-xl border border-bordure bg-surface text-primaire shadow-sm transition-transform group-hover:scale-105">
                <User className="h-5 w-5" />
              </div>
            </Link>
          </div>
        </header>

        <main id="dashboard-main" tabIndex={-1} className="custom-scrollbar relative flex-1 overflow-y-auto bg-background focus:outline-none">
          {children}
        </main>
      </div>
    </div>
  );
}
