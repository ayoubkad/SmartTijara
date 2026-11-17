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
    constructor(url) { this.url = url; this.events = {}; this.closed = false; sources.push(this); }
    addEventListener(name, cb) { this.events[name] = cb; }
    close() { this.closed = true; }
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
  function Harness() {
    hookApi = useSellerNotifications(href => navigated.push(href));
    return null;
  }
  let view;
  act(() => { view = create(React.createElement(Harness)); });
  try {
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
