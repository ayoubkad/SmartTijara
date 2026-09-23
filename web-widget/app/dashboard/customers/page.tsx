'use client';

import React, { useCallback, useDeferredValue, useEffect, useMemo, useRef, useState, useReducer } from 'react';
import { useQueryClient } from '@tanstack/react-query';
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
  updateCustomer,
  deleteCustomer,
  getConversationDetail,
  listConversationCounts,
  listConversations,
  releaseConversation,
  resolveConversation,
  sendConversationMessage,
  takeoverConversation,
} from '@/lib/api';

import { TABS } from './types';
import { conversationIdKey } from './utils/conversationIdKey';
import { mergeConversation, mergeConversationLists } from './utils/mergeConversation';
import { sortConversations } from './utils/sortConversations';
import { useConversationStream } from './hooks/useConversationStream';
import { ConversationRow } from './components/ConversationRow';
import { CustomerHeader } from './components/CustomerHeader';
import { CustomerContextDialog } from './components/CustomerContextDialog';
import styles from './customers.module.css';
import { ChatBubble } from './components/ChatBubble';
import { LoadingState } from './components/LoadingState';
import { EmptyState } from './components/EmptyState';
import { NewCustomerDialog } from './components/NewCustomerDialog';
import { EditCustomerDialog } from './components/EditCustomerDialog';
import { ConfirmDeleteDialog } from './components/ConfirmDeleteDialog';
import { isRtlText } from './utils/isRtlText';
import { normalizePhone } from '@/lib/phone';
import { Select } from '@/components/ui/commerce';

const PAGE_SIZE = 20;
const MAX_MESSAGES_IN_MEMORY = 200;
const UNKNOWN_MESSAGE_TIMESTAMP = Number.POSITIVE_INFINITY;

function coerceConversationStatusFilter(value: string | null): ConversationStatusFilter | null {
  return TABS.some((tab) => tab.value === value)
      ? value as ConversationStatusFilter
      : null;
}

function coerceConversationFilter(value: string | null): ConversationStatusFilter | null {
  const normalized = value?.trim().toLowerCase();
  if (!normalized) {
    return null;
  }

  const aliases: Record<string, ConversationStatusFilter> = {
    ai_handling: 'AI_HANDLING',
    all: 'ALL',
    hot_lead: 'HOT_LEAD',
    hot_leads: 'HOT_LEAD',
    human_taken: 'HUMAN_TAKEN',
    requires_attention: 'REQUIRES_ATTENTION',
    resolved: 'RESOLVED',
  };

  return aliases[normalized] ?? coerceConversationStatusFilter(value);
}

function readStatusFromQuery(): ConversationStatusFilter | null {
  const searchParams = new URLSearchParams(window.location.search);
  return coerceConversationStatusFilter(searchParams.get('status'))
      ?? coerceConversationFilter(searchParams.get('filter'));
}

function getMessageTimestamp(createdAt: string | null | undefined): number {
  if (!createdAt) {
    return UNKNOWN_MESSAGE_TIMESTAMP;
  }

  const timestamp = new Date(createdAt).getTime();
  return Number.isFinite(timestamp) ? timestamp : UNKNOWN_MESSAGE_TIMESTAMP;
}

function findOldestMessageId(messagesMap: Map<string, ChatMessage>): string | null {
  let oldestId: string | null = null;
  let oldestTimestamp = UNKNOWN_MESSAGE_TIMESTAMP;

  for (const [id, message] of messagesMap.entries()) {
    const timestamp = getMessageTimestamp(message.createdAt);
    if (timestamp < oldestTimestamp) {
      oldestTimestamp = timestamp;
      oldestId = id;
    }
  }

  if (oldestId) {
    return oldestId;
  }

  const firstKey = messagesMap.keys().next().value;
  return typeof firstKey === 'string' ? firstKey : null;
}

function enforceMessagesCap(messagesMap: Map<string, ChatMessage>): void {
  while (messagesMap.size > MAX_MESSAGES_IN_MEMORY) {
    const oldestId = findOldestMessageId(messagesMap);
    if (!oldestId) {
      return;
    }
    messagesMap.delete(oldestId);
  }
}

