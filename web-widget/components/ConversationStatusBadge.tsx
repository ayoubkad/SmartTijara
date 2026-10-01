import { Clock3 } from 'lucide-react';
import type { ConversationStatus } from '@/lib/api';
import { STATUS_META } from '@/app/dashboard/customers/types';
import { Badge } from '@/components/ui/commerce';

/** Shared presentation for the overview, conversation list, header and context. */
export function ConversationStatusBadge({ status, className }: { status: ConversationStatus; className?: string }) {
  const meta = STATUS_META[status] ?? { label: 'En attente', tone: 'warning' as const, icon: Clock3 };
  const Icon = meta.icon;
  return <Badge tone={meta.tone} className={className}><Icon className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />{meta.label}</Badge>;
}
