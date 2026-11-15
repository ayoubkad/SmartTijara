'use client';

import type React from 'react';
import { useCallback, useEffect, useLayoutEffect, useMemo, useReducer, useRef, useState } from 'react';
import type { QueryClient } from '@tanstack/react-query';
import {
  authStorage,
  type ChatMessage,
  type ConversationChannel,
  type ConversationDetail,
  type ConversationSummary,
  getConversationDetail,
  type SessionSnapshot,
} from '@/lib/api';
import { customerOrderQueryKey } from '@/lib/customerOrders';
import { markConversationRealtime } from '@/lib/realtimeDiagnostics';
import { refreshQueriesAfterCurrentFetch } from '@/lib/refreshQueue';
import { conversationChannel } from '../utils/channelNavigation';
import { conversationIdKey } from '../utils/conversationIdKey';
import { type MessagesAction, messagesReducer, sortMessagesChronologically } from '../utils/messageThreadReducer';

export interface UseConversationThreadParams {
  session: SessionSnapshot;
  queryClient: QueryClient;
  conversations: ConversationSummary[];
  activeChannel: ConversationChannel;
  activeChannelRef: React.MutableRefObject<ConversationChannel>;
  selectedId: string | null;
  selectedIdRef: React.MutableRefObject<string | null>;
  mobileView: 'list' | 'conversation';
  setSelectedId: (id: string | null) => void;
  changeChannel: (channel: ConversationChannel) => void;
  updateConversation: (summary: ConversationSummary) => void;
  updateMessagePreview: (conversationId: string, message: ChatMessage) => void;
  reconcileAfterConnect: () => void;
  setError: (error: string | null) => void;
}

function isNewerOrEqualRevisionDetail(
  current: ConversationDetail | null,
  response: ConversationDetail,
  id: string,
  revisionMismatch: boolean,
): boolean {
  if (!current || current.summary.id !== id) return false;
  const currentTime = new Date(current.summary.lastActivity).getTime();
  const nextTime = new Date(response.summary.lastActivity).getTime();
  if (currentTime > nextTime) return true;
  return revisionMismatch && current.summary.lastActivity === response.summary.lastActivity;
}

function shouldKeepPreviousDetailSummary(
  prev: ConversationDetail | null,
  incoming: ConversationSummary,
  convKey: string,
  activeChannel: ConversationChannel,
): boolean {
  if (!prev || conversationIdKey(prev.summary.id) !== convKey) return true;
  if (conversationChannel(incoming) !== activeChannel) return true;
  return new Date(prev.summary.lastActivity).getTime() > new Date(incoming.lastActivity).getTime();
}

function isDisplayableThreadMessage(message: ChatMessage): boolean {
  if (!message.role) return false;
  return Boolean(message.content?.trim() || message.attachments?.length);
}

function isValidReconnectDetailResponse(ctx: {
  controller: AbortController;
  session: SessionSnapshot;
  selectedIdRef: React.MutableRefObject<string | null>;
  activeChannelRef: React.MutableRefObject<ConversationChannel>;
  id: string;
  channel: ConversationChannel;
  response: ConversationDetail;
}): boolean {
  if (ctx.controller.signal.aborted || !authStorage.isCurrentSession(ctx.session)) return false;
  if (ctx.selectedIdRef.current !== ctx.id || ctx.activeChannelRef.current !== ctx.channel) return false;
  return conversationChannel(ctx.response.summary) === ctx.channel;
}

function hasContainerDimensionsChanged(
  container: HTMLDivElement,
  size: { width: number; height: number } | null,
): boolean {
  if (!size) return false;
  return container.clientWidth !== size.width || container.clientHeight !== size.height;
}

function shouldFollowBottomOnResize(height: number, width: number, follow: boolean): boolean {
  if (height <= 0 || width <= 0) return false;
  return follow;
}

