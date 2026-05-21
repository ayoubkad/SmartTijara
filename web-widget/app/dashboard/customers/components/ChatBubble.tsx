import React from 'react';
import { ChatMessage } from '@/lib/api';
import { formatTime } from '../utils/formatTime';
import { isRtlText } from '../utils/isRtlText';

export function ChatBubble({ message }: { message: ChatMessage }) {
  const isCustomer = message.role === 'CUSTOMER';
  const isHuman = message.role === 'HUMAN' || message.senderType === 'MERCHANT';
  const isRtl = isRtlText(message.content);

  const bubbleTone = isCustomer
    ? 'border border-slate-200 bg-white text-slate-800'
    : isHuman
      ? 'bg-emerald-600 text-white'
      : 'bg-brand-700 text-white';

  const tailTone = isCustomer
    ? 'bg-white border-b border-l border-slate-200'
    : isHuman
      ? 'bg-emerald-600'
      : 'bg-brand-700';

  return (
    <div className={`flex ${isCustomer ? 'justify-start' : 'justify-end'}`}>
      <div
        className={`relative max-w-[85%] rounded-2xl px-3.5 py-2.5 text-[15px] leading-6 shadow-sm sm:max-w-[72%] ${
          isCustomer ? 'rounded-bl-md' : 'rounded-br-md'
        } ${bubbleTone}`}
      >
        <span
          aria-hidden
          className={`pointer-events-none absolute bottom-1 h-3 w-3 rotate-45 ${
            isCustomer ? '-left-1' : '-right-1'
          } ${tailTone}`}
        />
        <div dir={isRtl ? 'rtl' : 'ltr'} className={`whitespace-pre-wrap break-words ${isRtl ? 'text-right' : 'text-left'}`}>
          {message.content}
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
