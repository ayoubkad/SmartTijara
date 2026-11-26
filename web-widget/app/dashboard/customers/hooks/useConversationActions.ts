'use client';

import type React from 'react';
import { useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react';
import {
  authStorage,
  type ChatMessage,
  type ConversationChannel,
  type ConversationDetail,
  type ConversationSummary,
  createCustomer,
  deleteConversation,
  deleteCustomer,
  releaseConversation,
  resolveConversation,
  sendConversationMessage,
  type SessionSnapshot,
  takeoverConversation,
  updateCustomer,
  type UpdateCustomerRequest,
} from '@/lib/api';
import { instagramSendErrorMessage } from '@/lib/instagramIntegration';
import { fetchSellerProfile, getCachedSellerProfile, PROFILE_REFRESH_EVENT, type ProfileRefreshDetail } from '@/lib/sellerProfile';
import { toastSuccess } from '@/lib/appToast';
import { conversationChannel } from '../utils/channelNavigation';
import { conversationIdKey } from '../utils/conversationIdKey';
import { isInstagramConversation } from '../utils/conversationIdentity';
import { type MessagesAction, toChatRole } from '../utils/messageThreadReducer';

export interface UseConversationActionsParams {
  session: SessionSnapshot;
  activeChannel: ConversationChannel;
  activeChannelRef: React.MutableRefObject<ConversationChannel>;
  selectedId: string | null;
  selectedIdRef: React.MutableRefObject<string | null>;
  selectedConversation: ConversationSummary | null;
  isInstagram: boolean;
  canSend: boolean;
  draft: string;
  composerInputRef: React.RefObject<HTMLTextAreaElement>;
  setSelectedId: (id: string | null) => void;
  setDetail: React.Dispatch<React.SetStateAction<ConversationDetail | null>>;
  dispatchMessages: React.Dispatch<MessagesAction>;
  changeChannel: (channel: ConversationChannel) => void;
  updateConversation: (summary: ConversationSummary) => void;
  removeConversation: (id: string, channel: ConversationChannel) => void;
  loadCounts: () => Promise<void>;
  setDraft: (value: string) => void;
  restoreDraft: (id: string, value: string) => void;
  setError: (error: string | null) => void;
  markDeletedConversation: (convKey: string) => void;
  saveMobileViewport: (id: string | null) => void;
}

function extractMatchingRefreshAiState(event: Event, session: SessionSnapshot) {
  const refresh = (event as CustomEvent<ProfileRefreshDetail>).detail;
  if (!refresh?.profile || !authStorage.isCurrentSession(session)) return null;
  if (refresh.generation !== session.generation || refresh.sellerId !== session.sellerId) return null;
  return {
    whatsappAiEnabled: refresh.profile.whatsappAiEnabled ?? true,
    instagramAiEnabled: refresh.profile.instagramAiEnabled ?? true,
  };
}

function isFetchedProfileActive(controller: AbortController, session: SessionSnapshot, profile: unknown): boolean {
  if (controller.signal.aborted || !profile) return false;
  return authStorage.isCurrentSession(session);
}

function useChannelAiState(session: SessionSnapshot) {
  const initialCachedProfile = typeof getCachedSellerProfile === 'function' ? getCachedSellerProfile() : null;
  const [channelAiState, setChannelAiState] = useState<{ whatsappAiEnabled: boolean; instagramAiEnabled: boolean }>({
    whatsappAiEnabled: initialCachedProfile?.whatsappAiEnabled ?? true,
    instagramAiEnabled: initialCachedProfile?.instagramAiEnabled ?? true,
  });

  useEffect(() => {
    const controller = new AbortController();
    void fetchSellerProfile(false, { signal: controller.signal })
      .then((profile) => {
        if (!isFetchedProfileActive(controller, session, profile) || !profile) return;
        setChannelAiState({
          whatsappAiEnabled: profile.whatsappAiEnabled ?? true,
          instagramAiEnabled: profile.instagramAiEnabled ?? true,
        });
      })
      .catch(() => {});

    const onProfileRefresh = (event: Event) => {
      const next = extractMatchingRefreshAiState(event, session);
      if (next) setChannelAiState(next);
    };

    window.addEventListener(PROFILE_REFRESH_EVENT, onProfileRefresh);
    return () => {
      controller.abort();
      window.removeEventListener(PROFILE_REFRESH_EVENT, onProfileRefresh);
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [session.sellerId, session.generation]);

  return channelAiState;
}

function useComposerAutoResize(
  composerInputRef: React.RefObject<HTMLTextAreaElement>,
  deps: { draft: string; selectedId: string | null; status: string | undefined },
) {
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
  }, [composerInputRef]);

  useLayoutEffect(() => {
    resizeComposer();
  }, [deps.draft, deps.selectedId, deps.status, resizeComposer]);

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
  }, [composerInputRef, deps.selectedId, deps.status, resizeComposer]);
}

