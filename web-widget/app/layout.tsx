import '@/app/fonts.css';
import '@/app/globals.css';
import '@/app/commerce.css';
import type { Metadata, Viewport } from 'next';
import type { ReactNode } from 'react';
import { Providers } from './providers';
import { cookies } from 'next/headers';
import { isLocale, LOCALE_KEY } from '@/lib/i18n/preferences';
import { translateForLocale } from '@/lib/i18n/core';
import { localeBootstrap } from '@/lib/i18n/bootstrap';
import { themeBootstrap } from '@/lib/theme';


export const viewport: Viewport = {
  width: 'device-width',
  initialScale: 1,
  colorScheme: 'light dark',
  themeColor: '#0B1110',
};

export async function generateMetadata(): Promise<Metadata> {
  const saved = (await cookies()).get(LOCALE_KEY)?.value;
  const locale = isLocale(saved) ? saved : 'ar';
  const title = translateForLocale(locale, 'common.documentTitle');
  const description = translateForLocale(locale, 'common.documentDescription');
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
      description,
      type: 'website',
      locale: locale === 'ar' ? 'ar_MA' : 'fr_MA',
      siteName: 'SmartTijara',
      images: [{ url: ogImage, width: 1200, height: 630, alt: title }],
    },
    twitter: {
      card: 'summary_large_image',
      title,
      description,
      images: [ogImage],
    },
  };
}

export default async function RootLayout({
  children,
}: {
  children: ReactNode;
}) {
  const savedLocale = (await cookies()).get(LOCALE_KEY)?.value;
  const locale = isLocale(savedLocale) ? savedLocale : 'ar';
  return (
    <html lang={locale} dir={locale === 'ar' ? 'rtl' : 'ltr'} className="font-sans" data-scroll-behavior="smooth" suppressHydrationWarning>
      <head>
        <script dangerouslySetInnerHTML={{ __html: localeBootstrap }} />
        <script dangerouslySetInnerHTML={{ __html: themeBootstrap }} />
        <link rel="preload" href="/fonts/e4af272ccee01ff0-s.p.woff2" as="font" type="font/woff2" crossOrigin="anonymous" />
        <link rel="preload" href="/fonts/b261c59b2d76913d-s.p.woff2" as="font" type="font/woff2" crossOrigin="anonymous" />
      </head>
      <body className="antialiased min-h-screen" suppressHydrationWarning>
        <Providers initialLocale={locale}>{children}</Providers>
      </body>
    </html>
  );
}
