import '@/app/fonts.css';
import '@/app/globals.css';
import '@/app/commerce.css';
import type { Metadata, Viewport } from 'next';
import type { ReactNode } from 'react';
import { Providers } from './providers';


export const viewport: Viewport = {
  width: 'device-width',
  initialScale: 1,
  themeColor: '#F8FAFC',
};

export const metadata: Metadata = {
  title: 'SmartTijara — حوّل محادثاتك لمبيعات',
  description: 'SmartTijara كتعاون التجار ينظمو المحادثات والطلبات ويتابعو البيع بوضوح.',
};

export default function RootLayout({
  children,
}: {
  children: ReactNode;
}) {
  return (
    <html lang="ar" dir="rtl" className="font-sans" data-scroll-behavior="smooth">
      <head>
        <link rel="preload" href="/fonts/e4af272ccee01ff0-s.p.woff2" as="font" type="font/woff2" crossOrigin="anonymous" />
        <link rel="preload" href="/fonts/b261c59b2d76913d-s.p.woff2" as="font" type="font/woff2" crossOrigin="anonymous" />
      </head>
      <body className="antialiased min-h-screen">
        <Providers>{children}</Providers>
      </body>
    </html>
  );
}
