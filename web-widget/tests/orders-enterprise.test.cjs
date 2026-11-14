const { test } = require('node:test');
const assert = require('node:assert/strict');
const load = require('./load-typescript.cjs');

const orderUtils = load('app/dashboard/orders/orderUtils.ts');

function makeOrder(overrides = {}) {
  return {
    id: overrides.id ?? 'ord-1',
    orderNumber: overrides.orderNumber ?? 'CMD-000101',
    sellerId: 'seller-1',
    conversationId: overrides.conversationId ?? 'conv-1',
    deliveryName: overrides.deliveryName ?? 'ايوب قديوي',
    deliveryPhone: overrides.deliveryPhone ?? '0661123456',
    shippingCity: overrides.shippingCity ?? 'الراشدية',
    shippingAddress: overrides.shippingAddress ?? 'حي النهضة زنقة 4',
    status: overrides.status ?? 'CONFIRMED',
    subtotalAmount: overrides.subtotalAmount ?? 360,
    discountAmount: overrides.discountAmount ?? 0,
    totalAmount: overrides.totalAmount ?? 360,
    currency: 'MAD',
    createdAt: overrides.createdAt ?? '2026-04-10T10:30:00.000Z',
    updatedAt: overrides.updatedAt ?? '2026-04-10T10:30:00.000Z',
    items: overrides.items ?? [
      {
        id: 'item-1',
        productName: 'ساعة ذكية برو',
        quantity: 2,
        agreedUnitPrice: 180,
        lineTotal: 360,
      },
    ],
  };
}

test('normalizeCityKey & formatCityDisplay unify Moroccan city variants and preserve Arabic script', () => {
  assert.equal(orderUtils.normalizeCityKey('casa'), 'casablanca');
  assert.equal(orderUtils.normalizeCityKey('  Casablanca '), 'casablanca');
  assert.equal(orderUtils.formatCityDisplay('casa'), 'Casablanca');
  assert.equal(orderUtils.formatCityDisplay('oued zem'), 'Oued Zem');
  assert.equal(orderUtils.formatCityDisplay('  الراشدية '), 'الراشدية');
  assert.equal(orderUtils.formatCityDisplay('واد زم'), 'واد زم');

  const facets = orderUtils.extractCityFacets([
    makeOrder({ id: '1', shippingCity: 'casa' }),
    makeOrder({ id: '2', shippingCity: 'Casablanca' }),
    makeOrder({ id: '3', shippingCity: 'الراشدية' }),
  ]);

  assert.equal(facets.length, 2);
  assert.deepEqual({ ...facets[0] }, { key: 'casablanca', label: 'Casablanca', count: 2 });
  assert.deepEqual({ ...facets[1] }, { key: 'الراشدية', label: 'الراشدية', count: 1 });
});

test('sortOrders sorts by newest, oldest, amountDesc, and amountAsc', () => {
  const orders = [
    makeOrder({ id: 'old-mid', totalAmount: 250, createdAt: '2026-04-01T08:00:00.000Z' }),
    makeOrder({ id: 'new-low', totalAmount: 120, createdAt: '2026-04-10T12:00:00.000Z' }),
    makeOrder({ id: 'mid-high', totalAmount: 980, createdAt: '2026-04-05T15:00:00.000Z' }),
  ];

  assert.deepEqual(
    [...orderUtils.sortOrders(orders, 'newest').map((o) => o.id)],
    ['new-low', 'mid-high', 'old-mid'],
  );
  assert.deepEqual(
    [...orderUtils.sortOrders(orders, 'oldest').map((o) => o.id)],
    ['old-mid', 'mid-high', 'new-low'],
  );
  assert.deepEqual(
    [...orderUtils.sortOrders(orders, 'amountDesc').map((o) => o.id)],
    ['mid-high', 'old-mid', 'new-low'],
  );
  assert.deepEqual(
    [...orderUtils.sortOrders(orders, 'amountAsc').map((o) => o.id)],
    ['new-low', 'old-mid', 'mid-high'],
  );
});

