'use client';

import { useI18n } from '@/lib/i18n';
import { Clock3, PauseCircle } from 'lucide-react';
import type { ConversationStatus } from '@/lib/api';
import { STATUS_META } from '@/app/dashboard/customers/types';
import { Badge } from '@/components/ui/commerce';

/** Shared presentation for the overview, conversation list, header and context. */
export function ConversationStatusBadge({
  status,
  className,
  presentation = 'icon',
  isChannelAiPaused = false,
}: {
  status: ConversationStatus;
  className?: string;
  presentation?: 'icon' | 'dot';
  isChannelAiPaused?: boolean;
}) {
  const { t } = useI18n();
  if (isChannelAiPaused && status === 'AI_HANDLING') {
    return (
      <Badge
        tone="warning"
        className={`${className ?? ''} bg-amber-50 text-amber-800 border-amber-200/90`.trim()}
        data-status={status}
        data-ai-paused="true"
        data-presentation={presentation}
      >
        {presentation === 'dot'
          ? <span className="h-1.5 w-1.5 shrink-0 rounded-full bg-amber-500" aria-hidden="true" />
          : <PauseCircle className="h-3.5 w-3.5 shrink-0 text-amber-600" aria-hidden="true" />}
        {t("customers.ui.ia_en_pause")}
      </Badge>
    );
  }
  const meta = STATUS_META[status] ?? { label: "customers.ui.en_attente", tone: 'warning' as const, icon: Clock3 };
  const Icon = meta.icon;
  return <Badge tone={meta.tone} className={className} data-status={status} data-presentation={presentation}>
    {presentation === 'dot'
      ? <span className="h-1.5 w-1.5 shrink-0 rounded-full bg-current" aria-hidden="true" />
      : <Icon className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />}
    {t(meta.label)}
  </Badge>;
}
