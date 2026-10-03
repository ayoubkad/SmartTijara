'use client';

import { markRealtime } from '@/lib/realtimeDiagnostics';
import { useWhatsAppStatus } from '@/hooks/useWhatsAppStatus';
import { requestWhatsAppReconnect } from '@/lib/whatsappConnectivity';
import { useAuthSession } from '@/hooks/useAuthSession';
import { createRefreshQueue } from '@/lib/refreshQueue';

import React, { useCallback, useDeferredValue, useEffect, useLayoutEffect, useMemo, useRef, useState, useReducer } from 'react';
import { useQueryClient } from '@tanstack/react-query';
import { Virtuoso } from 'react-virtuoso';
import {
  AlertCircle,
  Bot,
  CheckCircle2,
  Loader2,
  MessageCircle,
  RefreshCw,
  Search,
  Send,
  SlidersHorizontal,
  UserCheck,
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
  authStorage,
} from '@/lib/api';

import { TABS } from './types';
import { conversationIdKey } from './utils/conversationIdKey';
import { mergeConversation, mergeConversationLists } from './utils/mergeConversation';
import { sortConversations } from './utils/sortConversations';
import { getMessagePresentation } from './utils/messagePresentation';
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
import { normalizePhone } from '@/lib/phone';
import { Button, Select } from '@/components/ui/commerce';
import { ComposerGlass } from './components/ComposerGlass';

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
      // CLEAR runs when selection changes; keep SSE received during the detail request.
      const newMap = new Map(state);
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
      markRealtime('state_updated_at', message.id);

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
  const session = useAuthSession();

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
  const selectedIdRef = useRef(selectedId);
  selectedIdRef.current = selectedId;
  const { whatsappStatus, isLoading: isWhatsAppLoading, isError: isWhatsAppError } = useWhatsAppStatus();
  const canSendWhatsApp = whatsappStatus.whatsappConnected && !isWhatsAppLoading && !isWhatsAppError;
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
  const composerInputRef = useRef<HTMLTextAreaElement | null>(null);
  const followMessagesRef = useRef(true);
  const messageViewportSizeRef = useRef<{ width: number; height: number } | null>(null);
  const mobileViewportRef = useRef<{ id: string; top: number; follow: boolean } | null>(null);
  const olderViewportRef = useRef<{ height: number; top: number } | null>(null);
  const deletedConversationIds = useRef<Set<string>>(new Set());
  const seenStreamMessageKeys = useRef<Map<string, Set<string>>>(new Map());
  const countsRefreshRef = useRef<ReturnType<typeof createRefreshQueue> | null>(null);
  const listRequestRef = useRef<AbortController | null>(null);
  const olderRequestRef = useRef<AbortController | null>(null);

  useEffect(() => {
    setIsSending(false);
    setIsConversationActionPending(false);
    setIsNewCustomerOpen(false);
    setIsEditCustomerOpen(false);
    setIsDeleteConfirmOpen(false);
    setActiveCustomerContext(null);
    setDraft('');
    deletedConversationIds.current.clear();
    seenStreamMessageKeys.current.clear();
  }, [session]);

  const selectedConversation = useMemo(() => {
    if (!selectedId) return null;
    const inList = conversations.find((c) => conversationIdKey(c.id) === conversationIdKey(selectedId));
    if (inList) return inList;

    if (detail && conversationIdKey(detail.summary.id) === conversationIdKey(selectedId)) {
      return detail.summary;
    }
    return null;
  }, [conversations, detail, selectedId]);

  const resizeComposer = useCallback(() => {
    const input = composerInputRef.current;
    if (!input) return;
    const style = window.getComputedStyle(input);
    const minHeight = parseFloat(style.minHeight);
    const maxHeight = parseFloat(style.maxHeight);
    input.style.height = '0px';
    const contentHeight = input.scrollHeight;
    input.style.height = `${Math.min(maxHeight, Math.max(minHeight, contentHeight))}px`;
    input.style.overflowY = contentHeight > maxHeight ? 'auto' : 'hidden';
  }, []);

  useLayoutEffect(() => {
    resizeComposer();
  }, [draft, selectedId, selectedConversation?.status, resizeComposer]);

  useEffect(() => {
    const input = composerInputRef.current;
    if (!input) return;
    let width = input.clientWidth;
    const observer = new ResizeObserver(() => {
      if (input.clientWidth === width) return;
      width = input.clientWidth;
      resizeComposer();
    });
    observer.observe(input);
    return () => observer.disconnect();
  }, [selectedId, selectedConversation?.status, resizeComposer]);

  useEffect(() => {
    const container = messagesContainerRef.current;
    if (!container) return;
    let height = container.clientHeight;
    let width = container.clientWidth;
    messageViewportSizeRef.current = { width, height };
    const observer = new ResizeObserver(() => {
      const nextHeight = container.clientHeight;
      const nextWidth = container.clientWidth;
      if (nextHeight === height && nextWidth === width) return;
      height = nextHeight;
      width = nextWidth;
      messageViewportSizeRef.current = { width, height };
      if (height > 0 && width > 0 && followMessagesRef.current) {
        container.scrollTop = container.scrollHeight;
      }
    });
    observer.observe(container);
    return () => {
      observer.disconnect();
      messageViewportSizeRef.current = null;
    };
  }, [selectedId, selectedConversation?.status, mobileView]);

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

  useEffect(() => {
    let active = true;
    let controller: AbortController | undefined;
    setCounts(null);
    const refreshes = createRefreshQueue(async () => {
      if (!active || !authStorage.isCurrentSession(session) || !session.sellerId) return;
      controller = new AbortController();
      try {
        const response = await listConversationCounts(controller.signal);
        if (active && authStorage.isCurrentSession(session)) setCounts(response);
      } catch {
        // Counts are reconciled by the next action or summary event.
      }
    }, 100);
    countsRefreshRef.current = refreshes;
    return () => {
      active = false;
      controller?.abort();
      refreshes.dispose();
      if (countsRefreshRef.current === refreshes) countsRefreshRef.current = null;
    };
  }, [session]);

  const loadCounts = useCallback(async () => {
    await countsRefreshRef.current?.request();
  }, []);

  const loadConversations = useCallback(async (pageToLoad = 0) => {
    listRequestRef.current?.abort();
    const controller = new AbortController();
    listRequestRef.current = controller;
    try {
      setIsLoadingList(true);
      setError(null);
      const response = await listConversations(activeStatus, pageToLoad, PAGE_SIZE, controller.signal);
      if (controller.signal.aborted || !authStorage.isCurrentSession(session) || activeStatusRef.current !== activeStatus) return;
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
      if (!controller.signal.aborted && authStorage.isCurrentSession(session)) setError('Impossible de charger les conversations. Actualisez la liste pour réessayer.');
    } finally {
      if (listRequestRef.current === controller) {
        listRequestRef.current = null;
        if (!controller.signal.aborted && authStorage.isCurrentSession(session)) setIsLoadingList(false);
      }
    }
  }, [activeStatus, session]);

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
    return () => listRequestRef.current?.abort();
  }, [activeStatus, loadConversations]);

  useEffect(() => {
    void loadCounts();
  }, [loadCounts, activeStatus, session]);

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
    const saved = mobileViewportRef.current;
    const restoreReading = saved && saved.id === detail?.summary.id && !saved.follow;
    followMessagesRef.current = !restoreReading;
    olderViewportRef.current = null;
    container.scrollTop = restoreReading ? saved.top : container.scrollHeight;
  }, [detail?.summary.id, isLoadingDetail, mobileView]);

  useLayoutEffect(() => {
    const container = messagesContainerRef.current;
    if (!container) return;
    // History prepends retain the reader's position; live messages follow only
    // when the reader was already near the bottom before the DOM changed.
    const previous = olderViewportRef.current;
    if (previous) {
      container.scrollTop = previous.top + container.scrollHeight - previous.height;
      olderViewportRef.current = null;
    } else if (followMessagesRef.current) {
      container.scrollTop = container.scrollHeight;
    }
  }, [messages]);

  useEffect(() => {
    dispatchMessages({ type: 'CLEAR' }); // FIX[9]: vider l'état avant tout changement de conversation
    olderRequestRef.current?.abort();
    olderRequestRef.current = null;
    setIsLoadingOlder(false);
    if (!selectedId) {
      setDetail(null);
      setIsLoadingDetail(false);
      return;
    }

    const conversationId = selectedId;
    const controller = new AbortController();
    let cancelled = false;
    async function loadDetail() {
      try {
        setIsLoadingDetail(true);
        const response = await getConversationDetail(conversationId, null, 20, Date.now(), controller.signal);
        if (!cancelled && authStorage.isCurrentSession(session)) {
          setDetail(response);
          dispatchMessages({ type: 'INITIALIZE', messages: response.messages });
        }
      } catch {
        if (!cancelled && authStorage.isCurrentSession(session)) {
          setError('Impossible de charger l’historique. Réessayez.');
        }
      } finally {
        if (!cancelled && authStorage.isCurrentSession(session)) {
          setIsLoadingDetail(false);
        }
      }
    }

    void loadDetail();
    return () => {
      cancelled = true;
      controller.abort();
      olderRequestRef.current?.abort();
    };
  }, [selectedId, session]);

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

      if (conversationIdKey(selectedIdRef.current) === convKey && message.role && message.content?.trim()) {
        dispatchMessages({ type: 'UPSERT', message, conversationId });
      }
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

    const controller = new AbortController();
    olderRequestRef.current = controller;
    try {
      setIsLoadingOlder(true);
      const response = await getConversationDetail(selectedId, detail.nextCursor, 20, undefined, controller.signal);
      if (controller.signal.aborted || !authStorage.isCurrentSession(session)
        || selectedIdRef.current !== selectedId) return;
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
      const container = messagesContainerRef.current;
      if (container) {
        olderViewportRef.current = { height: container.scrollHeight, top: container.scrollTop };
      }
      dispatchMessages({ type: 'SET_MESSAGES', messages: response.messages });
    } catch {
      if (!controller.signal.aborted && authStorage.isCurrentSession(session)) setError('Impossible de charger les messages précédents.');
    } finally {
      if (olderRequestRef.current === controller) {
        olderRequestRef.current = null;
        if (authStorage.isCurrentSession(session)) setIsLoadingOlder(false);
      }
    }
  }, [detail?.nextCursor, isLoadingOlder, selectedId, session]);

  const handleMessagesScroll = useCallback((event: React.UIEvent<HTMLDivElement>) => {
    const container = event.currentTarget;
    followMessagesRef.current = container.scrollHeight - container.scrollTop - container.clientHeight < 140;
    if (container.scrollTop < 48) {
      void loadOlderMessages();
    }
  }, [loadOlderMessages]);

  const handleMessageViewportScroll = useCallback((event: React.UIEvent<HTMLDivElement>) => {
    const container = event.currentTarget;
    const size = messageViewportSizeRef.current;
    // Resizing can emit a scroll event before ResizeObserver runs. Retain the
    // reader's intent until the observer reconciles the new viewport size.
    if (size && (container.clientWidth !== size.width || container.clientHeight !== size.height)) return;
    handleMessagesScroll(event);
  }, [handleMessagesScroll]);

  const updateSummary = useCallback((summary: ConversationSummary) => {
    if (!authStorage.isCurrentSession(session)) return;
    setConversations((current) => mergeConversation(current, summary, activeStatus));
    setDetail((current) => current && conversationIdKey(current.summary.id) === conversationIdKey(summary.id)
      ? { ...current, summary } : current);
  }, [activeStatus, session]);

  const handleTakeover = useCallback(async () => {
    if (!selectedConversation || isConversationActionPending) {
      return;
    }
    try {
      setIsConversationActionPending(true);
      const summary = await takeoverConversation(selectedConversation.id);
      if (!authStorage.isCurrentSession(session)) return;
      updateSummary(summary);
      await loadCounts();
    } catch {
      if (authStorage.isCurrentSession(session)) setError('Impossible de prendre en charge cette conversation.');
    } finally {
      if (authStorage.isCurrentSession(session)) setIsConversationActionPending(false);
    }
  }, [selectedConversation, isConversationActionPending, updateSummary, loadCounts, session]);

  const handleRelease = useCallback(async () => {
    if (!selectedConversation || isConversationActionPending) {
      return;
    }
    try {
      setIsConversationActionPending(true);
      const summary = await releaseConversation(selectedConversation.id);
      if (!authStorage.isCurrentSession(session)) return;
      updateSummary(summary);
      await loadCounts();
    } catch {
      if (authStorage.isCurrentSession(session)) setError('Impossible de rendre cette conversation à l’agent IA.');
    } finally {
      if (authStorage.isCurrentSession(session)) setIsConversationActionPending(false);
    }
  }, [selectedConversation, isConversationActionPending, updateSummary, loadCounts, session]);

  const handleResolve = useCallback(async () => {
    if (!selectedConversation || isConversationActionPending) {
      return;
    }
    try {
      setIsConversationActionPending(true);
      const summary = await resolveConversation(selectedConversation.id);
      if (!authStorage.isCurrentSession(session)) return;
      updateSummary(summary);
      await loadCounts();
    } catch {
      if (authStorage.isCurrentSession(session)) setError('Impossible de résoudre cette conversation.');
    } finally {
      if (authStorage.isCurrentSession(session)) setIsConversationActionPending(false);
    }
  }, [selectedConversation, isConversationActionPending, updateSummary, loadCounts, session]);

  const handleCreateCustomer = async (payload: { name?: string | null; phone: string }) => {
    const summary = await createCustomer({ name: payload.name || null, phone: payload.phone });
    if (!authStorage.isCurrentSession(session)) return;
    setConversations((current) => mergeConversation(current, summary, activeStatus));
    setSelectedId(summary.id);
    setIsNewCustomerOpen(false);
    await loadCounts();
  };

  const handleUpdateCustomer = async (payload: { name?: string | null; phone: string }) => {
    if (!activeCustomerContext) return;
    try {
      const summary = await updateCustomer(activeCustomerContext.id, { name: payload.name || null, phone: payload.phone });
      if (!authStorage.isCurrentSession(session)) return;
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
      if (!authStorage.isCurrentSession(session)) return;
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
    if (!selectedConversation || !draft.trim() || !canSendWhatsApp || isSending) {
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
      if (!authStorage.isCurrentSession(session)) return;
      updateSummary(summary);
      if (selectedIdRef.current !== selectedConversation.id) return;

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
      if (!authStorage.isCurrentSession(session) || selectedIdRef.current !== selectedConversation.id) return;
      dispatchMessages({ type: 'OPTIMISTIC_REMOVE', id: optimisticId });
      setError('Envoi impossible. Votre message a été conservé.');
      setDraft(message);
    } finally {
      if (authStorage.isCurrentSession(session)) setIsSending(false);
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
    const container = messagesContainerRef.current;
    if (container && selectedId) {
      mobileViewportRef.current = { id: selectedId, top: container.scrollTop, follow: followMessagesRef.current };
    }
    setMobileView('list');
    setIsContextOpen(false);
  }, [selectedId]);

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
      <div className={`commerce-conversations ${styles.workspace}`} data-view={mobileView}>
        <div className={styles.pageHeader}>
          <div className="flex min-w-0 items-center gap-3">
            <Users className="h-5 w-5 shrink-0 text-communication" />
            <h1 className="truncate text-lg font-semibold tracking-tight text-foreground">Conversations</h1>
            <span className="flex shrink-0 items-center gap-1.5 text-xs text-muted-foreground" role="status" aria-live="polite">
              <span className={`h-1.5 w-1.5 rounded-full ${streamState === 'live' ? 'bg-communication' : streamState === 'connecting' ? 'bg-warning/100' : 'bg-destructive/100'}`} />
              {streamState === 'live' ? 'En direct' : streamState === 'connecting' ? 'Connexion…' : 'Reconnexion…'}
            </span>
          </div>
          <button onClick={() => setIsNewCustomerOpen(true)} className={styles.newCustomer} aria-label="Nouveau client">
            <UserPlus className="h-4 w-4" /><span className="hidden sm:inline">Nouveau client</span>
          </button>
        </div>

        {error && (
            <div className={styles.errorBanner} role="alert">
              <AlertCircle className="h-4 w-4 shrink-0" />
              <span className="flex-1">{error}</span>
              <button onClick={() => setError(null)} className="min-h-11 shrink-0 px-2 text-destructive">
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
          <aside className={styles.listPane}>
            <div className={styles.listToolbar}>
              <div className={styles.searchControls}>
                <label className={styles.search}>
                  <span className="sr-only">Rechercher dans les conversations</span>
                  <Search aria-hidden="true" className={styles.searchIcon} />
                  <input
                      type="search"
                      value={searchQuery}
                      onChange={(event) => setSearchQuery(event.target.value)}
                      placeholder="Rechercher un client…"
                  />
                  {searchQuery && (
                      <button type="button" onClick={() => setSearchQuery('')}
                          aria-label="Effacer la recherche" className={styles.clearSearch}>
                        <X className="h-4 w-4" aria-hidden="true" />
                      </button>
                  )}
                </label>
                <div className={styles.filterControl}>
                  <SlidersHorizontal aria-hidden="true" className={styles.filterIcon} />
                  <Select
                    id="conversation-filter"
                    value={activeStatus}
                    onValueChange={setActiveStatus}
                    ariaLabel="Filtrer les conversations"
                    options={TABS.map((tab) => ({
                      value: tab.value,
                      label: `${tab.label}${typeof counts?.[tab.countKey] === 'number' ? ` (${counts[tab.countKey]})` : ''}`,
                    }))}
                  />
                </div>
              </div>
              <div className={styles.listMeta}>
                <p>{TABS.find(tab => tab.value === activeStatus)?.label} <span aria-hidden="true">·</span> {counts?.[TABS.find(tab => tab.value === activeStatus)!.countKey] ?? conversations.length} conversations</p>
                <button type="button" onClick={() => void loadConversations(0)} className={styles.refresh}
                    aria-label="Actualiser les conversations">
                  <RefreshCw className={`h-4 w-4 ${isLoadingList ? 'animate-spin' : ''}`} aria-hidden="true" />
                </button>
              </div>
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

          <section aria-label="Conversation active" className={styles.chatPane}>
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
                      onScroll={handleMessageViewportScroll}
                      data-composer={selectedConversation.status === 'HUMAN_TAKEN'}
                      className={`custom-scrollbar ${styles.messages}`}
                  >
                    {isLoadingDetail ? (
                        <LoadingState label="Chargement de l’historique…" />
                    ) : (
                        <div className={styles.messageThread}>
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
                                <React.Fragment key={message.id ?? `bubble-${index}-${message.role}`}>
                                  {showSeparator && (
                                      <div className={styles.daySeparator} role="separator" aria-label={currDateStr}>
                                        <span>{currDateStr}</span>
                                      </div>
                                  )}
                                  <ChatBubble message={message} {...getMessagePresentation(messages, index)} />
                                </React.Fragment>
                            );
                          })}
                          {messages.length === 0 && (
                              <div className="rounded-lg border border-border bg-white p-6 text-center text-sm font-semibold text-muted-foreground">
                                Les messages de cette conversation apparaîtront ici.
                              </div>
                          )}
                        </div>
                    )}
                  </div>

                  {selectedConversation.status === 'HUMAN_TAKEN' ? (
                      <form onSubmit={handleSend} className={styles.composer}>
                        <ComposerGlass>
                          <textarea
                              ref={composerInputRef}
                              dir="auto"
                              value={draft}
                              onChange={(event) => setDraft(event.target.value)}
                              onKeyDown={handleDraftKeyDown}
                              rows={1}
                              aria-label="Votre message"
                              disabled={!canSendWhatsApp}
                              aria-describedby={!canSendWhatsApp ? 'whatsapp-composer-status' : undefined}
                              className={styles.composerInput}
                              placeholder="Écrire un message…"
                          />
                          <button
                              type="submit"
                              disabled={isSending || !draft.trim() || !canSendWhatsApp}
                              className={styles.sendButton}
                              aria-label="Envoyer le message"
                          >
                            {isSending ? <Loader2 className="h-5 w-5 animate-spin" /> : <Send className="h-5 w-5" />}
                          </button>
                        </ComposerGlass>
                        {!canSendWhatsApp && <div id="whatsapp-composer-status" className="flex items-center justify-between gap-2 px-1 text-xs text-muted-foreground" role="status">
                          <span>{isWhatsAppLoading ? 'Vérification de WhatsApp…' : isWhatsAppError ? 'Connexion indisponible. Votre brouillon est conservé.' : 'Reconnectez WhatsApp pour envoyer de nouveaux messages.'}</span>
                          <Button type="button" variant="ghost" className="min-h-11 shrink-0" onClick={requestWhatsAppReconnect}>Reconnecter</Button>
                        </div>}
                      </form>
                  ) : selectedConversation.status === 'RESOLVED' ? (
                      <div className={styles.bottomBar}>
                        <div className={`${styles.desktopAiHint} text-success`}>
                          <CheckCircle2 className="h-4 w-4 shrink-0" aria-hidden="true" />
                          Conversation résolue.
                        </div>
                        <Button variant="primary" type="button" onClick={handleTakeover} disabled={isConversationActionPending}
                            className={styles.mobileTakeover}>
                          {isConversationActionPending ? <Loader2 className="h-4 w-4 animate-spin" /> : <UserCheck className="h-4 w-4" />}
                          Rouvrir la conversation
                        </Button>
                      </div>
                  ) : (
                      <div className={styles.bottomBar}>
                        <div className={styles.desktopAiHint}>
                          <Bot className="h-4 w-4 shrink-0 text-ai" aria-hidden="true" />
                          L’IA gère actuellement cette conversation.
                        </div>
                        <Button variant="primary" type="button" onClick={handleTakeover} disabled={isConversationActionPending}
                            className={styles.mobileTakeover}>
                          {isConversationActionPending ? <Loader2 className="h-4 w-4 animate-spin" /> : <UserCheck className="h-4 w-4" />}
                          Prendre en charge
                        </Button>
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
