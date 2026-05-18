import React from 'react';
import { MessageCircle } from 'lucide-react';

export function EmptyState() {
  return (
    <div className="flex h-full min-h-[260px] flex-col items-center justify-center px-6 text-center">
      <MessageCircle className="h-9 w-9 text-slate-300" />
      <p className="mt-3 text-sm font-semibold text-slate-500">No conversations in this view</p>
    </div>
  );
}
