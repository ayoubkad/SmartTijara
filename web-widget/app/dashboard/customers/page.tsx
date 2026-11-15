'use client';

import React, { useDeferredValue, useEffect, useMemo, useRef } from 'react';
import { useQueryClient } from '@tanstack/react-query';
import { AlertCircle } from 'lucide-react';
import { useI18n } from '@/lib/i18n';
import { useWhatsAppStatus } from '@/hooks/useWhatsAppStatus';
import { useInstagramIntegration } from '@/hooks/useInstagramIntegration';
import { canReplyOnInstagram } from '@/lib/instagramIntegration';
import { useAuthSession } from '@/hooks/useAuthSession';
import type { ConversationSummary, SessionSnapshot } from '@/lib/api';
import { useChannelConversations } from './hooks/useChannelConversations';
import { useConversationDrafts } from './hooks/useConversationDrafts';
import { useConversationStream } from './hooks/useConversationStream';
import { useConversationThread } from './hooks/useConversationThread';
import { useConversationActions } from './hooks/useConversationActions';
import { conversationIdKey } from './utils/conversationIdKey';
import { isInstagramConversation } from './utils/conversationIdentity';
import { getMessagePresentation } from './utils/messagePresentation';
import { filterConversationsByQuery } from './utils/messageThreadReducer';
import { ConversationRow } from './components/ConversationRow';
import { CustomerHeader } from './components/CustomerHeader';
import { CustomerContextDialog } from './components/CustomerContextDialog';
import { ChatBubble } from './components/ChatBubble';
import { LoadingState } from './components/LoadingState';
import { EmptyState } from './components/EmptyState';
import { NewCustomerDialog } from './components/NewCustomerDialog';
import { EditCustomerDialog } from './components/EditCustomerDialog';
import { ConfirmDeleteDialog } from './components/ConfirmDeleteDialog';
import { ComposerGlass } from './components/ComposerGlass';
import { ConnectionNoticeBanner } from './components/ConnectionNoticeBanner';
import { ConversationListPane } from './components/ConversationListPane';
import { ConversationThreadPane } from './components/ConversationThreadPane';
import { MessageComposer } from './components/MessageComposer';
import { CustomerContextPanels, CustomerModals } from './components/CustomerModals';
import styles from './customers.module.css';

export default function CustomersPage() {
  const session = useAuthSession();
  return <CustomersWorkspace key={`${session.sellerId}:${session.generation}`} session={session} />;
}

function canReplyInSelectedChannel(
  isInstagram: boolean,
  selected: ConversationSummary | null,
  instagram: ReturnType<typeof useInstagramIntegration>,
  canSendWhatsApp: boolean,
): boolean {
  if (!isInstagram) return canSendWhatsApp;
  return !instagram.isLoading && !instagram.isError && canReplyOnInstagram(selected, instagram.data);
}