function useConversationStatusActions(params: {
  session: SessionSnapshot;
  selectedId: string | null;
  selectedIdRef: React.MutableRefObject<string | null>;
  selectedConversation: ConversationSummary | null;
  updateSummary: (summary: ConversationSummary) => void;
  loadCounts: () => Promise<void>;
  setError: (error: string | null) => void;
}) {
  const { session, selectedId, selectedIdRef, selectedConversation, updateSummary, loadCounts, setError } = params;
  const [isConversationActionPending, setIsConversationActionPending] = useState(false);

  useEffect(() => { setIsConversationActionPending(false); }, [selectedId]);

  const runAction = useCallback(async (spec: { action: (id: string) => Promise<ConversationSummary>; errorKey: string }) => {
    if (!selectedConversation || isConversationActionPending) return;
    try {
      setIsConversationActionPending(true);
      const summary = await spec.action(selectedConversation.id);
      if (!authStorage.isCurrentSession(session)) return;
      updateSummary(summary);
      await loadCounts();
    } catch {
      if (authStorage.isCurrentSession(session) && selectedIdRef.current === selectedConversation.id) {
        setError(spec.errorKey);
      }
    } finally {
      if (authStorage.isCurrentSession(session) && selectedIdRef.current === selectedConversation.id) {
        setIsConversationActionPending(false);
      }
    }
  }, [selectedConversation, isConversationActionPending, session, updateSummary, loadCounts, selectedIdRef, setError]);

  return {
    isConversationActionPending,
    handleTakeover: useCallback(() => runAction({ action: takeoverConversation, errorKey: 'customers.ui.impossible_de_prendre_en_charge_cette_conversation' }), [runAction]),
    handleRelease: useCallback(() => runAction({ action: releaseConversation, errorKey: 'customers.ui.impossible_de_rendre_cette_conversation_a_lagent_ia' }), [runAction]),
    handleResolve: useCallback(() => runAction({ action: resolveConversation, errorKey: 'customers.ui.impossible_de_resoudre_cette_conversation' }), [runAction]),
  };
}

function useCreateCustomerMutation(params: {
  session: SessionSnapshot;
  updateConversation: (summary: ConversationSummary) => void;
  changeChannel: (channel: ConversationChannel) => void;
  setSelectedId: (id: string | null) => void;
  setIsNewCustomerOpen: (open: boolean) => void;
  loadCounts: () => Promise<void>;
}) {
  return useCallback(async (payload: { name?: string | null; phone: string }) => {
    const summary = await createCustomer({ name: payload.name || null, phone: payload.phone });
    if (!authStorage.isCurrentSession(params.session)) return;
    params.updateConversation(summary);
    params.changeChannel(conversationChannel(summary));
    params.setSelectedId(summary.id);
    params.setIsNewCustomerOpen(false);
    await params.loadCounts();
  }, [params]);
}

