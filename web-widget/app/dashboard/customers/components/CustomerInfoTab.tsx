'use client';

import { useI18n } from '@/lib/i18n';
import React, { memo } from 'react';
import { ExternalLink, Pencil, Trash2 } from 'lucide-react';
import { ConversationSummary, OrderDTO } from '@/lib/api';
import { getContactPhone } from '@/lib/customerContact';
import { RelativeTime } from './RelativeTime';
import { CustomerPhoneNumbers } from './CustomerPhoneNumbers';

export const CustomerInfoTab = memo(function CustomerInfoTab({
  conversation,
  deliveryOrder,
  isLoadingOrders,
  isErrorOrders,
  onEditCustomer,
  onDeleteCustomer,
}: {
  conversation: ConversationSummary;
  deliveryOrder?: OrderDTO;
  isLoadingOrders?: boolean;
  isErrorOrders?: boolean;
  onEditCustomer: () => void;
  onDeleteCustomer: () => void;
}) {
  const { t } = useI18n();
  const isInstagram = conversation.channel === 'INSTAGRAM';
  const whatsapp = isInstagram ? null : getContactPhone(conversation.customerPhone);
  return (
    <div className="space-y-4">
      <div>
        <h3 className="text-sm font-semibold text-foreground">{t("customers.ui.coordonnees")}</h3>
        <dl className="mt-3 space-y-3 text-sm">
          <div>
            <dt className="text-xs text-muted-foreground">{t("customers.ui.nom_du_client")}</dt>
            <dd dir="auto" className="mt-1 break-words font-medium text-foreground">
              {conversation.customerName || (isInstagram ? t("customers.ui.client_instagram") : t("customers.ui.non_renseigne"))}
            </dd>
          </div>
        </dl>
        <div className="mt-3">
          <CustomerPhoneNumbers channel={isInstagram ? 'INSTAGRAM' : 'WHATSAPP'} whatsappPhone={conversation.customerPhone}
            deliveryOrder={deliveryOrder} isLoading={isLoadingOrders} isError={isErrorOrders} />
        </div>
        <dl className="mt-3 text-sm">
          <div>
            <dt className="text-xs text-muted-foreground">{t("customers.ui.derniere_activite")}</dt>
            <dd className="mt-1">
              <RelativeTime value={conversation.lastActivity} />
            </dd>
          </div>
        </dl>
      </div>
      <div className="flex flex-wrap gap-2 border-t border-border pt-3">
        {whatsapp && <a
          href={`https://wa.me/${whatsapp.canonical.slice(1)}`}
          target="_blank"
          rel="noopener noreferrer"
          className="inline-flex min-h-10 flex-1 items-center justify-center gap-2 whitespace-nowrap rounded-lg border border-slate-200/80 dark:border-white/10 bg-slate-50 dark:bg-white/[0.04] px-2 py-2 text-sm font-semibold text-primary hover:bg-muted focus-visible:outline focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-primaire"
        >
          <ExternalLink className="h-4 w-4" />
          {t("customers.ui.ouvrir_whatsapp")}</a>}
        <button
          type="button"
          onClick={onEditCustomer}
          className="inline-flex min-h-10 flex-1 items-center justify-center gap-2 whitespace-nowrap rounded-lg border border-slate-200/80 dark:border-white/10 bg-slate-50 dark:bg-white/[0.04] px-2 py-2 text-sm font-semibold text-slate-900 dark:text-slate-100 hover:bg-muted focus-visible:outline focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-primaire"
        >
          <Pencil className="h-4 w-4" />
          {isInstagram ? t("customers.ui.modifier_le_nom") : t("customers.ui.modifier_le_client")}
        </button>
        {!isInstagram && <button
          type="button"
          onClick={onDeleteCustomer}
          className="inline-flex min-h-10 w-full items-center justify-center gap-2 rounded-lg border border-destructive/20 px-3 py-2 text-sm font-semibold text-destructive hover:bg-destructive/10 focus-visible:outline focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-destructive"
        >
          <Trash2 className="h-4 w-4" />
          {t("customers.ui.supprimer_le_client")}</button>}
      </div>
    </div>
  );
});
