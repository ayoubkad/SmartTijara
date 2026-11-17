import { dictionaries, getLocale, translate, type TranslationParams } from '@/lib/i18n/core';

export type AppToastType = 'success' | 'error' | 'warning';

export type AppToastOptions = {
  undoLabelKey?: string;
  onUndo?: () => void;
  actionLabelKey?: string;
  onAction?: () => void;
};

export type AppToastDetail = {
  type: AppToastType;
  message: string;
  translationKey?: string;
  params?: TranslationParams;
  undoLabelKey?: string;
  onUndo?: () => void;
  actionLabelKey?: string;
  onAction?: () => void;
};

export const APP_TOAST_EVENT = 'smarttijara:toast';

function canDispatchToast(): boolean {
  if (typeof window === 'undefined' || typeof CustomEvent === 'undefined') return false;
  return typeof window.dispatchEvent === 'function';
}

function resolveTranslationKey(messageOrKey: string): string | undefined {
  return Object.hasOwn(dictionaries[getLocale()], messageOrKey) ? messageOrKey : undefined;
}

function buildToastDetail(
  type: AppToastType,
  messageOrKey: string,
  params?: TranslationParams,
  options?: AppToastOptions,
): AppToastDetail {
  const translationKey = resolveTranslationKey(messageOrKey);
  return {
    type,
    message: translationKey ? translate(translationKey, params) : messageOrKey,
    translationKey,
    params,
    undoLabelKey: options?.undoLabelKey,
    onUndo: options?.onUndo,
    actionLabelKey: options?.actionLabelKey,
    onAction: options?.onAction,
  };
}

function dispatchToast(
  type: AppToastType,
  messageOrKey: string,
  params?: TranslationParams,
  options?: AppToastOptions,
): void {
  if (!canDispatchToast()) return;
  window.dispatchEvent(new CustomEvent<AppToastDetail>(APP_TOAST_EVENT, {
    // Keep the resolved message for existing event consumers; the host can retranslate on switching.
    detail: buildToastDetail(type, messageOrKey, params, options),
  }));
}

export function toastSuccess(
  messageOrKey: string,
  params?: TranslationParams,
  options?: AppToastOptions,
): void {
  dispatchToast('success', messageOrKey, params, options);
}

export function toastWarning(
  messageOrKey: string,
  params?: TranslationParams,
  options?: AppToastOptions,
): void {
  dispatchToast('warning', messageOrKey, params, options);
}

export function toastError(messageOrKey: string, params?: TranslationParams): void {
  dispatchToast('error', messageOrKey, params);
}
