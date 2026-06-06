'use client';

import Image from 'next/image';
import Link from 'next/link';
import { useState, useEffect, useRef } from 'react';
import {
  AlertTriangle,
  ArrowRight,
  Bot,
  CheckCircle2,
  ClipboardList,
  Flame,
  Loader2,
  MessageSquareText,
  Plus,
  RotateCw,
  Sparkles,
  X,
} from 'lucide-react';
import { useDashboardOverview, type DashboardSummary } from '@/hooks/useDashboardOverview';
import api, { authStorage } from '@/lib/api';
import { useQueryClient } from '@tanstack/react-query';
import { getQrStatusMessage, toQrImageSrc } from '@/lib/whatsappConnectivity';
import { fetchSellerProfile, isWhatsAppReady } from '@/lib/sellerProfile';

type MetricTone = 'danger' | 'warning' | 'ai' | 'success';

interface MetricCardConfig {
  label: string;
  value: number;
  tone: MetricTone;
  icon: typeof AlertTriangle;
}

const toneClasses: Record<MetricTone, {
  card: string;
  icon: string;
  value: string;
}> = {
  danger: {
    card: 'border-red-200 bg-red-50/80',
    icon: 'bg-red-100 text-red-700',
    value: 'text-red-700',
  },
  warning: {
    card: 'border-orange-200 bg-orange-50/80',
    icon: 'bg-orange-100 text-orange-700',
    value: 'text-orange-700',
  },
  ai: {
    card: 'border-blue-200 bg-blue-50/80',
    icon: 'bg-blue-100 text-blue-700',
    value: 'text-blue-700',
  },
  success: {
    card: 'border-emerald-200 bg-emerald-50/80',
    icon: 'bg-emerald-100 text-emerald-700',
    value: 'text-emerald-700',
  },
};

function formatRelativeTime(value: string | null | undefined, now = new Date()): string {
  if (!value) {
    return 'Aucun message';
  }
  const timestamp = new Date(value).getTime();
  if (isNaN(timestamp)) {
    return 'Aucun message';
  }
  const minutes = Math.max(1, Math.round((now.getTime() - timestamp) / 60_000));

  if (minutes < 60) {
    return `il y a ${minutes} min`;
  }

  const hours = Math.round(minutes / 60);
  return `il y a ${hours} h`;
}

function getInitials(customerName: string): string {
  const cleanName = customerName.split('•')[0].trim();
  const parts = cleanName.split(/\s+/);

  if (parts.length > 1) {
    return `${parts[0][0]}${parts[parts.length - 1][0]}`.toUpperCase();
  }

  return cleanName.slice(0, 2).toUpperCase();
}

function formatRate(value: number, total: number): string {
  if (total <= 0) {
    return '0%';
  }

  return `${Math.round((value / total) * 100)}%`;
}

function MetricCard({ label, value, tone, icon: Icon }: MetricCardConfig) {
  const classes = toneClasses[tone];

  return (
    <section className={`rounded-lg border p-4 shadow-sm flex flex-col justify-between min-h-[100px] ${classes.card}`}>
      <div className="flex items-center justify-between gap-3">
        <p className="truncate text-sm font-semibold text-slate-600">{label}</p>
        <div className={`flex h-10 w-10 shrink-0 items-center justify-center rounded-lg ${classes.icon}`}>
          <Icon className="h-5 w-5" />
        </div>
      </div>
      <p className={`mt-2 text-4xl font-bold leading-none ${classes.value}`}>{value}</p>
    </section>
  );
}