function useContainerResizeObserver(
  messagesContainerRef: React.RefObject<HTMLDivElement>,
  followMessagesRef: React.MutableRefObject<boolean>,
  messageViewportSizeRef: React.MutableRefObject<{ width: number; height: number } | null>,
  deps: { selectedId: string | null; selectedStatus: string | undefined; mobileView: 'list' | 'conversation' },
) {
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
      if (shouldFollowBottomOnResize(height, width, followMessagesRef.current)) {
        container.scrollTop = container.scrollHeight;
      }
    });
    observer.observe(container);
    return () => {
      observer.disconnect();
      messageViewportSizeRef.current = null;
    };
  }, [messagesContainerRef, followMessagesRef, messageViewportSizeRef, deps.selectedId, deps.selectedStatus, deps.mobileView]);
}

function useInitialScrollRestore(
  messagesContainerRef: React.RefObject<HTMLDivElement>,
  refs: {
    followMessagesRef: React.MutableRefObject<boolean>;
    mobileViewportRef: React.MutableRefObject<{ id: string; top: number; follow: boolean } | null>;
    olderViewportRef: React.MutableRefObject<{ height: number; top: number } | null>;
  },
  deps: { detailSummaryId: string | undefined; isLoadingDetail: boolean; mobileView: 'list' | 'conversation' },
) {
  useEffect(() => {
    if (deps.isLoadingDetail) return;
    const container = messagesContainerRef.current;
    if (!container) return;
    const saved = refs.mobileViewportRef.current;
    const restoreReading = Boolean(saved && saved.id === deps.detailSummaryId && !saved.follow);
    refs.followMessagesRef.current = !restoreReading;
    refs.olderViewportRef.current = null;
    container.scrollTop = restoreReading && saved ? saved.top : container.scrollHeight;
  }, [messagesContainerRef, refs, deps.detailSummaryId, deps.isLoadingDetail, deps.mobileView]);
}

function useMessagesScrollSync(
  messagesContainerRef: React.RefObject<HTMLDivElement>,
  followMessagesRef: React.MutableRefObject<boolean>,
  olderViewportRef: React.MutableRefObject<{ height: number; top: number } | null>,
  deps: { messages: ChatMessage[]; selectedId: string | null; conversations: ConversationSummary[] },
) {
  useLayoutEffect(() => {
    const container = messagesContainerRef.current;
    if (!container) return;
    const previous = olderViewportRef.current;
    if (previous) {
      container.scrollTop = previous.top + container.scrollHeight - previous.height;
      olderViewportRef.current = null;
    } else if (followMessagesRef.current) {
      container.scrollTop = container.scrollHeight;
    }
  }, [messagesContainerRef, followMessagesRef, olderViewportRef, deps.messages]);

  useLayoutEffect(() => {
    if (deps.selectedId) markConversationRealtime('CONVERSATION_RENDERED', deps.selectedId);
  }, [deps.messages, deps.selectedId, deps.conversations]);
}

function useThreadViewportEffects(params: {
  selectedId: string | null;
  selectedStatus: string | undefined;
  mobileView: 'list' | 'conversation';
  detailSummaryId: string | undefined;
  isLoadingDetail: boolean;
  messages: ChatMessage[];
  conversations: ConversationSummary[];
}) {
  const messagesContainerRef = useRef<HTMLDivElement>(null);
  const followMessagesRef = useRef(true);
  const messageViewportSizeRef = useRef<{ width: number; height: number } | null>(null);
  const mobileViewportRef = useRef<{ id: string; top: number; follow: boolean } | null>(null);
  const olderViewportRef = useRef<{ height: number; top: number } | null>(null);

  useContainerResizeObserver(messagesContainerRef, followMessagesRef, messageViewportSizeRef, {
    selectedId: params.selectedId,
    selectedStatus: params.selectedStatus,
    mobileView: params.mobileView,
  });
  useInitialScrollRestore(
    messagesContainerRef,
    { followMessagesRef, mobileViewportRef, olderViewportRef },
    { detailSummaryId: params.detailSummaryId, isLoadingDetail: params.isLoadingDetail, mobileView: params.mobileView },
  );
  useMessagesScrollSync(messagesContainerRef, followMessagesRef, olderViewportRef, {
    messages: params.messages,
    selectedId: params.selectedId,
    conversations: params.conversations,
  });

  const saveMobileViewport = useCallback((id: string | null) => {
    const container = messagesContainerRef.current;
    if (container && id) {
      mobileViewportRef.current = { id, top: container.scrollTop, follow: followMessagesRef.current };
    }
  }, []);

  return { messagesContainerRef, followMessagesRef, messageViewportSizeRef, olderViewportRef, saveMobileViewport };
}