test('splitCurrencyParts separates integer and decimal+currency suffix for Stripe-style hierarchy', () => {
  const frParts = orderUtils.splitCurrencyParts('360,00 MAD');
  assert.equal(frParts.integerPart, '360');
  assert.equal(frParts.suffixPart, ',00 MAD');

  const arParts = orderUtils.splitCurrencyParts('1\u202F250,50 د.م.');
  assert.equal(arParts.integerPart, '1\u202F250');
  assert.equal(arParts.suffixPart, ',50 د.م.');
});

test('buildCourierSummaryText produces a WhatsApp-ready delivery slip', () => {
  const order = makeOrder({
    orderNumber: 'CMD-000105',
    deliveryName: 'ايوب قديوي',
    shippingCity: 'casa',
    shippingAddress: 'Maarif',
    deliveryPhone: '0661123456',
  });

  const slip = orderUtils.buildCourierSummaryText(order, {
    customerFallback: 'Client',
    formattedTotal: '360,00 MAD',
    paymentLabel: 'À la livraison',
  });

  assert.ok(slip.includes('📦 #CMD-000105'));
  assert.ok(slip.includes('👤 ايوب قديوي'));
  assert.ok(slip.includes('📍 Casablanca - Maarif'));
  assert.ok(slip.includes('📞 +212 661-123456'));
  assert.ok(slip.includes('🛍️ ساعة ذكية برو (×2)'));
  assert.ok(slip.includes('💰 360,00 MAD (À la livraison)'));
  assert.equal(slip.includes('(COD)'), false);
});

test('generateOrdersCsv prepends UTF-8 BOM (\\uFEFF) and escapes special cells', () => {
  const orders = [
    makeOrder({
      orderNumber: 'CMD-000201',
      deliveryName: 'ايوب قديوي',
      shippingCity: 'الراشدية',
      totalAmount: 450,
      status: 'CONFIRMED',
    }),
  ];

  const csv = orderUtils.generateOrdersCsv(orders, {
    headers: [
      'N° Commande',
      'Date',
      'Client',
      'Téléphone',
      'Ville',
      'Articles',
      'Quantité Totale',
      'Montant COD (MAD)',
      'Statut',
    ],
    customerFallback: 'Client',
    statusLabels: {
      CONFIRMED: 'Confirmée',
      SHIPPED: 'Expédiée',
      DELIVERED: 'Livrée',
      CANCELLED: 'Annulée',
    },
  });

  assert.equal(csv.charCodeAt(0), 0xfeff);
  assert.ok(csv.includes('ايوب قديوي'));
  assert.ok(csv.includes('الراشدية'));
  assert.ok(csv.includes('#CMD-000201'));
  assert.ok(csv.includes('450.00'));
});

test('normalizePhoneKey treats 06, +212 and 212 as the same Moroccan number', () => {
  assert.equal(orderUtils.normalizePhoneKey('+212 658-957078'), '212658957078');
  assert.equal(orderUtils.normalizePhoneKey('0658957078'), '212658957078');
  assert.equal(orderUtils.normalizePhoneKey('212658957078'), '212658957078');
  assert.equal(orderUtils.normalizePhoneKey('00212658957078'), '212658957078');
  assert.equal(orderUtils.normalizePhoneKey('06 58 95 70 78'), '212658957078');
  assert.equal(orderUtils.formatMoroccanPhone('0658957078'), '+212 658-957078');
  assert.equal(orderUtils.formatMoroccanPhone('+212 658-957078'), '+212 658-957078');
  assert.equal(
    orderUtils.normalizePhoneKey('0658957078'),
    orderUtils.normalizePhoneKey('+212 658-957078'),
  );
});

