import React, { useState, useRef, useEffect } from 'react';
import { MoreVertical } from 'lucide-react';

interface ContextMenuProps {
  onAddTag?: () => void;
  onAddNote?: () => void;
  onMute?: () => void;
  onArchive?: () => void;
  onCopyPhone?: () => void;
  onOpenWhatsApp?: () => void;
  onEditCustomer?: () => void;
  onDeleteCustomer?: () => void;
}

export function ContextMenu({ onAddTag, onAddNote, onMute, onArchive, onCopyPhone, onOpenWhatsApp, onEditCustomer, onDeleteCustomer }: ContextMenuProps) {
  const [isOpen, setIsOpen] = useState(false);
  const menuRef = useRef<HTMLDivElement>(null);

  useEffect(() => {
    function handleClickOutside(event: MouseEvent) {
      if (menuRef.current && !menuRef.current.contains(event.target as Node)) {
        setIsOpen(false);
      }
    }
    document.addEventListener('mousedown', handleClickOutside);
    return () => document.removeEventListener('mousedown', handleClickOutside);
  }, []);

  const handleAction = (e: React.MouseEvent, action?: () => void) => {
    e.stopPropagation();
    if (action) {
      action();
    }
    setIsOpen(false);
  };

  return (
    <div className="relative inline-block text-left" ref={menuRef}>
      <button
        onClick={(e) => {
          e.stopPropagation();
          setIsOpen(!isOpen);
        }}
        className="flex items-center justify-center p-1 rounded-full text-slate-400 hover:text-slate-600 hover:bg-slate-100 focus:outline-none focus:ring-2 focus:ring-brand-500 focus:ring-offset-1"
        aria-expanded="true"
        aria-haspopup="true"
      >
        <MoreVertical className="w-4 h-4" />
      </button>

      {isOpen && (
        <div
          className="absolute right-0 z-10 w-36 mt-1 origin-top-right bg-white border border-slate-200 rounded-md shadow-lg ring-1 ring-black ring-opacity-5 focus:outline-none"
          role="menu"
          aria-orientation="vertical"
          aria-labelledby="menu-button"
        >
          <div className="py-1" role="none">
            {onEditCustomer && (
              <button
                onClick={(e) => handleAction(e, onEditCustomer)}
                className="block w-full text-left px-4 py-2 text-sm text-slate-700 hover:bg-slate-50"
                role="menuitem"
              >
                Edit Customer
              </button>
            )}
            <button
              onClick={(e) => handleAction(e, onAddTag)}
              className="block w-full text-left px-4 py-2 text-sm text-slate-700 hover:bg-slate-50"
              role="menuitem"
            >
              Add Tag
            </button>
            <button
              onClick={(e) => handleAction(e, onAddNote)}
              className="block w-full text-left px-4 py-2 text-sm text-slate-700 hover:bg-slate-50"
              role="menuitem"
            >
              Add Note
            </button>
            {onCopyPhone && (
              <button
                onClick={(e) => handleAction(e, onCopyPhone)}
                className="block w-full text-left px-4 py-2 text-sm text-slate-700 hover:bg-slate-50"
                role="menuitem"
              >
                Copy Phone
              </button>
            )}
            {onOpenWhatsApp && (
              <button
                onClick={(e) => handleAction(e, onOpenWhatsApp)}
                className="block w-full text-left px-4 py-2 text-sm text-slate-700 hover:bg-slate-50"
                role="menuitem"
              >
                Open WhatsApp
              </button>
            )}
            <button
              onClick={(e) => handleAction(e, onMute)}
              className="block w-full text-left px-4 py-2 text-sm text-slate-700 hover:bg-slate-50"
              role="menuitem"
            >
              Mute
            </button>
            <button
              onClick={(e) => handleAction(e, onArchive)}
              className="block w-full text-left px-4 py-2 text-sm text-slate-700 hover:bg-slate-50"
              role="menuitem"
            >
              Archive
            </button>
            {onDeleteCustomer && (
              <button
                onClick={(e) => handleAction(e, onDeleteCustomer)}
                className="block w-full text-left px-4 py-2 text-sm text-rose-600 hover:bg-rose-50 font-medium"
                role="menuitem"
              >
                Delete Customer
              </button>
            )}
          </div>
        </div>
      )}
    </div>
  );
}
