import React from 'react';
import { Skeleton } from '@/components/ui/skeleton';

export function ConversationRowsSkeleton({ count = 6 }: { count?: number }) {
  return (
    <div className="divide-y divide-border/60">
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
    <div className="flex-1 space-y-4 p-4 sm:p-6 overflow-y-auto bg-muted/25">
      {/* Incoming message 1 */}
      <div className="flex flex-col items-start max-w-sm w-64 space-y-2 rounded-2xl rounded-ss-sm bg-card p-3.5 border border-border">
        <Skeleton className="h-3.5 w-48 rounded-md" />
        <Skeleton className="h-3.5 w-36 rounded-md" />
        <Skeleton className="h-2.5 w-10 rounded-md self-end mt-1" />
      </div>

      {/* Outgoing message 1 */}
      <div className="flex flex-col items-start max-w-sm w-72 ms-auto space-y-2 rounded-2xl rounded-se-sm bg-slate-100/90 dark:bg-slate-800/75 p-3.5 border border-slate-200/80 dark:border-white/10">
        <Skeleton className="h-3.5 w-56 rounded-md" />
        <Skeleton className="h-3.5 w-40 rounded-md" />
        <Skeleton className="h-2.5 w-10 rounded-md self-end mt-1" />
      </div>

      {/* Incoming message 2 */}
      <div className="flex flex-col items-start max-w-sm w-52 space-y-2 rounded-2xl rounded-ss-sm bg-card p-3.5 border border-border">
        <Skeleton className="h-3.5 w-40 rounded-md" />
        <Skeleton className="h-3.5 w-28 rounded-md" />
        <Skeleton className="h-2.5 w-10 rounded-md self-end mt-1" />
      </div>

      {/* Outgoing message 2 */}
      <div className="flex flex-col items-start max-w-sm w-64 ms-auto space-y-2 rounded-2xl rounded-se-sm bg-slate-100/90 dark:bg-slate-800/75 p-3.5 border border-slate-200/80 dark:border-white/10">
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
      className="flex flex-1 flex-col h-[calc(100dvh-var(--shell-header-height,56px))] max-h-full min-h-0 overflow-hidden p-3 gap-3 bg-background text-foreground animate-fade-in"
    >
      {/* ─── Columns (List + Detail + Profile) ──────────────────────────────── */}
      <div className="grid grid-cols-1 md:grid-cols-[clamp(260px,34vw,340px)_minmax(0,1fr)] xl:grid-cols-[clamp(280px,23vw,330px)_minmax(0,1fr)_316px] gap-3 flex-1 min-h-0">
        {/* Left / Start Conversation List Panel */}
        <div className="flex flex-col min-h-0 bg-card border border-border rounded-xl overflow-hidden shadow-xs">
          {/* Channel Tabs + New Customer button */}
          <div className="p-2.5 pb-0 flex items-center gap-2">
            <Skeleton className="h-9 flex-1 rounded-lg" />
            <Skeleton className="h-9 w-9 rounded-lg shrink-0" />
          </div>

          {/* Search + Filter controls */}
          <div className="p-2.5 border-b border-border flex items-center gap-2">
            <Skeleton className="h-9 flex-1 rounded-lg" />
            <Skeleton className="h-9 w-9 rounded-lg shrink-0" />
          </div>

          {/* List Meta / Status */}
          <div className="px-3 py-2 border-b border-border/60 flex items-center justify-between text-xs">
            <Skeleton className="h-3.5 w-24 rounded-md" />
            <Skeleton className="h-3.5 w-16 rounded-md" />
          </div>

          {/* 6 Conversation Rows */}
          <div className="flex-1 overflow-y-auto">
            <ConversationRowsSkeleton count={6} />
          </div>
        </div>

        {/* Right / End Active Chat Panel */}
        <div className="hidden md:flex flex-col min-h-0 bg-card border border-border rounded-xl overflow-hidden shadow-xs">
          {/* Conversation Header */}
          <div className="flex shrink-0 items-center justify-between p-3.5 border-b border-border">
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
          <div className="shrink-0 p-3 border-t border-border bg-card flex items-center gap-2">
            <Skeleton className="h-11 flex-1 rounded-lg" />
            <Skeleton className="h-11 w-11 rounded-lg shrink-0" />
          </div>
        </div>

        {/* 3rd Column Customer Profile Skeleton (xl+) */}
        <div className="hidden xl:flex flex-col min-h-0 bg-card border border-border rounded-xl overflow-hidden shadow-xs p-4 space-y-4">
          <div className="flex items-center gap-3 pb-3 border-b border-border">
            <Skeleton className="h-10 w-10 rounded-full shrink-0" />
            <div className="space-y-1.5 flex-1">
              <Skeleton className="h-4 w-28 rounded-md" />
              <Skeleton className="h-3 w-20 rounded-md" />
            </div>
          </div>
          <Skeleton className="h-20 w-full rounded-lg" />
          <Skeleton className="h-24 w-full rounded-lg" />
          <Skeleton className="h-28 w-full rounded-lg" />
        </div>
      </div>
    </div>
  );
}
export default ConversationsSkeleton;
