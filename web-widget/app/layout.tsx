import { Inter } from 'next/font/google';
import '@/app/globals.css';
import type { Metadata, Viewport } from 'next';
import type { ReactNode } from 'react';

const inter = Inter({ subsets: ['latin'], variable: '--font-inter' });

export const viewport: Viewport = {
  width: 'device-width',
  initialScale: 1,
  maximumScale: 1,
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
    <html lang="en" className={`${inter.variable} font-sans`} data-scroll-behavior="smooth">
      <body className="antialiased min-h-screen">
        {children}
      </body>
    </html>
  );
}
