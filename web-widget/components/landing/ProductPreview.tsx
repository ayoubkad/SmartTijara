'use client';

import { useState } from 'react';
import { Bot, Check, CheckCheck, MessageCircle, Package, Sparkles, UserRound, UserCheck } from 'lucide-react';
import styles from './ProductPreview.module.css';

type Scenario = 'ai_sale' | 'human_takeover';

export function ProductPreview() {
  const [scenario, setScenario] = useState<Scenario>('ai_sale');

  return (
    <figure
      className={styles.stage}
      dir="rtl"
      aria-label="مثال تفاعلي لطريقة تنظيم المحادثة وسياق الزبون والطلب في SmartTijara"
    >
      <div className={styles.halo} aria-hidden="true" />

      {/* Scenario Switcher Tabs */}
      <div className={styles.scenarioBar} role="tablist" aria-label="اختر سيناريو المحادثة">
        <button
          type="button"
          role="tab"
          aria-selected={scenario === 'ai_sale'}
          className={`${styles.scenarioTab} ${scenario === 'ai_sale' ? styles.scenarioTabActive : ''}`}
          onClick={() => setScenario('ai_sale')}
        >
          <Sparkles size={14} className={styles.tabIcon} aria-hidden="true" />
          <span>بيع مباشر بالذكاء الاصطناعي (تلقائي)</span>
        </button>
        <button
          type="button"
          role="tab"
          aria-selected={scenario === 'human_takeover'}
          className={`${styles.scenarioTab} ${scenario === 'human_takeover' ? styles.scenarioTabActive : ''}`}
          onClick={() => setScenario('human_takeover')}
        >
          <UserCheck size={14} className={styles.tabIcon} aria-hidden="true" />
          <span>تدخل التاجر للطلبات الخاصة (يدوي)</span>
        </button>
      </div>

      <div className={styles.window}>
        <div className={styles.windowBar}>
          <div className={styles.windowBrand}>
            <span className={styles.brandSymbol} aria-hidden="true">
              <MessageCircle size={18} strokeWidth={2.3} />
            </span>
            <bdi>SmartTijara</bdi>
            <span className={styles.connectionStatus}>
              <span className={styles.connectionDot} />
              متصل بـ WhatsApp
            </span>
          </div>
          <span className={styles.demoLabel}>
            {scenario === 'ai_sale' ? '🤖 الذكاء الاصطناعي نشط' : '👨‍💼 التاجر يتولى الرد'}
          </span>
        </div>

        <div className={styles.workspace}>
          {/* Main Chat Conversation */}
          <section className={styles.conversation} aria-label="محادثة WhatsApp التفاعلية">
            <div className={styles.panelHeader}>
              <div className={styles.panelHeading}>
                <span className={styles.avatar} aria-hidden="true">
                  {scenario === 'ai_sale' ? 'س' : 'ك'}
                </span>
                <div>
                  <p className={styles.panelTitle}>
                    {scenario === 'ai_sale' ? 'سفيان المنصوري' : 'كريم - تاجر جملة'}
                  </p>
                  <p className={styles.panelSubline}>
                    <bdi>+212 661-234567</bdi> · {scenario === 'ai_sale' ? 'الدار البيضاء' : 'مراكش'}
                  </p>
                </div>
              </div>
              <span className={styles.activeMark} title="محادثة جارية الآن" />
            </div>

            <div className={styles.messages}>
              <span className={styles.daySeparator}>اليوم · رسائل WhatsApp مباشرة</span>

              {scenario === 'ai_sale' ? (
                <>
                  {/* Customer Message 1 */}
                  <div className={styles.customerMessage}>
                    <span className={styles.messageAuthor}>سفيان (الزبون)</span>
                    <p>سلام عليكم، واش القفطان الملكي باقي متوفر عندكم فطاي L؟</p>
                    <span className={styles.messageTime}>14:20</span>
                  </div>

                  {/* AI Response 1 with product retrieval */}
                  <div className={styles.aiMessage}>
                    <div className={styles.aiHeader}>
                      <Bot size={13} aria-hidden="true" />
                      <span>مساعد SmartTijara الذكي</span>
                    </div>
                    <p>وعليكم السلام أ سفيان! إيه نعم، القفطان الملكي متوفر فطاي L فاللون الأخضر الزمردي والكحل 🌿</p>
                    
                    {/* Inline Product Card */}
                    <div className={styles.productSnippet}>
                      <div className={styles.productSnippetBadge}>
                        <Package size={15} />
                      </div>
                      <div className={styles.productSnippetInfo}>
                        <strong>قفطان ملكي أصيل (طاي L)</strong>
                        <span>480 درهم · التوصيل مجاني لكازا</span>
                      </div>
                      <span className={styles.productSnippetStock}>متوفر</span>
                    </div>

                    <p>واش نوجّد ليك طلبية التوصيل دابا؟</p>
                    <span className={styles.messageTime}>14:20 · رد فوري</span>
                  </div>

                  {/* Customer Message 2: Order confirmation */}
                  <div className={styles.customerMessage}>
                    <span className={styles.messageAuthor}>سفيان (الزبون)</span>
                    <p>إيه عافاك، بغيت حبة وحدة فالأخضر، العنوان: كازا المعاريف زنقة النخيل رقم 14.</p>
                    <span className={styles.messageTime}>14:21</span>
                  </div>

                  {/* AI Final Order Confirmation */}
                  <div className={styles.aiMessage}>
                    <div className={styles.aiHeader}>
                      <Bot size={13} aria-hidden="true" />
                      <span>مساعد SmartTijara الذكي</span>
                    </div>
                    <p>مبروك أ سفيان! تم تسجيل الطلب ديالك بنجاح ✅</p>
                    <div className={styles.orderReceiptSnippet}>
                      <div className={styles.receiptRow}>
                        <span>رقم الطلب:</span>
                        <strong>#ST-1082</strong>
                      </div>
                      <div className={styles.receiptRow}>
                        <span>المجموع:</span>
                        <strong>480 د.م (الخلاص عند الاستلام)</strong>
                      </div>
                      <div className={styles.receiptRow}>
                        <span>موعد التسليم:</span>
                        <span>غداً بين 10:00 و 14:00</span>
                      </div>
                    </div>
                    <span className={styles.messageTime}>14:21 · تم إنشاء الطلب تلقائياً</span>
                  </div>
                </>
              ) : (
                <>
                  {/* Human Takeover Scenario */}
                  <div className={styles.customerMessage}>
                    <span className={styles.messageAuthor}>كريم (تاجر جملة)</span>
                    <p>سلام، بغيت نسولك إلا خديت 5 دالقفاطين شحال تقدر تنقص ليا فالثمن؟</p>
                    <span className={styles.messageTime}>11:05</span>
                  </div>

                  {/* AI recognizes special negotiation and hands over */}
                  <div className={styles.aiNotice}>
                    <Bot size={14} />
                    <span>الذكاء الاصطناعي حوّل المحادثة للتاجر مباشرة (طلب تفاوض وكمية بالجملة)</span>
                  </div>

                  <div className={styles.merchantTakeoverBanner}>
                    <UserCheck size={16} />
                    <span>التاجر تولى المحادثة بنفسه بنقرة واحدة</span>
                  </div>

                  {/* Merchant manual response */}
                  <div className={styles.merchantMessage}>
                    <span className={styles.messageAuthor}>أنت (التاجر)</span>
                    <p>مرحباً بك أ سي كريم! على الراس والعين، إلا خديتي 5 بياسات نحسبهم ليك بـ 390 درهم للبياسة مع التوصيل فابور حتى لمراكش 🤝</p>
                    <div className={styles.readTicks}>
                      <CheckCheck size={14} color="#6EE7B7" />
                      <span className={styles.messageTime}>11:07</span>
                    </div>
                  </div>

                  <div className={styles.customerMessage}>
                    <span className={styles.messageAuthor}>كريم (تاجر جملة)</span>
                    <p>الله يحفظك، ثمن ممتاز! وجد ليا 2 كحلين و 3 فالأخضر طاي L و XL.</p>
                    <span className={styles.messageTime}>11:08</span>
                  </div>
                </>
              )}
            </div>

            <div className={styles.statusFooter}>
              <span className={styles.statusFooterIcon} aria-hidden="true">
                {scenario === 'ai_sale' ? <Bot size={16} /> : <UserCheck size={16} />}
              </span>
              <p>
                <strong>
                  {scenario === 'ai_sale'
                    ? 'الذكاء الاصطناعي أنهى البيع وسجل الطلب تلقائياً'
                    : 'تحكم كامل: التاجر تولى المفاوضة واسترجع تحكم المحادثة'}
                </strong>
                <span>
                  {scenario === 'ai_sale'
                    ? 'التاجر يقدر يتدخل بأي لحظة بضغطة زر واحدة.'
                    : 'البيانات والسياق كيبقاو محفوظين فملف الزبون.'}
                </span>
              </p>
            </div>
          </section>

          {/* Context Sidebar */}
          <aside className={styles.context} aria-label="سياق المحادثة وملف الزبون">
            <div className={styles.contextIntro}>
              <div className={styles.contextIcon} aria-hidden="true">
                <UserRound size={18} />
              </div>
              <div>
                <p className={styles.contextEyebrow}>ملف الزبون المباشر</p>
                <p className={styles.contextTitle}>
                  {scenario === 'ai_sale' ? 'سفيان المنصوري' : 'كريم التازي'}
                </p>
              </div>
            </div>

            <dl className={styles.contextList}>
              <div>
                <dt>حالة المحادثة</dt>
                <dd>
                  <span className={`${styles.statusPill} ${scenario === 'ai_sale' ? styles.statusPillConfirmed : styles.statusPillHandover}`}>
                    {scenario === 'ai_sale' ? '✓ تم تأكيد الطلب' : '👤 تدخل التاجر'}
                  </span>
                </dd>
              </div>
              <div>
                <dt>المدينة</dt>
                <dd>{scenario === 'ai_sale' ? 'الدار البيضاء (المعاريف)' : 'مراكش (جيليز)'}</dd>
              </div>
              <div>
                <dt>رقم الهاتف</dt>
                <dd dir="ltr">+212 661-234567</dd>
              </div>
              <div>
                <dt>نوع الزبون</dt>
                <dd>{scenario === 'ai_sale' ? 'زبون متكرر (VIP)' : 'تاجر جملة محتمل'}</dd>
              </div>
              <div>
                <dt>الطلب الحالي</dt>
                <dd>
                  <strong className={styles.highlightText}>
                    {scenario === 'ai_sale' ? '#ST-1082 (480 د.م)' : 'مسودة #ST-1083 (1,950 د.م)'}
                  </strong>
                </dd>
              </div>
            </dl>

            <div className={styles.contextNote}>
              <span>سياق متصل 100%</span>
              <p>المحادثة، بيانات الزبون، ورقم الطلب كيتجمعو فبلاصة وحدة بلا ما تقلب فالميساجات.</p>
            </div>
          </aside>
        </div>
      </div>

      {/* Floating Order Summary Badge */}
      <div className={styles.orderCard} aria-label="حالة الطلب المرتبط بالمحادثة">
        <span className={styles.orderIcon} aria-hidden="true">
          <Package size={20} strokeWidth={2} />
        </span>
        <div>
          <span className={styles.orderEyebrow}>
            {scenario === 'ai_sale' ? 'طلب جديد مسجل تلقائياً' : 'طلب خاص قيد التحضير'}
          </span>
          <p>
            {scenario === 'ai_sale'
              ? '#ST-1082 · 1x قفطان ملكي (L) · 480 د.م'
              : '#ST-1083 · 5x قفطان ملكي · 1,950 د.م'}
          </p>
          <span className={styles.orderStatusPill}>
            <Check size={12} /> {scenario === 'ai_sale' ? 'مؤكد - الدفع عند الاستلام' : 'جاهز للإرسال'}
          </span>
        </div>
      </div>

      <figcaption className={styles.screenReaderOnly}>
        مظهر تفاعلي لمساحة العمل في SmartTijara يوضح قدرة الذكاء الاصطناعي على التعامل مع الزبائن بالدارجة المغربية وإتمام عمليات البيع وتسجيل الطلبات.
      </figcaption>
    </figure>
  );
}

export default ProductPreview;
