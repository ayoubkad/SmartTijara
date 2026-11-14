'use client';

import { createContext, useCallback, useContext, useLayoutEffect, useMemo, useState, type ReactNode } from 'react';
import { dateForLocale, getLocale, numberForLocale, relativeForLocale, setActiveLocale, translateForLocale, type Locale, type TranslationParams } from './core';
import { isLocale, LOCALE_KEY } from './preferences';

const LocaleContext = createContext<{ locale: Locale; setLocale: (locale: Locale) => void } | null>(null);

export function I18nProvider({ initialLocale, children }: { initialLocale: Locale; children: ReactNode }) {
  const [locale, updateLocale] = useState<Locale>(() => {
    if (typeof window !== 'undefined') {
      const bootstrapped = (window as Window & { __SMARTTIJARA_LOCALE__?: Locale }).__SMARTTIJARA_LOCALE__;
      if (isLocale(bootstrapped)) {
        setActiveLocale(bootstrapped);
        return bootstrapped;
      }
    }
    return initialLocale;
  });
  const setLocale = useCallback((next: Locale) => {
    if (!isLocale(next)) return;
    setActiveLocale(next);
    updateLocale(next);
    document.documentElement.lang = next;
    document.documentElement.dir = next === 'ar' ? 'rtl' : 'ltr';
    document.cookie = `${LOCALE_KEY}=${next}; Path=/; Max-Age=31536000; SameSite=Lax${location.protocol === 'https:' ? '; Secure' : ''}`;
    try { localStorage.setItem(LOCALE_KEY, next); } catch { /* Cookie still persists if storage is unavailable. */ }
  }, []);
  useLayoutEffect(() => {
    const bootstrapped = (window as Window & { __SMARTTIJARA_LOCALE__?: Locale }).__SMARTTIJARA_LOCALE__;
    setLocale(isLocale(bootstrapped) ? bootstrapped : initialLocale);
    delete document.documentElement.dataset.localePending;
    document.documentElement.dataset.localeReady = 'true';
    const onStorage = (event: StorageEvent) => {
      if (event.key === LOCALE_KEY && isLocale(event.newValue)) setLocale(event.newValue);
    };
    window.addEventListener('storage', onStorage);
    return () => window.removeEventListener('storage', onStorage);
    // Initial bootstrap is deliberately applied once, without remounting the app.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);
  useLayoutEffect(() => {
    setActiveLocale(locale);
    document.title = translateForLocale(locale, 'common.documentTitle');
  }, [locale]);
  return <LocaleContext.Provider value={{ locale, setLocale }}>{children}</LocaleContext.Provider>;
}

export function useI18n() {
  const context = useContext(LocaleContext);
  const locale = context?.locale ?? getLocale();
  return useMemo(() => ({
    locale,
    setLocale: context?.setLocale ?? (() => {}),
    t: (key: string, params?: TranslationParams) => translateForLocale(locale, key, params),
    formatNumber: (value: number | bigint | string, options?: Intl.NumberFormatOptions) => numberForLocale(locale, value, options),
    formatCurrency: (value: number | bigint | string, currency = 'MAD') => numberForLocale(locale, value, { style: 'currency', currency, maximumFractionDigits: 2 }),
    formatDate: (value: string | number | Date, options?: Intl.DateTimeFormatOptions) => dateForLocale(locale, value, options),
    formatRelativeTime: (value: string | number | Date) => relativeForLocale(locale, value),
  }), [locale, context?.setLocale]);
}
