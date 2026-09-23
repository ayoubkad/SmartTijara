'use client';

import React, { useEffect, useState } from 'react';
import { ChevronDown, ChevronUp, StickyNote } from 'lucide-react';

export function CustomerNotes({ conversationId }: { conversationId: string }) {
  const [isOpen, setIsOpen] = useState(false);
  useEffect(() => {
    setIsOpen(false);
  }, [conversationId]);
  return (
    <div className="border-b border-border bg-white px-4 sm:px-6">
      <button
        type="button"
        onClick={() => setIsOpen((value) => !value)}
        className="flex w-full items-center justify-between py-3 text-left"
      >
        <span className="flex items-center gap-2 text-sm font-bold text-foreground">
          <StickyNote className="h-4 w-4 text-amber-500" />
          Private notes
          <span className="rounded-full border border-border bg-muted px-2 py-0.5 text-xs font-bold uppercase tracking-wide text-muted-foreground">
            Coming soon
          </span>
        </span>
        {isOpen ? <ChevronUp className="h-4 w-4 text-muted-foreground" /> : <ChevronDown className="h-4 w-4 text-muted-foreground" />}
      </button>
      {isOpen && (
        <div className="pb-4">
          <textarea
            disabled
            rows={3}
            placeholder="Add a note about this customer (preferences, follow-up reminders, last call summary...)"
            className="input-premium w-full resize-none bg-muted text-sm"
          />
          <p className="mt-2 text-xs font-semibold text-muted-foreground">
            Notes will sync across your team once this feature is enabled.
          </p>
        </div>
      )}
    </div>
  );
}
