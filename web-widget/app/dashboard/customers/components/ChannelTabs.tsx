'use client';

import { useI18n } from '@/lib/i18n';

import React, { useRef } from 'react';
import type { ConversationChannel } from '@/lib/api';
import { CHANNELS, channelLabel } from '../utils/channelNavigation';
import { PlatformLogo } from './PlatformLogo';
import styles from '../customers.module.css';

export function ChannelTabs({
  channel,
  onChange,
  whatsappAiEnabled = true,
  instagramAiEnabled = true,
}: {
  channel: ConversationChannel;
  onChange: (channel: ConversationChannel) => void;
  whatsappAiEnabled?: boolean;
  instagramAiEnabled?: boolean;
}) {
  const { t, locale } = useI18n();
  const refs = useRef<Array<HTMLButtonElement | null>>([]);
  const handleKey = (event: React.KeyboardEvent<HTMLButtonElement>, index: number) => {
    let next: number;
    if (event.key === (locale === 'ar' ? 'ArrowLeft' : 'ArrowRight')) next = (index + 1) % CHANNELS.length;
    else if (event.key === (locale === 'ar' ? 'ArrowRight' : 'ArrowLeft')) next = (index + CHANNELS.length - 1) % CHANNELS.length;
    else if (event.key === 'Home') next = 0;
    else if (event.key === 'End') next = CHANNELS.length - 1;
    else return;
    event.preventDefault();
    refs.current[next]?.focus();
    onChange(CHANNELS[next]);
  };
  return <div role="tablist" aria-label={t("customers.ui.plateforme_des_conversations")} className={styles.channelTabs}>
    {CHANNELS.map((item, index) => {
      return (
        <button key={item} ref={element => { refs.current[index] = element; }}
          type="button" role="tab" id={`channel-tab-${item.toLowerCase()}`} aria-controls="channel-conversations"
          aria-selected={channel === item} tabIndex={channel === item ? 0 : -1} className={styles.channelTab}
          onClick={() => onChange(item)} onKeyDown={event => handleKey(event, index)}>
          <PlatformLogo channel={item} /><span>{channelLabel(item)}</span>
        </button>
      );
    })}
  </div>;
}
