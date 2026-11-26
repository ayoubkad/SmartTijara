'use client';

import { useEffect, useState } from 'react';
import { AUTH_SESSION_CHANGE_EVENT, authStorage } from '@/lib/api';

/** React consumers follow both local authentication changes and other tabs. */
export function useAuthSession() {
  const [session, setSession] = useState(() => authStorage.getSessionSnapshot());

  useEffect(() => {
    const update = () => {
      const next = authStorage.getSessionSnapshot();
      setSession((current) => current.generation === next.generation ? current : next);
    };
    update();
    window.addEventListener(AUTH_SESSION_CHANGE_EVENT, update);
    window.addEventListener('storage', update);
    return () => {
      window.removeEventListener(AUTH_SESSION_CHANGE_EVENT, update);
      window.removeEventListener('storage', update);
    };
  }, []);

  return session;
}
