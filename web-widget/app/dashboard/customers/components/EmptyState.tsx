'use client';

import { useI18n } from '@/lib/i18n';
import React from 'react';
import type { ConversationChannel } from '@/lib/api';
import { channelLabel } from '../utils/channelNavigation';
import { MessageCircle } from 'lucide-react';
import { EmptyState as SharedEmptyState } from '@/components/EmptyState';

export function EmptyState({ channel = 'WHATSAPP' }: { channel?: ConversationChannel }) {
  const { t } = useI18n();
  return (
    <SharedEmptyState
      icon={MessageCircle}
      title={t("customers.empty.channel", { channel: channelLabel(channel) })}
      description={t("customers.ui.aucune_conversation_ne_correspond_a_ce_filtre_pour_le_moment")}
      className="min-h-[260px] border-0 shadow-none bg-transparent"
    />
  );
}
