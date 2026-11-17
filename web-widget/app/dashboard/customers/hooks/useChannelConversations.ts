'use client';

import { useCallback, useEffect, useRef, useState } from 'react';
import { authStorage, getConversationDetail, listConversationCounts, listConversations, type ChatMessage, type ConversationChannel, type ConversationCounts, type ConversationStatusFilter, type ConversationSummary, type SessionSnapshot } from '@/lib/api';
import { markConversationRealtime } from '@/lib/realtimeDiagnostics';
import { createRefreshQueue } from '@/lib/refreshQueue';
import { conversationIdKey } from '../utils/conversationIdKey';
import { mergeConversation, mergeConversationLists } from '../utils/mergeConversation';
import { channelNavigationUrl, conversationChannel, readChannelNavigation } from '../utils/channelNavigation';

const PAGE_SIZE = 20;
type Setter<T> = T | ((current: T) => T);
export interface ChannelContext {
  status: ConversationStatusFilter;
  search: string;
  conversations: ConversationSummary[];
  selectedId: string | null;
  page: number;
  hasMore: boolean;
  counts: ConversationCounts | null;
  initialized: boolean;
  loading: boolean;
  error: string | null;
}
const emptyContext = (): ChannelContext => ({ status: 'ALL', search: '', conversations: [], selectedId: null, page: 0, hasMore: false, counts: null, initialized: false, loading: true, error: null });
const emptyContexts = () => ({ WHATSAPP: emptyContext(), INSTAGRAM: emptyContext() });

function bindNavigationListeners(onSync: () => void): () => void {
  window.addEventListener('popstate', onSync);
  window.addEventListener('smarttijara:query-sync', onSync);
  return () => {
    window.removeEventListener('popstate', onSync);
    window.removeEventListener('smarttijara:query-sync', onSync);
  };
}

function abortAndClear(controllers: Map<unknown, AbortController>) {
  controllers.forEach(controller => controller.abort());
  controllers.clear();
}

