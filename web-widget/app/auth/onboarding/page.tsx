'use client';

import React, { useCallback, useEffect, useReducer, useRef, useState, Suspense } from 'react';
import { useRouter, useSearchParams } from 'next/navigation';
import api, {
  authStorage,
  ONBOARDING_REASON_PARAM,
  ProblemDetail,
  resolveOnboardingBannerMessage,
  WhatsAppOnboardingResponse,
  WhatsAppProvisioningStatus,
} from '@/lib/api';
import { toastSuccess } from '@/lib/appToast';
import {
  fetchSellerProfile,
  isWhatsAppReady,
  refreshUserProfile,
} from '@/lib/sellerProfile';
import axios, { AxiosError } from 'axios';
import { AlertCircle, CheckCircle2, Loader2, RotateCcw, Store, ArrowRight, Smartphone, ShieldCheck } from 'lucide-react';
import Link from 'next/link';

const QR_POLL_INTERVAL_MS = 3000;
const POLL_BACKOFF_MULTIPLIER = 1.5;
const MAX_POLL_INTERVAL_MS = 30000;
function isTerminalOnboardingStatus(status: WhatsAppProvisioningStatus) {
  // DISCONNECTED is NOT terminal — it is a recoverable reconnection state.
  // The retry flow automatically generates a fresh QR code for the seller.
  return status === 'READY' || status === 'FAILED';
}

// ─────────────────────────────────────────────
// Types & State Machine
// ─────────────────────────────────────────────

type State = {
  status: WhatsAppProvisioningStatus;
  qrCode: string | null;
  detail: string | null;
  isLoading: boolean;
  isRetrying: boolean;
  pollInterval: number;
  /** Whether the backend returned a 403 state-lockout (stale filter). */
  isForbidden: boolean;
};

type Action =
    | { type: 'SET_ONBOARDING'; payload: WhatsAppOnboardingResponse }
    | { type: 'SET_ERROR'; payload: string }
    | { type: 'SET_FORBIDDEN'; payload: string }
    | { type: 'START_RETRY' }
    | { type: 'RETRY_SUCCESS' }
    | { type: 'RETRY_ERROR'; payload: string }
    | { type: 'SET_POLL_INTERVAL'; payload: number }
    | { type: 'STOP_POLLING' }
    | { type: 'RESET_LOADING' };

const initialState: State = {
  status: 'PENDING_ONBOARDING',
  qrCode: null,
  detail: null,
  isLoading: true,
  isRetrying: false,
  pollInterval: QR_POLL_INTERVAL_MS,
  isForbidden: false,
};

function reducer(state: State, action: Action): State {
  switch (action.type) {
    case 'SET_ONBOARDING':
      return {
        ...state,
        status: action.payload.status,
        qrCode: action.payload.qrCodeBase64,
        detail: action.payload.detail ?? state.detail,
        isLoading: false,
        isForbidden: false,
        pollInterval:
            isTerminalOnboardingStatus(action.payload.status)
                ? state.pollInterval
                : Math.min(state.pollInterval * POLL_BACKOFF_MULTIPLIER, MAX_POLL_INTERVAL_MS),
      };
    case 'SET_ERROR':
      return { ...state, detail: action.payload, isLoading: false, isForbidden: false };
    case 'SET_FORBIDDEN':
      return {
        ...state,
        detail: action.payload,
        isLoading: false,
        isForbidden: true,
        status: 'DISCONNECTED',
      };
    case 'START_RETRY':
      return { ...state, isRetrying: true, detail: null, isForbidden: false };
    case 'RETRY_SUCCESS':
      return {
        ...state,
        status: 'PENDING_ONBOARDING',
        qrCode: null,
        isLoading: true,
        isRetrying: false,
        isForbidden: false,
        pollInterval: QR_POLL_INTERVAL_MS,
      };
    case 'RETRY_ERROR':
      return {
        ...state,
        status: 'FAILED',
        detail: action.payload,
        isRetrying: false,
        isForbidden: false,
      };
    case 'SET_POLL_INTERVAL':
      return { ...state, pollInterval: action.payload };
    case 'STOP_POLLING':
      return state;
    case 'RESET_LOADING':
      return { ...state, isLoading: true, isForbidden: false };
    default:
      return state;
  }
}

// ─── Component ─────────────────────────────────────────────
// ─────────────────────────────────────────────

