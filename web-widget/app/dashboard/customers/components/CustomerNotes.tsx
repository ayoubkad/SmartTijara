'use client';

import React, { useEffect, useState } from 'react';
import { ChevronDown, ChevronUp, StickyNote } from 'lucide-react';

export function CustomerNotes({ conversationId }: { conversationId: string }) {
  const [isOpen, setIsOpen] = useState(false);
  useEffect(() => {
    setIsOpen(false);
  }, [conversationId]);
  return (
    <div className="border-b border-slate-200 bg-white px-4 sm:px-6">
      <button
        type="button"
        onClick={() => setIsOpen((value) => !value)}
        className="flex w-full items-center justify-between py-3 text-left"
      >
        <span className="flex items-center gap-2 text-sm font-bold text-slate-950">
          <StickyNote className="h-4 w-4 text-amber-500" />
          Private notes
          <span className="rounded-full border border-slate-200 bg-slate-50 px-2 py-0.5 text-[10px] font-bold uppercase tracking-wide text-slate-500">
            Coming soon
          </span>
        </span>
        {isOpen ? <ChevronUp className="h-4 w-4 text-slate-400" /> : <ChevronDown className="h-4 w-4 text-slate-400" />}
      </button>
      {isOpen && (
        <div className="pb-4">
          <textarea
            disabled
            rows={3}
            placeholder="Add a note about this customer (preferences, follow-up reminders, last call summary...)"
            className="input-premium w-full resize-none bg-slate-50 text-sm"
          />
          <p className="mt-2 text-xs font-semibold text-slate-400">
            Notes will sync across your team once this feature is enabled.
          </p>
        </div>
      )}
    </div>
  );
}
