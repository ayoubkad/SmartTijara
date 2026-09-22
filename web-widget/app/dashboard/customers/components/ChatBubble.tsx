import React from 'react';
import { ChatMessage } from '@/lib/api';
import { formatTime } from '../utils/formatTime';
import { isRtlText } from '../utils/isRtlText';
import { MarkdownText } from './MarkdownText';

export function ChatBubble({ message }: { message: ChatMessage }) {
  const isCustomer = message.role === 'CUSTOMER';
  const isHuman = message.role === 'HUMAN' || message.senderType === 'MERCHANT';
  const isRtl = isRtlText(message.content);

  const bubbleTone = isCustomer
    ? 'border border-slate-200 bg-white text-slate-800'
    : isHuman
      ? 'bg-primaire text-white'
      : 'bg-slate-700 text-white';

  const tailTone = isCustomer
    ? 'bg-white border-b border-l border-slate-200'
    : isHuman
      ? 'bg-primaire'
      : 'bg-slate-700';

  const senderLabel = isCustomer ? 'Client' : isHuman ? 'Vous' : 'Agent IA';

  return (
    <div className={`flex ${isCustomer ? 'justify-start' : 'justify-end'}`} aria-label={`Message de ${senderLabel}`}>
      <div
        className={`relative max-w-[84%] rounded-2xl px-3.5 py-2.5 text-[15px] leading-6 shadow-sm sm:max-w-[72%] ${
          isCustomer ? 'rounded-bl-md' : 'rounded-br-md'
        } ${bubbleTone}`}
      >
        <span
          aria-hidden
          className={`pointer-events-none absolute bottom-1 h-3 w-3 rotate-45 ${
            isCustomer ? '-left-1' : '-right-1'
          } ${tailTone}`}
        />
        <p className={`mb-1 text-[10px] font-bold uppercase tracking-[0.08em] ${isCustomer ? 'text-slate-400' : 'text-white/70'}`}>
          {senderLabel}
        </p>
        <div dir={isRtl ? 'rtl' : 'ltr'} className={`break-words ${isRtl ? 'text-right' : 'text-left'}`}>
          <MarkdownText content={message.content} isRtl={isRtl} />
        </div>
        {message.createdAt && (
          <div className={`mt-1.5 flex justify-end text-[10px] font-semibold tracking-wide ${isCustomer ? 'text-slate-400' : 'text-white/75'}`}>
            {formatTime(message.createdAt)}
          </div>
        )}
      </div>
    </div>
  );
}
