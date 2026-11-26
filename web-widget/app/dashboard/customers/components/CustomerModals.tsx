'use client';

import type React from 'react';
import type { ConversationChannel, ConversationSummary, UpdateCustomerRequest } from '@/lib/api';
import { useI18n } from '@/lib/i18n';
import { conversationDisplayName, isInstagramConversation } from '../utils/conversationIdentity';

interface NewCustomerDialogProps {
  onClose: () => void;
  onSubmit: (payload: { name?: string | null; phone: string }) => Promise<void>;
}

interface EditCustomerDialogProps {
  initialName: string | null;
  initialPhone: string | null;
  channel: ConversationChannel;
  onClose: () => void;
  onSubmit: (payload: UpdateCustomerRequest) => Promise<void>;
}

interface ConfirmDeleteDialogProps {
  customerName: string;
  customerPhone: string | null;
  onClose: () => void;
  onConfirm: () => Promise<void>;
}

interface CustomerContextDialogProps {
  mode?: 'dialog' | 'inline';
  conversation: ConversationSummary;
  isChannelAiPaused?: boolean;
  onClose: () => void;
  onEditCustomer: () => void;
  onDeleteCustomer: () => void;
}

interface CustomerModalsProps {
  isNewCustomerOpen: boolean;
  isEditCustomerOpen: boolean;
  isDeleteConfirmOpen: boolean;
  activeCustomerContext: ConversationSummary | null;
  onCloseNewCustomer: () => void;
  onCreateCustomer: (payload: { name?: string | null; phone: string }) => Promise<void>;
  onCloseEditCustomer: () => void;
  onUpdateCustomer: (payload: UpdateCustomerRequest) => Promise<void>;
  onCloseDeleteConfirm: () => void;
  onDeleteCustomer: () => Promise<void>;
  NewCustomerDialog: React.ComponentType<NewCustomerDialogProps>;
  EditCustomerDialog: React.ComponentType<EditCustomerDialogProps>;
  ConfirmDeleteDialog: React.ComponentType<ConfirmDeleteDialogProps>;
}

export function CustomerModals(props: CustomerModalsProps) {
  const { t } = useI18n();
  const { NewCustomerDialog, EditCustomerDialog, ConfirmDeleteDialog, activeCustomerContext } = props;

  return (
    <>
      {props.isNewCustomerOpen && (
        <NewCustomerDialog
          onClose={props.onCloseNewCustomer}
          onSubmit={props.onCreateCustomer}
        />
      )}

      {props.isEditCustomerOpen && activeCustomerContext && (
        <EditCustomerDialog
          initialName={activeCustomerContext.customerName}
          initialPhone={activeCustomerContext.customerPhone}
          channel={activeCustomerContext.channel ?? 'WHATSAPP'}
          onClose={props.onCloseEditCustomer}
          onSubmit={props.onUpdateCustomer}
        />
      )}

      {props.isDeleteConfirmOpen && activeCustomerContext && (
        <ConfirmDeleteDialog
          customerName={conversationDisplayName(activeCustomerContext, t)}
          customerPhone={isInstagramConversation(activeCustomerContext) ? null : activeCustomerContext.customerPhone}
          onClose={props.onCloseDeleteConfirm}
          onConfirm={props.onDeleteCustomer}
        />
      )}
    </>
  );
}

interface CustomerContextPanelsProps {
  selected: ConversationSummary | null;
  isDesktopPanelVisible: boolean;
  isContextOpen: boolean;
  isChannelAiPaused: boolean;
  onCloseDesktop: () => void;
  onHideContext: () => void;
  onEditSelected: () => void;
  onDeleteSelected: () => void;
  CustomerContextDialog: React.ComponentType<CustomerContextDialogProps>;
}

export function CustomerContextPanels(props: CustomerContextPanelsProps) {
  const { selected, CustomerContextDialog } = props;
  if (!selected) {
    return null;
  }

  return (
    <>
      {props.isDesktopPanelVisible && (
        <CustomerContextDialog
          key={`inline-${selected.id}`}
          mode="inline"
          conversation={selected}
          isChannelAiPaused={props.isChannelAiPaused}
          onClose={props.onCloseDesktop}
          onEditCustomer={props.onEditSelected}
          onDeleteCustomer={props.onDeleteSelected}
        />
      )}

      {props.isContextOpen && (
        <CustomerContextDialog
          key={selected.id}
          conversation={selected}
          isChannelAiPaused={props.isChannelAiPaused}
          onClose={props.onHideContext}
          onEditCustomer={() => { props.onHideContext(); props.onEditSelected(); }}
          onDeleteCustomer={() => { props.onHideContext(); props.onDeleteSelected(); }}
        />
      )}
    </>
  );
}
