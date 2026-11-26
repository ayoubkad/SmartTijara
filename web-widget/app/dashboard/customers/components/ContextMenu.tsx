'use client';

import { useI18n } from '@/lib/i18n';
import React, { useState } from 'react';
import { Copy, ExternalLink, Pencil, Trash2 } from 'lucide-react';
import { toastError, toastSuccess } from '@/lib/appToast';
import { ActionMenu, type ActionMenuAction } from '@/components/ui/action-menu';
import { maskPhone } from '@/lib/phone';

interface ContextMenuProps {
  phone?: string | null;
  customerName?: string | null;
  channel?: 'WHATSAPP' | 'INSTAGRAM';
  instagramUsername?: string | null;
  onEditCustomer?: () => void;
  onDeleteCustomer?: () => void;
  onDeleteConversation?: () => void;
}

export function ContextMenu({
  phone,
  customerName,
  channel = 'WHATSAPP',
  instagramUsername,
  onEditCustomer,
  onDeleteCustomer,
  onDeleteConversation,
}: ContextMenuProps) {
  const { t } = useI18n();
  const [isOpen, setIsOpen] = useState(false);
  const isInstagram = channel === 'INSTAGRAM';

  const copyPhone = async () => {
    if (!phone) return;
    try {
      await navigator.clipboard.writeText(phone);
      toastSuccess("customers.ui.numero_de_telephone_copie");
    } catch {
      toastError("customers.ui.impossible_de_copier_le_numero");
    }
  };

  const copyUsername = async () => {
    if (!instagramUsername) return;
    try {
      await navigator.clipboard.writeText(instagramUsername);
      toastSuccess("customers.ui.nom_utilisateur_copie");
    } catch {
      toastError("customers.ui.impossible_de_copier_le_numero");
    }
  };

  const openWhatsApp = () => {
    if (!phone) return;
    const normalizedPhone = phone.replace(/[^0-9]/g, '');
    window.open(`https://wa.me/${normalizedPhone}`, '_blank', 'noopener,noreferrer');
  };

  const openInstagram = () => {
    const url = instagramUsername
      ? `https://ig.me/m/${encodeURIComponent(instagramUsername)}`
      : 'https://www.instagram.com/';
    window.open(url, '_blank', 'noopener,noreferrer');
  };

  const actions: ActionMenuAction[] = [];

  if (isInstagram) {
    actions.push({
      label: t("customers.ui.ouvrir_sur_instagram"),
      icon: ExternalLink,
      onSelect: openInstagram,
    });
    if (instagramUsername) {
      actions.push({
        label: t("customers.ui.copier_nom_utilisateur"),
        icon: Copy,
        onSelect: () => { void copyUsername(); },
      });
    }
  } else {
    if (phone) {
      actions.push({ label: t("customers.ui.copier_le_numero"), icon: Copy, onSelect: () => { void copyPhone(); } });
      actions.push({ label: t("customers.ui.ouvrir_whatsapp"), icon: ExternalLink, onSelect: openWhatsApp });
    }
    if (onEditCustomer) {
      actions.push({ label: t("customers.ui.modifier_le_client"), icon: Pencil, onSelect: onEditCustomer });
    }
  }

  const handleDelete = onDeleteConversation || onDeleteCustomer;
  if (handleDelete) {
    actions.push({
      label: t("customers.ui.supprimer_la_conversation"),
      icon: Trash2,
      onSelect: handleDelete,
      tone: 'danger',
    });
  }

  const displayName = customerName || (instagramUsername ? `@${instagramUsername}` : phone ? t('customers.identity.phone', { digits: phone.slice(-4) }) : t('customers.ui.client'));

  return (
    <ActionMenu
      label={t("customers.menu.actions", { name: displayName })}
      open={isOpen}
      onOpenChange={setIsOpen}
      actions={actions}
    />
  );
}
