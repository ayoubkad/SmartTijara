'use client';

import { useI18n } from '@/lib/i18n';

import type { ReactNode } from 'react';
import Link from 'next/link';
import { ArrowLeft, ArrowUpLeft, Check, Clock, MessageCircle, MessageSquareWarning, Package, PackageX, Store, TrendingDown, UserRound, Zap } from 'lucide-react';
import LandingNavigation from '@/components/landing/LandingNavigation';
import ProductPreview from '@/components/landing/ProductPreview';
import HeroAtmosphere from '@/components/landing/HeroAtmosphere';
import InteractiveAiDemo from '@/components/landing/InteractiveAiDemo';
import SmartRoiCalculator from '@/components/landing/SmartRoiCalculator';
import TestimonialsSection from '@/components/landing/TestimonialsSection';
import DashboardInteractivePreview from '@/components/landing/DashboardInteractivePreview';
import PricingSection from '@/components/landing/PricingSection';
import FaqAccordion from '@/components/landing/FaqAccordion';
import { HeroEntrance, ScrollReveal, StaggerContainer, StaggerItem } from '@/components/landing/ScrollReveal';

function SectionLabel({ children }: { children: ReactNode }) {
  return <span className="landing-eyebrow">{children}</span>;
}

function Brand({ light = false, staticDisplay = false }: { light?: boolean; staticDisplay?: boolean }) {
  const { t } = useI18n();
  const className = `landing-brand${light ? ' landing-brand--light' : ''}`;
  const content = (
    <>
      <span className="landing-brand-mark" aria-hidden="true">
        <Store size={20} strokeWidth={2.1} />
      </span>
      <bdi dir="ltr">SmartTijara</bdi>
    </>
  );
  return staticDisplay ? (
    <span className={className}>{content}</span>
  ) : (
    <Link href="/" className={className} aria-label={t('landing.home.aria')}>
      {content}
    </Link>
  );
}