/** One shared chat screen, with independently cached browsing state for each platform. */
export function useChannelConversations(session: SessionSnapshot) {
  const sessionKey = `${session.sellerId}:${session.generation}`;
  const contextSession = useRef(sessionKey);
  const currentSession = contextSession.current === sessionKey;
  const [contexts, setContexts] = useState(emptyContexts);
  const contextsRef = useRef(contexts);
  const [activeChannel, setActiveChannel] = useState<ConversationChannel>('WHATSAPP');
  const activeChannelRef = useRef(activeChannel);
  const [ready, setReady] = useState(false);
  const listRequest = useRef<AbortController | null>(null);
  const navigationRequest = useRef<AbortController | null>(null);
  const countRequests = useRef(new Map<ConversationChannel, AbortController>());
  const countsQueue = useRef<ReturnType<typeof createRefreshQueue> | null>(null);
  const pendingCounts = useRef(new Set<ConversationChannel>());
  const revisions = useRef({ WHATSAPP: 0, INSTAGRAM: 0 });
  const summaryRevisions = useRef(new Map<string, number>());
  const latestSummaries = useRef(new Map<string, ConversationSummary>());
  const reconciliationRequests = useRef(new Map<ConversationChannel, AbortController>());
  const missingSummaryRequests = useRef(new Map<string, AbortController>());

  const patch = useCallback((channel: ConversationChannel, update: (current: ChannelContext) => ChannelContext) => {
    const next = { ...contextsRef.current, [channel]: update(contextsRef.current[channel]) };
    contextsRef.current = next;
    setContexts(next);
  }, []);
  const writeNavigation = useCallback((channel: ConversationChannel, context: ChannelContext, replace = false) => {
    const url = channelNavigationUrl(window.location.href, channel, context.status, context.selectedId);
    const current = `${window.location.pathname}${window.location.search}${window.location.hash}`;
    if (url !== current) window.history[replace ? 'replaceState' : 'pushState'](null, '', url);
  }, []);
  const changeChannel = useCallback((channel: ConversationChannel) => {
    if (activeChannelRef.current === channel) return;
    navigationRequest.current?.abort();
    listRequest.current?.abort();
    patch(activeChannelRef.current, current => ({ ...current, loading: false }));
    activeChannelRef.current = channel;
    setActiveChannel(channel);
    writeNavigation(channel, contextsRef.current[channel]);
  }, [writeNavigation, patch]);

  useEffect(() => {
    let active = true;
    const requests = countRequests.current;
    const reconciliations = reconciliationRequests.current;
    const missingSummaries = missingSummaryRequests.current;
    contextSession.current = sessionKey;
    contextsRef.current = emptyContexts();
    revisions.current = { WHATSAPP: 0, INSTAGRAM: 0 };
    latestSummaries.current.clear();
    summaryRevisions.current.clear();
    setContexts(contextsRef.current);
    setReady(false);
    const readNavigation = async (initial: boolean) => {
      navigationRequest.current?.abort();
      listRequest.current?.abort();
      patch(activeChannelRef.current, current => ({ ...current, loading: !current.initialized }));
      const controller = new AbortController();
      navigationRequest.current = controller;
      const navigation = readChannelNavigation(window.location.search);
      let channel = navigation.channel ?? 'WHATSAPP';
      if (navigation.selectedId && session.sellerId) {
        try {
          const response = await getConversationDetail(navigation.selectedId, null, 20, undefined, controller.signal);
          channel = conversationChannel(response.summary);
        } catch {
          // Unavailable or unowned links never retain another seller's selection.
          navigation.selectedId = null;
        }
      }
      if (!active || controller.signal.aborted || !authStorage.isCurrentSession(session)) return;
      activeChannelRef.current = channel;
      setActiveChannel(channel);
      patch(channel, current => ({ ...current,
        loading: !current.initialized,
        ...(navigation.status && navigation.status !== current.status ? { status: navigation.status, conversations: [], page: 0, hasMore: false, initialized: false, loading: true } : {}),
        selectedId: navigation.selectedId ?? (initial ? null : current.selectedId),
      }));
      setReady(true);
      if (initial) writeNavigation(channel, contextsRef.current[channel], true);
    };
    void readNavigation(true);
    const unbindNavigation = bindNavigationListeners(() => { void readNavigation(false); });
    return () => {
      active = false;
      navigationRequest.current?.abort();
      listRequest.current?.abort();
      abortAndClear(requests);
      abortAndClear(reconciliations);
      abortAndClear(missingSummaries);
      unbindNavigation();
    };
  }, [session, sessionKey, patch, writeNavigation]);

  const loadConversations = useCallback(async (pageToLoad = 0) => {
    if (!ready || !session.sellerId) return;
    listRequest.current?.abort();
    const controller = new AbortController();
    listRequest.current = controller;
    const channel = activeChannelRef.current;
    reconciliationRequests.current.get(channel)?.abort();
    reconciliationRequests.current.delete(channel);
    const status = contextsRef.current[channel].status;
    const revision = revisions.current[channel];
    patch(channel, current => ({ ...current, loading: true, error: null }));
    try {
      const response = await listConversations(status, pageToLoad, PAGE_SIZE, controller.signal, channel);
      if (controller.signal.aborted || listRequest.current !== controller || !authStorage.isCurrentSession(session)
        || activeChannelRef.current !== channel || contextsRef.current[channel].status !== status) return;
      patch(channel, current => {
        const items = response.content.filter(item => conversationChannel(item) === channel);
        const returnedIds = new Set(items.map(item => conversationIdKey(item.id)));
        const live = pageToLoad === 0 && current.page === 0 && current.initialized
          ? current.conversations.filter(item => returnedIds.has(conversationIdKey(item.id))
            || (summaryRevisions.current.get(conversationIdKey(item.id)) ?? 0) > revision)
          : current.conversations;
        const newerLiveIds = new Set(current.conversations.filter(item => (summaryRevisions.current.get(conversationIdKey(item.id)) ?? 0) > revision)
          .map(item => conversationIdKey(item.id)));
        const conversations = pageToLoad === 0
          ? mergeConversationLists(items, live, status, newerLiveIds)
          : mergeConversationLists(current.conversations, items, status);
        conversations.forEach(item => latestSummaries.current.set(conversationIdKey(item.id), item));
        return { ...current, conversations, page: pageToLoad, hasMore: !response.last, initialized: true };
      });
    } catch {
      if (!controller.signal.aborted && authStorage.isCurrentSession(session) && activeChannelRef.current === channel) {
        patch(channel, current => ({ ...current, initialized: true, error: "customers.ui.impossible_de_charger_les_conversations_actualisez_la_liste_pour_reessayer" }));
      }
    } finally {
      if (listRequest.current === controller) {
        listRequest.current = null;
        if (!controller.signal.aborted && authStorage.isCurrentSession(session)) {
          patch(channel, current => ({ ...current, loading: false }));
        }
      }
    }
  }, [ready, session, patch]);

  const currentStatus = contexts[activeChannel].status;
  useEffect(() => {
    if (ready && !contextsRef.current[activeChannel].initialized) void loadConversations(0);
    return () => listRequest.current?.abort();
  }, [ready, activeChannel, currentStatus, loadConversations]);

  useEffect(() => {
    let active = true;
    pendingCounts.current.clear();
    const refreshes = createRefreshQueue(async () => {
      const channels = [...pendingCounts.current];
      pendingCounts.current.clear();
      await Promise.all(channels.map(async channel => {
        if (!active || !authStorage.isCurrentSession(session) || !session.sellerId) return;
        countRequests.current.get(channel)?.abort();
        const controller = new AbortController();
        countRequests.current.set(channel, controller);
        const revision = revisions.current[channel];
        try {
          const response = await listConversationCounts(controller.signal, channel);
          if (active && !controller.signal.aborted && authStorage.isCurrentSession(session)
            && revision === revisions.current[channel]) patch(channel, current => ({ ...current, counts: response }));
        } catch { /* Reconciled by the next event or explicit refresh. */ }
      }));
    }, 100);
    countsQueue.current = refreshes;
    return () => { active = false; refreshes.dispose(); if (countsQueue.current === refreshes) countsQueue.current = null; };
  }, [session, patch]);

  const loadCounts = useCallback(async (channel = activeChannelRef.current) => {
    pendingCounts.current.add(channel);
    await countsQueue.current?.request();
  }, []);
  useEffect(() => { if (ready) void loadCounts(activeChannel); }, [ready, activeChannel, loadCounts]);

  const setActiveStatus = useCallback((status: ConversationStatusFilter) => {
    const channel = activeChannelRef.current;
    if (contextsRef.current[channel].status === status) return;
    listRequest.current?.abort();
    patch(channel, current => ({ ...current, status, conversations: [], page: 0, hasMore: false, initialized: false, loading: true, error: null }));
    writeNavigation(channel, contextsRef.current[channel]);
  }, [patch, writeNavigation]);
  const setSearchQuery = useCallback((search: string) => patch(activeChannelRef.current, current => ({ ...current, search })), [patch]);
  const setSelectedId = useCallback((selectedId: string | null) => {
    const channel = activeChannelRef.current;
    patch(channel, current => ({ ...current, selectedId }));
    writeNavigation(channel, contextsRef.current[channel], true);
  }, [patch, writeNavigation]);
  const setConversations = useCallback((value: Setter<ConversationSummary[]>) => {
    patch(activeChannelRef.current, current => ({ ...current, conversations: typeof value === 'function' ? value(current.conversations) : value }));
  }, [patch]);
  const updateConversation = useCallback((summary: ConversationSummary) => {
    if (!authStorage.isCurrentSession(session)) return;
    const channel = conversationChannel(summary);
    const id = conversationIdKey(summary.id);
    const previous = latestSummaries.current.get(id) ?? contextsRef.current[channel].conversations.find(item => conversationIdKey(item.id) === id);
    if (previous && new Date(previous.lastActivity).getTime() > new Date(summary.lastActivity).getTime()) return;
    latestSummaries.current.set(id, summary);
    summaryRevisions.current.set(id, ++revisions.current[channel]);
    patch(channel, current => ({ ...current, conversations: mergeConversation(current.conversations, summary, current.status) }));
    markConversationRealtime('CACHE_UPDATED', summary.id);
    void loadCounts(channel);
  }, [patch, loadCounts, session]);

  const updateMessagePreview = useCallback((conversationId: string, message: ChatMessage) => {
    if (!authStorage.isCurrentSession(session)) return;
    // The server advances conversation activity only after provider acceptance.
    // A pending/failed AI bubble must not hide the older authoritative failure
    // summary or move an unsent response to the top of the inbox.
    if (message.role === 'AI' && ['SENDING', 'FAILED'].includes(message.deliveryStatus ?? '')) return;
    const id = conversationIdKey(conversationId);
    const current = latestSummaries.current.get(id) ?? Object.values(contextsRef.current)
      .flatMap(context => context.conversations).find(summary => conversationIdKey(summary.id) === id);
    if (current) {
      if (message.createdAt && new Date(message.createdAt).getTime() >= new Date(current.lastActivity).getTime()) {
        updateConversation({ ...current, lastMessage: message.content, lastMessageRole: message.role,
          lastMessageId: message.id, lastActivity: message.createdAt });
      }
      return;
    }
    // A message event has no channel/identity metadata. Resolve only that owned
    // conversation when its companion summary has not yet reached the browser.
    if (missingSummaryRequests.current.has(id)) return;
    const controller = new AbortController();
    missingSummaryRequests.current.set(id, controller);
    void getConversationDetail(conversationId, null, 1, undefined, controller.signal).then(detail => {
      if (!controller.signal.aborted && authStorage.isCurrentSession(session)) updateConversation(detail.summary);
    }).catch(() => { /* The summary event or reconnect snapshot can recover this lookup. */ })
      .finally(() => { if (missingSummaryRequests.current.get(id) === controller) missingSummaryRequests.current.delete(id); });
  }, [session, updateConversation]);

  const reconcileAfterConnect = useCallback(() => {
    if (!ready || !session.sellerId || !authStorage.isCurrentSession(session)) return;
    listRequest.current?.abort();
    listRequest.current = null;
    patch(activeChannelRef.current, current => ({ ...current, loading: !current.initialized }));
    (['WHATSAPP', 'INSTAGRAM'] as ConversationChannel[]).forEach(channel => {
      const context = contextsRef.current[channel];
      if (!context.initialized && channel !== activeChannelRef.current) return;
      reconciliationRequests.current.get(channel)?.abort();
      const controller = new AbortController();
      reconciliationRequests.current.set(channel, controller);
      const status = context.status, revision = revisions.current[channel], lastPage = context.page;
      void (async () => {
        const items: ConversationSummary[] = [];
        let page = 0, hasMore = false;
        // Rebuild only pages already loaded, so removed records do not live
        // forever in the cache and a reconnect preserves the browsing depth.
        for (; page <= lastPage; page++) {
          const response = await listConversations(status, page, PAGE_SIZE, controller.signal, channel);
          if (controller.signal.aborted || !authStorage.isCurrentSession(session)
            || reconciliationRequests.current.get(channel) !== controller || contextsRef.current[channel].status !== status) return;
          items.push(...response.content.filter(item => conversationChannel(item) === channel));
          hasMore = !response.last;
          if (response.last) break;
        }
        patch(channel, current => {
          const returnedIds = new Set(items.map(item => conversationIdKey(item.id)));
          const live = current.conversations.filter(item => returnedIds.has(conversationIdKey(item.id))
            || (summaryRevisions.current.get(conversationIdKey(item.id)) ?? 0) > revision);
          const newerLiveIds = new Set(current.conversations.filter(item => (summaryRevisions.current.get(conversationIdKey(item.id)) ?? 0) > revision)
            .map(item => conversationIdKey(item.id)));
          // Fresh HTTP metadata wins equal activity timestamps, except for an
          // event received after this snapshot began (takeover/connectivity).
          const conversations = mergeConversationLists(items, live, status, newerLiveIds);
          conversations.forEach(item => latestSummaries.current.set(conversationIdKey(item.id), item));
          return { ...current, conversations, initialized: true, loading: false,
            page: Math.min(page, lastPage), hasMore, error: null };
        });
      })().catch(() => {
        if (!controller.signal.aborted && authStorage.isCurrentSession(session)
          && reconciliationRequests.current.get(channel) === controller && contextsRef.current[channel].status === status) {
          patch(channel, current => ({ ...current, initialized: true, loading: false,
            error: current.initialized ? current.error : "customers.ui.impossible_de_charger_les_conversations_actualisez_la_liste_pour_reessayer" }));
        }
      })
        .finally(() => { if (reconciliationRequests.current.get(channel) === controller) reconciliationRequests.current.delete(channel); });
      void loadCounts(channel);
    });
  }, [ready, session, patch, loadCounts]);
  const setError = useCallback((error: string | null) => patch(activeChannelRef.current, current => ({ ...current, error })), [patch]);
  const removeConversation = useCallback((id: string, channel: ConversationChannel) => {
    patch(channel, current => ({ ...current,
      conversations: current.conversations.filter(item => conversationIdKey(item.id) !== conversationIdKey(id)),
      selectedId: current.selectedId === id ? null : current.selectedId,
    }));
  }, [patch]);

  const context = currentSession ? contexts[activeChannel] : emptyContext();
  return { ...context, ready: ready && currentSession, activeChannel: currentSession ? activeChannel : 'WHATSAPP' as ConversationChannel, activeChannelRef, activeStatus: context.status, searchQuery: context.search,
    isLoadingList: !ready || !currentSession || context.loading || !context.initialized, setActiveStatus, setSearchQuery, setSelectedId, setConversations,
    setError, loadConversations, loadCounts, changeChannel, updateConversation, updateMessagePreview, reconcileAfterConnect, removeConversation };
}
