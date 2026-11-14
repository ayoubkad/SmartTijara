import React from 'react';
import { Skeleton } from '@/components/ui/skeleton';

export default function OrdersLoading() {
  return (
    <div className="ui-page" role="status" aria-busy="true">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <div className="space-y-2">
          <Skeleton className="h-7 w-40 rounded-lg" />
          <Skeleton className="h-4 w-72 rounded-md" />
        </div>
        <Skeleton className="h-9 w-44 rounded-lg" />
      </div>
      <div className="ui-card overflow-hidden p-4 space-y-4">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <Skeleton className="h-9 w-72 rounded-lg" />
          <div className="flex gap-2">
            <Skeleton className="h-8 w-20 rounded-full" />
            <Skeleton className="h-8 w-20 rounded-full" />
            <Skeleton className="h-8 w-20 rounded-full" />
          </div>
        </div>
        <div className="space-y-3 pt-2">
          {[0, 1, 2, 3, 4].map((idx) => (
            <Skeleton key={idx} className="h-14 w-full rounded-lg" />
          ))}
        </div>
      </div>
    </div>
  );
}