export default function HomeContent() {
  const { t } = useI18n();
const problems = [
  { number: '01', title: t('landing.problems.messages.title'), text: t('landing.problems.messages.description'), icon: MessageSquareWarning },
  { number: '02', title: t('landing.problems.context.title'), text: t('landing.problems.context.description'), icon: Clock },
  { number: '03', title: t('landing.problems.orders.title'), text: t('landing.problems.orders.description'), icon: PackageX },
  { number: '04', title: t('landing.problems.opportunities.title'), text: t('landing.problems.opportunities.description'), icon: TrendingDown },
];

const flow = [t('landing.labels.conversations'), t('landing.labels.context'), t('landing.labels.customer'), t('landing.labels.order'), t('landing.labels.followup')];

const questions = [
  {
    question: t('landing.faq.what.question'),
    answer: t('landing.faq.what.answer'),
  },
  {
    question: t('landing.faq.who.question'),
    answer: t('landing.faq.who.answer'),
  },
  {
    question: t('landing.faq.ai.question'),
    answer: t('landing.faq.ai.answer'),
  },
  {
    question: t('landing.faq.orders.question'),
    answer: t('landing.faq.orders.answer'),
  },
  {
    question: t('landing.faq.channels.question'),
    answer: t('landing.faq.channels.answer'),
  },
  {
    question: t('landing.faq.start.question'),
    answer: t('landing.faq.start.answer'),
  },
];


  return (
    <div className="landing" >
      <a className="landing-skip" href="#main">{t('landing.home.skip')}</a>
      <LandingNavigation brand={<Brand />} />

      <main id="main" tabIndex={-1}>
        {/* HERO SECTION (DARK + ATMOSPHERE & PERSPECTIVE GRID) */}
        <section className="landing-hero" aria-labelledby="hero-title">
          <div className="landing-container landing-hero-inner">
            <div className="landing-hero-copy">
              <HeroEntrance delay={0} variant="eyebrow">
                <SectionLabel>
                  <span className="landing-eyebrow-dot" /> {t('landing.hero.eyebrow')}</SectionLabel>
              </HeroEntrance>

              <HeroEntrance delay={0.12} variant="headline">
                <h1 id="hero-title">
                  {t('landing.hero.title')}<br />
                  <span>{t('landing.hero.titleEnd')}</span>
                </h1>
              </HeroEntrance>

              <HeroEntrance delay={0.24} variant="description">
                <p>
                  {t('landing.hero.description')}</p>
              </HeroEntrance>

              <HeroEntrance delay={0.34} variant="cta">
                <div className="landing-hero-actions">
                  <Link className="landing-button landing-button--primary" href="/auth/register">
                    {t('landing.actions.start')}<ArrowLeft className="ltr:rotate-180" size={18} aria-hidden="true" />
                  </Link>
                  <a className="landing-button landing-button--secondary" href="#how-it-works">
                    {t('landing.actions.how')}<ArrowUpLeft className="ltr:-rotate-90" size={17} aria-hidden="true" />
                  </a>
                </div>
              </HeroEntrance>

              <HeroEntrance delay={0.42} variant="note">
                <div className="landing-hero-note">
                  <span className="landing-note-line" aria-hidden="true" />
                  <span>{t('landing.hero.note')}</span>
                  <span className="landing-note-line" aria-hidden="true" />
                </div>
              </HeroEntrance>
            </div>

            <HeroAtmosphere />

            {/* PRODUCT STAGE (EMERGING DIRECTLY FROM THE 3D HORIZON & FLOOR PLANE) */}
            <HeroEntrance delay={0.50} variant="product" className="landing-product-entrance">
              <div className="landing-product-stage" id="product">
                <div className="landing-stage-caption">
                  <span>{t('landing.hero.preview')}</span>
                  <span className="landing-stage-caption-line" />
                </div>
                <ProductPreview />
              </div>
            </HeroEntrance>
          </div>
        </section>

        {/* PROBLEM SECTION (LIGHT EDITORIAL CONTRAST BREAK) */}
        <section className="landing-problem landing-section" aria-labelledby="problem-title">
          <div className="landing-container">
            <ScrollReveal variant="fade-up">
              <div className="landing-section-heading landing-section-heading--split">
                <div>
                  <SectionLabel>{t('landing.problems.eyebrow')}</SectionLabel>
                  <h2 id="problem-title">
                    {t('landing.problems.title')}<br />
                    {t('landing.problems.titleEnd')}</h2>
                </div>
                <p>{t('landing.problems.description')}</p>
              </div>
            </ScrollReveal>

            <StaggerContainer className="landing-problem-grid" stagger={0.08}>
              {problems.map((problem) => {
                const IconComponent = problem.icon;
                return (
                  <StaggerItem as="article" className="landing-problem-item" key={problem.number}>
                    <div className="landing-problem-head">
                      <span className="landing-index" dir="ltr">{problem.number}</span>
                      <span className="landing-problem-icon" aria-hidden="true">
                        <IconComponent size={18} />
                      </span>
                    </div>
                    <h3>{problem.title}</h3>
                    <p>{problem.text}</p>
                  </StaggerItem>
                );
              })}
            </StaggerContainer>
          </div>
        </section>

        {/* SMARTTIJARA FLOW (DARK FOREST) */}
        <section className="landing-flow landing-section" aria-labelledby="flow-title">
          <div className="landing-container">
            <ScrollReveal variant="fade-up">
              <SectionLabel>{t('landing.flow.eyebrow')}</SectionLabel>
              <div className="landing-flow-intro">
                <h2 id="flow-title">
                  <bdi dir="ltr">SmartTijara</bdi>{' '}{t('landing.flow.title')}</h2>
                <p>{t('landing.flow.description')}</p>
              </div>
            </ScrollReveal>

            <StaggerContainer as="ol" className="landing-flow-list" stagger={0.07}>
              {flow.map((step, index) => (
                <StaggerItem as="li" key={step}>
                  <div className="landing-flow-head">
                    <span className="landing-flow-number" dir="ltr">0{index + 1}</span>
                    {index < flow.length - 1 && (
                      <ArrowLeft size={16} className="landing-flow-arrow" aria-hidden="true" />
                    )}
                  </div>
                  <strong>{step}</strong>
                </StaggerItem>
              ))}
            </StaggerContainer>
          </div>
        </section>

        {/* FEATURES 01 & 02 */}
        <section className="landing-features landing-section" id="features" aria-labelledby="features-title">
          <div className="landing-container">
            <ScrollReveal variant="fade-up">
              <div className="landing-section-heading landing-feature-intro">
                <SectionLabel>{t('landing.labels.product')}</SectionLabel>
                <h2 id="features-title">
                  {t('landing.features.title')}<br />
                  {t('landing.features.titleEnd')}</h2>
                <p>{t('landing.features.description')}</p>
              </div>
            </ScrollReveal>

            {/* Feature 01: Conversations */}
            <article className="landing-feature-row">
              <ScrollReveal variant="fade-up" className="landing-feature-copy">
                <span className="landing-feature-count"><bdi dir="ltr">01</bdi> {t('landing.features.conversations.number')}</span>
                <h3>{t('landing.features.conversations.title')}</h3>
                <p>{t('landing.features.conversations.description')}</p>
                <ul>
                  <li><Check size={17} aria-hidden="true" /> {t('landing.features.conversations.statuses')}</li>
                  <li><Check size={17} aria-hidden="true" /> {t('landing.features.conversations.history')}</li>
                  <li><Check size={17} aria-hidden="true" /> {t('landing.features.conversations.takeover')}</li>
                </ul>
              </ScrollReveal>
              <ScrollReveal variant="scale-up" delay={0.1} className="landing-feature-art landing-feature-art--conversation" aria-label={t('landing.features.conversations.aria')}>
                <div className="landing-mini-window">
                  <div className="landing-mini-bar">
                    <span className="landing-mini-title"><MessageCircle size={17} /> {t('landing.labels.conversations')}</span>
                    <span className="landing-demo-tag">{t('landing.labels.example')}</span>
                  </div>
                  <div className="landing-conversation-row landing-conversation-row--active">
                    <span className="landing-avatar">{t('landing.demo.initialCustomer')}</span>
                    <span className="landing-conversation-text">
                      <strong>{t('landing.demo.conversation')}</strong>
                      <small>{t('landing.demo.availabilityMessage')}</small>
                    </span>
                    <span className="landing-status landing-status--warm">{t('landing.labels.followupRequired')}</span>
                  </div>
                  <div className="landing-conversation-row">
                    <span className="landing-avatar landing-avatar--muted">{t('landing.demo.initialOther')}</span>
                    <span className="landing-conversation-text">
                      <strong>{t('landing.demo.otherConversation')}</strong>
                      <small>{t('landing.demo.thanks')}</small>
                    </span>
                    <span className="landing-status">{t('landing.labels.resolved')}</span>
                  </div>
                  <div className="landing-mini-bottom">
                    <span>{t('landing.actions.viewConversation')}</span>
                    <ArrowLeft size={16} aria-hidden="true" />
                  </div>
                </div>
              </ScrollReveal>
            </article>

            {/* Feature 02: Customers */}
            <article className="landing-feature-row landing-feature-row--reverse">
              <ScrollReveal variant="fade-up" className="landing-feature-copy">
                <span className="landing-feature-count"><bdi dir="ltr">02</bdi> {t('landing.features.customers.number')}</span>
                <h3>{t('landing.features.customers.title')}</h3>
                <p>{t('landing.features.customers.description')}</p>
                <ul>
                  <li><Check size={17} aria-hidden="true" /> {t('landing.features.customers.details')}</li>
                  <li><Check size={17} aria-hidden="true" /> {t('landing.labels.conversationStatus')}</li>
                  <li><Check size={17} aria-hidden="true" /> {t('landing.features.customers.orders')}</li>
                </ul>
              </ScrollReveal>
              <ScrollReveal variant="scale-up" delay={0.1} className="landing-feature-art landing-feature-art--customer" aria-label={t('landing.features.customers.aria')}>
                <div className="landing-context-card">
                  <div className="landing-context-top">
                    <span className="landing-context-icon"><UserRound size={23} aria-hidden="true" /></span>
                    <span className="landing-demo-tag">{t('landing.labels.example')}</span>
                  </div>
                  <h4>{t('landing.labels.customerContext')}</h4>
                  <div className="landing-context-line">
                    <span>{t('landing.labels.conversationStatus')}</span>
                    <strong>{t('landing.labels.interested')}</strong>
                  </div>
                  <div className="landing-context-line">
                    <span>{t('landing.labels.lastMessage')}</span>
                    <strong>{t('landing.demo.stillAvailable')}</strong>
                  </div>
                  <div className="landing-context-line">
                    <span>{t('landing.labels.orders')}</span>
                    <strong>{t('landing.labels.linkedConversation')}</strong>
                  </div>
                </div>
              </ScrollReveal>
            </article>
          </div>
        </section>

        {/* AI SECTION (DEEP BLACK / FOREST) */}
        <section className="landing-ai landing-section" aria-labelledby="ai-title">
          <div className="landing-container landing-ai-grid">
            <ScrollReveal variant="fade-up">
              <SectionLabel>{t('landing.ai.eyebrow')}</SectionLabel>
              <h2 id="ai-title">
                {t('landing.ai.title')}<br />
                {t('landing.ai.titleEnd')}</h2>
              <p>
                {t('landing.ai.description')}</p>
              <div className="landing-ai-footnote">{t('landing.ai.note')}</div>
            </ScrollReveal>

            <ScrollReveal variant="scale-up" delay={0.1} aria-label={t('landing.ai.aria')}>
              <InteractiveAiDemo />
            </ScrollReveal>
          </div>
        </section>

        {/* FEATURE 03: ORDERS */}
        <section className="landing-feature-orders landing-section" aria-labelledby="orders-title">
          <div className="landing-container">
            <article className="landing-feature-row">
              <ScrollReveal variant="fade-up" className="landing-feature-copy">
                <span className="landing-feature-count"><bdi dir="ltr">03</bdi> {t('landing.features.orders.number')}</span>
                <h3 id="orders-title">{t('landing.features.orders.title')}</h3>
                <p>{t('landing.features.orders.description')}</p>
                <ul>
                  <li><Check size={17} aria-hidden="true" /> {t('landing.features.orders.details')}</li>
                  <li><Check size={17} aria-hidden="true" /> {t('landing.features.orders.statuses')}</li>
                  <li><Check size={17} aria-hidden="true" /> {t('landing.features.orders.context')}</li>
                </ul>
              </ScrollReveal>
              <ScrollReveal variant="scale-up" delay={0.1} className="landing-feature-art landing-feature-art--order" aria-label={t('landing.features.orders.aria')}>
                <div className="landing-order-card">
                  <div className="landing-order-head">
                    <span className="landing-mini-title"><Package size={18} /> {t('landing.demo.linkedOrder')}</span>
                    <span className="landing-demo-tag">{t('landing.labels.example')}</span>
                  </div>
                  <div className="landing-order-product">
                    <span className="landing-product-square"><Package size={25} aria-hidden="true" /></span>
                    <span>
                      <strong>{t('landing.demo.catalogProduct')}</strong>
                      <small>{t('landing.demo.quantity')}</small>
                    </span>
                  </div>
                  <div className="landing-order-steps">
                    <span className="is-done">{t('landing.labels.confirmed')}</span>
                    <span className="is-current">{t('landing.labels.inTransit')}</span>
                    <span>{t('landing.labels.delivered')}</span>
                  </div>
                </div>
              </ScrollReveal>
            </article>
          </div>
        </section>

        {/* INTEGRATIONS SECTION (DARK) */}
        <section className="landing-integrations landing-section" aria-labelledby="integrations-title">
          <div className="landing-container landing-integrations-grid">
            <ScrollReveal variant="fade-up">
              <SectionLabel>{t('landing.channels.eyebrow')}</SectionLabel>
              <h2 id="integrations-title">{t('landing.channels.title')}</h2>
              <p>{t('landing.channels.description')}</p>
            </ScrollReveal>

            <StaggerContainer className="landing-channel-list" stagger={0.1}>
              <StaggerItem className="landing-channel-card">
                <div className="landing-channel-card-head">
                  <div className="landing-channel-identity">
                    <span className="landing-channel-glyph" aria-hidden="true">W</span>
                    <div>
                      <bdi dir="ltr" className="landing-channel-name">WhatsApp</bdi>
                      <span className="landing-channel-sub">{t('landing.channels.whatsapp.subtitle')}</span>
                    </div>
                  </div>
                  <span className="landing-channel-status landing-channel-status--live">{t('landing.channels.available')}</span>
                </div>
                <p className="landing-channel-desc">
                  {t('landing.channels.whatsapp.description')}</p>
              </StaggerItem>

              <StaggerItem className="landing-channel-card">
                <div className="landing-channel-card-head">
                  <div className="landing-channel-identity">
                    <span className="landing-channel-glyph" aria-hidden="true">I</span>
                    <div>
                      <bdi dir="ltr" className="landing-channel-name">Instagram</bdi>
                      <span className="landing-channel-sub">{t('landing.channels.instagram.subtitle')}</span>
                    </div>
                  </div>
                  <span className="landing-channel-status landing-channel-status--live">{t('landing.channels.available')}</span>
                </div>
                <p className="landing-channel-desc">
                  {t('landing.channels.instagram.description')}</p>
              </StaggerItem>
            </StaggerContainer>
          </div>
        </section>

        {/* SMART ROI & TIME SAVINGS CALCULATOR */}
        <SmartRoiCalculator />

        {/* SOCIAL PROOF & TRUST INDICATORS */}
        <TestimonialsSection />

        {/* DASHBOARD SHOWCASE */}
        <section className="landing-dashboard landing-section" aria-labelledby="dashboard-title">
          <div className="landing-container">
            <ScrollReveal variant="fade-up">
              <div className="landing-section-heading landing-section-heading--split">
                <div>
                  <SectionLabel>{t('landing.labels.overview')}</SectionLabel>
                  <h2 id="dashboard-title">
                    {t('landing.overview.title')}<br />
                    {t('landing.overview.titleEnd')}</h2>
                </div>
                <p>{t('landing.overview.description')}</p>
              </div>
            </ScrollReveal>

            <ScrollReveal variant="scale-up" delay={0.1} aria-label={t('landing.overview.aria')}>
              <DashboardInteractivePreview />
            </ScrollReveal>
          </div>
        </section>

        {/* HOW IT WORKS + START ACTION (DARK) */}
        <section className="landing-how landing-section" id="how-it-works" aria-labelledby="how-title">
          <div className="landing-container">
            <ScrollReveal variant="fade-up">
              <div className="landing-section-heading">
                <SectionLabel>{t('landing.how.eyebrow')}</SectionLabel>
                <h2 id="how-title">{t('landing.how.title')}</h2>
              </div>
            </ScrollReveal>

            <StaggerContainer as="ol" className="landing-how-list" stagger={0.09}>
              <StaggerItem as="li">
                <span dir="ltr">01</span>
                <h3>{t('landing.how.register.title')}</h3>
                <p>{t('landing.how.register.description')}</p>
              </StaggerItem>
              <StaggerItem as="li">
                <span dir="ltr">02</span>
                <h3>{t('landing.how.conversations.title')}</h3>
                <p>{t('landing.how.conversations.description')}</p>
              </StaggerItem>
              <StaggerItem as="li">
                <span dir="ltr">03</span>
                <h3>{t('landing.how.orders.title')}</h3>
                <p>{t('landing.how.orders.description')}</p>
              </StaggerItem>
            </StaggerContainer>

            {/* START BANNER (INTEGRATED CALLOUT BANNER) */}
            <ScrollReveal variant="scale-up" delay={0.12} className="landing-start-banner" id="start" aria-labelledby="start-title">
              <div>
                <SectionLabel>{t('landing.start.eyebrow')}</SectionLabel>
                <h3 id="start-title">{t('landing.start.title')}</h3>
                <p>
                  {t('landing.start.prefix')}{' '}
                  <bdi dir="ltr">WhatsApp</bdi>{' '}
                  {t('landing.start.suffix')}{' '}
                  <a href="#pricing" className="landing-inline-link">
                    {t('landing.start.pricingLink')}
                  </a>
                </p>
              </div>
              <Link className="landing-button landing-button--primary" href="/auth/register">
                {t('landing.actions.create')}<ArrowLeft className="ltr:rotate-180" size={18} aria-hidden="true" />
              </Link>
            </ScrollReveal>
          </div>
        </section>

        {/* PRICING SECTION */}
        <PricingSection />

        {/* FAQ */}
        <section className="landing-faq landing-section" id="faq" aria-labelledby="faq-title">
          <div className="landing-container landing-faq-grid">
            <ScrollReveal variant="fade-up" className="landing-faq-intro">
              <SectionLabel>{t('landing.faq.eyebrow')}</SectionLabel>
              <h2 id="faq-title">{t('landing.faq.title')}</h2>
              <p>{t('landing.faq.description')}</p>
            </ScrollReveal>

            <ScrollReveal variant="fade-up" delay={0.08} className="landing-faq-items">
              <FaqAccordion items={questions} />
            </ScrollReveal>
          </div>
        </section>

        {/* FINAL CTA (DEEP EMERALD / BLACK) */}
        <section className="landing-final" aria-labelledby="final-title">
          <div className="landing-container">
            <ScrollReveal variant="scale-up" className="landing-final-inner">
              <SectionLabel>{t('landing.final.eyebrow')}</SectionLabel>
              <h2 id="final-title">
                {t('landing.final.title')}<br />
                {t('landing.final.titleEnd')}</h2>
              <p>{t('landing.final.description')}</p>
              <Link className="landing-button landing-button--light" href="/auth/register">
                {t('landing.actions.start')}<ArrowLeft size={18} aria-hidden="true" />
              </Link>
            </ScrollReveal>
          </div>
        </section>
      </main>

      {/* FOOTER (NEAR-BLACK) */}
      <footer className="landing-footer">
        <div className="landing-container">
          <div className="landing-footer-top">
            <div>
              <Brand />
              <p>{t('landing.footer.tagline')}</p>
            </div>
            <nav aria-label={t('landing.footer.aria')}>
              <a href="#product">{t('landing.labels.product')}</a>
              <a href="#features">{t('landing.labels.features')}</a>
              <a href="#how-it-works">{t('landing.how.eyebrow')}</a>
              <a href="#pricing">{t('landing.labels.pricing')}</a>
              <a href="#faq">{t('landing.labels.questions')}</a>
              <Link href="/auth/login">{t('landing.actions.login')}</Link>
            </nav>
          </div>
          <div className="landing-footer-bottom">
            <span>© {new Date().getFullYear()} <bdi dir="ltr">SmartTijara</bdi></span>
            <span>{t('landing.footer.morocco')}</span>
          </div>
        </div>
      </footer>
    </div>
  );
}
