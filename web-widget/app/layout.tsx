import { Inter } from 'next/font/google';
import '@/app/globals.css';

const inter = Inter({ subsets: ['latin'] });

export const metadata = {
  title: 'SmartTijara Seller Dashboard',
  description: 'Manage your SmartTijara store',
};

export default function RootLayout({
  children,
}: {
  children: React.ReactNode;
}) {
  return (
    <html lang="en" className={inter.className}>
      <body className="antialiased min-h-screen bg-slate-50">{children}</body>
    </html>
  );
}

