import { AlertTriangle, Bot, CheckCircle2, Flame, UserCheck, type LucideIcon } from 'lucide-react';
import type { BadgeTone } from '@/components/ui/commerce';
import { ConversationCounts, ConversationStatus, ConversationStatusFilter } from '@/lib/api';

export const TABS: Array<{
  value: ConversationStatusFilter;
  label: string;
  badgeClass: string;
  countKey: keyof ConversationCounts;
}> = [
  { value: 'ALL', label: 'Tous', badgeClass: 'bg-muted-foreground', countKey: 'all' },
  { value: 'REQUIRES_ATTENTION', label: 'Action requise', badgeClass: 'bg-destructive', countKey: 'requiresAttention' },
  { value: 'HOT_LEAD', label: 'Leads chauds', badgeClass: 'bg-warning', countKey: 'hotLead' },
  { value: 'AI_HANDLING', label: 'Géré par l’IA', badgeClass: 'bg-ai', countKey: 'aiHandling' },
  { value: 'HUMAN_TAKEN', label: 'Pris en charge', badgeClass: 'bg-info', countKey: 'humanTaken' },
  { value: 'RESOLVED', label: 'Résolu', badgeClass: 'bg-success', countKey: 'resolved' },
];

export const STATUS_META: Record<ConversationStatus, { label: string; tone: BadgeTone; icon: LucideIcon }> = {
  REQUIRES_ATTENTION: { label: 'Action requise', tone: 'danger', icon: AlertTriangle },
  HOT_LEAD: { label: 'Lead chaud', tone: 'warning', icon: Flame },
  AI_HANDLING: { label: 'Géré par l’IA', tone: 'ai', icon: Bot },
  HUMAN_TAKEN: { label: 'Pris en charge', tone: 'info', icon: UserCheck },
  RESOLVED: { label: 'Résolu', tone: 'success', icon: CheckCircle2 },
};
