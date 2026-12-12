'use client';

import Link from 'next/link';
import { ArrowDown, ArrowRight, CircleCheck, MessagesSquare, PackageCheck, Store, UserRoundCheck } from 'lucide-react';
import { useI18n } from '@/lib/i18n';
import LandingNavigation from './LandingNavigation';
import ProductPreview from './ProductPreview';
import InteractiveAiDemo from './InteractiveAiDemo';
import SmartRoiCalculator from './SmartRoiCalculator';
import DashboardInteractivePreview from './DashboardInteractivePreview';
import PricingSection from './PricingSection';
import FaqAccordion from './FaqAccordion';
import { ScrollReveal, StaggerContainer, StaggerItem } from './ScrollReveal';

function Brand() {
  const { t } = useI18n();
  return (
    <Link href="/" className="landing-brand" aria-label={t('landing.home.aria')}>
      <span className="landing-brand-mark"><Store size={21} aria-hidden="true" /></span>
      <bdi dir="ltr">{t('landing.brand')}</bdi>
    </Link>
  );
}

function RegisterLink() {
  const { t } = useI18n();
  return (
    <Link className="landing-button landing-button--primary" href="/auth/register">
      {t('landing.actions.start')}
      <ArrowRight className="rtl:rotate-180" size={18} aria-hidden="true" />
    </Link>
  );
}

function Hero() {
  const { t } = useI18n();
  return (
    <section className="landing-hero" aria-labelledby="hero-title">
      <div className="landing-container landing-split">
        <div className="landing-hero-copy">
          <span className="landing-eyebrow"><span className="landing-dot" />{t('landing.hero.eyebrow')}</span>
          <h1 id="hero-title">{t('landing.hero.title')} <span>{t('landing.hero.titleEnd')}</span></h1>
          <p>{t('landing.hero.description')}</p>
          <div className="landing-hero-actions">
            <RegisterLink />
            <a className="landing-button landing-button--secondary" href="#how-it-works">
              {t('landing.actions.how')}<ArrowDown size={17} aria-hidden="true" />
            </a>
          </div>
          <div className="landing-hero-note">
            <CircleCheck size={17} aria-hidden="true" />{t('landing.hero.note')}
          </div>
        </div>
        <ProductPreview />
      </div>
    </section>
  );
}

function HowItWorks() {
  const { t, formatNumber } = useI18n();
  const steps = [
    { title: t('landing.how.register.title'), description: t('landing.how.register.description') },
    { title: t('landing.how.conversations.title'), description: t('landing.how.conversations.description') },
    { title: t('landing.how.orders.title'), description: t('landing.how.orders.description') },
  ];
  return (
    <section id="how-it-works" className="landing-section landing-tinted" aria-labelledby="how-title">
      <div className="landing-container">
        <div className="landing-section-heading">
          <span className="landing-eyebrow">{t('landing.how.eyebrow')}</span>
          <h2 id="how-title">{t('landing.how.title')}</h2>
        </div>
        <StaggerContainer as="ol" className="landing-cards landing-steps">
          {steps.map((step, index) => (
            <StaggerItem as="li" key={step.title}>
              <span className="landing-step-number" aria-hidden="true">{formatNumber(index + 1, { minimumIntegerDigits: 2 })}</span>
              <h3>{step.title}</h3>
              <p>{step.description}</p>
            </StaggerItem>
          ))}
        </StaggerContainer>
      </div>
    </section>
  );
}

function Features() {
  const { t } = useI18n();
  const benefits = [
    { icon: MessagesSquare, title: t('landing.features.conversations.title'), text: t('landing.features.conversations.description') },
    { icon: UserRoundCheck, title: t('landing.features.customers.title'), text: t('landing.features.customers.description') },
    { icon: PackageCheck, title: t('landing.features.orders.title'), text: t('landing.features.orders.description') },
  ];
  return (
    <section id="features" className="landing-section" aria-labelledby="features-title">
      <div className="landing-container">
        <div className="landing-split landing-features">
          <div>
            <span className="landing-eyebrow">{t('landing.labels.features')}</span>
            <h2 id="features-title">{t('landing.features.title')}</h2>
            <ul className="mt-8 grid gap-6">
              {benefits.map(({ icon: Icon, title, text }) => (
                <li key={title} className="flex items-start gap-4">
                  <span className="landing-icon"><Icon size={20} aria-hidden="true" /></span>
                  <div><h3>{title}</h3><p>{text}</p></div>
                </li>
              ))}
            </ul>
          </div>
          <InteractiveAiDemo />
        </div>
        <div className="landing-dashboard">
          <div className="landing-section-heading">
            <span className="landing-eyebrow">{t('landing.labels.overview')}</span>
            <h2>{t('landing.overview.title')}</h2>
            <p>{t('landing.overview.description')}</p>
          </div>
          <DashboardInteractivePreview />
        </div>
      </div>
    </section>
  );
}

function Questions() {
  const { t } = useI18n();
  const questions = [
    { question: t('landing.faq.channels.question'), answer: t('landing.faq.channels.answer') },
    { question: t('landing.faq.ai.question'), answer: t('landing.faq.ai.answer') },
    { question: t('landing.faq.who.question'), answer: t('landing.faq.who.answer') },
    { question: t('landing.faq.orders.question'), answer: t('landing.faq.orders.answer') },
    { question: t('landing.faq.start.question'), answer: t('landing.faq.start.answer') },
  ];
  return (
    <section className="landing-section landing-tinted" id="faq" aria-labelledby="faq-title">
      <div className="landing-container landing-split">
        <div>
          <span className="landing-eyebrow">{t('landing.faq.eyebrow')}</span>
          <h2 id="faq-title">{t('landing.faq.title')}</h2>
          <p className="mt-4">{t('landing.faq.description')}</p>
        </div>
        <FaqAccordion items={questions} />
      </div>
    </section>
  );
}

export default function HomeContent() {
  const { t } = useI18n();
  return (
    <div className="landing">
      <a className="landing-skip" href="#main">{t('landing.home.skip')}</a>
      <LandingNavigation brand={<Brand />} />
      <main id="main" tabIndex={-1}>
        <Hero />
        <HowItWorks />
        <Features />
        <SmartRoiCalculator />
        <PricingSection />
        <Questions />
        <section className="landing-final landing-section" id="start" aria-labelledby="final-title">
          <ScrollReveal className="landing-container">
            <h2 id="final-title">{t('landing.final.title')}</h2>
            <p>{t('landing.final.description')}</p>
            <RegisterLink />
          </ScrollReveal>
        </section>
      </main>
      <footer className="landing-footer">
        <div className="landing-container flex flex-wrap items-center justify-between gap-6">
          <div><Brand /><p className="mt-2">{t('landing.footer.morocco')}</p></div>
          <nav className="flex flex-wrap gap-x-6 gap-y-3" aria-label={t('landing.footer.aria')}>
            <a href="#product">{t('landing.labels.product')}</a>
            <a href="#how-it-works">{t('landing.how.eyebrow')}</a>
            <a href="#features">{t('landing.labels.features')}</a>
            <a href="#pricing">{t('landing.labels.pricing')}</a>
            <a href="#faq">{t('landing.labels.questions')}</a>
            <Link href="/auth/login">{t('landing.actions.login')}</Link>
          </nav>
        </div>
      </footer>
    </div>
  );
}
