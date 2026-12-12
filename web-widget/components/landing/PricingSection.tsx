'use client';

import { useState } from 'react';
import Link from 'next/link';
import { ArrowLeft, Check, Sparkles } from 'lucide-react';
import { useI18n } from '@/lib/i18n';
import { ScrollReveal, StaggerContainer, StaggerItem } from './ScrollReveal';

/**
 * Editable pricing configuration for SmartTijara plans (in MAD / month).
 * While `isBetaFree` is true, cards display "قريباً" / "Bientôt" with a free beta banner.
 * Flip `isBetaFree` to `false` once final commercial pricing is published.
 */
export const PRICES = {
  isBetaFree: false,
  starter: { monthlyMad: 199, yearlyMad: 159 },
  pro: { monthlyMad: 399, yearlyMad: 319 },
  business: { monthlyMad: 799, yearlyMad: 639 },
} as const;

export function PricingSection() {
  const { t, formatNumber } = useI18n();
  const [billing, setBilling] = useState<'monthly' | 'yearly'>('monthly');

  const plans = [
    {
      id: 'starter' as const,
      name: t('landing.pricing.starter.name'),
      description: t('landing.pricing.starter.desc'),
      priceMad: billing === 'yearly' ? PRICES.starter.yearlyMad : PRICES.starter.monthlyMad,
      popular: false,
      features: [
        t('landing.pricing.starter.f1'),
        t('landing.pricing.starter.f2'),
        t('landing.pricing.starter.f3'),
        t('landing.pricing.starter.f4'),
      ],
    },
    {
      id: 'pro' as const,
      name: t('landing.pricing.pro.name'),
      description: t('landing.pricing.pro.desc'),
      priceMad: billing === 'yearly' ? PRICES.pro.yearlyMad : PRICES.pro.monthlyMad,
      popular: true,
      features: [
        t('landing.pricing.pro.f1'),
        t('landing.pricing.pro.f2'),
        t('landing.pricing.pro.f3'),
        t('landing.pricing.pro.f4'),
        t('landing.pricing.pro.f5'),
      ],
    },
    {
      id: 'business' as const,
      name: t('landing.pricing.business.name'),
      description: t('landing.pricing.business.desc'),
      priceMad: billing === 'yearly' ? PRICES.business.yearlyMad : PRICES.business.monthlyMad,
      popular: false,
      features: [
        t('landing.pricing.business.f1'),
        t('landing.pricing.business.f2'),
        t('landing.pricing.business.f3'),
        t('landing.pricing.business.f4'),
        t('landing.pricing.business.f5'),
      ],
    },
  ];

  return (
    <section className="landing-pricing landing-section" id="pricing" aria-labelledby="pricing-title">
      <div className="landing-container">
        <ScrollReveal variant="fade-up">
          <div className="landing-pricing-header">
            <span className="landing-eyebrow">
              <Sparkles size={13} aria-hidden="true" />
              {t('landing.pricing.eyebrow')}
            </span>
            <h2 id="pricing-title">{t(PRICES.isBetaFree ? 'landing.pricing.titleBeta' : 'landing.pricing.title')}</h2>
            <p>{t(PRICES.isBetaFree ? 'landing.pricing.subtitleBeta' : 'landing.pricing.subtitle')}</p>

            <div className="landing-pricing-controls">
              {PRICES.isBetaFree && (
                <div className="landing-pricing-beta-pill" role="status">
                  <span className="landing-pricing-beta-dot" aria-hidden="true" />
                  <span>{t('landing.pricing.betaBanner')}</span>
                </div>
              )}

              {!PRICES.isBetaFree && (
              <div
                className="landing-pricing-toggle"
                role="group"
                aria-label={t('landing.pricing.billingAria')}
              >
                <button
                  type="button"
                  aria-pressed={billing === 'monthly'}
                  className={billing === 'monthly' ? 'is-active' : ''}
                  onClick={() => setBilling('monthly')}
                >
                  {t('landing.pricing.monthly')}
                </button>
                <button
                  type="button"
                  aria-pressed={billing === 'yearly'}
                  className={billing === 'yearly' ? 'is-active' : ''}
                  onClick={() => setBilling('yearly')}
                >
                  {t('landing.pricing.yearly')}
                </button>
              </div>
              )}
            </div>
          </div>
        </ScrollReveal>

        <StaggerContainer className="landing-pricing-grid" stagger={0.08}>
          {plans.map((plan) => (
            <StaggerItem
              as="article"
              key={plan.id}
              className={`landing-pricing-card${plan.popular ? ' landing-pricing-card--popular' : ''}`}
            >
              {plan.popular && (
                <span className="landing-pricing-popular-badge">
                  {t('landing.pricing.popularBadge')}
                </span>
              )}

              <div className="landing-pricing-card-head">
                <h3>
                  <bdi dir="ltr">{plan.name}</bdi>
                </h3>
                <p>{plan.description}</p>
              </div>

              <div className="landing-pricing-price-block">
                {PRICES.isBetaFree ? (
                  <>
                    <strong className="landing-pricing-price-soon">
                      {t('landing.pricing.comingSoon')}
                    </strong>
                    <span className="landing-pricing-price-sub">
                      {t('landing.pricing.betaBanner')}
                    </span>
                  </>
                ) : (
                  <>
                    <strong className="landing-pricing-price-value">
                      <bdi dir="ltr">{formatNumber(plan.priceMad)}</bdi>
                    </strong>
                    <span className="landing-pricing-price-unit">
                      {billing === 'yearly'
                        ? t('landing.pricing.perMonthYearly')
                        : t('landing.pricing.perMonthMonthly')}
                    </span>
                  </>
                )}
              </div>

              <ul className="landing-pricing-features">
                {plan.features.map((feature) => (
                  <li key={feature}>
                    <span className="landing-pricing-check" aria-hidden="true">
                      <Check size={15} strokeWidth={2.4} />
                    </span>
                    <span>{feature}</span>
                  </li>
                ))}
              </ul>

              <Link
                href="/auth/register"
                className={`landing-button ${
                  plan.popular ? 'landing-button--primary' : 'landing-button--secondary'
                } landing-pricing-cta`}
              >
                <span>{t(PRICES.isBetaFree ? 'landing.pricing.ctaFree' : 'landing.actions.start')}</span>
                <ArrowLeft className="ltr:rotate-180" size={17} aria-hidden="true" />
              </Link>
            </StaggerItem>
          ))}
        </StaggerContainer>
      </div>
    </section>
  );
}

export default PricingSection;