test('matchesOrderPhoneSearch matches +212 formatted, 06 local, 212 international, and 9-digit phone queries', () => {
  const storedVariants = ['0658657078', '212658657078', '+212 658-657078'];

  for (const stored of storedVariants) {
    assert.equal(orderUtils.matchesOrderPhoneSearch(stored, '+212 658-657078'), true);
    assert.equal(orderUtils.matchesOrderPhoneSearch(stored, '0658657078'), true);
    assert.equal(orderUtils.matchesOrderPhoneSearch(stored, '212658657078'), true);
    assert.equal(orderUtils.matchesOrderPhoneSearch(stored, '658657078'), true);
    assert.equal(orderUtils.matchesOrderPhoneSearch(stored, '06 58 65'), true);
    assert.equal(orderUtils.matchesOrderPhoneSearch(stored, '657078'), true);
    assert.equal(orderUtils.matchesOrderPhoneSearch(stored, '+212 699-000000'), false);
    assert.equal(orderUtils.matchesOrderPhoneSearch(stored, 'Casablanca'), false);
  }
});

test('groupOrdersByPhone detects repeat buyers, cancellations and parcels to merge', () => {
  const orders = [
    makeOrder({
      id: 'older-confirmed',
      deliveryPhone: '0658957078',
      deliveryName: 'ايوب قديوي',
      status: 'CONFIRMED',
      totalAmount: 100,
      shippingCity: 'casa',
      createdAt: '2026-04-01T10:00:00.000Z',
    }),
    makeOrder({
      id: 'latest',
      deliveryPhone: '+212 658-957078',
      deliveryName: 'ayoub kaddioui',
      status: 'CONFIRMED',
      totalAmount: 200,
      shippingCity: 'rabat',
      createdAt: '2026-04-08T10:00:00.000Z',
    }),
    makeOrder({
      id: 'cancelled',
      deliveryPhone: '212658957078',
      deliveryName: 'ايوب قديوي',
      status: 'CANCELLED',
      totalAmount: 50,
      createdAt: '2026-04-05T10:00:00.000Z',
    }),
    makeOrder({
      id: 'delivered',
      deliveryPhone: '212658957078',
      deliveryName: 'ايوب قديوي',
      status: 'DELIVERED',
      totalAmount: 80,
      createdAt: '2026-03-01T10:00:00.000Z',
    }),
    makeOrder({
      id: 'other-buyer',
      deliveryPhone: '0661000000',
      deliveryName: 'سارة',
      status: 'SHIPPED',
      totalAmount: 40,
      createdAt: '2026-04-09T10:00:00.000Z',
    }),
  ];

  const groups = orderUtils.groupOrdersByPhone(orders);
  const repeatBuyer = groups.find((group) => group.phoneKey === '212658957078');
  assert.ok(repeatBuyer);
  assert.equal(repeatBuyer.displayPhone, '+212 658-957078');
  assert.equal(repeatBuyer.totalOrders, 4);
  assert.equal(repeatBuyer.confirmedCount, 2);
  assert.equal(repeatBuyer.cancelledCount, 1);
  assert.equal(repeatBuyer.deliveredCount, 1);
  assert.equal(repeatBuyer.shippedCount, 0);
  assert.equal(repeatBuyer.hasMultiplePendingToShip, true);
  assert.equal(repeatBuyer.primaryName, 'ayoub kaddioui');
  assert.deepEqual([...repeatBuyer.nameAliases], ['ايوب قديوي']);
  assert.equal(repeatBuyer.primaryCity, 'Rabat');
  assert.equal(repeatBuyer.totalSpent, 380);
  assert.deepEqual(
    [...repeatBuyer.orders.map((order) => order.id)],
    ['latest', 'cancelled', 'older-confirmed', 'delivered'],
  );

  const single = groups.find((group) => group.phoneKey === '212661000000');
  assert.ok(single);
  assert.equal(single.totalOrders, 1);
  assert.equal(single.hasMultiplePendingToShip, false);
  assert.equal(single.cancelledCount, 0);
  assert.equal(single.shippedCount, 1);
});