function applyDetailFetchResult(params: {
  response: ConversationDetail;
  cancelled: boolean;
  session: SessionSnapshot;
  activeChannel: ConversationChannel;
  activeChannelRef: React.MutableRefObject<ConversationChannel>;
  changeChannel: (channel: ConversationChannel) => void;
  setSelectedId: (id: string | null) => void;
  setDetail: React.Dispatch<React.SetStateAction<ConversationDetail | null>>;
  dispatchMessages: React.Dispatch<MessagesAction>;
}) {
  if (params.cancelled || !authStorage.isCurrentSession(params.session)) return;
  if (params.activeChannelRef.current !== params.activeChannel) return;
  if (conversationChannel(params.response.summary) !== params.activeChannel) {
    params.changeChannel(conversationChannel(params.response.summary));
    params.setSelectedId(params.response.summary.id);
    return;
  }
  params.setDetail(params.response);
  params.dispatchMessages({ type: 'INITIALIZE', messages: params.response.messages });
}

function cleanupPendingDetailRequests(
  controller: AbortController,
  olderRef: React.MutableRefObject<AbortController | null>,
  reconnectRef: React.MutableRefObject<AbortController | null>,
): void {
  controller.abort();
  olderRef.current?.abort();
  reconnectRef.current?.abort();
}

function useDetailErrorReporter(session: SessionSnapshot, setError: (error: string | null) => void) {
  return useCallback((cancelled: boolean) => {
    if (!cancelled && authStorage.isCurrentSession(session)) {
      setError('customers.ui.impossible_de_charger_lhistorique_reessayez');
    }
  }, [session, setError]);
}

function runConversationDetailFetch(ctx: {
  selectedId: string;
  activeChannel: ConversationChannel;
  activeChannelRef: React.MutableRefObject<ConversationChannel>;
  session: SessionSnapshot;
  signal: AbortSignal;
  isCancelled: () => boolean;
  changeChannel: (channel: ConversationChannel) => void;
  setSelectedId: (id: string | null) => void;
  setDetail: React.Dispatch<React.SetStateAction<ConversationDetail | null>>;
  dispatchMessages: React.Dispatch<MessagesAction>;
  setIsLoadingDetail: React.Dispatch<React.SetStateAction<boolean>>;
  handleDetailError: (cancelled: boolean) => void;
}) {
  ctx.setIsLoadingDetail(true);
  void getConversationDetail(ctx.selectedId, null, 20, Date.now(), ctx.signal)
    .then((response) => applyDetailFetchResult({
      response,
      cancelled: ctx.isCancelled(),
      session: ctx.session,
      activeChannel: ctx.activeChannel,
      activeChannelRef: ctx.activeChannelRef,
      changeChannel: ctx.changeChannel,
      setSelectedId: ctx.setSelectedId,
      setDetail: ctx.setDetail,
      dispatchMessages: ctx.dispatchMessages,
    }))
    .catch(() => ctx.handleDetailError(ctx.isCancelled()))
    .finally(() => {
      if (!ctx.isCancelled() && authStorage.isCurrentSession(ctx.session)) ctx.setIsLoadingDetail(false);
    });
}

