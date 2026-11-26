import { dateForLocale, getLocale, type Locale } from '@/lib/i18n/core';

/** Callers rendering UI can supply their hook locale explicitly. */
export function formatTime(value: string, locale: Locale = getLocale()) {
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return '';
  return dateForLocale(locale, date, { hour: '2-digit', minute: '2-digit' });
}
