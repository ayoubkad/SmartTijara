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


export const viewport: Viewport = {
  width: 'device-width',
  initialScale: 1,
  themeColor: '#F8FAFC',
};

export async function generateMetadata(): Promise<Metadata> {
  const saved = (await cookies()).get(LOCALE_KEY)?.value;
  const locale = isLocale(saved) ? saved : 'ar';
  return { title: translateForLocale(locale, 'common.documentTitle'), description: translateForLocale(locale, 'common.documentDescription') };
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
        <link rel="preload" href="/fonts/e4af272ccee01ff0-s.p.woff2" as="font" type="font/woff2" crossOrigin="anonymous" />
        <link rel="preload" href="/fonts/b261c59b2d76913d-s.p.woff2" as="font" type="font/woff2" crossOrigin="anonymous" />
      </head>
      <body className="antialiased min-h-screen">
        <Providers initialLocale={locale}>{children}</Providers>
      </body>
    </html>
  );
}