function useConversationDetailLoader(params: {
  selectedId: string | null;
  selectedMessageOwner: string | null;
  activeChannel: ConversationChannel;
  activeChannelRef: React.MutableRefObject<ConversationChannel>;
  session: SessionSnapshot;
  messagesOwnerRef: React.MutableRefObject<string | null>;
  olderRequestRef: React.MutableRefObject<AbortController | null>;
  reconnectDetailRequest: React.MutableRefObject<AbortController | null>;
  dispatchMessages: React.Dispatch<MessagesAction>;
  setDetail: React.Dispatch<React.SetStateAction<ConversationDetail | null>>;
  setIsLoadingDetail: React.Dispatch<React.SetStateAction<boolean>>;
  setIsLoadingOlder: React.Dispatch<React.SetStateAction<boolean>>;
  changeChannel: (channel: ConversationChannel) => void;
  setSelectedId: (id: string | null) => void;
  setError: (error: string | null) => void;
}) {
  const {
    selectedId, selectedMessageOwner, activeChannel, activeChannelRef, session,
    messagesOwnerRef, olderRequestRef, reconnectDetailRequest, dispatchMessages,
    setDetail, setIsLoadingDetail, setIsLoadingOlder, changeChannel, setSelectedId, setError,
  } = params;

  const resetDetailBeforeFetch = useCallback(() => {
    messagesOwnerRef.current = selectedMessageOwner;
    dispatchMessages({ type: 'CLEAR' });
    olderRequestRef.current?.abort();
    reconnectDetailRequest.current?.abort();
    olderRequestRef.current = null;
    setIsLoadingOlder(false);
  }, [selectedMessageOwner, messagesOwnerRef, dispatchMessages, olderRequestRef, reconnectDetailRequest, setIsLoadingOlder]);

  const handleDetailError = useDetailErrorReporter(session, setError);

  useLayoutEffect(() => {
    resetDetailBeforeFetch();
    if (!selectedId) {
      setDetail(null);
      setIsLoadingDetail(false);
      return;
    }
    const controller = new AbortController();
    const olderRef = olderRequestRef;
    const reconnectRef = reconnectDetailRequest;
    let cancelled = false;
    runConversationDetailFetch({
      selectedId, activeChannel, activeChannelRef, session, signal: controller.signal,
      isCancelled: () => cancelled, changeChannel, setSelectedId, setDetail,
      dispatchMessages, setIsLoadingDetail, handleDetailError,
    });
    return () => {
      cancelled = true;
      cleanupPendingDetailRequests(controller, olderRef, reconnectRef);
    };
  }, [
    resetDetailBeforeFetch, handleDetailError, selectedId, activeChannel, activeChannelRef, session,
    olderRequestRef, reconnectDetailRequest, dispatchMessages,
    setDetail, setIsLoadingDetail, changeChannel, setSelectedId,
  ]);
}

function useStreamOnConnected(params: {
  session: SessionSnapshot;
  queryClient: QueryClient;
  selectedIdRef: React.MutableRefObject<string | null>;
  activeChannelRef: React.MutableRefObject<ConversationChannel>;
  reconnectDetailRequest: React.MutableRefObject<AbortController | null>;
  detailRevision: React.MutableRefObject<number>;
  reconcileAfterConnect: () => void;
  updateConversation: (summary: ConversationSummary) => void;
  setDetail: React.Dispatch<React.SetStateAction<ConversationDetail | null>>;
  dispatchMessages: React.Dispatch<MessagesAction>;
}) {
  const {
    session, queryClient, selectedIdRef, activeChannelRef, reconnectDetailRequest,
    detailRevision, reconcileAfterConnect, updateConversation, setDetail, dispatchMessages,
  } = params;

  return useCallback(() => {
    reconcileAfterConnect();
    const id = selectedIdRef.current;
    const channel = activeChannelRef.current;
    if (!id || !authStorage.isCurrentSession(session)) return;
    void queryClient.invalidateQueries({ queryKey: customerOrderQueryKey(session, id) });
    reconnectDetailRequest.current?.abort();
    const controller = new AbortController();
    reconnectDetailRequest.current = controller;
    const revision = detailRevision.current;
    void getConversationDetail(id, null, 20, undefined, controller.signal).then((response) => {
      if (!isValidReconnectDetailResponse({ controller, session, selectedIdRef, activeChannelRef, id, channel, response })) {
        return;
      }
      updateConversation(response.summary);
      setDetail((current) => isNewerOrEqualRevisionDetail(current, response, id, revision !== detailRevision.current)
        ? { ...response, summary: current!.summary }
        : response);
      dispatchMessages({ type: 'INITIALIZE', messages: response.messages });
    }).catch(() => {});
  }, [reconcileAfterConnect, activeChannelRef, selectedIdRef, session, updateConversation, queryClient, reconnectDetailRequest, detailRevision, setDetail, dispatchMessages]);
}

