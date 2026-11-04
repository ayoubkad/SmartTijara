import type { SVGProps } from 'react';
import { Package, PackageCheck, CircleCheck, TriangleAlert, Banknote, Wallet, MessageSquare, ShoppingBag, Flame, TrendingUp, TrendingDown } from 'lucide-react';

export type DashboardGlyphName =
  | 'catalog' | 'stock' | 'stock-status' | 'alert' | 'revenue'
  | 'basket' | 'conversation' | 'orders' | 'lead' | 'trend-up' | 'trend-down';

const icons = {
  catalog: Package,
  stock: PackageCheck,
  'stock-status': CircleCheck,
  alert: TriangleAlert,
  revenue: Banknote,
  basket: Wallet,
  conversation: MessageSquare,
  orders: ShoppingBag,
  lead: Flame,
  'trend-up': TrendingUp,
  'trend-down': TrendingDown,
};

/** Keep commerce indicators in the same icon family as navigation and actions. */
export function DashboardGlyph({ name, ...props }: SVGProps<SVGSVGElement> & { name: DashboardGlyphName }) {
  const Icon = icons[name];
  return <Icon width={24} height={24} strokeWidth={1.75} aria-hidden="true" focusable="false" data-dashboard-glyph={name} {...props} />;
}
