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
  const [isOpen, setIsOpen] = useState(false);

  const copyPhone = async () => {
    try {
      await navigator.clipboard.writeText(phone);
      toastSuccess('Numéro de téléphone copié.');
    } catch {
      toastError('Impossible de copier le numéro.');
    }
  };

  const openWhatsApp = () => {
    const normalizedPhone = phone.replace(/[^0-9]/g, '');
    window.open(`https://wa.me/${normalizedPhone}`, '_blank', 'noopener,noreferrer');
  };

  const actions: ActionMenuAction[] = [
    { label: 'Copier le numéro', icon: Copy, onSelect: () => { void copyPhone(); } },
    { label: 'Ouvrir WhatsApp', icon: ExternalLink, onSelect: openWhatsApp },
  ];
  if (onEditCustomer) actions.push({ label: 'Modifier le client', icon: Pencil, onSelect: onEditCustomer });
  if (onDeleteCustomer) actions.push({ label: 'Supprimer le client', icon: Trash2, onSelect: onDeleteCustomer, tone: 'danger' });

  return (
    <ActionMenu
      label={`Actions pour ${customerName || maskPhone(phone)}`}
      open={isOpen}
      onOpenChange={setIsOpen}
      actions={actions}
    />
  );
}
