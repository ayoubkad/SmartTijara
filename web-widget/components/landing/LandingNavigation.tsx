'use client';

import { useI18n } from '@/lib/i18n';
import { useTheme } from '@/lib/theme';

import type { ReactNode } from 'react';
import { useCallback, useEffect, useRef, useState } from 'react';
import Link from 'next/link';
import { ArrowLeft, Menu, Moon, Sun, X } from 'lucide-react';

export default function LandingNavigation({ brand }: { brand: ReactNode }) {
  const { t, locale, setLocale } = useI18n();
  const { toggleTheme } = useTheme();
  const links = [
    { href: '#how-it-works', label: t('landing.how.eyebrow') },
    { href: '#features', label: t('landing.labels.features') },
    { href: '#pricing', label: t('landing.labels.pricing') },
    { href: '#faq', label: t('landing.labels.questions') },
  ];

  const [open, setOpen] = useState(false);
  const [scrolled, setScrolled] = useState(false);
  const toggleRef = useRef<HTMLButtonElement>(null);
  const menuRef = useRef<HTMLElement>(null);
  const wasOpenRef = useRef(false);

  const closeMenu = useCallback(() => {
    setOpen(false);
  }, []);

  const handleAnchorClick = useCallback((event: React.MouseEvent<HTMLAnchorElement>, href: string) => {
    if (href.startsWith('#')) {
      const target = document.getElementById(href.slice(1));
      if (target) {
        event.preventDefault();
        setOpen(false);
        window.requestAnimationFrame(() => {
          target.scrollIntoView({ behavior: 'auto', block: 'start' });
          window.history.replaceState(null, '', href);
        });
        return;
      }
    }
    setOpen(false);
  }, []);

  useEffect(() => {
    const handleScroll = () => {
      setScrolled(window.scrollY > 20);
    };
    window.addEventListener('scroll', handleScroll, { passive: true });
    handleScroll();
    return () => window.removeEventListener('scroll', handleScroll);
  }, []);

  useEffect(() => {
    const desktop = window.matchMedia('(min-width: 1161px)');
    desktop.addEventListener('change', closeMenu);
    return () => desktop.removeEventListener('change', closeMenu);
  }, [closeMenu]);

  useEffect(() => {
    if (open) {
      wasOpenRef.current = true;
      const previousOverflow = document.body.style.overflow;
      document.body.style.overflow = 'hidden';

      const focusTimer = window.requestAnimationFrame(() => {
        const firstFocusable = menuRef.current?.querySelector<HTMLElement>(
          'button:not([disabled]), a[href], select:not([disabled]), [tabindex]:not([tabindex="-1"])',
        );
        firstFocusable?.focus();
      });

      const handleKeyDown = (event: KeyboardEvent) => {
        if (event.key === 'Escape') {
          event.preventDefault();
          setOpen(false);
          return;
        }
        if (event.key !== 'Tab' || !menuRef.current) return;
        const focusables = Array.from(
          menuRef.current.querySelectorAll<HTMLElement>(
            'button:not([disabled]), a[href], select:not([disabled]), [tabindex]:not([tabindex="-1"])',
          ),
        ).filter((el) => el.getClientRects().length > 0);
        if (focusables.length === 0) return;
        const first = focusables[0];
        const last = focusables[focusables.length - 1];
        if (event.shiftKey && document.activeElement === first) {
          event.preventDefault();
          last.focus();
        } else if (!event.shiftKey && document.activeElement === last) {
          event.preventDefault();
          first.focus();
        }
      };

      document.addEventListener('keydown', handleKeyDown);
      return () => {
        window.cancelAnimationFrame(focusTimer);
        document.body.style.overflow = previousOverflow;
        document.removeEventListener('keydown', handleKeyDown);
      };
    } else if (wasOpenRef.current) {
      wasOpenRef.current = false;
      toggleRef.current?.focus();
    }
  }, [open]);

  return (
    <header className={`landing-nav-shell${scrolled ? ' landing-nav-shell--scrolled' : ''}`}>
      <div className="landing-container landing-nav">
        {brand}
        <nav className="landing-nav-links" aria-label={t('landing.navigation.aria')}>
          {links.map((link) => (
            <a
              href={link.href}
              key={link.href}
              onClick={(e) => handleAnchorClick(e, link.href)}
            >
              {link.label}
            </a>
          ))}
        </nav>
        <div className="landing-nav-end">
          <div className="landing-nav-actions">
            <Link className="landing-login" href="/auth/login">
              {t('landing.actions.login')}
            </Link>
            <Link className="landing-button landing-button--nav" href="/auth/register">
              {t('landing.actions.try')}
              <ArrowLeft className="ltr:rotate-180" size={16} aria-hidden="true" />
            </Link>
          </div>
          <button type="button" className="landing-theme" aria-label={t('navigation.themeToggle')} onClick={toggleTheme}>
            <Sun className="hidden dark:block" size={18} aria-hidden="true" />
            <Moon className="dark:hidden" size={18} aria-hidden="true" />
          </button>
          <div className="landing-language">
            <select
              aria-label={t('common.language')}
              value={locale}
              onChange={event => setLocale(event.target.value === 'fr' ? 'fr' : 'ar')}
            >
              <option value="ar" lang="ar">{t('landing.language.ar')}</option>
              <option value="fr" lang="fr">{t('landing.language.fr')}</option>
            </select>
          </div>
          <button
            ref={toggleRef}
            className="landing-menu-toggle"
            type="button"
            aria-label={open ? t('landing.navigation.close') : t('landing.navigation.open')}
            aria-expanded={open}
            aria-controls="landing-mobile-menu"
            onClick={() => setOpen((prev) => !prev)}
          >
            {open ? <X size={20} aria-hidden="true" /> : <Menu size={20} aria-hidden="true" />}
          </button>
        </div>
      </div>

      {/* Mobile Backdrop */}
      {open && (
        <div
          className="landing-mobile-backdrop"
          aria-hidden="true"
          onClick={closeMenu}
        />
      )}

      {/* Mobile Sheet Panel */}
      <nav
        ref={menuRef}
        id="landing-mobile-menu"
        className={`landing-mobile-menu${open ? ' is-open' : ''}`}
        aria-label={t('landing.navigation.mobile')}
        hidden={!open}
      >
        <div className="landing-mobile-sheet-head">
          {brand}
          <button
            type="button"
            className="landing-mobile-close"
            aria-label={t('landing.navigation.close')}
            onClick={closeMenu}
          >
            <X size={20} aria-hidden="true" />
          </button>
        </div>

        <div className="landing-mobile-links">
          {links.map((link) => (
            <a
              href={link.href}
              key={link.href}
              onClick={(e) => handleAnchorClick(e, link.href)}
            >
              <span>{link.label}</span>
              <ArrowLeft className="ltr:rotate-180 opacity-60" size={16} aria-hidden="true" />
            </a>
          ))}
        </div>

        <div className="landing-mobile-ctas">
          <Link
            className="landing-button landing-button--secondary landing-mobile-cta-secondary"
            href="/auth/login"
            onClick={closeMenu}
          >
            {t('landing.actions.login')}
          </Link>
          <Link
            className="landing-button landing-button--primary landing-mobile-cta"
            href="/auth/register"
            onClick={closeMenu}
          >
            {t('landing.actions.try')}
            <ArrowLeft className="ltr:rotate-180" size={16} aria-hidden="true" />
          </Link>
        </div>
      </nav>
    </header>
  );
}