function useCustomersController(session: SessionSnapshot) {
  const queryClient = useQueryClient();
  const channelState = useChannelConversations(session);
  const selectedIdRef = useRef(channelState.selectedId);
  selectedIdRef.current = channelState.selectedId;
  const composerInputRef = useRef<HTMLTextAreaElement>(null);
  const mobileViewRef = useRef<'list' | 'conversation'>('list');

  const whatsapp = useWhatsAppStatus();
  const canSendWhatsApp = whatsapp.whatsappStatus.whatsappConnected && !whatsapp.isLoading && !whatsapp.isError;
  const instagram = useInstagramIntegration();

  const thread = useConversationThread({
    session,
    queryClient,
    conversations: channelState.conversations,
    activeChannel: channelState.activeChannel,
    activeChannelRef: channelState.activeChannelRef,
    selectedId: channelState.selectedId,
    selectedIdRef,
    mobileView: mobileViewRef.current,
    setSelectedId: channelState.setSelectedId,
    changeChannel: channelState.changeChannel,
    updateConversation: channelState.updateConversation,
    updateMessagePreview: channelState.updateMessagePreview,
    reconcileAfterConnect: channelState.reconcileAfterConnect,
    setError: channelState.setError,
  });

  const isInstagram = isInstagramConversation(thread.selectedConversation);
  const canSend = canReplyInSelectedChannel(isInstagram, thread.selectedConversation, instagram, canSendWhatsApp);
  const drafts = useConversationDrafts(channelState.selectedId, `${session.sellerId}:${session.generation}`);

  const actions = useConversationActions({
    session,
    activeChannel: channelState.activeChannel,
    activeChannelRef: channelState.activeChannelRef,
    selectedId: channelState.selectedId,
    selectedIdRef,
    selectedConversation: thread.selectedConversation,
    isInstagram,
    canSend,
    draft: drafts.draft,
    composerInputRef,
    setSelectedId: channelState.setSelectedId,
    setDetail: thread.setDetail,
    dispatchMessages: thread.dispatchMessages,
    changeChannel: channelState.changeChannel,
    updateConversation: channelState.updateConversation,
    removeConversation: channelState.removeConversation,
    loadCounts: channelState.loadCounts,
    setDraft: drafts.setDraft,
    restoreDraft: drafts.restoreDraft,
    setError: channelState.setError,
    markDeletedConversation: thread.markDeletedConversation,
    saveMobileViewport: thread.saveMobileViewport,
  });
  mobileViewRef.current = actions.mobileView;

  const streamState = useConversationStream(thread.streamHandlers);
  const deferredSearchQuery = useDeferredValue(channelState.searchQuery);
  const filteredConversations = useMemo(
    () => filterConversationsByQuery(channelState.conversations, deferredSearchQuery),
    [channelState.conversations, deferredSearchQuery],
  );

  const { ready, selectedId, conversations, setSelectedId } = channelState;
  useEffect(() => {
    if (ready && !selectedId && conversations.length > 0) {
      setSelectedId(conversations[0].id);
    }
  }, [conversations, selectedId, ready, setSelectedId]);

  return {
    channelState,
    whatsapp,
    canSendWhatsApp,
    instagram,
    thread,
    isInstagram,
    canSend,
    draft: drafts.draft,
    setDraft: drafts.setDraft,
    composerInputRef,
    actions,
    streamState,
    filteredConversations,
  };
}

type CustomersController = ReturnType<typeof useCustomersController>;

function CustomersWorkspaceColumns({ ctrl }: { ctrl: CustomersController }) {
  const { t } = useI18n();
  const { channelState, thread, actions, whatsapp, instagram } = ctrl;
  const selected = thread.selectedConversation;
  const hasComposer = selected?.status === 'HUMAN_TAKEN';

  return (
    <div className={`${styles.columns} min-h-0 flex-1`} data-context-pane={Boolean(selected && actions.isDesktopPanelVisible)}>
      <ConversationListPane
        ready={channelState.ready}
        initialized={channelState.initialized}
        activeChannel={channelState.activeChannel}
        activeStatus={channelState.activeStatus}
        conversations={channelState.conversations}
        filteredConversations={ctrl.filteredConversations}
        selectedId={channelState.selectedId}
        hasMore={channelState.hasMore}
        isLoadingList={channelState.isLoadingList}
        searchQuery={channelState.searchQuery}
        counts={channelState.counts}
        streamState={ctrl.streamState}
        channelAiState={actions.channelAiState}
        changeChannel={channelState.changeChannel}
        setActiveStatus={channelState.setActiveStatus}
        setSearchQuery={channelState.setSearchQuery}
        onOpenNewCustomer={() => actions.setIsNewCustomerOpen(true)}
        onRefresh={() => { void channelState.loadConversations(0); void channelState.loadCounts(); }}
        onLoadNextPage={() => { if (channelState.hasMore && !channelState.isLoadingList) void channelState.loadConversations(channelState.page + 1); }}
        loadingNode={<LoadingState label={t('customers.ui.chargement_des_conversations')} />}
        emptyNode={<EmptyState channel={channelState.activeChannel} />}
        renderRow={(conversation) => (
          <ConversationRow
            conversation={conversation}
            isSelected={conversationIdKey(conversation.id) === conversationIdKey(channelState.selectedId)}
            isChannelAiPaused={actions.isConversationChannelAiPaused(conversation)}
            onSelect={actions.handleSelectCustomer}
            onEditCustomer={actions.handleEditCustomer}
            onDeleteCustomer={actions.handleDeleteCustomerPrompt}
          />
        )}
      />

      <ConversationThreadPane
        selectedConversation={selected}
        hasComposer={hasComposer}
        isLoadingDetail={thread.isLoadingDetail}
        isLoadingOlder={thread.isLoadingOlder}
        messages={thread.messages}
        messagesContainerRef={thread.messagesContainerRef}
        onScroll={thread.handleMessageViewportScroll}
        loadingNode={<LoadingState label={t('customers.ui.chargement_de_lhistorique')} />}
        headerNode={selected && (
          <CustomerHeader
            conversation={selected}
            onTakeover={actions.handleTakeover}
            onRelease={actions.handleRelease}
            onResolve={actions.handleResolve}
            onBack={actions.showCustomerList}
            onShowContext={actions.showContext}
            onDeleteConversation={actions.handleDeleteSelectedCustomer}
            isUpdating={actions.isConversationActionPending}
            isChannelAiPaused={actions.isConversationChannelAiPaused(selected)}
          />
        )}
        renderBubble={(message, index) => (
          <ChatBubble
            message={message}
            conversationId={selected!.id}
            {...getMessagePresentation(thread.messages, index)}
          />
        )}
        footerNode={selected && (
          <MessageComposer
            selectedConversation={selected}
            isInstagram={ctrl.isInstagram}
            isChannelAiPaused={actions.isConversationChannelAiPaused(selected)}
            canSend={ctrl.canSend}
            isSending={actions.isSending}
            isConversationActionPending={actions.isConversationActionPending}
            draft={ctrl.draft}
            composerInputRef={ctrl.composerInputRef}
            instagramLoading={instagram.isLoading}
            instagramError={instagram.isError}
            instagramStatus={instagram.data?.status}
            whatsappLoading={whatsapp.isLoading}
            whatsappError={whatsapp.isError}
            setDraft={ctrl.setDraft}
            onDraftKeyDown={actions.handleDraftKeyDown}
            onSend={actions.handleSend}
            onTakeover={actions.handleTakeover}
            ComposerSurface={ComposerGlass}
          />
        )}
      />

      <CustomerContextPanels
        selected={selected}
        isDesktopPanelVisible={actions.isDesktopPanelVisible}
        isContextOpen={actions.isContextOpen}
        isChannelAiPaused={actions.isConversationChannelAiPaused(selected)}
        onCloseDesktop={() => actions.setIsDesktopPanelVisible(false)}
        onHideContext={actions.hideContext}
        onEditSelected={actions.handleEditSelectedCustomer}
        onDeleteSelected={actions.handleDeleteSelectedCustomer}
        CustomerContextDialog={CustomerContextDialog}
      />
    </div>
  );
}

