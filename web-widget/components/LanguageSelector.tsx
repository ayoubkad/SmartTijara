'use client';

import React, { useId, useState, useRef, useEffect, useCallback } from 'react';
import { ChevronDown, Languages, Check } from 'lucide-react';
import { useI18n } from '@/lib/i18n';

interface LanguageOption {
  code: 'ar' | 'fr';
  label: string;
  subLabel: string;
  badge: string;
}

const LANGUAGES: LanguageOption[] = [
  { code: 'ar', label: 'العربية', subLabel: 'المغرب', badge: 'AR' },
  { code: 'fr', label: 'Français', subLabel: 'France', badge: 'FR' },
];

export default function LanguageSelector() {
  const { locale, setLocale, t } = useI18n();
  const id = useId();
  const [isOpen, setIsOpen] = useState(false);
  const containerRef = useRef<HTMLDivElement>(null);
  const triggerRef = useRef<HTMLButtonElement>(null);
  const selectRef = useRef<HTMLSelectElement>(null);

  const currentLanguage = LANGUAGES.find((l) => l.code === locale) || LANGUAGES[0];

  const handleSelectLanguage = useCallback((code: 'ar' | 'fr') => {
    setLocale(code);
    setIsOpen(false);
    if (selectRef.current) {
      selectRef.current.value = code;
      selectRef.current.dispatchEvent(new Event('change', { bubbles: true }));
    }
    triggerRef.current?.focus();
  }, [setLocale]);

  // Synchronize when tests or programmatic changes trigger the hidden select
  const handleNativeChange = (event: React.ChangeEvent<HTMLSelectElement>) => {
    const nextLocale = event.target.value as 'ar' | 'fr';
    setLocale(nextLocale);
  };

  // Close dropdown on outside click
  useEffect(() => {
    if (!isOpen) return;
    const handlePointerDown = (event: MouseEvent | TouchEvent) => {
      if (containerRef.current && !containerRef.current.contains(event.target as Node)) {
        setIsOpen(false);
      }
    };
    document.addEventListener('mousedown', handlePointerDown);
    document.addEventListener('touchstart', handlePointerDown);
    return () => {
      document.removeEventListener('mousedown', handlePointerDown);
      document.removeEventListener('touchstart', handlePointerDown);
    };
  }, [isOpen]);

  // Keyboard navigation
  const handleKeyDown = (event: React.KeyboardEvent) => {
    if (event.key === 'Escape') {
      setIsOpen(false);
      triggerRef.current?.focus();
    } else if (event.key === 'ArrowDown' || event.key === 'ArrowUp') {
      event.preventDefault();
      if (!isOpen) {
        setIsOpen(true);
      } else {
        const nextCode = locale === 'ar' ? 'fr' : 'ar';
        handleSelectLanguage(nextCode);
      }
    }
  };

  return (
    <div
      ref={containerRef}
      className="locale-selector relative inline-flex items-center text-start"
      onKeyDown={handleKeyDown}
    >
      {/* Hidden native select for test automation (page.locator('.locale-selector select')) & form accessibility */}
      <label className="sr-only" htmlFor={id}>{t('common.language')}</label>
      <select
        ref={selectRef}
        id={id}
        lang={locale}
        value={locale}
        onChange={handleNativeChange}
        tabIndex={-1}
        aria-hidden="true"
        className="sr-only absolute pointer-events-none opacity-0 w-px h-px overflow-hidden"
      >
        <option value="ar" lang="ar">العربية</option>
        <option value="fr" lang="fr">Français</option>
      </select>

      {/* Visual Trigger Button - Hairline border, zero outline-offset clipping */}
      <button
        ref={triggerRef}
        type="button"
        onClick={() => setIsOpen((prev) => !prev)}
        aria-haspopup="listbox"
        aria-expanded={isOpen}
        aria-label={t('common.language')}
        data-open={isOpen}
        className="locale-selector__trigger group flex h-9 items-center gap-2 rounded-lg border px-2.5 sm:px-3 text-xs sm:text-sm font-medium transition-all !outline-none focus:!outline-none"
      >
        <Languages className="locale-selector__icon h-3.5 w-3.5 shrink-0 transition-colors" aria-hidden="true" />
        <span className="locale-selector__current font-semibold">{currentLanguage.label}</span>
        <ChevronDown
          className={`locale-selector__chevron h-3 w-3 shrink-0 transition-transform duration-200 ${isOpen ? 'rotate-180' : ''}`}
          aria-hidden="true"
        />
      </button>

      {/* Optimized Floating Language List - Enterprise SaaS Card */}
      {isOpen && (
        <div
          role="listbox"
          aria-label={t('common.language')}
          className="locale-selector__menu absolute end-0 top-full mt-1.5 z-50 min-w-[170px] w-44 rounded-xl border p-1 shadow-lg backdrop-blur-md animate-in fade-in-0 zoom-in-95 focus:outline-none"
        >
          <div className="locale-selector__menu-header px-2.5 py-1 text-[11px] font-semibold uppercase tracking-wider">
            {t('common.language')}
          </div>
          <div className="space-y-0.5">
            {LANGUAGES.map((lang) => {
              const isSelected = locale === lang.code;
              return (
                <button
                  key={lang.code}
                  type="button"
                  role="option"
                  aria-selected={isSelected}
                  onClick={() => handleSelectLanguage(lang.code)}
                  className={`locale-selector__option flex w-full items-center justify-between rounded-lg px-2.5 py-2 text-xs sm:text-sm font-medium transition-colors text-start ${
                    isSelected ? 'is-selected' : ''
                  }`}
                >
                  <div className="flex items-center gap-2 min-w-0">
                    <span className="truncate">{lang.label}</span>
                    <span className="locale-selector__badge text-[10px] font-semibold px-1.5 py-0.2 rounded">
                      {lang.badge}
                    </span>
                  </div>
                  {isSelected && (
                    <Check className="locale-selector__check h-3.5 w-3.5 shrink-0" aria-hidden="true" />
                  )}
                </button>
              );
            })}
          </div>
        </div>
      )}
    </div>
  );
}