function useStreamOnConversation(params: {
  session: SessionSnapshot;
  queryClient: QueryClient;
  selectedIdRef: React.MutableRefObject<string | null>;
  activeChannelRef: React.MutableRefObject<ConversationChannel>;
  deletedConversationIds: React.MutableRefObject<Set<string>>;
  detailRevision: React.MutableRefObject<number>;
  updateConversation: (summary: ConversationSummary) => void;
  setDetail: React.Dispatch<React.SetStateAction<ConversationDetail | null>>;
}) {
  const {
    session, queryClient, selectedIdRef, activeChannelRef,
    deletedConversationIds, detailRevision, updateConversation, setDetail,
  } = params;

  return useCallback((incomingSummary: ConversationSummary) => {
    const convKey = conversationIdKey(incomingSummary.id);
    if (deletedConversationIds.current.has(convKey)) return;
    if (conversationIdKey(selectedIdRef.current) === convKey) detailRevision.current++;
    updateConversation(incomingSummary);
    setDetail((prev) => shouldKeepPreviousDetailSummary(prev, incomingSummary, convKey, activeChannelRef.current)
      ? prev
      : { ...prev!, summary: incomingSummary });
    if (selectedIdRef.current === incomingSummary.id) {
      void queryClient.invalidateQueries({ queryKey: customerOrderQueryKey(session, incomingSummary.id) });
    }
  }, [updateConversation, activeChannelRef, selectedIdRef, queryClient, session, deletedConversationIds, detailRevision, setDetail]);
}

function useStreamOnMessage(params: {
  session: SessionSnapshot;
  queryClient: QueryClient;
  selectedIdRef: React.MutableRefObject<string | null>;
  deletedConversationIds: React.MutableRefObject<Set<string>>;
  updateMessagePreview: (conversationId: string, message: ChatMessage) => void;
  dispatchMessages: React.Dispatch<MessagesAction>;
}) {
  const { session, queryClient, selectedIdRef, deletedConversationIds, updateMessagePreview, dispatchMessages } = params;

  return useCallback((conversationId: string, message: ChatMessage) => {
    const convKey = conversationIdKey(conversationId);
    if (deletedConversationIds.current.has(convKey)) return;
    updateMessagePreview(conversationId, message);
    if (conversationIdKey(selectedIdRef.current) === convKey && isDisplayableThreadMessage(message)) {
      dispatchMessages({ type: 'UPSERT', message, conversationId });
    }
    if (selectedIdRef.current === conversationId) {
      void queryClient.invalidateQueries({ queryKey: customerOrderQueryKey(session, conversationId) });
    }
  }, [queryClient, updateMessagePreview, selectedIdRef, session, deletedConversationIds, dispatchMessages]);
}

function useStreamOnOrder(params: {
  session: SessionSnapshot;
  queryClient: QueryClient;
  selectedIdRef: React.MutableRefObject<string | null>;
}) {
  const { session, queryClient, selectedIdRef } = params;

  return useCallback((event: { orderId: string; conversationId?: string }) => {
    const id = selectedIdRef.current;
    if (!id || !authStorage.isCurrentSession(session)) return;
    if (event.conversationId && event.conversationId !== id) return;
    void refreshQueriesAfterCurrentFetch(queryClient, customerOrderQueryKey(session, id)).catch(() => {});
  }, [queryClient, selectedIdRef, session]);
}

