'use client';

import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { Virtuoso } from 'react-virtuoso';
import {
  AlertCircle,
  Bot,
  Loader2,
  MessageCircle,
  RefreshCw,
  Search,
  Send,
  UserPlus,
  Users,
  X,
} from 'lucide-react';
import {
  ChatMessage,
  ConversationCounts,
  ConversationDetail,
  ConversationStatusFilter,
  ConversationSummary,
  createCustomer,
  getConversationDetail,
  listConversationCounts,
  listConversations,
  releaseConversation,
  sendConversationMessage,
  takeoverConversation,
} from '@/lib/api';

import { TABS } from './types';
import { mergeConversation } from './utils/mergeConversation';
import { sortConversations } from './utils/sortConversations';
import { useConversationStream } from './hooks/useConversationStream';
import { ConversationRow } from './components/ConversationRow';
import { ChatHeader } from './components/ChatHeader';
import { ChatBubble } from './components/ChatBubble';
import { LoadingState } from './components/LoadingState';
import { EmptyState } from './components/EmptyState';
import { NewCustomerDialog } from './components/NewCustomerDialog';
import { isRtlText } from './utils/isRtlText';

const PAGE_SIZE = 20;

function formatMessageDate(dateStr: string | null): string {
  if (!dateStr) return 'Unknown Date';
  const date = new Date(dateStr);
  const today = new Date();
  const yesterday = new Date(today);
  yesterday.setDate(yesterday.getDate() - 1);

  if (date.toDateString() === today.toDateString()) return 'Today';
  if (date.toDateString() === yesterday.toDateString()) return 'Yesterday';

  return new Intl.DateTimeFormat('en-US', { day: 'numeric', month: 'short', year: 'numeric' }).format(date);
}

function toChatRole(lastMessageRole: ConversationSummary['lastMessageRole']): ChatMessage['role'] | null {
  if (!lastMessageRole) {
    return null;
  }
  if (lastMessageRole === 'CUSTOMER') {
    return 'CUSTOMER';
  }
  if (lastMessageRole === 'HUMAN') {
    return 'HUMAN';
  }
  return 'AI';
}

