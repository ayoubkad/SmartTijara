'use client';

import { useState } from 'react';
import { motion, useReducedMotion } from 'framer-motion';
import { Bot, CheckCheck, Instagram, MessageCircle, PackageCheck, UserRoundCheck } from 'lucide-react';
import { useI18n } from '@/lib/i18n';
import styles from './ProductPreview.module.css';

export default function ProductPreview() {
  const { t } = useI18n();
  const [takeover, setTakeover] = useState(false);
  const reduceMotion = useReducedMotion();
  const Seller = takeover ? UserRoundCheck : Bot;

  return (
    <figure id="product" className={styles.stage} aria-label={t('landing.preview.aria')}>
      <figcaption className="flex items-center gap-2">
        <span className="landing-dot" />{t('landing.hero.preview')}
      </figcaption>
      <div className={styles.channels} role="group" aria-label={t('landing.preview.scenarios')}>
        <button type="button" aria-pressed={!takeover} onClick={() => setTakeover(false)}>
          <MessageCircle size={17} aria-hidden="true" />{t('landing.whatsapp')}
        </button>
        <button type="button" aria-pressed={takeover} onClick={() => setTakeover(true)}>
          <Instagram size={17} aria-hidden="true" />{t('landing.instagram')}
        </button>
      </div>
      <div aria-live="polite" aria-atomic="true">
        <motion.div
          key={String(takeover)}
          initial={reduceMotion ? false : { y: 5 }}
          animate={{ y: 0 }}
          transition={{ duration: 0.18 }}
          className="grid gap-3"
        >
          <div className={styles.bubble}>
            <strong>{takeover ? t('landing.demo.karimWholesale') : t('landing.demo.soufianeCustomer')}</strong>
            <p>{takeover ? t('landing.preview.wholesaleQuestion') : t('landing.preview.availability')}</p>
          </div>
          <div className={`${styles.bubble} ${styles.reply}`}>
            <strong><Seller size={16} aria-hidden="true" />{takeover ? t('landing.preview.you') : t('landing.preview.assistant')}</strong>
            <p>{takeover ? t('landing.preview.wholesaleReply') : t('landing.preview.availabilityReply')}</p>
            <CheckCheck className="ms-auto" size={16} aria-hidden="true" />
          </div>
          <div className={styles.bubble}>
            <p>{takeover ? t('landing.preview.wholesaleConfirmation') : t('landing.preview.customerAddress')}</p>
          </div>
          <div className={styles.receipt}>
            <span className="landing-icon"><PackageCheck size={22} aria-hidden="true" /></span>
            <div className="me-auto">
              <strong>{takeover ? t('landing.preview.specialOrder') : t('landing.preview.newOrder')}</strong>
              <p>{takeover ? t('landing.preview.contextHint') : t('landing.labels.cod')}</p>
            </div>
            <bdi className="text-lg font-bold">{takeover ? t('landing.demo.price1950') : t('landing.demo.price480')}</bdi>
          </div>
        </motion.div>
      </div>
    </figure>
  );
}