function buildCustomerUpdateBody(target: ConversationSummary, payload: UpdateCustomerRequest): UpdateCustomerRequest {
  if (isInstagramConversation(target)) {
    return { name: payload.name || null };
  }
  return { name: payload.name || null, phone: payload.phone };
}

function useUpdateCustomerMutation(params: {
  session: SessionSnapshot;
  selectedIdRef: React.MutableRefObject<string | null>;
  activeCustomerContext: ConversationSummary | null;
  activeCustomerContextRef: React.MutableRefObject<ConversationSummary | null>;
  updateConversation: (summary: ConversationSummary) => void;
  setDetail: React.Dispatch<React.SetStateAction<ConversationDetail | null>>;
  setIsEditCustomerOpen: (open: boolean) => void;
  loadCounts: () => Promise<void>;
}) {
  const applyUpdatedSummary = useCallback((summary: ConversationSummary) => {
    params.updateConversation(summary);
    if (conversationIdKey(params.selectedIdRef.current) === conversationIdKey(summary.id)) {
      params.setDetail((current) => current && conversationIdKey(current.summary.id) === conversationIdKey(summary.id)
        ? { ...current, summary }
        : current);
    }
    if (params.activeCustomerContextRef.current?.id === summary.id) params.setIsEditCustomerOpen(false);
  }, [params]);

  return useCallback(async (payload: UpdateCustomerRequest) => {
    if (!params.activeCustomerContext) return;
    const summary = await updateCustomer(
      params.activeCustomerContext.id,
      buildCustomerUpdateBody(params.activeCustomerContext, payload),
    );
    if (!authStorage.isCurrentSession(params.session)) return;
    applyUpdatedSummary(summary);
    await params.loadCounts();
  }, [params, applyUpdatedSummary]);
}

function clearSelectedDeletedConversation(params: {
  deletedTarget: ConversationSummary;
  convKey: string;
  channel: ConversationChannel;
  selectedIdRef: React.MutableRefObject<string | null>;
  activeChannelRef: React.MutableRefObject<ConversationChannel>;
  setSelectedId: (id: string | null) => void;
  setDetail: React.Dispatch<React.SetStateAction<ConversationDetail | null>>;
}): void {
  if (conversationIdKey(params.selectedIdRef.current) !== params.convKey) return;
  if (params.activeChannelRef.current !== params.channel) return;
  params.setSelectedId(null);
  params.setDetail((current) => current && conversationIdKey(current.summary.id) === params.convKey ? null : current);
}

function useExecuteDeleteCustomer(params: {
  session: SessionSnapshot;
  clearDeletedSelection: (target: ConversationSummary) => void;
  loadCounts: () => Promise<void>;
}) {
  return useCallback(async (target: ConversationSummary) => {
    const deleteFn = typeof deleteConversation === 'function' ? deleteConversation : deleteCustomer;
    await deleteFn(target.id);
    if (!authStorage.isCurrentSession(params.session)) return;
    params.clearDeletedSelection(target);
    await params.loadCounts();
    toastSuccess('customers.ui.conversation_supprimee');
  }, [params]);
}

function useDeleteCustomerMutation(params: {
  session: SessionSnapshot;
  activeChannelRef: React.MutableRefObject<ConversationChannel>;
  selectedIdRef: React.MutableRefObject<string | null>;
  activeCustomerContext: ConversationSummary | null;
  activeCustomerContextRef: React.MutableRefObject<ConversationSummary | null>;
  markDeletedConversation: (convKey: string) => void;
  removeConversation: (id: string, channel: ConversationChannel) => void;
  setSelectedId: (id: string | null) => void;
  setDetail: React.Dispatch<React.SetStateAction<ConversationDetail | null>>;
  setIsDeleteConfirmOpen: (open: boolean) => void;
  loadCounts: () => Promise<void>;
}) {
  const clearDeletedSelection = useCallback((deletedTarget: ConversationSummary) => {
    const convKey = conversationIdKey(deletedTarget.id);
    const channel = conversationChannel(deletedTarget);
    params.markDeletedConversation(convKey);
    params.removeConversation(deletedTarget.id, channel);
    clearSelectedDeletedConversation({
      deletedTarget,
      convKey,
      channel,
      selectedIdRef: params.selectedIdRef,
      activeChannelRef: params.activeChannelRef,
      setSelectedId: params.setSelectedId,
      setDetail: params.setDetail,
    });
    if (params.activeCustomerContextRef.current?.id === deletedTarget.id) params.setIsDeleteConfirmOpen(false);
  }, [params]);

  const executeDelete = useExecuteDeleteCustomer({
    session: params.session,
    clearDeletedSelection,
    loadCounts: params.loadCounts,
  });

  return useCallback(async () => {
    if (params.activeCustomerContext) await executeDelete(params.activeCustomerContext);
  }, [params.activeCustomerContext, executeDelete]);
}

