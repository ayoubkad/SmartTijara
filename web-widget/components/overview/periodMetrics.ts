import type { OrderDTO } from '@/lib/api';
import type { DailyPoint, MetricSummary, PerformanceWeeklySummary } from '@/hooks/useDashboardOverview';

export type DateRangeKey = 'today' | '7d' | '30d' | 'custom';

export interface OverviewPeriodSelection {
  period: DateRangeKey;
  customStart?: string; // YYYY-MM-DD in Africa/Casablanca
  customEnd?: string;   // YYYY-MM-DD in Africa/Casablanca
  now?: Date;
}

export interface ComputedOverviewPeriod {
  period: DateRangeKey;
  startDay: string;
  endDay: string;
  daysCount: number;
  dailyPoints: DailyPoint[];
  periodRevenue: number;
  periodOrdersCount: number;
  periodAverageOrderValue: number | null;
  /**
   * Percentage change vs the immediately preceding window of equal length.
   * - `number`: valid comparable baseline (`prev > 0`)
   * - `'new'`: previous period was 0 and current period > 0
   * - `null`: both 0 or no comparable baseline
   */
  revenueDelta: number | 'new' | null;
  ordersDelta: number | 'new' | null;
}

const CASA_DATE_FMT = new Intl.DateTimeFormat('en-CA', {
  timeZone: 'Africa/Casablanca',
  year: 'numeric',
  month: '2-digit',
  day: '2-digit',
});

/**
 * Formats a Date or ISO timestamp into `YYYY-MM-DD` in `Africa/Casablanca`.
 */
export function toCasablancaDayKey(input: Date | string | number): string {
  const date = input instanceof Date ? input : new Date(input);
  if (!Number.isFinite(date.getTime())) return '';
  const parts = CASA_DATE_FMT.formatToParts(date);
  const year = parts.find((p) => p.type === 'year')?.value;
  const month = parts.find((p) => p.type === 'month')?.value;
  const day = parts.find((p) => p.type === 'day')?.value;
  if (year && month && day) return `${year}-${month}-${day}`;
  return CASA_DATE_FMT.format(date);
}

/**
 * Adds `deltaDays` to a `YYYY-MM-DD` calendar date string.
 */
export function shiftDayKey(dayKey: string, deltaDays: number): string {
  const match = /^(\d{4})-(\d{2})-(\d{2})$/.exec(dayKey.trim());
  if (!match) return dayKey;
  const utc = Date.UTC(Number(match[1]), Number(match[2]) - 1, Number(match[3]));
  const next = new Date(utc + deltaDays * 86_400_000);
  const y = next.getUTCFullYear();
  const m = String(next.getUTCMonth() + 1).padStart(2, '0');
  const d = String(next.getUTCDate()).padStart(2, '0');
  return `${y}-${m}-${d}`;
}

export function enumerateDayKeys(startDay: string, endDay: string): string[] {
  if (!startDay || !endDay) return [];
  const start = startDay <= endDay ? startDay : endDay;
  const end = startDay <= endDay ? endDay : startDay;
  const result: string[] = [];
  let cursor = start;
  let guard = 0;
  while (cursor <= end && guard < 366) {
    result.push(cursor);
    if (cursor === end) break;
    cursor = shiftDayKey(cursor, 1);
    guard += 1;
  }
  return result;
}

export function resolvePeriodDayBounds(selection: OverviewPeriodSelection): {
  startDay: string;
  endDay: string;
  prevStartDay: string;
  prevEndDay: string;
  daysCount: number;
} {
  const todayKey = toCasablancaDayKey(selection.now ?? new Date());
  let startDay = todayKey;
  let endDay = todayKey;

  if (selection.period === 'today') {
    startDay = todayKey;
    endDay = todayKey;
  } else if (selection.period === '7d') {
    startDay = shiftDayKey(todayKey, -6);
    endDay = todayKey;
  } else if (selection.period === '30d') {
    startDay = shiftDayKey(todayKey, -29);
    endDay = todayKey;
  } else {
    const rawStart = (selection.customStart || '').trim();
    const rawEnd = (selection.customEnd || '').trim();
    const validStart = /^\d{4}-\d{2}-\d{2}$/.test(rawStart) ? rawStart : shiftDayKey(todayKey, -6);
    const validEnd = /^\d{4}-\d{2}-\d{2}$/.test(rawEnd) ? rawEnd : todayKey;
    startDay = validStart <= validEnd ? validStart : validEnd;
    endDay = validStart <= validEnd ? validEnd : validStart;
  }

  const days = enumerateDayKeys(startDay, endDay);
  const daysCount = Math.max(1, days.length);
  const prevEndDay = shiftDayKey(startDay, -1);
  const prevStartDay = shiftDayKey(prevEndDay, -(daysCount - 1));

  return {
    startDay,
    endDay,
    prevStartDay,
    prevEndDay,
    daysCount,
  };
}

function computeDelta(current: number, previous: number | null): number | 'new' | null {
  if (previous === null || !Number.isFinite(previous)) return null;
  if (previous <= 0) {
    return current > 0 ? 'new' : null;
  }
  return Math.round(((current - previous) / previous) * 1000) / 10;
}

/**
 * Computes consistent period-scoped KPIs, daily chart points, and deltas in `Africa/Casablanca`.
 * Uses full `merchantOrders` when available (needed for 30d / custom / historical comparison),
 * and falls back to `ordersDaily` + `metrics` + `performanceWeekly` from `/api/v1/dashboard/overview`.
 */