function useThreadPagination(params: {
  selectedId: string | null;
  selectedIdRef: React.MutableRefObject<string | null>;
  nextCursor: string | null | undefined;
  isLoadingOlder: boolean;
  setIsLoadingOlder: React.Dispatch<React.SetStateAction<boolean>>;
  session: SessionSnapshot;
  olderRequestRef: React.MutableRefObject<AbortController | null>;
  messagesContainerRef: React.RefObject<HTMLDivElement>;
  followMessagesRef: React.MutableRefObject<boolean>;
  messageViewportSizeRef: React.MutableRefObject<{ width: number; height: number } | null>;
  olderViewportRef: React.MutableRefObject<{ height: number; top: number } | null>;
  setDetail: React.Dispatch<React.SetStateAction<ConversationDetail | null>>;
  dispatchMessages: React.Dispatch<MessagesAction>;
  setError: (error: string | null) => void;
}) {
  const {
    selectedId, selectedIdRef, nextCursor, isLoadingOlder, setIsLoadingOlder,
    session, olderRequestRef, messagesContainerRef, followMessagesRef,
    messageViewportSizeRef, olderViewportRef, setDetail, dispatchMessages, setError,
  } = params;

  const loadOlderMessages = useCallback(async () => {
    if (!selectedId || !nextCursor || isLoadingOlder) return;
    const controller = new AbortController();
    olderRequestRef.current = controller;
    try {
      setIsLoadingOlder(true);
      const response = await getConversationDetail(selectedId, nextCursor, 20, undefined, controller.signal);
      if (controller.signal.aborted || !authStorage.isCurrentSession(session) || selectedIdRef.current !== selectedId) {
        return;
      }
      setDetail((current) => (!current || current.summary.id !== selectedId
        ? current
        : { summary: response.summary, messages: [], nextCursor: response.nextCursor }));
      const container = messagesContainerRef.current;
      if (container) olderViewportRef.current = { height: container.scrollHeight, top: container.scrollTop };
      dispatchMessages({ type: 'SET_MESSAGES', messages: response.messages });
    } catch {
      if (!controller.signal.aborted && authStorage.isCurrentSession(session)) {
        setError('customers.ui.impossible_de_charger_les_messages_precedents');
      }
    } finally {
      if (olderRequestRef.current === controller) {
        olderRequestRef.current = null;
        if (authStorage.isCurrentSession(session)) setIsLoadingOlder(false);
      }
    }
  }, [nextCursor, isLoadingOlder, selectedId, selectedIdRef, session, setError, messagesContainerRef, olderViewportRef, olderRequestRef, setIsLoadingOlder, setDetail, dispatchMessages]);

  return useCallback((event: React.UIEvent<HTMLDivElement>) => {
    const container = event.currentTarget;
    if (hasContainerDimensionsChanged(container, messageViewportSizeRef.current)) return;
    followMessagesRef.current = container.scrollHeight - container.scrollTop - container.clientHeight < 140;
    if (container.scrollTop < 48) {
      void loadOlderMessages();
    }
  }, [loadOlderMessages, followMessagesRef, messageViewportSizeRef]);
}

function useSelectedConversationMemo(
  conversations: ConversationSummary[],
  detail: ConversationDetail | null,
  selectedId: string | null,
) {
  return useMemo(() => {
    if (!selectedId) return null;
    const inList = conversations.find((c) => conversationIdKey(c.id) === conversationIdKey(selectedId));
    if (inList) return inList;
    if (detail && conversationIdKey(detail.summary.id) === conversationIdKey(selectedId)) {
      return detail.summary;
    }
    return null;
  }, [conversations, detail, selectedId]);
}

