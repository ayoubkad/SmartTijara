'use client';

import React, { useEffect, useId, useRef, useState } from 'react';
import { Check, ChevronDown, Loader2, TrendingDown, TrendingUp, Minus, X } from 'lucide-react';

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
export function PageHeader({ actions, status }: { title?: string; description?: string; actions?: React.ReactNode; status?: React.ReactNode }) {
  if (!status && !actions) return null;
  return (
    <header className="ui-page-header">
      {status ? <div className="flex min-w-0 flex-wrap items-center gap-3">{status}</div> : <div />}
      {actions && <div className="flex min-w-0 max-w-full flex-wrap items-center gap-2 ms-auto">{actions}</div>}
    </header>
  );
}

/** Accessible RTL-safe Switch where ON = filled brand/emerald track and knob sits at the ON end. */
export function Switch({
  checked,
  onCheckedChange,
  ariaLabel,
  disabled = false,
  loading = false,
  id,
  className,
}: {
  checked: boolean;
  onCheckedChange: (next: boolean) => void;
  ariaLabel: string;
  disabled?: boolean;
  loading?: boolean;
  id?: string;
  className?: string;
}) {
  return (
    <button
      id={id}
      type="button"
      role="switch"
      aria-checked={checked}
      aria-label={ariaLabel}
      disabled={disabled || loading}
      onClick={() => onCheckedChange(!checked)}
      className={join(
        'relative inline-flex h-6 w-11 shrink-0 cursor-pointer items-center rounded-full border-2 border-transparent transition-colors duration-200 ease-out focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring focus-visible:ring-offset-2 focus-visible:ring-offset-background disabled:cursor-not-allowed disabled:opacity-50',
        checked ? 'bg-[#0F3D3E] dark:bg-primary' : 'bg-slate-300 dark:bg-[#24322E]',
        className,
      )}
    >
      <span
        aria-hidden="true"
        className={join(
          'pointer-events-none inline-flex h-5 w-5 transform items-center justify-center rounded-full bg-[var(--switch-knob,#FFFFFF)] shadow-sm ring-0 transition-transform duration-200 ease-out',
          checked ? 'translate-x-5 rtl:-translate-x-5' : 'translate-x-0',
        )}
      >
        {loading && <Loader2 className="h-3 w-3 animate-spin text-slate-500" />}
      </span>
    </button>
  );
}

/** Smooth count-up number that renders the exact value immediately for SSR/tests and interpolates updates on client. */
export function AnimatedNumber({
  value,
  format,
  className,
}: {
  value: number;
  format: (val: number) => string;
  className?: string;
}) {
  const [displayValue, setDisplayValue] = useState<number>(value);
  const previousRef = useRef<number>(value);

  useEffect(() => {
    const start = previousRef.current;
    const end = value;
    previousRef.current = end;
    if (start === end || typeof window === 'undefined' || typeof window.requestAnimationFrame !== 'function') {
      setDisplayValue(end);
      return;
    }
    if (window.matchMedia?.('(prefers-reduced-motion: reduce)').matches) {
      setDisplayValue(end);
      return;
    }
    let rafId = 0;
    const duration = 360;
    const startTime = performance.now();
    const step = (now: number) => {
      const progress = Math.min(1, (now - startTime) / duration);
      const eased = 1 - Math.pow(1 - progress, 3);
      setDisplayValue(start + (end - start) * eased);
      if (progress < 1) {
        rafId = window.requestAnimationFrame(step);
      } else {
        setDisplayValue(end);
      }
    };
    rafId = window.requestAnimationFrame(step);
    return () => window.cancelAnimationFrame(rafId);
  }, [value]);

  return <span className={join('tabular-nums', className)}>{format(displayValue)}</span>;
}

