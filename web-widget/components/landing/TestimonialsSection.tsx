'use client';

import { Globe2, MessageCircle, Quote, ShieldCheck } from 'lucide-react';
import { useI18n } from '@/lib/i18n';
import { ScrollReveal, StaggerContainer, StaggerItem } from './ScrollReveal';

export function TestimonialsSection() {
  const { t } = useI18n();

  const testimonials = [
    {
      id: 'card1',
      initials: t('landing.testimonials.card1.initials'),
      name: t('landing.testimonials.card1.name'),
      meta: t('landing.testimonials.card1.meta'),
      quote: t('landing.testimonials.card1.quote'),
    },
    {
      id: 'card2',
      initials: t('landing.testimonials.card2.initials'),
      name: t('landing.testimonials.card2.name'),
      meta: t('landing.testimonials.card2.meta'),
      quote: t('landing.testimonials.card2.quote'),
    },
    {
      id: 'card3',
      initials: t('landing.testimonials.card3.initials'),
      name: t('landing.testimonials.card3.name'),
      meta: t('landing.testimonials.card3.meta'),
      quote: t('landing.testimonials.card3.quote'),
    },
  ];

  const trustPillars = [
    { icon: MessageCircle, label: t('landing.trust.whatsapp') },
    { icon: ShieldCheck, label: t('landing.trust.security') },
    { icon: Globe2, label: t('landing.trust.languages') },
  ];

  return (
    <section className="landing-testimonials landing-section" aria-labelledby="testimonials-title">
      <div className="landing-container">
        <ScrollReveal variant="fade-up">
          <div className="landing-section-heading landing-section-heading--split">
            <div>
              <span className="landing-eyebrow">{t('landing.testimonials.eyebrow')}</span>
              <h2 id="testimonials-title">{t('landing.testimonials.title')}</h2>
            </div>
            <div>
              <p>{t('landing.testimonials.subtitle')}</p>
              <span className="landing-testimonials-placeholder-tag">
                {t('landing.testimonials.placeholderBadge')}
              </span>
            </div>
          </div>
        </ScrollReveal>

        <StaggerContainer className="landing-testimonials-grid" stagger={0.08}>
          {testimonials.map((item) => (
            <StaggerItem as="article" key={item.id} className="landing-testimonial-card">
              <div className="landing-testimonial-top">
                <Quote size={20} className="landing-testimonial-quote-icon" aria-hidden="true" />
                <span className="landing-demo-tag">{t('landing.labels.example')}</span>
              </div>
              <p className="landing-testimonial-quote">{item.quote}</p>
              <div className="landing-testimonial-author">
                <span className="landing-testimonial-avatar" aria-hidden="true">
                  {item.initials}
                </span>
                <div className="landing-testimonial-meta">
                  <strong>{item.name}</strong>
                  <span>{item.meta}</span>
                </div>
              </div>
            </StaggerItem>
          ))}
        </StaggerContainer>

        <ScrollReveal variant="fade-up" delay={0.1}>
          <div className="landing-trust-strip">
            {trustPillars.map((pillar) => {
              const Icon = pillar.icon;
              return (
                <div key={pillar.label} className="landing-trust-pill">
                  <span className="landing-trust-icon" aria-hidden="true">
                    <Icon size={17} />
                  </span>
                  <span>{pillar.label}</span>
                </div>
              );
            })}
          </div>
        </ScrollReveal>
      </div>
    </section>
  );
}

export default TestimonialsSection;