test('computeContiguousSelection supports Shift+Click range selection and deselection', () => {
  const list = [
    makeOrder({ id: 'o-0' }),
    makeOrder({ id: 'o-1' }),
    makeOrder({ id: 'o-2' }),
    makeOrder({ id: 'o-3' }),
    makeOrder({ id: 'o-4' }),
  ];

  // 1. Normal click on index 1 selects o-1
  const step1 = orderUtils.computeContiguousSelection(list, new Set(), null, 1, false);
  assert.deepEqual([...step1], ['o-1']);

  // 2. Shift+Click on index 3 selects contiguous range [1..3]
  const step2 = orderUtils.computeContiguousSelection(list, step1, 1, 3, true);
  assert.deepEqual([...step2], ['o-1', 'o-2', 'o-3']);

  // 3. Shift+Click on already-selected index 1 from anchor 3 deselects range [1..3]
  const step3 = orderUtils.computeContiguousSelection(list, step2, 3, 1, true);
  assert.deepEqual([...step3], []);
});

const periodMetrics = load('components/overview/periodMetrics.ts');

test('computeOverviewPeriodData computes Today, 7d, 30d and Custom period KPIs, daily points and honest deltas', () => {
  const now = new Date('2026-11-13T14:00:00.000Z'); // 2026-11-13 in Africa/Casablanca
  const metrics = {
    requires_attention_count: 1,
    hot_leads_count: 2,
    ai_handling_count: 5,
    resolved_today_count: 3,
    converted_customers_count: 4,
    whatsapp_conversations_count: 20,
    confirmed_orders_count: 33,
    orders_today_count: 0,
    confirmed_revenue: 212100,
    revenue_today: 0,
    average_order_value: 6427.27,
    trend_percentage: null,
  };

  const ordersDaily = [
    { day: '2026-11-07', orders: 0, revenue: 0 },
    { day: '2026-11-08', orders: 0, revenue: 0 },
    { day: '2026-11-09', orders: 0, revenue: 0 },
    { day: '2026-11-10', orders: 0, revenue: 0 },
    { day: '2026-11-11', orders: 0, revenue: 0 },
    { day: '2026-11-12', orders: 2, revenue: 720 },
    { day: '2026-11-13', orders: 0, revenue: 0 },
  ];

  const merchantOrders = [
    makeOrder({ id: 'ord-nov12-1', status: 'CONFIRMED', totalAmount: 360, createdAt: '2026-11-12T10:00:00.000Z' }),
    makeOrder({ id: 'ord-nov12-2', status: 'SHIPPED', totalAmount: 360, createdAt: '2026-11-12T15:00:00.000Z' }),
    makeOrder({ id: 'ord-oct25', status: 'DELIVERED', totalAmount: 1500, createdAt: '2026-10-25T11:00:00.000Z' }),
    makeOrder({ id: 'ord-cancelled', status: 'CANCELLED', totalAmount: 999, createdAt: '2026-11-13T09:00:00.000Z' }),
  ];

  // 1. Today (2026-11-13): 0 orders today, 0 MAD today (NOT 212,100 MAD all-time!)
  const todayResult = periodMetrics.computeOverviewPeriodData({
    selection: { period: 'today', now },
    metrics,
    ordersDaily,
    merchantOrders,
  });
  assert.equal(todayResult.startDay, '2026-11-13');
  assert.equal(todayResult.endDay, '2026-11-13');
  assert.equal(todayResult.dailyPoints.length, 1);
  assert.equal(todayResult.periodOrdersCount, 0);
  assert.equal(todayResult.periodRevenue, 0);
  assert.equal(todayResult.periodAverageOrderValue, null);
  // Previous day (2026-11-12) had 2 orders / 720 MAD -> delta is -100%
  assert.equal(todayResult.ordersDelta, -100);
  assert.equal(todayResult.revenueDelta, -100);

  // 2. 7d (2026-11-07 .. 2026-11-13): 2 orders, 720 MAD; previous 7d (Oct 31 .. Nov 6) had 0 -> delta is 'new'
  const weekResult = periodMetrics.computeOverviewPeriodData({
    selection: { period: '7d', now },
    metrics,
    ordersDaily,
    merchantOrders,
  });
  assert.equal(weekResult.startDay, '2026-11-07');
  assert.equal(weekResult.endDay, '2026-11-13');
  assert.equal(weekResult.dailyPoints.length, 7);
  assert.equal(weekResult.periodOrdersCount, 2);
  assert.equal(weekResult.periodRevenue, 720);
  assert.equal(weekResult.periodAverageOrderValue, 360);
  assert.equal(weekResult.ordersDelta, 'new');
  assert.equal(weekResult.revenueDelta, 'new');

  // 3. 30d (2026-10-15 .. 2026-11-13): includes Oct 25 (1500 MAD) + Nov 12 (720 MAD) = 3 orders, 2220 MAD
  const monthResult = periodMetrics.computeOverviewPeriodData({
    selection: { period: '30d', now },
    metrics,
    ordersDaily,
    merchantOrders,
  });
  assert.equal(monthResult.daysCount, 30);
  assert.equal(monthResult.periodOrdersCount, 3);
  assert.equal(monthResult.periodRevenue, 2220);
  assert.equal(monthResult.periodAverageOrderValue, 740);
  assert.equal(monthResult.ordersDelta, 'new');

  // 4. Custom range (2026-10-20 .. 2026-10-30): 1 order (Oct 25, 1500 MAD)
  const customResult = periodMetrics.computeOverviewPeriodData({
    selection: {
      period: 'custom',
      customStart: '2026-10-20',
      customEnd: '2026-10-30',
      now,
    },
    metrics,
    ordersDaily,
    merchantOrders,
  });
  assert.equal(customResult.startDay, '2026-10-20');
  assert.equal(customResult.endDay, '2026-10-30');
  assert.equal(customResult.daysCount, 11);
  assert.equal(customResult.periodOrdersCount, 1);
  assert.equal(customResult.periodRevenue, 1500);
});

