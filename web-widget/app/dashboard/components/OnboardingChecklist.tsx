'use client';

import React, { useState } from 'react';
import Link from 'next/link';
import { CheckCircle2, Circle, ArrowRight, X, Sparkles, Package, Bot, Smartphone, Loader2 } from 'lucide-react';
import api from '@/lib/api';

interface OnboardingChecklistProps {
  productsCount: number;
  whatsappConnected: boolean;
  hasCompletedTest: boolean;
  onOpenTestModal: () => void;
  onDismiss: () => void;
}

export function OnboardingChecklist({
  productsCount,
  whatsappConnected,
  hasCompletedTest,
  onOpenTestModal,
  onDismiss,
}: OnboardingChecklistProps) {
  const [isDismissing, setIsDismissing] = useState(false);

  const steps = [
    {
      id: 'products',
      title: 'Ajoute tes premiers produits',
      description: 'Permet à l\'agent IA de recommander ton catalogue.',
      completed: productsCount > 0,
      href: '/dashboard/products',
      icon: Package,
    },
    {
      id: 'whatsapp',
      title: 'Vérifie la connexion WhatsApp',
      description: 'Assure-toi que ton assistant peut recevoir et envoyer des messages.',
      completed: whatsappConnected,
      href: '/dashboard/settings',
      icon: Smartphone,
    },
    {
      id: 'agent',
      title: 'Configure la personnalité de l\'agent',
      description: 'Adapte le ton et les consignes de vente dans Agent Setup.',
      completed: true, // Configured by default in prompt
      href: '/dashboard/personalization',
      icon: Bot,
    },
    {
      id: 'test',
      title: 'Effectue un test de conversation',
      description: 'Simule une discussion client pour vérifier les réponses de l\'agent.',
      helperText: productsCount === 0 ? 'Ajoute au moins 1 produit avant de tester.' : undefined,
      completed: hasCompletedTest,
      onClick: onOpenTestModal,
      icon: Sparkles,
    },
  ];

  const completedCount = steps.filter((s) => s.completed).length;
  const progressPercent = Math.round((completedCount / steps.length) * 100);

  const handleDismiss = async () => {
    try {
      setIsDismissing(true);
      await api.post('/api/auth/onboarding/dismiss');
      onDismiss();
    } catch {
      onDismiss();
    } finally {
      setIsDismissing(false);
    }
  };

  return (
    <section className="rounded-2xl border border-brand-200/60 bg-gradient-to-br from-brand-50/70 via-white to-white p-6 shadow-sm relative overflow-hidden">
      <div className="flex items-center justify-between border-b border-brand-100 pb-4">
        <div className="flex items-center gap-3">
          <div className="flex h-10 w-10 items-center justify-center rounded-xl bg-brand-600 text-white shadow-sm">
            <Sparkles className="h-5 w-5" />
          </div>
          <div>
            <h2 className="text-base font-bold text-slate-950">Guide de démarrage SmartTijara</h2>
            <p className="text-xs font-medium text-slate-500">
              {completedCount} sur {steps.length} étapes complétées ({progressPercent}%)
            </p>
          </div>
        </div>

        <button
          type="button"
          onClick={handleDismiss}
          disabled={isDismissing}
          className="flex h-8 w-8 items-center justify-center rounded-lg text-slate-400 hover:bg-slate-100 hover:text-slate-700 transition-colors"
          title="Masquer le guide"
        >
          {isDismissing ? <Loader2 className="h-4 w-4 animate-spin" /> : <X className="h-4 w-4" />}
        </button>
      </div>

      {/* Progress Bar */}
      <div className="mt-4 h-1.5 w-full overflow-hidden rounded-full bg-slate-100">
        <div
          className="h-full bg-brand-600 transition-all duration-500"
          style={{ width: `${progressPercent}%` }}
        />
      </div>

      {/* Steps List */}
      <div className="mt-5 grid gap-3 sm:grid-cols-2">
        {steps.map((step) => {
          const content = (
            <div
              className={`flex items-start gap-3 rounded-xl border p-3.5 transition-all ${
                step.completed
                  ? 'border-emerald-200 bg-emerald-50 text-emerald-900'
                  : 'border-slate-200 bg-white hover:border-brand-300 hover:shadow-sm cursor-pointer'
              }`}
            >
              {step.completed ? (
                <CheckCircle2 className="h-5 w-5 shrink-0 text-emerald-600 mt-0.5" />
              ) : (
                <Circle className="h-5 w-5 shrink-0 text-slate-300 mt-0.5" />
              )}
              <div className="flex-1 min-w-0">
                <p className={`text-xs font-bold ${step.completed ? 'text-emerald-900' : 'text-slate-900'}`}>
                  {step.title}
                </p>
                <p className={`mt-0.5 text-[11px] leading-snug ${step.completed ? 'text-emerald-700' : 'text-slate-500'}`}>
                  {step.description}
                </p>
                {step.helperText && (
                  <p className="mt-1 text-[11px] font-medium text-amber-700">
                    {step.helperText}
                  </p>
                )}
              </div>
              {!step.completed && (
                <ArrowRight className="h-4 w-4 shrink-0 text-slate-400 self-center" />
              )}
            </div>
          );

          if (step.completed) {
            return <div key={step.id}>{content}</div>;
          }

          if (step.href) {
            return (
              <Link key={step.id} href={step.href}>
                {content}
              </Link>
            );
          }

          return (
            <button key={step.id} type="button" onClick={step.onClick} className="text-left w-full">
              {content}
            </button>
          );
        })}
      </div>
    </section>
  );
}
