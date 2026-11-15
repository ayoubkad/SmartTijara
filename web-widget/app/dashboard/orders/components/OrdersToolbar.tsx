'use client';

import React from 'react';
import { ArrowUpDown, MapPin, Phone, RotateCcw, Search, X } from 'lucide-react';
import { useI18n } from '@/lib/i18n';
import { Select } from '@/components/ui/commerce';
import {
  ORDER_STATUSES,
  type OrderSortOption,
  type OrderStatusFilter,
  type OrderViewMode,
  type PhoneCustomerGroup,
  type PhoneDirectoryChip,
} from '../orderUtils';
import { StripeCurrencyAmount } from '../OrderDetailDrawer';

interface OrdersToolbarProps {
  viewMode: OrderViewMode;
  searchQuery: string;
  statusFilter: OrderStatusFilter;
  cityFilter: string;
  sortOption: OrderSortOption;
  statusCounts: Record<OrderStatusFilter, number>;
  cityFacets: Array<{ key: string; label: string; count: number }>;
  hasActiveFilters: boolean;
  filteredCount: number;
  totalCount: number;
  phoneChip: PhoneDirectoryChip;
  activePhoneFilter: string | null;
  activePhoneGroup: PhoneCustomerGroup | null;
  onSearchChange: (q: string) => void;
  onStatusChange: (status: OrderStatusFilter) => void;
  onCityChange: (city: string) => void;
  onSortChange: (sort: OrderSortOption) => void;
  onResetFilters: () => void;
  onPhoneChipChange: (chip: PhoneDirectoryChip) => void;
  onClearPhoneFilter: () => void;
}

const PHONE_CHIPS: ReadonlyArray<readonly [PhoneDirectoryChip, string]> = [
  ['all', 'orders.phone.chip.all'],
  ['repeat', 'orders.phone.chip.repeat'],
  ['cancelled', 'orders.phone.chip.cancelled'],
  ['merge', 'orders.phone.chip.merge'],
];

function ActivePhoneFilterBanner(props: {
  activePhoneFilter: string;
  activePhoneGroup: PhoneCustomerGroup | null;
  onClear: () => void;
}) {
  const { t, locale, formatNumber, formatCurrency } = useI18n();
  const group = props.activePhoneGroup;
  const plural = (family: 'orderCount' | 'deliveredCount' | 'cancelledCount', count: number) =>
    t(`orders.phone.${family}.${new Intl.PluralRules(locale).select(count)}`, { count: formatNumber(count) });

  return (
    <div
      role="status"
      className="flex flex-wrap items-center justify-between gap-3 border-b border-amber-500/30 bg-amber-500/[0.08] px-4 py-2.5"
    >
      <div className="min-w-0 flex-1 space-y-0.5">
        <div className="flex flex-wrap items-center gap-x-2 gap-y-1 text-sm">
          <Phone className="h-4 w-4 shrink-0 text-amber-700 dark:text-amber-300" aria-hidden="true" />
          <bdi dir="ltr" className="font-mono text-sm font-semibold tabular-nums text-foreground [unicode-bidi:isolate]">
            {group?.displayPhone || props.activePhoneFilter}
          </bdi>
          {group && (
            <>
              <span aria-hidden="true" className="text-muted-foreground">·</span>
              <bdi className="font-semibold text-foreground">{group.primaryName || t('overview.customer')}</bdi>
            </>
          )}
        </div>
        {group && (
          <div className="flex flex-wrap items-center gap-x-2 gap-y-1 text-xs text-[var(--text-secondary)]">
            <span className="font-medium text-foreground">{plural('orderCount', group.totalOrders)}</span>
            <span aria-hidden="true" className="text-muted-foreground">·</span>
            <span className="font-medium text-emerald-700 dark:text-emerald-400">{plural('deliveredCount', group.deliveredCount)}</span>
            <span aria-hidden="true" className="text-muted-foreground">·</span>
            <span className={group.cancelledCount > 0 ? 'font-semibold text-rose-600 dark:text-rose-400' : 'text-muted-foreground'}>
              {plural('cancelledCount', group.cancelledCount)}
            </span>
            <span aria-hidden="true" className="text-muted-foreground">·</span>
            <span className="inline-flex items-center gap-1">
              <span>{t('orders.phone.spent')}</span>
              <StripeCurrencyAmount amount={group.totalSpent} formatCurrency={formatCurrency} size="sm" />
            </span>
          </div>
        )}
      </div>
      <button
        type="button"
        onClick={props.onClear}
        className="inline-flex min-h-9 shrink-0 items-center gap-1.5 rounded-lg border border-border bg-card px-3 py-1.5 text-xs font-semibold text-foreground hover:bg-muted transition-colors"
      >
        <X className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
        <span>{t('orders.phone.clearFilter')}</span>
      </button>
    </div>
  );
}

function PhoneDirectoryChipsBar(props: {
  phoneChip: PhoneDirectoryChip;
  onPhoneChipChange: (chip: PhoneDirectoryChip) => void;
}) {
  const { t } = useI18n();
  return (
    <div className="flex flex-wrap items-center gap-1.5 border-b border-border px-4 py-3" role="toolbar" aria-label={t('orders.phone.chipLabel')}>
      {PHONE_CHIPS.map(([value, labelKey]) => {
        const active = props.phoneChip === value;
        const chipClass = active
          ? 'border-primary/30 bg-accent text-accent-foreground font-semibold'
          : 'border-border bg-card text-muted-foreground hover:bg-muted hover:text-foreground';
        return (
          <button
            key={value}
            type="button"
            aria-pressed={active}
            onClick={() => props.onPhoneChipChange(value)}
            className={`inline-flex items-center rounded-full border px-3 py-1 text-xs font-medium transition-colors ${chipClass}`}
          >
            {t(labelKey)}
          </button>
        );
      })}
    </div>
  );
}

