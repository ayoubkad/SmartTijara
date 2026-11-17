'use client';

import { useI18n } from '@/lib/i18n';
import { useCallback, useEffect, useRef, useState } from 'react';
import { APP_TOAST_EVENT, type AppToastDetail, type AppToastType } from '@/lib/appToast';
import { CheckCircle2, AlertCircle, AlertTriangle, X } from 'lucide-react';

const TOAST_CARD_CLASSES = new Map<AppToastType, string>([
  ['success', 'border-emerald-200/90 bg-white/95 text-slate-900 dark:border-emerald-500/30 dark:bg-[#091912]/95 dark:text-slate-100'],
  ['warning', 'border-amber-200/90 bg-white/95 text-amber-950 dark:border-amber-500/30 dark:bg-[#191407]/95 dark:text-amber-100'],
  ['error', 'border-rose-200/90 bg-white/95 text-rose-950 dark:border-rose-500/30 dark:bg-[#190A0D]/95 dark:text-rose-100'],
]);

function ToastIcon({ type }: { type: AppToastType }) {
  if (type === 'success') {
    return <CheckCircle2 className="h-5 w-5 shrink-0 text-emerald-600 dark:text-emerald-400" />;
  }
  if (type === 'warning') {
    return <AlertTriangle className="h-5 w-5 shrink-0 text-amber-600 dark:text-amber-400" />;
  }
  return <AlertCircle className="h-5 w-5 shrink-0 text-rose-600 dark:text-rose-400" />;
}

function resolveToastDurationMs(detail: AppToastDetail): number {
  return detail.onUndo || detail.onAction ? 6000 : 4000;
}

function clearTimerRef(timerRef: React.MutableRefObject<number | null>) {
  if (timerRef.current === null) return;
  window.clearTimeout(timerRef.current);
  timerRef.current = null;
}

function ToastActionButtons(props: {
  toast: AppToastDetail;
  onDismiss: () => void;
  t: (key: string) => string;
}) {
  const { toast, onDismiss, t } = props;
  return (
    <>
      {toast.onAction && (
        <button
          type="button"
          onClick={() => {
            toast.onAction?.();
            onDismiss();
          }}
          className="shrink-0 rounded-md bg-accent px-2.5 py-1 text-xs font-semibold text-accent-foreground hover:opacity-90 transition-opacity"
        >
          {t(toast.actionLabelKey || 'notifications.toast.view')}
        </button>
      )}
      {toast.onUndo && (
        <button
          type="button"
          onClick={() => {
            toast.onUndo?.();
            onDismiss();
          }}
          className="shrink-0 rounded-md bg-emerald-50 px-2.5 py-1 text-xs font-semibold text-emerald-800 hover:bg-emerald-100 dark:bg-emerald-500/20 dark:text-emerald-300 dark:hover:bg-emerald-500/30 transition-colors"
        >
          {t(toast.undoLabelKey || 'common.undo')}
        </button>
      )}
    </>
  );
}

function useToastQueue() {
  const [toast, setToast] = useState<AppToastDetail | null>(null);
  const dismissTimerRef = useRef<number | null>(null);

  const dismiss = useCallback(() => {
    clearTimerRef(dismissTimerRef);
    setToast(null);
  }, []);

  useEffect(() => {
    const handler = (event: Event) => {
      const custom = event as CustomEvent<AppToastDetail>;
      if (!custom.detail?.message) return;
      clearTimerRef(dismissTimerRef);
      setToast(custom.detail);
      dismissTimerRef.current = window.setTimeout(() => {
        setToast(null);
        dismissTimerRef.current = null;
      }, resolveToastDurationMs(custom.detail));
    };

    window.addEventListener(APP_TOAST_EVENT, handler);
    return () => {
      window.removeEventListener(APP_TOAST_EVENT, handler);
      clearTimerRef(dismissTimerRef);
    };
  }, []);

  return { toast, dismiss };
}

export default function ToastHost() {
  const { t } = useI18n();
  const { toast, dismiss } = useToastQueue();

  if (!toast) return null;

  return (
    <div
      role="status"
      aria-live="polite"
      className="pointer-events-none fixed bottom-6 left-1/2 z-[110] w-[min(92vw,26rem)] -translate-x-1/2 animate-fade-in-up"
    >
      <div className={`pointer-events-auto flex items-center gap-3 rounded-xl border px-4 py-3 shadow-lg backdrop-blur-md ${TOAST_CARD_CLASSES.get(toast.type) ?? ''}`}>
        <ToastIcon type={toast.type} />
        <p className="min-w-0 flex-1 text-sm font-medium">
          {toast.translationKey ? t(toast.translationKey, toast.params) : toast.message}
        </p>
        <ToastActionButtons toast={toast} onDismiss={dismiss} t={t} />
        <button
          type="button"
          onClick={dismiss}
          aria-label={t('common.close')}
          className="flex h-7 w-7 shrink-0 items-center justify-center rounded-md text-slate-400 hover:bg-slate-100 hover:text-slate-700 dark:hover:bg-white/10 dark:hover:text-slate-200 transition-colors"
        >
          <X className="h-4 w-4" />
        </button>
      </div>
    </div>
  );
}
