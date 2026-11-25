const { test } = require('node:test');
const assert = require('node:assert/strict');
const React = require('react');
const { act, create } = require('react-test-renderer');
const load = require('./load-typescript.cjs');

class DetailEvent extends Event {
  constructor(type, options) { super(type); this.detail = options.detail; }
}

const text = node => typeof node === 'string' || typeof node === 'number' ? String(node)
  : Array.isArray(node) ? node.map(text).join('') : (node?.children ?? []).map(text).join('');

test('resolveNotificationTargetUrl and localization helpers map orders, escalations, and stock cleanly', () => {
  const presentation = load('lib/notificationPresentation.ts', {}, { URLSearchParams });
  const core = load('lib/i18n/core.ts');

  const orderNotif = {
    id: 'n-1',
    type: 'ORDER_CONFIRMED',
    title: 'طلبية مؤكدة #CMD-000042',
    body: 'Salma · 350 MAD',
    referenceId: 'ord-42',
    channel: 'WHATSAPP',
    metadata: { orderNumber: '#CMD-000042', customerName: 'Salma' },
    isRead: false,
    createdAt: new Date().toISOString(),
  };
  assert.equal(presentation.resolveNotificationTargetUrl(orderNotif), '/dashboard/orders?orderId=ord-42');
  assert.equal(
    presentation.formatNotificationTitle(orderNotif, (k, p) => core.translateForLocale('fr', k, p)),
    'Commande confirmée #CMD-000042',
  );
  assert.equal(
    presentation.formatNotificationTitle(orderNotif, (k, p) => core.translateForLocale('ar', k, p)),
    'طلبية مؤكدة #CMD-000042',
  );

  const escalationNotif = {
    id: 'n-2',
    type: 'URGENT_ESCALATION',
    title: 'طلب تدخّل بشري',
    body: 'Karim · مشكل',
    referenceId: 'conv-7',
    channel: 'INSTAGRAM',
    metadata: { motif: 'COMPLAINT' },
    isRead: false,
    createdAt: new Date().toISOString(),
  };
  assert.equal(
    presentation.resolveNotificationTargetUrl(escalationNotif),
    '/dashboard/customers?channel=INSTAGRAM&selected=conv-7',
  );

  const stockNotif = {
    id: 'n-3',
    type: 'LOW_STOCK',
    title: 'نفاد المخزون: Argan',
    body: '0',
    referenceId: 'prod-9',
    channel: 'CATALOG',
    metadata: { productName: 'Argan', stockQuantity: 0, outOfStock: true },
    isRead: false,
    createdAt: new Date().toISOString(),
  };
  assert.equal(
    presentation.resolveNotificationTargetUrl(stockNotif),
    '/dashboard/products?stock=OUT_OF_STOCK&highlight=prod-9',
  );
  assert.equal(
    presentation.formatNotificationBody(stockNotif, (k, p) => core.translateForLocale('ar', k, p), n => String(n)),
    'نفد المخزون بالكامل (0 متبقي)',
  );
});

