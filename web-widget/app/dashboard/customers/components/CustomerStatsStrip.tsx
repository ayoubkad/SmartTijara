import React from 'react';
import { CalendarDays, ShoppingBag, Wallet } from 'lucide-react';

export function CustomerStatsStrip() {
  const stats = [
    { icon: ShoppingBag, label: 'Total orders', value: '—', hint: 'coming soon' },
    { icon: Wallet, label: 'Total spent', value: '— MAD', hint: 'coming soon' },
    { icon: CalendarDays, label: 'Last order', value: '—', hint: 'coming soon' },
  ];
  return (
    <div className="grid grid-cols-1 gap-3 border-b border-slate-200 bg-white px-4 py-3 sm:grid-cols-3 sm:px-6">
      {stats.map((stat) => (
        <div key={stat.label} className="flex items-center gap-3 rounded-lg border border-slate-200 bg-slate-50/60 px-3 py-2">
          <div className="flex h-9 w-9 shrink-0 items-center justify-center rounded-md bg-white text-slate-600 shadow-sm">
            <stat.icon className="h-4 w-4" />
          </div>
          <div className="min-w-0">
            <div className="text-[11px] font-bold uppercase tracking-wide text-slate-500">{stat.label}</div>
            <div className="truncate text-sm font-bold text-slate-950">{stat.value}</div>
            <div className="text-[10px] font-semibold uppercase tracking-wide text-slate-400">{stat.hint}</div>
          </div>
        </div>
      ))}
    </div>
  );
}
