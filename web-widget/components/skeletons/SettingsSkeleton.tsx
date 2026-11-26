import React from 'react';
import { Skeleton } from '@/components/ui/skeleton';

export function SettingsSkeleton() {
  return (
    <div
      role="status"
      aria-busy="true"
      className="ui-page commerce-settings-page animate-fade-in"
    >
      <div className="commerce-settings-grid">
        {/* Navigation Sidebar */}
        <nav className="commerce-settings-nav space-y-1.5" aria-hidden="true">
          <Skeleton className="h-10 w-full rounded-lg" />
          <Skeleton className="h-10 w-full rounded-lg" />
          <Skeleton className="h-10 w-full rounded-lg" />
        </nav>

        {/* Main Content Area */}
        <div className="min-w-0 space-y-6">
          {/* Channel Connections section */}
          <section className="commerce-settings-connections space-y-4">
            <div className="commerce-panel-heading space-y-1.5">
              <Skeleton className="h-5 w-36 rounded-md" />
              <Skeleton className="h-3.5 w-64 rounded-md" />
            </div>

            {/* WhatsApp Connection Card */}
            <div className="ui-card rounded-xl border border-slate-200/80 dark:border-white/10 bg-white dark:bg-white/[0.03] p-5 space-y-4">
              <div className="flex flex-wrap items-center justify-between gap-3">
                <div className="flex items-center gap-3">
                  <Skeleton className="h-10 w-10 rounded-xl shrink-0" />
                  <div className="space-y-1.5">
                    <Skeleton className="h-4 w-28 rounded-md" />
                    <Skeleton className="h-3 w-40 rounded-md" />
                  </div>
                </div>
                <div className="flex items-center gap-2">
                  <Skeleton className="h-6 w-24 rounded-full" />
                  <Skeleton className="h-9 w-28 rounded-lg" />
                </div>
              </div>
              <div className="border-t border-slate-200/80 dark:border-white/10 pt-3 flex items-center justify-between gap-3">
                <div className="space-y-1.5">
                  <Skeleton className="h-4 w-36 rounded-md" />
                  <Skeleton className="h-3 w-56 rounded-md" />
                </div>
                <Skeleton className="h-6 w-11 rounded-full shrink-0" />
              </div>
            </div>

            {/* Instagram Connection Card */}
            <div className="ui-card rounded-xl border border-slate-200/80 dark:border-white/10 bg-white dark:bg-white/[0.03] p-5 space-y-4">
              <div className="flex flex-wrap items-center justify-between gap-3">
                <div className="flex items-center gap-3">
                  <Skeleton className="h-10 w-10 rounded-xl shrink-0" />
                  <div className="space-y-1.5">
                    <Skeleton className="h-4 w-28 rounded-md" />
                    <Skeleton className="h-3 w-40 rounded-md" />
                  </div>
                </div>
                <div className="flex items-center gap-2">
                  <Skeleton className="h-6 w-24 rounded-full" />
                  <Skeleton className="h-9 w-28 rounded-lg" />
                </div>
              </div>
              <div className="border-t border-slate-200/80 dark:border-white/10 pt-3 flex items-center justify-between gap-3">
                <div className="space-y-1.5">
                  <Skeleton className="h-4 w-36 rounded-md" />
                  <Skeleton className="h-3 w-56 rounded-md" />
                </div>
                <Skeleton className="h-6 w-11 rounded-full shrink-0" />
              </div>
            </div>
          </section>

          {/* Profile Form Card */}
          <section className="ui-card rounded-xl border border-slate-200/80 dark:border-white/10 bg-white dark:bg-white/[0.03] p-5 sm:p-6 space-y-6">
            <div className="space-y-1.5">
              <Skeleton className="h-5 w-40 rounded-md" />
              <Skeleton className="h-3.5 w-56 rounded-md" />
            </div>

            <div className="grid grid-cols-1 gap-5 sm:grid-cols-2">
              <div className="space-y-2">
                <Skeleton className="h-3.5 w-24 rounded-md" />
                <Skeleton className="h-10 w-full rounded-lg" />
              </div>

              <div className="space-y-2">
                <Skeleton className="h-3.5 w-28 rounded-md" />
                <Skeleton className="h-10 w-full rounded-lg" />
              </div>

              <div className="space-y-2 sm:col-span-2">
                <Skeleton className="h-3.5 w-36 rounded-md" />
                <Skeleton className="h-10 w-full rounded-lg" />
              </div>
            </div>

            <div className="pt-4 border-t border-slate-200/80 dark:border-white/10 flex items-center justify-end">
              <Skeleton className="h-10 w-36 rounded-lg" />
            </div>
          </section>

          {/* Subscription Plan Card */}
          <section className="ui-card rounded-xl border border-slate-200/80 dark:border-white/10 bg-white dark:bg-white/[0.03] p-5 sm:p-6">
            <div className="flex items-start gap-4">
              <Skeleton className="h-11 w-11 rounded-xl shrink-0" />
              <div className="min-w-0 flex-1 space-y-3">
                <div className="flex items-center gap-2.5">
                  <Skeleton className="h-5 w-32 rounded-md" />
                  <Skeleton className="h-5 w-16 rounded-md" />
                </div>
                <Skeleton className="h-4 w-48 rounded-md" />
                <Skeleton className="h-11 w-full rounded-xl" />
              </div>
            </div>
          </section>
        </div>
      </div>
    </div>
  );
}
export default SettingsSkeleton;
