import { ConversationCounts, ConversationStatus, ConversationStatusFilter } from '@/lib/api';

export const TABS: Array<{
  value: ConversationStatusFilter;
  label: string;
  badgeClass: string;
  countKey: keyof ConversationCounts;
}> = [
  { value: 'ALL', label: 'All', badgeClass: 'bg-slate-400', countKey: 'all' },
  { value: 'REQUIRES_ATTENTION', label: 'Requires Attention', badgeClass: 'bg-red-500', countKey: 'requiresAttention' },
  { value: 'HOT_LEAD', label: 'Hot Leads', badgeClass: 'bg-amber-500', countKey: 'hotLead' },
  { value: 'AI_HANDLING', label: 'AI Handling', badgeClass: 'bg-violet-500', countKey: 'aiHandling' },
  { value: 'HUMAN_TAKEN', label: 'Human Taken', badgeClass: 'bg-blue-500', countKey: 'humanTaken' },
  { value: 'RESOLVED', label: 'Resolved', badgeClass: 'bg-emerald-500', countKey: 'resolved' },
];

export const STATUS_META: Record<ConversationStatus, { label: string; className: string; dotClass: string }> = {
  REQUIRES_ATTENTION: {
    label: 'Requires attention',
    className: 'border-red-200 bg-red-50 text-red-700',
    dotClass: 'bg-red-500',
  },
  HOT_LEAD: {
    label: 'Hot lead',
    className: 'border-amber-200 bg-amber-50 text-amber-800',
    dotClass: 'bg-amber-500',
  },
  AI_HANDLING: {
    label: 'AI handling',
    className: 'border-violet-200 bg-violet-50 text-violet-700',
    dotClass: 'bg-violet-500',
  },
  HUMAN_TAKEN: {
    label: 'Human taken',
    className: 'border-blue-200 bg-blue-50 text-blue-700',
    dotClass: 'bg-blue-500',
  },
  RESOLVED: {
    label: 'Resolved',
    className: 'border-emerald-200 bg-emerald-50 text-emerald-700',
    dotClass: 'bg-emerald-500',
  },
};
