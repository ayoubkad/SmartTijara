'use client';

import type React from 'react';
import { useCallback, useEffect, useRef, useState } from 'react';
import { useRouter, useSelectedLayoutSegment } from 'next/navigation';
import {
  Bot,
  LayoutDashboard,
  MessageSquare,
  Package,
  Settings,
  ShoppingBag,
} from 'lucide-react';
import { authStorage, type ProfileResponse, type SellerNotificationDTO, type SessionSnapshot } from '@/lib/api';
import {
  fetchSellerProfile,
  getCachedSellerProfile,
  PROFILE_REFRESH_EVENT,
  type ProfileRefreshDetail,
} from '@/lib/sellerProfile';
import { useAuthSession } from '@/hooks/useAuthSession';
import { useWhatsAppEventStream } from '@/hooks/useWhatsAppEventStream';
import { useDashboardOverview, useDashboardRealtime } from '@/hooks/useDashboardOverview';
import { useSellerNotifications } from '@/hooks/useSellerNotifications';
import { resolveNotificationTargetUrl } from '@/lib/notificationPresentation';
import { useDialogFocus } from '@/hooks/useDialogFocus';
import { toastError } from '@/lib/appToast';
import { useI18n } from '@/lib/i18n';

const SIDEBAR_COLLAPSED_KEY = 'smarttijara_sidebar_collapsed';

export interface DashboardNavItem {
  icon: React.ElementType;
  label: string;
  href: string;
  badgeCount?: number;
}

function readStoredSidebarCollapsed(): boolean {
  if (typeof window === 'undefined') return false;
  try {
    return localStorage.getItem(SIDEBAR_COLLAPSED_KEY) === 'true';
  } catch {
    return false;
  }
}

function isCommandShortcutEvent(event: KeyboardEvent): boolean {
  if (!event.metaKey && !event.ctrlKey) return false;
  return event.key.toLowerCase() === 'k';
}

