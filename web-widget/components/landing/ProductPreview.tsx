'use client';

import { useI18n } from '@/lib/i18n';

import { useState } from 'react';
import { Bot, Check, CheckCheck, MessageCircle, Package, Sparkles, UserRound, UserCheck } from 'lucide-react';
import styles from './ProductPreview.module.css';

type Scenario = 'ai_sale' | 'human_takeover';

export function ProductPreview() {
  const { t } = useI18n();
  const [scenario, setScenario] = useState<Scenario>('ai_sale');

  return (
    <figure
      className={styles.stage}

      aria-label={t('landing.preview.aria')}
    >
      <div className={styles.halo} aria-hidden="true" />

      {/* Scenario Switcher Tabs */}
      <div className={styles.scenarioBar} role="tablist" aria-label={t('landing.preview.scenarios')}>
        <button
          type="button"
          role="tab"
          aria-selected={scenario === 'ai_sale'}
          className={`${styles.scenarioTab} ${scenario === 'ai_sale' ? styles.scenarioTabActive : ''}`}
          onClick={() => setScenario('ai_sale')}
        >
          <Sparkles size={14} className={styles.tabIcon} aria-hidden="true" />
          <span>{t('landing.preview.aiSale')}</span>
        </button>
        <button
          type="button"
          role="tab"
          aria-selected={scenario === 'human_takeover'}
          className={`${styles.scenarioTab} ${scenario === 'human_takeover' ? styles.scenarioTabActive : ''}`}
          onClick={() => setScenario('human_takeover')}
        >
          <UserCheck size={14} className={styles.tabIcon} aria-hidden="true" />
          <span>{t('landing.preview.takeover')}</span>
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
              {t('landing.preview.connected')}</span>
          </div>
          <span className={styles.demoLabel}>
            {scenario === 'ai_sale' ? t('landing.preview.aiActive') : t('landing.preview.merchantActive')}
          </span>
        </div>

        <div className={styles.workspace}>
          {/* Main Chat Conversation */}
          <section className={styles.conversation} aria-label={t('landing.preview.conversationAria')}>
            <div className={styles.panelHeader}>
              <div className={styles.panelHeading}>
                <span className={styles.avatar} aria-hidden="true">
                  {scenario === 'ai_sale' ? t('landing.demo.initialSoufiane') : t('landing.demo.initialKarim')}
                </span>
                <div>
                  <p className={styles.panelTitle}>
                    {scenario === 'ai_sale' ? t('landing.demo.soufiane') : t('landing.demo.karimShort')}
                  </p>
                  <p className={styles.panelSubline}>
                    <bdi>+212 661-234567</bdi> · {scenario === 'ai_sale' ? t('landing.demo.casablanca') : t('landing.demo.marrakech')}
                  </p>
                </div>
              </div>
              <span className={styles.activeMark} title={t('landing.preview.active')} />
            </div>

            <div className={styles.messages}>
              <span className={styles.daySeparator}>{t('landing.preview.today')}</span>

              {scenario === 'ai_sale' ? (
                <>
                  {/* Customer Message 1 */}
                  <div className={styles.customerMessage}>
                    <span className={styles.messageAuthor}>{t('landing.demo.soufianeCustomer')}</span>
                    <p>{t('landing.preview.availability')}</p>
                    <span className={styles.messageTime}>14:20</span>
                  </div>

                  {/* AI Response 1 with product retrieval */}
                  <div className={styles.aiMessage}>
                    <div className={styles.aiHeader}>
                      <Bot size={13} aria-hidden="true" />
                      <span>{t('landing.preview.assistant')}</span>
                    </div>
                    <p>{t('landing.preview.availabilityReply')}</p>

                    {/* Inline Product Card */}
                    <div className={styles.productSnippet}>
                      <div className={styles.productSnippetBadge}>
                        <Package size={15} />
                      </div>
                      <div className={styles.productSnippetInfo}>
                        <strong>{t('landing.demo.caftanL')}</strong>
                        <span>{t('landing.preview.priceShipping')}</span>
                      </div>
                      <span className={styles.productSnippetStock}>{t('landing.labels.available')}</span>
                    </div>

                    <p>{t('landing.preview.askOrder')}</p>
                    <span className={styles.messageTime}>{t('landing.preview.instantTime')}</span>
                  </div>

                  {/* Customer Message 2: Order confirmation */}
                  <div className={styles.customerMessage}>
                    <span className={styles.messageAuthor}>{t('landing.demo.soufianeCustomer')}</span>
                    <p>{t('landing.preview.customerAddress')}</p>
                    <span className={styles.messageTime}>14:21</span>
                  </div>

                  {/* AI Final Order Confirmation */}
                  <div className={styles.aiMessage}>
                    <div className={styles.aiHeader}>
                      <Bot size={13} aria-hidden="true" />
                      <span>{t('landing.preview.assistant')}</span>
                    </div>
                    <p>{t('landing.preview.orderSuccess')}</p>
                    <div className={styles.orderReceiptSnippet}>
                      <div className={styles.receiptRow}>
                        <span>{t('landing.labels.orderNumberColon')}</span>
                        <strong>#ST-1082</strong>
                      </div>
                      <div className={styles.receiptRow}>
                        <span>{t('landing.labels.totalColon')}</span>
                        <strong>{t('landing.preview.totalCod')}</strong>
                      </div>
                      <div className={styles.receiptRow}>
                        <span>{t('landing.labels.deliveryDate')}</span>
                        <span>{t('landing.preview.deliveryTomorrow')}</span>
                      </div>
                    </div>
                    <span className={styles.messageTime}>{t('landing.preview.createdTime')}</span>
                  </div>
                </>
              ) : (
                <>
                  {/* Human Takeover Scenario */}
                  <div className={styles.customerMessage}>
                    <span className={styles.messageAuthor}>{t('landing.demo.karimWholesale')}</span>
                    <p>{t('landing.preview.wholesaleQuestion')}</p>
                    <span className={styles.messageTime}>11:05</span>
                  </div>

                  {/* AI recognizes special negotiation and hands over */}
                  <div className={styles.aiNotice}>
                    <Bot size={14} />
                    <span>{t('landing.preview.handoverNotice')}</span>
                  </div>

                  <div className={styles.merchantTakeoverBanner}>
                    <UserCheck size={16} />
                    <span>{t('landing.preview.handoverBanner')}</span>
                  </div>

                  {/* Merchant manual response */}
                  <div className={styles.merchantMessage}>
                    <span className={styles.messageAuthor}>{t('landing.preview.you')}</span>
                    <p>{t('landing.preview.wholesaleReply')}</p>
                    <div className={styles.readTicks}>
                      <CheckCheck size={14} color="#6EE7B7" />
                      <span className={styles.messageTime}>11:07</span>
                    </div>
                  </div>

                  <div className={styles.customerMessage}>
                    <span className={styles.messageAuthor}>{t('landing.demo.karimWholesale')}</span>
                    <p>{t('landing.preview.wholesaleConfirmation')}</p>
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
                    ? t('landing.preview.saleSummary')
                    : t('landing.preview.takeoverSummary')}
                </strong>
                <span>
                  {scenario === 'ai_sale'
                    ? t('landing.preview.interventionHint')
                    : t('landing.preview.contextHint')}
                </span>
              </p>
            </div>
          </section>

          {/* Context Sidebar */}
          <aside className={styles.context} aria-label={t('landing.preview.contextAria')}>
            <div className={styles.contextIntro}>
              <div className={styles.contextIcon} aria-hidden="true">
                <UserRound size={18} />
              </div>
              <div>
                <p className={styles.contextEyebrow}>{t('landing.preview.customerProfile')}</p>
                <p className={styles.contextTitle}>
                  {scenario === 'ai_sale' ? t('landing.demo.soufiane') : t('landing.demo.karim')}
                </p>
              </div>
            </div>

            <dl className={styles.contextList}>
              <div>
                <dt>{t('landing.labels.conversationStatus')}</dt>
                <dd>
                  <span className={`${styles.statusPill} ${scenario === 'ai_sale' ? styles.statusPillConfirmed : styles.statusPillHandover}`}>
                    {scenario === 'ai_sale' ? t('landing.preview.confirmed') : t('landing.preview.merchant')}
                  </span>
                </dd>
              </div>
              <div>
                <dt>{t('landing.labels.city')}</dt>
                <dd>{scenario === 'ai_sale' ? t('landing.demo.maarif') : t('landing.demo.gueliz')}</dd>
              </div>
              <div>
                <dt>{t('landing.labels.phoneNumber')}</dt>
                <dd dir="ltr">+212 661-234567</dd>
              </div>
              <div>
                <dt>{t('landing.labels.customerType')}</dt>
                <dd>{scenario === 'ai_sale' ? t('landing.preview.returning') : t('landing.preview.wholesaleLead')}</dd>
              </div>
              <div>
                <dt>{t('landing.labels.currentOrder')}</dt>
                <dd>
                  <strong className={styles.highlightText}>
                    {scenario === 'ai_sale' ? t('landing.preview.current480') : t('landing.preview.draft1950')}
                  </strong>
                </dd>
              </div>
            </dl>

            <div className={styles.contextNote}>
              <span>{t('landing.preview.connectedContext')}</span>
              <p>{t('landing.preview.connectedContextHint')}</p>
            </div>
          </aside>
        </div>
      </div>

      {/* Floating Order Summary Badge */}
      <div className={styles.orderCard} aria-label={t('landing.preview.orderAria')}>
        <span className={styles.orderIcon} aria-hidden="true">
          <Package size={20} strokeWidth={2} />
        </span>
        <div>
          <span className={styles.orderEyebrow}>
            {scenario === 'ai_sale' ? t('landing.preview.newOrder') : t('landing.preview.specialOrder')}
          </span>
          <p>
            {scenario === 'ai_sale'
              ? t('landing.preview.summary480')
              : t('landing.preview.summary1950')}
          </p>
          <span className={styles.orderStatusPill}>
            <Check size={12} /> {scenario === 'ai_sale' ? t('landing.preview.confirmedCod') : t('landing.labels.readyToShip')}
          </span>
        </div>
      </div>

      <figcaption className={styles.screenReaderOnly}>
        {t('landing.preview.caption')}</figcaption>
    </figure>
  );
}

export default ProductPreview;
