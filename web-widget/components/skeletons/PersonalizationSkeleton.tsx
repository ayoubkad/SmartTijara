import React from 'react';
import { Skeleton } from '@/components/ui/skeleton';

export function PersonalizationSkeleton() {
  return (
    <div
      role="status"
      aria-busy="true"
      className="ui-page commerce-agent-page animate-fade-in"
    >
      {/* Two-Pane Studio Skeleton */}
      <div className="grid grid-cols-1 items-start gap-6 xl:grid-cols-[minmax(0,1.25fr)_400px]">
        <div className="ui-card p-5 sm:p-6 space-y-5">
          <Skeleton className="h-9 w-80 max-w-full rounded-lg" />
          <div className="grid grid-cols-1 gap-4 sm:grid-cols-2">
            <Skeleton className="h-10 w-full rounded-lg" />
            <Skeleton className="h-10 w-full rounded-lg" />
          </div>
          <Skeleton className="w-full min-h-[210px] rounded-xl" />
          <div className="flex items-center justify-between border-t border-border pt-4">
            <Skeleton className="h-4 w-40 rounded-md" />
            <Skeleton className="h-10 w-40 rounded-lg" />
          </div>
        </div>

        <aside className="ui-card overflow-hidden">
          <div className="p-4 border-b border-border flex items-center gap-3">
            <Skeleton className="h-9 w-9 rounded-full" />
            <div className="space-y-1.5">
              <Skeleton className="h-4 w-32 rounded-md" />
              <Skeleton className="h-3 w-24 rounded-md" />
            </div>
          </div>
          <div className="h-[340px] p-4 space-y-3">
            <Skeleton className="h-14 w-3/4 rounded-2xl" />
            <Skeleton className="ms-auto h-12 w-2/3 rounded-2xl" />
            <Skeleton className="h-16 w-4/5 rounded-2xl" />
          </div>
          <div className="p-3 border-t border-border flex gap-2">
            <Skeleton className="h-9 flex-1 rounded-lg" />
            <Skeleton className="h-9 w-9 rounded-lg" />
          </div>
        </aside>
      </div>
    </div>
  );
}
export default PersonalizationSkeleton;
