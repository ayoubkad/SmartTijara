import type { ReactNode, SVGProps } from 'react';

export type DashboardGlyphName =
  | 'catalog' | 'stock' | 'stock-status' | 'alert' | 'revenue'
  | 'basket' | 'conversation' | 'orders' | 'lead' | 'trend-up' | 'trend-down';

const artwork: Record<DashboardGlyphName, ReactNode> = {
    catalog: <>
      <path d="m12 3 9 4.5-9 4.5-9-4.5Z" fill="currentColor" fillOpacity=".18" />
      <path d="m3 7.5 9 4.5v9l-9-4.5Z" fill="currentColor" fillOpacity=".09" />
      <path d="m12 3 9 4.5v9L12 21l-9-4.5v-9Z" />
      <path d="m3 7.5 9 4.5 9-4.5M12 12v9m-4.5-15.75 9 4.5" />
    </>,
    stock: <>
      <path d="M4 8.5h16V19a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2Z" fill="currentColor" fillOpacity=".13" />
      <path d="M4 8.5h16l-2-5H6ZM4 8.5V19a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8.5M12 3.5v5" />
      <path d="m8.5 14.5 2.3 2.3 4.7-4.7" strokeWidth="2.2" />
    </>,
    'stock-status': <>
      <circle cx="12" cy="12" r="9" fill="currentColor" fillOpacity=".13" />
      <path d="m8 12 2.6 2.6L16 9.2" strokeWidth="2.2" />
    </>,
    alert: <>
      <path d="M10.3 4.2a2 2 0 0 1 3.4 0l7.5 13A2 2 0 0 1 19.5 20h-15a2 2 0 0 1-1.7-2.8Z" fill="currentColor" fillOpacity=".13" />
      <path d="M12 8.5v5" strokeWidth="2.2" />
      <circle cx="12" cy="16.5" r="1" fill="currentColor" stroke="none" />
    </>,
    revenue: <>
      <rect x="2.5" y="5" width="19" height="14" rx="3" fill="currentColor" fillOpacity=".13" />
      <circle cx="12" cy="12" r="3" fill="currentColor" fillOpacity=".18" />
      <path d="M6 11.5v1M18 11.5v1" strokeWidth="2.4" />
    </>,
    basket: <>
      <path d="M4 6h14a2 2 0 0 1 2 2v11a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2Z" fill="currentColor" fillOpacity=".13" />
      <path d="M4 8V5a2 2 0 0 1 2-2h11v3M4 9h16" />
      <path d="M16 12h5v5h-5a2.5 2.5 0 0 1 0-5Z" fill="currentColor" fillOpacity=".18" />
      <circle cx="16.5" cy="14.5" r=".7" fill="currentColor" stroke="none" />
    </>,
    conversation: <>
      <path d="M5 3.5h14a2 2 0 0 1 2 2v11a2 2 0 0 1-2 2H9l-6 3v-16a2 2 0 0 1 2-2Z" fill="currentColor" fillOpacity=".13" />
      <path d="M7.5 9h9M7.5 13h6" />
    </>,
    orders: <>
      <path d="M5 7h14l1 12a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2Z" fill="currentColor" fillOpacity=".13" />
      <path d="M8 7V5a4 4 0 0 1 8 0v2M9 13l2 2 4-4" />
    </>,
    lead: <>
      <path d="M13 2c1 4-2 5-2 8-1-1-2-2-2-4-3 3-5 6-5 9a8 8 0 0 0 16 0c0-5-4-9-7-13Z" fill="currentColor" fillOpacity=".16" />
      <path d="M12 13c-1.8 1.5-3 2.6-3 4a3 3 0 0 0 6 0c0-1.4-1.2-2.5-3-4Z" fill="currentColor" fillOpacity=".28" />
    </>,
    'trend-up': <>
      <path d="M3 18 9 12l4 4 8-10v14H3Z" fill="currentColor" fillOpacity=".13" stroke="none" />
      <path d="m3 18 6-6 4 4 8-10M15 6h6v6" />
    </>,
    'trend-down': <>
      <path d="M4 6c4 0 4.5 5 8 5 3 0 5 3 8 6" />
      <path d="M14.5 17H20v-5.5" />
    </>,
};

/** Compact, two-tone SVGs for commerce indicators. Color comes from the semantic tone. */
export function DashboardGlyph({ name, ...props }: SVGProps<SVGSVGElement> & { name: DashboardGlyphName }) {
  return (
    <svg viewBox="0 0 24 24" width="24" height="24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true" focusable="false" data-dashboard-glyph={name} {...props}>
      {artwork[name]}
    </svg>
  );
}
