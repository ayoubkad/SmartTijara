'use client';

import { useEffect, useState } from 'react';
import { formatRelativeTime } from '../utils/formatRelativeTime';
import { formatTime } from '../utils/formatTime';

export function RelativeTime({
  value,
  absolute,
}: {
  value: string;
  absolute?: boolean;
}) {
  const [mounted, setMounted] = useState(false);
  const [relative, setRelative] = useState('');

  useEffect(() => {
    setMounted(true);
    setRelative(formatRelativeTime(value));

    if (absolute) return;

    const timer = setInterval(() => {
      setRelative(formatRelativeTime(value));
    }, 30_000);

    return () => clearInterval(timer);
  }, [value, absolute]);

  if (!mounted) {
    return <time dateTime={value} suppressHydrationWarning />;
  }

  return (
    <time dateTime={value} title={value}>
      {absolute ? formatTime(value) : relative}
    </time>
  );
}