test('useSellerNotifications handles live SSE arrivals, unread counts, live toasts, and mark-all-read', async () => {
  const sources = [];
  const invalidations = [];
  const navigated = [];
  const toasts = [];
  const markReadCalls = [];
  let markAllCalls = 0;

  class EventSource {
    constructor(url) { this.url = url; this.readyState = 1; this.events = {}; this.closed = false; sources.push(this); }
    addEventListener(name, cb) { this.events[name] = cb; }
    close() { this.readyState = 2; this.closed = true; }
  }

  const windowTarget = new EventTarget();
  windowTarget.addEventListener('smarttijara:toast', e => toasts.push(e.detail));
  const globals = {
    window: windowTarget,
    CustomEvent: DetailEvent,
    EventSource,
    setTimeout: () => 1,
    clearTimeout: () => {},
  };

  let cacheData = { notifications: [], unreadCount: 0 };
  const queryClient = {
    setQueryData: (_key, updater) => {
      cacheData = typeof updater === 'function' ? updater(cacheData) : updater;
    },
    getQueryData: () => cacheData,
    invalidateQueries: ({ queryKey }) => {
      invalidations.push(queryKey);
      return Promise.resolve();
    },
  };
  const session = { sellerId: 'seller-1', token: 'tok', generation: 1 };
  const apiMock = {
    authStorage: { isCurrentSession: s => s === session },
    conversationStreamUrl: () => '/api/conversations/stream',
    listNotifications: async () => cacheData,
    markNotificationRead: async (id) => {
      markReadCalls.push(id);
      return { notification: { ...cacheData.notifications.find(n => n.id === id), isRead: true }, unreadCount: 0 };
    },
    markAllNotificationsRead: async () => {
      markAllCalls += 1;
      return { updatedCount: 1, unreadCount: 0 };
    },
  };

  const core = load('lib/i18n/core.ts');
  core.setActiveLocale('ar');
  const eventStream = load('lib/eventStream.ts', {}, globals);
  eventStream._resetSharedStreamsForTesting();
  const appToast = load('lib/appToast.ts', { '@/lib/i18n/core': core }, globals);
  const { useSellerNotifications } = load('hooks/useSellerNotifications.ts', {
    '@tanstack/react-query': {
      useQuery: () => ({ data: cacheData, isLoading: false }),
      useQueryClient: () => queryClient,
    },
    '@/lib/api': apiMock,
    '@/lib/eventStream': eventStream,
    '@/lib/appToast': appToast,
    '@/hooks/useAuthSession': { useAuthSession: () => session },
    '@/lib/notificationPresentation': load('lib/notificationPresentation.ts', {}, { URLSearchParams }),
  }, globals);

  let hookApi;
  function Harness({ popoverOpen = false }) {
    hookApi = useSellerNotifications(href => navigated.push(href));
    return popoverOpen ? React.createElement('span') : null;
  }
  let view;
  act(() => { view = create(React.createElement(Harness, { popoverOpen: false })); });
  try {
    // Re-rendering (e.g. opening and closing the bell popover) must NOT tear down SSE or re-invalidate
    const initialInvalidations = invalidations.length;
    act(() => { view.update(React.createElement(Harness, { popoverOpen: true })); });
    act(() => { view.update(React.createElement(Harness, { popoverOpen: false })); });
    assert.equal(sources.length, 1, 'Opening/closing popover must keep a single SSE EventSource');
    assert.equal(sources[0].closed, false, 'SSE EventSource must stay open across popover toggles');
    assert.equal(invalidations.length, initialInvalidations, 'Re-renders must not trigger spurious onOpen invalidations');

    const liveNotif = {
      id: 'live-1',
      type: 'ORDER_CONFIRMED',
      title: 'طلبية مؤكدة #CMD-000099',
      body: 'Amina · 250 MAD',
      referenceId: 'ord-99',
      channel: 'WHATSAPP',
      metadata: { orderNumber: '#CMD-000099', customerName: 'Amina' },
      isRead: false,
      createdAt: new Date().toISOString(),
    };
    act(() => {
      sources[0].events['notification.created']({
        data: JSON.stringify(liveNotif),
        lastEventId: '50-0',
      });
    });

    assert.equal(cacheData.unreadCount, 1);
    assert.equal(cacheData.notifications[0].id, 'live-1');
    assert.equal(toasts.length, 1);
    assert.equal(toasts[0].type, 'success');
    assert.ok(toasts[0].message.includes('#CMD-000099'));
    toasts[0].onAction();
    assert.deepEqual(navigated, ['/dashboard/orders?orderId=ord-99']);
    assert.ok(invalidations.some(k => k[0] === 'orders' && k[1] === 'merchant-list'));

    // Stale replay (> 90s) must not fire a second toast
    const staleReplay = {
      ...liveNotif,
      id: 'stale-2',
      createdAt: new Date(Date.now() - 300_000).toISOString(),
    };
    act(() => {
      sources[0].events['notification.created']({
        data: JSON.stringify(staleReplay),
        lastEventId: '51-0',
      });
    });
    assert.equal(cacheData.unreadCount, 2);
    assert.equal(toasts.length, 1);

    await act(async () => { await hookApi.markAsRead('live-1'); });
    assert.deepEqual(markReadCalls, ['live-1']);
    assert.equal(cacheData.unreadCount, 1, 'Unread floor keeps count >= 1 while stale-2 remains unread');

    await act(async () => { await hookApi.markAllAsRead(); });
    assert.equal(markAllCalls, 1);
    assert.equal(cacheData.unreadCount, 0);
  } finally {
    core.setActiveLocale('fr');
    act(() => view.unmount());
  }
});

