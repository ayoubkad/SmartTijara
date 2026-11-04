'use client';

import { useI18n } from '@/lib/i18n';

export default function ErrorPage({ reset }: { error: Error & { digest?: string }; reset: () => void }) {
  const { t } = useI18n();
  return <main className="min-h-screen flex flex-col items-center justify-center gap-4 p-6 text-center">
    <h1 className="text-xl font-semibold">{t('common.errorTitle')}</h1>
    <p role="alert">{t('common.errorHelp')}</p>
    <button type="button" className="btn-brand" onClick={reset}>{t('common.retry')}</button>
  </main>;
}
