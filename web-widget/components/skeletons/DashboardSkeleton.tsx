import React from 'react';
import { Skeleton } from '@/components/ui/skeleton';

export function DashboardSkeleton() {
  return (
    <div
      role="status"
      aria-busy="true"
      className="mx-auto max-w-7xl space-y-6 p-4 sm:p-6 lg:p-8 animate-fade-in"
    >
      {/* ─── Top Header & Action Bar ────────────────────────────────────────── */}
      <div className="flex flex-col gap-4 sm:flex-row sm:items-center sm:justify-between">
        <div className="space-y-2">
          <Skeleton className="h-7 w-48 rounded-md" />
          <Skeleton className="h-4 w-72 rounded-md" />
        </div>
        <div className="flex items-center gap-3">
          <Skeleton className="h-7 w-28 rounded-full" />
          <Skeleton className="h-9 w-32 rounded-lg" />
        </div>
      </div>

      {/* ─── Follow-ups Banner ─────────────────────────────────────────────── */}
      <section className="commerce-followups">
        <div className="commerce-followups__intro">
          <Skeleton className="h-5 w-24 rounded-md mb-2" />
          <Skeleton className="h-3.5 w-36 rounded-md" />
        </div>
        {[0, 1].map((i) => (
          <div key={i} className="commerce-followup">
            <Skeleton className="h-10 w-10 rounded-lg shrink-0" />
            <div className="min-w-0 flex-1 space-y-2">
              <div className="flex items-center gap-2">
                <Skeleton className="h-6 w-8 rounded-md" />
                <Skeleton className="h-4 w-28 rounded-md" />
              </div>
              <Skeleton className="h-3 w-36 rounded-md" />
              <div className="flex gap-2 pt-1">
                <Skeleton className="h-6 w-20 rounded-md" />
                <Skeleton className="h-6 w-20 rounded-md" />
              </div>
            </div>
          </div>
        ))}
      </section>

      {/* ─── 4 KPI Metric Cards Grid ───────────────────────────────────────── */}
      <section className="commerce-kpis">
        {[0, 1, 2, 3].map((i) => (
          <div key={i} className="commerce-metric">
            <div className="commerce-metric__heading">
              <Skeleton className="h-4 w-24 rounded-md" />
              <Skeleton className="h-7 w-7 rounded-lg" />
            </div>
            <Skeleton className="my-2 h-9 w-32 rounded-md" />
            <Skeleton className="h-3 w-28 rounded-md" />
          </div>
        ))}
      </section>

      {/* ─── Orders Evolution Chart + Activity Card ────────────────────────── */}
      <section className="commerce-overview-grid">
        <div className="lg:col-span-2 ui-card p-5 flex flex-col justify-between space-y-4">
          <div className="flex items-center justify-between">
            <div className="space-y-1.5">
              <Skeleton className="h-5 w-40 rounded-md" />
              <Skeleton className="h-3.5 w-56 rounded-md" />
            </div>
            <Skeleton className="h-6 w-20 rounded-full" />
          </div>

          <div className="h-56 w-full rounded-lg bg-slate-50/70 dark:bg-white/[0.03] p-4 flex flex-col justify-between border border-slate-200/80 dark:border-white/10">
            <div className="space-y-8 pt-2">
              <div className="border-b border-dashed border-slate-200/70 dark:border-white/10 w-full" />
              <div className="border-b border-dashed border-slate-200/70 dark:border-white/10 w-full" />
              <div className="border-b border-dashed border-slate-200/70 dark:border-white/10 w-full" />
            </div>
            <div className="grid grid-cols-7 gap-2 pt-4">
              {[0, 1, 2, 3, 4, 5, 6].map((tick) => (
                <div key={tick} className="flex flex-col items-center gap-1.5">
                  <Skeleton className="h-3.5 w-10 rounded-md" />
                  <Skeleton className="h-3 w-5 rounded-md" />
                </div>
              ))}
            </div>
          </div>
        </div>

        <div className="ui-card commerce-activity p-5 flex flex-col justify-between space-y-4">
          <div className="space-y-1.5">
            <Skeleton className="h-5 w-36 rounded-md" />
            <Skeleton className="h-3.5 w-44 rounded-md" />
          </div>
          <div className="space-y-4 pt-2">
            {[0, 1, 2].map((i) => (
              <div key={i} className="flex items-center justify-between">
                <div className="flex items-center gap-3">
                  <Skeleton className="h-8 w-8 rounded-lg" />
                  <div className="space-y-1.5">
                    <Skeleton className="h-4 w-24 rounded-md" />
                    <Skeleton className="h-3 w-16 rounded-md" />
                  </div>
                </div>
                <Skeleton className="h-6 w-8 rounded-md" />
              </div>
            ))}
          </div>
          <div className="pt-4 border-t border-slate-200/80 dark:border-white/10 space-y-2">
            <Skeleton className="h-3 w-48 rounded-md" />
            <Skeleton className="h-4 w-32 rounded-md" />
          </div>
        </div>
      </section>

      {/* ─── Bottom Widgets (Recent Conversations + Products Preview) ──────── */}
      <section className="commerce-overview-grid">
        <div className="lg:col-span-2 ui-card p-5 flex flex-col justify-between space-y-4">
          <div className="flex items-center justify-between mb-2">
            <div className="space-y-1.5">
              <Skeleton className="h-5 w-44 rounded-md" />
              <Skeleton className="h-3.5 w-60 rounded-md" />
            </div>
            <Skeleton className="h-4 w-20 rounded-md" />
          </div>

          <div className="divide-y divide-slate-200/70 dark:divide-white/10">
            {[0, 1, 2, 3].map((row) => (
              <div key={row} className="py-3.5 flex items-center justify-between">
                <div className="flex items-center gap-3">
                  <Skeleton className="h-9 w-9 rounded-full" />
                  <div className="space-y-1.5">
                    <Skeleton className="h-4 w-28 rounded-md" />
                    <Skeleton className="h-3 w-44 rounded-md" />
                  </div>
                </div>
                <div className="flex items-center gap-4">
                  <Skeleton className="h-3 w-16 rounded-md" />
                  <Skeleton className="h-6 w-20 rounded-full" />
                </div>
              </div>
            ))}
          </div>
          <div className="pt-2 flex items-center justify-between text-xs">
            <Skeleton className="h-3 w-28 rounded-md" />
          </div>
        </div>

        <div className="ui-card p-5 flex flex-col justify-between space-y-4">
          <div className="flex items-center justify-between mb-2">
            <Skeleton className="h-5 w-28 rounded-md" />
            <Skeleton className="h-4 w-16 rounded-md" />
          </div>

          <div className="space-y-2.5">
            {[0, 1, 2].map((prod) => (
              <div
                key={prod}
                className="flex items-center justify-between p-2.5 rounded-lg bg-slate-50/50 dark:bg-white/[0.03] border border-slate-200/70 dark:border-white/10"
              >
                <div className="flex items-center gap-2.5 min-w-0">
                  <Skeleton className="h-8 w-8 rounded-lg shrink-0" />
                  <div className="space-y-1.5 min-w-0">
                    <Skeleton className="h-4 w-28 rounded-md" />
                    <Skeleton className="h-3 w-20 rounded-md" />
                  </div>
                </div>
              </div>
            ))}
          </div>

          <div className="pt-3 border-t border-slate-200/80 dark:border-white/10 flex items-center justify-between">
            <Skeleton className="h-4 w-20 rounded-md" />
            <Skeleton className="h-4 w-24 rounded-md" />
          </div>
        </div>
      </section>
    </div>
  );
}
export default DashboardSkeleton;
