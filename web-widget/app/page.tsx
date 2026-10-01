import type { Metadata, Viewport } from 'next';
import type { ReactNode } from 'react';
import Link from 'next/link';
import { ArrowLeft, ArrowUpLeft, Check, Clock, MessageCircle, MessageSquareWarning, Package, PackageX, Store, TrendingDown, UserRound, Zap } from 'lucide-react';
import LandingNavigation from '@/components/landing/LandingNavigation';
import ProductPreview from '@/components/landing/ProductPreview';
import HeroAtmosphere from '@/components/landing/HeroAtmosphere';
import InteractiveAiDemo from '@/components/landing/InteractiveAiDemo';
import SmartRoiCalculator from '@/components/landing/SmartRoiCalculator';
import DashboardInteractivePreview from '@/components/landing/DashboardInteractivePreview';
import FaqAccordion from '@/components/landing/FaqAccordion';
import { HeroEntrance, ScrollReveal, StaggerContainer, StaggerItem } from '@/components/landing/ScrollReveal';
import './landing.css';

export const metadata: Metadata = {
  title: 'SmartTijara — حوّل محادثاتك لمبيعات',
  description: 'SmartTijara كتعاون التجار ينظمو محادثات الزبائن عبر WhatsApp، يتابعو الطلبات، ويشوفو الفرص اللي خاصها انتباه فبلاصة وحدة.',
  openGraph: {
    title: 'SmartTijara — حوّل محادثاتك لمبيعات',
    description: 'من أول رسالة حتى متابعة الطلب: مساحة واضحة للمحادثات، الزبائن والبيع.',
    type: 'website',
    locale: 'ar_MA',
    siteName: 'SmartTijara',
  },
  twitter: { card: 'summary' },
};

export const viewport: Viewport = {
  width: 'device-width',
  initialScale: 1,
  themeColor: '#030906',
};

const problems = [
  { number: '01', title: 'رسائل كثيرة ومشتتة', text: 'كل نهار كيتجمعو الأسئلة والطلبات، وكيولي صعيب تعرف منين تبدا أو شكون تجاوب الأول.', icon: MessageSquareWarning },
  { number: '02', title: 'السياق كيتنسى بسرعة', text: 'باش تجاوب مزيان، خاصك كل مرة ترجع تقرا المحادثة والرسائل القديمة من اللول.', icon: Clock },
  { number: '03', title: 'طلبات ومبيعات كتضيع', text: 'ملي تفاصيل الطلب كتبقى غير فالميساجات، المتابعة والتوصيل كتولي فوضوية ومربكة.', icon: PackageX },
  { number: '04', title: 'فرص بيع كتفلت بالليل', text: 'الزبون اللي واجد يشري فالعشية أو الويكاند كيمشي عند المنافس إلا تعطلتي فالرد.', icon: TrendingDown },
];

const flow = ['المحادثات', 'فهم السياق', 'الزبون', 'الطلب', 'المتابعة'];

const questions = [
  {
    question: 'شنو هي SmartTijara؟',
    answer: 'SmartTijara مساحة للتاجر باش يتابع محادثات الزبائن، يشوف السياق والطلبات المرتبطة بهم، وينظم الخدمة ديالو من مكان واحد.',
  },
  {
    question: 'لمن موجهة؟',
    answer: 'للتجار اللي كيتعاملو مع الزبائن عبر الرسائل، وخصوصاً اللي كيوصلوهم أسئلة وطلبات عبر WhatsApp.',
  },
  {
    question: 'واش الذكاء الاصطناعي كيرد بوحدو؟',
    answer: 'كاين مساعد ذكي للتعامل مع المحادثات، والتاجر يقدر يدخل للمحادثة ويتولى الرد بنفسه ملي يحتاج. التحكم كيبقى عندك.',
  },
  {
    question: 'واش نقدر نتابع الطلبات؟',
    answer: 'نعم. تقدر تشوف الطلبات المرتبطة بالزبون وتتابع الحالة ديالها، من التأكيد حتى الإرسال والتسليم.',
  },
  {
    question: 'شنو القنوات اللي مدعومة دابا؟',
    answer: 'الربط مع WhatsApp موجود فمسار التسجيل. Instagram ما زال قيد التحضير وغادي نعلنو عليه ملي يولي متاح.',
  },
  {
    question: 'كيفاش نقدر نبدا؟',
    answer: 'دير حسابك، ومن بعد تبع خطوات ربط WhatsApp. تقدر تدخل للمساحة ديالك وتبدا تنظم المحادثات والطلبات.',
  },
];

