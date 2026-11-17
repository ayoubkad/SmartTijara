'use client';

import type React from 'react';
import { useRef } from 'react';
import { Virtuoso } from 'react-virtuoso';
import { Loader2, Plus, RefreshCw, Search, SlidersHorizontal, X } from 'lucide-react';
import type { ConversationChannel, ConversationCounts, ConversationStatusFilter, ConversationSummary } from '@/lib/api';
import { Select } from '@/components/ui/commerce';
import { useI18n } from '@/lib/i18n';
import { TABS } from '../types';
import { channelLabel } from '../utils/channelNavigation';
import { conversationIdKey } from '../utils/conversationIdKey';
import { formatConversationCount } from '../utils/formatConversationCount';
import type { StreamState } from '../hooks/useConversationStream';
import { ChannelTabs } from './ChannelTabs';
import styles from '../customers.module.css';

interface ConversationListPaneProps {
  ready: boolean;
  initialized: boolean;
  activeChannel: ConversationChannel;
  activeStatus: ConversationStatusFilter;
  conversations: ConversationSummary[];
  filteredConversations: ConversationSummary[];
  selectedId: string | null;
  hasMore: boolean;
  isLoadingList: boolean;
  searchQuery: string;
  counts: ConversationCounts | null;
  streamState: StreamState;
  channelAiState: { whatsappAiEnabled: boolean; instagramAiEnabled: boolean };
  changeChannel: (channel: ConversationChannel) => void;
  setActiveStatus: (status: ConversationStatusFilter) => void;
  setSearchQuery: (query: string) => void;
  onOpenNewCustomer: () => void;
  onRefresh: () => void;
  onLoadNextPage: () => void;
  renderRow: (conversation: ConversationSummary) => React.ReactNode;
  loadingNode: React.ReactNode;
  emptyNode: React.ReactNode;
}

function StreamIndicator({ streamState }: { streamState: StreamState }) {
  const { t } = useI18n();
  const label = streamState === 'live'
    ? t('customers.ui.en_direct')
    : streamState === 'connecting'
      ? t('customers.ui.connexion')
      : t('customers.ui.reconnexion');

  return (
    <span className={styles.streamStatus} role="status" aria-live="polite">
      <span aria-hidden="true" className={styles.streamDot} data-state={streamState} />
      {label}
    </span>
  );
}