function formatMessageDate(dateStr: string | null): string {
  if (!dateStr) return 'Unknown Date';
  const date = new Date(dateStr);
  const today = new Date();
  const yesterday = new Date(today);
  yesterday.setDate(yesterday.getDate() - 1);

  if (date.toDateString() === today.toDateString()) return 'Aujourd’hui';
  if (date.toDateString() === yesterday.toDateString()) return 'Hier';

  return new Intl.DateTimeFormat('fr-FR', { day: 'numeric', month: 'short', year: 'numeric' }).format(date);
}

function toChatRole(lastMessageRole: ConversationSummary['lastMessageRole'] | string | null | undefined): ChatMessage['role'] {
  if (!lastMessageRole) {
    return 'AI';
  }
  const normalizedRole = lastMessageRole.trim().toUpperCase();
  if (normalizedRole === 'CUSTOMER' || normalizedRole === 'USER') {
    return 'CUSTOMER';
  }
  if (normalizedRole === 'HUMAN' || normalizedRole === 'MERCHANT' || normalizedRole === 'SELLER') {
    return 'HUMAN';
  }
  return 'AI';
}

function normalizeMessageContent(content: string | undefined | null): string {
  return (content ?? '')
    .normalize('NFKC')
    .replace(/[\u200B-\u200D\uFEFF]/g, '')
    .trim()
    .replace(/\s+/g, ' ')
    .toLocaleLowerCase();
}

function isValidClientSideCorrelationId(value: string | null | undefined): value is string {
  return Boolean(value && value !== 'null');
}


type MessagesAction =
    | { type: 'INITIALIZE'; messages: ChatMessage[] }
    | { type: 'SET_MESSAGES'; messages: ChatMessage[] }
    | { type: 'UPSERT'; message: ChatMessage; conversationId: string }
    | { type: 'OPTIMISTIC_ADD'; message: ChatMessage }
    | { type: 'OPTIMISTIC_REMOVE'; id: string }
    | { type: 'CLEAR' };

function messagesReducer(state: Map<string, ChatMessage>, action: MessagesAction): Map<string, ChatMessage> {
  switch (action.type) {
    case 'INITIALIZE': {
      const newMap = new Map<string, ChatMessage>();
      action.messages.forEach((msg, idx) => {
        const id = msg.id || `msg-init-${idx}-${msg.createdAt || Date.now()}`;
        newMap.set(id, { ...msg, id });
      });
      return newMap;
    }
    case 'SET_MESSAGES': {
      const newMap = new Map(state);
      action.messages.forEach((msg, idx) => {
        const id = msg.id || `msg-page-${idx}-${msg.createdAt || Date.now()}`;
        newMap.set(id, { ...msg, id });
      });
      return newMap;
    }
    case 'UPSERT': {
      const { message } = action;
      if (!message.id) return state;
      if (state.has(message.id)) return state;

      const newMap = new Map(state);

      // O(1) Exact ID replacement via clientSideCorrelationId
      if (isValidClientSideCorrelationId(message.clientSideCorrelationId) && newMap.has(message.clientSideCorrelationId)) {
        newMap.delete(message.clientSideCorrelationId);
      } else {
        // Fallback cleanup
        const content = normalizeMessageContent(message.content);
        for (const [id, msg] of newMap.entries()) {
          if ((id.startsWith('temp-') || id.startsWith('stream-')) &&
              normalizeMessageContent(msg.content) === content) {
            newMap.delete(id);
            break;
          }
        }
      }

      newMap.set(message.id, {
        ...message,
        senderType: message.role === 'HUMAN' ? 'MERCHANT' : message.role,
      });

      enforceMessagesCap(newMap);

      return newMap;
    }
    case 'OPTIMISTIC_ADD': {
      if (!action.message.id) return state;
      const newMap = new Map(state);
      newMap.set(action.message.id, action.message);
      return newMap;
    }
    case 'OPTIMISTIC_REMOVE': {
      if (!state.has(action.id)) return state;
      const newMap = new Map(state);
      newMap.delete(action.id);
      return newMap;
    }
    case 'CLEAR':
      return new Map();
    default:
      return state;
  }
}