function SectionLabel({ children }: { children: ReactNode }) {
  return <span className="landing-eyebrow">{children}</span>;
}

function Brand({ light = false, staticDisplay = false }: { light?: boolean; staticDisplay?: boolean }) {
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
    <Link href="/" className={className} aria-label="SmartTijara — الصفحة الرئيسية">
      {content}
    </Link>
  );
}

export default function Home() {
  return (
    <div className="landing" lang="ar" dir="rtl">
      <a className="landing-skip" href="#main">تخطى إلى المحتوى</a>
      <LandingNavigation brand={<Brand />} />

      <main id="main" tabIndex={-1}>
        {/* HERO SECTION (DARK + ATMOSPHERE & PERSPECTIVE GRID) */}
        <section className="landing-hero" aria-labelledby="hero-title">
          <div className="landing-container landing-hero-inner">
            <div className="landing-hero-copy">
              <HeroEntrance delay={0} variant="eyebrow">
                <SectionLabel>
                  <span className="landing-eyebrow-dot" /> تجارة أوضح، من أول رسالة
                </SectionLabel>
              </HeroEntrance>

              <HeroEntrance delay={0.12} variant="headline">
                <h1 id="hero-title">
                  حوّل محادثاتك<br />
                  <span>لمبيعات منظمة.</span>
                </h1>
              </HeroEntrance>

              <HeroEntrance delay={0.24} variant="description">
                <p>
                  SmartTijara كتعاونك تعرف شنو باغي الزبون، تنظم المحادثات والطلبات، وتتابع البيع بوضوح فبلاصة وحدة.
                </p>
              </HeroEntrance>

              <HeroEntrance delay={0.34} variant="cta">
                <div className="landing-hero-actions">
                  <Link className="landing-button landing-button--primary" href="/auth/register">
                    بدا مع SmartTijara <ArrowLeft size={18} aria-hidden="true" />
                  </Link>
                  <a className="landing-button landing-button--secondary" href="#how-it-works">
                    شوف كيفاش كتخدم <ArrowUpLeft size={17} aria-hidden="true" />
                  </a>
                </div>
              </HeroEntrance>

              <HeroEntrance delay={0.42} variant="note">
                <div className="landing-hero-note">
                  <span className="landing-note-line" /> مصممة للتجار اللي البيع ديالهم كيبدا برسالة
                </div>
              </HeroEntrance>
            </div>

            <HeroAtmosphere />

            {/* PRODUCT STAGE (EMERGING DIRECTLY FROM THE 3D HORIZON & FLOOR PLANE) */}
            <HeroEntrance delay={0.50} variant="product" className="landing-product-entrance">
              <div className="landing-product-stage" id="product">
                <div className="landing-stage-caption">
                  <span>نظرة على مساحة العمل</span>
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
                  <SectionLabel>المشكل</SectionLabel>
                  <h2 id="problem-title">
                    البيع ما خاصوش يضيع<br />
                    وسط الميساجات.
                  </h2>
                </div>
                <p>ملي كتكثر المحادثات، كتولي متابعة كل زبون وكل طلب خدمة بوحدها. والفرصة كتفلت بسهولة.</p>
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
              <SectionLabel>من الفوضى للوضوح</SectionLabel>
              <div className="landing-flow-intro">
                <h2 id="flow-title">
                  <bdi dir="ltr">SmartTijara</bdi> كتجمع المحادثات والطلبات فبلاصة وحدة.
                </h2>
                <p>من المحادثة حتى متابعة الطلب، كل خطوة كتبقى مفهومة وقدامك.</p>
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
                <SectionLabel>المنتج</SectionLabel>
                <h2 id="features-title">
                  أهم ما تحتاج باش تبقى<br />
                  قريب من البيع.
                </h2>
                <p>محادثات، زبائن وطلبات مرتبطين بسياق واضح. بلا ما تضيع وقتك فالتقليب بين الرسائل.</p>
              </div>
            </ScrollReveal>

            {/* Feature 01: Conversations */}
            <article className="landing-feature-row">
              <ScrollReveal variant="fade-up" className="landing-feature-copy">
                <span className="landing-feature-count"><bdi dir="ltr">01</bdi> / المحادثات</span>
                <h3>عرف شكون خاصو انتباهك دابا.</h3>
                <p>شوف المحادثات اللي محتاجة تدخل، الزبائن المهتمين، والرسائل فمساحة وحدة. وتقدر تتولى الرد بنفسك ملي تحتاج.</p>
                <ul>
                  <li><Check size={17} aria-hidden="true" /> حالات واضحة للمحادثات</li>
                  <li><Check size={17} aria-hidden="true" /> سجل الرسائل قدامك</li>
                  <li><Check size={17} aria-hidden="true" /> تدخل التاجر وقت الحاجة</li>
                </ul>
              </ScrollReveal>
              <ScrollReveal variant="scale-up" delay={0.1} className="landing-feature-art landing-feature-art--conversation" aria-label="مثال توضيحي لقائمة محادثات وحالاتها">
                <div className="landing-mini-window">
                  <div className="landing-mini-bar">
                    <span className="landing-mini-title"><MessageCircle size={17} /> المحادثات</span>
                    <span className="landing-demo-tag">مثال توضيحي</span>
                  </div>
                  <div className="landing-conversation-row landing-conversation-row--active">
                    <span className="landing-avatar">ز</span>
                    <span className="landing-conversation-text">
                      <strong>محادثة مع زبون</strong>
                      <small>سلام، واش هاد المنتوج باقي متوفر؟</small>
                    </span>
                    <span className="landing-status landing-status--warm">خاص متابعة</span>
                  </div>
                  <div className="landing-conversation-row">
                    <span className="landing-avatar landing-avatar--muted">م</span>
                    <span className="landing-conversation-text">
                      <strong>محادثة أخرى</strong>
                      <small>شكراً، توصلت بالمعلومات.</small>
                    </span>
                    <span className="landing-status">تم الحل</span>
                  </div>
                  <div className="landing-mini-bottom">
                    <span>عرض المحادثة</span>
                    <ArrowLeft size={16} aria-hidden="true" />
                  </div>
                </div>
              </ScrollReveal>
            </article>

            {/* Feature 02: Customers */}
            <article className="landing-feature-row landing-feature-row--reverse">
              <ScrollReveal variant="fade-up" className="landing-feature-copy">
                <span className="landing-feature-count"><bdi dir="ltr">02</bdi> / الزبائن</span>
                <h3>كل زبون عندو سياق واضح.</h3>
                <p>ما تحتاجش تعاود تقرا كلشي من اللول. شوف معلومات الزبون، حالة المحادثة والطلبات المرتبطة به فبلاصة وحدة.</p>
                <ul>
                  <li><Check size={17} aria-hidden="true" /> معلومات الزبون الأساسية</li>
                  <li><Check size={17} aria-hidden="true" /> حالة المحادثة</li>
                  <li><Check size={17} aria-hidden="true" /> الطلبات المرتبطة به</li>
                </ul>
              </ScrollReveal>
              <ScrollReveal variant="scale-up" delay={0.1} className="landing-feature-art landing-feature-art--customer" aria-label="مثال توضيحي لسياق الزبون">
                <div className="landing-context-card">
                  <div className="landing-context-top">
                    <span className="landing-context-icon"><UserRound size={23} aria-hidden="true" /></span>
                    <span className="landing-demo-tag">مثال توضيحي</span>
                  </div>
                  <h4>سياق الزبون</h4>
                  <div className="landing-context-line">
                    <span>حالة المحادثة</span>
                    <strong>زبون مهتم</strong>
                  </div>
                  <div className="landing-context-line">
                    <span>آخر رسالة</span>
                    <strong>واش باقي متوفر؟</strong>
                  </div>
                  <div className="landing-context-line">
                    <span>الطلبات</span>
                    <strong>مرتبطة بالمحادثة</strong>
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
              <SectionLabel>ذكاء كيساعدك</SectionLabel>
              <h2 id="ai-title">
                خليك عارف شنو واقع.<br />
                والقرار يبقى عندك.
              </h2>
              <p>
                SmartTijara كتعاونك تميز المحادثات اللي خاصها انتباه، وتشوف السياق ديال الزبون بسرعة. وإذا بغيتي، تقدر تدخل وتكمل الحوار بنفسك.
              </p>
              <div className="landing-ai-footnote">الذكاء الاصطناعي فخدمة التاجر، ماشي بلاصتو.</div>
            </ScrollReveal>

            <ScrollReveal variant="scale-up" delay={0.1} aria-label="عرض تفاعلي لقدرات الذكاء الاصطناعي">
              <InteractiveAiDemo />
            </ScrollReveal>
          </div>
        </section>

        {/* FEATURE 03: ORDERS */}
        <section className="landing-feature-orders landing-section" aria-labelledby="orders-title">
          <div className="landing-container">
            <article className="landing-feature-row">
              <ScrollReveal variant="fade-up" className="landing-feature-copy">
                <span className="landing-feature-count"><bdi dir="ltr">03</bdi> / الطلبات</span>
                <h3 id="orders-title">من الميساج للطلب، بلا ما يضيع السياق.</h3>
                <p>الطلبات كتبقى مرتبطة بالزبون. تقدر تشوف تفاصيلها وتتابع الحالة ديالها من التأكيد حتى التوصيل.</p>
                <ul>
                  <li><Check size={17} aria-hidden="true" /> تفاصيل الطلب واضحة</li>
                  <li><Check size={17} aria-hidden="true" /> حالات التأكيد والإرسال والتسليم</li>
                  <li><Check size={17} aria-hidden="true" /> الطلب بجانب سياق الزبون</li>
                </ul>
              </ScrollReveal>
              <ScrollReveal variant="scale-up" delay={0.1} className="landing-feature-art landing-feature-art--order" aria-label="مثال توضيحي لبطاقة طلب وحالته">
                <div className="landing-order-card">
                  <div className="landing-order-head">
                    <span className="landing-mini-title"><Package size={18} /> طلب مرتبط بالزبون</span>
                    <span className="landing-demo-tag">مثال توضيحي</span>
                  </div>
                  <div className="landing-order-product">
                    <span className="landing-product-square"><Package size={25} aria-hidden="true" /></span>
                    <span>
                      <strong>منتوج من الكاتالوغ</strong>
                      <small>الكمية: 2</small>
                    </span>
                  </div>
                  <div className="landing-order-steps">
                    <span className="is-done">مؤكد</span>
                    <span className="is-current">فطريقو</span>
                    <span>تسلم</span>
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
              <SectionLabel>القنوات</SectionLabel>
              <h2 id="integrations-title">بدا من المكان اللي كيوصلوك فيه الزبائن.</h2>
              <p>الربط الحالي كيبدا مع WhatsApp. كنخدمو على توسيع القنوات خطوة بخطوة.</p>
            </ScrollReveal>

            <StaggerContainer className="landing-channel-list" stagger={0.1}>
              <StaggerItem className="landing-channel-card">
                <div className="landing-channel-card-head">
                  <div className="landing-channel-identity">
                    <span className="landing-channel-glyph" aria-hidden="true">W</span>
                    <div>
                      <bdi dir="ltr" className="landing-channel-name">WhatsApp</bdi>
                      <span className="landing-channel-sub">القناة الأساسية للمراسلة</span>
                    </div>
                  </div>
                  <span className="landing-channel-status landing-channel-status--live">الربط متاح</span>
                </div>
                <p className="landing-channel-desc">
                  الربط المباشر مع محادثات WhatsApp، تتبع طلبات الزبائن، وتنظيم الخدمة بلا ما تبدل رقمك.
                </p>
              </StaggerItem>

              <StaggerItem className="landing-channel-card landing-channel-card--muted">
                <div className="landing-channel-card-head">
                  <div className="landing-channel-identity">
                    <span className="landing-channel-glyph landing-channel-glyph--muted" aria-hidden="true">I</span>
                    <div>
                      <bdi dir="ltr" className="landing-channel-name">Instagram</bdi>
                      <span className="landing-channel-sub">رسائل Direct</span>
                    </div>
                  </div>
                  <span className="landing-channel-status">قريباً</span>
                </div>
                <p className="landing-channel-desc">
                  قيد التحضير والتجربة التقنية. غادي نعلنو عليه رسمياً ملي يولي متاح لجميع التجار.
                </p>
              </StaggerItem>
            </StaggerContainer>
          </div>
        </section>

        {/* SMART ROI & TIME SAVINGS CALCULATOR */}
        <SmartRoiCalculator />

        {/* DASHBOARD SHOWCASE */}
        <section className="landing-dashboard landing-section" aria-labelledby="dashboard-title">
          <div className="landing-container">
            <ScrollReveal variant="fade-up">
              <div className="landing-section-heading landing-section-heading--split">
                <div>
                  <SectionLabel>نظرة عامة</SectionLabel>
                  <h2 id="dashboard-title">
                    كلشي واضح<br />
                    فبلاصة وحدة.
                  </h2>
                </div>
                <p>بلا ما تتنقل بين رسائل ودفاتر. المساحة ديالك كتجمع ما يهمك فالمحادثات، الطلبات والمنتجات.</p>
              </div>
            </ScrollReveal>

            <ScrollReveal variant="scale-up" delay={0.1} aria-label="عرض تفاعلي لأقسام لوحة التحكم">
              <DashboardInteractivePreview />
            </ScrollReveal>
          </div>
        </section>

        {/* HOW IT WORKS + START ACTION (DARK) */}
        <section className="landing-how landing-section" id="how-it-works" aria-labelledby="how-title">
          <div className="landing-container">
            <ScrollReveal variant="fade-up">
              <div className="landing-section-heading">
                <SectionLabel>كيفاش كتخدم</SectionLabel>
                <h2 id="how-title">ثلاث خطوات، وصورة أوضح.</h2>
              </div>
            </ScrollReveal>

            <StaggerContainer as="ol" className="landing-how-list" stagger={0.09}>
              <StaggerItem as="li">
                <span dir="ltr">01</span>
                <h3>دير حسابك واربط النشاط ديالك</h3>
                <p>بدا بالتسجيل، ومن بعد تبع خطوات ربط WhatsApp.</p>
              </StaggerItem>
              <StaggerItem as="li">
                <span dir="ltr">02</span>
                <h3>تابع المحادثات وسياق الزبائن</h3>
                <p>شوف الرسائل والحالات اللي كتحتاج انتباهك.</p>
              </StaggerItem>
              <StaggerItem as="li">
                <span dir="ltr">03</span>
                <h3>نظّم الطلبات وخذ القرار</h3>
                <p>راجع الطلبات المرتبطة بالزبائن وتابع تقدمها.</p>
              </StaggerItem>
            </StaggerContainer>

            {/* START BANNER (INTEGRATED CALLOUT BANNER) */}
            <ScrollReveal variant="scale-up" delay={0.12} className="landing-start-banner" id="start" aria-labelledby="start-title">
              <div>
                <SectionLabel>التجربة الأولى</SectionLabel>
                <h3 id="start-title">المساحة ديالك واجدة باش تبدا تنظم البيع.</h3>
                <p>سجّل حسابك واربط <bdi dir="ltr">WhatsApp</bdi>، وخلّي المحادثات والطلبات أوضح قدامك. تفاصيل الاشتراك غادي نعلنو عليها ملي تتحدد.</p>
              </div>
              <Link className="landing-button landing-button--primary" href="/auth/register">
                دير حسابك <ArrowLeft size={18} aria-hidden="true" />
              </Link>
            </ScrollReveal>
          </div>
        </section>

        {/* FAQ */}
        <section className="landing-faq landing-section" id="faq" aria-labelledby="faq-title">
          <div className="landing-container landing-faq-grid">
            <ScrollReveal variant="fade-up" className="landing-faq-intro">
              <SectionLabel>أسئلة كتعاود</SectionLabel>
              <h2 id="faq-title">باقي عندك شي سؤال؟</h2>
              <p>هاد الأجوبة كتعاونك تعرف شنو كاين دابا وشنو تقدر تدير من أول يوم.</p>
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
              <SectionLabel>الخطوة الجاية</SectionLabel>
              <h2 id="final-title">
                المبيعات الجاية ديالك<br />
                يمكن تكون دابا وسط المحادثات.
              </h2>
              <p>خلي SmartTijara تعاونك تعرف فين خاصك تركز، وتنظم الطريق من الرسالة حتى الطلب.</p>
              <Link className="landing-button landing-button--light" href="/auth/register">
                بدا مع SmartTijara <ArrowLeft size={18} aria-hidden="true" />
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
              <p>محادثات أوضح. بيع منظم.</p>
            </div>
            <nav aria-label="روابط أسفل الصفحة">
              <a href="#product">المنتج</a>
              <a href="#features">المميزات</a>
              <a href="#how-it-works">كيفاش كتخدم</a>
              <a href="#faq">الأسئلة</a>
              <Link href="/auth/login">تسجيل الدخول</Link>
            </nav>
          </div>
          <div className="landing-footer-bottom">
            <span>© {new Date().getFullYear()} <bdi dir="ltr">SmartTijara</bdi></span>
            <span>مصممة للتجار فالمغرب</span>
          </div>
        </div>
      </footer>
    </div>
  );
}
