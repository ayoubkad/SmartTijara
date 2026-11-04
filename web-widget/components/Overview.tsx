'use client';

import { PageHeader, Table, Badge } from '@/components/ui/commerce';
import React, { useMemo } from 'react';
import { ConversationStatusBadge } from '@/components/ConversationStatusBadge';
import Link from 'next/link';
import {
  AlertTriangle,
  Info,
  Plus,
  ChevronRight,
  Loader2,
  ShoppingBag,
  MessageSquare,
  ArrowUpRight,
  Bot,
  CheckCircle2,
  Users,
} from 'lucide-react';
import { useQuery } from '@tanstack/react-query';
import { useDashboardOverview } from '@/hooks/useDashboardOverview';
import { StatsBar } from '@/components/overview/StatsBar';
import { OrdersChart } from '@/components/overview/OrdersChart';
import api, { listConversations, type ConversationSummary, type PageResponse } from '@/lib/api';
import { maskPhone } from '@/lib/phone';
import { formatRelativeTime } from '@/lib/formatRelativeTime';
import { useWhatsAppStatus } from '@/hooks/useWhatsAppStatus';
import { getConnectivityLabel } from '@/lib/whatsappConnectivity';
import { useAuthSession } from '@/hooks/useAuthSession';

// ─── Product Interface ───────────────────────────────────────────────────────

interface Product {
  id: string;
  name: string;
  price: number;
  stockQuantity: number;
  coverImageUrl?: string;
  description?: string;
  category?: string;
}

// ─── Status Badge Formatter ──────────────────────────────────────────────────

const DEFAULT_METRICS = {
  requires_attention_count: 0,
  hot_leads_count: 0,
  ai_handling_count: 0,
  resolved_today_count: 0,
  converted_customers_count: 0,
  whatsapp_conversations_count: 0,
  confirmed_orders_count: 0,
  orders_today_count: 0,
  confirmed_revenue: 0,
  average_order_value: null,
  trend_percentage: null,
};

