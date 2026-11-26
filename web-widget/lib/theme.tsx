'use client';

import React, { createContext, useCallback, useContext, useEffect, useMemo, useState } from 'react';

export type ThemePreference = 'light' | 'dark' | 'system';
export type ResolvedTheme = 'light' | 'dark';

export const THEME_STORAGE_KEY = 'smarttijara_theme';

export const themeBootstrap = `(function(){try{var k='${THEME_STORAGE_KEY}',s=localStorage.getItem(k),d=s==='dark'||(s!=='light'&&window.matchMedia&&window.matchMedia('(prefers-color-scheme: dark)').matches),r=document.documentElement,m=document.querySelector('meta[name="color-scheme"]');r.classList.toggle('dark',d);r.dataset.theme=d?'dark':'light';r.style.colorScheme=d?'dark':'light';if(m)m.setAttribute('content',s==='light'||s==='dark'?s:'light dark');}catch(e){}})();`;

interface ThemeContextValue {
  theme: ThemePreference;
  resolvedTheme: ResolvedTheme;
  setTheme: (next: ThemePreference) => void;
  toggleTheme: () => void;
}

const ThemeContext = createContext<ThemeContextValue>({
  theme: 'system',
  resolvedTheme: 'light',
  setTheme: () => undefined,
  toggleTheme: () => undefined,
});

function resolveSystemTheme(): ResolvedTheme {
  if (typeof window === 'undefined' || typeof window.matchMedia !== 'function') return 'light';
  return window.matchMedia('(prefers-color-scheme: dark)').matches ? 'dark' : 'light';
}

function readInitialPreference(): ThemePreference {
  if (typeof window === 'undefined') return 'system';
  try {
    const saved = localStorage.getItem(THEME_STORAGE_KEY);
    if (saved === 'light' || saved === 'dark' || saved === 'system') return saved;
  } catch {}
  return 'system';
}

function readInitialResolvedTheme(): ResolvedTheme {
  if (typeof document !== 'undefined') {
    if (document.documentElement.dataset.theme === 'dark' || document.documentElement.classList.contains('dark')) {
      return 'dark';
    }
    if (document.documentElement.dataset.theme === 'light') {
      return 'light';
    }
  }
  const pref = readInitialPreference();
  return pref === 'system' ? resolveSystemTheme() : pref;
}

function applyDocumentTheme(resolved: ResolvedTheme, preference: ThemePreference): void {
  if (typeof document === 'undefined') return;
  const root = document.documentElement;
  root.classList.toggle('dark', resolved === 'dark');
  root.dataset.theme = resolved;
  root.style.colorScheme = resolved;
  const meta = document.querySelector('meta[name="color-scheme"]');
  if (meta) {
    meta.setAttribute('content', preference === 'system' ? 'light dark' : preference);
  }
}

export function ThemeProvider({ children }: { children: React.ReactNode }) {
  const [theme, setThemeState] = useState<ThemePreference>(readInitialPreference);
  const [resolvedTheme, setResolvedTheme] = useState<ResolvedTheme>(readInitialResolvedTheme);

  useEffect(() => {
    const pref = readInitialPreference();
    const resolved = pref === 'system' ? resolveSystemTheme() : pref;
    setThemeState(pref);
    setResolvedTheme(resolved);
    applyDocumentTheme(resolved, pref);
  }, []);

  useEffect(() => {
    if (typeof window === 'undefined') return;
    const media = typeof window.matchMedia === 'function' ? window.matchMedia('(prefers-color-scheme: dark)') : null;
    const handleMediaChange = () => {
      if (theme !== 'system' || !media) return;
      const nextResolved: ResolvedTheme = media.matches ? 'dark' : 'light';
      setResolvedTheme(nextResolved);
      applyDocumentTheme(nextResolved, 'system');
    };
    const handleStorage = (event: StorageEvent) => {
      if (event.key !== THEME_STORAGE_KEY) return;
      const nextPref: ThemePreference =
        event.newValue === 'light' || event.newValue === 'dark' ? event.newValue : 'system';
      const nextResolved = nextPref === 'system' ? resolveSystemTheme() : nextPref;
      setThemeState(nextPref);
      setResolvedTheme(nextResolved);
      applyDocumentTheme(nextResolved, nextPref);
    };
    media?.addEventListener?.('change', handleMediaChange);
    window.addEventListener('storage', handleStorage);
    return () => {
      media?.removeEventListener?.('change', handleMediaChange);
      window.removeEventListener('storage', handleStorage);
    };
  }, [theme]);

  const setTheme = useCallback((next: ThemePreference) => {
    const sys = resolveSystemTheme();
    const storedPreference: ThemePreference = next === sys ? 'system' : next;
    setThemeState(storedPreference);
    try {
      if (storedPreference === 'system') {
        localStorage.removeItem(THEME_STORAGE_KEY);
      } else {
        localStorage.setItem(THEME_STORAGE_KEY, storedPreference);
      }
    } catch {}
    const resolved = storedPreference === 'system' ? sys : storedPreference;
    setResolvedTheme(resolved);
    applyDocumentTheme(resolved, storedPreference);
  }, []);

  const toggleTheme = useCallback(() => {
    setTheme(resolvedTheme === 'dark' ? 'light' : 'dark');
  }, [resolvedTheme, setTheme]);

  const value = useMemo(
    () => ({ theme, resolvedTheme, setTheme, toggleTheme }),
    [theme, resolvedTheme, setTheme, toggleTheme],
  );

  return <ThemeContext.Provider value={value}>{children}</ThemeContext.Provider>;
}

export function useTheme(): ThemeContextValue {
  return useContext(ThemeContext);
}
