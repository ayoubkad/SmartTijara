import { ar as commonAr, fr as commonFr } from './catalogs/common';
import { ar as customersAr, fr as customersFr } from './catalogs/customers';
import { ar as productsAr, fr as productsFr } from './catalogs/products';
import { ar as settingsAr, fr as settingsFr } from './catalogs/settings';
import { ar as landingAr, fr as landingFr } from './catalogs/landing';
import type { Locale } from './preferences';

export type { Locale } from './preferences';
export type TranslationParams = Record<string, string | number | bigint>;
export const dictionaries: Record<Locale, Record<string, string>> = {
  ar: { ...commonAr, ...customersAr, ...productsAr, ...settingsAr, ...landingAr },
  fr: { ...commonFr, ...customersFr, ...productsFr, ...settingsFr, ...landingFr },
};
let activeLocale: Locale = 'ar';
export const getLocale = (): Locale => activeLocale;
export const setActiveLocale = (locale: Locale) => { activeLocale = locale; };
export const intlLocale = (locale: Locale) => locale === 'ar' ? 'ar-MA' : 'fr-MA';

export function translateForLocale(locale: Locale, key: string, params: TranslationParams = {}): string {
  const template = dictionaries[locale][key];
  if (template === undefined) {
    if (process.env.NODE_ENV !== 'production') console.warn(`Missing translation: ${locale}:${key}`);
    return dictionaries[locale]['common.unavailable'] ?? '—';
  }
  return template.replace(/\{(\w+)\}/g, (match, name: string) => {
    const value = params[name];
    return value === undefined ? match : typeof value === 'number' || typeof value === 'bigint'
      ? new Intl.NumberFormat(intlLocale(locale)).format(value) : value;
  });
}
export const translate = (key: string, params?: TranslationParams) => translateForLocale(getLocale(), key, params);

export function numberForLocale(locale: Locale, value: number | bigint | string, options: Intl.NumberFormatOptions = {}) {
  // Passing a decimal string directly preserves Intl's exact decimal interpretation.
  return new Intl.NumberFormat(intlLocale(locale), options).format(value as number);
}
export const formatNumber = (value: number | bigint | string, options?: Intl.NumberFormatOptions) => numberForLocale(getLocale(), value, options);
export const formatCurrency = (value: number | bigint | string, currency = 'MAD') => numberForLocale(getLocale(), value, { style: 'currency', currency, maximumFractionDigits: 2 });
export function dateForLocale(locale: Locale, value: string | number | Date, options: Intl.DateTimeFormatOptions = {}) {
  const date = value instanceof Date ? value : new Date(value);
  return Number.isFinite(date.getTime()) ? new Intl.DateTimeFormat(intlLocale(locale), options).format(date) : '—';
}
export const formatDate = (value: string | number | Date, options?: Intl.DateTimeFormatOptions) => dateForLocale(getLocale(), value, options);
export function relativeForLocale(locale: Locale, value: string | number | Date, now = Date.now()) {
  const date = value instanceof Date ? value : new Date(value);
  if (!Number.isFinite(date.getTime())) return '—';
  const seconds = (date.getTime() - now) / 1000;
  const unit: Intl.RelativeTimeFormatUnit = Math.abs(seconds) < 60 ? 'second' : Math.abs(seconds) < 3600 ? 'minute' : Math.abs(seconds) < 86400 ? 'hour' : Math.abs(seconds) < 604800 ? 'day' : Math.abs(seconds) < 2629800 ? 'week' : Math.abs(seconds) < 31557600 ? 'month' : 'year';
  const divisor = { second: 1, minute: 60, hour: 3600, day: 86400, week: 604800, month: 2629800, year: 31557600 }[unit as 'second'];
  return new Intl.RelativeTimeFormat(intlLocale(locale), { numeric: 'auto' }).format(Math.round(seconds / divisor), unit);
}
export const formatRelativeTime = (value: string | number | Date) => relativeForLocale(getLocale(), value);