/** Minimalist inline SVG Sparkline for KPI cards. */
export function Sparkline({
  data,
  className,
}: {
  data: number[];
  className?: string;
}) {
  const gradientId = useId();
  const points = data.length >= 2 ? data : [0, ...(data.length === 1 ? data : [0])];
  const width = 96;
  const height = 32;
  const pad = 3;
  const max = Math.max(...points, 1);
  const min = Math.min(...points, 0);
  const range = Math.max(max - min, 1);

  const coords = points.map((val, index) => {
    const x = pad + (index / (points.length - 1)) * (width - pad * 2);
    const y = height - pad - ((val - min) / range) * (height - pad * 2);
    return `${x.toFixed(1)},${y.toFixed(1)}`;
  });

  const linePath = `M ${coords.join(' L ')}`;
  const areaPath = `${linePath} L ${width - pad},${height - pad} L ${pad},${height - pad} Z`;

  return (
    <svg
      viewBox={`0 0 ${width} ${height}`}
      aria-hidden="true"
      className={join('h-8 w-24 shrink-0 overflow-visible', className)}
    >
      <defs>
        <linearGradient id={gradientId} x1="0" y1="0" x2="0" y2="1">
          <stop offset="0%" stopColor="#10B981" stopOpacity="0.28" />
          <stop offset="100%" stopColor="#10B981" stopOpacity="0" />
        </linearGradient>
      </defs>
      <path d={areaPath} fill={`url(#${gradientId})`} />
      <path d={linePath} fill="none" stroke="#10B981" strokeWidth="1.75" strokeLinecap="round" strokeLinejoin="round" />
    </svg>
  );
}

/** Reusable KPI Card supporting hero (with sparkline + delta chip) and compact secondary variants. */
export function KpiCard({
  label,
  children,
  helper,
  icon,
  delta,
  deltaLabel,
  sparkline,
  variant = 'compact',
  testId,
  className,
}: {
  label: string;
  children: React.ReactNode;
  helper?: string;
  icon?: React.ReactNode;
  delta?: number | null;
  deltaLabel?: string;
  sparkline?: number[];
  variant?: 'hero' | 'compact';
  testId?: string;
  className?: string;
}) {
  return (
    <div
      data-testid={testId}
      className={join(
        'commerce-metric relative flex flex-col justify-between overflow-hidden rounded-xl border border-border bg-card transition-all',
        variant === 'hero'
          ? 'p-5 sm:p-6 ring-1 ring-emerald-500/10 dark:ring-emerald-400/15 bg-gradient-to-br from-card via-card to-emerald-50/40 dark:to-emerald-950/20'
          : 'p-4 sm:p-5',
        className,
      )}
    >
      <div className="flex items-center justify-between gap-2">
        <span className="text-xs font-medium text-muted-foreground">{label}</span>
        {icon && <span className="commerce-metric__icon">{icon}</span>}
      </div>
      <div className="mt-2.5 flex items-end justify-between gap-3">
        <div className="min-w-0 flex-1">{children}</div>
        {sparkline && sparkline.length > 0 && <Sparkline data={sparkline} />}
      </div>
      <div className="mt-2.5 flex flex-wrap items-center gap-2 text-xs text-muted-foreground">
        {delta != null && (
          <span
            className={join(
              'inline-flex items-center gap-1 rounded-full px-2 py-0.5 text-xs font-semibold tabular-nums',
              delta > 0
                ? 'bg-emerald-50 text-emerald-700 border border-emerald-200/80 dark:bg-emerald-500/15 dark:text-emerald-300 dark:border-emerald-500/25'
                : delta < 0
                  ? 'bg-rose-50 text-rose-700 border border-rose-200/80 dark:bg-rose-500/15 dark:text-rose-300 dark:border-rose-500/25'
                  : 'bg-muted text-muted-foreground border border-border',
            )}
          >
            {delta > 0 ? (
              <TrendingUp className="h-3 w-3" aria-hidden="true" />
            ) : delta < 0 ? (
              <TrendingDown className="h-3 w-3" aria-hidden="true" />
            ) : (
              <Minus className="h-3 w-3" aria-hidden="true" />
            )}
            <bdi dir="ltr">{deltaLabel ?? `${delta > 0 ? '+' : ''}${delta.toFixed(1)}%`}</bdi>
          </span>
        )}
        {helper && <span className="leading-snug break-words">{helper}</span>}
      </div>
    </div>
  );
}

export interface SegmentedTabItem<Value extends string = string> {
  value: Value;
  label: string;
  count?: number | string;
  icon?: React.ElementType;
}

