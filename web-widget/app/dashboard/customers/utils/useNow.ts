'use client';

import { useEffect, useState } from 'react';

let listeners = new Set<() => void>();
let now = Date.now();

if (typeof window !== 'undefined') {
  setInterval(() => {
    now = Date.now();
    listeners.forEach((fn) => fn());
  }, 30_000);
}

export function useNow() {
  const [, force] = useState(0);
  useEffect(() => {
    const fn = () => force((x) => x + 1);
    listeners.add(fn);
    return () => {
      listeners.delete(fn);
    };
  }, []);
  return now;
}
