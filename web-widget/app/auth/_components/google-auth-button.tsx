'use client';

import { useI18n } from '@/lib/i18n';

import { useState } from 'react';
import { Loader2 } from 'lucide-react';
import { startGoogleAuthentication } from '@/lib/api';

export default function GoogleAuthButton({ disabled = false }: { disabled?: boolean }) {
  const { t: translate } = useI18n();
  const [isNavigating, setIsNavigating] = useState(false);

  return (
    <div className="auth-google-option">
      <div className="auth-divider"><span>{translate('auth.or')}</span></div>
      <button
        className="auth-google-button"
        type="button"
        disabled={disabled || isNavigating}
        aria-busy={isNavigating}
        onClick={() => {
          setIsNavigating(true);
          startGoogleAuthentication();
        }}
      >
        {isNavigating ? <Loader2 className="animate-spin" aria-hidden="true" /> : (
          <svg viewBox="0 0 48 48" aria-hidden="true" focusable="false">
            <path fill="#4285F4" d="M43.6 20.5H24v8.1h11.2c-.5 2.6-1.9 4.8-4.1 6.3v5.2h6.7c3.9-3.6 6.1-8.9 6.1-15.2 0-1.5-.1-3-.3-4.4Z" />
            <path fill="#34A853" d="M24 44c5.6 0 10.3-1.8 13.8-5l-6.7-5.2c-1.8 1.2-4.1 2-7.1 2-5.4 0-10-3.7-11.6-8.7H5.5v5.4C9 39.3 16 44 24 44Z" />
            <path fill="#FBBC05" d="M12.4 27.1a12 12 0 0 1 0-6.2v-5.4H5.5a20 20 0 0 0 0 17l6.9-5.4Z" />
            <path fill="#EA4335" d="M24 12.2c3.1 0 5.9 1.1 8.1 3.2l6-6C34.3 5.9 29.6 4 24 4 16 4 9 8.7 5.5 15.5l6.9 5.4c1.6-5 6.2-8.7 11.6-8.7Z" />
          </svg>
        )}
        {translate('auth.google')}</button>
    </div>
  );
}
