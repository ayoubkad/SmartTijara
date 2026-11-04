import type { Metadata, Viewport } from 'next';
import { cookies } from 'next/headers';
import { translateForLocale } from '@/lib/i18n/core';
import { isLocale, LOCALE_KEY } from '@/lib/i18n/preferences';
import HomeContent from '@/components/landing/HomeContent';
import './landing.css';

export async function generateMetadata(): Promise<Metadata> {
  const stored = (await cookies()).get(LOCALE_KEY)?.value;
  const locale = isLocale(stored) ? stored : 'ar';
  const title = translateForLocale(locale, 'landing.metadata.title');
  return {
    title,
    description: translateForLocale(locale, 'landing.metadata.description'),
    openGraph: { title, description: translateForLocale(locale, 'landing.metadata.social'), type: 'website', locale: locale === 'ar' ? 'ar_MA' : 'fr_MA', siteName: 'SmartTijara' },
    twitter: { card: 'summary' },
  };
}
export const viewport: Viewport = { width: 'device-width', initialScale: 1, themeColor: '#030906' };

export default function Home() { return <HomeContent />; }
