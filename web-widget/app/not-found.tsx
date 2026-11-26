'use client';

import Link from 'next/link';
import { Compass, ArrowLeft, Store } from 'lucide-react';
import { useI18n } from '@/lib/i18n';

export default function NotFound() {
  const { t, locale } = useI18n();
  return (
    <main
      dir={locale === 'ar' ? 'rtl' : 'ltr'}
      className="min-h-screen flex flex-col items-center justify-center bg-background px-6 py-16 text-center text-foreground"
    >
      <div className="w-full max-w-md rounded-2xl border border-border bg-card p-8 shadow-lg">
        <div className="mx-auto flex h-14 w-14 items-center justify-center rounded-2xl bg-accent text-primary ring-1 ring-primary/15 dark:bg-emerald-500/15 dark:text-emerald-400">
          <Compass className="h-7 w-7" aria-hidden="true" />
        </div>
        <p className="mt-4 text-xs font-semibold uppercase tracking-widest text-muted-foreground tabular-nums">404</p>
        <h1 className="mt-1 text-xl font-semibold tracking-tight text-foreground">{t('common.notFound')}</h1>
        <p className="mt-2 text-sm text-muted-foreground leading-relaxed">{t('common.notFoundDescription')}</p>
        <div className="mt-6 flex flex-wrap items-center justify-center gap-3">
          <Link href="/dashboard" className="btn-brand px-4 py-2.5 text-sm">
            <Store className="h-4 w-4" aria-hidden="true" />
            {t('common.backToDashboard')}
          </Link>
          <Link href="/" className="btn-premium px-4 py-2.5 text-sm dark:bg-secondary dark:text-foreground dark:border-border">
            <ArrowLeft className="h-4 w-4 rtl:rotate-180" aria-hidden="true" />
            {t('common.home')}
          </Link>
        </div>
      </div>
    </main>
  );
}
