'use client';

import { useI18n } from '@/lib/i18n';

import { markRealtime, markConversationRealtime } from '@/lib/realtimeDiagnostics';
import { useWhatsAppStatus } from '@/hooks/useWhatsAppStatus';
import { useInstagramIntegration } from '@/hooks/useInstagramIntegration';
import { canReplyOnInstagram, instagramSendErrorMessage } from '@/lib/instagramIntegration';
import Link from 'next/link';
import { requestWhatsAppReconnect } from '@/lib/whatsappConnectivity';
import { useAuthSession } from '@/hooks/useAuthSession';
import { customerOrderQueryKey } from '@/lib/customerOrders';
import { refreshQueriesAfterCurrentFetch } from '@/lib/refreshQueue';
import { fetchSellerProfile, getCachedSellerProfile, PROFILE_REFRESH_EVENT, type ProfileRefreshDetail } from '@/lib/sellerProfile';

import React, { useCallback, useDeferredValue, useEffect, useLayoutEffect, useMemo, useRef, useState, useReducer } from 'react';
import { useQueryClient } from '@tanstack/react-query';
import { Virtuoso } from 'react-virtuoso';
import {
  AlertCircle,
  Bot,
  CheckCircle2,
  Loader2,
  MessageCircle,
  PauseCircle,
  Plus,
  RefreshCw,
  Search,
  Send,
  SlidersHorizontal,
  UserCheck,
  X,
} from 'lucide-react';
import {
  ChatMessage,
  ConversationDetail,
  ConversationSummary,
  createCustomer,
  updateCustomer,
  deleteCustomer,
  deleteConversation,
  getConversationDetail,
  releaseConversation,
  resolveConversation,
  sendConversationMessage,
  takeoverConversation,
  authStorage,
  type SessionSnapshot,
  type UpdateCustomerRequest,
} from '@/lib/api';

import { TABS } from './types';
import { useChannelConversations } from './hooks/useChannelConversations';
import { useConversationDrafts } from './hooks/useConversationDrafts';
import { ChannelTabs } from './components/ChannelTabs';
import { conversationChannel, channelLabel } from './utils/channelNavigation';
import { conversationIdKey } from './utils/conversationIdKey';
import { getMessagePresentation } from './utils/messagePresentation';
import { upsertDeliveryMessage, upsertMediaMessage } from './utils/upsertDeliveryMessage';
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
import { isInstagramConversation, conversationDisplayName } from './utils/conversationIdentity';
import { toastSuccess } from '@/lib/appToast';
import { Button, Select } from '@/components/ui/commerce';
import { ComposerGlass } from './components/ComposerGlass';
import { formatConversationCount } from './utils/formatConversationCount';

const MAX_MESSAGES_IN_MEMORY = 200;
const UNKNOWN_MESSAGE_TIMESTAMP = Number.POSITIVE_INFINITY;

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

function formatMessageDate(dateStr: string | null, t: ReturnType<typeof useI18n>['t'], formatDate: ReturnType<typeof useI18n>['formatDate']): string {
  if (!dateStr) return t("customers.ui.unknown_date");
  const date = new Date(dateStr);
  const today = new Date();
  const yesterday = new Date(today);
  yesterday.setDate(yesterday.getDate() - 1);

  if (date.toDateString() === today.toDateString()) return t("customers.ui.aujourdhui");
  if (date.toDateString() === yesterday.toDateString()) return t("customers.ui.hier");

  return formatDate(date, { day: 'numeric', month: 'short', year: 'numeric' });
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
      let newMap = new Map(state);
      action.messages.forEach((msg, idx) => {
        const id = msg.id || `msg-init-${idx}-${msg.createdAt || Date.now()}`;
        const reconciled = upsertDeliveryMessage(newMap, { ...msg, id }) ?? upsertMediaMessage(newMap, { ...msg, id });
        if (reconciled) {
          newMap = reconciled;
          return;
        }
        newMap.set(id, { ...msg, id });
      });
      return newMap;
    }
    case 'SET_MESSAGES': {
      let newMap = new Map(state);
      action.messages.forEach((msg, idx) => {
        const id = msg.id || `msg-page-${idx}-${msg.createdAt || Date.now()}`;
        const reconciled = upsertDeliveryMessage(newMap, { ...msg, id }) ?? upsertMediaMessage(newMap, { ...msg, id });
        if (reconciled) {
          newMap = reconciled;
          return;
        }
        newMap.set(id, { ...msg, id });
      });
      return newMap;
    }
    case 'UPSERT': {
      const { message } = action;
      if (!message.id) return state;
      const reconciled = upsertDeliveryMessage(state, message) ?? upsertMediaMessage(state, message);
      if (reconciled) {
        if (reconciled === state) return state;
        markRealtime('state_updated_at', message.id);
        enforceMessagesCap(reconciled);
        return reconciled;
      }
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
  const session = useAuthSession();
  return <CustomersWorkspace key={`${session.sellerId}:${session.generation}`} session={session} />;
}