function useCustomerCrudModals(params: {
  session: SessionSnapshot;
  activeChannel: ConversationChannel;
  activeChannelRef: React.MutableRefObject<ConversationChannel>;
  selectedIdRef: React.MutableRefObject<string | null>;
  selectedConversation: ConversationSummary | null;
  setSelectedId: (id: string | null) => void;
  setDetail: React.Dispatch<React.SetStateAction<ConversationDetail | null>>;
  changeChannel: (channel: ConversationChannel) => void;
  updateConversation: (summary: ConversationSummary) => void;
  removeConversation: (id: string, channel: ConversationChannel) => void;
  loadCounts: () => Promise<void>;
  markDeletedConversation: (convKey: string) => void;
}) {
  const [isNewCustomerOpen, setIsNewCustomerOpen] = useState(false);
  const [isEditCustomerOpen, setIsEditCustomerOpen] = useState(false);
  const [isDeleteConfirmOpen, setIsDeleteConfirmOpen] = useState(false);
  const [activeCustomerContext, setActiveCustomerContext] = useState<ConversationSummary | null>(null);
  const activeCustomerContextRef = useRef(activeCustomerContext);
  activeCustomerContextRef.current = activeCustomerContext;

  useEffect(() => {
    setIsNewCustomerOpen(false);
    setIsEditCustomerOpen(false);
    setIsDeleteConfirmOpen(false);
    setActiveCustomerContext(null);
  }, [params.session.sellerId, params.session.generation, params.activeChannel]);

  const handleCreateCustomer = useCreateCustomerMutation({ ...params, setIsNewCustomerOpen });
  const handleUpdateCustomer = useUpdateCustomerMutation({
    ...params, activeCustomerContext, activeCustomerContextRef, setIsEditCustomerOpen,
  });
  const handleDeleteCustomer = useDeleteCustomerMutation({
    ...params, activeCustomerContext, activeCustomerContextRef, setIsDeleteConfirmOpen,
  });

  const handleEditCustomer = useCallback((conversation: ConversationSummary) => {
    setActiveCustomerContext(conversation);
    setIsEditCustomerOpen(true);
  }, []);

  const handleDeleteCustomerPrompt = useCallback((conversation: ConversationSummary) => {
    setActiveCustomerContext(conversation);
    setIsDeleteConfirmOpen(true);
  }, []);

  return {
    isNewCustomerOpen,
    setIsNewCustomerOpen,
    isEditCustomerOpen,
    setIsEditCustomerOpen,
    isDeleteConfirmOpen,
    setIsDeleteConfirmOpen,
    activeCustomerContext,
    handleCreateCustomer,
    handleUpdateCustomer,
    handleDeleteCustomer,
    handleEditCustomer,
    handleDeleteCustomerPrompt,
    handleEditSelectedCustomer: useCallback(() => {
      if (params.selectedConversation) handleEditCustomer(params.selectedConversation);
    }, [params.selectedConversation, handleEditCustomer]),
    handleDeleteSelectedCustomer: useCallback(() => {
      if (params.selectedConversation) handleDeleteCustomerPrompt(params.selectedConversation);
    }, [params.selectedConversation, handleDeleteCustomerPrompt]),
  };
}