function useSidebarCollapsedState() {
  const [isCollapsed, setIsCollapsed] = useState<boolean>(readStoredSidebarCollapsed);

  useEffect(() => {
    const saved = readStoredSidebarCollapsed();
    if (saved) setIsCollapsed(saved);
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

  return { isCollapsed, toggleSidebar };
}

function useCommandPaletteShortcut() {
  const [isCommandOpen, setIsCommandOpen] = useState(false);

  useEffect(() => {
    const onGlobalKeyDown = (event: KeyboardEvent) => {
      if (isCommandShortcutEvent(event)) {
        event.preventDefault();
        setIsCommandOpen((prev) => !prev);
      }
    };
    window.addEventListener('keydown', onGlobalKeyDown);
    return () => window.removeEventListener('keydown', onGlobalKeyDown);
  }, []);

  return { isCommandOpen, setIsCommandOpen };
}

function isOutsideContainerClick(ref: React.RefObject<HTMLDivElement>, target: Node, isOpen: boolean): boolean {
  if (!isOpen || !ref.current) return false;
  return !ref.current.contains(target);
}

function useHeaderDropdowns(segment: string | null) {
  const [isNotificationsOpen, setIsNotificationsOpen] = useState(false);
  const [isAccountOpen, setIsAccountOpen] = useState(false);
  const notificationsRef = useRef<HTMLDivElement>(null);
  const accountMenuRef = useRef<HTMLDivElement>(null);

  useEffect(() => {
    setIsNotificationsOpen(false);
    setIsAccountOpen(false);
  }, [segment]);

  useEffect(() => {
    if (!isNotificationsOpen && !isAccountOpen) return;
    const onPointerDown = (event: MouseEvent) => {
      const target = event.target as Node;
      if (isOutsideContainerClick(notificationsRef, target, isNotificationsOpen)) setIsNotificationsOpen(false);
      if (isOutsideContainerClick(accountMenuRef, target, isAccountOpen)) setIsAccountOpen(false);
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

  const toggleNotifications = useCallback(() => {
    setIsNotificationsOpen((prev) => !prev);
    setIsAccountOpen(false);
  }, []);

  const toggleAccount = useCallback(() => {
    setIsAccountOpen((prev) => !prev);
    setIsNotificationsOpen(false);
  }, []);

  return {
    isNotificationsOpen, setIsNotificationsOpen, isAccountOpen, setIsAccountOpen,
    notificationsRef, accountMenuRef, toggleNotifications, toggleAccount,
  };
}

function restoreOpenerFocus(opener: HTMLButtonElement | null) {
  if (opener?.isConnected && opener.getClientRects().length > 0) {
    opener.focus();
  }
}

function findFocusableDrawerCloseButton(drawer: HTMLElement | null): HTMLButtonElement | null {
  if (!drawer) return null;
  const closeButton = drawer.querySelector<HTMLButtonElement>('button');
  if (!closeButton || drawer.contains(document.activeElement)) return null;
  return closeButton;
}

function useDrawerFocusTrap(params: {
  isMobileMenuOpen: boolean;
  setIsMobileMenuOpen: (open: boolean) => void;
  mobileNavigationRef: React.RefObject<HTMLElement>;
  mobileNavigationOpenerRef: React.RefObject<HTMLButtonElement>;
}) {
  const { isMobileMenuOpen, setIsMobileMenuOpen, mobileNavigationRef, mobileNavigationOpenerRef } = params;
  useDialogFocus('mobile-navigation-title', isMobileMenuOpen);

  useEffect(() => {
    if (!isMobileMenuOpen) return;
    const opener = mobileNavigationOpenerRef.current;
    let focusFrame = 0;
    const focusVisibleDrawer = () => {
      const closeButton = findFocusableDrawerCloseButton(mobileNavigationRef.current);
      if (!closeButton) return;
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
      restoreOpenerFocus(opener);
    };
  }, [isMobileMenuOpen, setIsMobileMenuOpen, mobileNavigationRef, mobileNavigationOpenerRef]);
}

function useMobileDrawerState() {
  const [isMobileMenuOpen, setIsMobileMenuOpen] = useState(false);
  const mobileNavigationRef = useRef<HTMLElement>(null);
  const mobileNavigationOpenerRef = useRef<HTMLButtonElement>(null);
  const previousMobileMenuOpenRef = useRef(false);

  useDrawerFocusTrap({ isMobileMenuOpen, setIsMobileMenuOpen, mobileNavigationRef, mobileNavigationOpenerRef });

  useEffect(() => {
    const desktop = window.matchMedia('(min-width: 1024px)');
    const closeOnDesktop = () => { if (desktop.matches) setIsMobileMenuOpen(false); };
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

  return { isMobileMenuOpen, setIsMobileMenuOpen, mobileNavigationRef, mobileNavigationOpenerRef };
}

function extractVerifiedProfileRefresh(event: Event): ProfileResponse | null {
  const detail = (event as CustomEvent<ProfileRefreshDetail>).detail;
  if (!detail?.profile) return null;
  if (detail.generation !== authStorage.getGeneration() || detail.sellerId !== authStorage.getSellerId()) return null;
  return detail.profile;
}

function applyCachedProfileSnapshot(
  applyProfile: (profile: ProfileResponse) => void,
  setOnboardingChecked: (checked: boolean) => void,
): void {
  const cached = getCachedSellerProfile();
  if (cached && !cached.phoneCompletionRequired) {
    applyProfile(cached);
    return;
  }
  if (!cached) {
    setOnboardingChecked(true);
  }
}

function handleProfileVerificationResponse(ctx: {
  profile: ProfileResponse | null;
  session: SessionSnapshot;
  isActive: () => boolean;
  applyProfile: (profile: ProfileResponse) => void;
  router: ReturnType<typeof useRouter>;
}): void {
  if (!ctx.isActive() || !authStorage.isCurrentSession(ctx.session)) return;
  if (ctx.profile) ctx.applyProfile(ctx.profile);
  else ctx.router.replace('/auth/login');
}

function handleProfileVerificationError(ctx: {
  session: SessionSnapshot;
  isActive: () => boolean;
  setOnboardingChecked: (checked: boolean) => void;
}): void {
  if (ctx.isActive() && authStorage.isCurrentSession(ctx.session)) {
    ctx.setOnboardingChecked(true);
  }
}

function useInitialProfileAuthCheck(params: {
  session: SessionSnapshot;
  mounted: boolean;
  router: ReturnType<typeof useRouter>;
  applyProfile: (profile: ProfileResponse) => void;
  setOnboardingChecked: (checked: boolean) => void;
}) {
  const { session, mounted, router, applyProfile, setOnboardingChecked } = params;
  useEffect(() => {
    if (!mounted) return;
    if (!session.sellerId) {
      setOnboardingChecked(false);
      router.replace('/auth/login');
      return;
    }
    let active = true;
    const isActive = () => active;
    applyCachedProfileSnapshot(applyProfile, setOnboardingChecked);
    void fetchSellerProfile(false)
      .then((profile) => handleProfileVerificationResponse({ profile, session, isActive, applyProfile, router }))
      .catch(() => handleProfileVerificationError({ session, isActive, setOnboardingChecked }));
    return () => { active = false; };
    // Depend on primitive session identity fields so metadata refreshes never unmount the shell.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [mounted, session.token, session.sellerId, session.generation, applyProfile, router, setOnboardingChecked]);
}

function useProfileSyncListeners(
  mounted: boolean,
  applyProfile: (profile: ProfileResponse) => void,
  setSellerName: (name: string | null) => void,
) {
  useEffect(() => {
    if (!mounted) return;
    const onProfileRefresh = (event: Event) => {
      const profile = extractVerifiedProfileRefresh(event);
      if (profile) applyProfile(profile);
    };
    window.addEventListener(PROFILE_REFRESH_EVENT, onProfileRefresh);
    return () => window.removeEventListener(PROFILE_REFRESH_EVENT, onProfileRefresh);
  }, [mounted, applyProfile]);

  useEffect(() => {
    const updateName = () => setSellerName(localStorage.getItem('seller_name'));
    updateName();
    window.addEventListener('storage', updateName);
    window.addEventListener('profileUpdate', updateName);
    return () => {
      window.removeEventListener('storage', updateName);
      window.removeEventListener('profileUpdate', updateName);
    };
  }, [setSellerName]);
}

function useSellerSessionVerification(
  session: SessionSnapshot,
  mounted: boolean,
  router: ReturnType<typeof useRouter>,
) {
  const [sellerName, setSellerName] = useState<string | null>(() => getCachedSellerProfile()?.name ?? null);
  const [sellerPlan, setSellerPlan] = useState<'FREE' | 'STARTER' | 'PRO'>(() => getCachedSellerProfile()?.plan ?? 'FREE');
  const [onboardingChecked, setOnboardingChecked] = useState(false);

  const applyProfile = useCallback((profile: ProfileResponse) => {
    if (profile.phoneCompletionRequired) {
      router.replace('/auth/phone');
      return;
    }
    if (profile.name) setSellerName(profile.name);
    if (profile.plan) setSellerPlan(profile.plan);
    setOnboardingChecked(true);
  }, [router]);

  useInitialProfileAuthCheck({ session, mounted, router, applyProfile, setOnboardingChecked });
  useProfileSyncListeners(mounted, applyProfile, setSellerName);

  return { sellerName, sellerPlan, onboardingChecked };
}

function buildNavGroups(t: ReturnType<typeof useI18n>['t'], customerBadgeCount: number) {
  const workspaceGroup: DashboardNavItem[] = [
    { icon: LayoutDashboard, label: t('navigation.dashboard'), href: '/dashboard' },
    { icon: MessageSquare, label: t('navigation.customers'), href: '/dashboard/customers', badgeCount: customerBadgeCount > 0 ? customerBadgeCount : undefined },
    { icon: ShoppingBag, label: t('navigation.orders'), href: '/dashboard/orders' },
    { icon: Package, label: t('navigation.products'), href: '/dashboard/products' },
  ];
  const systemGroup: DashboardNavItem[] = [
    { icon: Bot, label: t('navigation.agent'), href: '/dashboard/personalization' },
    { icon: Settings, label: t('navigation.settings'), href: '/dashboard/settings' },
  ];
  return { workspaceGroup, systemGroup, allNavItems: [...workspaceGroup, ...systemGroup] };
}

function useDashboardScrollReset(segment: string | null) {
  const previousSegmentRef = useRef<string | null | undefined>(segment);
  useEffect(() => {
    if (previousSegmentRef.current !== segment) {
      previousSegmentRef.current = segment;
      document.getElementById('dashboard-main')?.scrollTo(0, 0);
    }
  }, [segment]);
}

function extractAttentionMetrics(overview: ReturnType<typeof useDashboardOverview>['dashboardOverview']) {
  const requiresAttentionCount = overview?.metrics?.requires_attention_count ?? 0;
  const hotLeadsCount = overview?.metrics?.hot_leads_count ?? 0;
  return {
    requiresAttentionCount,
    hotLeadsCount,
    attentionCount: requiresAttentionCount + hotLeadsCount,
  };
}

function useLogoutHandler(router: ReturnType<typeof useRouter>) {
  return useCallback(() => {
    import('@/lib/api')
      .then(async ({ default: api, authStorage: storage }) => {
        await api.post('/api/auth/logout');
        storage.clearSession();
        router.replace('/auth/login');
      })
      .catch(() => toastError('navigation.logoutError'));
  }, [router]);
}

function useRouteActiveMatcher(opts: { mounted: boolean; segment: string | null }) {
  return useCallback((href: string) => {
    if (!opts.mounted) return false;
    const itemSegment = href === '/dashboard' ? null : href.replace('/dashboard/', '');
    return itemSegment === null ? opts.segment === null : opts.segment === itemSegment;
  }, [opts.mounted, opts.segment]);
}

export function useDashboardShell() {
  const { t, locale, formatNumber } = useI18n();
  const router = useRouter();
  const segment = useSelectedLayoutSegment();
  const [mounted, setMounted] = useState(false);

  const session = useAuthSession();
  useWhatsAppEventStream();
  useDashboardRealtime(session.sellerId, session.generation);
  const { dashboardOverview } = useDashboardOverview();

  useEffect(() => { setMounted(true); }, []);
  useDashboardScrollReset(segment);

  const sidebar = useSidebarCollapsedState();
  const command = useCommandPaletteShortcut();
  const dropdowns = useHeaderDropdowns(segment);
  const drawer = useMobileDrawerState();
  const profile = useSellerSessionVerification(session, mounted, router);
  const handleLogout = useLogoutHandler(router);
  const navigateToTarget = useCallback((href: string) => {
    router.push(href);
    if (typeof window !== 'undefined') {
      window.setTimeout(() => {
        window.dispatchEvent(new Event('smarttijara:query-sync'));
      }, 60);
    }
  }, [router]);
  const sellerNotifications = useSellerNotifications(navigateToTarget);
  const handleSelectNotification = useCallback((item: SellerNotificationDTO) => {
    dropdowns.setIsNotificationsOpen(false);
    if (!item.isRead) {
      void sellerNotifications.markAsRead(item.id);
    }
    navigateToTarget(resolveNotificationTargetUrl(item));
  }, [dropdowns, sellerNotifications, navigateToTarget]);
  const metrics = extractAttentionMetrics(dashboardOverview);
  const unreadEscalations = sellerNotifications.notifications.filter(
    (n) => !n.isRead && n.type === 'URGENT_ESCALATION',
  ).length;
  const customerBadgeCount = Math.max(metrics.attentionCount, unreadEscalations);
  const totalActiveNotifications = (sellerNotifications.unreadNotificationCount ?? 0) + metrics.attentionCount;
  const hasActiveNotifications = totalActiveNotifications > 0;
  const navGroups = buildNavGroups(t, customerBadgeCount);
  const isRouteActive = useRouteActiveMatcher({ mounted, segment });

  return {
    t, locale, formatNumber, segment, isConversationWorkspace: segment === 'customers',
    ...navGroups, ...metrics, ...sellerNotifications,
    customerBadgeCount, totalActiveNotifications, hasActiveNotifications,
    handleSelectNotification,
    isRouteActive, handleLogout,
    ...sidebar, ...command, ...dropdowns, ...drawer, ...profile,
  };
}
