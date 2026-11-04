'use client';

import { useI18n } from '@/lib/i18n';
import LanguageSelector from '@/components/LanguageSelector';

import type { ReactNode } from 'react';
import { useEffect, useState } from 'react';
import Link from 'next/link';
import { ArrowLeft, Menu, X } from 'lucide-react';

export default function LandingNavigation({ brand }: { brand: ReactNode }) {
  const { t } = useI18n();
const links = [
  { href: '#product', label: t('landing.labels.product') },
  { href: '#features', label: t('landing.labels.features') },
  { href: '#how-it-works', label: t('landing.how.eyebrow') },
  { href: '#start', label: t('landing.actions.now') },
];

  const [open, setOpen] = useState(false);
  const [scrolled, setScrolled] = useState(false);

  useEffect(() => {
    const handleScroll = () => {
      setScrolled(window.scrollY > 20);
    };
    window.addEventListener('scroll', handleScroll, { passive: true });
    handleScroll();
    return () => window.removeEventListener('scroll', handleScroll);
  }, []);

  useEffect(() => {
    if (!open) return;
    const closeOnEscape = (event: KeyboardEvent) => {
      if (event.key === 'Escape') setOpen(false);
    };
    document.addEventListener('keydown', closeOnEscape);
    return () => document.removeEventListener('keydown', closeOnEscape);
  }, [open]);

  return (
    <header className={`landing-nav-shell${scrolled ? ' landing-nav-shell--scrolled' : ''}`}>
      <div className="landing-container landing-nav">
        {brand}
        <nav className="landing-nav-links" aria-label={t('landing.navigation.aria')}>
          {links.map((link) => (
            <a href={link.href} key={link.href}>
              {link.label}
            </a>
          ))}
        </nav>
        <div className="landing-nav-actions">
          <Link className="landing-login" href="/auth/login">
            {t('landing.actions.login')}</Link>
          <Link className="landing-button landing-button--nav" href="/auth/register">
            {t('landing.actions.try')}<ArrowLeft className="ltr:rotate-180" size={16} aria-hidden="true" />
          </Link>
        </div>
        <div className="landing-language"><LanguageSelector /></div>
        <button
          className="landing-menu-toggle"
          type="button"
          aria-label={open ? t('landing.navigation.close') : t('landing.navigation.open')}
          aria-expanded={open}
          aria-controls="landing-mobile-menu"
          onClick={() => setOpen(!open)}
        >
          {open ? <X size={23} aria-hidden="true" /> : <Menu size={23} aria-hidden="true" />}
        </button>
      </div>
      <nav
        id="landing-mobile-menu"
        className={`landing-mobile-menu${open ? ' is-open' : ''}`}
        aria-label={t('landing.navigation.mobile')}
        hidden={!open}
      >
        {links.map((link) => (
          <a href={link.href} key={link.href} onClick={() => setOpen(false)}>
            {link.label}
          </a>
        ))}
        <Link href="/auth/login" onClick={() => setOpen(false)}>
          {t('landing.actions.login')}</Link>
        <Link className="landing-mobile-cta" href="/auth/register" onClick={() => setOpen(false)}>
          {t('landing.actions.try')}<ArrowLeft className="ltr:rotate-180" size={16} aria-hidden="true" />
        </Link>
      </nav>
    </header>
  );
}
