import React, { useEffect, useId, useRef, useState } from 'react';
import { Copy, ExternalLink, MoreVertical, Pencil, Trash2 } from 'lucide-react';
import { toastError, toastSuccess } from '@/lib/appToast';

interface ContextMenuProps {
  phone: string;
  onEditCustomer?: () => void;
  onDeleteCustomer?: () => void;
}

export function ContextMenu({ phone, onEditCustomer, onDeleteCustomer }: ContextMenuProps) {
  const [isOpen, setIsOpen] = useState(false);
  const menuRef = useRef<HTMLDivElement>(null);
  const menuId = useId();

  useEffect(() => {
    function handleClickOutside(event: MouseEvent) {
      if (menuRef.current && !menuRef.current.contains(event.target as Node)) {
        setIsOpen(false);
      }
    }

    function handleKeyDown(event: KeyboardEvent) {
      if (event.key === 'Escape') setIsOpen(false);
    }

    document.addEventListener('mousedown', handleClickOutside);
    document.addEventListener('keydown', handleKeyDown);
    return () => {
      document.removeEventListener('mousedown', handleClickOutside);
      document.removeEventListener('keydown', handleKeyDown);
    };
  }, []);

  const handleAction = (event: React.MouseEvent, action: () => void) => {
    event.stopPropagation();
    action();
    setIsOpen(false);
  };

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

  return (
    <div className="relative inline-block text-left" ref={menuRef}>
      <button
        type="button"
        onClick={(event) => {
          event.stopPropagation();
          setIsOpen((current) => !current);
        }}
        className="flex h-8 w-8 items-center justify-center rounded-lg text-slate-400 transition-colors hover:bg-slate-100 hover:text-slate-700"
        aria-expanded={isOpen}
        aria-haspopup="menu"
        aria-controls={isOpen ? menuId : undefined}
        aria-label="Actions pour ce client"
      >
        <MoreVertical className="h-4 w-4" />
      </button>

      {isOpen && (
        <div
          id={menuId}
          className="absolute right-0 z-20 mt-1 w-48 origin-top-right overflow-hidden rounded-xl border border-slate-200 bg-white p-1 shadow-lg"
          role="menu"
          aria-orientation="vertical"
        >
          <button type="button" onClick={(event) => void handleAction(event, copyPhone)} className="flex w-full items-center gap-2 rounded-lg px-3 py-2 text-left text-sm font-medium text-slate-700 hover:bg-slate-50" role="menuitem">
            <Copy className="h-4 w-4 text-slate-400" /> Copier le numéro
          </button>
          <button type="button" onClick={(event) => handleAction(event, openWhatsApp)} className="flex w-full items-center gap-2 rounded-lg px-3 py-2 text-left text-sm font-medium text-slate-700 hover:bg-slate-50" role="menuitem">
            <ExternalLink className="h-4 w-4 text-slate-400" /> Ouvrir WhatsApp
          </button>
          {onEditCustomer && (
            <button type="button" onClick={(event) => handleAction(event, onEditCustomer)} className="flex w-full items-center gap-2 rounded-lg px-3 py-2 text-left text-sm font-medium text-slate-700 hover:bg-slate-50" role="menuitem">
              <Pencil className="h-4 w-4 text-slate-400" /> Modifier le client
            </button>
          )}
          {onDeleteCustomer && (
            <button type="button" onClick={(event) => handleAction(event, onDeleteCustomer)} className="flex w-full items-center gap-2 rounded-lg px-3 py-2 text-left text-sm font-medium text-red-700 hover:bg-red-50" role="menuitem">
              <Trash2 className="h-4 w-4" /> Supprimer le client
            </button>
          )}
        </div>
      )}
    </div>
  );
}
