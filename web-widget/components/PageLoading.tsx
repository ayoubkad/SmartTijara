'use client';

import { useI18n } from '@/lib/i18n';
interface PageLoadingProps {
  title?: string;
  withSidebar?: boolean;
}

export function PageLoading({ title, withSidebar = false }: PageLoadingProps) {
  const { t } = useI18n();
  return (
    <div className="flex min-h-screen bg-background" aria-busy="true" aria-live="polite">
      {withSidebar && <div className="hidden w-64 border-e border-sidebar-border bg-sidebar lg:block" />}
      <main className="mx-auto w-full max-w-7xl space-y-6 p-6 sm:p-8">
        <span className="sr-only">{title ?? t('navigation.loading')}</span>
        <div className="skeleton h-8 w-52" />
        <div className="skeleton h-5 w-80 max-w-full" />
        <div className="grid gap-4 sm:grid-cols-2 xl:grid-cols-4">
          {[0, 1, 2, 3].map((item) => <div key={item} className="skeleton h-32" />)}
        </div>
        <div className="skeleton h-80 w-full" />
      </main>
    </div>
  );
}
