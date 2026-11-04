import React from 'react';
import { Loader2 } from 'lucide-react';

export function LoadingState({ label }: { label: string }) {
  return (
    <div role="status" className="flex h-full min-h-[220px] flex-col items-center justify-center text-sm font-semibold text-muted-foreground">
      <Loader2 className="mb-3 h-6 w-6 animate-spin text-brand-600" />
      {label}
    </div>
  );
}