export function computeOverviewPeriodData({
  selection,
  metrics,
  performanceWeekly,
  ordersDaily = [],
  merchantOrders,
}: {
  selection: OverviewPeriodSelection;
  metrics: MetricSummary;
  performanceWeekly?: PerformanceWeeklySummary | null;
  ordersDaily?: DailyPoint[];
  merchantOrders?: OrderDTO[] | null;
}): ComputedOverviewPeriod {
  const { startDay, endDay, prevStartDay, prevEndDay, daysCount } = resolvePeriodDayBounds(selection);
  const windowDays = enumerateDayKeys(startDay, endDay);

  // Build a day -> { orders, revenue } map from available sources
  const byDay = new Map<string, { orders: number; revenue: number }>();

  // 1. Seed from ordersDaily (7-day series from overview endpoint)
  for (const pt of ordersDaily) {
    if (!pt?.day) continue;
    byDay.set(pt.day, {
      orders: Number(pt.orders ?? 0),
      revenue: Number(pt.revenue ?? 0),
    });
  }

  // 2. If merchantOrders are loaded, aggregate non-cancelled orders by Casablanca day
  if (Array.isArray(merchantOrders)) {
    const fromOrders = new Map<string, { orders: number; revenue: number }>();
    for (const ord of merchantOrders) {
      if (!ord || ord.status === 'CANCELLED') continue;
      const dayKey = toCasablancaDayKey(ord.createdAt);
      if (!dayKey) continue;
      const current = fromOrders.get(dayKey) ?? { orders: 0, revenue: 0 };
      current.orders += 1;
      current.revenue = Math.round((current.revenue + (Number(ord.totalAmount) || 0)) * 100) / 100;
      fromOrders.set(dayKey, current);
    }
    // Merge: prefer authoritative daily points where present, and fill any day present in merchantOrders
    for (const [dayKey, agg] of fromOrders.entries()) {
      const existing = byDay.get(dayKey);
      if (!existing || (existing.orders === 0 && agg.orders > 0)) {
        byDay.set(dayKey, agg);
      }
    }
  }

  // 3. Ensure today's point reflects metrics.orders_today_count / revenue_today if ordersDaily was empty
  const todayKey = toCasablancaDayKey(selection.now ?? new Date());
  if (!byDay.has(todayKey) && (metrics.orders_today_count > 0 || (metrics.revenue_today ?? 0) > 0)) {
    byDay.set(todayKey, {
      orders: Number(metrics.orders_today_count ?? 0),
      revenue: Number(metrics.revenue_today ?? 0),
    });
  }

  const dailyPoints: DailyPoint[] = windowDays.map((day) => {
    const entry = byDay.get(day);
    return {
      day,
      orders: entry?.orders ?? 0,
      revenue: entry?.revenue ?? 0,
    };
  });

  let periodOrdersCount = dailyPoints.reduce((sum, pt) => sum + pt.orders, 0);
  let periodRevenue = Math.round(dailyPoints.reduce((sum, pt) => sum + pt.revenue, 0) * 100) / 100;

  if (selection.period === 'today') {
    if (periodOrdersCount === 0 && (metrics.orders_today_count ?? 0) > 0) {
      periodOrdersCount = Number(metrics.orders_today_count);
    }
    if (periodRevenue === 0 && (metrics.revenue_today ?? 0) > 0) {
      periodRevenue = Number(metrics.revenue_today);
    }
    if (dailyPoints.length === 1) {
      dailyPoints[0] = {
        day: dailyPoints[0].day,
        orders: periodOrdersCount,
        revenue: periodRevenue,
      };
    }
  } else if (selection.period === '7d') {
    if (periodOrdersCount === 0 && (performanceWeekly?.orders_count ?? 0) > 0) {
      periodOrdersCount = Number(performanceWeekly!.orders_count);
    }
    if (periodRevenue === 0 && (performanceWeekly?.revenue ?? 0) > 0) {
      periodRevenue = Number(performanceWeekly!.revenue);
    }
  }

  const periodAverageOrderValue =
    periodOrdersCount > 0 ? Math.round((periodRevenue / periodOrdersCount) * 100) / 100 : null;

  // Previous period comparison
  const prevWindowDays = enumerateDayKeys(prevStartDay, prevEndDay);
  const hasPrevCoverage =
    Array.isArray(merchantOrders) ||
    prevWindowDays.every((d) => byDay.has(d));

  let revenueDelta: number | 'new' | null = null;
  let ordersDelta: number | 'new' | null = null;

  if (hasPrevCoverage) {
    const prevOrders = prevWindowDays.reduce((sum, d) => sum + (byDay.get(d)?.orders ?? 0), 0);
    const prevRevenue =
      Math.round(prevWindowDays.reduce((sum, d) => sum + (byDay.get(d)?.revenue ?? 0), 0) * 100) / 100;
    revenueDelta = computeDelta(periodRevenue, prevRevenue);
    ordersDelta = computeDelta(periodOrdersCount, prevOrders);
  } else if (selection.period === '7d') {
    if (metrics.trend_percentage !== undefined && metrics.trend_percentage !== null) {
      ordersDelta = metrics.trend_percentage;
      revenueDelta = metrics.trend_percentage;
    } else if (periodOrdersCount > 0) {
      ordersDelta = 'new';
      revenueDelta = 'new';
    }
  }

  return {
    period: selection.period,
    startDay,
    endDay,
    daysCount,
    dailyPoints,
    periodRevenue,
    periodOrdersCount,
    periodAverageOrderValue,
    revenueDelta,
    ordersDelta,
  };
}