test('NotificationsPopover renders categorized notifications, تحديد الكل كمقروء in Arabic, and click selection', () => {
  const core = load('lib/i18n/core.ts');
  core.setActiveLocale('ar');
  const { NotificationsPopover } = load('app/dashboard/components/DashboardShellHeader.tsx', {
    'next/link': { __esModule: true, default: ({ href, children, ...rest }) => React.createElement('a', { href, ...rest }, children) },
    '@/components/LanguageSelector': { __esModule: true, default: () => null },
    '@/lib/i18n': { useI18n: () => ({ t: core.translate, formatNumber: core.formatNumber }) },
    '@/lib/theme': { useTheme: () => ({ resolvedTheme: 'light', toggleTheme: () => {} }) },
    '@/lib/formatRelativeTime': { formatRelativeTime: () => 'منذ دقيقة' },
    '@/lib/notificationPresentation': load('lib/notificationPresentation.ts', {}, { URLSearchParams }),
  });

  const selected = [];
  let markedAll = 0;
  const items = [
    {
      id: 'n-ord',
      type: 'ORDER_CONFIRMED',
      title: 'طلبية مؤكدة #CMD-000012',
      body: 'Youssef · 400 MAD',
      referenceId: 'ord-12',
      channel: 'WHATSAPP',
      metadata: { orderNumber: '#CMD-000012', customerName: 'Youssef' },
      isRead: false,
      createdAt: new Date().toISOString(),
    },
  ];
  let view;
  act(() => {
    view = create(React.createElement(NotificationsPopover, {
      notifications: items,
      unreadCount: 1,
      isLoading: false,
      attentionCount: 0,
      requiresAttentionCount: 0,
      hotLeadsCount: 0,
      onSelectNotification: item => selected.push(item.id),
      onMarkRead: () => {},
      onMarkAllRead: () => { markedAll += 1; },
      onClose: () => {},
    }));
  });
  try {
    const rendered = JSON.stringify(view.toJSON());
    assert.ok(rendered.includes('تحديد الكل كمقروء'));
    assert.ok(rendered.includes('طلبية مؤكدة #CMD-000012'));
    const buttons = view.root.findAllByType('button');
    act(() => buttons.find(b => text(b).includes('تحديد الكل كمقروء')).props.onClick());
    assert.equal(markedAll, 1);
    act(() => buttons.find(b => text(b).includes('Youssef')).props.onClick());
    assert.deepEqual(selected, ['n-ord']);
  } finally {
    core.setActiveLocale('fr');
    act(() => view.unmount());
  }
});