/** Accessible RTL-aware Segmented Tabs component. */
export function Tabs<Value extends string>({
  value,
  onValueChange,
  items,
  ariaLabel,
  className,
}: {
  value: Value;
  onValueChange: (next: Value) => void;
  items: SegmentedTabItem<Value>[];
  ariaLabel: string;
  className?: string;
}) {
  const tabRefs = useRef<Array<HTMLButtonElement | null>>([]);
  return (
    <div
      role="tablist"
      aria-label={ariaLabel}
      className={join(
        'inline-flex flex-wrap items-center gap-1 rounded-lg border border-border bg-muted/70 p-1',
        className,
      )}
    >
      {items.map((item, idx) => {
        const selected = item.value === value;
        const Icon = item.icon;
        return (
          <button
            key={item.value}
            ref={(el) => { tabRefs.current[idx] = el; }}
            type="button"
            role="tab"
            aria-selected={selected}
            tabIndex={selected ? 0 : -1}
            onClick={() => onValueChange(item.value)}
            onKeyDown={(event) => {
              const isRtl = typeof document !== 'undefined' && document.documentElement.dir === 'rtl';
              let nextIdx = -1;
              if (event.key === (isRtl ? 'ArrowLeft' : 'ArrowRight')) nextIdx = (idx + 1) % items.length;
              else if (event.key === (isRtl ? 'ArrowRight' : 'ArrowLeft')) nextIdx = (idx - 1 + items.length) % items.length;
              else if (event.key === 'Home') nextIdx = 0;
              else if (event.key === 'End') nextIdx = items.length - 1;
              if (nextIdx >= 0) {
                event.preventDefault();
                tabRefs.current[nextIdx]?.focus();
                onValueChange(items[nextIdx].value);
              }
            }}
            className={join(
              'inline-flex min-h-8 items-center gap-1.5 rounded-md px-3 py-1.5 text-xs font-medium transition-all',
              selected
                ? 'bg-card text-foreground font-semibold shadow-xs ring-1 ring-border/80'
                : 'text-muted-foreground hover:text-foreground',
            )}
          >
            {Icon && <Icon className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />}
            <span>{item.label}</span>
            {item.count !== undefined && (
              <span
                className={join(
                  'rounded-full px-1.5 py-0.2 text-xs tabular-nums',
                  selected ? 'bg-accent text-accent-foreground' : 'bg-background/70 text-muted-foreground',
                )}
              >
                {item.count}
              </span>
            )}
          </button>
        );
      })}
    </div>
  );
}

/** Accessible Modal Dialog primitive with Escape + backdrop dismissal. */
export function Modal({
  open,
  onClose,
  title,
  description,
  closeLabel,
  footer,
  children,
  maxWidthClass = 'max-w-lg',
}: {
  open: boolean;
  onClose: () => void;
  title: string;
  description?: string;
  closeLabel: string;
  footer?: React.ReactNode;
  children: React.ReactNode;
  maxWidthClass?: string;
}) {
  const titleId = useId();
  useEffect(() => {
    if (!open || typeof window === 'undefined') return;
    const handleKey = (event: KeyboardEvent) => {
      if (event.key === 'Escape') onClose();
    };
    window.addEventListener('keydown', handleKey);
    return () => window.removeEventListener('keydown', handleKey);
  }, [open, onClose]);

  if (!open) return null;

  return (
    <div className="fixed inset-0 z-[100] flex items-center justify-center p-4 sm:p-6" role="dialog" aria-modal="true" aria-labelledby={titleId}>
      <button type="button" className="ui-dialog-backdrop absolute inset-0" onClick={onClose} aria-label={closeLabel} />
      <GlassSurface variant="dialog" className={join('animate-scale-in relative z-10 w-full overflow-hidden border border-border', maxWidthClass)}>
        <div className="flex items-start justify-between gap-3 border-b border-border px-5 py-4">
          <div className="min-w-0">
            <h2 id={titleId} className="text-base font-semibold text-foreground">{title}</h2>
            {description && <p className="mt-0.5 text-xs text-muted-foreground">{description}</p>}
          </div>
          <button
            type="button"
            onClick={onClose}
            aria-label={closeLabel}
            className="flex h-8 w-8 shrink-0 items-center justify-center rounded-lg text-muted-foreground hover:bg-muted hover:text-foreground"
          >
            <X className="h-4 w-4" />
          </button>
        </div>
        <div className="custom-scrollbar max-h-[72vh] overflow-y-auto p-5">{children}</div>
        {footer && <div className="flex items-center justify-end gap-2 border-t border-border bg-muted/40 px-5 py-3.5">{footer}</div>}
      </GlassSurface>
    </div>
  );
}
