'use client';

import { useEffect, useState, useSyncExternalStore } from 'react';
import { getWhatsAppRetryUntil, subscribeWhatsAppCooldown } from '@/lib/whatsappActionCooldown';

export function useWhatsAppActionCooldown(): number {
  const until = useSyncExternalStore(subscribeWhatsAppCooldown, getWhatsAppRetryUntil, () => 0);
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    setNow(Date.now());
    if (until <= Date.now()) return;
    const timer = setInterval(() => {
      const current = Date.now();
      setNow(current);
      if (current >= until) clearInterval(timer);
    }, 250);
    return () => clearInterval(timer);
  }, [until]);
  return Math.max(0, Math.ceil((until - Math.max(now, Date.now())) / 1_000));
}
