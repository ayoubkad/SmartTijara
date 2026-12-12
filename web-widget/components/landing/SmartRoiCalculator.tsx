'use client';

import { useI18n } from '@/lib/i18n';

import { useId, useState } from 'react';
import { Clock, Sparkles, TrendingUp, Zap } from 'lucide-react';

export function SmartRoiCalculator() {
  const { t, formatNumber } = useI18n();
  const [messagesPerDay, setMessagesPerDay] = useState(60);
  const sliderId = useId();

  const monthlyHoursSaved = Math.round((messagesPerDay * 3.2 * 26 * 0.72) / 60);
  // Illustrative ceiling only: about 3% of daily messages, not a sales forecast.
  const recoveredSalesEst = Math.round(messagesPerDay * 0.03 * 26);

  return (
    <section className="landing-roi landing-section" aria-labelledby="roi-title">
      <div className="landing-container">
        <div className="landing-section-heading landing-section-heading--split">
          <div>
            <span className="landing-eyebrow">
              <Sparkles size={13} className="landing-eyebrow-icon" />
              {t('landing.roi.eyebrow')}</span>
            <h2 id="roi-title">
              {t('landing.roi.title')}</h2>
          </div>
          <p>
            {t('landing.roi.description')}</p>
        </div>

        <div className="landing-roi-card">
          {/* Slider Control */}
          <div className="landing-roi-slider-wrap">
            <div className="landing-roi-slider-header">
              <label htmlFor={sliderId} className="landing-roi-label">
                {t('landing.roi.questionPrefix')}</label>
              <div className="landing-roi-value-badge">
                <strong>{formatNumber(messagesPerDay)}</strong>
                <span>{t('landing.roi.messagesPerDay')}</span>
              </div>
            </div>

            <div className="landing-roi-slider-track-wrap">
              <input
                id={sliderId}
                type="range"
                min="15"
                max="250"
                step="5"
                value={messagesPerDay}
                onChange={(e) => setMessagesPerDay(Number(e.target.value))}
                className="landing-roi-slider"
              />
              <div className="landing-roi-slider-markers" aria-hidden="true">
                <span>{t('landing.roi.marker15')}</span>
                <span>{t('landing.roi.marker250')}</span>
              </div>
            </div>
          </div>

          {/* Metric KPI Results Grid */}
          <div className="landing-roi-kpis" aria-live="polite">
            {/* KPI 1: Hours Saved */}
            <div className="landing-roi-kpi-item">
              <div className="landing-roi-kpi-icon-wrap landing-roi-kpi-icon--emerald">
                <Clock size={20} />
              </div>
              <div className="landing-roi-kpi-body">
                <span className="landing-roi-kpi-number">{t('landing.roi.hoursCount', { count: monthlyHoursSaved })}</span>
                <strong>{t('landing.roi.savedMonthly')}</strong>
                <p>{t('landing.roi.workdaysCount', { count: Math.round(monthlyHoursSaved / 8) })}</p>
              </div>
            </div>

            {/* KPI 2: Instant Response */}
            <div className="landing-roi-kpi-item">
              <div className="landing-roi-kpi-icon-wrap landing-roi-kpi-icon--cyan">
                <Zap size={20} />
              </div>
              <div className="landing-roi-kpi-body">
                <span className="landing-roi-kpi-number">{t('landing.roi.responseTime')}</span>
                <strong>{t('landing.roi.aroundClock')}</strong>
                <p>{t('landing.roi.responseHint')}</p>
              </div>
            </div>

            {/* KPI 3: Recovered Sales */}
            <div className="landing-roi-kpi-item">
              <div className="landing-roi-kpi-icon-wrap landing-roi-kpi-icon--gold">
                <TrendingUp size={20} />
              </div>
              <div className="landing-roi-kpi-body">
                <span className="landing-roi-kpi-number">{t('landing.roi.extraOrdersCount', { count: recoveredSalesEst })}</span>
                <strong>{t('landing.roi.recovered')}</strong>
                <p>{t('landing.roi.recoveredHint')}</p>
              </div>
            </div>
          </div>
          <p className="mt-5 text-sm leading-relaxed">{t('landing.roi.assumptions')}</p>
        </div>
      </div>
    </section>
  );
}

export default SmartRoiCalculator;
