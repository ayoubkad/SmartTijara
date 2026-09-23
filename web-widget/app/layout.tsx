import { Inter, Noto_Sans_Arabic } from 'next/font/google';
import '@/app/globals.css';
import '@/app/commerce.css';
import type { Metadata, Viewport } from 'next';
import type { ReactNode } from 'react';
import { Providers } from './providers';

const inter = Inter({ subsets: ['latin'], variable: '--font-inter' });
const arabic = Noto_Sans_Arabic({ subsets: ['arabic'], variable: '--font-arabic', display: 'swap' });

export const viewport: Viewport = {
  width: 'device-width',
  initialScale: 1,
  themeColor: '#F8FAFC',
};

export const metadata: Metadata = {
  title: 'SmartTijara | AI-Powered Commerce Operations',
  description: 'Transform your WhatsApp into a powerful sales engine with SmartTijara\'s AI-driven inventory and customer management.',
};

export default function RootLayout({
  children,
}: {
  children: ReactNode;
}) {
  return (
    <html lang="fr" className={`${inter.variable} ${arabic.variable} font-sans`} data-scroll-behavior="smooth">
      <body className="antialiased min-h-screen">
        <Providers>{children}</Providers>
      </body>
    </html>
  );
}
