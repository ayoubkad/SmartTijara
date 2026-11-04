'use client';

import { useI18n } from '@/lib/i18n';
import React, { useState } from 'react';
import { Copy, ExternalLink, Pencil, Trash2 } from 'lucide-react';
import { toastError, toastSuccess } from '@/lib/appToast';
import { ActionMenu, type ActionMenuAction } from '@/components/ui/action-menu';
import { maskPhone } from '@/lib/phone';

interface ContextMenuProps {
  phone: string;
  customerName?: string | null;
  onEditCustomer?: () => void;
  onDeleteCustomer?: () => void;
}

export function ContextMenu({ phone, customerName, onEditCustomer, onDeleteCustomer }: ContextMenuProps) {
  const { t } = useI18n();
  const [isOpen, setIsOpen] = useState(false);

  const copyPhone = async () => {
    try {
      await navigator.clipboard.writeText(phone);
      toastSuccess("customers.ui.numero_de_telephone_copie");
    } catch {
      toastError("customers.ui.impossible_de_copier_le_numero");
    }
  };

  const openWhatsApp = () => {
    const normalizedPhone = phone.replace(/[^0-9]/g, '');
    window.open(`https://wa.me/${normalizedPhone}`, '_blank', 'noopener,noreferrer');
  };

  const actions: ActionMenuAction[] = [
    { label: t("customers.ui.copier_le_numero"), icon: Copy, onSelect: () => { void copyPhone(); } },
    { label: t("customers.ui.ouvrir_whatsapp"), icon: ExternalLink, onSelect: openWhatsApp },
  ];
  if (onEditCustomer) actions.push({ label: t("customers.ui.modifier_le_client"), icon: Pencil, onSelect: onEditCustomer });
  if (onDeleteCustomer) actions.push({ label: t("customers.ui.supprimer_le_client"), icon: Trash2, onSelect: onDeleteCustomer, tone: 'danger' });

  return (
    <ActionMenu
      label={t("customers.menu.actions", { name: customerName || maskPhone(phone) })}
      open={isOpen}
      onOpenChange={setIsOpen}
      actions={actions}
    />
  );
}
