import React from 'react';
import { ConversationRowsSkeleton, ChatMessageStreamSkeleton } from '@/components/skeletons/ConversationsSkeleton';

interface LoadingStateProps {
  label: string;
  variant?: 'conversations' | 'messages' | 'spinner';
}

export function LoadingState({ label, variant }: LoadingStateProps) {
  // Infer variant if not explicitly provided
  const isMessageLoading = variant === 'messages' || label.toLowerCase().includes('historique');

  return (
    <div
      role="status"
      aria-busy="true"
      aria-live="polite"
      className="h-full w-full min-h-[220px]"
    >
      <span className="sr-only">{label}</span>
      {isMessageLoading ? (
        <ChatMessageStreamSkeleton />
      ) : (
        <div className="p-1">
          <ConversationRowsSkeleton count={6} />
        </div>
      )}
    </div>
  );
}
export default LoadingState;
