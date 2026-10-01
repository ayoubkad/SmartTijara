'use client';

import React, { useCallback, useEffect, useId, useLayoutEffect, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { MoreVertical, type LucideIcon } from 'lucide-react';

export interface ActionMenuAction {
  label: string;
  icon: LucideIcon;
  onSelect: () => void;
  tone?: 'danger';
}

interface ActionMenuProps {
  label: string;
  open: boolean;
  onOpenChange: (open: boolean) => void;
  actions: ActionMenuAction[];
}

interface MenuPosition {
  top: number;
  left: number;
  width: number;
  maxHeight: number;
  direction: 'ltr' | 'rtl';
}

const VIEWPORT_GUTTER = 8;
const MENU_WIDTH = 184;
const MENU_GAP = 6;

/** A controlled menu: the parent can keep only one product's actions open. */
export function ActionMenu({ label, open, onOpenChange, actions }: ActionMenuProps) {
  const generatedId = useId();
  const triggerId = `action-menu-trigger-${generatedId}`;
  const menuId = `action-menu-${generatedId}`;
  const triggerRef = useRef<HTMLButtonElement>(null);
  const menuRef = useRef<HTMLDivElement>(null);
  const itemRefs = useRef<Array<HTMLButtonElement | null>>([]);
  const requestedIndexRef = useRef(0);
  const closingRef = useRef(false);
  const [portalTarget, setPortalTarget] = useState<HTMLElement | null>(null);
  const [position, setPosition] = useState<MenuPosition | null>(null);
  const [activeIndex, setActiveIndex] = useState(0);

  const closeMenu = useCallback((restoreFocus = false) => {
    if (!open || closingRef.current) return;
    closingRef.current = true;
    onOpenChange(false);
    if (restoreFocus && triggerRef.current?.isConnected) {
      triggerRef.current.focus({ preventScroll: true });
    }
  }, [onOpenChange, open]);

  useLayoutEffect(() => {
    closingRef.current = false;
    if (!open) {
      setPosition(null);
      return;
    }
    // Keep dashboard variables and scoped focus styles without clipping the
    // fixed menu inside the product card or the scrollable list.
    setPortalTarget(triggerRef.current?.closest<HTMLElement>('.commerce-app') ?? document.body);
  }, [open]);

  useLayoutEffect(() => {
    const trigger = triggerRef.current;
    const menu = menuRef.current;
    if (!open || !portalTarget || !trigger || !menu) return;

    const bounds = trigger.getBoundingClientRect();
    const viewportWidth = document.documentElement.clientWidth;
    const viewportHeight = window.innerHeight;
    const availableWidth = Math.max(0, viewportWidth - VIEWPORT_GUTTER * 2);
    const width = Math.min(MENU_WIDTH, availableWidth);
    const maxHeight = Math.max(0, viewportHeight - VIEWPORT_GUTTER * 2);
    const height = Math.min(menu.getBoundingClientRect().height, maxHeight);
    const direction = window.getComputedStyle(trigger).direction === 'rtl' ? 'rtl' : 'ltr';
    const preferredLeft = direction === 'rtl' ? bounds.left : bounds.right - width;
    const left = Math.max(VIEWPORT_GUTTER, Math.min(preferredLeft, viewportWidth - width - VIEWPORT_GUTTER));
    const below = bounds.bottom + MENU_GAP;
    const preferredTop = below + height <= viewportHeight - VIEWPORT_GUTTER
      ? below
      : bounds.top - height - MENU_GAP;
    const top = Math.max(VIEWPORT_GUTTER, Math.min(preferredTop, viewportHeight - height - VIEWPORT_GUTTER));

    setPosition({ top, left, width, maxHeight, direction });
    const index = Math.min(requestedIndexRef.current, Math.max(0, actions.length - 1));
    setActiveIndex(index);
  }, [actions.length, open, portalTarget]);

  useLayoutEffect(() => {
    if (!open || !position) return;
    // The portal is mounted hidden while it is measured. Defer focus until
    // the visible, positioned menu has committed, including on later opens.
    let frame = 0;
    const focusWhenVisible = () => {
      const menu = menuRef.current;
      if (closingRef.current || !menu?.isConnected) return;
      if (window.getComputedStyle(menu).visibility !== 'visible') {
        frame = window.requestAnimationFrame(focusWhenVisible);
        return;
      }
      const focusedElement = document.activeElement;
      if (focusedElement !== triggerRef.current && focusedElement !== document.body && !menu.contains(focusedElement)) return;
      const index = Math.min(requestedIndexRef.current, Math.max(0, actions.length - 1));
      itemRefs.current[index]?.focus({ preventScroll: true });
    };
    frame = window.requestAnimationFrame(focusWhenVisible);
    return () => window.cancelAnimationFrame(frame);
  }, [actions.length, open, position]);

  useEffect(() => {
    if (!open) return;

    const isInside = (target: EventTarget | null) => target instanceof Node
      && (triggerRef.current?.contains(target) || menuRef.current?.contains(target));
    const onPointerDown = (event: PointerEvent) => {
      if (!isInside(event.target)) closeMenu();
    };
    const onFocusIn = (event: FocusEvent) => {
      if (!isInside(event.target)) closeMenu();
    };
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === 'Escape') {
        event.preventDefault();
        closeMenu(true);
      }
    };
    const onScroll = (event: Event) => {
      // A long action list can scroll independently; moving the page closes it.
      if (event.target instanceof Node && menuRef.current?.contains(event.target)) return;
      closeMenu(!!menuRef.current?.contains(document.activeElement));
    };
    const onResize = () => closeMenu(!!menuRef.current?.contains(document.activeElement));

    document.addEventListener('pointerdown', onPointerDown);
    document.addEventListener('focusin', onFocusIn);
    document.addEventListener('keydown', onKeyDown);
    document.addEventListener('scroll', onScroll, true);
    window.addEventListener('resize', onResize);
    window.visualViewport?.addEventListener('resize', onResize);
    window.visualViewport?.addEventListener('scroll', onResize);
    return () => {
      document.removeEventListener('pointerdown', onPointerDown);
      document.removeEventListener('focusin', onFocusIn);
      document.removeEventListener('keydown', onKeyDown);
      document.removeEventListener('scroll', onScroll, true);
      window.removeEventListener('resize', onResize);
      window.visualViewport?.removeEventListener('resize', onResize);
      window.visualViewport?.removeEventListener('scroll', onResize);
    };
  }, [closeMenu, open]);

  const focusItem = (index: number) => {
    if (!actions.length) return;
    const nextIndex = (index + actions.length) % actions.length;
    setActiveIndex(nextIndex);
    itemRefs.current[nextIndex]?.focus({ preventScroll: true });
  };

  const selectAction = (action: ActionMenuAction) => {
    if (closingRef.current) return;
    closeMenu(true);
    // Let the closed menu commit before a dialog's focus hook records its
    // opener. No later menu cleanup can then steal focus from that dialog.
    window.requestAnimationFrame(() => action.onSelect());
  };

  return (
    <div className="commerce-action-menu">
      <button
        ref={triggerRef}
        id={triggerId}
        type="button"
        className="commerce-action-menu__trigger"
        aria-label={label}
        aria-haspopup="menu"
        aria-expanded={open}
        aria-controls={menuId}
        onClick={(event) => {
          event.stopPropagation();
          if (open) closeMenu(true);
          else {
            requestedIndexRef.current = 0;
            onOpenChange(true);
          }
        }}
        onKeyDown={(event) => {
          if (event.key !== 'ArrowDown' && event.key !== 'ArrowUp') return;
          event.preventDefault();
          event.stopPropagation();
          requestedIndexRef.current = event.key === 'ArrowUp' ? Math.max(0, actions.length - 1) : 0;
          if (open) focusItem(requestedIndexRef.current);
          else onOpenChange(true);
        }}
      >
        <MoreVertical aria-hidden="true" className="h-5 w-5" />
      </button>

      {open && portalTarget && createPortal(
        <div
          ref={menuRef}
          id={menuId}
          role="menu"
          aria-labelledby={triggerId}
          aria-orientation="vertical"
          className="commerce-action-menu__menu"
          dir={position?.direction}
          style={{
            position: 'fixed',
            top: position?.top ?? 0,
            left: position?.left ?? 0,
            width: position?.width ?? MENU_WIDTH,
            maxHeight: position?.maxHeight ?? 'calc(100dvh - 16px)',
            overflowY: 'auto',
            visibility: position ? 'visible' : 'hidden',
          }}
          onClick={(event) => event.stopPropagation()}
          onKeyDown={(event) => {
            if (event.key === 'Tab') {
              // Put focus back in the card's DOM order before the browser
              // performs its normal forward or backward Tab navigation.
              closeMenu(true);
              return;
            }
            if (event.key === 'Escape') {
              event.preventDefault();
              event.stopPropagation();
              closeMenu(true);
              return;
            }
            const nextIndex = event.key === 'ArrowDown' ? activeIndex + 1
              : event.key === 'ArrowUp' ? activeIndex - 1
                : event.key === 'Home' ? 0
                  : event.key === 'End' ? actions.length - 1
                    : null;
            if (nextIndex !== null) {
              event.preventDefault();
              event.stopPropagation();
              focusItem(nextIndex);
            }
          }}
        >
          {actions.map((action, index) => {
            const Icon = action.icon;
            return (
              <button
                key={`${action.label}-${index}`}
                ref={(element) => { itemRefs.current[index] = element; }}
                type="button"
                role="menuitem"
                tabIndex={index === activeIndex ? 0 : -1}
                className="commerce-action-menu__item"
                data-tone={action.tone}
                onFocus={() => setActiveIndex(index)}
                onClick={() => selectAction(action)}
              >
                <Icon aria-hidden="true" className="h-4 w-4 shrink-0" />
                <span>{action.label}</span>
              </button>
            );
          })}
        </div>,
        portalTarget,
      )}
    </div>
  );
}
