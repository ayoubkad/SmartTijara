'use client';

import type { ReactNode } from 'react';
import { useEffect, useState } from 'react';
import Link from 'next/link';
import { ArrowLeft, Menu, X } from 'lucide-react';

const links = [
  { href: '#product', label: 'المنتج' },
  { href: '#features', label: 'المميزات' },
  { href: '#how-it-works', label: 'كيفاش كتخدم' },
  { href: '#start', label: 'بدا دابا' },
];

export default function LandingNavigation({ brand }: { brand: ReactNode }) {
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
        <nav className="landing-nav-links" aria-label="التنقل الرئيسي">
          {links.map((link) => (
            <a href={link.href} key={link.href}>
              {link.label}
            </a>
          ))}
        </nav>
        <div className="landing-nav-actions">
          <Link className="landing-login" href="/auth/login">
            تسجيل الدخول
          </Link>
          <Link className="landing-button landing-button--nav" href="/auth/register">
            جرّب SmartTijara <ArrowLeft size={16} aria-hidden="true" />
          </Link>
        </div>
        <button
          className="landing-menu-toggle"
          type="button"
          aria-label={open ? 'سد القائمة' : 'حل القائمة'}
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
        aria-label="التنقل على الهاتف"
        hidden={!open}
      >
        {links.map((link) => (
          <a href={link.href} key={link.href} onClick={() => setOpen(false)}>
            {link.label}
          </a>
        ))}
        <Link href="/auth/login" onClick={() => setOpen(false)}>
          تسجيل الدخول
        </Link>
        <Link className="landing-mobile-cta" href="/auth/register" onClick={() => setOpen(false)}>
          جرّب SmartTijara <ArrowLeft size={16} aria-hidden="true" />
        </Link>
      </nav>
    </header>
  );
}
