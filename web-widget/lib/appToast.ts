export type AppToastType = 'success' | 'error';

export type AppToastDetail = {
  type: AppToastType;
  message: string;
};

export const APP_TOAST_EVENT = 'smarttijara:toast';

export function toastSuccess(message: string): void {
  if (typeof window === 'undefined') return;
  window.dispatchEvent(
      new CustomEvent<AppToastDetail>(APP_TOAST_EVENT, {
        detail: { type: 'success', message },
      })
  );
}

export function toastError(message: string): void {
  if (typeof window === 'undefined') return;
  window.dispatchEvent(
      new CustomEvent<AppToastDetail>(APP_TOAST_EVENT, {
        detail: { type: 'error', message },
      })
  );
}
