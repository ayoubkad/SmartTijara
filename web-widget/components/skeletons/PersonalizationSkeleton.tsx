import React from 'react';
import { Skeleton } from '@/components/ui/skeleton';

export function PersonalizationSkeleton() {
  return (
    <div
      role="status"
      aria-busy="true"
      className="ui-page commerce-agent-page animate-fade-in"
    >
      {/* ─── Page Header Bar ────────────────────────────────────────────────── */}
      <div className="space-y-2 mb-6">
        <Skeleton className="h-7 w-48 rounded-md" />
        <Skeleton className="h-4 w-72 rounded-md" />
      </div>

      <div className="commerce-agent-grid">
        {/* Main Editor Card */}
        <div className="rounded-xl border border-slate-200/80 bg-white p-5 sm:p-6 shadow-xs min-w-0 space-y-6">
          {/* Card Header */}
          <div className="flex items-center gap-3">
            <Skeleton className="h-10 w-10 rounded-lg shrink-0" />
            <div className="space-y-1.5">
              <Skeleton className="h-5 w-40 rounded-md" />
              <Skeleton className="h-3.5 w-56 rounded-md" />
            </div>
          </div>

          <div className="space-y-5">
            <div className="space-y-2">
              <div className="flex items-center justify-between">
                <Skeleton className="h-4 w-28 rounded-md" />
                <Skeleton className="h-3.5 w-24 rounded-md" />
              </div>

              {/* Template snippets pills */}
              <div className="flex flex-wrap items-center gap-2 pb-1">
                <Skeleton className="h-7 w-32 rounded-full" />
                <Skeleton className="h-7 w-28 rounded-full" />
                <Skeleton className="h-7 w-36 rounded-full" />
              </div>

              {/* Large Textarea Block */}
              <Skeleton className="w-full min-h-[220px] rounded-xl" />

              {/* Counter / Bar */}
              <div className="space-y-1.5 pt-1">
                <Skeleton className="h-1.5 w-full rounded-full" />
                <div className="flex items-center justify-between">
                  <Skeleton className="h-3 w-28 rounded-md" />
                  <Skeleton className="h-3 w-16 rounded-md" />
                </div>
              </div>
            </div>

            {/* Footer */}
            <div className="commerce-form-footer pt-3 border-t border-slate-100 flex items-center justify-between">
              <Skeleton className="h-3.5 w-40 rounded-md" />
              <Skeleton className="h-10 w-36 rounded-lg" />
            </div>
          </div>
        </div>

        {/* Side Guidance Card */}
        <aside className="commerce-agent-guide rounded-xl border border-slate-200/80 bg-slate-50/80 p-5 shadow-xs">
          <div className="mb-4 space-y-1.5">
            <Skeleton className="h-5 w-36 rounded-md" />
            <Skeleton className="h-3.5 w-48 rounded-md" />
          </div>

          <div className="space-y-3.5">
            {[0, 1, 2].map((i) => (
              <div
                key={i}
                className="flex items-start gap-3 rounded-lg border border-slate-200/60 bg-white p-3.5 shadow-xs"
              >
                <Skeleton className="h-8 w-8 rounded-lg shrink-0" />
                <div className="min-w-0 flex-1 space-y-1.5">
                  <Skeleton className="h-4 w-24 rounded-md" />
                  <Skeleton className="h-3 w-40 rounded-md" />
                </div>
              </div>
            ))}
          </div>
        </aside>
      </div>
    </div>
  );
}
export default PersonalizationSkeleton;