test('getBulkActionSummary enforces strict intersection for mixed selections and distinguishes single-status no-action', () => {
  const confirmed = makeOrder({ id: 'c-1', status: 'CONFIRMED' });
  const shipped = makeOrder({ id: 's-1', status: 'SHIPPED' });
  const delivered1 = makeOrder({ id: 'd-1', status: 'DELIVERED' });
  const delivered2 = makeOrder({ id: 'd-2', status: 'DELIVERED' });
  const cancelled = makeOrder({ id: 'x-1', status: 'CANCELLED' });

  // 1. Single status CONFIRMED: Expédier + Annuler, no Livrer
  const onlyConfirmed = orderUtils.getBulkActionSummary([confirmed]);
  assert.equal(onlyConfirmed.canShip, true);
  assert.equal(onlyConfirmed.canDeliver, false);
  assert.equal(onlyConfirmed.canCancel, true);
  assert.equal(onlyConfirmed.allSameStatus, true);
  assert.equal(onlyConfirmed.hasMixedStatuses, false);
  assert.equal(onlyConfirmed.hasAnyAction, true);

  // 2. Single status SHIPPED: Livrer + Annuler, no Expédier
  const onlyShipped = orderUtils.getBulkActionSummary([shipped]);
  assert.equal(onlyShipped.canShip, false);
  assert.equal(onlyShipped.canDeliver, true);
  assert.equal(onlyShipped.canCancel, true);
  assert.equal(onlyShipped.allSameStatus, true);
  assert.equal(onlyShipped.hasMixedStatuses, false);
  assert.equal(onlyShipped.hasAnyAction, true);

  // 3. Mixed CONFIRMED + SHIPPED: intersection is CANCEL only (no SHIP, no DELIVER)
  const confirmedAndShipped = orderUtils.getBulkActionSummary([confirmed, shipped]);
  assert.equal(confirmedAndShipped.canShip, false);
  assert.equal(confirmedAndShipped.canDeliver, false);
  assert.equal(confirmedAndShipped.canCancel, true);
  assert.equal(confirmedAndShipped.shipEligible.length, 0);
  assert.equal(confirmedAndShipped.deliverEligible.length, 0);
  assert.equal(confirmedAndShipped.cancelEligible.length, 2);
  assert.equal(confirmedAndShipped.allSameStatus, false);
  assert.equal(confirmedAndShipped.hasMixedStatuses, true);
  assert.equal(confirmedAndShipped.hasAnyAction, true);

  // 4. Mixed CONFIRMED + DELIVERED: empty intersection (no SHIP, no DELIVER, no CANCEL)
  const confirmedAndDelivered = orderUtils.getBulkActionSummary([confirmed, delivered1]);
  assert.equal(confirmedAndDelivered.canShip, false);
  assert.equal(confirmedAndDelivered.canDeliver, false);
  assert.equal(confirmedAndDelivered.canCancel, false);
  assert.equal(confirmedAndDelivered.hasMixedStatuses, true);
  assert.equal(confirmedAndDelivered.hasAnyAction, false);

  // 5. Single status DELIVERED (1 or multiple) or CANCELLED: no actions, and hasMixedStatuses is FALSE
  const onlyDelivered = orderUtils.getBulkActionSummary([delivered1, delivered2]);
  assert.equal(onlyDelivered.canShip, false);
  assert.equal(onlyDelivered.canDeliver, false);
  assert.equal(onlyDelivered.canCancel, false);
  assert.equal(onlyDelivered.allSameStatus, true);
  assert.equal(onlyDelivered.hasMixedStatuses, false);
  assert.equal(onlyDelivered.hasAnyAction, false);

  const onlyCancelled = orderUtils.getBulkActionSummary([cancelled]);
  assert.equal(onlyCancelled.allSameStatus, true);
  assert.equal(onlyCancelled.hasMixedStatuses, false);
  assert.equal(onlyCancelled.hasAnyAction, false);
});

