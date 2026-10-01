'use client';

import React from 'react';
import Link from 'next/link';
import { ArrowLeft, ArrowRight, Check, CircleHelp, LayoutGrid, MessageCircle, Package, Send, Sparkles, Store, Users } from 'lucide-react';

type AuthMode = 'login' | 'register' | 'completion';
interface AuthShellProps {
  mode: AuthMode;
  title: string;
  subtitle: string;
  children: React.ReactNode;
}

function Brand({ className = '' }: { className?: string }) {
  return (
    <Link href="/" className={`auth-brand ${className}`} aria-label="SmartTijara — accueil">
      <span className="auth-brand-mark"><Store size={22} strokeWidth={1.8} aria-hidden="true" /></span>
      SmartTijara<span className="auth-brand-dot">.</span>
    </Link>
  );
}

// Static product illustration. These example messages are never account data.
function ProductPreview() {
  return (
    <div className="auth-product-scene">
      <div className="auth-product-window" aria-hidden="true">
        <div className="auth-product-topbar">
          <span className="auth-window-dots"><i /><i /><i /></span>
          <span>Votre espace SmartTijara</span>
          <span className="auth-preview-label">Aperçu</span>
        </div>
        <div className="auth-product-body">
          <div className="auth-product-rail">
            <span className="auth-rail-brand"><Store size={17} /></span>
            <span><LayoutGrid size={17} /></span>
            <span className="is-selected"><MessageCircle size={17} /></span>
            <span><Users size={17} /></span>
            <span><Package size={17} /></span>
            <span className="auth-rail-help"><CircleHelp size={17} /></span>
          </div>
          <div className="auth-product-chat">
            <div className="auth-chat-heading">
              <span className="auth-demo-avatar">SA</span>
              <div><strong>Sara A.</strong><span><i /> Conversation WhatsApp</span></div>
              <span className="auth-chat-more">···</span>
            </div>
            <div className="auth-chat-messages">
              <span className="auth-chat-day">Aujourd’hui</span>
              <div className="auth-demo-message">Bonjour, le sac beige est disponible ?<small>10:42</small></div>
              <div className="auth-demo-message is-reply">
                <span className="auth-demo-agent"><Sparkles size={12} /> Agent IA SmartTijara</span>
                Oui Sara ! Je prépare votre commande pour le sac beige.
                <small>10:43 <Check size={11} /></small>
              </div>
            </div>
            <div className="auth-demo-composer"><span>Répondre à Sara…</span><Send size={14} /></div>
          </div>
        </div>
      </div>
      <div className="auth-order-preview" aria-hidden="true">
        <span className="auth-order-icon"><Package size={20} /></span>
        <div><strong>Une conversation. Une commande.</strong><span>Tout le contexte, au même endroit.</span></div>
        <span className="auth-order-check"><Check size={15} /></span>
      </div>
      <span className="sr-only">Aperçu illustratif : l’agent IA SmartTijara répond à Sara sur WhatsApp et prépare sa commande.</span>
    </div>
  );
}

export default function AuthShell({ mode, title, subtitle, children }: AuthShellProps) {
  const isLogin = mode === 'login';
  return (
    <div className={`auth-experience auth-experience--${mode}`}>
      <a className="auth-skip" href="#auth-form">Aller au formulaire</a>
      <aside className="auth-story" aria-label="Découvrez SmartTijara">
        <Brand />
        <div className="auth-story-content">
          <p className="auth-eyebrow"><span /> VOTRE AGENT IA SUR WHATSAPP</p>
          <h2>Votre commerce.<br /><span>Tout se connecte.</span></h2>
          <p className="auth-story-description">Votre agent IA répond sur WhatsApp. Les commandes suivent, vous gardez le fil.</p>
          <ProductPreview />
          <div className="auth-story-benefits">
            <span><Check size={15} aria-hidden="true" /> Conversations centralisées</span>
            <span><Check size={15} aria-hidden="true" /> Suivi simplifié</span>
          </div>
        </div>
        <p className="auth-story-footer"><span className="auth-footer-line" /> Pensé pour les commerçants au Maroc.</p>
      </aside>
      <div className="auth-form-side">
        <header className="auth-header">
          <Brand className="auth-mobile-brand" />
          {mode !== 'completion' && <nav className="auth-header-switch" aria-label="Accès au compte">
            <span>{isLogin ? 'Nouveau sur SmartTijara ?' : 'Déjà un compte ?'}</span>
            <Link href={isLogin ? '/auth/register' : '/auth/login'}>
              {isLogin ? 'Créer un compte' : 'Se connecter'}<ArrowRight size={15} aria-hidden="true" />
            </Link>
          </nav>}
        </header>
        <main className="auth-main" id="auth-form" tabIndex={-1}>
          <div className="auth-form-card">
            <div className="auth-form-heading">
              <span className="auth-form-symbol"><Store size={22} strokeWidth={1.6} aria-hidden="true" /></span>
              <h1>{title}</h1>
              <p>{subtitle}</p>
            </div>
            {children}
          </div>
        </main>
        <footer className="auth-page-footer">
          <Link href="/"><ArrowLeft size={14} aria-hidden="true" /> Retour au site</Link>
          <span>© {new Date().getFullYear()} SmartTijara</span>
        </footer>
      </div>
    </div>
  );
}
