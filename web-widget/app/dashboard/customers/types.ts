import { ConversationCounts, ConversationStatus, ConversationStatusFilter } from '@/lib/api';

export const TABS: Array<{
  value: ConversationStatusFilter;
  label: string;
  badgeClass: string;
  countKey: keyof ConversationCounts;
}> = [
  { value: 'ALL', label: 'Tous', badgeClass: 'bg-slate-400', countKey: 'all' },
  { value: 'REQUIRES_ATTENTION', label: 'Action requise', badgeClass: 'bg-red-500', countKey: 'requiresAttention' },
  { value: 'HOT_LEAD', label: 'Leads chauds', badgeClass: 'bg-amber-500', countKey: 'hotLead' },
  { value: 'AI_HANDLING', label: 'Géré par l’IA', badgeClass: 'bg-ai', countKey: 'aiHandling' },
  { value: 'HUMAN_TAKEN', label: 'Pris en charge', badgeClass: 'bg-primaire', countKey: 'humanTaken' },
  { value: 'RESOLVED', label: 'Résolu', badgeClass: 'bg-emerald-500', countKey: 'resolved' },
];

export const STATUS_META: Record<ConversationStatus, { label: string; className: string; dotClass: string }> = {
  REQUIRES_ATTENTION: {
    label: 'Action requise',
    className: 'border-destructive/20 bg-destructive/10 text-destructive',
    dotClass: 'bg-red-500',
  },
  HOT_LEAD: {
    label: 'Lead chaud',
    className: 'border-warning/20 bg-warning/10 text-warning',
    dotClass: 'bg-amber-500',
  },
  AI_HANDLING: {
    label: 'Géré par l’IA',
    className: 'border-ai/20 bg-ai/10 text-ai',
    dotClass: 'bg-ai',
  },
  HUMAN_TAKEN: {
    label: 'Pris en charge',
    className: 'border-bordure bg-surface text-primaire',
    dotClass: 'bg-primaire',
  },
  RESOLVED: {
    label: 'Résolu',
    className: 'border-success/20 bg-success/10 text-success',
    dotClass: 'bg-emerald-500',
  },
};
