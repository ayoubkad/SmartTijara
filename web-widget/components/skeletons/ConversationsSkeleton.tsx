import React from 'react';
import { Skeleton } from '@/components/ui/skeleton';

export function ConversationRowsSkeleton({ count = 6 }: { count?: number }) {
  return (
    <div className="divide-y divide-slate-100">
      {Array.from({ length: count }).map((_, i) => (
        <div key={i} className="flex items-start gap-3 p-3">
          <Skeleton className="h-10 w-10 rounded-full shrink-0" />
          <div className="min-w-0 flex-1 space-y-2">
            <div className="flex items-center justify-between gap-2">
              <Skeleton className="h-4 w-28 rounded-md" />
              <Skeleton className="h-3 w-12 rounded-md shrink-0" />
            </div>
            <Skeleton className="h-3 w-4/5 rounded-md" />
            <div className="flex items-center gap-2 pt-0.5">
              <Skeleton className="h-4 w-16 rounded-full" />
              <Skeleton className="h-3 w-20 rounded-md" />
            </div>
          </div>
        </div>
      ))}
    </div>
  );
}

export function ChatMessageStreamSkeleton() {
  return (
    <div className="flex-1 space-y-4 p-4 sm:p-6 overflow-y-auto bg-slate-50/40">
      {/* Incoming message 1 */}
      <div className="flex flex-col items-start max-w-sm w-64 space-y-2 rounded-2xl rounded-ss-sm bg-white p-3.5 border border-slate-200/80 shadow-[0_1px_2px_rgba(15,23,42,0.03)]">
        <Skeleton className="h-3.5 w-48 rounded-md" />
        <Skeleton className="h-3.5 w-36 rounded-md" />
        <Skeleton className="h-2.5 w-10 rounded-md self-end mt-1" />
      </div>

      {/* Outgoing message 1 (Mineral Sage / Seafoam subtle tint) */}
      <div className="flex flex-col items-start max-w-sm w-72 ms-auto space-y-2 rounded-2xl rounded-se-sm bg-[#E0F2F0]/50 p-3.5 border border-[#0F3D3E]/15 shadow-[0_1px_2px_rgba(15,23,42,0.03)]">
        <Skeleton className="h-3.5 w-56 rounded-md" />
        <Skeleton className="h-3.5 w-40 rounded-md" />
        <Skeleton className="h-2.5 w-10 rounded-md self-end mt-1" />
      </div>

      {/* Incoming message 2 */}
      <div className="flex flex-col items-start max-w-sm w-52 space-y-2 rounded-2xl rounded-ss-sm bg-white p-3.5 border border-slate-200/80 shadow-[0_1px_2px_rgba(15,23,42,0.03)]">
        <Skeleton className="h-3.5 w-40 rounded-md" />
        <Skeleton className="h-3.5 w-28 rounded-md" />
        <Skeleton className="h-2.5 w-10 rounded-md self-end mt-1" />
      </div>

      {/* Outgoing message 2 */}
      <div className="flex flex-col items-start max-w-sm w-64 ms-auto space-y-2 rounded-2xl rounded-se-sm bg-[#E0F2F0]/50 p-3.5 border border-[#0F3D3E]/15 shadow-[0_1px_2px_rgba(15,23,42,0.03)]">
        <Skeleton className="h-3.5 w-48 rounded-md" />
        <Skeleton className="h-2.5 w-10 rounded-md self-end mt-1" />
      </div>
    </div>
  );
}

export function ConversationsSkeleton() {
  return (
    <div
      role="status"
      aria-busy="true"
      className="flex flex-1 flex-col h-[calc(100dvh-var(--shell-header-height,56px))] max-h-full min-h-0 overflow-hidden p-3 gap-3 bg-[#F2F6F6] text-[#0B292A] animate-fade-in"
    >
      {/* ─── Page Header Bar ────────────────────────────────────────────────── */}
      <div className="flex shrink-0 items-center justify-between gap-3 min-h-[52px] px-4 py-1.5 bg-white border border-slate-200/80 rounded-xl shadow-xs">
        <div className="flex items-center gap-3">
          <Skeleton className="h-5 w-32 rounded-md" />
          <Skeleton className="h-4 w-16 rounded-md" />
        </div>
        <Skeleton className="h-9 w-36 rounded-lg" />
      </div>

      {/* ─── Columns (List + Detail) ────────────────────────────────────────── */}
      <div className="grid grid-cols-1 md:grid-cols-[clamp(260px,34vw,340px)_minmax(0,1fr)] lg:grid-cols-[clamp(288px,25vw,352px)_minmax(0,1fr)] gap-3 flex-1 min-h-0">
        {/* Left / Start Conversation List Panel */}
        <div className="flex flex-col min-h-0 bg-white border border-slate-200/80 rounded-xl overflow-hidden shadow-xs">
          {/* Channel Tabs */}
          <div className="p-2 border-b border-slate-200/80 grid grid-cols-2 gap-2">
            <Skeleton className="h-8 rounded-lg" />
            <Skeleton className="h-8 rounded-lg" />
          </div>

          {/* Search + Filter controls */}
          <div className="p-2.5 border-b border-slate-200/80 flex items-center gap-2">
            <Skeleton className="h-9 flex-1 rounded-lg" />
            <Skeleton className="h-9 w-9 rounded-lg shrink-0" />
          </div>

          {/* List Meta / Status */}
          <div className="px-3 py-2 border-b border-slate-100 flex items-center justify-between text-xs">
            <Skeleton className="h-3.5 w-24 rounded-md" />
            <Skeleton className="h-3.5 w-16 rounded-md" />
          </div>

          {/* 6 Conversation Rows */}
          <div className="flex-1 overflow-y-auto">
            <ConversationRowsSkeleton count={6} />
          </div>
        </div>

        {/* Right / End Active Chat Panel */}
        <div className="hidden md:flex flex-col min-h-0 bg-white border border-slate-200/80 rounded-xl overflow-hidden shadow-xs">
          {/* Conversation Header */}
          <div className="flex shrink-0 items-center justify-between p-3.5 border-b border-slate-100">
            <div className="flex items-center gap-3">
              <Skeleton className="h-10 w-10 rounded-full" />
              <div className="space-y-1.5">
                <Skeleton className="h-4 w-32 rounded-md" />
                <Skeleton className="h-3 w-20 rounded-md" />
              </div>
            </div>
            <div className="flex items-center gap-2">
              <Skeleton className="h-8 w-24 rounded-lg" />
              <Skeleton className="h-8 w-8 rounded-lg" />
            </div>
          </div>

          {/* Message Thread */}
          <ChatMessageStreamSkeleton />

          {/* Bottom Composer Bar */}
          <div className="shrink-0 p-3 border-t border-slate-100 bg-white flex items-center gap-2">
            <Skeleton className="h-11 flex-1 rounded-lg" />
            <Skeleton className="h-11 w-11 rounded-lg shrink-0" />
          </div>
        </div>
      </div>
    </div>
  );
}
export default ConversationsSkeleton;