function StatusBar({ summary }: { summary: DashboardSummary }) {
  const isWhatsappDisconnected = !summary.whatsappConnected;
  const statusClasses = isWhatsappDisconnected
    ? 'border-red-200 bg-red-50 text-red-700'
    : 'border-green-200 bg-green-50 text-green-700';
  const lastMessageClasses = isWhatsappDisconnected ? 'text-red-800' : 'text-green-800';
  const statusMessage = isWhatsappDisconnected
    ? '🔴 WhatsApp déconnecté • L\'agent IA est en pause. Action requise.'
    : `${summary.agentOnline ? 'Agent en ligne' : 'Agent hors ligne'} • ${summary.whatsappConnected ? 'WhatsApp connecté' : 'WhatsApp déconnecté'}`;

  return (
    <section className={`flex flex-col gap-3 rounded-lg border px-4 py-3 sm:flex-row sm:items-center sm:justify-between ${statusClasses}`}>
      <div className="inline-flex min-w-0 items-center gap-2 text-sm font-bold">
        <div className="relative flex h-3 w-3 shrink-0 items-center justify-center">
          {summary.agentOnline && summary.whatsappConnected ? (
            <>
              <span className="absolute inline-flex h-full w-full animate-ping rounded-full bg-green-500 opacity-75"></span>
              <span className="relative inline-flex h-2 w-2 rounded-full bg-green-500"></span>
            </>
          ) : (
            <span className="relative inline-flex h-2 w-2 rounded-full bg-red-500"></span>
          )}
        </div>
        <span className="truncate">{statusMessage}</span>
      </div>
      <p className={`shrink-0 text-sm font-semibold ${lastMessageClasses}`}>
        Dernier message: {formatRelativeTime(summary.lastMessageAt)}
      </p>
    </section>
  );
}

function ActionRequiredPanel({ conversations }: { conversations: DashboardSummary['urgentConversations'] }) {
  return (
    <section className="rounded-lg border border-slate-200 bg-white shadow-premium">
      <div className="flex items-center justify-between gap-3 border-b border-slate-200 px-4 py-4">
        <div className="min-w-0">
          <h2 className="text-base font-bold text-slate-950">Action Required</h2>
          <p className="mt-0.5 text-sm text-red-600">{conversations.length} conversations en attente</p>
        </div>
        <Link
          href="/dashboard/customers?status=REQUIRES_ATTENTION"
          className="inline-flex shrink-0 items-center gap-1 rounded-lg border border-red-200 bg-red-50 px-3 py-2 text-sm font-bold text-red-700 transition-colors hover:bg-red-100"
        >
          Voir tout
          <ArrowRight className="h-4 w-4" />
        </Link>
      </div>

      <div className="divide-y divide-slate-100">
        {conversations.map((conversation) => {
          let badgeClass = 'bg-slate-50 text-slate-700 border-slate-200';
          if (conversation.classification === 'Demande Humaine') {
            badgeClass = 'bg-red-50 text-red-700 border-red-200';
          } else if (conversation.classification === 'Livraison') {
            badgeClass = 'bg-blue-50 text-blue-700 border-blue-200';
          }

          return (
            <Link
              key={conversation.id}
              href="/dashboard/customers?status=REQUIRES_ATTENTION"
              className="group flex items-center gap-3 px-4 py-3 transition-colors hover:bg-slate-50 cursor-pointer"
            >
              <div className="flex h-10 w-10 shrink-0 items-center justify-center rounded-full bg-red-600 text-sm font-bold text-white">
                {getInitials(conversation.customerName)}
              </div>
              <div className="min-w-0 flex-1">
                <div className="flex items-center justify-between gap-3">
                  <p className="truncate text-sm font-bold text-slate-950">{conversation.customerName}</p>
                  <span className="shrink-0 text-xs font-semibold text-slate-500">
                    {formatRelativeTime(conversation.updatedAt)}
                  </span>
                </div>
                <div className="mt-1 flex items-center gap-2">
                  <p className="truncate text-sm font-normal text-slate-500" dir="auto">
                    {conversation.lastMessageContent}
                  </p>
                  {conversation.classification && (
                    <span className={`shrink-0 rounded-full border px-2 py-0.5 text-[10px] font-bold tracking-wide ${badgeClass}`}>
                      {conversation.classification}
                    </span>
                  )}
                </div>
              </div>
              <div className="shrink-0 opacity-0 group-hover:opacity-100 transition-opacity">
                <div className="flex h-8 w-8 items-center justify-center rounded-full bg-white border border-slate-200 text-slate-400 hover:text-brand-600 hover:border-brand-200 hover:bg-brand-50 shadow-sm transition-colors">
                  <MessageSquareText className="h-4 w-4" />
                </div>
              </div>
            </Link>
          );
        })}
      </div>
    </section>
  );
}