export function useConversationThread(params: UseConversationThreadParams) {
  const [detail, setDetail] = useState<ConversationDetail | null>(null);
  const [messagesMap, dispatchMessages] = useReducer(messagesReducer, new Map<string, ChatMessage>());
  const [isLoadingDetail, setIsLoadingDetail] = useState(false);
  const [isLoadingOlder, setIsLoadingOlder] = useState(false);

  const messagesOwnerRef = useRef<string | null>(null);
  const deletedConversationIds = useRef<Set<string>>(new Set());
  const seenStreamMessageKeys = useRef<Map<string, Set<string>>>(new Map());
  const olderRequestRef = useRef<AbortController | null>(null);
  const reconnectDetailRequest = useRef<AbortController | null>(null);
  const detailRevision = useRef(0);

  const selectedMessageOwner = params.selectedId ? `${params.activeChannel}:${conversationIdKey(params.selectedId)}` : null;
  const messages = useMemo(() => {
    if (!selectedMessageOwner || messagesOwnerRef.current !== selectedMessageOwner) return [];
    return sortMessagesChronologically(messagesMap);
  }, [messagesMap, selectedMessageOwner]);

  const selectedConversation = useSelectedConversationMemo(params.conversations, detail, params.selectedId);
  const viewport = useThreadViewportEffects({
    selectedId: params.selectedId,
    selectedStatus: selectedConversation?.status,
    mobileView: params.mobileView,
    detailSummaryId: detail?.summary.id,
    isLoadingDetail,
    messages,
    conversations: params.conversations,
  });

  useEffect(() => {
    deletedConversationIds.current.clear();
    seenStreamMessageKeys.current.clear();
  }, [params.session.sellerId, params.session.generation]);

  useEffect(() => {
    setDetail(null);
    dispatchMessages({ type: 'CLEAR' });
  }, [params.activeChannel]);

  useConversationDetailLoader({
    selectedId: params.selectedId,
    selectedMessageOwner,
    activeChannel: params.activeChannel,
    activeChannelRef: params.activeChannelRef,
    session: params.session,
    messagesOwnerRef,
    olderRequestRef,
    reconnectDetailRequest,
    dispatchMessages,
    setDetail,
    setIsLoadingDetail,
    setIsLoadingOlder,
    changeChannel: params.changeChannel,
    setSelectedId: params.setSelectedId,
    setError: params.setError,
  });

  const onConnected = useStreamOnConnected({
    session: params.session,
    queryClient: params.queryClient,
    selectedIdRef: params.selectedIdRef,
    activeChannelRef: params.activeChannelRef,
    reconnectDetailRequest,
    detailRevision,
    reconcileAfterConnect: params.reconcileAfterConnect,
    updateConversation: params.updateConversation,
    setDetail,
    dispatchMessages,
  });
  const onConversation = useStreamOnConversation({
    session: params.session,
    queryClient: params.queryClient,
    selectedIdRef: params.selectedIdRef,
    activeChannelRef: params.activeChannelRef,
    deletedConversationIds,
    detailRevision,
    updateConversation: params.updateConversation,
    setDetail,
  });
  const onMessage = useStreamOnMessage({
    session: params.session,
    queryClient: params.queryClient,
    selectedIdRef: params.selectedIdRef,
    deletedConversationIds,
    updateMessagePreview: params.updateMessagePreview,
    dispatchMessages,
  });
  const onOrder = useStreamOnOrder({
    session: params.session,
    queryClient: params.queryClient,
    selectedIdRef: params.selectedIdRef,
  });
  const streamHandlers = useMemo(
    () => ({ onConnected, onConversation, onMessage, onOrder }),
    [onConnected, onConversation, onMessage, onOrder],
  );

  const handleMessageViewportScroll = useThreadPagination({
    selectedId: params.selectedId,
    selectedIdRef: params.selectedIdRef,
    nextCursor: detail?.nextCursor,
    isLoadingOlder,
    setIsLoadingOlder,
    session: params.session,
    olderRequestRef,
    messagesContainerRef: viewport.messagesContainerRef,
    followMessagesRef: viewport.followMessagesRef,
    messageViewportSizeRef: viewport.messageViewportSizeRef,
    olderViewportRef: viewport.olderViewportRef,
    setDetail,
    dispatchMessages,
    setError: params.setError,
  });

  const markDeletedConversation = useCallback((convKey: string) => {
    deletedConversationIds.current.add(convKey);
    seenStreamMessageKeys.current.delete(convKey);
  }, []);

  return {
    detail,
    setDetail,
    messages,
    dispatchMessages,
    selectedConversation,
    isLoadingDetail,
    isLoadingOlder,
    messagesContainerRef: viewport.messagesContainerRef,
    saveMobileViewport: viewport.saveMobileViewport,
    handleMessageViewportScroll,
    markDeletedConversation,
    streamHandlers,
  };
}
