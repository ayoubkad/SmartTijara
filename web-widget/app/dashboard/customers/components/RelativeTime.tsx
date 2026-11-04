'use client';

import { useI18n } from '@/lib/i18n';
import { useEffect, useState } from 'react';
import { formatRelativeTime } from '../utils/formatRelativeTime';

export function RelativeTime({
  value,
  absolute,
}: {
  value: string;
  absolute?: boolean;
}) {
  const { locale, formatDate } = useI18n();
  const [mounted, setMounted] = useState(false);
  const [relative, setRelative] = useState('');

  useEffect(() => {
    setMounted(true);
    setRelative(formatRelativeTime(value, { locale }));

    if (absolute) return;

    const timer = setInterval(() => {
      setRelative(formatRelativeTime(value, { locale }));
    }, 30_000);

    return () => clearInterval(timer);
  }, [value, absolute, locale]);

  if (!mounted) {
    return <time dateTime={value} suppressHydrationWarning />;
  }

  return (
    <time dateTime={value} title={value}>
      {absolute ? formatDate(value, { hour: '2-digit', minute: '2-digit' }) : relative}
    </time>
  );
}