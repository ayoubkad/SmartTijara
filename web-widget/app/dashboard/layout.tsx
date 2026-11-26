'use client';

import React from 'react';
import { CommandPalette } from '@/components/CommandPalette';
import { WhatsAppDegradedMode } from '@/components/WhatsAppDegradedMode';
import { useDashboardShell } from './hooks/useDashboardShell';
import { DashboardSidebar, MobileBottomNav } from './components/DashboardSidebar';
import { DashboardMobileDrawer } from './components/DashboardMobileDrawer';
import { DashboardShellHeader } from './components/DashboardShellHeader';

export default function DashboardLayout({ children }: { children: React.ReactNode }) {
  const shell = useDashboardShell();
  const dir = shell.locale === 'ar' ? 'rtl' : 'ltr';

  if (!shell.onboardingChecked) {
    return (
      <div lang={shell.locale} dir={dir} className="flex min-h-screen items-center justify-center bg-background text-muted-foreground">
        <p className="text-sm font-medium">{shell.t('navigation.loading')}</p>
      </div>
    );
  }

  return (
    <div
      lang={shell.locale}
      dir={dir}
      data-sidebar={shell.isCollapsed ? 'collapsed' : 'expanded'}
      className="commerce-app flex h-dvh min-h-0 overflow-hidden bg-background text-foreground"
    >
      <a href="#dashboard-main" className="skip-link">{shell.t('navigation.skip')}</a>

      <DashboardSidebar
        isCollapsed={shell.isCollapsed}
        sellerName={shell.sellerName}
        sellerPlan={shell.sellerPlan}
        workspaceGroup={shell.workspaceGroup}
        systemGroup={shell.systemGroup}
        isRouteActive={shell.isRouteActive}
        onToggleCollapse={shell.toggleSidebar}
        onLogout={shell.handleLogout}
      />

      <DashboardMobileDrawer
        isOpen={shell.isMobileMenuOpen}
        mobileNavigationRef={shell.mobileNavigationRef}
        sellerName={shell.sellerName}
        sellerPlan={shell.sellerPlan}
        workspaceGroup={shell.workspaceGroup}
        systemGroup={shell.systemGroup}
        isRouteActive={shell.isRouteActive}
        onClose={() => shell.setIsMobileMenuOpen(false)}
        onLogout={shell.handleLogout}
      />

      <div
        className="flex-1 flex flex-col min-w-0 min-h-0 overflow-hidden"
        style={{ '--shell-header-height': 'calc(56px + var(--whatsapp-banner-height, 0px))' } as React.CSSProperties}
        ref={(node) => { if (node) node.inert = shell.isMobileMenuOpen; }}
      >
        <DashboardShellHeader
          segment={shell.segment}
          isConversationWorkspace={shell.isConversationWorkspace}
          isCollapsed={shell.isCollapsed}
          isMobileMenuOpen={shell.isMobileMenuOpen}
          mobileNavigationOpenerRef={shell.mobileNavigationOpenerRef}
          allNavItems={shell.allNavItems}
          attentionCount={shell.attentionCount}
          requiresAttentionCount={shell.requiresAttentionCount}
          hotLeadsCount={shell.hotLeadsCount}
          notifications={shell.notifications}
          unreadNotificationCount={shell.unreadNotificationCount}
          totalActiveNotifications={shell.totalActiveNotifications}
          isNotificationsLoading={shell.isNotificationsLoading}
          isNotificationsOpen={shell.isNotificationsOpen}
          isAccountOpen={shell.isAccountOpen}
          notificationsRef={shell.notificationsRef}
          accountMenuRef={shell.accountMenuRef}
          sellerName={shell.sellerName}
          sellerPlan={shell.sellerPlan}
          onOpenMobileMenu={() => shell.setIsMobileMenuOpen(true)}
          onToggleSidebar={shell.toggleSidebar}
          onOpenCommand={() => shell.setIsCommandOpen(true)}
          onToggleNotifications={shell.toggleNotifications}
          onCloseNotifications={() => shell.setIsNotificationsOpen(false)}
          onSelectNotification={shell.handleSelectNotification}
          onMarkNotificationRead={(id) => { void shell.markAsRead(id); }}
          onMarkAllNotificationsRead={() => { void shell.markAllAsRead(); }}
          onToggleAccount={shell.toggleAccount}
          onCloseAccount={() => shell.setIsAccountOpen(false)}
          onLogout={shell.handleLogout}
        />

        <WhatsAppDegradedMode />

        <main
          id="dashboard-main"
          tabIndex={-1}
          className={`custom-scrollbar relative flex-1 min-h-0 bg-background focus:outline-none ${
            shell.isConversationWorkspace ? 'flex flex-col overflow-hidden pb-0' : 'overflow-y-auto overflow-x-hidden pb-6 lg:pb-10'
          }`}
        >
          <div className={shell.isConversationWorkspace ? 'flex flex-1 flex-col min-h-0' : 'animate-page-enter'}>
            {children}
          </div>
        </main>

        {!shell.isConversationWorkspace && (
          <MobileBottomNav items={shell.allNavItems} isRouteActive={shell.isRouteActive} />
        )}
      </div>

      <CommandPalette open={shell.isCommandOpen} onClose={() => shell.setIsCommandOpen(false)} />
    </div>
  );
}
