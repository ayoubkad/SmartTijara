import React from 'react';
import type { ConversationChannel } from '@/lib/api';
import { channelLabel } from '../utils/channelNavigation';
import { MessageCircle } from 'lucide-react';
import { EmptyState as SharedEmptyState } from '@/components/EmptyState';

export function EmptyState({ channel = 'WHATSAPP' }: { channel?: ConversationChannel }) {
  return (
    <SharedEmptyState
      icon={MessageCircle}
      title={`Aucune conversation ${channelLabel(channel)}`}
      description="Aucune conversation ne correspond à ce filtre pour le moment."
      className="min-h-[260px] border-0 shadow-none bg-transparent"
    />
  );
}
