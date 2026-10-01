'use client';

import { useState } from 'react';
import {
  BarChart3,
  CheckCircle2,
  Clock,
  MessageSquare,
  Package,
  Sparkles,
  TrendingUp,
  UserCheck,
  Users,
} from 'lucide-react';

type Tab = 'overview' | 'conversations' | 'orders' | 'products';

export function DashboardInteractivePreview() {
  const [activeTab, setActiveTab] = useState<Tab>('overview');

  return (
    <div className="landing-dashboard-interactive" dir="rtl" aria-label="عرض تفاعلي للوحة التحكم SmartTijara">
      {/* Side Navigation Rail */}
      <nav className="landing-dashboard-rail" aria-label="أقسام لوحة التحكم">
        <div className="landing-dashboard-rail-brand">
          <span className="landing-brand-mark">ST</span>
          <strong>SmartTijara</strong>
        </div>

        <div className="landing-dashboard-rail-tabs" role="tablist">
          <button
            type="button"
            role="tab"
            aria-selected={activeTab === 'overview'}
            className={`landing-rail-btn ${activeTab === 'overview' ? 'is-selected' : ''}`}
            onClick={() => setActiveTab('overview')}
          >
            <BarChart3 size={16} />
            <span>نظرة عامة</span>
          </button>

          <button
            type="button"
            role="tab"
            aria-selected={activeTab === 'conversations'}
            className={`landing-rail-btn ${activeTab === 'conversations' ? 'is-selected' : ''}`}
            onClick={() => setActiveTab('conversations')}
          >
            <MessageSquare size={16} />
            <span>المحادثات</span>
            <span className="landing-rail-badge">3 جُدد</span>
          </button>

          <button
            type="button"
            role="tab"
            aria-selected={activeTab === 'orders'}
            className={`landing-rail-btn ${activeTab === 'orders' ? 'is-selected' : ''}`}
            onClick={() => setActiveTab('orders')}
          >
            <Package size={16} />
            <span>الطلبات</span>
          </button>

          <button
            type="button"
            role="tab"
            aria-selected={activeTab === 'products'}
            className={`landing-rail-btn ${activeTab === 'products' ? 'is-selected' : ''}`}
            onClick={() => setActiveTab('products')}
          >
            <TrendingUp size={16} />
            <span>المنتجات</span>
          </button>
        </div>

        <div className="landing-rail-status">
          <span className="landing-rail-pulse" />
          <small>مساعد الذكاء الاصطناعي نشط</small>
        </div>
      </nav>

      {/* Main Content Workspace */}
      <div className="landing-dashboard-main">
        {/* Top Header */}
        <div className="landing-dashboard-top">
          <div>
            <small>مساحة التاجر · البيانات الحية</small>
            <strong>
              {activeTab === 'overview' && 'نظرة عامة على النشاط التجاري اليوم'}
              {activeTab === 'conversations' && 'المحادثات المباشرة عبر WhatsApp'}
              {activeTab === 'orders' && 'سجل ومتابعة الطلبات المفتوحة'}
              {activeTab === 'products' && 'الكاتالوج والمخزون المتصل بالذكاء الاصطناعي'}
            </strong>
          </div>
          <span className="landing-demo-tag">تجربة تفاعلية مباشرة</span>
        </div>

        {/* Tab 1: Overview */}
        {activeTab === 'overview' && (
          <div className="landing-dashboard-tab-content">
            <div className="landing-dashboard-cards">
              <div className="landing-stat-card">
                <div className="landing-stat-header">
                  <span>محادثات اليوم</span>
                  <MessageSquare size={15} color="#81DBAF" />
                </div>
                <strong>38 محادثة</strong>
                <small className="landing-stat-growth">
                  <TrendingUp size={12} /> +24% مقارنة بالأمس
                </small>
              </div>

              <div className="landing-stat-card">
                <div className="landing-stat-header">
                  <span>الطلبات المؤكدة</span>
                  <Package size={15} color="#81DBAF" />
                </div>
                <strong>19 طلب</strong>
                <small className="landing-stat-sub">14 منها أتممها الذكاء الاصطناعي</small>
              </div>

              <div className="landing-stat-card">
                <div className="landing-stat-header">
                  <span>مبيعات اليوم</span>
                  <Sparkles size={15} color="#E7B94B" />
                </div>
                <strong>8,450 د.م</strong>
                <small className="landing-stat-growth">
                  <TrendingUp size={12} /> نسبة استرجاع مبيعات 92%
                </small>
              </div>
            </div>

            <div className="landing-dashboard-table">
              <div className="landing-table-header-row">
                <strong>آخر الأنشطة والطلبات المسجلة</strong>
                <span>تحديث فوري تلقائي</span>
              </div>

              <div className="landing-table-item">
                <span className="landing-dashboard-dot" />
                <div className="landing-table-item-text">
                  <strong>طلب جديد مؤكد #ST-1082</strong>
                  <small>سفيان المنصوري · قفطان ملكي (480 د.م) · كازا المعاريف</small>
                </div>
                <span className="landing-badge-green">تم بالذكاء الاصطناعي</span>
              </div>

              <div className="landing-table-item">
                <span className="landing-dashboard-dot landing-dashboard-dot--amber" />
                <div className="landing-table-item-text">
                  <strong>تدخل التاجر للمفاوضة #ST-1083</strong>
                  <small>كريم التازي · طلبية 5 حبات · مراكش</small>
                </div>
                <span className="landing-badge-amber">التاجر تولى الرد</span>
              </div>

              <div className="landing-table-item">
                <span className="landing-dashboard-dot landing-dashboard-dot--teal" />
                <div className="landing-table-item-text">
                  <strong>تم تسليم الطلب #ST-1079</strong>
                  <small>فاطمة الزهراء · طنجة · تم تحصيل المبلغ (620 د.م)</small>
                </div>
                <span className="landing-badge-blue">تم التسليم والأداء</span>
              </div>
            </div>
          </div>
        )}

        {/* Tab 2: Conversations */}
        {activeTab === 'conversations' && (
          <div className="landing-dashboard-tab-content">
            <div className="landing-conversations-list">
              <div className="landing-convo-row is-unread">
                <div className="landing-convo-avatar">س</div>
                <div className="landing-convo-body">
                  <div className="landing-convo-line1">
                    <strong>سفيان المنصوري</strong>
                    <span className="landing-convo-time">قبل 2 دقائق</span>
                  </div>
                  <p>إيه عافاك، بغيت حبة وحدة فالأخضر، العنوان: كازا المعاريف...</p>
                </div>
                <span className="landing-badge-green">طلب مؤكد</span>
              </div>

              <div className="landing-convo-row">
                <div className="landing-convo-avatar landing-convo-avatar--amber">ك</div>
                <div className="landing-convo-body">
                  <div className="landing-convo-line1">
                    <strong>كريم (تاجر جملة)</strong>
                    <span className="landing-convo-time">قبل 18 دقيقة</span>
                  </div>
                  <p>الله يحفظك، ثمن ممتاز! وجد ليا 2 كحلين و 3 فالأخضر...</p>
                </div>
                <span className="landing-badge-amber">تدخل التاجر</span>
              </div>

              <div className="landing-convo-row">
                <div className="landing-convo-avatar landing-convo-avatar--blue">ن</div>
                <div className="landing-convo-body">
                  <div className="landing-convo-line1">
                    <strong>نادية برادة</strong>
                    <span className="landing-convo-time">قبل 45 دقيقة</span>
                  </div>
                  <p>شكراً بزاف، وصلني القفطان مقاد كيفما تمنيت!</p>
                </div>
                <span className="landing-badge-blue">مكتمل</span>
              </div>
            </div>
          </div>
        )}

        {/* Tab 3: Orders */}
        {activeTab === 'orders' && (
          <div className="landing-dashboard-tab-content">
            <div className="landing-orders-table-wrap">
              <table className="landing-orders-table">
                <thead>
                  <tr>
                    <th>رقم الطلب</th>
                    <th>الزبون</th>
                    <th>المدينة</th>
                    <th>المبلغ</th>
                    <th>الحالة</th>
                  </tr>
                </thead>
                <tbody>
                  <tr>
                    <td><strong>#ST-1082</strong></td>
                    <td>سفيان المنصوري</td>
                    <td>الدار البيضاء</td>
                    <td><strong>480 د.م</strong></td>
                    <td><span className="landing-badge-green">مؤكد · قيد التحضير</span></td>
                  </tr>
                  <tr>
                    <td><strong>#ST-1081</strong></td>
                    <td>ياسمين الإدريسي</td>
                    <td>الرباط</td>
                    <td><strong>750 د.م</strong></td>
                    <td><span className="landing-badge-blue">فطريقو للتوصيل 🚚</span></td>
                  </tr>
                  <tr>
                    <td><strong>#ST-1080</strong></td>
                    <td>عمر بلحاج</td>
                    <td>طنجة</td>
                    <td><strong>350 د.م</strong></td>
                    <td><span className="landing-badge-green">تم الاستلام والأداء ✅</span></td>
                  </tr>
                </tbody>
              </table>
            </div>
          </div>
        )}

        {/* Tab 4: Products */}
        {activeTab === 'products' && (
          <div className="landing-dashboard-tab-content">
            <div className="landing-products-grid">
              <div className="landing-prod-card">
                <div className="landing-prod-icon"><Package size={22} /></div>
                <div className="landing-prod-info">
                  <strong>قفطان ملكي أصيل</strong>
                  <span>طاي: M, L, XL · أخضر وأسود</span>
                  <div className="landing-prod-bottom">
                    <strong>480 د.م</strong>
                    <span className="landing-badge-green">متوفر (14 حبة)</span>
                  </div>
                </div>
              </div>

              <div className="landing-prod-card">
                <div className="landing-prod-icon"><Package size={22} /></div>
                <div className="landing-prod-info">
                  <strong>جلابة رجالية صوف ممتازة</strong>
                  <span>طاي: 54, 56, 58 · رمادي وبيج</span>
                  <div className="landing-prod-bottom">
                    <strong>650 د.م</strong>
                    <span className="landing-badge-green">متوفر (8 حبات)</span>
                  </div>
                </div>
              </div>

              <div className="landing-prod-card">
                <div className="landing-prod-icon"><Package size={22} /></div>
                <div className="landing-prod-info">
                  <strong>سبرديلة رياضية مريحة</strong>
                  <span>نمرة: 40 إلى 44 · أسود وأبيض</span>
                  <div className="landing-prod-bottom">
                    <strong>350 د.م</strong>
                    <span className="landing-badge-amber">مخزون محدود (2 حبات)</span>
                  </div>
                </div>
              </div>
            </div>
          </div>
        )}
      </div>
    </div>
  );
}

export default DashboardInteractivePreview;