function useOptimisticReplyHelpers(params: {
  session: SessionSnapshot;
  selectedId: string | null;
  selectedIdRef: React.MutableRefObject<string | null>;
  isInstagram: boolean;
  setError: (error: string | null) => void;
  restoreDraft: (id: string, value: string) => void;
  dispatchMessages: React.Dispatch<MessagesAction>;
  updateSummary: (summary: ConversationSummary) => void;
}) {
  const [sendingConversationIds, setSendingConversationIds] = useState<Set<string>>(new Set());
  const isSending = Boolean(params.selectedId && sendingConversationIds.has(params.selectedId));

  useEffect(() => { setSendingConversationIds(new Set()); }, [params.session.sellerId, params.session.generation]);

  const setSending = useCallback((state: { id: string; sending: boolean }) => {
    setSendingConversationIds((current) => {
      const next = new Set(current);
      if (state.sending) next.add(state.id);
      else next.delete(state.id);
      return next;
    });
  }, []);

  const commitSentReply = useCallback((ack: { conversationId: string; summary: ConversationSummary; optimisticId: string }) => {
    params.updateSummary(ack.summary);
    if (params.selectedIdRef.current !== ack.conversationId) return;
    if (ack.summary.lastMessageId) {
      params.dispatchMessages({
        type: 'UPSERT',
        message: {
          id: ack.summary.lastMessageId,
          role: toChatRole(ack.summary.lastMessageRole),
          senderType: 'MERCHANT',
          content: ack.summary.lastMessage ?? '',
          createdAt: ack.summary.lastActivity ?? new Date().toISOString(),
        },
        conversationId: ack.conversationId,
      });
    }
    params.dispatchMessages({ type: 'OPTIMISTIC_REMOVE', id: ack.optimisticId });
  }, [params]);

  const rollbackFailedSend = useCallback((failure: { conversationId: string; message: string; optimisticId: string; sendError: unknown }) => {
    params.restoreDraft(failure.conversationId, failure.message);
    if (params.selectedIdRef.current !== failure.conversationId) return;
    params.dispatchMessages({ type: 'OPTIMISTIC_REMOVE', id: failure.optimisticId });
    params.setError((params.isInstagram && instagramSendErrorMessage(failure.sendError, (key) => key))
      || 'customers.ui.envoi_impossible_votre_message_a_ete_conserve');
  }, [params]);

  return { isSending, setSending, commitSentReply, rollbackFailedSend };
}

function canSendTextReply(ctx: {
  selectedConversation: ConversationSummary | null;
  draft: string;
  canSend: boolean;
  isSending: boolean;
}): ctx is { selectedConversation: ConversationSummary; draft: string; canSend: true; isSending: false } {
  if (!ctx.selectedConversation || !ctx.canSend) return false;
  if (ctx.isSending) return false;
  return Boolean(ctx.draft.trim());
}

function exceedsInstagramByteLimit(ctx: { isInstagram: boolean; message: string }): boolean {
  if (!ctx.isInstagram) return false;
  return new TextEncoder().encode(ctx.message).byteLength > 1_000;
}

function createOptimisticReplyMessage(spec: { optimisticId: string; message: string }): ChatMessage {
  return {
    id: spec.optimisticId,
    role: 'HUMAN',
    senderType: 'MERCHANT',
    content: spec.message,
    createdAt: new Date().toISOString(),
  };
}