export default function Overview() {
  const { sellerId, generation } = useAuthSession();
  const { whatsappStatus, isLoading: isWhatsAppLoading, isError: isWhatsAppError } = useWhatsAppStatus();
  // 1. Hook réactif temps réel connecté au flux SSE (zéro bouton actualiser)
  const {
    dashboardOverview,
    isLoading: isOverviewLoading,
    isError: isOverviewError,
    refetch: refetchOverview,
  } = useDashboardOverview();

  // 2. Dernières conversations depuis l'API Gateway
  const {
    data: recentConversationsData,
    isLoading: isConversationsLoading,
    isError: isConversationsError,
    refetch: refetchConversations,
  } = useQuery<PageResponse<ConversationSummary>>({
    queryKey: ['conversations', 'recent-overview', sellerId, generation],
    queryFn: () => listConversations('ALL', 0, 5),
    staleTime: 30_000,
    enabled: !!sellerId,
  });

  // 3. Produits catalogue depuis l'API Gateway
  const {
    data: productsData,
    isLoading: isProductsLoading,
    isError: isProductsError,
    refetch: refetchProducts,
  } = useQuery<PageResponse<Product>>({
    queryKey: ['products', 'top-overview', sellerId, generation],
    queryFn: async ({ signal }) => {
      const res = await api.get<PageResponse<Product>>('/api/products', {
        params: { page: 0, size: 5 },
        signal,
      });
      return res.data;
    },
    staleTime: 60_000,
    enabled: !!sellerId,
  });

  const products = useMemo(() => productsData?.content ?? [], [productsData]);
  const recentConversations = useMemo(
    () => recentConversationsData?.content ?? [],
    [recentConversationsData]
  );

  const metrics = dashboardOverview?.metrics ?? DEFAULT_METRICS;
  const customersCount = dashboardOverview?.customers_count ?? 0;
  const ordersDaily = dashboardOverview?.orders_daily ?? [];

  return (
    <div className="ui-page commerce-overview text-encre">
      {/* ─── En-tête de Pilotage ─────────────────────────────────────────── */}
      <PageHeader title="Pilotage commercial" description="Vos ventes, vos clients et les actions à suivre."
        status={<Link href="/dashboard/settings"><Badge tone={isWhatsAppLoading || isWhatsAppError || whatsappStatus.connectivityState === 'DISCONNECTED_MANUAL' ? 'neutral' : whatsappStatus.whatsappConnected ? 'communication' : 'warning'}>
          {whatsappStatus.whatsappConnected ? <MessageSquare className="h-3.5 w-3.5" aria-hidden="true" /> : whatsappStatus.connectivityState === 'DISCONNECTED_MANUAL' ? <Info className="h-3.5 w-3.5" aria-hidden="true" /> : <AlertTriangle className="h-3.5 w-3.5" aria-hidden="true" />}
          {isWhatsAppLoading ? 'Vérification de WhatsApp…' : isWhatsAppError ? 'État WhatsApp indisponible' : getConnectivityLabel(whatsappStatus.connectivityState)}
        </Badge></Link>}
        actions={<Link href="/dashboard/products" className="btn-brand"><Plus className="h-4 w-4" />Nouveau produit</Link>}
      />

      {/* ─── Bannière d'erreur résiliente avec CTA Retry ─────────────────── */}
      {isOverviewError && (
        <div
          role="alert"
          className="rounded-xl border border-danger/30 bg-danger-fond p-4 flex items-center justify-between gap-4 text-danger text-sm shadow-sm"
        >
          <div className="flex items-center gap-2.5">
            <AlertTriangle className="h-5 w-5 text-danger shrink-0" />
            <span>Impossible de charger les indicateurs de pilotage en direct.</span>
          </div>
          <button
            type="button"
            onClick={() => void refetchOverview()}
            className="font-semibold text-danger hover:underline shrink-0 text-xs px-2.5 py-1 rounded border border-danger/30 hover:bg-danger/10 transition-colors"
          >
            Réessayer
          </button>
        </div>
      )}

      {/* ─── 1. Indicateurs Commerciaux Unifiés (StatsBar) ─────────────────── */}
      <StatsBar
        metrics={metrics}
        customersCount={customersCount}
        ordersDaily={ordersDaily}
        loading={isOverviewLoading}
        unavailable={!dashboardOverview && !isOverviewLoading}
      />

      {/* ─── 2. Analytique & Performance COD ──────────────────────────────── */}
      <section aria-label="Analytique des ventes" className="commerce-overview-grid">
        {/* Graphique des commandes réelles sur 7 jours */}
        <div className="lg:col-span-2">
          <OrdersChart data={ordersDaily} loading={isOverviewLoading} unavailable={!dashboardOverview && !isOverviewLoading} trend={metrics.trend_percentage} />
        </div>

        <section className="ui-card commerce-activity" aria-labelledby="activity-title">
          <div className="commerce-panel-heading">
            <h2 id="activity-title">Activité des conversations</h2>
            <p>WhatsApp et Instagram</p>
          </div>
          <dl className="commerce-activity__list">
            {[
              { label: 'Clients', value: customersCount, icon: Users, helper: 'Enregistrés dans votre espace' },
              { label: 'Gérés par l’IA', value: metrics.ai_handling_count, icon: Bot, helper: 'Conversations en cours' },
              { label: 'Résolus aujourd’hui', value: metrics.resolved_today_count, icon: CheckCircle2, helper: 'Échanges clôturés' },
            ].map(({ label, value, icon: Icon, helper }) => (
              <div key={label}>
                <Icon className="h-4 w-4 text-muted-foreground" aria-hidden="true" />
                <dt><span>{label}</span><small>{helper}</small></dt>
                <dd>{isOverviewLoading || !dashboardOverview ? '—' : value.toLocaleString('fr-FR')}</dd>
              </div>
            ))}
          </dl>
          <p className="commerce-activity__note">Suivi des livraisons COD : données indisponibles.</p>
          <Link href="/dashboard/customers" className="commerce-panel-link">Ouvrir les conversations<ArrowUpRight className="h-4 w-4" aria-hidden="true" /></Link>
        </section>
      </section>

      {/* ─── 3. Opérations & Catalogue ────────────────────────────────────── */}
      <section aria-label="Opérations et Commandes" className="commerce-overview-grid">
        {/* Tableau des Derniers Échanges */}
        <div className="lg:col-span-2 bg-surface border border-bordure shadow-sm rounded-xl p-5 flex flex-col justify-between">
          <div>
            <div className="flex items-center justify-between mb-4">
              <div>
                <h2 className="text-base font-semibold text-encre">Derniers échanges</h2>
                <p className="text-xs text-muet mt-0.5">
                  Conversations récentes · WhatsApp et Instagram
                </p>
              </div>
              <Link
                href="/dashboard/customers"
                className="text-xs font-semibold text-primaire hover:text-primaire-hover inline-flex items-center gap-1 transition-colors"
              >
                <span>Voir tout</span>
                <ChevronRight className="h-3.5 w-3.5" />
              </Link>
            </div>

            <div className="overflow-x-auto">
              <Table>
                <thead>
                  <tr className="border-b border-bordure text-muet font-semibold uppercase tracking-wider">
                    <th scope="col" className="py-3 px-3">Client</th>
                    <th scope="col" className="py-3 px-3">Dernier Message</th>
                    <th scope="col" className="py-3 px-3">Activité</th>
                    <th scope="col" className="py-3 px-3 text-right">Statut</th>
                  </tr>
                </thead>
                <tbody className="divide-y divide-bordure/60">
                  {isConversationsLoading ? (
                    <tr>
                      <td colSpan={4} className="py-8 text-center text-muet">
                        <div className="inline-flex items-center gap-2">
                          <Loader2 className="h-4 w-4 animate-spin text-primaire" />
                          <span>Chargement des conversations…</span>
                        </div>
                      </td>
                    </tr>
                  ) : isConversationsError && recentConversations.length === 0 ? (
                    <tr><td colSpan={4} className="py-8 text-center">
                      <p role="status" className="text-sm text-muted-foreground">Les conversations sont temporairement indisponibles.</p>
                      <button type="button" className="ui-button ui-button--secondary mt-3" onClick={() => void refetchConversations()}>Réessayer</button>
                    </td></tr>
                  ) : recentConversations.length === 0 ? (
                    <tr>
                      <td colSpan={4} className="py-8 text-center text-muet">
                        <div className="flex flex-col items-center justify-center gap-2">
                          <MessageSquare className="h-8 w-8 text-muet/40" />
                          <p className="text-sm font-medium text-encre">Aucune conversation pour le moment</p>
                          <p className="text-xs text-muet">
                            Les messages de vos clients apparaîtront ici automatiquement.
                          </p>
                        </div>
                      </td>
                    </tr>
                  ) : (
                    recentConversations.map((conv) => (
                      <tr key={conv.id} className="hover:bg-surface-hover transition-colors">
                        <td className="py-3.5 px-3">
                          <Link href={`/dashboard/customers?channel=${conv.channel === 'INSTAGRAM' ? 'INSTAGRAM' : 'WHATSAPP'}&selected=${encodeURIComponent(conv.id)}`} className="group block">
                            <div className="font-semibold text-encre group-hover:text-primaire transition-colors">
                              {conv.customerName?.trim() || (conv.channel === 'INSTAGRAM' ? 'Client Instagram' : conv.customerPhone ? maskPhone(conv.customerPhone) : 'Client')}
                            </div>
                            <div className="text-xs text-muet font-mono mt-0.5">
                              {conv.channel === 'INSTAGRAM' ? 'Instagram' : conv.customerPhone ?? 'Téléphone non renseigné'}
                            </div>
                          </Link>
                        </td>

                        <td className="py-3.5 px-3 max-w-[220px]">
                          <p dir="auto" className="truncate text-encre font-medium">
                            {conv.lastMessage || (conv.channel === 'INSTAGRAM' ? 'Nouvel échange Instagram' : 'Nouvel échange WhatsApp')}
                          </p>
                        </td>

                        <td className="py-3.5 px-3">
                          <span className="text-muet font-medium">
                            {formatRelativeTime(conv.lastActivity)}
                          </span>
                        </td>

                        <td className="py-3.5 px-3 text-right">
                          <ConversationStatusBadge status={conv.status} />
                        </td>
                      </tr>
                    ))
                  )}
                </tbody>
              </Table>
            </div>
          </div>

          <div className="pt-3 border-t border-bordure flex items-center justify-between text-xs text-muet mt-2">
            <span>
              {recentConversations.length} conversation{recentConversations.length > 1 ? 's' : ''} affichée{recentConversations.length > 1 ? 's' : ''}
            </span>
            <span>Les échanges les plus récents</span>
          </div>
        </div>

        {/* Actions Rapides & Top Produits */}
        <div className="lg:col-span-1 bg-surface border border-bordure shadow-sm rounded-xl p-5 flex flex-col justify-between space-y-6">
          {/* Aperçu du catalogue */}
          <div className="min-w-0">
            <div className="flex items-center justify-between mb-3">
              <h3 className="text-base font-semibold text-encre">
                Aperçu du catalogue
              </h3>
              <Link href="/dashboard/products" className="text-xs font-semibold text-primaire hover:underline">
                Gérer
              </Link>
            </div>

            <div className="space-y-2.5">
              {isProductsLoading ? (
                <div className="py-4 text-center text-xs text-muet">
                  <Loader2 className="h-4 w-4 animate-spin mx-auto text-primaire mb-1" />
                  <span>Chargement du catalogue…</span>
                </div>
              ) : isProductsError && products.length === 0 ? (
                <div className="py-4 text-center">
                  <p role="status" className="text-sm text-muted-foreground">Catalogue temporairement indisponible.</p>
                  <button type="button" className="ui-button ui-button--secondary mt-3" onClick={() => void refetchProducts()}>Réessayer</button>
                </div>
              ) : products.length === 0 ? (
                <div className="p-4 rounded-lg bg-fond border border-bordure text-center">
                  <ShoppingBag className="h-6 w-6 text-muet/40 mx-auto mb-1" />
                  <p className="text-xs font-medium text-encre">Catalogue vide</p>
                  <Link href="/dashboard/products" className="text-xs text-primaire font-semibold hover:underline mt-1 inline-block">
                    + Ajouter votre 1er produit
                  </Link>
                </div>
              ) : (
                products.slice(0, 3).map((prod) => (
                  <div
                    key={prod.id}
                    className="flex items-center justify-between p-2.5 rounded-lg bg-fond border border-bordure hover:border-bordure/80 transition-colors"
                  >
                    <div className="flex items-center gap-2.5 min-w-0">
                      <ShoppingBag className="h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
                      <div className="min-w-0">
                        <p dir="auto" className="text-sm font-medium text-encre break-words">
                          {prod.name}
                        </p>
                        <p className="text-xs text-muet mt-0.5">
                          {Number(prod.price).toLocaleString('fr-FR')} MAD • Stock: {prod.stockQuantity ?? 'Dispo'}
                        </p>
                      </div>
                    </div>

                  </div>
                ))
              )}
            </div>
          </div>

          {/* Statut Agent IA */}
          <div className="pt-3 border-t border-bordure flex items-center justify-between text-xs text-muet">
            <div className="flex items-center gap-1.5">
              <span
                className={`h-2 w-2 rounded-full ${dashboardOverview?.agent_online ? 'bg-ai' : 'bg-muet'}`}
              />
              <span className="font-medium text-encre">
                {!dashboardOverview ? 'État IA indisponible' : dashboardOverview.agent_online ? 'Agent IA actif' : 'Agent IA en pause'}
              </span>
            </div>
            <Link
              href="/dashboard/personalization"
              className="text-primaire font-medium hover:underline text-xs"
            >
              Personnaliser
            </Link>
          </div>
        </div>
      </section>
    </div>
  );
}