function QRCodeScannerCard({ summary }: { summary: DashboardSummary }) {
  const { whatsappQrcode: qrcode, qrStale } = summary;
  const [isRefreshing, setIsRefreshing] = useState(false);
  const [errorMsg, setErrorMsg] = useState<string | null>(null);
  const queryClient = useQueryClient();

  useEffect(() => {
    if (qrcode) {
      setIsRefreshing(false);
    }
  }, [qrcode]);

  const handleRefresh = async () => {
    try {
      setIsRefreshing(true);
      setErrorMsg(null);
      const merchantId = authStorage.getSellerId();
      if (!merchantId) throw new Error('Session expirée');

      await api.post('/api/v1/whatsapp/refresh', null, {
        baseURL: process.env.NEXT_PUBLIC_AI_API_URL ?? 'http://localhost:8001',
        params: { merchant_id: merchantId }
      });
      await queryClient.invalidateQueries({ queryKey: ['dashboard', 'overview', merchantId] });
      await queryClient.invalidateQueries({ queryKey: ['settings', 'whatsapp-status', merchantId] });
      setTimeout(() => setIsRefreshing(false), 45000);
    } catch (error) {
      setErrorMsg('Échec de la régénération. Veuillez réessayer.');
      setIsRefreshing(false);
    }
  };

  const showQr = !isRefreshing && qrcode;
  const qrCodeSrc = showQr ? toQrImageSrc(qrcode) : null;
  const helperText = getQrStatusMessage(summary);
  const pendingLabel = qrStale
    ? 'QR expiré — régénération…'
    : 'Connexion à Evolution API…';

  return (
    <section className="rounded-lg border border-red-200 bg-white shadow-premium p-6 flex flex-col items-center justify-center text-center min-h-[360px]">
      <div className="flex h-12 w-12 items-center justify-center rounded-full bg-red-50 text-red-600">
        <AlertTriangle className="h-6 w-6" />
      </div>
      <h2 className="mt-4 text-xl font-bold text-slate-950">Reconnecter votre canal de vente</h2>
      <p className="mt-2 text-sm font-medium text-slate-600">
        Ouvrez WhatsApp sur votre téléphone &gt; Appareils connectés &gt; Connecter un appareil
      </p>
      <div className="mt-5 flex items-center justify-center rounded-xl border border-slate-200 bg-slate-50 p-4">
        {qrCodeSrc ? (
          <Image
            src={qrCodeSrc}
            alt="QR code de reconnexion WhatsApp"
            width={192}
            height={192}
            unoptimized
            className="h-48 w-48 object-contain"
          />
        ) : (
          <div className="flex h-48 w-48 items-center justify-center rounded-lg border border-dashed border-slate-300 text-sm font-semibold text-slate-400">
            {isRefreshing ? (
              <Loader2 className="h-8 w-8 animate-spin text-slate-300" />
            ) : (
              pendingLabel
            )}
          </div>
        )}
      </div>
      
      <div className="mt-5 flex flex-col items-center gap-2">
        <button
          type="button"
          onClick={handleRefresh}
          disabled={isRefreshing}
          className="btn-premium px-4 py-2 flex items-center gap-2 disabled:opacity-50 disabled:cursor-not-allowed"
        >
          {isRefreshing ? (
            <Loader2 className="h-4 w-4 animate-spin" />
          ) : (
            <RotateCw className="h-4 w-4" />
          )}
          Régénérer le code QR
        </button>
        {errorMsg && <p className="text-xs font-semibold text-red-600">{errorMsg}</p>}
        {!errorMsg && <p className="text-xs text-slate-500">{helperText}</p>}
      </div>
    </section>
  );
}