export function OrdersToolbar(props: OrdersToolbarProps) {
  const { t, formatNumber } = useI18n();
  const citySelectOptions = [
    { value: 'ALL', label: t('orders.filter.allCities') },
    ...props.cityFacets.map((f) => ({ value: f.key, label: `${f.label} (${formatNumber(f.count)})` })),
  ];
  const sortSelectOptions: { value: OrderSortOption; label: string }[] = [
    { value: 'newest', label: t('orders.sort.newest') },
    { value: 'oldest', label: t('orders.sort.oldest') },
    { value: 'amountDesc', label: t('orders.sort.amountDesc') },
    { value: 'amountAsc', label: t('orders.sort.amountAsc') },
  ];

  return (
    <>
      <div className="border-b border-border p-4 space-y-3">
        <div className="flex flex-col gap-3 lg:flex-row lg:items-center lg:justify-between">
          <div className="relative w-full sm:w-80 sm:max-w-sm">
            <Search aria-hidden="true" className="pointer-events-none absolute top-1/2 h-4 w-4 -translate-y-1/2 text-muted-foreground" style={{ insetInlineStart: '0.875rem' }} />
            <input
              type="text"
              dir="auto"
              value={props.searchQuery}
              onChange={(e) => props.onSearchChange(e.target.value)}
              placeholder={t('orders.search.placeholder')}
              aria-label={t('orders.search.placeholder')}
              className="ui-input ps-10 pe-10 h-9 text-xs text-ellipsis"
              style={{ paddingInlineStart: '2.5rem' }}
            />
            {props.searchQuery && (
              <button
                type="button"
                onClick={() => props.onSearchChange('')}
                aria-label={t('common.close')}
                className="absolute end-2 top-1/2 -translate-y-1/2 rounded p-1 text-muted-foreground hover:text-foreground"
              >
                <X className="h-3.5 w-3.5" />
              </button>
            )}
          </div>

          <div className="flex flex-wrap items-center gap-1.5">
            {(['ALL', ...ORDER_STATUSES] as const).map((st) => {
              const active = props.statusFilter === st;
              const label = st === 'ALL' ? t('orders.filter.all') : t(`orders.status.${st}`);
              const cls = active
                ? 'border-primary/30 bg-accent text-accent-foreground font-semibold'
                : 'border-border bg-card text-muted-foreground hover:bg-muted hover:text-foreground';
              return (
                <button key={st} type="button" aria-pressed={active} onClick={() => props.onStatusChange(st)} className={`inline-flex items-center gap-1.5 rounded-full border px-3 py-1 text-xs font-medium transition-colors ${cls}`}>
                  <span>{label}</span>
                  <span className="tabular-nums opacity-75">{formatNumber(props.statusCounts[st])}</span>
                </button>
              );
            })}
          </div>
        </div>

        <div className="flex flex-wrap items-center justify-between gap-2.5 pt-2 border-t border-border/60">
          <div className="flex flex-wrap items-center gap-2">
            <div className="flex items-center gap-1.5">
              <MapPin className="h-3.5 w-3.5 text-muted-foreground shrink-0" aria-hidden="true" />
              <Select<string> value={props.cityFilter} options={citySelectOptions} onValueChange={props.onCityChange} ariaLabel={t('orders.filter.cityLabel')} className="min-w-[170px] !text-xs" />
            </div>
            <div className="flex items-center gap-1.5">
              <ArrowUpDown className="h-3.5 w-3.5 text-muted-foreground shrink-0" aria-hidden="true" />
              <Select<OrderSortOption> value={props.sortOption} options={sortSelectOptions} onValueChange={props.onSortChange} ariaLabel={t('orders.sort.label')} className="min-w-[195px] !text-xs" />
            </div>
          </div>

          {props.hasActiveFilters && (
            <div className="flex flex-wrap items-center gap-2.5 text-xs text-[var(--text-secondary)]">
              <span className="tabular-nums font-medium">
                {t('orders.filter.activeSummary', { shown: formatNumber(props.filteredCount), total: formatNumber(props.totalCount) })}
              </span>
              <button type="button" onClick={props.onResetFilters} className="inline-flex items-center gap-1 rounded-lg border border-border bg-card px-2.5 py-1 text-xs font-semibold text-foreground hover:bg-muted transition-colors">
                <RotateCcw className="h-3 w-3 shrink-0" aria-hidden="true" />
                <span>{t('orders.filter.reset')}</span>
              </button>
            </div>
          )}
        </div>
      </div>

      {props.viewMode === 'phone' && (
        <PhoneDirectoryChipsBar phoneChip={props.phoneChip} onPhoneChipChange={props.onPhoneChipChange} />
      )}

      {props.activePhoneFilter && (
        <ActivePhoneFilterBanner
          activePhoneFilter={props.activePhoneFilter}
          activePhoneGroup={props.activePhoneGroup}
          onClear={props.onClearPhoneFilter}
        />
      )}
    </>
  );
}
