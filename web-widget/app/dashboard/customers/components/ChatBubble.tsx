import React, { memo } from 'react';
import { ChatMessage } from '@/lib/api';
import { formatTime } from '../utils/formatTime';
import { isRtlText } from '../utils/isRtlText';
import { MarkdownText } from './MarkdownText';

export const ChatBubble = memo(function ChatBubble({ message }: { message: ChatMessage }) {
  const isCustomer = message.role === 'CUSTOMER';
  const isHuman = message.role === 'HUMAN' || message.senderType === 'MERCHANT';
  const isRtl = isRtlText(message.content);

  const bubbleTone = isCustomer
    ? 'border border-border bg-white text-foreground'
    : isHuman
      ? 'bg-primaire text-white'
      : 'border border-ai/20 bg-ai/10 text-ai';

  const tailTone = isCustomer
    ? 'bg-white border-b border-l border-border'
    : isHuman
      ? 'bg-primaire'
      : 'bg-ai/10';

  const senderLabel = isCustomer ? 'Client' : isHuman ? 'Vous' : 'Agent IA';

  return (
    <div className={`flex ${isCustomer ? 'justify-start' : 'justify-end'}`} aria-label={`Message de ${senderLabel}`}>
      <div
        className={`relative max-w-[84%] rounded-2xl px-3.5 py-2.5 text-sm leading-6 shadow-sm sm:max-w-[72%] ${
          isCustomer ? 'rounded-bl-md' : 'rounded-br-md'
        } ${bubbleTone}`}
      >
        <span
          aria-hidden
          className={`pointer-events-none absolute bottom-1 h-3 w-3 rotate-45 ${
            isCustomer ? '-left-1' : '-right-1'
          } ${tailTone}`}
        />
        <p className={`mb-1 text-xs font-bold uppercase tracking-[0.08em] ${isCustomer ? 'text-muted-foreground' : isHuman ? 'text-white/80' : 'text-ai'}`}>
          {senderLabel}
        </p>
        <div dir="auto" className={`break-words [overflow-wrap:anywhere] ${isRtl ? 'text-right' : 'text-left'}`}>
          <MarkdownText content={message.content} isRtl={isRtl} />
        </div>
        {message.createdAt && (
          <div className={`mt-1.5 flex justify-end text-xs font-semibold tracking-wide ${isCustomer ? 'text-muted-foreground' : isHuman ? 'text-white/80' : 'text-ai'}`}>
            {formatTime(message.createdAt)}
          </div>
        )}
      </div>
    </div>
  );
});
