'use client';

import { useI18n } from '@/lib/i18n';

import { useState } from 'react';
import { Bot, CheckCircle2, PackageCheck, Sparkles, User, Zap } from 'lucide-react';

interface Scenario {
  id: string;
  tabLabel: string;
  customerMessage: string;
  customerTime: string;
  aiResponse: string;
  aiTime: string;
  chips: { label: string; value: string; icon?: string }[];
  orderPreview?: {
    id: string;
    item: string;
    total: string;
    city: string;
    payment: string;
  };
}

export function InteractiveAiDemo() {
  const { t } = useI18n();
  const scenarios: Scenario[] = [
    {
      id: 'product_discovery',
      tabLabel: t('landing.scenario.discovery.tab'),
      customerMessage: t('landing.scenario.discovery.customer'),
      customerTime: t('landing.demo.time1604'),
      aiResponse: t('landing.scenario.discovery.reply'),
      aiTime: t('landing.scenario.discovery.time'),
      chips: [
        { label: t('landing.labels.intent'), value: t('landing.scenario.discovery.intent') },
        { label: t('landing.labels.size'), value: t('landing.scenario.discovery.size') },
        { label: t('landing.labels.color'), value: t('landing.demo.emerald') },
        { label: t('landing.labels.stock'), value: t('landing.demo.stock3') },
      ],
    },
    {
      id: 'shipping_cod',
      tabLabel: t('landing.scenario.delivery.tab'),
      customerMessage: t('landing.scenario.delivery.customer'),
      customerTime: t('landing.demo.time1715'),
      aiResponse: t('landing.scenario.delivery.reply'),
      aiTime: t('landing.scenario.delivery.time'),
      chips: [
        { label: t('landing.labels.city'), value: t('landing.scenario.delivery.city') },
        { label: t('landing.labels.paymentMethod'), value: t('landing.demo.codTechnical') },
        { label: t('landing.labels.customerStatus'), value: t('landing.demo.readyToBuy') },
      ],
    },
    {
      id: 'order_extraction',
      tabLabel: t('landing.scenario.order.tab'),
      customerMessage: t('landing.scenario.order.customer'),
      customerTime: t('landing.demo.time1940'),
      aiResponse: t('landing.scenario.order.reply'),
      aiTime: t('landing.scenario.order.time'),
      chips: [
        { label: t('landing.labels.name'), value: t('landing.demo.amine') },
        { label: t('landing.labels.city'), value: t('landing.demo.agdal') },
        { label: t('landing.labels.phone'), value: t('landing.demo.phone') },
        { label: t('landing.labels.action'), value: t('landing.labels.registerOrder') },
      ],
      orderPreview: {
        id: t('landing.scenario.order.id'),
        item: t('landing.demo.caftanL'),
        total: t('landing.demo.price480'),
        city: t('landing.demo.agdal'),
        payment: t('landing.labels.cod'),
      },
    },
  ];

  const [activeTab, setActiveTab] = useState(scenarios[0].id);
  const currentScenario = scenarios.find((scenario) => scenario.id === activeTab) || scenarios[0];

  return (
    <div className="landing-ai-interactive-card" role="group" aria-label={t('landing.ai.aria')}>
      {/* Interactive Scenario Tabs */}
      <div className="landing-ai-scenario-tabs" role="group" aria-label={t('landing.scenario.aria')}>
        {scenarios.map((sc) => (
          <button
            key={sc.id}
            type="button"
            aria-pressed={activeTab === sc.id}
            className={`landing-ai-tab-btn ${activeTab === sc.id ? 'is-active' : ''}`}
            onClick={() => setActiveTab(sc.id)}
          >
            <span>{sc.tabLabel}</span>
          </button>
        ))}
      </div>

      {/* Demo Header */}
      <div className="landing-ai-demo-bar">
        <span className="landing-ai-badge">
          <Zap size={14} aria-hidden="true" />
          <span>{t('landing.scenario.analysis')}</span>
        </span>
        <span className="landing-ai-badge-live">
          <Sparkles size={13} aria-hidden="true" />
          <span>{t('landing.scenario.interactive')}</span>
        </span>
      </div>

      {/* Customer Message Bubble */}
      <div className="landing-ai-message-box">
        <div className="landing-ai-msg-header">
          <span className="landing-ai-author">
            <User size={13} />
            <span>{t('landing.scenario.customerMessage')}</span>
          </span>
          <span className="landing-ai-timestamp">{currentScenario.customerTime}</span>
        </div>
        <p className="landing-ai-msg-text">{currentScenario.customerMessage}</p>
      </div>

      {/* AI Extraction Chips Bar */}
      <div className="landing-ai-extraction-bar">
        <span className="landing-ai-extract-title">{t('landing.scenario.extracted')}</span>
        <div className="landing-ai-chips-flow">
          {currentScenario.chips.map((chip, idx) => (
            <span key={idx} className="landing-ai-chip-pill">
              <small>{chip.label}:</small>
              <strong>{chip.value}</strong>
            </span>
          ))}
        </div>
      </div>

      {/* AI Response Message Bubble */}
      <div className="landing-ai-response-box">
        <div className="landing-ai-response-header">
          <span className="landing-ai-bot-badge">
            <Bot size={14} />
            <span>{t('landing.scenario.assistantReply')}</span>
          </span>
          <span className="landing-ai-bot-time">{currentScenario.aiTime}</span>
        </div>
        <p className="landing-ai-response-text">{currentScenario.aiResponse}</p>

        {/* Optional Order Confirmation Preview */}
        {currentScenario.orderPreview && (
          <div className="landing-ai-order-ticket">
            <div className="landing-ai-ticket-head">
              <PackageCheck size={16} aria-hidden="true" />
              <strong>{t('landing.scenario.draftCreated')}</strong>
              <span className="landing-ai-ticket-id">{currentScenario.orderPreview.id}</span>
            </div>
            <div className="landing-ai-ticket-grid">
              <div>
                <span>{t('landing.labels.productColon')}</span>
                <strong>{currentScenario.orderPreview.item}</strong>
              </div>
              <div>
                <span>{t('landing.labels.amountColon')}</span>
                <strong className="landing-ai-price">{currentScenario.orderPreview.total}</strong>
              </div>
              <div>
                <span>{t('landing.labels.destination')}</span>
                <span>{currentScenario.orderPreview.city}</span>
              </div>
              <div>
                <span>{t('landing.labels.payment')}</span>
                <span className="landing-ai-cod-pill">
                  <CheckCircle2 size={12} /> {currentScenario.orderPreview.payment}
                </span>
              </div>
            </div>
          </div>
        )}
      </div>

      {/* Footer Insight */}
      <div className="landing-ai-demo-footer">
        <span className="landing-ai-footer-dot" />
        <span>
          {t('landing.scenario.note')}</span>
      </div>
    </div>
  );
}

export default InteractiveAiDemo;
