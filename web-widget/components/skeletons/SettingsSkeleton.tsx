import React from 'react';
import { Skeleton } from '@/components/ui/skeleton';

export function SettingsSkeleton() {
  return (
    <div
      role="status"
      aria-busy="true"
      className="ui-page commerce-settings-page animate-fade-in"
    >
      {/* ─── Page Header Bar ────────────────────────────────────────────────── */}
      <div className="space-y-2 mb-6">
        <Skeleton className="h-7 w-40 rounded-md" />
        <Skeleton className="h-4 w-72 rounded-md" />
      </div>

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
            <div className="rounded-xl border border-slate-200/80 bg-white p-5 shadow-xs space-y-4">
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
            </div>

            {/* Instagram Connection Card */}
            <div className="rounded-xl border border-slate-200/80 bg-white p-5 shadow-xs space-y-4">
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
            </div>
          </section>

          {/* Profile Form Card */}
          <section className="rounded-xl border border-slate-200/80 bg-white p-5 sm:p-6 shadow-xs space-y-6">
            <div className="space-y-1.5">
              <Skeleton className="h-5 w-40 rounded-md" />
              <Skeleton className="h-3.5 w-56 rounded-md" />
            </div>

            <div className="grid grid-cols-1 gap-6 sm:grid-cols-2">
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

            <div className="pt-4 border-t border-slate-100 flex items-center justify-between">
              <Skeleton className="h-3.5 w-32 rounded-md" />
              <Skeleton className="h-10 w-36 rounded-lg" />
            </div>
          </section>
        </div>
      </div>
    </div>
  );
}
export default SettingsSkeleton;
