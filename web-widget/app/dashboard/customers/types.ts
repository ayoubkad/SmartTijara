import { ConversationCounts, ConversationStatus, ConversationStatusFilter } from '@/lib/api';

export const TABS: Array<{
  value: ConversationStatusFilter;
  label: string;
  badgeClass: string;
  countKey: keyof ConversationCounts;
}> = [
  { value: 'ALL', label: 'Tous', badgeClass: 'bg-slate-400', countKey: 'all' },
  { value: 'REQUIRES_ATTENTION', label: 'Action requise', badgeClass: 'bg-red-500', countKey: 'requiresAttention' },
  { value: 'HOT_LEAD', label: 'Hot Leads', badgeClass: 'bg-amber-500', countKey: 'hotLead' },
  { value: 'AI_HANDLING', label: 'Géré par l’IA', badgeClass: 'bg-sky-500', countKey: 'aiHandling' },
  { value: 'HUMAN_TAKEN', label: 'Pris en charge', badgeClass: 'bg-blue-500', countKey: 'humanTaken' },
  { value: 'RESOLVED', label: 'Résolu', badgeClass: 'bg-emerald-500', countKey: 'resolved' },
];

export const STATUS_META: Record<ConversationStatus, { label: string; className: string; dotClass: string }> = {
  REQUIRES_ATTENTION: {
    label: 'Action requise',
    className: 'border-red-200 bg-red-50 text-red-700',
    dotClass: 'bg-red-500',
  },
  HOT_LEAD: {
    label: 'Hot lead',
    className: 'border-amber-200 bg-amber-50 text-amber-800',
    dotClass: 'bg-amber-500',
  },
  AI_HANDLING: {
    label: 'Géré par l’IA',
    className: 'border-sky-200 bg-sky-50 text-sky-700',
    dotClass: 'bg-sky-500',
  },
  HUMAN_TAKEN: {
    label: 'Pris en charge',
    className: 'border-blue-200 bg-blue-50 text-blue-700',
    dotClass: 'bg-blue-500',
  },
  RESOLVED: {
    label: 'Résolu',
    className: 'border-emerald-200 bg-emerald-50 text-emerald-700',
    dotClass: 'bg-emerald-500',
  },
};
