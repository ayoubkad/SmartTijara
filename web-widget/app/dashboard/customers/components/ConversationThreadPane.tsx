'use client';

import React from 'react';
import { Loader2, MessageCircle } from 'lucide-react';
import type { ChatMessage, ConversationSummary } from '@/lib/api';
import { useI18n } from '@/lib/i18n';
import { formatMessageDate } from '../utils/messageThreadReducer';
import styles from '../customers.module.css';

interface ConversationThreadPaneProps {
  selectedConversation: ConversationSummary | null;
  hasComposer: boolean;
  isLoadingDetail: boolean;
  isLoadingOlder: boolean;
  messages: ChatMessage[];
  messagesContainerRef: React.RefObject<HTMLDivElement>;
  onScroll: (event: React.UIEvent<HTMLDivElement>) => void;
  headerNode: React.ReactNode;
  loadingNode: React.ReactNode;
  renderBubble: (message: ChatMessage, index: number) => React.ReactNode;
  footerNode: React.ReactNode;
}

export function ConversationThreadPane(props: ConversationThreadPaneProps) {
  const { t, formatDate } = useI18n();
  const { selectedConversation, messages } = props;

  if (!selectedConversation) {
    return (
      <section aria-label={t('customers.ui.conversation_active')} className={styles.chatPane}>
        <div className="flex flex-1 items-center justify-center p-6">
          <div className="text-center">
            <MessageCircle className="mx-auto h-10 w-10 text-slate-300" />
            <p className="mt-3 text-sm font-semibold text-muted-foreground">
              {t('customers.ui.selectionnez_une_conversation')}
            </p>
          </div>
        </div>
      </section>
    );
  }

  return (
    <section aria-label={t('customers.ui.conversation_active')} className={styles.chatPane}>
      {props.headerNode}

      <div
        ref={props.messagesContainerRef}
        onScroll={props.onScroll}
        data-composer={props.hasComposer}
        className={`custom-scrollbar pt-4 ${styles.messages}`}
      >
        {props.isLoadingDetail && messages.length === 0 ? (
          props.loadingNode
        ) : (
          <div className={styles.messageThread}>
            {props.isLoadingOlder && (
              <div className="flex justify-center py-2">
                <Loader2 className="h-4 w-4 animate-spin text-muted-foreground" />
              </div>
            )}
            {messages.map((message, index) => {
              const prevMessage = index > 0 ? messages[index - 1] : null;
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
                  {props.renderBubble(message, index)}
                </React.Fragment>
              );
            })}
            {messages.length === 0 && (
              <div className="rounded-lg border border-border bg-card p-6 text-center text-sm font-semibold text-muted-foreground">
                {t('customers.ui.les_messages_de_cette_conversation_apparaitront_ici')}
              </div>
            )}
          </div>
        )}
      </div>

      {props.footerNode}
    </section>
  );
}
