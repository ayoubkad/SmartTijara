'use client';

import { useId, useState } from 'react';
import { ArrowLeft, Clock, DollarSign, Sparkles, TrendingUp, Zap } from 'lucide-react';
import Link from 'next/link';

export function SmartRoiCalculator() {
  const [messagesPerDay, setMessagesPerDay] = useState(60);
  const sliderId = useId();

  // Calculations
  // Average merchant spends ~3 minutes per customer inquiry thread
  // With 75% automation, hours saved per month (26 workdays):
  const monthlyHoursSaved = Math.round((messagesPerDay * 3.2 * 26 * 0.72) / 60);
  // Estimated extra converted orders per month from 24/7 instant replies (assuming ~18% conversion on after-hours chats)
  const recoveredSalesEst = Math.round(messagesPerDay * 0.28 * 26);
  // Estimated extra revenue (assuming conservative average basket of 300 DH)
  const extraRevenueEst = (recoveredSalesEst * 280).toLocaleString('fr-FR');

  return (
    <section className="landing-roi landing-section" aria-labelledby="roi-title">
      <div className="landing-container">
        <div className="landing-section-heading landing-section-heading--split">
          <div>
            <span className="landing-eyebrow">
              <Sparkles size={13} className="landing-eyebrow-icon" />
              حاسبة توفير الوقت والأرباح
            </span>
            <h2 id="roi-title">
              شوف شحال كتربح<br />
              من وقت وفلوس مع SmartTijara.
            </h2>
          </div>
          <p>
            كل رسالة كتجاوب عليها فوقتها هي مبيعة ما كتضيعش. حسَب التأثير المباشر على نشاطك التجاري اليومي.
          </p>
        </div>

        <div className="landing-roi-card" dir="rtl">
          {/* Slider Control */}
          <div className="landing-roi-slider-wrap">
            <div className="landing-roi-slider-header">
              <label htmlFor={sliderId} className="landing-roi-label">
                شحال كيوصلك تقريباً من رسالة فاليوم على <bdi dir="ltr">WhatsApp</bdi>؟
              </label>
              <div className="landing-roi-value-badge">
                <strong>{messagesPerDay}</strong>
                <span>رسالة / يوم</span>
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
                aria-label="عدد الرسائل اليومية"
              />
              <div className="landing-roi-slider-markers" aria-hidden="true">
                <span>15 ميساج</span>
                <span>60 ميساج</span>
                <span>120 ميساج</span>
                <span>250+ ميساج</span>
              </div>
            </div>
          </div>

          {/* Metric KPI Results Grid */}
          <div className="landing-roi-kpis">
            {/* KPI 1: Hours Saved */}
            <div className="landing-roi-kpi-item">
              <div className="landing-roi-kpi-icon-wrap landing-roi-kpi-icon--emerald">
                <Clock size={20} />
              </div>
              <div className="landing-roi-kpi-body">
                <span className="landing-roi-kpi-number">{monthlyHoursSaved} ساعة</span>
                <strong>وقت مقتصد شهرياً</strong>
                <p>ما يعادل {Math.round(monthlyHoursSaved / 8)} أيام عمل كاملة تقدر تستثمرها فالمخزون والتسويق.</p>
              </div>
            </div>

            {/* KPI 2: Instant Response */}
            <div className="landing-roi-kpi-item">
              <div className="landing-roi-kpi-icon-wrap landing-roi-kpi-icon--cyan">
                <Zap size={20} />
              </div>
              <div className="landing-roi-kpi-body">
                <span className="landing-roi-kpi-number">أقل من 3 ثواني</span>
                <strong>سرعة الرد 24/7</strong>
                <p>الزبون ما كيمشيش عند المنافس، كيبقى فالحوار والطلب كيتسجل فنفس اللحظة.</p>
              </div>
            </div>

            {/* KPI 3: Recovered Sales */}
            <div className="landing-roi-kpi-item">
              <div className="landing-roi-kpi-icon-wrap landing-roi-kpi-icon--gold">
                <TrendingUp size={20} />
              </div>
              <div className="landing-roi-kpi-body">
                <span className="landing-roi-kpi-number">+{recoveredSalesEst} طلب إضافي</span>
                <strong>مبيعات مسترجعة شهرياً</strong>
                <p>طلبات كانت كتضيع بالليل، فالعطل، وأوقات الانشغال كترجع تلقائياً لمبيعات مؤكدة.</p>
              </div>
            </div>
          </div>

          {/* CTA Banner inside ROI */}
          <div className="landing-roi-footer">
            <div className="landing-roi-footer-text">
              <strong>واجد تحوّل محادثاتك لماكينة مبيعات منظمة؟</strong>
              <span>الربط ساهل، والنتائج كتبان من أول أسبوع ديال الاستعمال.</span>
            </div>
            <Link className="landing-button landing-button--primary" href="/auth/register">
              بدا دابا مجاناً <ArrowLeft size={17} aria-hidden="true" />
            </Link>
          </div>
        </div>
      </div>
    </section>
  );
}

export default SmartRoiCalculator;
