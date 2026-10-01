import React from 'react';
import './auth.css';
import type { Metadata } from 'next';

export const metadata: Metadata = {
  title: 'SmartTijara — Accès au compte',
  description: 'Accédez à votre espace SmartTijara.',
};

export default function AuthLayout({ children }: { children: React.ReactNode }) {
  return <div lang="fr" dir="ltr">{children}</div>;
}
