import { dictionaries, getLocale, translate, type TranslationParams } from '@/lib/i18n/core';

export type AppToastType = 'success' | 'error';

export type AppToastDetail = {
  type: AppToastType;
  message: string;
  translationKey?: string;
  params?: TranslationParams;
  undoLabelKey?: string;
  onUndo?: () => void;
};

export const APP_TOAST_EVENT = 'smarttijara:toast';

function dispatchToast(
  type: AppToastType,
  messageOrKey: string,
  params?: TranslationParams,
  options?: { undoLabelKey?: string; onUndo?: () => void },
): void {
  if (typeof window === 'undefined' || typeof CustomEvent === 'undefined' || typeof window.dispatchEvent !== 'function') return;
  const translationKey = Object.hasOwn(dictionaries[getLocale()], messageOrKey) ? messageOrKey : undefined;
  window.dispatchEvent(new CustomEvent<AppToastDetail>(APP_TOAST_EVENT, {
    // Keep the resolved message for existing event consumers; the host can retranslate on switching.
    detail: {
      type,
      message: translationKey ? translate(translationKey, params) : messageOrKey,
      translationKey,
      params,
      undoLabelKey: options?.undoLabelKey,
      onUndo: options?.onUndo,
    },
  }));
}

export function toastSuccess(
  messageOrKey: string,
  params?: TranslationParams,
  options?: { undoLabelKey?: string; onUndo?: () => void },
): void {
  dispatchToast('success', messageOrKey, params, options);
}

export function toastError(messageOrKey: string, params?: TranslationParams): void {
  dispatchToast('error', messageOrKey, params);
}
