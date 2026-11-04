'use client';

import { useI18n } from '@/lib/i18n';

import React, { useEffect, useState } from 'react';
import { ChevronDown, ChevronUp, StickyNote } from 'lucide-react';

export function CustomerNotes({ conversationId }: { conversationId: string }) {
  const { t } = useI18n();
  const [isOpen, setIsOpen] = useState(false);
  useEffect(() => {
    setIsOpen(false);
  }, [conversationId]);
  return (
    <div className="border-b border-border bg-white px-4 sm:px-6">
      <button
        type="button"
        onClick={() => setIsOpen((value) => !value)}
        className="flex w-full items-center justify-between py-3 text-start"
      >
        <span className="flex items-center gap-2 text-sm font-bold text-foreground">
          <StickyNote className="h-4 w-4 text-amber-500" />
          {t("customers.ui.private_notes")}<span className="rounded-full border border-border bg-muted px-2 py-0.5 text-xs font-bold uppercase tracking-wide text-muted-foreground">
            {t("customers.ui.coming_soon")}</span>
        </span>
        {isOpen ? <ChevronUp className="h-4 w-4 text-muted-foreground" /> : <ChevronDown className="h-4 w-4 text-muted-foreground" />}
      </button>
      {isOpen && (
        <div className="pb-4">
          <textarea
            disabled
            rows={3}
            placeholder={t("customers.ui.add_a_note_about_this_customer_preferences_follow_up_reminders_last_call_summary")}
            className="input-premium w-full resize-none bg-muted text-sm"
          />
          <p className="mt-2 text-xs font-semibold text-muted-foreground">
            {t("customers.ui.notes_will_sync_across_your_team_once_this_feature_is_enabled")}</p>
        </div>
      )}
    </div>
  );
}
