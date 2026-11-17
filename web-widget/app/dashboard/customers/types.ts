import { AlertTriangle, Bot, CheckCircle2, Flame, ShoppingBag, UserCheck, type LucideIcon } from 'lucide-react';
import type { BadgeTone } from '@/components/ui/commerce';
import { ConversationCounts, ConversationStatus, ConversationStatusFilter } from '@/lib/api';

export const TABS: Array<{
  value: ConversationStatusFilter;
  label: string;
  badgeClass: string;
  countKey: keyof ConversationCounts;
}> = [
  { value: 'ALL', label: "customers.ui.tous", badgeClass: 'bg-muted-foreground', countKey: 'all' },
  { value: 'REQUIRES_ATTENTION', label: "customers.ui.action_requise", badgeClass: 'bg-destructive', countKey: 'requiresAttention' },
  { value: 'HOT_LEAD', label: "customers.ui.leads_chauds", badgeClass: 'bg-warning', countKey: 'hotLead' },
  { value: 'ORDER_CONFIRMED', label: "customers.ui.commande_confirmee_tab", badgeClass: 'bg-emerald-600', countKey: 'orderConfirmed' },
  { value: 'AI_HANDLING', label: "customers.ui.gere_par_lia", badgeClass: 'bg-ai', countKey: 'aiHandling' },
  { value: 'HUMAN_TAKEN', label: "customers.ui.pris_en_charge", badgeClass: 'bg-info', countKey: 'humanTaken' },
  { value: 'RESOLVED', label: "customers.ui.resolu", badgeClass: 'bg-success', countKey: 'resolved' },
];

export const STATUS_META: Record<ConversationStatus, { label: string; tone: BadgeTone; icon: LucideIcon }> = {
  REQUIRES_ATTENTION: { label: "customers.ui.action_requise", tone: 'danger', icon: AlertTriangle },
  HOT_LEAD: { label: "customers.ui.lead_chaud", tone: 'warning', icon: Flame },
  ORDER_CONFIRMED: { label: "customers.ui.commande_confirmee", tone: 'success', icon: ShoppingBag },
  AI_HANDLING: { label: "customers.ui.gere_par_lia", tone: 'ai', icon: Bot },
  HUMAN_TAKEN: { label: "customers.ui.pris_en_charge", tone: 'info', icon: UserCheck },
  RESOLVED: { label: "customers.ui.resolu", tone: 'success', icon: CheckCircle2 },
};
