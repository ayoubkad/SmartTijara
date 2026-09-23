'use client';

import React from 'react';
import Link from 'next/link';
import { motion, useReducedMotion } from 'framer-motion';
import {
  ArrowRight,
  BarChart3,
  Bot,
  CheckCircle2,
  MessageCircle,
  ShieldCheck,
  Sparkles,
  Store,
  Zap,
} from 'lucide-react';

const CURRENT_YEAR = new Date().getFullYear();

type AuthMode = 'login' | 'register';

interface AuthShellProps {
  mode: AuthMode;
  title: string;
  subtitle: string;
  children: React.ReactNode;
}

const heroCopy = {
  login: {
    eyebrow: 'Accès sécurisé au tableau de bord',
    title: 'Pilotez votre commerce WhatsApp en toute confiance.',
    highlight: 'en toute confiance.',
    description:
      'Retrouvez vos produits, conversations et indicateurs dans un espace clair, conçu pour votre activité quotidienne.',
  },
  register: {
    eyebrow: 'Commencez gratuitement',
    title: 'Lancez votre boutique intelligente en quelques minutes.',
    highlight: 'en quelques minutes.',
    description:
      'Connectez votre catalogue, automatisez les réponses et transformez WhatsApp en canal de vente moderne.',
  },
} as const;

const features = [
  {
    icon: ShieldCheck,
    title: 'Données sécurisées',
    text: 'Des sessions chiffrées et des données client traitées avec soin.',
    tone: 'text-brand-200 bg-brand-500/20',
  },
  {
    icon: Zap,
    title: 'WhatsApp instantané',
    text: 'Un parcours simple entre les conversations client et votre catalogue.',
    tone: 'text-emerald-200 bg-emerald-500/20',
  },
  {
    icon: BarChart3,
    title: 'Indicateurs de croissance',
    text: 'Des signaux commerciaux clairs pour choisir la prochaine action.',
    tone: 'text-amber-200 bg-amber-500/20',
  },
];

function AuthTabs({ mode }: { mode: AuthMode }) {
  return (
    <div className="mx-auto mb-8 grid w-full max-w-sm grid-cols-2 rounded-lg border border-border bg-muted p-1 text-sm font-semibold">
      <Link
        href="/auth/login"
        className={`relative flex h-10 items-center justify-center rounded-md transition-colors ${
          mode === 'login' ? 'text-primary-foreground' : 'text-muted-foreground hover:text-foreground'
        }`}
      >
        {mode === 'login' && (
          <motion.span
            layoutId="auth-active-tab"
            className="absolute inset-0 rounded-md bg-primary shadow-sm"
            transition={{ type: 'spring', stiffness: 420, damping: 34 }}
          />
        )}
        <span className="relative z-10">Se connecter</span>
      </Link>
      <Link
        href="/auth/register"
        className={`relative flex h-10 items-center justify-center rounded-md transition-colors ${
          mode === 'register' ? 'text-primary-foreground' : 'text-muted-foreground hover:text-foreground'
        }`}
      >
        {mode === 'register' && (
          <motion.span
            layoutId="auth-active-tab"
            className="absolute inset-0 rounded-md bg-primary shadow-sm"
            transition={{ type: 'spring', stiffness: 420, damping: 34 }}
          />
        )}
        <span className="relative z-10">Créer un compte</span>
      </Link>
    </div>
  );
}