function CustomersWorkspace({ session }: { session: SessionSnapshot }) {
  const { t, locale, formatDate, formatNumber } = useI18n();
  const queryClient = useQueryClient();

  const {
    ready, initialized, activeChannel, activeChannelRef, activeStatus, setActiveStatus, conversations,
    selectedId, setSelectedId, page, hasMore, isLoadingList, searchQuery, setSearchQuery,
    counts, error, setError, loadConversations, loadCounts, changeChannel, updateConversation, updateMessagePreview, reconcileAfterConnect, removeConversation,
  } = useChannelConversations(session);
  const selectedIdRef = useRef(selectedId);
  selectedIdRef.current = selectedId;
  const { whatsappStatus, isLoading: isWhatsAppLoading, isError: isWhatsAppError } = useWhatsAppStatus();
  const canSendWhatsApp = whatsappStatus.whatsappConnected && !isWhatsAppLoading && !isWhatsAppError;
  const instagram = useInstagramIntegration();
  const [detail, setDetail] = useState<ConversationDetail | null>(null);
  const [messagesMap, dispatchMessages] = useReducer(messagesReducer, new Map<string, ChatMessage>());
  const messagesOwnerRef = useRef<string | null>(null);
  const selectedMessageOwner = selectedId ? `${activeChannel}:${conversationIdKey(selectedId)}` : null;

  const messages = useMemo(() => {
    if (!selectedMessageOwner || messagesOwnerRef.current !== selectedMessageOwner) return [];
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
  }, [messagesMap, selectedMessageOwner]);
  const [isLoadingDetail, setIsLoadingDetail] = useState(false);
  const [isLoadingOlder, setIsLoadingOlder] = useState(false);
  const [sendingConversationIds, setSendingConversationIds] = useState<Set<string>>(new Set());
  const isSending = !!selectedId && sendingConversationIds.has(selectedId);
  const { draft, setDraft, restoreDraft } = useConversationDrafts(selectedId, `${session.sellerId}:${session.generation}`);
  const [isNewCustomerOpen, setIsNewCustomerOpen] = useState(false);
  const [isEditCustomerOpen, setIsEditCustomerOpen] = useState(false);
  const [isDeleteConfirmOpen, setIsDeleteConfirmOpen] = useState(false);
  const [activeCustomerContext, setActiveCustomerContext] = useState<ConversationSummary | null>(null);
  const activeCustomerContextRef = useRef(activeCustomerContext);
  activeCustomerContextRef.current = activeCustomerContext;
  const deferredSearchQuery = useDeferredValue(searchQuery);
  const [isContextOpen, setIsContextOpen] = useState(false);
  const [isDesktopPanelVisible, setIsDesktopPanelVisible] = useState(true);
  const [mobileView, setMobileView] = useState<'list' | 'conversation'>('list');
  const initialCachedProfile = typeof getCachedSellerProfile === 'function' ? getCachedSellerProfile() : null;
  const [isConversationActionPending, setIsConversationActionPending] = useState(false);
  const [channelAiState, setChannelAiState] = useState<{ whatsappAiEnabled: boolean; instagramAiEnabled: boolean }>({
    whatsappAiEnabled: initialCachedProfile?.whatsappAiEnabled ?? true,
    instagramAiEnabled: initialCachedProfile?.instagramAiEnabled ?? true,
  });
  const retainedListByChannelRef = useRef<{ WHATSAPP: ConversationSummary[]; INSTAGRAM: ConversationSummary[] }>({
    WHATSAPP: [],
    INSTAGRAM: [],
  });
  const hasLoadedChannelOnceRef = useRef<{ WHATSAPP: boolean; INSTAGRAM: boolean }>({
    WHATSAPP: false,
    INSTAGRAM: false,
  });
  const messagesContainerRef = useRef<HTMLDivElement | null>(null);
  const composerInputRef = useRef<HTMLTextAreaElement | null>(null);
  const followMessagesRef = useRef(true);
  const messageViewportSizeRef = useRef<{ width: number; height: number } | null>(null);
  const mobileViewportRef = useRef<{ id: string; top: number; follow: boolean } | null>(null);
  const olderViewportRef = useRef<{ height: number; top: number } | null>(null);
  const deletedConversationIds = useRef<Set<string>>(new Set());
  const seenStreamMessageKeys = useRef<Map<string, Set<string>>>(new Map());
  const olderRequestRef = useRef<AbortController | null>(null);
  const reconnectDetailRequest = useRef<AbortController | null>(null);
  const detailRevision = useRef(0);

  useEffect(() => {
    setSendingConversationIds(new Set());
    setIsConversationActionPending(false);
    setIsNewCustomerOpen(false);
    setIsEditCustomerOpen(false);
    setIsDeleteConfirmOpen(false);
    setActiveCustomerContext(null);
    deletedConversationIds.current.clear();
    seenStreamMessageKeys.current.clear();
    retainedListByChannelRef.current = { WHATSAPP: [], INSTAGRAM: [] };
    hasLoadedChannelOnceRef.current = { WHATSAPP: false, INSTAGRAM: false };
  }, [session.sellerId, session.generation]);

  useEffect(() => {
    const controller = new AbortController();
    void fetchSellerProfile(false, { signal: controller.signal })
      .then((profile) => {
        if (controller.signal.aborted || !authStorage.isCurrentSession(session) || !profile) return;
        setChannelAiState({
          whatsappAiEnabled: profile.whatsappAiEnabled ?? true,
          instagramAiEnabled: profile.instagramAiEnabled ?? true,
        });
      })
      .catch(() => {});

    const onProfileRefresh = (event: Event) => {
      const refresh = (event as CustomEvent<ProfileRefreshDetail>).detail;
      if (!refresh?.profile || !authStorage.isCurrentSession(session)
        || refresh.generation !== session.generation || refresh.sellerId !== session.sellerId) return;
      setChannelAiState({
        whatsappAiEnabled: refresh.profile.whatsappAiEnabled ?? true,
        instagramAiEnabled: refresh.profile.instagramAiEnabled ?? true,
      });
    };

    window.addEventListener(PROFILE_REFRESH_EVENT, onProfileRefresh);
    return () => {
      controller.abort();
      window.removeEventListener(PROFILE_REFRESH_EVENT, onProfileRefresh);
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [session.sellerId, session.generation]);

  const isConversationChannelAiPaused = useCallback(
    (conversation: ConversationSummary | null | undefined) => {
      if (!conversation) return false;
      return isInstagramConversation(conversation)
        ? !channelAiState.instagramAiEnabled
        : !channelAiState.whatsappAiEnabled;
    },
    [channelAiState.instagramAiEnabled, channelAiState.whatsappAiEnabled],
  );

  const selectedConversation = useMemo(() => {
    if (!selectedId) return null;
    const inList = conversations.find((c) => conversationIdKey(c.id) === conversationIdKey(selectedId));
    if (inList) return inList;

    if (detail && conversationIdKey(detail.summary.id) === conversationIdKey(selectedId)) {
      return detail.summary;
    }
    return null;
  }, [conversations, detail, selectedId]);
  const isInstagram = isInstagramConversation(selectedConversation);
  const canSend = isInstagram
    ? !instagram.isLoading && !instagram.isError && canReplyOnInstagram(selectedConversation, instagram.data)
    : canSendWhatsApp;
  const hasComposer = selectedConversation?.status === 'HUMAN_TAKEN';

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
    setDetail(null);
    dispatchMessages({ type: 'CLEAR' });
    setMobileView('list');
    setIsContextOpen(false);
    setIsNewCustomerOpen(false);
    setIsEditCustomerOpen(false);
    setIsDeleteConfirmOpen(false);
    setActiveCustomerContext(null);
    setIsConversationActionPending(false);
  }, [activeChannel]);

  useEffect(() => { setIsConversationActionPending(false); }, [selectedId]);

  useEffect(() => {
    if (ready && !selectedId && conversations.length > 0) {
      setSelectedId(conversations[0].id);
    }
  }, [conversations, selectedId, ready, setSelectedId]);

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

  useLayoutEffect(() => {
    if (selectedId) markConversationRealtime('CONVERSATION_RENDERED', selectedId);
  }, [messages, selectedId, conversations]);

  useLayoutEffect(() => {
    messagesOwnerRef.current = selectedMessageOwner;
    dispatchMessages({ type: 'CLEAR' }); // Keep the reducer and its visible owner aligned before fetching.
    olderRequestRef.current?.abort();
    reconnectDetailRequest.current?.abort();
    olderRequestRef.current = null;
    setIsLoadingOlder(false);
    if (!selectedId) {
      setDetail(null);
      setIsLoadingDetail(false);
      return;
    }

    const conversationId = selectedId;
    const channel = activeChannel;
    const controller = new AbortController();
    let cancelled = false;
    async function loadDetail() {
      try {
        setIsLoadingDetail(true);
        const response = await getConversationDetail(conversationId, null, 20, Date.now(), controller.signal);
        if (!cancelled && authStorage.isCurrentSession(session) && activeChannelRef.current === channel) {
          if (conversationChannel(response.summary) !== channel) {
            changeChannel(conversationChannel(response.summary));
            setSelectedId(response.summary.id);
            return;
          }
          setDetail(response);
          dispatchMessages({ type: 'INITIALIZE', messages: response.messages });
        }
      } catch {
        if (!cancelled && authStorage.isCurrentSession(session)) {
          setError("customers.ui.impossible_de_charger_lhistorique_reessayez");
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
      reconnectDetailRequest.current?.abort();
    };
  }, [selectedId, selectedMessageOwner, session, activeChannel, activeChannelRef, changeChannel, setSelectedId, setError]);

  const streamState = useConversationStream({
    onConnected: useCallback(() => {
      reconcileAfterConnect();
      const id = selectedIdRef.current, channel = activeChannelRef.current;
      if (!id || !authStorage.isCurrentSession(session)) return;
      void queryClient.invalidateQueries({ queryKey: customerOrderQueryKey(session, id) });
      reconnectDetailRequest.current?.abort();
      const controller = new AbortController();
      reconnectDetailRequest.current = controller;
      const revision = detailRevision.current;
      void getConversationDetail(id, null, 20, undefined, controller.signal).then(response => {
        if (controller.signal.aborted || !authStorage.isCurrentSession(session)
          || selectedIdRef.current !== id || activeChannelRef.current !== channel || conversationChannel(response.summary) !== channel) return;
        updateConversation(response.summary);
        setDetail(current => current && current.summary.id === id && (new Date(current.summary.lastActivity).getTime() > new Date(response.summary.lastActivity).getTime()
          || (revision !== detailRevision.current && current.summary.lastActivity === response.summary.lastActivity))
          ? { ...response, summary: current.summary } : response);
        dispatchMessages({ type: 'INITIALIZE', messages: response.messages });
      }).catch(() => { /* Preserve the visible history; the next reconnect retries it. */ });
    }, [reconcileAfterConnect, activeChannelRef, session, updateConversation, queryClient]),
    onConversation: useCallback((incomingSummary: ConversationSummary) => {
      const convKey = conversationIdKey(incomingSummary.id);
      if (deletedConversationIds.current.has(convKey)) {
        return;
      }
      if (conversationIdKey(selectedIdRef.current) === convKey) detailRevision.current++;
      updateConversation(incomingSummary);
      setDetail((prev) => {
        if (!prev || conversationIdKey(prev.summary.id) !== convKey || conversationChannel(incomingSummary) !== activeChannelRef.current
          || new Date(prev.summary.lastActivity).getTime() > new Date(incomingSummary.lastActivity).getTime()) return prev;
        return { ...prev, summary: incomingSummary };
      });
      if (selectedIdRef.current === incomingSummary.id) void queryClient.invalidateQueries({ queryKey: customerOrderQueryKey(session, incomingSummary.id) });
    }, [updateConversation, activeChannelRef, queryClient, session]),

    onMessage: useCallback((conversationId: string, message: ChatMessage) => {
      const convKey = conversationIdKey(conversationId);
      if (deletedConversationIds.current.has(convKey)) return;
      updateMessagePreview(conversationId, message);

      if (conversationIdKey(selectedIdRef.current) === convKey && message.role && (message.content?.trim() || message.attachments?.length)) {
        dispatchMessages({ type: 'UPSERT', message, conversationId });
      }
      if (selectedIdRef.current === conversationId) void queryClient.invalidateQueries({ queryKey: customerOrderQueryKey(session, conversationId) });
    }, [queryClient, updateMessagePreview, session]),
    onOrder: useCallback((event: { orderId: string; conversationId?: string }) => {
      const id = selectedIdRef.current;
      if (!id || !authStorage.isCurrentSession(session)) return;
      if (event.conversationId && event.conversationId !== id) return;
      void refreshQueriesAfterCurrentFetch(queryClient, customerOrderQueryKey(session, id)).catch(() => {});
    }, [queryClient, session]),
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
      if (!controller.signal.aborted && authStorage.isCurrentSession(session)) setError("customers.ui.impossible_de_charger_les_messages_precedents");
    } finally {
      if (olderRequestRef.current === controller) {
        olderRequestRef.current = null;
        if (authStorage.isCurrentSession(session)) setIsLoadingOlder(false);
      }
    }
  }, [detail?.nextCursor, isLoadingOlder, selectedId, session, setError]);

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
    updateConversation(summary);
    setDetail((current) => current && conversationIdKey(current.summary.id) === conversationIdKey(summary.id)
      ? { ...current, summary } : current);
  }, [updateConversation, session]);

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
      if (authStorage.isCurrentSession(session) && selectedIdRef.current === selectedConversation.id) setError("customers.ui.impossible_de_prendre_en_charge_cette_conversation");
    } finally {
      if (authStorage.isCurrentSession(session) && selectedIdRef.current === selectedConversation.id) setIsConversationActionPending(false);
    }
  }, [selectedConversation, isConversationActionPending, updateSummary, loadCounts, session, setError]);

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
      if (authStorage.isCurrentSession(session) && selectedIdRef.current === selectedConversation.id) setError("customers.ui.impossible_de_rendre_cette_conversation_a_lagent_ia");
    } finally {
      if (authStorage.isCurrentSession(session) && selectedIdRef.current === selectedConversation.id) setIsConversationActionPending(false);
    }
  }, [selectedConversation, isConversationActionPending, updateSummary, loadCounts, session, setError]);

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
      if (authStorage.isCurrentSession(session) && selectedIdRef.current === selectedConversation.id) setError("customers.ui.impossible_de_resoudre_cette_conversation");
    } finally {
      if (authStorage.isCurrentSession(session) && selectedIdRef.current === selectedConversation.id) setIsConversationActionPending(false);
    }
  }, [selectedConversation, isConversationActionPending, updateSummary, loadCounts, session, setError]);

  const handleCreateCustomer = async (payload: { name?: string | null; phone: string }) => {
    const summary = await createCustomer({ name: payload.name || null, phone: payload.phone });
    if (!authStorage.isCurrentSession(session)) return;
    updateConversation(summary);
    changeChannel(conversationChannel(summary));
    setSelectedId(summary.id);
    setIsNewCustomerOpen(false);
    await loadCounts();
  };

  const handleUpdateCustomer = async (payload: UpdateCustomerRequest) => {
    if (!activeCustomerContext) return;
    try {
      const summary = await updateCustomer(activeCustomerContext.id, isInstagramConversation(activeCustomerContext)
        ? { name: payload.name || null } : { name: payload.name || null, phone: payload.phone });
      if (!authStorage.isCurrentSession(session)) return;
      updateConversation(summary);
      if (conversationIdKey(selectedIdRef.current) === conversationIdKey(summary.id)) {
        setDetail((current) => current && conversationIdKey(current.summary.id) === conversationIdKey(summary.id)
          ? { ...current, summary } : current);
      }
      if (activeCustomerContextRef.current?.id === summary.id) setIsEditCustomerOpen(false);
      await loadCounts();
    } catch (e) {
      throw e;
    }
  };

  const handleDeleteCustomer = async () => {
    if (!activeCustomerContext) return;
    try {
      const deleteFn = typeof deleteConversation === 'function' ? deleteConversation : deleteCustomer;
      await deleteFn(activeCustomerContext.id);
      if (!authStorage.isCurrentSession(session)) return;
      const convKey = conversationIdKey(activeCustomerContext.id);
      deletedConversationIds.current.add(convKey);
      seenStreamMessageKeys.current.delete(convKey);
      removeConversation(activeCustomerContext.id, conversationChannel(activeCustomerContext));
      if (conversationIdKey(selectedIdRef.current) === convKey && activeChannelRef.current === conversationChannel(activeCustomerContext)) {
        setSelectedId(null);
        setDetail(current => current && conversationIdKey(current.summary.id) === convKey ? null : current);
      }
      if (activeCustomerContextRef.current?.id === activeCustomerContext.id) setIsDeleteConfirmOpen(false);
      await loadCounts();
      toastSuccess("customers.ui.conversation_supprimee");
    } catch (e) {
      throw e;
    }
  };

  const handleSend = async (event: React.FormEvent) => {
    event.preventDefault();
    if (!selectedConversation || !draft.trim() || !canSend || isSending) {
      return;
    }

    const message = draft.trim();
    if (isInstagram && new TextEncoder().encode(message).byteLength > 1_000) {
      setError("customers.ui.message_trop_long_pour_instagram_1_000_octets_maximum_raccourcissez_le_et_reessayez_votre_brouillon_est_conserve");
      return;
    }
    const optimisticId = `temp-${Date.now()}`;
    setDraft('');
    setSendingConversationIds(current => new Set(current).add(selectedConversation.id));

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
    } catch (sendError) {
      if (!authStorage.isCurrentSession(session)) return;
      restoreDraft(selectedConversation.id, message);
      if (selectedIdRef.current !== selectedConversation.id) return;
      dispatchMessages({ type: 'OPTIMISTIC_REMOVE', id: optimisticId });
      setError((isInstagram && instagramSendErrorMessage(sendError, key => key)) || "customers.ui.envoi_impossible_votre_message_a_ete_conserve");
    } finally {
      if (authStorage.isCurrentSession(session)) setSendingConversationIds(current => {
        const next = new Set(current); next.delete(selectedConversation.id); return next;
      });
    }
  };

  const handleSelectCustomer = useCallback((conversation: ConversationSummary) => {
    setMobileView('conversation');
    setIsContextOpen(false);
    if (conversationIdKey(selectedId) !== conversationIdKey(conversation.id)) {
      dispatchMessages({ type: 'CLEAR' });
      setSelectedId(conversation.id);
    }
  }, [selectedId, setSelectedId]);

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

  const showContext = useCallback(() => {
    if (typeof window !== 'undefined' && window.matchMedia?.('(min-width: 1280px)').matches) {
      setIsDesktopPanelVisible((prev) => !prev);
      return;
    }
    setIsContextOpen(true);
  }, []);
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
        {ready && (activeChannel === 'INSTAGRAM' ? !instagram.isLoading && (instagram.isError || instagram.data?.status !== 'CONNECTED') : !isWhatsAppLoading && (!canSendWhatsApp || isWhatsAppError)) && (
          <div className={styles.connectionNotice} role="status">
            <AlertCircle className="h-4 w-4 shrink-0" aria-hidden="true" />
            <span>{channelLabel(activeChannel)} {activeChannel === 'INSTAGRAM' && instagram.data?.status === 'TOKEN_EXPIRED' ? t("customers.ui.a_expire") : t("customers.ui.est_deconnecte")}{t("customers.ui.lhistorique_reste_disponible")}</span>
            <Link href={activeChannel === 'INSTAGRAM' ? '/dashboard/settings#instagram-integration' : '/dashboard/settings#whatsapp-integration'}>{t("customers.ui.reconnecter")}</Link>
          </div>
        )}

        {error && (
            <div className={styles.errorBanner} role="alert">
              <AlertCircle className="h-4 w-4 shrink-0" />
              <span className="flex-1">{t(error)}</span>
              <button onClick={() => setError(null)} className="min-h-11 shrink-0 px-2 text-destructive">
                {t("customers.ui.fermer")}</button>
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
                channel={activeCustomerContext.channel ?? 'WHATSAPP'}
                onClose={() => setIsEditCustomerOpen(false)}
                onSubmit={handleUpdateCustomer}
            />
        )}

        {isDeleteConfirmOpen && activeCustomerContext && (
            <ConfirmDeleteDialog
                customerName={conversationDisplayName(activeCustomerContext, t)}
                customerPhone={isInstagramConversation(activeCustomerContext) ? null : activeCustomerContext.customerPhone}
                onClose={() => setIsDeleteConfirmOpen(false)}
                onConfirm={handleDeleteCustomer}
            />
        )}

        <div className={`${styles.columns} min-h-0 flex-1`} data-context-pane={Boolean(selectedConversation && isDesktopPanelVisible)}>
          <aside className={styles.listPane}>
            <div className={styles.listTopHeader}>
              <ChannelTabs
                channel={activeChannel}
                onChange={changeChannel}
                whatsappAiEnabled={channelAiState.whatsappAiEnabled}
                instagramAiEnabled={channelAiState.instagramAiEnabled}
              />
              {activeChannel === 'WHATSAPP' && (
                <button
                  type="button"
                  onClick={() => setIsNewCustomerOpen(true)}
                  className={styles.newCustomer}
                  aria-label={t("customers.ui.nouveau_client")}
                  title={t("customers.ui.nouveau_client")}
                >
                  <Plus className="h-4 w-4 shrink-0" aria-hidden="true" />
                  <span className={styles.newCustomerLabel}>{t("customers.ui.nouveau_client")}</span>
                </button>
              )}
            </div>
            <div id="channel-conversations" role="tabpanel" aria-labelledby={`channel-tab-${activeChannel.toLowerCase()}`} className={styles.listPanel}>
            <div className={styles.listToolbar}>
              <div className={styles.searchControls}>
                <label className={styles.search}>
                  <span className="sr-only">{t("customers.ui.rechercher_dans_les_conversations")} {channelLabel(activeChannel)}</span>
                  <Search aria-hidden="true" className={styles.searchIcon} />
                  <input
                      type="search"
                      value={searchQuery}
                      onChange={(event) => setSearchQuery(event.target.value)}
                      placeholder={t("customers.ui.rechercher_un_client")}
                  />
                  {searchQuery && (
                      <button type="button" onClick={() => setSearchQuery('')}
                          aria-label={t("customers.ui.effacer_la_recherche")} className={styles.clearSearch}>
                        <X className="h-4 w-4" aria-hidden="true" />
                      </button>
                  )}
                </label>
                <div className={styles.filterControl} data-active={activeStatus !== 'ALL'}>
                  <SlidersHorizontal aria-hidden="true" className={styles.filterIcon} />
                  <Select
                    id="conversation-filter"
                    value={activeStatus}
                    onValueChange={setActiveStatus}
                    ariaLabel={t("customers.ui.filtrer_les_conversations")}
                    options={TABS.map((tab) => ({
                      value: tab.value,
                      label: `${t(tab.label)}${typeof counts?.[tab.countKey] === 'number' ? ` (${formatNumber(counts[tab.countKey])})` : ''}`,
                    }))}
                  />
                </div>
              </div>
              {/* Filter Chips */}
              <div className={styles.filterChips} role="group" aria-label={t("customers.ui.filtrer_les_conversations")}>
                {TABS.map((tab) => {
                  const isActive = activeStatus === tab.value;
                  const countVal = counts?.[tab.countKey];
                  return (
                    <button
                      key={tab.value}
                      type="button"
                      aria-pressed={isActive}
                      onClick={() => setActiveStatus(tab.value)}
                      className={styles.filterChip}
                      data-active={isActive}
                    >
                      <span>{t(tab.label)}</span>
                      {typeof countVal === 'number' && (
                        <span className={styles.filterChipCount}>{formatNumber(countVal)}</span>
                      )}
                    </button>
                  );
                })}
              </div>
              <div className={styles.listMeta}>
                <div className={styles.listSummary}>
                  <p>{activeStatus !== 'ALL' && <>{t(TABS.find(tab => tab.value === activeStatus)?.label ?? 'customers.ui.tous')}<span aria-hidden="true">·</span></>}{formatConversationCount(counts?.[TABS.find(tab => tab.value === activeStatus)!.countKey] ?? conversations.length, locale, t)}</p>
                  <span className={styles.streamStatus} role="status" aria-live="polite">
                    <span aria-hidden="true" className={styles.streamDot} data-state={streamState} />
                    {streamState === 'live' ? t("customers.ui.en_direct") : streamState === 'connecting' ? t("customers.ui.connexion") : t("customers.ui.reconnexion")}
                  </span>
                </div>
                <button type="button" onClick={() => { void loadConversations(0); void loadCounts(); }} className={styles.refresh}
                    aria-label={t("customers.ui.actualiser_les_conversations")}>
                  <RefreshCw className={`h-4 w-4 ${isLoadingList ? 'animate-spin' : ''}`} aria-hidden="true" />
                </button>
              </div>
            </div>

            <div className="min-h-0 flex-1">
              {(() => {
                if (ready && !isLoadingList) {
                  hasLoadedChannelOnceRef.current[activeChannel] = true;
                  retainedListByChannelRef.current[activeChannel] = filteredConversations;
                }
                const retained = retainedListByChannelRef.current[activeChannel];
                const isInitialChannelLoad = isLoadingList && !hasLoadedChannelOnceRef.current[activeChannel] && conversations.length === 0;
                const displayedList =
                  isLoadingList && conversations.length === 0 && retained.length > 0
                    ? retained
                    : filteredConversations;

                if (isInitialChannelLoad || (!initialized && displayedList.length === 0)) {
                  return <LoadingState label={t("customers.ui.chargement_des_conversations")} />;
                }
                if (displayedList.length === 0) {
                  return searchQuery ? (
                    <div className="flex h-full items-center justify-center px-6 py-10 text-center text-sm font-semibold text-muted-foreground">
                      {t("customers.search.empty", { query: searchQuery })}
                    </div>
                  ) : (
                    <EmptyState channel={activeChannel} />
                  );
                }
                return (
                  <div className={`h-full transition-opacity duration-150 ${isLoadingList && conversations.length === 0 ? 'opacity-70' : 'opacity-100'}`}>
                    <Virtuoso
                      data={displayedList}
                      style={{ height: '100%' }}
                      endReached={searchQuery ? undefined : loadNextPage}
                      computeItemKey={(_, conversation) => conversationIdKey(conversation.id)}
                      itemContent={(_, conversation) => (
                        <ConversationRow
                          conversation={conversation}
                          isSelected={conversationIdKey(conversation.id) === conversationIdKey(selectedId)}
                          isChannelAiPaused={isConversationChannelAiPaused(conversation)}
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
                  </div>
                );
              })()}
            </div>
            </div>
          </aside>

          <section aria-label={t("customers.ui.conversation_active")} className={styles.chatPane}>
            {!selectedConversation ? (
                <div className="flex flex-1 items-center justify-center p-6">
                  <div className="text-center">
                    <MessageCircle className="mx-auto h-10 w-10 text-slate-300" />
                    <p className="mt-3 text-sm font-semibold text-muted-foreground">{t("customers.ui.selectionnez_une_conversation")}</p>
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
                      onDeleteConversation={handleDeleteSelectedCustomer}
                      isUpdating={isConversationActionPending}
                      isChannelAiPaused={isConversationChannelAiPaused(selectedConversation)}
                  />

                  <div
                      ref={messagesContainerRef}
                      onScroll={handleMessageViewportScroll}
                      data-composer={hasComposer}
                      className={`custom-scrollbar pt-4 ${styles.messages}`}
                  >
                    {isLoadingDetail && messages.length === 0 ? (
                        <LoadingState label={t("customers.ui.chargement_de_lhistorique")} />
                    ) : (
                        <div className={styles.messageThread}>
                          {isLoadingOlder && (
                              <div className="flex justify-center py-2">
                                <Loader2 className="h-4 w-4 animate-spin text-muted-foreground" />
                              </div>
                          )}
                          {(messages ?? []).map((message, index) => {
                            const prevMessage = index > 0 ? (messages ?? [])[index - 1] : null;
                            const prevDateStr = prevMessage ? formatMessageDate(prevMessage.createdAt, t, formatDate) : null;
                            const currDateStr = formatMessageDate(message.createdAt, t, formatDate);

                            const showSeparator = prevDateStr !== currDateStr;

                            return (
                                <React.Fragment key={message.id ?? `bubble-${index}-${message.role}`}>
                                  {showSeparator && (
                                      <div className={styles.daySeparator} role="separator" aria-label={currDateStr}>
                                        <span>{currDateStr}</span>
                                      </div>
                                  )}
                                  <ChatBubble message={message} conversationId={selectedConversation.id} {...getMessagePresentation(messages, index)} />
                                </React.Fragment>
                            );
                          })}
                          {messages.length === 0 && (
                              <div className="rounded-lg border border-border bg-card p-6 text-center text-sm font-semibold text-muted-foreground">
                                {t("customers.ui.les_messages_de_cette_conversation_apparaitront_ici")}</div>
                          )}
                        </div>
                    )}
                  </div>

                  {hasComposer ? (
                      <form onSubmit={handleSend} className={styles.composer}>
                        <ComposerGlass>
                          <textarea
                              ref={composerInputRef}
                              dir="auto"
                              value={draft}
                              onChange={(event) => setDraft(event.target.value)}
                              onKeyDown={handleDraftKeyDown}
                              rows={1}
                              aria-label={t("customers.ui.votre_message")}
                              disabled={!canSend}
                              aria-describedby={!canSend ? 'channel-composer-status' : undefined}
                              className={styles.composerInput}
                              placeholder={t("customers.ui.ecrire_un_message")}
                          />
                          <button
                              type="submit"
                              disabled={isSending || !draft.trim() || !canSend}
                              className={styles.sendButton}
                              aria-label={t("customers.ui.envoyer_le_message")}
                          >
                            {isSending ? <Loader2 className="h-5 w-5 animate-spin" /> : <Send className="h-5 w-5" />}
                          </button>
                        </ComposerGlass>
                        {!canSend && <div id="channel-composer-status" className="flex flex-wrap items-center justify-between gap-2 px-1 text-xs text-muted-foreground" role="status">
                          {isInstagram ? <>
                            <span>{instagram.isLoading ? t("customers.ui.verification_dinstagram") : instagram.isError ? t("customers.ui.connexion_instagram_indisponible_votre_brouillon_est_conserve") : instagram.data?.status === 'CONNECTED' ? t("customers.ui.cette_conversation_appartient_a_une_autre_connexion_instagram") : t("customers.ui.reconnectez_instagram_pour_envoyer_de_nouveaux_messages")}</span>
                            <Link href="/dashboard/settings#instagram-integration" className="ui-button ui-button--ghost min-h-11 shrink-0">{t("customers.ui.parametres_instagram")}</Link>
                          </> : <>
                            <span>{isWhatsAppLoading ? t("customers.ui.verification_de_whatsapp") : isWhatsAppError ? t("customers.ui.connexion_indisponible_votre_brouillon_est_conserve") : t("customers.ui.reconnectez_whatsapp_pour_envoyer_de_nouveaux_messages")}</span>
                            <Button type="button" variant="ghost" className="min-h-11 shrink-0" onClick={requestWhatsAppReconnect}>{t("customers.ui.reconnecter")}</Button>
                          </>}
                        </div>}
                      </form>
                  ) : selectedConversation.status === 'RESOLVED' ? (
                      <div className={`${styles.bottomBar} bg-slate-50/90 dark:bg-white/[0.03] border border-slate-200/80 dark:border-white/10`}>
                        <div className={`${styles.desktopAiHint} text-success`}>
                          <CheckCircle2 className="h-4 w-4 shrink-0" aria-hidden="true" />
                          {t("customers.ui.conversation_resolue")}</div>
                        <Button variant="primary" type="button" onClick={handleTakeover} disabled={isConversationActionPending}
                            className={styles.mobileTakeover}>
                          {isConversationActionPending ? <Loader2 className="h-4 w-4 animate-spin" /> : <UserCheck className="h-4 w-4" />}
                          {t("customers.ui.rouvrir_la_conversation")}</Button>
                      </div>
                  ) : isConversationChannelAiPaused(selectedConversation) && !(isInstagram && selectedConversation.status !== 'AI_HANDLING') ? (
                      <div className={`${styles.bottomBar} ${styles.bottomBarPaused}`} role="status">
                        <div className={styles.desktopAiHint}>
                          <PauseCircle className="h-4 w-4 shrink-0 text-amber-700" aria-hidden="true" />
                          <span>{t("customers.ui.ai_paused_banner")}</span>
                        </div>
                        <div className={styles.bottomBarActions}>
                          <Button variant="secondary" type="button" onClick={handleTakeover} disabled={isConversationActionPending}
                              className={styles.mobileTakeover}>
                            {isConversationActionPending ? <Loader2 className="h-4 w-4 animate-spin" /> : <UserCheck className="h-4 w-4" />}
                            {t("customers.ui.prendre_en_charge")}
                          </Button>
                          <Link
                            href={isInstagram ? '/dashboard/settings#instagram-integration' : '/dashboard/settings#whatsapp-integration'}
                            className={`ui-button ui-button--primary ${styles.mobileTakeover}`}
                          >
                            {t("customers.ui.reactiver_lia")}
                          </Link>
                        </div>
                      </div>
                  ) : (
                      <div className={`${styles.bottomBar} bg-slate-50/90 dark:bg-white/[0.03] border border-slate-200/80 dark:border-white/10`}>
                        <div className={styles.desktopAiHint}>
                          {isInstagram && selectedConversation.status !== 'AI_HANDLING' ? <><UserCheck className="h-4 w-4 shrink-0" aria-hidden="true" />{t("customers.ui.prenez_en_charge_cette_conversation_pour_repondre")}</> : <><Bot className="h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />{t("customers.ui.lia_gere_actuellement_cette_conversation")}</>}
                        </div>
                        <Button variant="primary" type="button" onClick={handleTakeover} disabled={isConversationActionPending}
                            className={styles.mobileTakeover}>
                          {isConversationActionPending ? <Loader2 className="h-4 w-4 animate-spin" /> : <UserCheck className="h-4 w-4" />}
                          {t("customers.ui.prendre_en_charge")}</Button>
                      </div>
                  )}
                </>
            )}
          </section>
          {selectedConversation && isDesktopPanelVisible && (
            <CustomerContextDialog
              key={`inline-${selectedConversation.id}`}
              mode="inline"
              conversation={selectedConversation}
              isChannelAiPaused={isConversationChannelAiPaused(selectedConversation)}
              onClose={() => setIsDesktopPanelVisible(false)}
              onEditCustomer={handleEditSelectedCustomer}
              onDeleteCustomer={handleDeleteSelectedCustomer}
            />
          )}
          {isContextOpen && selectedConversation && <CustomerContextDialog
            key={selectedConversation.id}
            conversation={selectedConversation}
            isChannelAiPaused={isConversationChannelAiPaused(selectedConversation)}
            onClose={hideContext}
            onEditCustomer={() => { hideContext(); handleEditSelectedCustomer(); }}
            onDeleteCustomer={() => { hideContext(); handleDeleteSelectedCustomer(); }}
          />}

        </div>
      </div>
  );
}
