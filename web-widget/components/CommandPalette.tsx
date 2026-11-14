'use client';

import React, { useEffect, useMemo, useRef, useState } from 'react';
import { useRouter } from 'next/navigation';
import { useQuery } from '@tanstack/react-query';
import {
  Bot,
  CornerDownLeft,
  Languages,
  LayoutDashboard,
  MessageSquare,
  Moon,
  Package,
  Plus,
  Search,
  Settings,
  ShoppingBag,
  Sun,
  User,
  X,
} from 'lucide-react';
import api, { listConversations, type ConversationSummary, type PageResponse } from '@/lib/api';
import { useAuthSession } from '@/hooks/useAuthSession';
import { useI18n } from '@/lib/i18n';
import { useTheme } from '@/lib/theme';
import { GlassSurface } from '@/components/ui/commerce';

interface PaletteProduct {
  id: string;
  name: string;
  price: number;
  category?: string;
}

interface CommandItem {
  id: string;
  group: string;
  label: string;
  subLabel?: string;
  icon: React.ElementType;
  onSelect: () => void;
}

export function CommandPalette({
  open,
  onClose,
}: {
  open: boolean;
  onClose: () => void;
}) {
  const { t, locale, setLocale, formatCurrency } = useI18n();
  const { resolvedTheme, toggleTheme } = useTheme();
  const router = useRouter();
  const { sellerId, generation } = useAuthSession();
  const [query, setQuery] = useState('');
  const [activeIndex, setActiveIndex] = useState(0);
  const inputRef = useRef<HTMLInputElement | null>(null);

  const { data: recentConvs } = useQuery<PageResponse<ConversationSummary>>({
    queryKey: ['conversations', 'command-palette', sellerId, generation],
    queryFn: () => listConversations('ALL', 0, 8),
    enabled: open && Boolean(sellerId),
    staleTime: 30_000,
  });

  const { data: recentProducts } = useQuery<PageResponse<PaletteProduct>>({
    queryKey: ['products', 'command-palette', sellerId, generation],
    queryFn: async ({ signal }) => {
      const res = await api.get<PageResponse<PaletteProduct>>('/api/products', {
        params: { page: 0, size: 8 },
        signal,
      });
      return res.data;
    },
    enabled: open && Boolean(sellerId),
    staleTime: 60_000,
  });

  useEffect(() => {
    if (!open) {
      setQuery('');
      setActiveIndex(0);
      return;
    }
    const raf = window.requestAnimationFrame(() => inputRef.current?.focus());
    return () => window.cancelAnimationFrame(raf);
  }, [open]);

  const navigate = (href: string) => {
    onClose();
    router.push(href);
  };

  const allItems = useMemo<CommandItem[]>(() => {
    const pages: CommandItem[] = [
      { id: 'nav-overview', group: t('command.groupPages'), label: t('navigation.dashboard'), icon: LayoutDashboard, onSelect: () => navigate('/dashboard') },
      { id: 'nav-inbox', group: t('command.groupPages'), label: t('navigation.inbox'), icon: MessageSquare, onSelect: () => navigate('/dashboard/customers') },
      { id: 'nav-orders', group: t('command.groupPages'), label: t('navigation.orders'), icon: ShoppingBag, onSelect: () => navigate('/dashboard/orders') },
      { id: 'nav-products', group: t('command.groupPages'), label: t('navigation.products'), icon: Package, onSelect: () => navigate('/dashboard/products') },
      { id: 'nav-agent', group: t('command.groupPages'), label: t('navigation.agent'), icon: Bot, onSelect: () => navigate('/dashboard/personalization') },
      { id: 'nav-settings', group: t('command.groupPages'), label: t('navigation.settings'), icon: Settings, onSelect: () => navigate('/dashboard/settings') },
    ];

    const actions: CommandItem[] = [
      {
        id: 'act-new-product',
        group: t('command.groupActions'),
        label: t('command.actionNewProduct'),
        icon: Plus,
        onSelect: () => navigate('/dashboard/products?action=new'),
      },
      {
        id: 'act-test-agent',
        group: t('command.groupActions'),
        label: t('command.actionTestAgent'),
        icon: Bot,
        onSelect: () => navigate('/dashboard/personalization'),
      },
      {
        id: 'act-theme',
        group: t('command.groupActions'),
        label: t('command.actionToggleTheme'),
        subLabel: resolvedTheme === 'dark' ? t('navigation.themeLight') : t('navigation.themeDark'),
        icon: resolvedTheme === 'dark' ? Sun : Moon,
        onSelect: () => {
          toggleTheme();
          onClose();
        },
      },
      {
        id: 'act-locale',
        group: t('command.groupActions'),
        label: t('command.actionSwitchLocale'),
        subLabel: locale === 'ar' ? 'Français' : 'العربية',
        icon: Languages,
        onSelect: () => {
          setLocale(locale === 'ar' ? 'fr' : 'ar');
          onClose();
        },
      },
    ];

    const customers: CommandItem[] = (recentConvs?.content ?? []).map((conv) => ({
      id: `conv-${conv.id}`,
      group: t('command.groupCustomers'),
      label: conv.customerName?.trim() || (conv.instagramUsername ? `@${conv.instagramUsername}` : conv.customerPhone || t('overview.customer')),
      subLabel: conv.channel === 'INSTAGRAM' ? 'Instagram' : 'WhatsApp',
      icon: User,
      onSelect: () => navigate(`/dashboard/customers?channel=${conv.channel === 'INSTAGRAM' ? 'INSTAGRAM' : 'WHATSAPP'}&selected=${encodeURIComponent(conv.id)}`),
    }));

    const products: CommandItem[] = (recentProducts?.content ?? []).map((prod) => ({
      id: `prod-${prod.id}`,
      group: t('command.groupProducts'),
      label: prod.name,
      subLabel: formatCurrency(prod.price || 0),
      icon: Package,
      onSelect: () => navigate('/dashboard/products'),
    }));

    return [...pages, ...actions, ...customers, ...products];
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [t, resolvedTheme, locale, recentConvs?.content, recentProducts?.content]);

  const filteredItems = useMemo(() => {
    const normalized = query.trim().toLocaleLowerCase();
    if (!normalized) return allItems.slice(0, 14);
    return allItems.filter((item) =>
      `${item.label} ${item.subLabel ?? ''} ${item.group}`.toLocaleLowerCase().includes(normalized),
    );
  }, [allItems, query]);

  useEffect(() => {
    setActiveIndex(0);
  }, [query]);

  if (!open) return null;

  const grouped = filteredItems.reduce<Array<{ group: string; items: Array<{ item: CommandItem; flatIndex: number }> }>>(
    (acc, item, flatIndex) => {
      const existing = acc.find((g) => g.group === item.group);
      if (existing) existing.items.push({ item, flatIndex });
      else acc.push({ group: item.group, items: [{ item, flatIndex }] });
      return acc;
    },
    [],
  );

  return (
    <div
      className="fixed inset-0 z-[120] flex items-start justify-center p-4 pt-[12vh] sm:p-6 sm:pt-[14vh]"
      role="dialog"
      aria-modal="true"
      aria-label={t('command.title')}
      onKeyDown={(event) => {
        if (event.key === 'Escape') {
          event.preventDefault();
          onClose();
        } else if (event.key === 'ArrowDown') {
          event.preventDefault();
          if (filteredItems.length > 0) setActiveIndex((prev) => (prev + 1) % filteredItems.length);
        } else if (event.key === 'ArrowUp') {
          event.preventDefault();
          if (filteredItems.length > 0) setActiveIndex((prev) => (prev - 1 + filteredItems.length) % filteredItems.length);
        } else if (event.key === 'Enter' && filteredItems[activeIndex]) {
          event.preventDefault();
          filteredItems[activeIndex].onSelect();
        }
      }}
    >
      <button
        type="button"
        className="ui-dialog-backdrop absolute inset-0"
        onClick={onClose}
        aria-label={t('command.hintClose')}
      />
      <GlassSurface
        variant="dialog"
        className="animate-scale-in relative z-10 w-full max-w-xl overflow-hidden rounded-2xl border border-border shadow-2xl"
      >
        <div className="flex items-center gap-3 border-b border-border px-4 py-3">
          <Search className="h-4.5 w-4.5 shrink-0 text-muted-foreground" aria-hidden="true" />
          <input
            ref={inputRef}
            type="text"
            dir="auto"
            value={query}
            onChange={(e) => setQuery(e.target.value)}
            placeholder={t('command.placeholder')}
            aria-label={t('command.placeholder')}
            className="min-w-0 flex-1 bg-transparent text-sm text-foreground placeholder:text-muted-foreground focus:outline-none"
          />
          {query && (
            <button
              type="button"
              onClick={() => setQuery('')}
              aria-label={t('common.close')}
              className="flex h-6 w-6 items-center justify-center rounded-md text-muted-foreground hover:bg-muted hover:text-foreground"
            >
              <X className="h-3.5 w-3.5" />
            </button>
          )}
          <kbd className="hidden sm:inline-flex items-center rounded border border-border bg-muted px-1.5 py-0.5 font-mono text-xs text-muted-foreground">
            {t('command.esc')}
          </kbd>
        </div>

        <div className="custom-scrollbar max-h-[360px] overflow-y-auto p-2" role="listbox" aria-label={t('command.title')}>
          {grouped.length === 0 ? (
            <p className="py-10 text-center text-sm text-muted-foreground">{t('command.empty')}</p>
          ) : (
            grouped.map((section) => (
              <div key={section.group} className="mb-2 last:mb-0">
                <p className="px-2.5 py-1.5 text-xs font-semibold uppercase tracking-wider text-muted-foreground">
                  {section.group}
                </p>
                <div className="space-y-0.5">
                  {section.items.map(({ item, flatIndex }) => {
                    const Icon = item.icon;
                    const active = flatIndex === activeIndex;
                    return (
                      <button
                        key={item.id}
                        type="button"
                        role="option"
                        aria-selected={active}
                        onMouseMove={() => setActiveIndex(flatIndex)}
                        onClick={item.onSelect}
                        className={`flex w-full items-center justify-between gap-3 rounded-lg px-3 py-2 text-start text-sm transition-colors ${
                          active
                            ? 'bg-accent text-accent-foreground font-medium'
                            : 'text-foreground hover:bg-muted/70'
                        }`}
                      >
                        <span className="flex min-w-0 items-center gap-2.5">
                          <Icon className="h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
                          <span className="truncate">{item.label}</span>
                        </span>
                        <span className="flex shrink-0 items-center gap-2 text-xs text-muted-foreground">
                          {item.subLabel && <bdi>{item.subLabel}</bdi>}
                          {active && <CornerDownLeft className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />}
                        </span>
                      </button>
                    );
                  })}
                </div>
              </div>
            ))
          )}
        </div>

        <div className="flex items-center justify-between border-t border-border bg-muted/40 px-4 py-2 text-xs text-muted-foreground">
          <span>↑↓ {t('command.hintNavigate')}</span>
          <span>↵ {t('command.hintSelect')}</span>
        </div>
      </GlassSurface>
    </div>
  );
}
