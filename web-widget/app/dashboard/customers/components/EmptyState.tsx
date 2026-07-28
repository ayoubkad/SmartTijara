import React from 'react';
import { MessageCircle } from 'lucide-react';
import { EmptyState as SharedEmptyState } from '@/components/EmptyState';

export function EmptyState() {
  return (
    <SharedEmptyState
      icon={MessageCircle}
      title="Aucune conversation"
      description="Aucune conversation ne correspond à ce filtre pour le moment."
      className="min-h-[260px] border-0 shadow-none bg-transparent"
    />
  );
}