function PerformanceSummary({ summary }: { summary: DashboardSummary['performanceWeekly'] }) {
  const conversationsCount = summary.conversationsCount;
  const items = [
    { label: 'Conversations', value: summary.conversationsCount, meta: '7 jours' },
    { label: 'Hot Leads', value: summary.hotLeadsCount, meta: formatRate(summary.hotLeadsCount, conversationsCount) },
    { label: 'Resolved', value: summary.resolvedCount, meta: formatRate(summary.resolvedCount, conversationsCount) },
  ];

  return (
    <section className="rounded-lg border border-slate-200 bg-white p-4 shadow-premium">
      <h2 className="text-base font-bold text-slate-950">Performance Summary</h2>
      <div className="mt-4 divide-y divide-slate-100">
        {items.map((item) => (
          <div key={item.label} className="flex items-center justify-between gap-4 py-3 first:pt-0 last:pb-0">
            <p className="text-sm font-semibold text-slate-600">{item.label}</p>
            <p className="text-lg font-bold text-slate-950">
              {item.value.toLocaleString()} <span className="text-sm text-emerald-700">({item.meta})</span>
            </p>
          </div>
        ))}
      </div>
    </section>
  );
}

function QuickActions({ onOpenAgentTest }: { onOpenAgentTest: () => void }) {
  return (
    <section className="rounded-lg border border-slate-200 bg-white p-4 shadow-premium">
      <h2 className="text-base font-bold text-slate-950">Quick Actions</h2>
      <div className="mt-4 grid gap-2">
        <Link href="/dashboard/products?action=new" className="btn-brand justify-start px-3 py-2">
          <Plus className="h-4 w-4" />
          Ajouter produit
        </Link>
        <Link href="/dashboard/customers?filter=hot_leads" className="btn-premium justify-start px-3 py-2">
          <ClipboardList className="h-4 w-4 text-orange-600" />
          Voir Hot Leads
        </Link>
        <button type="button" onClick={onOpenAgentTest} className="btn-premium justify-start px-3 py-2">
          <Bot className="h-4 w-4 text-blue-700" />
          Tester l&apos;agent
        </button>
      </div>
    </section>
  );
}

function AgentTestModal({ onClose }: { onClose: () => void }) {
  return (
    <div className="fixed inset-0 z-[90] flex items-center justify-center bg-slate-950/45 px-4 py-6 backdrop-blur-sm">
      <section className="w-full max-w-lg rounded-lg border border-slate-200 bg-white shadow-2xl">
        <div className="flex items-center justify-between gap-3 border-b border-slate-200 px-5 py-4">
          <div className="flex min-w-0 items-center gap-2">
            <div className="flex h-9 w-9 shrink-0 items-center justify-center rounded-lg bg-blue-100 text-blue-700">
              <Sparkles className="h-5 w-5" />
            </div>
            <h2 className="truncate text-base font-bold text-slate-950">Tester l&apos;agent</h2>
          </div>
          <button
            type="button"
            onClick={onClose}
            className="flex h-9 w-9 shrink-0 items-center justify-center rounded-lg text-slate-500 transition-colors hover:bg-slate-100 hover:text-slate-950"
            aria-label="Fermer"
          >
            <X className="h-5 w-5" />
          </button>
        </div>
        <div className="space-y-4 px-5 py-5">
          <div className="rounded-lg bg-slate-50 p-4 text-sm text-slate-700">
            Client: Salam, wach had produit kayn daba?
          </div>
          <div className="rounded-lg bg-blue-50 p-4 text-sm font-medium text-blue-800">
            Agent: Oui, il est disponible. Je peux vous confirmer la livraison selon votre ville.
          </div>
          <textarea
            className="input-premium min-h-24 resize-none"
            placeholder="Écrire un message de test"
            aria-label="Message de test"
          />
          <button type="button" className="btn-brand w-full">
            <MessageSquareText className="h-4 w-4" />
            Envoyer test
          </button>
        </div>
      </section>
    </div>
  );
}

