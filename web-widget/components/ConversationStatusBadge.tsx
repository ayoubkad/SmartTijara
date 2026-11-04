'use client';

import { useI18n } from '@/lib/i18n';
import { Clock3 } from 'lucide-react';
import type { ConversationStatus } from '@/lib/api';
import { STATUS_META } from '@/app/dashboard/customers/types';
import { Badge } from '@/components/ui/commerce';

/** Shared presentation for the overview, conversation list, header and context. */
export function ConversationStatusBadge({ status, className, presentation = 'icon' }: {
  status: ConversationStatus;
  className?: string;
  presentation?: 'icon' | 'dot';
}) {
  const { t } = useI18n();
  const meta = STATUS_META[status] ?? { label: "customers.ui.en_attente", tone: 'warning' as const, icon: Clock3 };
  const Icon = meta.icon;
  return <Badge tone={meta.tone} className={className} data-status={status} data-presentation={presentation}>
    {presentation === 'dot'
      ? <span className="h-1.5 w-1.5 shrink-0 rounded-full bg-current" aria-hidden="true" />
      : <Icon className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />}
    {t(meta.label)}
  </Badge>;
}
