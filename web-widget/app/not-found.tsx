'use client';

import Link from 'next/link';
import { useI18n } from '@/lib/i18n';

export default function NotFound() {
  const { t } = useI18n();
  return <main className="min-h-screen flex flex-col items-center justify-center gap-4 p-6 text-center">
    <h1 className="text-xl font-semibold">{t('common.notFound')}</h1>
    <Link href="/" className="btn-brand">{t('common.home')}</Link>
  </main>;
}
