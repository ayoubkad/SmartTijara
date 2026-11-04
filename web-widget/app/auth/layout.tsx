import React from 'react';
import './auth.css';
import type { Metadata } from 'next';
import { cookies } from 'next/headers';
import { translateForLocale } from '@/lib/i18n/core';
import { LOCALE_KEY, isLocale } from '@/lib/i18n/preferences';

export async function generateMetadata(): Promise<Metadata> {
  const localeCookie = (await cookies()).get(LOCALE_KEY)?.value;
  const locale = isLocale(localeCookie) ? localeCookie : 'ar';
  return {
    title: translateForLocale(locale, 'auth.metadataTitle'),
    description: translateForLocale(locale, 'auth.metadataDescription'),
  };
}

export default function AuthLayout({ children }: { children: React.ReactNode }) {
  return <div>{children}</div>;
}