export default function DashboardPage() {
  const { dashboardSummary, isLoading } = useDashboardOverview();
  const [isAgentTestOpen, setIsAgentTestOpen] = useState(false);
  const [mounted, setMounted] = useState(false);
  const queryClient = useQueryClient();
  const reconciledRef = useRef(false);

  useEffect(() => {
    setMounted(true);
  }, []);

  // ── Cross-service cache reconciliation ───────────────────────────────────
  // The AI service's /api/v1/dashboard/overview reads WhatsApp status from
  // Redis. If the API gateway evicted the key after a DB commit, the AI service
  // defaults null → DISCONNECTED even though PostgreSQL says READY.
  //
  // This effect cross-references the authoritative profile endpoint and
  // invalidates the React Query cache for the dashboard overview when a
  // discrepancy is detected, forcing a fresh fetch which will see the
  // (now-populated) READY status in Redis.
  useEffect(() => {
    if (isLoading || dashboardSummary.whatsappConnected) return;
    if (reconciledRef.current) return;

    const sellerId = authStorage.getSellerId();
    if (!sellerId) return;

    let cancelled = false;

    const reconcile = async () => {
      try {
        const profile = await fetchSellerProfile();
        if (cancelled) return;

        if (isWhatsAppReady(profile?.whatsappStatus)) {
          reconciledRef.current = true;
          // Force a fresh fetch from the AI service — by now the Redis
          // key should have been backfilled by the OnboardingStatusFilter
          // or repopulated by markConnected.
          await queryClient.invalidateQueries({
            queryKey: ['dashboard', 'overview', sellerId],
          });
          await queryClient.invalidateQueries({
            queryKey: ['settings', 'whatsapp-status', sellerId],
          });
        }
      } catch {
        // Non-blocking: the regular polling interval will retry.
      }
    };

    void reconcile();

    return () => {
      cancelled = true;
    };
  }, [isLoading, dashboardSummary.whatsappConnected, queryClient]);

  const metrics: MetricCardConfig[] = [
    {
      label: 'Requires Attention',
      value: dashboardSummary.metrics.requiresAttentionCount,
      tone: 'danger',
      icon: AlertTriangle,
    },
    {
      label: 'Hot Leads Today',
      value: dashboardSummary.metrics.hotLeadsCount,
      tone: 'warning',
      icon: Flame,
    },
    {
      label: 'AI Handling',
      value: dashboardSummary.metrics.aiHandlingCount,
      tone: 'ai',
      icon: Bot,
    },
    {
      label: 'Resolved Today',
      value: dashboardSummary.metrics.resolvedTodayCount,
      tone: 'success',
      icon: CheckCircle2,
    },
  ];

  if (!mounted || isLoading) {
    return (
      <div className="flex flex-col items-center justify-center min-h-[60vh]">
        <div className="rounded-lg border border-slate-200 bg-white p-4 shadow-sm">
          <Loader2 className="h-8 w-8 animate-spin text-brand-600" />
        </div>
        <p className="mt-4 text-sm font-medium text-slate-500">Chargement du tableau de bord...</p>
      </div>
    );
  }

  return (
    <div className="mx-auto flex w-full max-w-7xl flex-col gap-5 px-4 py-5 sm:px-6 lg:px-8">
      <StatusBar summary={dashboardSummary} />

      <div className="flex flex-col gap-1">
        <h1 className="text-2xl font-bold text-slate-950">Overview</h1>
        <p className="text-sm font-medium text-slate-500">Aujourd&apos;hui</p>
      </div>

      <div className="grid gap-3 sm:grid-cols-2 xl:grid-cols-4">
        {metrics.map((metric) => (
          <MetricCard key={metric.label} {...metric} />
        ))}
      </div>

      <div className="grid gap-5 xl:grid-cols-[minmax(0,1fr)_320px]">
        {dashboardSummary.whatsappConnected ? (
          <ActionRequiredPanel conversations={dashboardSummary.urgentConversations} />
        ) : (
          <QRCodeScannerCard summary={dashboardSummary} />
        )}
        <div className="grid gap-5">
          <PerformanceSummary summary={dashboardSummary.performanceWeekly} />
          <QuickActions onOpenAgentTest={() => setIsAgentTestOpen(true)} />
        </div>
      </div>

      {isAgentTestOpen && <AgentTestModal onClose={() => setIsAgentTestOpen(false)} />}
    </div>
  );
}
