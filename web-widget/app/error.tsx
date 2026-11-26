'use client';

import { AlertTriangle, RefreshCw } from 'lucide-react';
import { useI18n } from '@/lib/i18n';

export default function ErrorPage({ reset }: { error: Error & { digest?: string }; reset: () => void }) {
  const { t, locale } = useI18n();
  return (
    <main
      dir={locale === 'ar' ? 'rtl' : 'ltr'}
      className="min-h-screen flex flex-col items-center justify-center bg-background px-6 py-16 text-center text-foreground"
    >
      <div className="w-full max-w-md rounded-2xl border border-border bg-card p-8 shadow-lg">
        <div className="mx-auto flex h-12 w-12 items-center justify-center rounded-xl bg-destructive/10 text-destructive">
          <AlertTriangle className="h-6 w-6" aria-hidden="true" />
        </div>
        <h1 className="mt-4 text-xl font-semibold tracking-tight text-foreground">{t('common.errorTitle')}</h1>
        <p role="alert" className="mt-2 text-sm text-muted-foreground leading-relaxed">{t('common.errorHelp')}</p>
        <div className="mt-6">
          <button type="button" className="btn-brand px-5 py-2.5 text-sm" onClick={reset}>
            <RefreshCw className="h-4 w-4" aria-hidden="true" />
            {t('common.retry')}
          </button>
        </div>
      </div>
    </main>
  );
}
