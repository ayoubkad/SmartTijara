import React from 'react';
import { Skeleton } from '@/components/ui/skeleton';

export function ProductsSkeleton() {
  return (
    <div
      role="status"
      aria-busy="true"
      className="ui-page commerce-products-page animate-fade-in"
    >
      {/* ─── Top Header & Action Buttons ────────────────────────────────────── */}
      <div className="flex flex-col gap-4 sm:flex-row sm:items-center sm:justify-between">
        <div className="space-y-2">
          <Skeleton className="h-7 w-40 rounded-md" />
          <Skeleton className="h-4 w-64 rounded-md" />
        </div>
        <div className="flex flex-wrap items-center gap-3">
          <Skeleton className="h-9 w-28 rounded-lg" />
          <Skeleton className="h-9 w-28 rounded-lg" />
          <Skeleton className="h-9 w-36 rounded-lg" />
        </div>
      </div>

      {/* ─── 4 KPI Summary Cards ────────────────────────────────────────────── */}
      <div className="commerce-catalog-summary">
        {[0, 1, 2, 3].map((i) => (
          <div
            key={i}
            className="stat-card rounded-xl border border-slate-200/80 dark:border-white/10 bg-white dark:bg-white/[0.03] p-4 sm:p-5"
          >
            <div className="flex items-start justify-between gap-3">
              <div className="space-y-2.5">
                <Skeleton className="h-4 w-24 rounded-md" />
                <Skeleton className="h-7 w-20 rounded-md" />
              </div>
              <Skeleton className="h-8 w-8 rounded-lg shrink-0" />
            </div>
            <Skeleton className="mt-3 h-3 w-28 rounded-md" />
          </div>
        ))}
      </div>

      {/* ─── Main Product Collection Card (Toolbar + Table Rows) ────────────── */}
      <div className="card-solid commerce-product-collection overflow-hidden rounded-xl border border-slate-200/80 dark:border-white/10 bg-white dark:bg-white/[0.03]">
        {/* Search, Sort & Filter Chips Toolbar */}
        <div className="commerce-product-toolbar flex flex-col gap-3 border-b border-slate-200/80 dark:border-white/10 p-4 sm:p-5">
          <div className="flex flex-col items-center justify-between gap-3 sm:flex-row w-full">
            <Skeleton className="h-9 w-full sm:w-80 rounded-lg" />
            <Skeleton className="h-9 w-full sm:w-48 rounded-lg" />
          </div>
          <div className="flex flex-wrap items-center gap-1.5">
            <Skeleton className="h-7 w-20 rounded-full" />
            <Skeleton className="h-7 w-24 rounded-full" />
            <Skeleton className="h-7 w-24 rounded-full" />
            <Skeleton className="h-7 w-20 rounded-full" />
          </div>
        </div>

        {/* Table Header */}
        <div className="hidden sm:grid sm:grid-cols-[minmax(220px,2fr)_140px_96px_120px_84px] items-center gap-4 border-b border-slate-200/80 dark:border-white/10 bg-slate-50/80 dark:bg-white/[0.02] px-5 py-3">
          <Skeleton className="h-3.5 w-20 rounded-md" />
          <Skeleton className="h-3.5 w-24 rounded-md" />
          <Skeleton className="h-3.5 w-14 rounded-md ms-auto" />
          <Skeleton className="h-3.5 w-20 rounded-md ms-auto" />
          <Skeleton className="h-3.5 w-16 rounded-md ms-auto" />
        </div>

        {/* Table Rows */}
        <div className="divide-y divide-slate-200/60 dark:divide-white/10">
          {Array.from({ length: 6 }).map((_, i) => (
            <div
              key={i}
              className="grid grid-cols-1 sm:grid-cols-[minmax(220px,2fr)_140px_96px_120px_84px] items-center gap-4 px-5 py-3.5"
            >
              <div className="flex items-center gap-3 min-w-0">
                <Skeleton className="h-10 w-10 rounded-lg shrink-0" />
                <div className="min-w-0 flex-1 space-y-1.5">
                  <Skeleton className="h-4 w-40 max-w-full rounded-md" />
                  <Skeleton className="h-4 w-20 rounded-md" />
                </div>
              </div>
              <div className="hidden sm:flex items-center">
                <Skeleton className="h-6 w-24 rounded-md" />
              </div>
              <div className="hidden sm:flex justify-end">
                <Skeleton className="h-5 w-12 rounded-md" />
              </div>
              <div className="hidden sm:flex justify-end">
                <Skeleton className="h-5 w-20 rounded-md" />
              </div>
              <div className="hidden sm:flex items-center justify-end gap-1.5">
                <Skeleton className="h-8 w-8 rounded-lg" />
                <Skeleton className="h-8 w-8 rounded-lg" />
              </div>
            </div>
          ))}
        </div>
      </div>
    </div>
  );
}
export default ProductsSkeleton;