function ListToolbar(props: {
  activeChannel: ConversationChannel;
  activeStatus: ConversationStatusFilter;
  searchQuery: string;
  counts: ConversationCounts | null;
  conversationsCount: number;
  isLoadingList: boolean;
  streamState: StreamState;
  setActiveStatus: (status: ConversationStatusFilter) => void;
  setSearchQuery: (query: string) => void;
  onRefresh: () => void;
}) {
  const { t, locale, formatNumber } = useI18n();
  const activeTab = TABS.find((tab) => tab.value === props.activeStatus) ?? TABS[0];
  const activeCount = props.counts?.[activeTab.countKey] ?? props.conversationsCount;

  return (
    <div className={styles.listToolbar}>
      <div className={styles.searchControls}>
        <label className={styles.search}>
          <span className="sr-only">
            {t('customers.ui.rechercher_dans_les_conversations')} {channelLabel(props.activeChannel)}
          </span>
          <Search aria-hidden="true" className={styles.searchIcon} />
          <input
            type="search"
            value={props.searchQuery}
            onChange={(event) => props.setSearchQuery(event.target.value)}
            placeholder={t('customers.ui.rechercher_un_client')}
          />
          {props.searchQuery && (
            <button
              type="button"
              onClick={() => props.setSearchQuery('')}
              aria-label={t('customers.ui.effacer_la_recherche')}
              className={styles.clearSearch}
            >
              <X className="h-4 w-4" aria-hidden="true" />
            </button>
          )}
        </label>

        <div className={styles.filterControl} data-active={props.activeStatus !== 'ALL'}>
          <SlidersHorizontal aria-hidden="true" className={styles.filterIcon} />
          <Select
            id="conversation-filter"
            value={props.activeStatus}
            onValueChange={props.setActiveStatus}
            ariaLabel={t('customers.ui.filtrer_les_conversations')}
            options={TABS.map((tab) => {
              const countVal = props.counts?.[tab.countKey];
              return {
                value: tab.value,
                label: `${t(tab.label)}${typeof countVal === 'number' ? ` (${formatNumber(countVal)})` : ''}`,
              };
            })}
          />
        </div>
      </div>

      <div className={styles.filterChips} role="group" aria-label={t('customers.ui.filtrer_les_conversations')}>
        {TABS.map((tab) => {
          const isActive = props.activeStatus === tab.value;
          const countVal = props.counts?.[tab.countKey];
          return (
            <button
              key={tab.value}
              type="button"
              aria-pressed={isActive}
              onClick={() => props.setActiveStatus(tab.value)}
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
          <p>
            {props.activeStatus !== 'ALL' && (
              <>
                {t(activeTab.label)}
                <span aria-hidden="true">·</span>
              </>
            )}
            {formatConversationCount(activeCount, locale, t)}
          </p>
          <StreamIndicator streamState={props.streamState} />
        </div>
        <button
          type="button"
          onClick={props.onRefresh}
          className={styles.refresh}
          aria-label={t('customers.ui.actualiser_les_conversations')}
        >
          <RefreshCw className={`h-4 w-4 ${props.isLoadingList ? 'animate-spin' : ''}`} aria-hidden="true" />
        </button>
      </div>
    </div>
  );
}

function ListBody(props: {
  shouldShowLoading: boolean;
  displayedList: ConversationSummary[];
  searchQuery: string;
  dimList: boolean;
  hasMore: boolean;
  onLoadNextPage: () => void;
  renderRow: (conversation: ConversationSummary) => React.ReactNode;
  loadingNode: React.ReactNode;
  emptyNode: React.ReactNode;
}) {
  const { t } = useI18n();
  if (props.shouldShowLoading) {
    return <>{props.loadingNode}</>;
  }
  if (props.displayedList.length === 0) {
    return props.searchQuery ? (
      <div className="flex h-full items-center justify-center px-6 py-10 text-center text-sm font-semibold text-muted-foreground">
        {t('customers.search.empty', { query: props.searchQuery })}
      </div>
    ) : (
      <>{props.emptyNode}</>
    );
  }
  return (
    <div className={`h-full transition-opacity duration-150 ${props.dimList ? 'opacity-70' : 'opacity-100'}`}>
      <Virtuoso
        data={props.displayedList}
        style={{ height: '100%' }}
        endReached={props.searchQuery ? undefined : props.onLoadNextPage}
        computeItemKey={(_, conversation) => conversationIdKey(conversation.id)}
        itemContent={(_, conversation) => props.renderRow(conversation)}
        components={{
          Footer: () => (props.hasMore && !props.searchQuery ? (
            <div className="flex justify-center py-4">
              <Loader2 className="h-5 w-5 animate-spin text-muted-foreground" />
            </div>
          ) : null),
        }}
      />
    </div>
  );
}

function pickDisplayedList(
  isLoadingList: boolean,
  emptyConversations: boolean,
  retained: ConversationSummary[],
  filtered: ConversationSummary[],
): ConversationSummary[] {
  if (!isLoadingList || !emptyConversations) {
    return filtered;
  }
  return retained.length > 0 ? retained : filtered;
}

function resolveDisplayedListState(
  props: Pick<ConversationListPaneProps, 'ready' | 'initialized' | 'isLoadingList' | 'activeChannel' | 'conversations' | 'filteredConversations'>,
  retainedListByChannelRef: React.MutableRefObject<{ WHATSAPP: ConversationSummary[]; INSTAGRAM: ConversationSummary[] }>,
  hasLoadedChannelOnceRef: React.MutableRefObject<{ WHATSAPP: boolean; INSTAGRAM: boolean }>,
) {
  if (props.ready && !props.isLoadingList) {
    hasLoadedChannelOnceRef.current[props.activeChannel] = true;
    retainedListByChannelRef.current[props.activeChannel] = props.filteredConversations;
  }
  const retained = retainedListByChannelRef.current[props.activeChannel];
  const emptyConversations = props.conversations.length === 0;
  const loadedBefore = hasLoadedChannelOnceRef.current[props.activeChannel];
  const isInitialChannelLoad = props.isLoadingList && !loadedBefore && emptyConversations;
  const displayedList = pickDisplayedList(props.isLoadingList, emptyConversations, retained, props.filteredConversations);
  const shouldShowLoading = isInitialChannelLoad || (!props.initialized && displayedList.length === 0);
  return { displayedList, shouldShowLoading, dimList: props.isLoadingList && emptyConversations };
}

export function ConversationListPane(props: ConversationListPaneProps) {
  const { t } = useI18n();
  const retainedListByChannelRef = useRef<{ WHATSAPP: ConversationSummary[]; INSTAGRAM: ConversationSummary[] }>({
    WHATSAPP: [],
    INSTAGRAM: [],
  });
  const hasLoadedChannelOnceRef = useRef<{ WHATSAPP: boolean; INSTAGRAM: boolean }>({
    WHATSAPP: false,
    INSTAGRAM: false,
  });
  const listState = resolveDisplayedListState(props, retainedListByChannelRef, hasLoadedChannelOnceRef);

  return (
    <aside className={styles.listPane}>
      <div className={styles.listTopHeader}>
        <ChannelTabs
          channel={props.activeChannel}
          onChange={props.changeChannel}
          whatsappAiEnabled={props.channelAiState.whatsappAiEnabled}
          instagramAiEnabled={props.channelAiState.instagramAiEnabled}
        />
        {props.activeChannel === 'WHATSAPP' && (
          <button
            type="button"
            onClick={props.onOpenNewCustomer}
            className={styles.newCustomer}
            aria-label={t('customers.ui.nouveau_client')}
            title={t('customers.ui.nouveau_client')}
          >
            <Plus className="h-4 w-4 shrink-0" aria-hidden="true" />
            <span className={styles.newCustomerLabel}>{t('customers.ui.nouveau_client')}</span>
          </button>
        )}
      </div>

      <div
        id="channel-conversations"
        role="tabpanel"
        aria-labelledby={`channel-tab-${props.activeChannel.toLowerCase()}`}
        className={styles.listPanel}
      >
        <ListToolbar
          activeChannel={props.activeChannel}
          activeStatus={props.activeStatus}
          searchQuery={props.searchQuery}
          counts={props.counts}
          conversationsCount={props.conversations.length}
          isLoadingList={props.isLoadingList}
          streamState={props.streamState}
          setActiveStatus={props.setActiveStatus}
          setSearchQuery={props.setSearchQuery}
          onRefresh={props.onRefresh}
        />

        <div className="min-h-0 flex-1">
          <ListBody
            shouldShowLoading={listState.shouldShowLoading}
            displayedList={listState.displayedList}
            searchQuery={props.searchQuery}
            dimList={listState.dimList}
            hasMore={props.hasMore}
            onLoadNextPage={props.onLoadNextPage}
            renderRow={props.renderRow}
            loadingNode={props.loadingNode}
            emptyNode={props.emptyNode}
          />
        </div>
      </div>
    </aside>
  );
}