function OnboardingPageContent() {
  const router = useRouter();
  const searchParams = useSearchParams();
  const [state, dispatch] = useReducer(reducer, initialState);
  const { status, qrCode, detail, isRetrying, pollInterval, isForbidden } = state;
  const gateMessage = resolveOnboardingBannerMessage(
      searchParams.get(ONBOARDING_REASON_PARAM)
  );

  const pollingTimeoutRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const abortControllerRef = useRef<AbortController | null>(null);
  const isMountedRef = useRef(true);
  const isRetryingRef = useRef(false);
  const readyTransitionStartedRef = useRef(false);
  const handleRetryRef = useRef<() => Promise<void>>(async () => {});

  const pollIntervalRef = useRef(pollInterval);
  useEffect(() => {
    pollIntervalRef.current = pollInterval;
  }, [pollInterval]);

  const statusRef = useRef(status);
  useEffect(() => {
    statusRef.current = status;
  }, [status]);

  const isReady = status === 'READY';
  // DISCONNECTED is a recoverable reconnection state, NOT a terminal failure.
  const isFailed = status === 'FAILED';
  const isDisconnected = status === 'DISCONNECTED';
  const isExpired = status === 'AWAITING_SCAN' && !qrCode;
  // Terminal block: show the error/retry card only for true failures or lockout.
  const isTerminalBlock = isFailed || isExpired || isForbidden;

  // ── Cleanup ─────────────────────────────────
  const clearPolling = useCallback(() => {
    if (pollingTimeoutRef.current !== null) {
      clearTimeout(pollingTimeoutRef.current);
      pollingTimeoutRef.current = null;
    }
    if (abortControllerRef.current) {
      abortControllerRef.current.abort();
      abortControllerRef.current = null;
    }
  }, []);

  const completeOnboardingAndNavigate = useCallback(async () => {
    if (readyTransitionStartedRef.current) return;
    readyTransitionStartedRef.current = true;

    clearPolling();
    dispatch({
      type: 'SET_ONBOARDING',
      payload: { status: 'READY', qrCodeBase64: null, detail: null },
    });

    try {
      await refreshUserProfile();
    } catch {
      // Non-blocking: dashboard guard will re-fetch profile on mount.
    }

    toastSuccess('WhatsApp connecté avec succès !');
    router.replace('/dashboard');
  }, [clearPolling, router]);

  // ── Fetch Logic ─────────────────────────────
  const fetchOnboardingStatus = useCallback(async () => {
    const sellerId = authStorage.getSellerId();
    if (!sellerId) {
      dispatch({
        type: 'SET_ERROR',
        payload: 'Your session is missing. Please sign in again.',
      });
      return;
    }

    if (abortControllerRef.current) {
      abortControllerRef.current.abort();
    }
    const controller = new AbortController();
    abortControllerRef.current = controller;

    try {
      const response = await api.get<WhatsAppOnboardingResponse>(
          `/api/whatsapp/onboarding/${sellerId}`,
          { signal: controller.signal }
      );

      if (!isMountedRef.current || controller.signal.aborted) return;

      const onboarding = response.data;
      if (!onboarding?.status) {
        dispatch({
          type: 'SET_ERROR',
          payload: 'Invalid onboarding status response from server.',
        });
        return;
      }

      let effectiveStatus: WhatsAppProvisioningStatus = onboarding.status;

      if (isWhatsAppReady(effectiveStatus)) {
        await completeOnboardingAndNavigate();
        return;
      }

      if (!isTerminalOnboardingStatus(effectiveStatus)) {
        try {
          const profile = await fetchSellerProfile();
          if (isWhatsAppReady(profile?.whatsappStatus)) {
            await completeOnboardingAndNavigate();
            return;
          }
        } catch {
          // Continue polling when profile check is temporarily unavailable.
        }
      }

      dispatch({ type: 'SET_ONBOARDING', payload: onboarding });

      // ── Auto-reconnect when DISCONNECTED ──
      // The backend accepted the GET request (no 403) but the seller is DISCONNECTED.
      // Fire a one-shot retry to regenerate the QR code and transition to AWAITING_SCAN.
      if (effectiveStatus === 'DISCONNECTED' && !isRetryingRef.current) {
        // Dispatch the onboarding response first (show "Reconnecting…" UI),
        // then trigger the retry in the next microtask so the UI updates.
        setTimeout(() => {
          if (isMountedRef.current) {
            void handleRetryRef.current();
          }
        }, 500);
        return; // handleRetry → RETRY_SUCCESS will re-trigger fetchOnboardingStatus
      }

      if (!isTerminalOnboardingStatus(effectiveStatus)) {
        pollingTimeoutRef.current = setTimeout(
            fetchOnboardingStatus,
            pollIntervalRef.current
        );
      }
    } catch (err) {
      if (!isMountedRef.current || controller.signal.aborted) return;

      if (axios.isAxiosError(err)) {
        const axiosError = err as AxiosError<ProblemDetail>;
        const httpStatus = axiosError.response?.status;

        // 403 from the OnboardingStatusFilter means a stale DISCONNECTED cache
        // blocked the request. Show a clean reconnection button instead of a
        // harsh system-level error — the retry endpoint will transition the DB
        // to AWAITING_SCAN and evict the stale Redis key.
        if (httpStatus === 403) {
          dispatch({
            type: 'SET_FORBIDDEN',
            payload:
                axiosError.response?.data?.detail ??
                'Votre session WhatsApp a expiré. Veuillez la reconnecter.',
          });
          return;
        }

        dispatch({
          type: 'SET_ERROR',
          payload:
              axiosError.response?.data?.detail ??
              'Unable to refresh WhatsApp onboarding status right now.',
        });
      } else {
        dispatch({
          type: 'SET_ERROR',
          payload: 'An unexpected error occurred.',
        });
      }
    }
  }, [completeOnboardingAndNavigate]);

  // ── Retry Logic ─────────────────────────────
  const handleRetry = useCallback(async () => {
    if (isRetryingRef.current) return;
    const sellerId = authStorage.getSellerId();
    if (!sellerId) {
      dispatch({
        type: 'RETRY_ERROR',
        payload: 'Your session is missing. Please sign in again.',
      });
      return;
    }

    isRetryingRef.current = true;
    dispatch({ type: 'START_RETRY' });

    try {
      await api.post(`/api/whatsapp/onboarding/${sellerId}/retry`);

      if (!isMountedRef.current) return;

      dispatch({ type: 'RETRY_SUCCESS' });
      clearPolling();
      void fetchOnboardingStatus();
    } catch (err) {
      if (!isMountedRef.current) return;

      if (axios.isAxiosError(err)) {
        const axiosError = err as AxiosError<ProblemDetail>;
        dispatch({
          type: 'RETRY_ERROR',
          payload:
              axiosError.response?.data?.detail ??
              'Could not generate a new WhatsApp QR code. Please try again.',
        });
      } else {
        dispatch({
          type: 'RETRY_ERROR',
          payload: 'An unexpected error occurred while retrying.',
        });
      }
    } finally {
      isRetryingRef.current = false;
    }
  }, [fetchOnboardingStatus, clearPolling]);

  // Keep the ref in sync so fetchOnboardingStatus can call handleRetry
  // without creating a circular useCallback dependency.
  handleRetryRef.current = handleRetry;

  // ── Visibility-Aware Polling ────────────────
  useEffect(() => {
    isMountedRef.current = true;

    const handleVisibilityChange = () => {
      clearPolling();
      const currentStatus = statusRef.current;
      const currentIsReady = currentStatus === 'READY';
      const currentIsTerminal = currentStatus === 'FAILED';
      if (document.visibilityState === 'visible' && !currentIsReady && !currentIsTerminal) {
        void fetchOnboardingStatus();
      }
    };

    document.addEventListener('visibilitychange', handleVisibilityChange);
    
    const currentStatus = statusRef.current;
    const currentIsReady = currentStatus === 'READY';
    const currentIsTerminal = currentStatus === 'FAILED';
    if (!currentIsReady && !currentIsTerminal) {
      void fetchOnboardingStatus();
    }

    return () => {
      isMountedRef.current = false;
      clearPolling();
      document.removeEventListener('visibilitychange', handleVisibilityChange);
    };
  }, [clearPolling, fetchOnboardingStatus]);

  // ── Render ──────────────────────────────────
  return (
    <div className="relative flex min-h-screen flex-col items-center justify-center overflow-hidden bg-slate-100 p-6 lg:p-12">
      <div className="animate-fade-in-up relative z-10 w-full max-w-2xl space-y-10 overflow-hidden rounded-lg border border-slate-200 bg-white p-8 text-center shadow-premium lg:p-12">
        <div className="absolute left-0 top-0 h-1 w-full bg-slate-950" />

        {gateMessage && (
          <div
            className="flex items-start rounded-lg border border-brand-200 bg-brand-50 p-4 text-left"
            role="status"
          >
            <AlertCircle className="mr-3 mt-0.5 h-5 w-5 flex-shrink-0 text-brand-700" />
            <p className="text-sm font-medium text-brand-900">{gateMessage}</p>
          </div>
        )}

        {/* Header */}
        <div className="space-y-4">
          <div className="mx-auto mb-4 flex h-16 w-16 items-center justify-center rounded-lg border border-slate-200 bg-slate-50">
            <Store className="h-8 w-8 text-brand-700" />
          </div>
          <h1 className="text-4xl font-bold text-slate-950">
            {isReady ? 'Successfully Connected!' : 'Connect your WhatsApp'}
          </h1>
          <p className="mx-auto max-w-md text-lg text-slate-500">
            {isReady 
              ? 'Your account is ready. Redirecting you to the dashboard...' 
              : 'Link your business WhatsApp to enable AI-powered sales and inventory management.'}
          </p>
        </div>

        {/* Progress Steps */}
        {!isReady && (
          <div className="flex items-center justify-center gap-4 py-4">
            <div className="flex flex-col items-center gap-2">
              <div className="flex h-10 w-10 items-center justify-center rounded-full bg-slate-950 font-bold text-white">1</div>
              <span className="text-xs font-medium text-slate-500">Register</span>
            </div>
            <div className="h-px w-12 bg-slate-200" />
            <div className="flex flex-col items-center gap-2">
              <div className="flex h-10 w-10 animate-pulse items-center justify-center rounded-full border border-brand-200 bg-brand-50 font-bold text-brand-700">2</div>
              <span className="text-xs font-bold text-slate-950">Connect</span>
            </div>
            <div className="h-px w-12 bg-slate-200" />
            <div className="flex flex-col items-center gap-2">
              <div className="flex h-10 w-10 items-center justify-center rounded-full border border-slate-200 bg-slate-50 font-bold text-slate-400">3</div>
              <span className="text-xs font-medium text-slate-400">Dashboard</span>
            </div>
          </div>
        )}

        {/* QR Section */}
        {!isTerminalBlock && !isReady && !isDisconnected && (
          <div className="grid grid-cols-1 items-center gap-8 rounded-lg border border-slate-200 bg-slate-50 p-6 lg:grid-cols-2 lg:p-8">
            <div className="text-left space-y-6">
              <div className="space-y-4">
                <div className="flex items-center gap-3">
                  <div className="flex h-8 w-8 items-center justify-center rounded-lg bg-emerald-100">
                    <Smartphone className="h-5 w-5 text-emerald-700" />
                  </div>
                  <p className="text-sm font-semibold text-slate-950">Open WhatsApp</p>
                </div>
                <div className="flex items-center gap-3">
                  <div className="flex h-8 w-8 items-center justify-center rounded-lg bg-brand-100">
                    <ShieldCheck className="h-5 w-5 text-brand-700" />
                  </div>
                  <p className="text-sm font-semibold text-slate-950">Scan the QR code</p>
                </div>
              </div>
              <div className="rounded-lg border border-slate-200 bg-white p-4">
                <p className="text-xs text-slate-400 leading-relaxed">
                  Go to <span className="font-medium text-slate-950">Settings &gt; Linked Devices</span> on your phone to scan.
                </p>
              </div>
            </div>

            <div className="flex justify-center">
              <div className="relative rounded-lg border border-slate-200 bg-white p-4 shadow-sm">
                {qrCode ? (
                  // eslint-disable-next-line @next/next/no-img-element
                  <img
                    src={`data:image/png;base64,${qrCode}`}
                    alt="WhatsApp QR Code"
                    className="relative w-48 h-48 object-contain"
                  />
                ) : (
                  <div className="relative flex h-48 w-48 flex-col items-center justify-center gap-3 rounded-lg bg-slate-50 text-slate-400">
                    <Loader2 className="h-8 w-8 animate-spin text-brand-600" />
                    <span className="text-[10px] font-bold uppercase">Loading...</span>
                  </div>
                )}
              </div>
            </div>
          </div>
        )}

        {/* Success / Failure / Reconnect Feedback */}
        {(isReady || isTerminalBlock || isDisconnected) && (
          <div className="space-y-6 animate-scale-in">
             <div className="mx-auto flex h-20 w-20 items-center justify-center rounded-lg border border-slate-200 bg-slate-50">
              {isReady ? (
                <CheckCircle2 className="h-11 w-11 text-emerald-600" />
              ) : isDisconnected ? (
                <RotateCcw className="h-11 w-11 text-amber-600" />
              ) : (
                <AlertCircle className="h-11 w-11 text-red-600" />
              )}
            </div>

            {/* ── DISCONNECTED: friendly reconnect card ── */}
            {isDisconnected && (
              <div className="space-y-4">
                <div className="rounded-lg border border-amber-200 bg-amber-50 p-4 text-sm text-amber-800">
                  <p className="font-semibold">WhatsApp déconnecté</p>
                  <p className="mt-1 text-amber-700">
                    Votre session WhatsApp a été interrompue. Générez un nouveau QR code pour vous reconnecter.
                  </p>
                </div>
                <button
                  type="button"
                  onClick={handleRetry}
                  disabled={isRetrying}
                  className="btn-brand w-full py-4 shadow-premium transition-all hover:scale-[1.02] active:scale-[0.98]"
                >
                  {isRetrying ? (
                    <Loader2 className="h-5 w-5 animate-spin mx-auto" />
                  ) : (
                    <span className="flex items-center justify-center gap-2">
                      <RotateCcw className="h-5 w-5" /> Reconnecter WhatsApp
                    </span>
                  )}
                </button>
              </div>
            )}

            {/* ── FAILED / EXPIRED / FORBIDDEN: recovery card ── */}
            {(isFailed || isExpired || isForbidden) && (
              <div className="space-y-4">
                <div className={`rounded-lg border p-4 text-sm ${
                  isForbidden
                    ? 'border-blue-200 bg-blue-50 text-blue-700'
                    : 'border-red-200 bg-red-50 text-red-700'
                }`}>
                  {isExpired 
                    ? 'Your WhatsApp QR code has expired. Please generate a new one to continue.' 
                    : isForbidden
                      ? (detail || 'Session expirée. Veuillez vous reconnecter.')
                      : (detail || 'WhatsApp setup failed. Please try again.')}
                </div>
                <button
                  type="button"
                  onClick={handleRetry}
                  disabled={isRetrying}
                  className="btn-brand w-full py-4 shadow-premium transition-all hover:scale-[1.02] active:scale-[0.98]"
                >
                  {isRetrying ? (
                    <Loader2 className="h-5 w-5 animate-spin mx-auto" />
                  ) : (
                    <span className="flex items-center justify-center gap-2">
                      <RotateCcw className="h-5 w-5" /> Regenerate New Code
                    </span>
                  )}
                </button>
              </div>
            )}

            {isReady && (
              <div className="pt-2 animate-fade-in-up">
                <div className="relative overflow-hidden rounded-xl border border-emerald-200 bg-emerald-50/50 p-6 text-center backdrop-blur-sm">
                  <div className="absolute inset-0 -translate-x-full animate-shimmer bg-gradient-to-r from-transparent via-white/40 to-transparent" />
                  <div className="relative flex flex-col items-center gap-3">
                    <Loader2 className="h-6 w-6 animate-spin text-emerald-600" />
                    <p className="text-sm font-semibold text-emerald-800">
                      Connexion réussie ! Préparation de votre tableau de bord...
                    </p>
                  </div>
                </div>
              </div>
            )}


          </div>
        )}

        {/* Footer info */}
        {!isReady && !isFailed && !isDisconnected && detail && (
          <p className="text-sm text-slate-500 animate-pulse">{detail}</p>
        )}
      </div>
    </div>
  );
}

export default function WhatsAppOnboardingPage() {
  return (
    <Suspense fallback={
      <div className="relative flex min-h-screen flex-col items-center justify-center bg-slate-100 p-6">
        <Loader2 className="h-8 w-8 animate-spin text-brand-600" />
      </div>
    }>
      <OnboardingPageContent />
    </Suspense>
  );
}
