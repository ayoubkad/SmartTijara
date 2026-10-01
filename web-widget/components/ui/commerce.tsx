'use client';

import React, { useEffect, useId, useRef, useState } from 'react';
import { Check, ChevronDown } from 'lucide-react';

const join = (...values: (string | undefined)[]) => values.filter(Boolean).join(' ');

export const Button = React.forwardRef<HTMLButtonElement, React.ButtonHTMLAttributes<HTMLButtonElement> & { variant?: 'primary' | 'secondary' | 'ghost' | 'danger' }>(function Button({ variant = 'secondary', className, type = 'button', ...props }, ref) {
  return <button ref={ref} type={type} className={join('ui-button', `ui-button--${variant}`, className)} {...props} />;
});
export const Input = React.forwardRef<HTMLInputElement, React.InputHTMLAttributes<HTMLInputElement>>(function Input({ className, ...props }, ref) {
  return <input ref={ref} className={join('ui-input', className)} {...props} />;
});
export function Card({ className, ...props }: React.HTMLAttributes<HTMLDivElement>) {
  return <div className={join('ui-card', className)} {...props} />;
}
export type BadgeTone = 'neutral' | 'brand' | 'info' | 'ai' | 'communication' | 'success' | 'warning' | 'danger';
export function Badge({ tone = 'neutral', className, ...props }: React.HTMLAttributes<HTMLSpanElement> & { tone?: BadgeTone }) {
  return <span className={join('ui-badge', `ui-badge--${tone}`, className)} {...props} />;
}
// The caller owns selection, panel IDs and keyboard navigation.
export function Tab({ className, ...props }: React.ButtonHTMLAttributes<HTMLButtonElement>) {
  return <button type="button" role="tab" className={join('ui-tab', className)} {...props} />;
}
export type GlassSurfaceVariant = 'popover' | 'dialog' | 'floating';
export function GlassSurface({
  variant = 'popover',
  className,
  ...props
}: React.HTMLAttributes<HTMLDivElement> & { variant?: GlassSurfaceVariant }) {
  return (
    <div
      className={join('ui-glass-surface', `ui-glass-surface--${variant}`, className)}
      {...props}
    />
  );
}
export interface SelectOption<Value extends string = string> {
  value: Value;
  label: string;
  disabled?: boolean;
}
export function Select<Value extends string>({
  id,
  value,
  options,
  onValueChange,
  ariaLabel,
  className,
  disabled = false,
}: {
  id?: string;
  value: Value;
  options: SelectOption<Value>[];
  onValueChange: (value: Value) => void;
  ariaLabel: string;
  className?: string;
  disabled?: boolean;
}) {
  const generatedId = useId();
  const controlId = id ?? `select-${generatedId}`;
  const listboxId = `${controlId}-listbox`;
  const triggerRef = useRef<HTMLButtonElement>(null);
  const rootRef = useRef<HTMLDivElement>(null);
  const typeaheadRef = useRef('');
  const typeaheadTimerRef = useRef<number | null>(null);
  const selectedIndex = Math.max(0, options.findIndex((option) => option.value === value));
  const [open, setOpen] = useState(false);
  const [activeIndex, setActiveIndex] = useState(selectedIndex);
  const selectedOption = options[selectedIndex];

  useEffect(() => {
    if (!open) setActiveIndex(selectedIndex);
  }, [open, selectedIndex]);

  useEffect(() => {
    if (!open) return;
    const onPointerDown = (event: MouseEvent) => {
      if (!rootRef.current?.contains(event.target as Node)) setOpen(false);
    };
    document.addEventListener('mousedown', onPointerDown);
    return () => document.removeEventListener('mousedown', onPointerDown);
  }, [open]);

  useEffect(() => () => {
    if (typeaheadTimerRef.current !== null) window.clearTimeout(typeaheadTimerRef.current);
  }, []);

  const findEnabled = (start: number, direction: 1 | -1) => {
    for (let offset = 1; offset <= options.length; offset += 1) {
      const index = (start + direction * offset + options.length) % options.length;
      if (!options[index]?.disabled) return index;
    }
    return start;
  };

  const commit = (index: number) => {
    const option = options[index];
    if (!option || option.disabled) return;
    onValueChange(option.value);
    setOpen(false);
    window.requestAnimationFrame(() => triggerRef.current?.focus());
  };

  return (
    <div ref={rootRef} className={join('ui-select', className)}>
      <button
        ref={triggerRef}
        id={controlId}
        type="button"
        role="combobox"
        aria-label={ariaLabel}
        aria-haspopup="listbox"
        aria-expanded={open}
        aria-controls={listboxId}
        aria-activedescendant={open ? `${controlId}-option-${activeIndex}` : undefined}
        disabled={disabled}
        className="ui-select__trigger"
        onClick={() => {
          setActiveIndex(selectedIndex);
          setOpen((current) => !current);
        }}
        onKeyDown={(event) => {
          if (event.key === 'Escape' && open) {
            event.preventDefault();
            setOpen(false);
            return;
          }
          if (event.key === 'Tab') {
            setOpen(false);
            return;
          }
          if (event.key === 'ArrowDown' || event.key === 'ArrowUp') {
            event.preventDefault();
            const direction = event.key === 'ArrowDown' ? 1 : -1;
            setActiveIndex((current) => findEnabled(open ? current : selectedIndex - direction, direction));
            setOpen(true);
            return;
          }
          if (event.key === 'Home' || event.key === 'End') {
            event.preventDefault();
            const start = event.key === 'Home' ? -1 : options.length;
            const direction = event.key === 'Home' ? 1 : -1;
            setActiveIndex(findEnabled(start, direction));
            setOpen(true);
            return;
          }
          if (event.key === 'Enter' || event.key === ' ') {
            event.preventDefault();
            if (open) commit(activeIndex);
            else {
              setActiveIndex(selectedIndex);
              setOpen(true);
            }
            return;
          }
          if (event.key.length === 1 && !event.altKey && !event.ctrlKey && !event.metaKey) {
            typeaheadRef.current += event.key.toLocaleLowerCase('fr-FR');
            if (typeaheadTimerRef.current !== null) window.clearTimeout(typeaheadTimerRef.current);
            typeaheadTimerRef.current = window.setTimeout(() => {
              typeaheadRef.current = '';
            }, 500);
            const match = options.findIndex((option) =>
              !option.disabled && option.label.toLocaleLowerCase('fr-FR').startsWith(typeaheadRef.current),
            );
            if (match >= 0) {
              event.preventDefault();
              setActiveIndex(match);
              setOpen(true);
            }
          }
        }}
      >
        <span className="min-w-0 truncate">{selectedOption?.label}</span>
        <ChevronDown aria-hidden="true" className={join('h-4 w-4 shrink-0 transition-transform', open ? 'rotate-180' : undefined)} />
      </button>
      {open && (
        <GlassSurface id={listboxId} role="listbox" aria-label={ariaLabel} variant="popover" className="ui-select__listbox">
          {options.map((option, index) => (
            <div
              key={option.value}
              id={`${controlId}-option-${index}`}
              role="option"
              aria-selected={option.value === value}
              aria-disabled={option.disabled || undefined}
              data-active={index === activeIndex ? 'true' : undefined}
              className="ui-select__option"
              onMouseMove={() => {
                if (!option.disabled) setActiveIndex(index);
              }}
              onMouseDown={(event) => event.preventDefault()}
              onClick={() => commit(index)}
            >
              <span className="min-w-0 flex-1 truncate">{option.label}</span>
              {option.value === value && <Check aria-hidden="true" className="h-4 w-4 shrink-0" />}
            </div>
          ))}
        </GlassSurface>
      )}
    </div>
  );
}
export function Table({ className, ...props }: React.TableHTMLAttributes<HTMLTableElement>) {
  return <table className={join('ui-table', className)} {...props} />;
}
export function PageHeader({ title, description, actions, status }: { title: string; description?: string; actions?: React.ReactNode; status?: React.ReactNode }) {
  return <header className="ui-page-header"><div className="min-w-0"><div className="flex flex-wrap items-center gap-3"><h1>{title}</h1>{status}</div>{description && <p>{description}</p>}</div>{actions && <div className="flex min-w-0 max-w-full flex-wrap items-center gap-2">{actions}</div>}</header>;
}