export default function CustomersPage() {
  const queryClient = useQueryClient();

  const [activeStatus, setActiveStatus] = useState<ConversationStatusFilter>('ALL');
  const activeStatusRef = useRef(activeStatus);

  useEffect(() => {
    const statusFromUrl = readStatusFromQuery();
    if (statusFromUrl) {
      setActiveStatus(statusFromUrl);
    }
  }, []);

  useEffect(() => {
    activeStatusRef.current = activeStatus;
  }, [activeStatus]);

  const [conversations, setConversations] = useState<ConversationSummary[]>([]);
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const [detail, setDetail] = useState<ConversationDetail | null>(null);
  const [messagesMap, dispatchMessages] = useReducer(messagesReducer, new Map<string, ChatMessage>());

  const messages = useMemo(() => {
    return Array.from(messagesMap.values())
        .map((message, index) => ({ message, index }))
        .sort((a, b) => {
          const timestampA = getMessageTimestamp(a.message.createdAt);
          const timestampB = getMessageTimestamp(b.message.createdAt);

          if (timestampA !== timestampB) {
            return timestampA < timestampB ? -1 : 1;
          }

          const idComparison = (a.message.id ?? '').localeCompare(b.message.id ?? '');
          return idComparison !== 0 ? idComparison : a.index - b.index;
        })
        .map(({ message }) => message);
  }, [messagesMap]);
  const [page, setPage] = useState(0);
  const [hasMore, setHasMore] = useState(false);
  const [isLoadingList, setIsLoadingList] = useState(true);
  const [isLoadingDetail, setIsLoadingDetail] = useState(false);
  const [isLoadingOlder, setIsLoadingOlder] = useState(false);
  const [isSending, setIsSending] = useState(false);
  const [draft, setDraft] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [isNewCustomerOpen, setIsNewCustomerOpen] = useState(false);
  const [isEditCustomerOpen, setIsEditCustomerOpen] = useState(false);
  const [isDeleteConfirmOpen, setIsDeleteConfirmOpen] = useState(false);
  const [activeCustomerContext, setActiveCustomerContext] = useState<ConversationSummary | null>(null);
  const [searchQuery, setSearchQuery] = useState('');
  const deferredSearchQuery = useDeferredValue(searchQuery);
  const [isContextOpen, setIsContextOpen] = useState(false);
  const [mobileView, setMobileView] = useState<'list' | 'conversation'>('list');
  const [isConversationActionPending, setIsConversationActionPending] = useState(false);
  const [counts, setCounts] = useState<ConversationCounts | null>(null);
  const messagesContainerRef = useRef<HTMLDivElement | null>(null);
  const deletedConversationIds = useRef<Set<string>>(new Set());
  const seenStreamMessageKeys = useRef<Map<string, Set<string>>>(new Map());

  const selectedConversation = useMemo(() => {
    if (!selectedId) return null;
    const inList = conversations.find((c) => conversationIdKey(c.id) === conversationIdKey(selectedId));
    if (inList) return inList;

    if (detail && conversationIdKey(detail.summary.id) === conversationIdKey(selectedId)) {
      return detail.summary;
    }
    return null;
  }, [conversations, detail, selectedId]);

  const filteredConversations = useMemo(() => {
    const query = deferredSearchQuery.trim().toLowerCase();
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
  }, [conversations, deferredSearchQuery]);

  const loadCounts = useCallback(async () => {
    try {
      const response = await listConversationCounts();
      setCounts(response);
    } catch {
      // Silent failure
    }
  }, []);

  const loadConversations = useCallback(async (pageToLoad = 0) => {
    try {
      setIsLoadingList(true);
      setError(null);
      const response = await listConversations(activeStatus, pageToLoad, PAGE_SIZE);
      setConversations((current) => {
        if (pageToLoad === 0) {
          return mergeConversationLists(response.content, current, activeStatus);
        }

        // For subsequent pages, also ensure no duplicates are introduced
        const seenIds = new Set(current.map((c) => conversationIdKey(c.id)));
        const seenPhones = new Set(
            current.map((c) => normalizePhone(c.customerPhone)).filter(Boolean) as string[]
        );

        const newItems = response.content.filter((c) => {
          const id = conversationIdKey(c.id);
          const phone = normalizePhone(c.customerPhone);
          return !seenIds.has(id) && !(phone && seenPhones.has(phone));
        });

        return sortConversations([...current, ...newItems]);
      });
      setPage(pageToLoad);
      setHasMore(!response.last);
    } catch {
      setError('Impossible de charger les conversations. Actualisez la liste pour réessayer.');
    } finally {
      setIsLoadingList(false);
    }
  }, [activeStatus]);

  useEffect(() => {
    setConversations([]);
    setSelectedId(null);
    setDetail(null);
    setMobileView('list');
    setIsContextOpen(false);
    setPage(0);
    setHasMore(false);
    setSearchQuery('');
    void loadConversations(0);
  }, [activeStatus, loadConversations]);

  useEffect(() => {
    void loadCounts();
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
  }, [messages.length]);

  useEffect(() => {
    dispatchMessages({ type: 'CLEAR' }); // FIX[9]: vider l'état avant tout changement de conversation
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
          dispatchMessages({ type: 'INITIALIZE', messages: response.messages });
        }
      } catch {
        if (!cancelled) {
          setError('Impossible de charger l’historique. Réessayez.');
        }
      } finally {
        if (!cancelled) {
          setIsLoadingDetail(false);
        }
      }
    }

    void loadDetail();
    return () => {
      cancelled = true;
    };
  }, [selectedId]);

  const streamState = useConversationStream({
    onConversation: useCallback((incomingSummary: ConversationSummary) => {
      const convKey = conversationIdKey(incomingSummary.id);
      if (deletedConversationIds.current.has(convKey)) {
        return;
      }
      setConversations((current) => mergeConversation(current, incomingSummary, activeStatusRef.current));
      setDetail((prev) => {
        if (!prev || conversationIdKey(prev.summary.id) !== convKey) return prev;
        return { ...prev, summary: incomingSummary };
      });
      void loadCounts();
      void queryClient.invalidateQueries({ queryKey: ['customer-orders'] });
    }, [loadCounts, queryClient]),

    onMessage: useCallback((conversationId: string, message: ChatMessage) => {
      const convKey = conversationIdKey(conversationId);

      setDetail((prev) => {
        if (!prev || conversationIdKey(prev.summary.id) !== convKey) return prev;

        const role = message.role;
        const content = message.content?.trim() ?? '';
        if (!role || !content) return prev;

        dispatchMessages({ type: 'UPSERT', message, conversationId });
        return prev;
      });
      void queryClient.invalidateQueries({ queryKey: ['customer-orders'] });
    }, [queryClient])
  });

  const loadNextPage = useCallback(() => {
    if (!hasMore || isLoadingList) {
      return;
    }
    void loadConversations(page + 1);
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
          messages: [],
          nextCursor: response.nextCursor
        };
      });
      dispatchMessages({ type: 'SET_MESSAGES', messages: response.messages });
    } catch {
      setError('Impossible de charger les messages précédents.');
    } finally {
      setIsLoadingOlder(false);
    }
  }, [detail?.nextCursor, isLoadingOlder, selectedId]);

  const handleMessagesScroll = useCallback((event: React.UIEvent<HTMLDivElement>) => {
    if (event.currentTarget.scrollTop < 48) {
      void loadOlderMessages();
    }
  }, [loadOlderMessages]);

  const updateSummary = useCallback((summary: ConversationSummary) => {
    setConversations((current) => mergeConversation(current, summary, activeStatus));
    setDetail((current) => current ? { ...current, summary } : current);
  }, [activeStatus]);

  const handleTakeover = useCallback(async () => {
    if (!selectedConversation || isConversationActionPending) {
      return;
    }
    try {
      setIsConversationActionPending(true);
      const summary = await takeoverConversation(selectedConversation.id);
      updateSummary(summary);
    } catch {
      setError('Impossible de prendre en charge cette conversation.');
    } finally {
      setIsConversationActionPending(false);
    }
  }, [selectedConversation, isConversationActionPending, updateSummary]);

  const handleRelease = useCallback(async () => {
    if (!selectedConversation || isConversationActionPending) {
      return;
    }
    try {
      setIsConversationActionPending(true);
      const summary = await releaseConversation(selectedConversation.id);
      updateSummary(summary);
      await loadCounts();
    } catch {
      setError('Impossible de rendre cette conversation à l’agent IA.');
    } finally {
      setIsConversationActionPending(false);
    }
  }, [selectedConversation, isConversationActionPending, updateSummary, loadCounts]);

  const handleResolve = useCallback(async () => {
    if (!selectedConversation || isConversationActionPending) {
      return;
    }
    try {
      setIsConversationActionPending(true);
      const summary = await resolveConversation(selectedConversation.id);
      updateSummary(summary);
      await loadCounts();
    } catch {
      setError('Impossible de résoudre cette conversation.');
    } finally {
      setIsConversationActionPending(false);
    }
  }, [selectedConversation, isConversationActionPending, updateSummary, loadCounts]);

  const handleCreateCustomer = async (payload: { name?: string | null; phone: string }) => {
    const summary = await createCustomer({ name: payload.name || null, phone: payload.phone });
    setConversations((current) => mergeConversation(current, summary, activeStatus));
    setSelectedId(summary.id);
    setIsNewCustomerOpen(false);
    await loadCounts();
  };

  const handleUpdateCustomer = async (payload: { name?: string | null; phone: string }) => {
    if (!activeCustomerContext) return;
    try {
      const summary = await updateCustomer(activeCustomerContext.id, { name: payload.name || null, phone: payload.phone });
      setConversations((current) => mergeConversation(current, summary, activeStatus));
      if (conversationIdKey(selectedId) === conversationIdKey(summary.id)) {
        setDetail((current) => current ? { ...current, summary } : null);
      }
      setIsEditCustomerOpen(false);
      await loadCounts();
    } catch (e) {
      throw e;
    }
  };

  const handleDeleteCustomer = async () => {
    if (!activeCustomerContext) return;
    try {
      await deleteCustomer(activeCustomerContext.id);
      const convKey = conversationIdKey(activeCustomerContext.id);
      deletedConversationIds.current.add(convKey);
      seenStreamMessageKeys.current.delete(convKey);
      setConversations((current) => current.filter(
          (c) => conversationIdKey(c.id) !== convKey
      ));
      if (conversationIdKey(selectedId) === convKey) {
        setSelectedId(null);
        setDetail(null);
      }
      setIsDeleteConfirmOpen(false);
      await loadCounts();
    } catch (e) {
      throw e;
    }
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

    dispatchMessages({ type: 'OPTIMISTIC_ADD', message: optimisticMessage });

    try {
      const summary = await sendConversationMessage(selectedConversation.id, message, optimisticId);
      updateSummary(summary);

      if (summary.lastMessageId) {
        dispatchMessages({
          type: 'UPSERT',
          message: {
            id: summary.lastMessageId,
            role: toChatRole(summary.lastMessageRole),
            senderType: 'MERCHANT',
            content: summary.lastMessage ?? '',
            createdAt: summary.lastActivity ?? new Date().toISOString()
          },
          conversationId: selectedConversation.id
        });
      }
      // Remove optimistic message if official one was added or returned
      dispatchMessages({ type: 'OPTIMISTIC_REMOVE', id: optimisticId });
    } catch {
      dispatchMessages({ type: 'OPTIMISTIC_REMOVE', id: optimisticId });
      setError('Envoi impossible. Votre message a été conservé.');
      setDraft(message);
    } finally {
      setIsSending(false);
    }
  };

  const handleSelectCustomer = useCallback((conversation: ConversationSummary) => {
    setMobileView('conversation');
    setIsContextOpen(false);
    if (conversationIdKey(selectedId) !== conversationIdKey(conversation.id)) {
      dispatchMessages({ type: 'CLEAR' });
      setSelectedId(conversation.id);
    }
  }, [selectedId]);

  const handleEditCustomer = useCallback((conversation: ConversationSummary) => {
    setActiveCustomerContext(conversation);
    setIsEditCustomerOpen(true);
  }, []);

  const handleDeleteCustomerPrompt = useCallback((conversation: ConversationSummary) => {
    setActiveCustomerContext(conversation);
    setIsDeleteConfirmOpen(true);
  }, []);

  const handleEditSelectedCustomer = useCallback(() => {
    if (selectedConversation) handleEditCustomer(selectedConversation);
  }, [selectedConversation, handleEditCustomer]);

  const handleDeleteSelectedCustomer = useCallback(() => {
    if (selectedConversation) handleDeleteCustomerPrompt(selectedConversation);
  }, [selectedConversation, handleDeleteCustomerPrompt]);

  const showContext = useCallback(() => setIsContextOpen(true), []);
  const hideContext = useCallback(() => setIsContextOpen(false), []);
  const showCustomerList = useCallback(() => {
    setMobileView('list');
    setIsContextOpen(false);
  }, []);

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
      <div className={`flex h-[calc(100dvh-var(--shell-header-height))] flex-col overflow-hidden bg-muted`}>
        <div className="flex shrink-0 items-center justify-between gap-3 border-b border-border bg-white px-4 py-3">
          <div className="flex min-w-0 items-center gap-3">
            <Users className="h-5 w-5 shrink-0 text-primaire" />
            <h1 className="truncate text-lg font-semibold tracking-tight text-foreground">Conversations</h1>
            <span className="flex shrink-0 items-center gap-1.5 text-xs text-muted-foreground" role="status" aria-live="polite">
              <span className={`h-1.5 w-1.5 rounded-full ${streamState === 'live' ? 'bg-success/100' : streamState === 'connecting' ? 'bg-warning/100' : 'bg-destructive/100'}`} />
              {streamState === 'live' ? 'En direct' : streamState === 'connecting' ? 'Connexion…' : 'Reconnexion…'}
            </span>
          </div>
          <button onClick={() => setIsNewCustomerOpen(true)} className="inline-flex shrink-0 items-center gap-2 rounded-lg px-2 py-2 text-sm font-semibold text-primaire hover:bg-muted" aria-label="Nouveau client">
            <UserPlus className="h-4 w-4" /><span className="hidden sm:inline">Nouveau client</span>
          </button>
        </div>

        {error && (
            <div className="mx-4 mt-4 flex items-center gap-3 rounded-lg border border-destructive/20 bg-destructive/10 px-4 py-3 text-sm font-semibold text-destructive sm:mx-6" role="alert">
              <AlertCircle className="h-4 w-4 shrink-0" />
              <span className="flex-1">{error}</span>
              <button onClick={() => setError(null)} className="text-red-500 hover:text-destructive">
                Fermer
              </button>
            </div>
        )}

        {isNewCustomerOpen && (
            <NewCustomerDialog
                onClose={() => setIsNewCustomerOpen(false)}
                onSubmit={handleCreateCustomer}
            />
        )}

        {isEditCustomerOpen && activeCustomerContext && (
            <EditCustomerDialog
                initialName={activeCustomerContext.customerName}
                initialPhone={activeCustomerContext.customerPhone}
                onClose={() => setIsEditCustomerOpen(false)}
                onSubmit={handleUpdateCustomer}
            />
        )}

        {isDeleteConfirmOpen && activeCustomerContext && (
            <ConfirmDeleteDialog
                customerName={activeCustomerContext.customerName}
                customerPhone={activeCustomerContext.customerPhone}
                onClose={() => setIsDeleteConfirmOpen(false)}
                onConfirm={handleDeleteCustomer}
            />
        )}

        <div className={`${styles.columns} min-h-0 flex-1`}>
          <aside className={`${mobileView === 'conversation' ? 'hidden lg:flex' : 'flex'} min-h-0 flex-col border-r border-border bg-white`}>
            <div className="flex items-center gap-2 px-4 pb-1 pt-3">
              <Select
                id="conversation-filter"
                value={activeStatus}
                onValueChange={setActiveStatus}
                ariaLabel="Filtrer les conversations"
                className="min-w-0 flex-1"
                options={TABS.map((tab) => ({
                  value: tab.value,
                  label: `${tab.label}${typeof counts?.[tab.countKey] === 'number' ? ` (${counts[tab.countKey]})` : ''}`,
                }))}
              />
              <button type="button" onClick={() => void loadConversations(0)} className="rounded-lg p-2 text-muted-foreground hover:bg-muted" aria-label="Actualiser les conversations"><RefreshCw className={`h-4 w-4 ${isLoadingList ? 'animate-spin' : ''}`} /></button>
            </div>

            <div className="px-4 pb-3 pt-2">
              <label className="relative block">
                <span className="sr-only">Rechercher dans les conversations</span>
                <Search className="pointer-events-none absolute left-3 top-1/2 h-4 w-4 -translate-y-1/2 text-muted-foreground" />
                <input
                    type="search"
                    value={searchQuery}
                    onChange={(event) => setSearchQuery(event.target.value)}
                    placeholder="Rechercher un client…"
                    className="w-full rounded-lg border border-border bg-muted py-2 pl-9 pr-9 text-sm text-foreground placeholder:text-muted-foreground focus:border-brand-300 focus:bg-white focus:outline-none focus:ring-2 focus:ring-brand-100"
                />
                {searchQuery && (
                    <button
                        type="button"
                        onClick={() => setSearchQuery('')}
                        className="absolute right-2 top-1/2 -translate-y-1/2 rounded p-1 text-muted-foreground hover:bg-muted hover:text-muted-foreground"
                        aria-label="Effacer la recherche"
                    >
                      <X className="h-3.5 w-3.5" />
                    </button>
                )}
              </label>
            </div>

            <div className="min-h-0 flex-1">
              {isLoadingList && conversations.length === 0 ? (
                  <LoadingState label="Chargement des conversations…" />
              ) : filteredConversations.length === 0 ? (
                  searchQuery ? (
                      <div className="flex h-full items-center justify-center px-6 py-10 text-center text-sm font-semibold text-muted-foreground">
                        Aucun résultat pour &ldquo;{searchQuery}&rdquo;.
                      </div>
                  ) : (
                      <EmptyState />
                  )
              ) : (
                  <Virtuoso
                      data={filteredConversations}
                      style={{ height: '100%' }}
                      endReached={searchQuery ? undefined : loadNextPage}
                      computeItemKey={(_, conversation) => conversationIdKey(conversation.id)}
                      itemContent={(_, conversation) => (
                          <ConversationRow
                              conversation={conversation}
                              isSelected={conversationIdKey(conversation.id) === conversationIdKey(selectedId)}
                              onSelect={handleSelectCustomer}
                              onEditCustomer={handleEditCustomer}
                              onDeleteCustomer={handleDeleteCustomerPrompt}
                          />
                      )}
                      components={{
                        Footer: () => hasMore && !searchQuery ? (
                            <div className="flex justify-center py-4">
                              <Loader2 className="h-5 w-5 animate-spin text-muted-foreground" />
                            </div>
                        ) : null,
                      }}
                  />
              )}
            </div>
          </aside>

          <section aria-label="Conversation active" className={`${mobileView === 'list' ? 'hidden lg:flex' : 'flex'} min-h-0 min-w-0 flex-col bg-muted`}>
            {!selectedConversation ? (
                <div className="flex flex-1 items-center justify-center p-6">
                  <div className="text-center">
                    <MessageCircle className="mx-auto h-10 w-10 text-slate-300" />
                    <p className="mt-3 text-sm font-semibold text-muted-foreground">Sélectionnez une conversation</p>
                  </div>
                </div>
            ) : (
                <>
                  <CustomerHeader
                      conversation={selectedConversation}
                      onTakeover={handleTakeover}
                      onRelease={handleRelease}
                      onResolve={handleResolve}
                      onBack={showCustomerList}
                      onShowContext={showContext}
                      isUpdating={isConversationActionPending}
                  />

                  <div
                      ref={messagesContainerRef}
                      onScroll={handleMessagesScroll}
                      className="custom-scrollbar min-h-0 flex-1 overflow-y-auto bg-muted px-4 py-5 sm:px-6"
                  >
                    {isLoadingDetail ? (
                        <LoadingState label="Chargement de l’historique…" />
                    ) : (
                        <div className="mx-auto flex max-w-4xl flex-col gap-3">
                          {isLoadingOlder && (
                              <div className="flex justify-center py-2">
                                <Loader2 className="h-4 w-4 animate-spin text-muted-foreground" />
                              </div>
                          )}
                          {(messages ?? []).map((message, index) => {
                            const prevMessage = index > 0 ? (messages ?? [])[index - 1] : null;
                            const prevDateStr = prevMessage ? formatMessageDate(prevMessage.createdAt) : null;
                            const currDateStr = formatMessageDate(message.createdAt);

                            const showSeparator = prevDateStr !== currDateStr;

                            return (
                                <React.Fragment key={`bubble-${message.id}-${index}-${message.role}`}>
                                  {showSeparator && (
                                      <div className="my-4 flex justify-center">
                                        <div className="rounded-full bg-white px-3 py-1 text-xs font-semibold text-muted-foreground shadow-sm ring-1 ring-slate-200/70">
                                          {currDateStr}
                                        </div>
                                      </div>
                                  )}
                                  <ChatBubble message={message} />
                                </React.Fragment>
                            );
                          })}
                          {messages.length === 0 && (
                              <div className="rounded-lg border border-border bg-white p-6 text-center text-sm font-semibold text-muted-foreground">
                                History will appear here as messages are processed.
                              </div>
                          )}
                        </div>
                    )}
                  </div>

                  {selectedConversation.status === 'HUMAN_TAKEN' ? (
                      <form onSubmit={handleSend} className="shrink-0 border-t border-border bg-white px-3 py-3 sm:px-4">
                        <div className="mx-auto flex max-w-4xl items-end gap-2 rounded-2xl border border-border bg-white px-2 py-2 shadow-sm">
                    <textarea
                        dir={isRtlText(draft) ? 'rtl' : 'ltr'}
                        value={draft}
                        onChange={(event) => setDraft(event.target.value)}
                        onKeyDown={handleDraftKeyDown}
                        rows={2}
                        aria-label="Votre message"
                        className="max-h-40 min-h-[44px] min-w-0 flex-1 resize-none border-0 bg-transparent px-2 py-2 text-[15px] leading-6 text-foreground placeholder:text-muted-foreground focus:outline-none"
                        placeholder="Écrire un message…"
                    />
                          <button
                              type="submit"
                              disabled={isSending || !draft.trim()}
                              className="inline-flex h-11 w-11 items-center justify-center rounded-full bg-primary text-white transition-colors hover:bg-primary/90 disabled:cursor-not-allowed disabled:opacity-50"
                              aria-label="Envoyer le message"
                          >
                            {isSending ? <Loader2 className="h-5 w-5 animate-spin" /> : <Send className="h-5 w-5" />}
                          </button>
                        </div>
                        <p className="mx-auto mt-1.5 max-w-4xl px-2 text-xs font-medium text-muted-foreground">Entrée pour envoyer · Maj + Entrée pour une nouvelle ligne</p>
                      </form>
                  ) : selectedConversation.status === 'RESOLVED' ? (
                      <div className="border-t border-border bg-white px-4 py-3">
                        <div className="mx-auto flex max-w-4xl items-center gap-2 text-sm font-semibold text-success">
                          <Bot className="h-4 w-4" />
                          Cette conversation est résolue. Utilisez « Rouvrir la conversation » pour répondre manuellement.
                        </div>
                      </div>
                  ) : (
                      <div className="border-t border-border bg-white px-4 py-3">
                        <div className="mx-auto flex max-w-4xl items-center gap-2 text-sm font-semibold text-muted-foreground">
                          <Bot className="h-4 w-4" />
                          L’IA gère cette conversation. Cliquez sur « Prendre en charge » en haut pour répondre manuellement.
                        </div>
                      </div>
                  )}
                </>
            )}
          </section>
          {isContextOpen && selectedConversation && <CustomerContextDialog
            key={selectedConversation.id}
            conversation={selectedConversation}
            onClose={hideContext}
            onEditCustomer={() => { hideContext(); handleEditSelectedCustomer(); }}
            onDeleteCustomer={() => { hideContext(); handleDeleteSelectedCustomer(); }}
          />}

        </div>
      </div>
  );
}
