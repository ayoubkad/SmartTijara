import { getLocale, intlLocale, translateForLocale, type Locale } from './i18n/core';

/** Human-readable activity times; preserves existing calendar/timezone semantics. */
export function formatRelativeTime(
  value: string | number | Date | null | undefined,
  options: { fallback?: string; now?: Date; locale?: Locale } = {},
): string {
  const locale = options.locale ?? getLocale();
  const fallback = options.fallback ?? translateForLocale(locale, 'customers.ui.aucun_message');
  if (!value) return fallback;
  const date = new Date(value);
  if (!Number.isFinite(date.getTime())) return fallback;
  const now = options.now ?? new Date();
  const diffMs = now.getTime() - date.getTime();
  if (diffMs < 0) return translateForLocale(locale, 'customers.time.now');
  const minutes = Math.max(1, Math.floor(diffMs / 60_000));
  const hours = Math.floor(diffMs / 3_600_000);
  const days = Math.floor(diffMs / 86_400_000);
  if (days < 7) {
    const unit = hours < 1 ? 'minute' : days < 1 ? 'hour' : 'day';
    const amount = unit === 'minute' ? minutes : unit === 'hour' ? hours : days;
    return new Intl.RelativeTimeFormat(intlLocale(locale), { numeric: 'always', style: 'short' }).format(-amount, unit);
  }
  return translateForLocale(locale, 'customers.time.since', {
    date: new Intl.DateTimeFormat(intlLocale(locale), { day: 'numeric', month: 'short' }).format(date),
  });
}
