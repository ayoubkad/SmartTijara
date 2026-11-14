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
  const description = translateForLocale(locale, 'landing.metadata.description');
  const socialDesc = translateForLocale(locale, 'landing.metadata.social');
  const ogImage = locale === 'ar' ? '/og-ar.png' : '/og-fr.png';
  return {
    title,
    description,
    manifest: '/manifest.webmanifest',
    icons: {
      icon: [
        { url: '/favicon.ico', sizes: '32x32' },
        { url: '/icon.svg', type: 'image/svg+xml' },
        { url: '/icon-192.png', sizes: '192x192', type: 'image/png' },
        { url: '/icon-512.png', sizes: '512x512', type: 'image/png' },
      ],
      apple: [{ url: '/apple-touch-icon.png', sizes: '180x180', type: 'image/png' }],
    },
    openGraph: {
      title,
      description: socialDesc,
      type: 'website',
      locale: locale === 'ar' ? 'ar_MA' : 'fr_MA',
      siteName: 'SmartTijara',
      images: [{ url: ogImage, width: 1200, height: 630, alt: title }],
    },
    twitter: {
      card: 'summary_large_image',
      title,
      description: socialDesc,
      images: [ogImage],
    },
  };
}
export const viewport: Viewport = { width: 'device-width', initialScale: 1, themeColor: '#0B1110' };

export default function Home() { return <HomeContent />; }