function CommercePreview() {
  return (
    <div className="relative mt-10 overflow-hidden rounded-lg border border-white/10 bg-white/[0.06] p-4 shadow-2xl backdrop-blur-md">
      <div className="absolute inset-x-0 top-0 h-px bg-gradient-to-r from-transparent via-accent/80 to-transparent" />
      <div className="flex items-center justify-between border-b border-white/10 pb-3">
        <div className="flex items-center gap-2">
          <span className="h-2.5 w-2.5 rounded-full bg-emerald-400" />
          <span className="text-xs font-bold uppercase tracking-[0.18em] text-white/65">
            Flux commercial en direct
          </span>
        </div>
        <Bot className="h-4 w-4 text-ai-foreground/90" />
      </div>

      <div className="grid gap-4 pt-4 sm:grid-cols-[1fr_0.84fr]">
        <div className="space-y-3">
          <div className="max-w-[82%] rounded-lg rounded-tl-sm bg-white/10 p-3 text-sm text-white">
            Bonjour, ce produit est-il disponible ?
          </div>
          <div className="ml-auto max-w-[86%] rounded-lg rounded-tr-sm bg-emerald-400/95 p-3 text-sm font-medium text-emerald-950">
            Oui, il est en stock. Je peux vous envoyer les détails.
          </div>
          <div className="flex items-center gap-2 rounded-lg border border-white/10 bg-sidebar-accent/50 p-3">
            <MessageCircle className="h-5 w-5 text-emerald-200" />
            <div>
              <p className="text-sm font-semibold text-white">WhatsApp synchronisé</p>
              <p className="text-xs text-white/55">Assistant IA prêt</p>
            </div>
          </div>
        </div>

        <div className="rounded-lg border border-white/10 bg-white/[0.07] p-3">
          <div className="mb-4 flex items-center justify-between">
            <p className="text-xs font-bold uppercase tracking-[0.14em] text-white/55">Aujourd’hui</p>
            <Sparkles className="h-4 w-4 text-accent" />
          </div>
          <div className="space-y-3">
            {[72, 48, 86].map((width, index) => (
              <div key={width} className="space-y-1.5">
                <div className="h-2 rounded-full bg-white/10">
                  <motion.div
                    className="h-2 rounded-full bg-gradient-to-r from-secondary via-ai to-accent"
                    initial={{ width: 0 }}
                    animate={{ width: `${width}%` }}
                    transition={{ duration: 0.8, delay: 0.12 * index, ease: [0.22, 1, 0.36, 1] }}
                  />
                </div>
              </div>
            ))}
          </div>
          <div className="mt-4 flex items-center gap-2 rounded-md bg-white/10 p-2 text-xs font-semibold text-white">
            <CheckCircle2 className="h-4 w-4 text-emerald-200" />
            +24 % de conversion
          </div>
        </div>
      </div>
    </div>
  );
}