test('OrdersPage renders only the error alert and retry button when ordersQuery.isError is true without fake 0 KPIs or empty search message', () => {
  const React = require('react');
  const { create } = require('react-test-renderer');

  let mockQueryState = {
    data: undefined,
    isLoading: false,
    isError: true,
    isFetching: false,
    refetch: () => {},
  };

  const OrdersPage = load('app/dashboard/orders/page.tsx', {
    '@tanstack/react-query': {
      useQuery: () => mockQueryState,
      useQueryClient: () => ({
        setQueriesData: () => {},
        invalidateQueries: () => {},
      }),
    },
    '@/hooks/useAuthSession': {
      useAuthSession: () => ({ sellerId: 'seller-1', token: 'jwt-1', generation: 1 }),
    },
    '@/hooks/useDialogFocus': {
      useDialogFocus: () => {},
    },
  }).default;

  // 1. Error state without prior data: shows alert + retry, no KPI strip, no fake empty state
  const errorTree = create(React.createElement(OrdersPage));
  const errorText = JSON.stringify(errorTree.toJSON());
  assert.ok(errorText.includes('Impossible de charger les commandes.'));
  assert.ok(errorText.includes('Réessayer'));
  assert.equal(errorText.includes('Aucune commande ne correspond à votre recherche.'), false);
  assert.equal(errorText.includes('Aucune commande pour le moment'), false);
  assert.equal(errorText.includes('Total commandes'), false);

  // 2. Successful empty state: shows EmptyState only after data is returned with content=[]
  mockQueryState = {
    data: { content: [], totalElements: 0, totalPages: 1, last: true, number: 0, size: 50 },
    isLoading: false,
    isError: false,
    isFetching: false,
    refetch: () => {},
  };
  const emptyTree = create(React.createElement(OrdersPage));
  const emptyText = JSON.stringify(emptyTree.toJSON());
  assert.ok(emptyText.includes('Aucune commande pour le moment'));
  assert.equal(emptyText.includes('Impossible de charger les commandes.'), false);
});


