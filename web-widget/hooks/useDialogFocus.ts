'use client';

import { useEffect } from 'react';

/** Keep keyboard navigation inside a visible dialog and restore its opener. */
export function useDialogFocus(titleId: string, open = true) {
  useEffect(() => {
    if (!open) return;
    const dialog = document.getElementById(titleId)?.closest<HTMLElement>('[role="dialog"], [role="alertdialog"]');
    if (!dialog) return;
    const opener = document.activeElement as HTMLElement | null;
    const focusable = () => Array.from(dialog.querySelectorAll<HTMLElement>('button:not(:disabled), input:not(:disabled), textarea:not(:disabled), select:not(:disabled), a[href], [tabindex="0"]')).filter(element => element.getClientRects().length > 0);
    const controls = focusable();
    (dialog.querySelector<HTMLElement>('input:not([type="file"]), textarea') ?? controls[0])?.focus();
    const trap = (event: KeyboardEvent) => {
      if (event.key !== 'Tab') return;
      const elements = focusable();
      const first = elements[0];
      const last = elements[elements.length - 1];
      if (!first) { event.preventDefault(); return; }
      if (event.shiftKey && (document.activeElement === first || !dialog.contains(document.activeElement))) {
        event.preventDefault(); last.focus();
      } else if (!event.shiftKey && (document.activeElement === last || !dialog.contains(document.activeElement))) {
        event.preventDefault(); first.focus();
      }
    };
    document.addEventListener('keydown', trap);
    return () => { document.removeEventListener('keydown', trap); if (opener?.isConnected) opener.focus(); };
  }, [titleId, open]);
}
