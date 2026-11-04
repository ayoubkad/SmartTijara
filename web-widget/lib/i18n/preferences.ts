export type Locale = 'ar' | 'fr';
export const LOCALE_KEY = 'smarttijara_locale';
export const isLocale = (value: unknown): value is Locale => value === 'ar' || value === 'fr';

// Accounts which used the former French-only dashboard retain French on migration.
export function resolveLocale(cookie: unknown, stored: unknown, hasLegacyAccount: boolean): Locale {
  return isLocale(cookie) ? cookie : isLocale(stored) ? stored : hasLegacyAccount ? 'fr' : 'ar';
}
