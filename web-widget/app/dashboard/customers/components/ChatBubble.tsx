import React from 'react';
import { ChatMessage } from '@/lib/api';
import { formatTime } from '../utils/formatTime';

export function ChatBubble({ message }: { message: ChatMessage }) {
  const isCustomer = message.role === 'CUSTOMER';
  const isHuman = message.role === 'HUMAN' || message.senderType === 'MERCHANT';
  return (
    <div className={`flex ${isCustomer ? 'justify-start' : 'justify-end'}`}>
      <div
        className={`max-w-[82%] rounded-lg px-4 py-3 text-sm leading-6 shadow-sm sm:max-w-[68%] ${
          isCustomer
            ? 'border border-slate-200 bg-white text-slate-800'
            : isHuman
              ? 'bg-emerald-600 text-white'
              : 'bg-brand-700 text-white'
        }`}
      >
        <div>{message.content}</div>
        {message.createdAt && (
          <div className={`mt-2 text-[11px] font-semibold ${isCustomer ? 'text-slate-400' : 'text-white/70'}`}>
            {formatTime(message.createdAt)}
          </div>
        )}
      </div>
    </div>
  );
}
