import React from 'react';
import { Skeleton } from '@/components/ui/skeleton';

export function InstagramPostSkeleton() {
  return (
    <div
      role="status"
      aria-busy="true"
      className="rounded-xl border border-slate-200/80 dark:border-white/10 bg-white dark:bg-white/[0.03] p-3 shadow-xs space-y-3"
    >
      {/* Header: avatar + username */}
      <div className="flex items-center gap-2.5">
        <Skeleton className="h-8 w-8 rounded-full shrink-0" />
        <Skeleton className="h-3.5 w-24 rounded-md" />
      </div>

      {/* Square Media Block */}
      <div className="aspect-square w-full rounded-lg overflow-hidden bg-slate-100 dark:bg-white/[0.04]">
        <Skeleton className="h-full w-full rounded-lg" />
      </div>

      {/* Two stacked caption lines */}
      <div className="space-y-1.5 pt-1">
        <Skeleton className="h-3 w-11/12 rounded-md" />
        <Skeleton className="h-3 w-3/4 rounded-md" />
      </div>

      {/* Timestamp / Action info */}
      <div className="pt-1 flex items-center justify-between">
        <Skeleton className="h-2.5 w-16 rounded-md" />
        <Skeleton className="h-3 w-12 rounded-md" />
      </div>
    </div>
  );
}

export function InstagramMediaGridSkeleton({ count = 4 }: { count?: number }) {
  return (
    <div className="grid grid-cols-1 sm:grid-cols-2 md:grid-cols-3 lg:grid-cols-4 gap-3 py-2">
      {Array.from({ length: count }).map((_, i) => (
        <InstagramPostSkeleton key={i} />
      ))}
    </div>
  );
}
export default InstagramPostSkeleton;
