'use client';

import { useI18n } from '@/lib/i18n';

import React from 'react';
import LanguageSelector from '@/components/LanguageSelector';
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
  const { t: translate } = useI18n();
  return (
    <Link href="/" className={`auth-brand ${className}`} aria-label={translate('auth.home')}>
      <span className="auth-brand-mark"><Store size={22} strokeWidth={1.8} aria-hidden="true" /></span>
      <bdi dir="ltr">SmartTijara<span className="auth-brand-dot">.</span></bdi>
    </Link>
  );
}

// Static product illustration. These example messages are never account data.
function ProductPreview() {
  const { t: translate } = useI18n();
  return (
    <div className="auth-product-scene">
      <div className="auth-product-window" aria-hidden="true">
        <div className="auth-product-topbar">
          <span className="auth-window-dots"><i /><i /><i /></span>
          <span>{translate('auth.preview.workspace')}</span>
          <span className="auth-preview-label">{translate('auth.preview.label')}</span>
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
              <div><strong>Sara A.</strong><span><i /> {translate('auth.preview.conversation')}</span></div>
              <span className="auth-chat-more">···</span>
            </div>
            <div className="auth-chat-messages">
              <span className="auth-chat-day">{translate('auth.preview.today')}</span>
              <div className="auth-demo-message">{translate('auth.preview.customer')}<small>10:42</small></div>
              <div className="auth-demo-message is-reply">
                <span className="auth-demo-agent"><Sparkles size={12} /> {translate('auth.preview.agent')}</span>
                {translate('auth.preview.reply')}<small>10:43 <Check size={11} /></small>
              </div>
            </div>
            <div className="auth-demo-composer"><span>{translate('auth.preview.composer')}</span><Send size={14} /></div>
          </div>
        </div>
      </div>
      <div className="auth-order-preview" aria-hidden="true">
        <span className="auth-order-icon"><Package size={20} /></span>
        <div><strong>{translate('auth.preview.order')}</strong><span>{translate('auth.preview.context')}</span></div>
        <span className="auth-order-check"><Check size={15} /></span>
      </div>
      <span className="sr-only">{translate('auth.preview.description')}</span>
    </div>
  );
}

export default function AuthShell({ mode, title, subtitle, children }: AuthShellProps) {
  const { t: translate } = useI18n();
  const isLogin = mode === 'login';
  return (
    <div className={`auth-experience auth-experience--${mode}`}>
      <a className="auth-skip" href="#auth-form">{translate('auth.skip')}</a>
      <aside className="auth-story" aria-label={translate('auth.discover')}>
        <Brand />
        <div className="auth-story-content">
          <p className="auth-eyebrow"><span /> {translate('auth.eyebrow')}</p>
          <h2>
            {translate('auth.story.title')}{' '}
            <span className="block">{translate('auth.story.connected')}</span>
          </h2>
          <p className="auth-story-description">{translate('auth.story.description')}</p>
          <ProductPreview />
          <div className="auth-story-benefits">
            <span><Check size={15} aria-hidden="true" /> {translate('auth.story.centralized')}</span>
            <span><Check size={15} aria-hidden="true" /> {translate('auth.story.followup')}</span>
          </div>
        </div>
        <p className="auth-story-footer"><span className="auth-footer-line" /> {translate('auth.story.morocco')}</p>
      </aside>
      <div className="auth-form-side">
        <header className="auth-header">
          <Brand className="auth-mobile-brand" />
          <LanguageSelector />
          {mode !== 'completion' && <nav className="auth-header-switch" aria-label={translate('auth.access')}>
            <span>{isLogin ? translate('auth.new') : translate('auth.existing')}</span>
            <Link href={isLogin ? '/auth/register' : '/auth/login'}>
              {isLogin ? translate('auth.create') : translate('auth.login')}<ArrowRight className="rtl:rotate-180" size={15} aria-hidden="true" />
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
          <Link href="/"><ArrowLeft className="rtl:rotate-180" size={14} aria-hidden="true" /> {translate('auth.backHome')}</Link>
          <span>© {new Date().getFullYear()} SmartTijara</span>
        </footer>
      </div>
    </div>
  );
}