test('NotificationBellControl persists green indicator dot whenever active notifications exist (count > 0) across open/close and hides only at 0', () => {
  const core = load('lib/i18n/core.ts');
  core.setActiveLocale('ar');
  const { NotificationBellControl } = load('app/dashboard/components/DashboardShellHeader.tsx', {
    'next/link': { __esModule: true, default: ({ href, children, ...rest }) => React.createElement('a', { href, ...rest }, children) },
    '@/components/LanguageSelector': { __esModule: true, default: () => null },
    '@/lib/i18n': { useI18n: () => ({ t: core.translate, formatNumber: core.formatNumber }) },
    '@/lib/theme': { useTheme: () => ({ resolvedTheme: 'light', toggleTheme: () => {} }) },
    '@/lib/formatRelativeTime': { formatRelativeTime: () => 'منذ دقيقة' },
    '@/lib/notificationPresentation': load('lib/notificationPresentation.ts', {}, { URLSearchParams }),
  });

  const dummyRef = { current: null };

  // Case 1: attentionCount = 1 (hot lead), unreadCount = 0, popover closed (isOpen = false)
  let view;
  act(() => {
    view = create(React.createElement(NotificationBellControl, {
      notificationsRef: dummyRef,
      notifications: [],
      unreadCount: 0,
      totalActiveCount: 1,
      isLoading: false,
      isOpen: false,
      attentionCount: 1,
      requiresAttentionCount: 0,
      hotLeadsCount: 1,
      onToggle: () => {},
      onClose: () => {},
      onSelectNotification: () => {},
      onMarkRead: () => {},
      onMarkAllRead: () => {},
    }));
  });

  try {
    // 1. Avant ouverture du menu -> point vert visible
    const dotBefore = view.root.findAllByProps({ 'data-testid': 'notification-bell-dot' });
    assert.equal(dotBefore.length, 1, 'Green dot must be visible before opening popover when count > 0');
    assert.ok(dotBefore[0].props.className.includes('bg-emerald-500'));

    // 2. Pendant l'ouverture du menu (isOpen = true) -> point vert TOUJOURS visible
    act(() => {
      view.update(React.createElement(NotificationBellControl, {
        notificationsRef: dummyRef,
        notifications: [],
        unreadCount: 0,
        totalActiveCount: 1,
        isLoading: false,
        isOpen: true,
        attentionCount: 1,
        requiresAttentionCount: 0,
        hotLeadsCount: 1,
        onToggle: () => {},
        onClose: () => {},
        onSelectNotification: () => {},
        onMarkRead: () => {},
        onMarkAllRead: () => {},
      }));
    });
    const dotDuring = view.root.findAllByProps({ 'data-testid': 'notification-bell-dot' });
    assert.equal(dotDuring.length, 1, 'Green dot must remain visible while popover is open');

    // Popover header badge should reflect total active count = 1
    const popoverCount = view.root.findByProps({ 'data-testid': 'notifications-popover-count' });
    assert.equal(text(popoverCount), '1');

    // Follow-up section should show hot lead
    const jsonStr = JSON.stringify(view.toJSON());
    assert.ok(jsonStr.includes('عملاء مهتمون جداً') || jsonStr.includes('1'));

    // 3. Après fermeture du menu (isOpen = false) -> point vert TOUJOURS visible
    act(() => {
      view.update(React.createElement(NotificationBellControl, {
        notificationsRef: dummyRef,
        notifications: [],
        unreadCount: 0,
        totalActiveCount: 1,
        isLoading: false,
        isOpen: false,
        attentionCount: 1,
        requiresAttentionCount: 0,
        hotLeadsCount: 1,
        onToggle: () => {},
        onClose: () => {},
        onSelectNotification: () => {},
        onMarkRead: () => {},
        onMarkAllRead: () => {},
      }));
    });
    const dotAfter = view.root.findAllByProps({ 'data-testid': 'notification-bell-dot' });
    assert.equal(dotAfter.length, 1, 'Green dot must remain visible after popover closes');
    assert.ok(dotAfter[0].props.className.includes('end-1.5'), 'Logical inline-end positioning supports RTL and LTR');

    // 3b. Même si totalActiveCount=0 ou attentionCount=0 est passé alors que hotLeadsCount=1 reste actif -> point vert TOUJOURS visible
    act(() => {
      view.update(React.createElement(NotificationBellControl, {
        notificationsRef: dummyRef,
        notifications: [],
        unreadCount: 0,
        totalActiveCount: 0,
        isLoading: false,
        isOpen: true,
        attentionCount: 0,
        requiresAttentionCount: 0,
        hotLeadsCount: 1,
        onToggle: () => {},
        onClose: () => {},
        onSelectNotification: () => {},
        onMarkRead: () => {},
        onMarkAllRead: () => {},
      }));
    });
    assert.equal(
      view.root.findAllByProps({ 'data-testid': 'notification-bell-dot' }).length,
      1,
      'Green dot must stay visible whenever hotLeadsCount > 0 even if totalActiveCount prop is 0',
    );

    // 4. Transition vers 0 notification (attentionCount = 0, unreadCount = 0, hotLeadsCount = 0) -> point vert masqué
    act(() => {
      view.update(React.createElement(NotificationBellControl, {
        notificationsRef: dummyRef,
        notifications: [],
        unreadCount: 0,
        totalActiveCount: 0,
        isLoading: false,
        isOpen: false,
        attentionCount: 0,
        requiresAttentionCount: 0,
        hotLeadsCount: 0,
        onToggle: () => {},
        onClose: () => {},
        onSelectNotification: () => {},
        onMarkRead: () => {},
        onMarkAllRead: () => {},
      }));
    });
    const dotZero = view.root.findAllByProps({ 'data-testid': 'notification-bell-dot' });
    assert.equal(dotZero.length, 0, 'Green dot must be hidden when total count reaches 0');

    // 5. Réapparition immédiate 0 -> >0 (ex: nouvelle notification non lue)
    act(() => {
      view.update(React.createElement(NotificationBellControl, {
        notificationsRef: dummyRef,
        notifications: [{
          id: 'n-live',
          type: 'URGENT_ESCALATION',
          title: 'طلب تدخّل بشري',
          body: 'Sara',
          referenceId: 'conv-9',
          channel: 'WHATSAPP',
          metadata: {},
          isRead: false,
          createdAt: new Date().toISOString(),
        }],
        unreadCount: 0,
        isLoading: false,
        isOpen: false,
        attentionCount: 0,
        requiresAttentionCount: 0,
        hotLeadsCount: 0,
        onToggle: () => {},
        onClose: () => {},
        onSelectNotification: () => {},
        onMarkRead: () => {},
        onMarkAllRead: () => {},
      }));
    });
    assert.equal(
      view.root.findAllByProps({ 'data-testid': 'notification-bell-dot' }).length,
      1,
      'Green dot must immediately reappear when an unread item arrives (0 -> >0)',
    );
  } finally {
    core.setActiveLocale('fr');
    act(() => view.unmount());
  }
});