export default function AuthShell({ mode, title, subtitle, children }: AuthShellProps) {
  const reduceMotion = useReducedMotion();
  const copy = heroCopy[mode];

  return (
    <div className="relative min-h-screen overflow-hidden bg-background text-foreground">
      <div
        aria-hidden
        className="absolute inset-0 bg-[linear-gradient(hsl(var(--primary)/0.045)_1px,transparent_1px),linear-gradient(90deg,hsl(var(--primary)/0.045)_1px,transparent_1px)] bg-[size:32px_32px]"
      />
      <div className="relative grid min-h-screen lg:grid-cols-[minmax(0,0.95fr)_minmax(500px,1fr)]">
        <aside className="relative hidden overflow-hidden bg-sidebar text-sidebar-foreground lg:flex lg:flex-col lg:justify-between lg:px-12 lg:py-10 xl:px-16">
          <div
            aria-hidden
            className="absolute inset-0 bg-[linear-gradient(145deg,hsl(var(--sidebar))_0%,hsl(222_58%_19%)_58%,hsl(188_42%_78%)_135%)]"
          />
          <div
            aria-hidden
            className="absolute inset-0 opacity-30 [background-image:linear-gradient(rgba(255,255,255,.08)_1px,transparent_1px),linear-gradient(90deg,rgba(255,255,255,.08)_1px,transparent_1px)] [background-size:30px_30px]"
          />

          <div className="relative z-10 flex items-center gap-3">
            <div className="flex h-11 w-11 items-center justify-center rounded-lg border border-white/10 bg-white/10 text-secondary shadow-sm">
              <Store className="h-6 w-6" />
            </div>
            <span className="text-2xl font-bold text-white">SmartTijara</span>
          </div>

          <div className="relative z-10 max-w-xl py-12">
            <motion.div
              key={`${mode}-hero`}
              initial={reduceMotion ? { opacity: 0 } : { opacity: 0, y: 18 }}
              animate={{ opacity: 1, y: 0 }}
              transition={{ duration: 0.5, ease: [0.22, 1, 0.36, 1] }}
            >
              <div className="mb-7 inline-flex items-center gap-2 rounded-full border border-secondary/35 bg-secondary/15 px-4 py-2 text-xs font-bold uppercase tracking-[0.14em] text-secondary">
                <Sparkles className="h-3.5 w-3.5" />
                {copy.eyebrow}
              </div>
              <h1 className="max-w-[14ch] text-4xl font-extrabold leading-[1.06] text-white xl:text-5xl">
                {copy.title.replace(copy.highlight, '')}
                <span className="bg-gradient-to-r from-secondary via-ai to-accent bg-clip-text text-transparent">
                  {copy.highlight}
                </span>
              </h1>
              <p className="mt-6 max-w-lg text-lg leading-8 text-white/62">{copy.description}</p>
            </motion.div>

            <CommercePreview />

            <div className="mt-8 hidden gap-3 2xl:grid">
              {features.map((feature, index) => {
                const Icon = feature.icon;

                return (
                  <motion.div
                    key={feature.title}
                    initial={reduceMotion ? { opacity: 0 } : { opacity: 0, x: -14 }}
                    animate={{ opacity: 1, x: 0 }}
                    transition={{ duration: 0.45, delay: 0.08 * index, ease: [0.22, 1, 0.36, 1] }}
                    className="flex items-start gap-4 rounded-lg border border-white/10 bg-white/[0.06] p-4 backdrop-blur-sm"
                  >
                    <div className={`flex h-10 w-10 shrink-0 items-center justify-center rounded-lg ${feature.tone}`}>
                      <Icon className="h-5 w-5" />
                    </div>
                    <div>
                      <h3 className="font-semibold text-white">{feature.title}</h3>
                      <p className="mt-1 text-sm leading-6 text-white/55">{feature.text}</p>
                    </div>
                  </motion.div>
                );
              })}
            </div>
          </div>

          <div className="relative z-10 flex items-center justify-between text-sm text-white/45">
            <span>© {CURRENT_YEAR} SmartTijara</span>
            <span className="inline-flex items-center gap-2">
              Conçu pour le Maroc
              <ArrowRight className="h-3.5 w-3.5" />
            </span>
          </div>
        </aside>

        <main className="relative flex min-h-screen items-start justify-center overflow-y-auto px-5 py-8 sm:px-8 lg:sticky lg:top-0 lg:h-screen lg:px-12">
          <div className="w-full max-w-[500px]">
            <Link href="/" className="mx-auto mb-8 flex w-fit items-center gap-3 lg:hidden">
              <div className="flex h-10 w-10 items-center justify-center rounded-lg bg-primary text-primary-foreground">
                <Store className="h-5 w-5" />
              </div>
              <span className="text-xl font-bold text-foreground">SmartTijara</span>
            </Link>

            <AuthTabs mode={mode} />

            <motion.div
              layout
              className="rounded-lg border border-border bg-card p-6 shadow-[0_24px_70px_-40px_rgba(15,23,42,0.5)] sm:p-8"
              initial={reduceMotion ? { opacity: 0 } : { opacity: 0, y: 18, scale: 0.98 }}
              animate={{ opacity: 1, y: 0, scale: 1 }}
              transition={{ duration: 0.42, ease: [0.22, 1, 0.36, 1] }}
            >
              <div className="mb-8 text-center">
                <p className="mb-3 text-xs font-bold uppercase tracking-[0.18em] text-secondary">
                  {mode === 'login' ? 'Heureux de vous revoir' : 'Vendez plus intelligemment'}
                </p>
                <h2 className="text-3xl font-bold tracking-tight text-foreground sm:text-4xl">{title}</h2>
                <p className="mt-3 text-base leading-7 text-muted-foreground">{subtitle}</p>
              </div>

              {children}
            </motion.div>
          </div>
        </main>
      </div>
    </div>
  );
}
