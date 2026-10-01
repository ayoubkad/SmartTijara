'use client';

import { useState } from 'react';
import { Bot, CheckCircle2, MapPin, MessageCircle, PackageCheck, Phone, Sparkles, Truck, User, Zap } from 'lucide-react';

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

const scenarios: Scenario[] = [
  {
    id: 'product_discovery',
    tabLabel: '1. استفسار وبحث في الكاتالوج',
    customerMessage: 'سلام عليكم، واش هاد القفطان الأخضر متوفر عندكم فطاي L؟',
    customerTime: '16:04',
    aiResponse: 'وعليكم السلام ورحمة الله! إيه نعم، القفطان الملكي باللون الأخضر الزمردي متوفر دابا فطاي L (3 حبات فالمخزون). الثمن 480 درهم والتوصيل فابور لكازا وكل المدن. واش نوجد ليك الطلبية دابا؟ ✨',
    aiTime: '16:04 · رد فوري (1.2s)',
    chips: [
      { label: 'القصد', value: 'استفسار عن المقاس والتوفر' },
      { label: 'المقاس', value: 'L (متوفر)' },
      { label: 'اللون', value: 'أخضر زمردي' },
      { label: 'المخزون', value: '3 حبات متبقية' },
    ],
  },
  {
    id: 'shipping_cod',
    tabLabel: '2. سؤال عن التوصيل والدفع',
    customerMessage: 'شحال كياخد التوصيل لمراكش؟ وواش كاين الخلاص حتى نوصل بالسلعة؟',
    customerTime: '17:15',
    aiResponse: 'مرحباً بك! بالنسبة لمراكش، التوصيل كيوصلك حتى لباب الدار فـ 24 حتى 48 ساعة كأقصى تقدير 🚚 وبالتأكيد، الدفع كيكون عند الاستلام (COD) بعدما تقلب وتتأكد من المنتوج ديالك. إلا بغيتي نرسلوه ليك، عطيني غير الاسم والعنوان.',
    aiTime: '17:15 · رد فوري (0.9s)',
    chips: [
      { label: 'المدينة', value: 'مراكش (24-48 ساعة)' },
      { label: 'طريقة الدفع', value: 'الدفع عند الاستلام (COD)' },
      { label: 'حالة الزبون', value: 'جاهز لتأكيد الشراء' },
    ],
  },
  {
    id: 'order_extraction',
    tabLabel: '3. استخراج وتأكيد الطلب التلقائي',
    customerMessage: 'صافي عافاك دير ليا حبة وحدة طاي L، الاسم أمين العلمي، الرباط أكدال، 0661223344.',
    customerTime: '19:40',
    aiResponse: 'تبارك الله عليك أ سي أمين! تم تسجيل الطلب ديالك بنجاح ✅ رقم الطلب هو #ST-1094. موزع التوصيل غادي يتصل بيك غداً إن شاء الله لتسليم الطلبية ديالك. شكراً على ثقتك فـ متجرنا!',
    aiTime: '19:40 · تم استخراج الطلب تلقائياً',
    chips: [
      { label: 'الاسم', value: 'أمين العلمي' },
      { label: 'المدينة', value: 'الرباط (أكدال)' },
      { label: 'الهاتف', value: '0661223344' },
      { label: 'الإجراء', value: 'تسجيل طلب مؤكد' },
    ],
    orderPreview: {
      id: '#ST-1094',
      item: 'قفطان ملكي أصيل (طاي L)',
      total: '480 د.م',
      city: 'الرباط (أكدال)',
      payment: 'الدفع عند الاستلام',
    },
  },
];

export function InteractiveAiDemo() {
  const [activeTab, setActiveTab] = useState(scenarios[0].id);
  const currentScenario = scenarios.find((s) => s.id === activeTab) || scenarios[0];

  return (
    <div className="landing-ai-interactive-card" dir="rtl" aria-label="عرض تفاعلي لقدرات الذكاء الاصطناعي">
      {/* Interactive Scenario Tabs */}
      <div className="landing-ai-scenario-tabs" role="tablist" aria-label="سيناريوهات الذكاء الاصطناعي">
        {scenarios.map((sc) => (
          <button
            key={sc.id}
            type="button"
            role="tab"
            aria-selected={activeTab === sc.id}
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
          <span>تحليل المحادثة بالدارجة المغربية</span>
        </span>
        <span className="landing-ai-badge-live">
          <Sparkles size={13} aria-hidden="true" />
          <span>تفاعل مباشر</span>
        </span>
      </div>

      {/* Customer Message Bubble */}
      <div className="landing-ai-message-box">
        <div className="landing-ai-msg-header">
          <span className="landing-ai-author">
            <User size={13} />
            <span>رسالة الزبون عبر WhatsApp</span>
          </span>
          <span className="landing-ai-timestamp">{currentScenario.customerTime}</span>
        </div>
        <p className="landing-ai-msg-text">{currentScenario.customerMessage}</p>
      </div>

      {/* AI Extraction Chips Bar */}
      <div className="landing-ai-extraction-bar">
        <span className="landing-ai-extract-title">البيانات المستخرجة فورياً:</span>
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
            <span>رد مساعد SmartTijara</span>
          </span>
          <span className="landing-ai-bot-time">{currentScenario.aiTime}</span>
        </div>
        <p className="landing-ai-response-text">{currentScenario.aiResponse}</p>

        {/* Optional Order Confirmation Preview */}
        {currentScenario.orderPreview && (
          <div className="landing-ai-order-ticket">
            <div className="landing-ai-ticket-head">
              <PackageCheck size={16} color="#6EE7B7" />
              <strong>تم إنشاء مسودة الطلب تلقائياً فلوحة التحكم</strong>
              <span className="landing-ai-ticket-id">{currentScenario.orderPreview.id}</span>
            </div>
            <div className="landing-ai-ticket-grid">
              <div>
                <span>المنتوج:</span>
                <strong>{currentScenario.orderPreview.item}</strong>
              </div>
              <div>
                <span>المبلغ:</span>
                <strong className="landing-ai-price">{currentScenario.orderPreview.total}</strong>
              </div>
              <div>
                <span>الوجهة:</span>
                <span>{currentScenario.orderPreview.city}</span>
              </div>
              <div>
                <span>الأداء:</span>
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
          الذكاء الاصطناعي كيفهم الدارجة، كيتعامل مع الزبون بلباقة، والتاجر كيبقى عندو التحكم الكامل للتدخل وقت ما بغى.
        </span>
      </div>
    </div>
  );
}

export default InteractiveAiDemo;