function useSendOptimisticMessage(params: {
  session: SessionSnapshot;
  setDraft: (value: string) => void;
  dispatchMessages: React.Dispatch<MessagesAction>;
  helpers: ReturnType<typeof useOptimisticReplyHelpers>;
}) {
  const { session, setDraft, dispatchMessages, helpers } = params;
  return useCallback(async (payload: { target: ConversationSummary; message: string }) => {
    const optimisticId = `temp-${Date.now()}`;
    setDraft('');
    helpers.setSending({ id: payload.target.id, sending: true });
    dispatchMessages({ type: 'OPTIMISTIC_ADD', message: createOptimisticReplyMessage({ optimisticId, message: payload.message }) });
    try {
      const summary = await sendConversationMessage(payload.target.id, payload.message, optimisticId);
      if (authStorage.isCurrentSession(session)) {
        helpers.commitSentReply({ conversationId: payload.target.id, summary, optimisticId });
      }
    } catch (sendError) {
      if (authStorage.isCurrentSession(session)) {
        helpers.rollbackFailedSend({ conversationId: payload.target.id, message: payload.message, optimisticId, sendError });
      }
    } finally {
      if (authStorage.isCurrentSession(session)) helpers.setSending({ id: payload.target.id, sending: false });
    }
  }, [setDraft, helpers, dispatchMessages, session]);
}

function useDraftEnterSubmit(opts: {
  isSending: boolean;
  selectedConversation: ConversationSummary | null;
  draft: string;
}) {
  return useCallback((event: React.KeyboardEvent<HTMLTextAreaElement>) => {
    if (event.key !== 'Enter' || event.shiftKey) return;
    event.preventDefault();
    if (opts.isSending || !opts.selectedConversation) return;
    if (opts.draft.trim()) event.currentTarget.form?.requestSubmit();
  }, [opts.draft, opts.isSending, opts.selectedConversation]);
}

function useSubmitMessageFormHandler(opts: {
  selectedConversation: ConversationSummary | null;
  draft: string;
  canSend: boolean;
  isSending: boolean;
  isInstagram: boolean;
  setError: (error: string | null) => void;
  sendOptimisticMessage: (payload: { target: ConversationSummary; message: string }) => Promise<void>;
}) {
  return useCallback(async (event: React.FormEvent) => {
    event.preventDefault();
    const check = {
      selectedConversation: opts.selectedConversation,
      draft: opts.draft,
      canSend: opts.canSend,
      isSending: opts.isSending,
    };
    if (!canSendTextReply(check)) return;
    const message = opts.draft.trim();
    if (exceedsInstagramByteLimit({ isInstagram: opts.isInstagram, message })) {
      opts.setError('customers.ui.message_trop_long_pour_instagram_1_000_octets_maximum_raccourcissez_le_et_reessayez_votre_brouillon_est_conserve');
      return;
    }
    await opts.sendOptimisticMessage({ target: check.selectedConversation, message });
  }, [opts]);
}

function useMessageSender(params: {
  session: SessionSnapshot;
  selectedId: string | null;
  selectedIdRef: React.MutableRefObject<string | null>;
  selectedConversation: ConversationSummary | null;
  isInstagram: boolean;
  canSend: boolean;
  draft: string;
  setDraft: (value: string) => void;
  restoreDraft: (id: string, value: string) => void;
  setError: (error: string | null) => void;
  dispatchMessages: React.Dispatch<MessagesAction>;
  updateSummary: (summary: ConversationSummary) => void;
}) {
  const { session, selectedConversation, isInstagram, canSend, draft, setDraft, setError, dispatchMessages } = params;
  const helpers = useOptimisticReplyHelpers(params);
  const sendOptimisticMessage = useSendOptimisticMessage({ session, setDraft, dispatchMessages, helpers });
  const handleDraftKeyDown = useDraftEnterSubmit({ isSending: helpers.isSending, selectedConversation, draft });
  const handleSend = useSubmitMessageFormHandler({
    selectedConversation, draft, canSend, isSending: helpers.isSending, isInstagram, setError, sendOptimisticMessage,
  });

  return { isSending: helpers.isSending, handleSend, handleDraftKeyDown };
}