function CustomersWorkspace({ session }: { session: SessionSnapshot }) {
  const { t } = useI18n();
  const ctrl = useCustomersController(session);
  const { channelState, whatsapp, instagram, actions } = ctrl;

  return (
    <div className={`commerce-conversations ${styles.workspace}`} data-view={actions.mobileView}>
      <ConnectionNoticeBanner
        ready={channelState.ready}
        activeChannel={channelState.activeChannel}
        instagramStatus={instagram.data?.status}
        instagramLoading={instagram.isLoading}
        instagramError={instagram.isError}
        canSendWhatsApp={ctrl.canSendWhatsApp}
        whatsappLoading={whatsapp.isLoading}
        whatsappError={whatsapp.isError}
      />

      {channelState.error && (
        <div className={styles.errorBanner} role="alert">
          <AlertCircle className="h-4 w-4 shrink-0" />
          <span className="flex-1">{t(channelState.error)}</span>
          <button onClick={() => channelState.setError(null)} className="min-h-11 shrink-0 px-2 text-destructive">
            {t('customers.ui.fermer')}
          </button>
        </div>
      )}

      <CustomerModals
        isNewCustomerOpen={actions.isNewCustomerOpen}
        isEditCustomerOpen={actions.isEditCustomerOpen}
        isDeleteConfirmOpen={actions.isDeleteConfirmOpen}
        activeCustomerContext={actions.activeCustomerContext}
        onCloseNewCustomer={() => actions.setIsNewCustomerOpen(false)}
        onCreateCustomer={actions.handleCreateCustomer}
        onCloseEditCustomer={() => actions.setIsEditCustomerOpen(false)}
        onUpdateCustomer={actions.handleUpdateCustomer}
        onCloseDeleteConfirm={() => actions.setIsDeleteConfirmOpen(false)}
        onDeleteCustomer={actions.handleDeleteCustomer}
        NewCustomerDialog={NewCustomerDialog}
        EditCustomerDialog={EditCustomerDialog}
        ConfirmDeleteDialog={ConfirmDeleteDialog}
      />

      <CustomersWorkspaceColumns ctrl={ctrl} />
    </div>
  );
}
