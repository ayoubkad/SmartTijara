'use client';

import { useI18n } from '@/lib/i18n';

import { useState } from 'react';
import {
  BarChart3,
  MessageSquare,
  Package,
  Sparkles,
  TrendingUp,
} from 'lucide-react';

type Tab = 'overview' | 'conversations' | 'orders' | 'products';

export function DashboardInteractivePreview() {
  const { t } = useI18n();
  const [activeTab, setActiveTab] = useState<Tab>('overview');

  return (
    <div className="landing-dashboard-interactive" role="group" aria-label={t('landing.dashboard.aria')}>
      {/* Side Navigation Rail */}
      <nav className="landing-dashboard-rail" aria-label={t('landing.dashboard.sections')}>
        <div className="landing-dashboard-rail-brand">
          <span className="landing-brand-mark">{t('landing.monogram')}</span>
          <strong>{t('landing.brand')}</strong>
        </div>

        <div className="landing-dashboard-rail-tabs" role="group">
          <button
            type="button"
            aria-pressed={activeTab === 'overview'}
            className={`landing-rail-btn ${activeTab === 'overview' ? 'is-selected' : ''}`}
            onClick={() => setActiveTab('overview')}
          >
            <BarChart3 size={16} />
            <span>{t('landing.labels.overview')}</span>
          </button>

          <button
            type="button"
            aria-pressed={activeTab === 'conversations'}
            className={`landing-rail-btn ${activeTab === 'conversations' ? 'is-selected' : ''}`}
            onClick={() => setActiveTab('conversations')}
          >
            <MessageSquare size={16} />
            <span>{t('landing.labels.conversations')}</span>
            <span className="landing-rail-badge">{t('landing.dashboard.new')}</span>
          </button>

          <button
            type="button"
            aria-pressed={activeTab === 'orders'}
            className={`landing-rail-btn ${activeTab === 'orders' ? 'is-selected' : ''}`}
            onClick={() => setActiveTab('orders')}
          >
            <Package size={16} />
            <span>{t('landing.labels.orders')}</span>
          </button>

          <button
            type="button"
            aria-pressed={activeTab === 'products'}
            className={`landing-rail-btn ${activeTab === 'products' ? 'is-selected' : ''}`}
            onClick={() => setActiveTab('products')}
          >
            <TrendingUp size={16} />
            <span>{t('landing.labels.products')}</span>
          </button>
        </div>

        <div className="landing-rail-status">
          <span className="landing-rail-pulse" />
          <small>{t('landing.dashboard.aiActive')}</small>
        </div>
      </nav>

      {/* Main Content Workspace */}
      <div className="landing-dashboard-main">
        {/* Top Header */}
        <div className="landing-dashboard-top">
          <div>
            <small>{t('landing.dashboard.workspace')}</small>
            <strong>
              {activeTab === 'overview' && t('landing.dashboard.overviewTitle')}
              {activeTab === 'conversations' && t('landing.dashboard.conversationsTitle')}
              {activeTab === 'orders' && t('landing.dashboard.ordersTitle')}
              {activeTab === 'products' && t('landing.dashboard.productsTitle')}
            </strong>
          </div>
          <span className="landing-demo-tag">{t('landing.dashboard.interactive')}</span>
        </div>

        {/* Tab 1: Overview */}
        {activeTab === 'overview' && (
          <div className="landing-dashboard-tab-content">
            <div className="landing-dashboard-cards">
              <div className="landing-stat-card">
                <div className="landing-stat-header">
                  <span>{t('landing.dashboard.todayConversations')}</span>
                  <MessageSquare size={15} aria-hidden="true" />
                </div>
                <strong>{t('landing.dashboard.conversationCount')}</strong>
                <small className="landing-stat-growth">
                  <TrendingUp size={12} /> {t('landing.dashboard.growth')}</small>
              </div>

              <div className="landing-stat-card">
                <div className="landing-stat-header">
                  <span>{t('landing.dashboard.confirmedOrders')}</span>
                  <Package size={15} aria-hidden="true" />
                </div>
                <strong>{t('landing.dashboard.orderCount')}</strong>
                <small className="landing-stat-sub">{t('landing.dashboard.aiOrders')}</small>
              </div>

              <div className="landing-stat-card">
                <div className="landing-stat-header">
                  <span>{t('landing.dashboard.sales')}</span>
                  <Sparkles size={15} aria-hidden="true" />
                </div>
                <strong>{t('landing.dashboard.revenue')}</strong>
                <small className="landing-stat-growth">
                  <TrendingUp size={12} /> {t('landing.dashboard.recovery')}</small>
              </div>
            </div>

            <div className="landing-dashboard-table">
              <div className="landing-table-header-row">
                <strong>{t('landing.dashboard.activity')}</strong>
                <span>{t('landing.dashboard.refresh')}</span>
              </div>

              <div className="landing-table-item">
                <span className="landing-dashboard-dot" />
                <div className="landing-table-item-text">
                  <strong>{t('landing.dashboard.activityConfirmed')}</strong>
                  <small>{t('landing.dashboard.activityConfirmedDetail')}</small>
                </div>
                <span className="landing-badge-green">{t('landing.dashboard.byAi')}</span>
              </div>

              <div className="landing-table-item">
                <span className="landing-dashboard-dot landing-dashboard-dot--amber" />
                <div className="landing-table-item-text">
                  <strong>{t('landing.dashboard.activityTakeover')}</strong>
                  <small>{t('landing.dashboard.activityTakeoverDetail')}</small>
                </div>
                <span className="landing-badge-amber">{t('landing.dashboard.merchantReply')}</span>
              </div>

              <div className="landing-table-item">
                <span className="landing-dashboard-dot landing-dashboard-dot--teal" />
                <div className="landing-table-item-text">
                  <strong>{t('landing.dashboard.activityDelivered')}</strong>
                  <small>{t('landing.dashboard.activityDeliveredDetail')}</small>
                </div>
                <span className="landing-badge-blue">{t('landing.dashboard.deliveredPaid')}</span>
              </div>
            </div>
          </div>
        )}

        {/* Tab 2: Conversations */}
        {activeTab === 'conversations' && (
          <div className="landing-dashboard-tab-content">
            <div className="landing-conversations-list">
              <div className="landing-convo-row is-unread">
                <div className="landing-convo-avatar">{t('landing.demo.initialSoufiane')}</div>
                <div className="landing-convo-body">
                  <div className="landing-convo-line1">
                    <strong>{t('landing.demo.soufiane')}</strong>
                    <span className="landing-convo-time">{t('landing.demo.twoMinutes')}</span>
                  </div>
                  <p>{t('landing.demo.greenMessage')}</p>
                </div>
                <span className="landing-badge-green">{t('landing.labels.orderConfirmed')}</span>
              </div>

              <div className="landing-convo-row">
                <div className="landing-convo-avatar landing-convo-avatar--amber">{t('landing.demo.initialKarim')}</div>
                <div className="landing-convo-body">
                  <div className="landing-convo-line1">
                    <strong>{t('landing.demo.karimWholesale')}</strong>
                    <span className="landing-convo-time">{t('landing.demo.eighteenMinutes')}</span>
                  </div>
                  <p>{t('landing.demo.wholesaleMessage')}</p>
                </div>
                <span className="landing-badge-amber">{t('landing.labels.merchantTakeover')}</span>
              </div>

              <div className="landing-convo-row">
                <div className="landing-convo-avatar landing-convo-avatar--blue">{t('landing.demo.initialNadia')}</div>
                <div className="landing-convo-body">
                  <div className="landing-convo-line1">
                    <strong>{t('landing.demo.nadia')}</strong>
                    <span className="landing-convo-time">{t('landing.demo.fortyFiveMinutes')}</span>
                  </div>
                  <p>{t('landing.demo.thankYouMessage')}</p>
                </div>
                <span className="landing-badge-blue">{t('landing.labels.complete')}</span>
              </div>
            </div>
          </div>
        )}

        {/* Tab 3: Orders */}
        {activeTab === 'orders' && (
          <div className="landing-dashboard-tab-content">
            <div className="landing-orders-table-wrap" tabIndex={0} role="region" aria-label={t('landing.dashboard.ordersTitle')}>
              <table className="landing-orders-table">
                <thead>
                  <tr>
                    <th>{t('landing.labels.orderNumber')}</th>
                    <th>{t('landing.labels.customer')}</th>
                    <th>{t('landing.labels.city')}</th>
                    <th>{t('landing.labels.amount')}</th>
                    <th>{t('landing.labels.status')}</th>
                  </tr>
                </thead>
                <tbody>
                  <tr>
                    <td><strong>{t('landing.demo.order1082')}</strong></td>
                    <td>{t('landing.demo.soufiane')}</td>
                    <td>{t('landing.demo.casablanca')}</td>
                    <td><strong>{t('landing.demo.price480')}</strong></td>
                    <td><span className="landing-badge-green">{t('landing.labels.preparing')}</span></td>
                  </tr>
                  <tr>
                    <td><strong>{t('landing.demo.order1081')}</strong></td>
                    <td>{t('landing.demo.yasmine')}</td>
                    <td>{t('landing.demo.rabat')}</td>
                    <td><strong>{t('landing.demo.price750')}</strong></td>
                    <td><span className="landing-badge-blue">{t('landing.labels.shipping')}</span></td>
                  </tr>
                  <tr>
                    <td><strong>{t('landing.demo.order1080')}</strong></td>
                    <td>{t('landing.demo.omar')}</td>
                    <td>{t('landing.demo.tangier')}</td>
                    <td><strong>{t('landing.demo.price350')}</strong></td>
                    <td><span className="landing-badge-green">{t('landing.labels.receivedPaid')}</span></td>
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
                  <strong>{t('landing.demo.caftan')}</strong>
                  <span>{t('landing.demo.caftanSizes')}</span>
                  <div className="landing-prod-bottom">
                    <strong>{t('landing.demo.price480')}</strong>
                    <span className="landing-badge-green">{t('landing.demo.stock14')}</span>
                  </div>
                </div>
              </div>

              <div className="landing-prod-card">
                <div className="landing-prod-icon"><Package size={22} /></div>
                <div className="landing-prod-info">
                  <strong>{t('landing.demo.djellaba')}</strong>
                  <span>{t('landing.demo.djellabaSizes')}</span>
                  <div className="landing-prod-bottom">
                    <strong>{t('landing.demo.price650')}</strong>
                    <span className="landing-badge-green">{t('landing.demo.stock8')}</span>
                  </div>
                </div>
              </div>

              <div className="landing-prod-card">
                <div className="landing-prod-icon"><Package size={22} /></div>
                <div className="landing-prod-info">
                  <strong>{t('landing.demo.shoes')}</strong>
                  <span>{t('landing.demo.shoeSizes')}</span>
                  <div className="landing-prod-bottom">
                    <strong>{t('landing.demo.price350')}</strong>
                    <span className="landing-badge-amber">{t('landing.demo.stock2')}</span>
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
