'use client';

import { PageHeader, Table, Badge } from '@/components/ui/commerce';
import React, { useMemo } from 'react';
import Link from 'next/link';
import {
  AlertTriangle,
  Flame,
  Plus,
  ChevronRight,
  Loader2,
  ShoppingBag,
  MessageSquare,
  ArrowUpRight,
} from 'lucide-react';
import { useQuery } from '@tanstack/react-query';
import { useDashboardOverview } from '@/hooks/useDashboardOverview';
import { getWhatsAppConversionRate, StatsBar } from '@/components/overview/StatsBar';
import { OrdersChart } from '@/components/overview/OrdersChart';
import api, { listConversations, type ConversationSummary, type PageResponse } from '@/lib/api';
import { maskPhone } from '@/lib/phone';
import { formatRelativeTime } from '@/lib/formatRelativeTime';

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

function renderStatusBadge(status: ConversationSummary['status']) {
  switch (status) {
    case 'RESOLVED':
      return (
        <span className="inline-flex items-center gap-1.5 rounded-full bg-succes/10 px-2.5 py-1 text-xs font-semibold text-succes border border-succes/20">
          <span className="h-1.5 w-1.5 rounded-full bg-succes" />
          Résolu
        </span>
      );
    case 'HOT_LEAD':
      return (
        <span className="inline-flex items-center gap-1.5 rounded-full bg-or-fond px-2.5 py-1 text-xs font-semibold text-or-encre border border-or-border">
          <span className="h-1.5 w-1.5 rounded-full bg-or" />
          Lead chaud
        </span>
      );
    case 'REQUIRES_ATTENTION':
      return (
        <span className="inline-flex items-center gap-1.5 rounded-full bg-danger-fond px-2.5 py-1 text-xs font-semibold text-danger border border-danger/30">
          <span className="h-1.5 w-1.5 rounded-full bg-danger" />
          Intervention requise
        </span>
      );
    case 'AI_HANDLING':
      return (
        <span className="inline-flex items-center gap-1.5 rounded-full bg-ai/10 px-2.5 py-1 text-xs font-semibold text-ai border border-ai/20">
          <span className="h-1.5 w-1.5 rounded-full bg-ai" />
          En cours (IA)
        </span>
      );
    case 'HUMAN_TAKEN':
      return (
        <span className="inline-flex items-center gap-1.5 rounded-full bg-surface px-2.5 py-1 text-xs font-semibold text-encre border border-bordure">
          <span className="h-1.5 w-1.5 rounded-full bg-muet" />
          Pris en main
        </span>
      );
    default:
      return (
        <span className="inline-flex items-center gap-1.5 rounded-full bg-fond px-2.5 py-1 text-xs font-semibold text-muet border border-bordure">
          <span className="h-1.5 w-1.5 rounded-full bg-muet" />
          En attente
        </span>
      );
  }
}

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
  } = useQuery<PageResponse<ConversationSummary>>({
    queryKey: ['conversations', 'recent-overview'],
    queryFn: () => listConversations('ALL', 0, 5),
    staleTime: 30_000,
  });

  // 3. Produits catalogue depuis l'API Gateway
  const {
    data: productsData,
    isLoading: isProductsLoading,
  } = useQuery<PageResponse<Product>>({
    queryKey: ['products', 'top-overview'],
    queryFn: async () => {
      const res = await api.get<PageResponse<Product>>('/api/products', {
        params: { page: 0, size: 5 },
      });
      return res.data;
    },
    staleTime: 60_000,
  });

  const products = useMemo(() => productsData?.content ?? [], [productsData]);
  const recentConversations = useMemo(
    () => recentConversationsData?.content ?? [],
    [recentConversationsData]
  );

  const metrics = dashboardOverview?.metrics ?? DEFAULT_METRICS;
  const customersCount = dashboardOverview?.customers_count ?? 0;
  const ordersDaily = dashboardOverview?.orders_daily ?? [];

  // Conversion WhatsApp : clients acheteurs uniques / conversations reçues.
  const conversionRate = getWhatsAppConversionRate(metrics);
  const conversionDisplay = conversionRate !== null
    ? `${conversionRate.toLocaleString('fr-FR', { maximumFractionDigits: 1 })} %`
    : '—';

  // Panier moyen réel
  const aovDisplay = metrics.average_order_value !== null
    ? `${metrics.average_order_value.toLocaleString('fr-FR', { maximumFractionDigits: 2 })} MAD`
    : '—';

  return (
    <div className="ui-page text-encre">
      {/* ─── En-tête de Pilotage ─────────────────────────────────────────── */}
      <PageHeader title="Pilotage commercial" description="Vos ventes, vos clients et les actions à suivre."
        status={dashboardOverview?.whatsapp_connected ? <Badge tone="success">WhatsApp connecté</Badge> : <Link href="/dashboard/settings"><Badge tone="danger">WhatsApp déconnecté</Badge></Link>}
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
      />

      {/* ─── 2. Analytique & Performance COD ──────────────────────────────── */}
      <section aria-label="Analytique des ventes" className="grid grid-cols-1 lg:grid-cols-3 gap-5">
        {/* Graphique des commandes réelles sur 7 jours */}
        <div className="lg:col-span-2">
          <OrdersChart data={ordersDaily} loading={isOverviewLoading} />
        </div>

        {/* Panneau Performance & COD */}
        <div className="lg:col-span-1 bg-surface border border-bordure shadow-sm rounded-xl p-5 flex flex-col justify-between">
          <div>
            <div className="flex flex-wrap items-center justify-between gap-2 pb-3 border-b border-bordure">
              <h2 className="text-base font-semibold text-encre">Performance</h2>
              <span className="text-xs font-medium text-muet">Paiement à la livraison</span>
            </div>

            <div className="mt-3 divide-y divide-border">
              {/* Taux de conversion réel */}
              <div className="py-3">
                <div className="flex items-center justify-between">
                  <span className="text-xs font-medium text-muet">Taux de conversion</span>
                </div>
                <p className="text-xl font-semibold text-encre mt-1">{conversionDisplay}</p>
                <p className="text-xs text-muet mt-1">
                  {metrics.whatsapp_conversations_count > 0
                    ? `${metrics.converted_customers_count} client${metrics.converted_customers_count > 1 ? 's' : ''} acheteur${metrics.converted_customers_count > 1 ? 's' : ''} sur ${metrics.whatsapp_conversations_count} conversation${metrics.whatsapp_conversations_count > 1 ? 's' : ''} WhatsApp`
                    : 'Disponible dès la première conversation WhatsApp'}
                </p>
              </div>

              {/* Panier moyen réel */}
              <div className="py-3">
                <div className="flex items-center justify-between">
                  <span className="text-xs font-medium text-muet">Panier moyen réel</span>
                </div>
                <p className="text-xl font-semibold text-encre mt-1">{aovDisplay}</p>
                <p className="text-xs text-muet mt-1">
                  {metrics.confirmed_orders_count > 0
                    ? `Calculé sur ${metrics.confirmed_orders_count} vente${metrics.confirmed_orders_count > 1 ? 's' : ''} réelle${metrics.confirmed_orders_count > 1 ? 's' : ''}`
                    : 'Disponible à la première commande confirmée'}
                </p>
              </div>

              {/* Taux de livraison COD */}
              <div className="py-3">
                <div className="flex items-center justify-between">
                  <span className="text-xs font-medium text-muet">Taux de livraison COD</span>
                </div>
                <p className="text-xl font-semibold text-muet mt-1">—</p>
                <p className="text-xs text-muet mt-1">
                  Disponible après l&apos;activation du suivi des livraisons
                </p>
              </div>
            </div>
          </div>

          <div className="pt-4 border-t border-bordure mt-4">
            <Link
              href="/dashboard/customers"
              className="w-full inline-flex items-center justify-center gap-2 text-xs font-semibold text-primaire hover:text-primaire-hover transition-colors"
            >
              <span>Consulter l&apos;historique complet des échanges</span>
              <ArrowUpRight className="h-3.5 w-3.5" />
            </Link>
          </div>
        </div>
      </section>

      {/* ─── 3. Opérations & Catalogue ────────────────────────────────────── */}
      <section aria-label="Opérations et Commandes" className="grid grid-cols-1 lg:grid-cols-3 gap-5">
        {/* Tableau des Derniers Échanges */}
        <div className="lg:col-span-2 bg-surface border border-bordure shadow-sm rounded-xl p-5 flex flex-col justify-between">
          <div>
            <div className="flex items-center justify-between mb-4">
              <div>
                <h2 className="text-base font-semibold text-encre">Derniers Échanges & Commandes</h2>
                <p className="text-xs text-muet mt-0.5">
                  Interactions clients enregistrées en direct via WhatsApp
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
                  ) : recentConversations.length === 0 ? (
                    <tr>
                      <td colSpan={4} className="py-8 text-center text-muet">
                        <div className="flex flex-col items-center justify-center gap-2">
                          <MessageSquare className="h-8 w-8 text-muet/40" />
                          <p className="text-sm font-medium text-encre">Aucune conversation pour le moment</p>
                          <p className="text-xs text-muet">
                            Les messages WhatsApp de vos clients apparaîtront ici automatiquement.
                          </p>
                        </div>
                      </td>
                    </tr>
                  ) : (
                    recentConversations.map((conv) => (
                      <tr key={conv.id} className="hover:bg-surface-hover transition-colors">
                        <td className="py-3.5 px-3">
                          <Link href={`/dashboard/customers?selected=${conv.id}`} className="group block">
                            <div className="font-semibold text-encre group-hover:text-primaire transition-colors">
                              {conv.customerName || maskPhone(conv.customerPhone)}
                            </div>
                            <div className="text-xs text-muet font-mono mt-0.5">
                              {conv.customerPhone}
                            </div>
                          </Link>
                        </td>

                        <td className="py-3.5 px-3 max-w-[220px]">
                          <p className="truncate text-encre font-medium">
                            {conv.lastMessage || 'Nouvel échange WhatsApp'}
                          </p>
                        </td>

                        <td className="py-3.5 px-3">
                          <span className="text-muet font-medium">
                            {formatRelativeTime(conv.lastActivity)}
                          </span>
                        </td>

                        <td className="py-3.5 px-3 text-right">
                          {renderStatusBadge(conv.status)}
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
            <span className="font-medium text-encre">Paiement à la livraison (COD)</span>
          </div>
        </div>

        {/* Actions Rapides & Top Produits */}
        <div className="lg:col-span-1 bg-surface border border-bordure shadow-sm rounded-xl p-5 flex flex-col justify-between space-y-6">
          {/* Actions Rapides */}
          <div>
            <h2 className="text-base font-semibold text-encre mb-3">Actions Rapides</h2>
            <div className="flex flex-col gap-2.5">
              <Link
                href="/dashboard/products"
                className="w-full inline-flex items-center justify-center gap-2 rounded-lg bg-primaire hover:bg-primaire-hover px-4 py-2.5 text-sm font-semibold text-white shadow-sm transition-colors"
              >
                <Plus className="h-4 w-4" />
                <span>Ajouter un produit</span>
              </Link>
              <Link
                href="/dashboard/customers?status=HOT_LEAD"
                className="w-full inline-flex items-center justify-center gap-2 rounded-lg border border-bordure bg-surface hover:bg-surface-hover px-4 py-2.5 text-sm font-semibold text-encre shadow-sm transition-colors"
              >
                <Flame className="h-4 w-4 text-or" />
                <span>Voir les Leads chauds ({metrics.hot_leads_count})</span>
              </Link>
            </div>
          </div>

          {/* Produits en Catalogue */}
          <div className="pt-4 border-t border-bordure">
            <div className="flex items-center justify-between mb-3">
              <h3 className="text-xs font-bold uppercase tracking-wider text-muet">
                Produits en Catalogue
              </h3>
              <Link href="/dashboard/products" className="text-xs font-semibold text-primaire hover:underline">
                Gérer ({products.length})
              </Link>
            </div>

            <div className="space-y-2.5">
              {isProductsLoading ? (
                <div className="py-4 text-center text-xs text-muet">
                  <Loader2 className="h-4 w-4 animate-spin mx-auto text-primaire mb-1" />
                  <span>Chargement du catalogue…</span>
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
                products.slice(0, 3).map((prod, index) => (
                  <div
                    key={prod.id}
                    className="flex items-center justify-between p-2.5 rounded-lg bg-fond border border-bordure hover:border-bordure/80 transition-colors"
                  >
                    <div className="flex items-center gap-2.5 min-w-0">
                      <span className="flex h-5 w-5 shrink-0 items-center justify-center rounded-full bg-surface border border-bordure text-xs font-bold text-encre">
                        {index + 1}
                      </span>
                      <div className="min-w-0">
                        <p className="text-xs font-semibold text-encre truncate">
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
                className={`h-2 w-2 rounded-full ${dashboardOverview?.agent_online ? 'bg-succes animate-pulse' : 'bg-muet'}`}
              />
              <span className="font-medium text-encre">
                {dashboardOverview?.agent_online ? 'Agent IA Actif' : 'Agent IA en Pause'}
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