export function useConversationActions(params: UseConversationActionsParams) {
  const [isContextOpen, setIsContextOpen] = useState(false);
  const [isDesktopPanelVisible, setIsDesktopPanelVisible] = useState(true);
  const [mobileView, setMobileView] = useState<'list' | 'conversation'>('list');

  const channelAiState = useChannelAiState(params.session);
  useComposerAutoResize(params.composerInputRef, {
    draft: params.draft,
    selectedId: params.selectedId,
    status: params.selectedConversation?.status,
  });

  useEffect(() => {
    setMobileView('list');
    setIsContextOpen(false);
  }, [params.activeChannel]);

  const isConversationChannelAiPaused = useCallback(
    (conversation: ConversationSummary | null | undefined) => {
      if (!conversation) return false;
      return isInstagramConversation(conversation)
        ? !channelAiState.instagramAiEnabled
        : !channelAiState.whatsappAiEnabled;
    },
    [channelAiState.instagramAiEnabled, channelAiState.whatsappAiEnabled],
  );

  const updateSummary = useCallback((summary: ConversationSummary) => {
    if (!authStorage.isCurrentSession(params.session)) return;
    params.updateConversation(summary);
    params.setDetail((current) => current && conversationIdKey(current.summary.id) === conversationIdKey(summary.id)
      ? { ...current, summary }
      : current);
  }, [params]);

  const statusActions = useConversationStatusActions({
    session: params.session,
    selectedId: params.selectedId,
    selectedIdRef: params.selectedIdRef,
    selectedConversation: params.selectedConversation,
    updateSummary,
    loadCounts: params.loadCounts,
    setError: params.setError,
  });

  const crudModals = useCustomerCrudModals({
    session: params.session,
    activeChannel: params.activeChannel,
    activeChannelRef: params.activeChannelRef,
    selectedIdRef: params.selectedIdRef,
    selectedConversation: params.selectedConversation,
    setSelectedId: params.setSelectedId,
    setDetail: params.setDetail,
    changeChannel: params.changeChannel,
    updateConversation: params.updateConversation,
    removeConversation: params.removeConversation,
    loadCounts: params.loadCounts,
    markDeletedConversation: params.markDeletedConversation,
  });

  const sender = useMessageSender({
    session: params.session,
    selectedId: params.selectedId,
    selectedIdRef: params.selectedIdRef,
    selectedConversation: params.selectedConversation,
    isInstagram: params.isInstagram,
    canSend: params.canSend,
    draft: params.draft,
    setDraft: params.setDraft,
    restoreDraft: params.restoreDraft,
    setError: params.setError,
    dispatchMessages: params.dispatchMessages,
    updateSummary,
  });

  const handleSelectCustomer = useCallback((conversation: ConversationSummary) => {
    setMobileView('conversation');
    setIsContextOpen(false);
    if (conversationIdKey(params.selectedId) !== conversationIdKey(conversation.id)) {
      params.dispatchMessages({ type: 'CLEAR' });
      params.setSelectedId(conversation.id);
    }
  }, [params]);

  const showContext = useCallback(() => {
    if (typeof window !== 'undefined' && window.matchMedia?.('(min-width: 1280px)').matches) {
      setIsDesktopPanelVisible((prev) => !prev);
      return;
    }
    setIsContextOpen(true);
  }, []);

  const hideContext = useCallback(() => setIsContextOpen(false), []);
  const showCustomerList = useCallback(() => {
    params.saveMobileViewport(params.selectedId);
    setMobileView('list');
    setIsContextOpen(false);
  }, [params]);

  return {
    channelAiState,
    isConversationChannelAiPaused,
    isSending: sender.isSending,
    isConversationActionPending: statusActions.isConversationActionPending,
    ...crudModals,
    isContextOpen,
    isDesktopPanelVisible,
    setIsDesktopPanelVisible,
    mobileView,
    handleTakeover: statusActions.handleTakeover,
    handleRelease: statusActions.handleRelease,
    handleResolve: statusActions.handleResolve,
    handleSend: sender.handleSend,
    handleDraftKeyDown: sender.handleDraftKeyDown,
    handleSelectCustomer,
    showContext,
    hideContext,
    showCustomerList,
  };
}
