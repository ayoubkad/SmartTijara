'use client';

import { useI18n } from '@/lib/i18n';
import { useEffect, useRef, useState } from 'react';
import { APP_TOAST_EVENT, type AppToastDetail } from '@/lib/appToast';
import { CheckCircle2, AlertCircle } from 'lucide-react';

export default function ToastHost() {
  const { t } = useI18n();
  const [toast, setToast] = useState<AppToastDetail | null>(null);
  const dismissTimerRef = useRef<number | null>(null);

  useEffect(() => {
    const handler = (event: Event) => {
      const custom = event as CustomEvent<AppToastDetail>;
      if (!custom.detail?.message) return;
      if (dismissTimerRef.current !== null) {
        window.clearTimeout(dismissTimerRef.current);
      }
      setToast(custom.detail);
      dismissTimerRef.current = window.setTimeout(() => {
        setToast(null);
        dismissTimerRef.current = null;
      }, 4000);
    };

    window.addEventListener(APP_TOAST_EVENT, handler);
    return () => {
      window.removeEventListener(APP_TOAST_EVENT, handler);
      if (dismissTimerRef.current !== null) {
        window.clearTimeout(dismissTimerRef.current);
      }
    };
  }, []);

  if (!toast) return null;

  const isSuccess = toast.type === 'success';

  return (
    <div
      role="status"
      aria-live="polite"
      className="pointer-events-none fixed bottom-6 left-1/2 z-[100] w-[min(90vw,24rem)] -translate-x-1/2 animate-fade-in-up"
    >
      <div
        className={`flex items-center gap-3 rounded-lg border px-4 py-3 shadow-lg ${
            isSuccess
                ? 'border-emerald-200 bg-emerald-50 text-emerald-900'
                : 'border-red-200 bg-red-50 text-red-900'
        }`}
      >
        {isSuccess ? (
          <CheckCircle2 className="h-5 w-5 shrink-0 text-emerald-600" />
        ) : (
          <AlertCircle className="h-5 w-5 shrink-0 text-red-600" />
        )}
        <p className="text-sm font-medium">{toast.translationKey ? t(toast.translationKey, toast.params) : toast.message}</p>
      </div>
    </div>
  );
}