export default function CustomersPage() {
  const [activeStatus, setActiveStatus] = useState<ConversationStatusFilter>('REQUIRES_ATTENTION');
  const [conversations, setConversations] = useState<ConversationSummary[]>([]);
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const [detail, setDetail] = useState<ConversationDetail | null>(null);
  const [page, setPage] = useState(0);
  const [hasMore, setHasMore] = useState(false);
  const [isLoadingList, setIsLoadingList] = useState(true);
  const [isLoadingDetail, setIsLoadingDetail] = useState(false);
  const [isLoadingOlder, setIsLoadingOlder] = useState(false);
  const [isSending, setIsSending] = useState(false);
  const [draft, setDraft] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [isNewCustomerOpen, setIsNewCustomerOpen] = useState(false);
  const [searchQuery, setSearchQuery] = useState('');
  const [counts, setCounts] = useState<ConversationCounts | null>(null);
  const messagesContainerRef = useRef<HTMLDivElement | null>(null);

  const selectedConversation = useMemo(
    () => conversations.find((conversation) => conversation.id === selectedId) ?? detail?.summary ?? null,
    [conversations, detail, selectedId]
  );

  const filteredConversations = useMemo(() => {
    const query = searchQuery.trim().toLowerCase();
    if (!query) {
      return conversations;
    }
    return conversations.filter((conversation) => {
      const haystack = [
        conversation.customerName ?? '',
        conversation.customerPhone ?? '',
        conversation.lastMessage ?? '',
      ]
          .join(' ')
          .toLowerCase();
      return haystack.includes(query);
    });
  }, [conversations, searchQuery]);

  const loadCounts = useCallback(async () => {
    try {
      const response = await listConversationCounts();
      setCounts(response);
    } catch {
      // Silent failure: counts are decorative; do not surface a global error.
    }
  }, []);

  const loadConversations = useCallback(async (pageToLoad = 0) => {
    try {
      setIsLoadingList(true);
      setError(null);
      const response = await listConversations(activeStatus, pageToLoad, PAGE_SIZE);
      setConversations((current) => {
        if (pageToLoad === 0) {
          return response.content;
        }
        return sortConversations([...current, ...response.content]);
      });
      setPage(pageToLoad);
      setHasMore(!response.last);
    } catch {
      setError('Could not load conversations.');
    } finally {
      setIsLoadingList(false);
    }
  }, [activeStatus]);

  useEffect(() => {
    setConversations([]);
    setSelectedId(null);
    setDetail(null);
    setPage(0);
    setHasMore(false);
    setSearchQuery('');
    loadConversations(0);
  }, [activeStatus, loadConversations]);

  useEffect(() => {
    loadCounts();
  }, [loadCounts, activeStatus]);

  useEffect(() => {
    if (!selectedId && conversations.length > 0) {
      setSelectedId(conversations[0].id);
    }
  }, [conversations, selectedId]);

  useEffect(() => {
    if (isLoadingDetail) {
      return;
    }
    const container = messagesContainerRef.current;
    if (!container) {
      return;
    }
    container.scrollTop = container.scrollHeight;
  }, [detail?.summary.id, isLoadingDetail]);

  useEffect(() => {
    const container = messagesContainerRef.current;
    if (!container) {
      return;
    }
    const distanceFromBottom = container.scrollHeight - container.scrollTop - container.clientHeight;
    if (distanceFromBottom < 140) {
      container.scrollTop = container.scrollHeight;
    }
  }, [detail?.messages.length]);

  useEffect(() => {
    if (!selectedId) {
      setDetail(null);
      return;
    }

    const conversationId = selectedId;
    let cancelled = false;
    async function loadDetail() {
      try {
        setIsLoadingDetail(true);
        const response = await getConversationDetail(conversationId, null, 20, Date.now());
        if (!cancelled) {
          setDetail(response);
        }
      } catch {
        if (!cancelled) {
          setError('Could not load conversation history.');
        }
      } finally {
        if (!cancelled) {
          setIsLoadingDetail(false);
        }
      }
    }

    loadDetail();
    return () => {
      cancelled = true;
    };
  }, [selectedId]);

  const streamState = useConversationStream(useCallback((summary: ConversationSummary) => {
    setConversations((current) => mergeConversation(current, summary, activeStatus));
    setDetail((current) => {
      if (!current || current.summary.id !== summary.id) {
        return current;
      }

      const role = toChatRole(summary.lastMessageRole);
      const content = summary.lastMessage?.trim();
      if (!role || !content) {
        return { ...current, summary };
      }

      const alreadyExists = current.messages.some(
        (msg) => msg.role === role && msg.content === content
      );
      if (alreadyExists) {
        return { ...current, summary };
      }

      const cleanedMessages = current.messages.filter(
        (msg) => !msg.id?.startsWith('temp-') || (msg.role === role && msg.content === content)
      );

      return {
        ...current,
        summary,
        messages: [
          ...cleanedMessages,
          {
            id: `stream-${summary.id}-${summary.lastActivity}-${role}`,
            role,
            senderType: role === 'HUMAN' ? 'MERCHANT' : role,
            content,
            createdAt: summary.lastActivity,
          },
        ],
      };
    });
    loadCounts();
  }, [activeStatus, loadCounts]));

  const loadNextPage = useCallback(() => {
    if (!hasMore || isLoadingList) {
      return;
    }
    loadConversations(page + 1);
  }, [hasMore, isLoadingList, loadConversations, page]);

  const loadOlderMessages = useCallback(async () => {
    if (!selectedId || !detail?.nextCursor || isLoadingOlder) {
      return;
    }

    try {
      setIsLoadingOlder(true);
      const response = await getConversationDetail(selectedId, detail.nextCursor);
      setDetail((current) => {
        if (!current || current.summary.id !== selectedId) {
          return current;
        }
        return {
          summary: response.summary,
          messages: [...response.messages, ...current.messages],
          nextCursor: response.nextCursor,
        };
      });
    } finally {
      setIsLoadingOlder(false);
    }
  }, [detail?.nextCursor, isLoadingOlder, selectedId]);

  const handleMessagesScroll = useCallback((event: React.UIEvent<HTMLDivElement>) => {
    if (event.currentTarget.scrollTop < 48) {
      loadOlderMessages();
    }
  }, [loadOlderMessages]);

  const updateSummary = useCallback((summary: ConversationSummary) => {
    setConversations((current) => mergeConversation(current, summary, activeStatus));
    setDetail((current) => current ? { ...current, summary } : current);
  }, [activeStatus]);

  const handleTakeover = async () => {
    if (!selectedConversation) {
      return;
    }
    const summary = await takeoverConversation(selectedConversation.id);
    updateSummary(summary);
  };

  const handleRelease = async () => {
    if (!selectedConversation) {
      return;
    }
    const summary = await releaseConversation(selectedConversation.id);
    updateSummary(summary);
  };

  const handleCreateCustomer = async (payload: { name: string; phone: string }) => {
    const summary = await createCustomer(payload);
    setConversations((current) => mergeConversation(current, summary, activeStatus));
    setSelectedId(summary.id);
    setIsNewCustomerOpen(false);
    loadCounts();
  };

  const handleSend = async (event: React.FormEvent) => {
    event.preventDefault();
    if (!selectedConversation || !draft.trim()) {
      return;
    }

    const message = draft.trim();
    const optimisticId = `temp-${Date.now()}`;
    setDraft('');
    setIsSending(true);
    const optimisticMessage: ChatMessage = {
      id: optimisticId,
      role: 'HUMAN',
      senderType: 'MERCHANT',
      content: message,
      createdAt: new Date().toISOString(),
    };
    setDetail((current) => current ? { ...current, messages: [...current.messages, optimisticMessage] } : current);

    try {
      const summary = await sendConversationMessage(selectedConversation.id, message);
      updateSummary(summary);
      setDetail((current) => {
        if (!current) {
          return current;
        }
        return {
          ...current,
          messages: current.messages.filter((chatMessage) => chatMessage.id !== optimisticId),
        };
      });
    } catch {
      setDetail((current) => {
        if (!current) {
          return current;
        }
        return {
          ...current,
          messages: current.messages.filter((chatMessage) => chatMessage.id !== optimisticId),
        };
      });
      setError('Could not send the message.');
      setDraft(message);
    } finally {
      setIsSending(false);
    }
  };

  const handleDraftKeyDown = useCallback((event: React.KeyboardEvent<HTMLTextAreaElement>) => {
    if (event.key !== 'Enter' || event.shiftKey) {
      return;
    }
    event.preventDefault();
    if (isSending || !selectedConversation || !draft.trim()) {
      return;
    }
    event.currentTarget.form?.requestSubmit();
  }, [draft, isSending, selectedConversation]);

  return (
    <div className="flex h-[calc(100vh-4rem)] flex-col overflow-hidden bg-slate-50">
      <div className="border-b border-slate-200 bg-white px-4 py-4 sm:px-6">
        <div className="flex flex-col gap-4 xl:flex-row xl:items-center xl:justify-between">
          <div>
            <div className="flex items-center gap-2 text-sm font-semibold text-brand-700">
              <Users className="h-4 w-4" />
              Customer relationships
            </div>
            <h1 className="mt-1 text-2xl font-bold text-slate-950">Customers</h1>
            <p className="mt-1 text-sm text-slate-500">Supervise WhatsApp conversations and manage your customer base.</p>
          </div>
          <div className="flex flex-wrap items-center gap-2">
            <div className="flex flex-wrap items-center gap-2">
              {TABS.map((tab) => {
                const count = counts?.[tab.countKey];
                return (
                  <button
                    key={tab.value}
                    onClick={() => setActiveStatus(tab.value)}
                    className={`inline-flex items-center gap-2 rounded-lg border px-3 py-2 text-sm font-semibold transition-colors ${
                      activeStatus === tab.value
                        ? 'border-brand-200 bg-brand-50 text-brand-800'
                        : 'border-slate-200 bg-white text-slate-600 hover:border-slate-300 hover:text-slate-950'
                    }`}
                  >
                    <span className={`h-2 w-2 rounded-full ${tab.badgeClass}`} />
                    {tab.label}
                    {typeof count === 'number' && (
                      <span
                        className={`ml-1 inline-flex min-w-[1.25rem] items-center justify-center rounded-full px-1.5 text-[11px] font-bold ${
                          activeStatus === tab.value ? 'bg-brand-100 text-brand-800' : 'bg-slate-100 text-slate-600'
                        }`}
                      >
                        {count}
                      </span>
                    )}
                  </button>
                );
              })}
            </div>
            <div className="ml-auto flex items-center gap-2 sm:ml-2">
              <button
                onClick={() => loadConversations(0)}
                className="btn-premium px-3 py-2"
                title="Refresh conversations"
                aria-label="Refresh conversations"
              >
                <RefreshCw className={`h-4 w-4 ${isLoadingList ? 'animate-spin' : ''}`} />
              </button>
              <button onClick={() => setIsNewCustomerOpen(true)} className="btn-brand px-3 py-2">
                <UserPlus className="h-4 w-4" />
                New Customer
              </button>
            </div>
          </div>
        </div>
        <div className="mt-3 flex items-center gap-2 text-xs font-semibold text-slate-500">
          <span className={`h-2 w-2 rounded-full ${streamState === 'live' ? 'bg-emerald-500' : streamState === 'connecting' ? 'bg-amber-500' : 'bg-red-500'}`} />
          {streamState === 'live' ? 'Live' : streamState === 'connecting' ? 'Connecting' : 'Reconnecting'}
        </div>
      </div>

      {error && (
        <div className="mx-4 mt-4 flex items-center gap-3 rounded-lg border border-red-200 bg-red-50 px-4 py-3 text-sm font-semibold text-red-700 sm:mx-6">
          <AlertCircle className="h-4 w-4 shrink-0" />
          <span className="flex-1">{error}</span>
          <button onClick={() => setError(null)} className="text-red-500 hover:text-red-700">
            Dismiss
          </button>
        </div>
      )}

      {isNewCustomerOpen && (
        <NewCustomerDialog
          onClose={() => setIsNewCustomerOpen(false)}
          onSubmit={handleCreateCustomer}
        />
      )}

      <div className="grid min-h-0 flex-1 grid-cols-1 border-t border-slate-200 lg:grid-cols-[380px_1fr]">
        <aside className="flex min-h-0 flex-col border-r border-slate-200 bg-white">
          <div className="flex items-center justify-between gap-2 border-b border-slate-200 px-4 py-3">
            <div className="text-sm font-bold text-slate-950">{TABS.find((tab) => tab.value === activeStatus)?.label}</div>
            <div className="rounded-full bg-slate-100 px-2.5 py-1 text-xs font-bold text-slate-600">
              {filteredConversations.length}
              {searchQuery && ` / ${conversations.length}`}
            </div>
          </div>

          <div className="border-b border-slate-200 px-3 py-2">
            <label className="relative block">
              <span className="sr-only">Search conversations</span>
              <Search className="pointer-events-none absolute left-3 top-1/2 h-4 w-4 -translate-y-1/2 text-slate-400" />
              <input
                type="search"
                value={searchQuery}
                onChange={(event) => setSearchQuery(event.target.value)}
                placeholder="Search by name, phone, or message"
                className="w-full rounded-lg border border-slate-200 bg-slate-50 py-2 pl-9 pr-9 text-sm text-slate-950 placeholder:text-slate-400 focus:border-brand-300 focus:bg-white focus:outline-none focus:ring-2 focus:ring-brand-100"
              />
              {searchQuery && (
                <button
                  type="button"
                  onClick={() => setSearchQuery('')}
                  className="absolute right-2 top-1/2 -translate-y-1/2 rounded p-1 text-slate-400 hover:bg-slate-100 hover:text-slate-600"
                  aria-label="Clear search"
                >
                  <X className="h-3.5 w-3.5" />
                </button>
              )}
            </label>
          </div>

          <div className="min-h-0 flex-1">
            {isLoadingList && conversations.length === 0 ? (
              <LoadingState label="Loading conversations..." />
            ) : filteredConversations.length === 0 ? (
              searchQuery ? (
                <div className="flex h-full items-center justify-center px-6 py-10 text-center text-sm font-semibold text-slate-500">
                  No conversation matches &ldquo;{searchQuery}&rdquo;.
                </div>
              ) : (
                <EmptyState />
              )
            ) : (
              <Virtuoso
                data={filteredConversations}
                style={{ height: '100%' }}
                endReached={searchQuery ? undefined : loadNextPage}
                computeItemKey={(_, conversation) => conversation.id}
                itemContent={(_, conversation) => (
                  <ConversationRow
                    conversation={conversation}
                    isSelected={conversation.id === selectedId}
                    onSelect={() => setSelectedId(conversation.id)}
                  />
                )}
                components={{
                  Footer: () => hasMore && !searchQuery ? (
                    <div className="flex justify-center py-4">
                      <Loader2 className="h-5 w-5 animate-spin text-slate-400" />
                    </div>
                  ) : null,
                }}
              />
            )}
          </div>
        </aside>

        <section className="flex min-h-0 flex-col bg-slate-50">
          {!selectedConversation ? (
            <div className="flex flex-1 items-center justify-center p-6">
              <div className="text-center">
                <MessageCircle className="mx-auto h-10 w-10 text-slate-300" />
                <p className="mt-3 text-sm font-semibold text-slate-500">No conversation selected</p>
              </div>
            </div>
          ) : (
            <>
              <ChatHeader
                conversation={selectedConversation}
                onTakeover={handleTakeover}
                onRelease={handleRelease}
              />

              <div
                ref={messagesContainerRef}
                onScroll={handleMessagesScroll}
                className="custom-scrollbar whatsapp-chat-bg min-h-0 flex-1 overflow-y-auto px-3 py-4 sm:px-5"
              >
                {isLoadingDetail ? (
                  <LoadingState label="Loading history..." />
                ) : (
                  <div className="mx-auto flex max-w-4xl flex-col gap-3">
                    {isLoadingOlder && (
                      <div className="flex justify-center py-2">
                        <Loader2 className="h-4 w-4 animate-spin text-slate-400" />
                      </div>
                    )}
                    {(detail?.messages ?? []).map((message, index) => {
                      const prevMessage = index > 0 ? (detail?.messages ?? [])[index - 1] : null;
                      const prevDateStr = prevMessage ? formatMessageDate(prevMessage.createdAt) : null;
                      const currDateStr = formatMessageDate(message.createdAt);

                      const showSeparator = prevDateStr !== currDateStr;

                      return (
                        <React.Fragment key={message.id || `${message.createdAt}-${message.role}-${index}`}>
                          {showSeparator && (
                            <div className="my-4 flex justify-center">
                              <div className="rounded-full bg-white/85 px-3 py-1 text-[11px] font-semibold text-slate-500 shadow-sm ring-1 ring-slate-200/70 backdrop-blur">
                                {currDateStr}
                              </div>
                            </div>
                          )}
                          <ChatBubble message={message} />
                        </React.Fragment>
                      );
                    })}
                    {detail?.messages.length === 0 && (
                      <div className="rounded-lg border border-slate-200 bg-white p-6 text-center text-sm font-semibold text-slate-500">
                        History will appear here as messages are processed.
                      </div>
                    )}
                  </div>
                )}
              </div>

              {selectedConversation.status === 'HUMAN_TAKEN' ? (
                <form onSubmit={handleSend} className="border-t border-slate-200 bg-slate-100 px-3 py-3 sm:px-4">
                  <div className="mx-auto flex max-w-4xl items-end gap-2 rounded-2xl border border-slate-200 bg-white px-2 py-2 shadow-sm">
                    <textarea
                      dir={isRtlText(draft) ? 'rtl' : 'ltr'}
                      value={draft}
                      onChange={(event) => setDraft(event.target.value)}
                      onKeyDown={handleDraftKeyDown}
                      rows={2}
                      className="max-h-40 min-h-[44px] flex-1 resize-none border-0 bg-transparent px-2 py-2 text-[15px] leading-6 text-slate-900 placeholder:text-slate-400 focus:outline-none"
                      placeholder="Type a message"
                    />
                    <button
                      disabled={isSending || !draft.trim()}
                      className="inline-flex h-11 w-11 items-center justify-center rounded-full bg-emerald-600 text-white shadow-sm transition-colors hover:bg-emerald-700 disabled:cursor-not-allowed disabled:bg-emerald-300"
                    >
                      {isSending ? <Loader2 className="h-5 w-5 animate-spin" /> : <Send className="h-5 w-5" />}
                    </button>
                  </div>
                </form>
              ) : (
                <div className="border-t border-slate-200 bg-white px-4 py-3">
                  <div className="mx-auto flex max-w-4xl items-center gap-2 text-sm font-semibold text-slate-500">
                    <Bot className="h-4 w-4" />
                    AI is handling this conversation. Use &ldquo;Take Over&rdquo; in the header to reply manually.
                  </div>
                </div>
              )}
            </>
          )}
        </section>
      </div>
    </div>
  );
}