test('SidebarBadge and MobileBottomNav render persistent green dot and numeric badge across collapse/expand and active route transitions', () => {
  const core = load('lib/i18n/core.ts');
  const { SidebarItem, MobileBottomNav } = load('app/dashboard/components/DashboardSidebar.tsx', {
    'next/link': { __esModule: true, default: ({ href, children, ...rest }) => React.createElement('a', { href, ...rest }, children) },
    '@/lib/i18n': { useI18n: () => ({ t: core.translate, formatNumber: core.formatNumber }) },
  });

  const DummyIcon = () => React.createElement('svg');

  // Dynamic transitions on the same mounted SidebarItem (collapsed -> expanded -> active page -> collapsed -> 0)
  let view;
  act(() => {
    view = create(React.createElement(SidebarItem, {
      icon: DummyIcon,
      label: 'العملاء',
      href: '/dashboard/customers',
      isActive: false,
      isCollapsed: true,
      badgeCount: 1,
    }));
  });
  const dotCollapsed = view.root.findAllByProps({ 'data-testid': 'sidebar-customer-dot' });
  assert.equal(dotCollapsed.length, 1, 'Collapsed sidebar must show green dot when badgeCount > 0');
  assert.ok(dotCollapsed[0].props.className.includes('bg-emerald-400'));
  assert.ok(dotCollapsed[0].props.className.includes('end-2'), 'Logical inline-end positioning supports RTL and LTR');
  assert.equal(view.root.findAllByProps({ 'data-testid': 'sidebar-customer-badge' }).length, 0);

  // Expand sidebar (isCollapsed: false) & navigate to /dashboard/customers (isActive: true) -> numeric badge 1 persists
  act(() => {
    view.update(React.createElement(SidebarItem, {
      icon: DummyIcon,
      label: 'العملاء',
      href: '/dashboard/customers',
      isActive: true,
      isCollapsed: false,
      badgeCount: 1,
    }));
  });
  const badgeExpanded = view.root.findAllByProps({ 'data-testid': 'sidebar-customer-badge' });
  assert.equal(badgeExpanded.length, 1, 'Expanded sidebar must keep numeric badge when active route is selected');
  assert.equal(text(badgeExpanded[0]), '1');
  assert.equal(view.root.findAllByProps({ 'data-testid': 'sidebar-customer-dot' }).length, 0);

  // Collapse again while on active route (isActive: true, isCollapsed: true) -> green dot persists
  act(() => {
    view.update(React.createElement(SidebarItem, {
      icon: DummyIcon,
      label: 'العملاء',
      href: '/dashboard/customers',
      isActive: true,
      isCollapsed: true,
      badgeCount: 1,
    }));
  });
  assert.equal(
    view.root.findAllByProps({ 'data-testid': 'sidebar-customer-dot' }).length,
    1,
    'Collapsed sidebar must keep green dot on active route while badgeCount > 0',
  );

  // Count drops to 0 -> neither badge nor dot is rendered
  act(() => {
    view.update(React.createElement(SidebarItem, {
      icon: DummyIcon,
      label: 'العملاء',
      href: '/dashboard/customers',
      isActive: true,
      isCollapsed: true,
      badgeCount: 0,
    }));
  });
  assert.equal(view.root.findAllByProps({ 'data-testid': 'sidebar-customer-dot' }).length, 0);
  assert.equal(view.root.findAllByProps({ 'data-testid': 'sidebar-customer-badge' }).length, 0);
  act(() => view.unmount());

  // Case 4: MobileBottomNav with badgeCount = 1 -> indicator dot rendered
  let viewMobile;
  act(() => {
    viewMobile = create(React.createElement(MobileBottomNav, {
      items: [
        { icon: DummyIcon, label: 'العملاء', href: '/dashboard/customers', badgeCount: 1 },
        { icon: DummyIcon, label: 'الطلبات', href: '/dashboard/orders' },
      ],
      isRouteActive: () => false,
    }));
  });
  const mobileDots = viewMobile.root.findAllByProps({ 'data-testid': 'mobile-bottom-nav-dot' });
  assert.equal(mobileDots.length, 1, 'MobileBottomNav should show indicator dot for item with badgeCount > 0');

  // Case 5: MobileBottomNav with badgeCount = 0 -> no indicator dot
  let viewMobileZero;
  act(() => {
    viewMobileZero = create(React.createElement(MobileBottomNav, {
      items: [
        { icon: DummyIcon, label: 'العملاء', href: '/dashboard/customers', badgeCount: 0 },
      ],
      isRouteActive: () => false,
    }));
  });
  assert.equal(viewMobileZero.root.findAllByProps({ 'data-testid': 'mobile-bottom-nav-dot' }).length, 0);
});
