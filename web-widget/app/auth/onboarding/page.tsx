'use client';

import React, { useCallback, useEffect, useReducer, useRef } from 'react';
import { useRouter } from 'next/navigation';
import api, {
  ProblemDetail,
  WhatsAppOnboardingResponse,
  WhatsAppProvisioningStatus,
} from '@/lib/api';
import axios, { AxiosError } from 'axios';
import { AlertCircle, CheckCircle2, Loader2, RotateCcw } from 'lucide-react';
import Link from 'next/link';

const QR_POLL_INTERVAL_MS = 3000;
const POLL_BACKOFF_MULTIPLIER = 1.5;
const MAX_POLL_INTERVAL_MS = 30000;
const REDIRECT_DELAY_MS = 1500;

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
};

type Action =
    | { type: 'SET_ONBOARDING'; payload: WhatsAppOnboardingResponse }
    | { type: 'SET_ERROR'; payload: string }
    | { type: 'START_RETRY' }
    | { type: 'RETRY_SUCCESS' }
    | { type: 'RETRY_ERROR'; payload: string }
    | { type: 'SET_POLL_INTERVAL'; payload: number }
    | { type: 'STOP_POLLING' }
    | { type: 'RESET_LOADING' };

const initialState: State = {
  status: 'PENDING',
  qrCode: null,
  detail: null,
  isLoading: true,
  isRetrying: false,
  pollInterval: QR_POLL_INTERVAL_MS,
};

function reducer(state: State, action: Action): State {
  switch (action.type) {
    case 'SET_ONBOARDING':
      return {
        ...state,
        status: action.payload.status,
        qrCode: action.payload.qrCodeBase64,
        detail: action.payload.detail,
        isLoading: false,
        pollInterval:
            action.payload.status === 'READY' || action.payload.status === 'FAILED'
                ? state.pollInterval
                : Math.min(state.pollInterval * POLL_BACKOFF_MULTIPLIER, MAX_POLL_INTERVAL_MS),
      };
    case 'SET_ERROR':
      return { ...state, detail: action.payload, isLoading: false };
    case 'START_RETRY':
      return { ...state, isRetrying: true, detail: null };
    case 'RETRY_SUCCESS':
      return {
        ...state,
        status: 'PENDING',
        qrCode: null,
        isLoading: true,
        isRetrying: false,
        pollInterval: QR_POLL_INTERVAL_MS,
      };
    case 'RETRY_ERROR':
      return {
        ...state,
        status: 'FAILED',
        detail: action.payload,
        isRetrying: false,
      };
    case 'SET_POLL_INTERVAL':
      return { ...state, pollInterval: action.payload };
    case 'STOP_POLLING':
      return state;
    case 'RESET_LOADING':
      return { ...state, isLoading: true };
    default:
      return state;
  }
}

// ─────────────────────────────────────────────
// Component
// ─────────────────────────────────────────────

export default function WhatsAppOnboardingPage() {
  const router = useRouter();
  const [state, dispatch] = useReducer(reducer, initialState);
  const { status, qrCode, detail, isLoading, isRetrying, pollInterval } = state;

  const pollingTimeoutRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const redirectTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const abortControllerRef = useRef<AbortController | null>(null);
  const isMountedRef = useRef(true);
  const isRetryingRef = useRef(false);

  const isReady = status === 'READY';
  const isFailed = status === 'FAILED';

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

  const clearRedirectTimer = useCallback(() => {
    if (redirectTimerRef.current !== null) {
      clearTimeout(redirectTimerRef.current);
      redirectTimerRef.current = null;
    }
  }, []);

  // ── Fetch Logic ─────────────────────────────
  const fetchOnboardingStatus = useCallback(async () => {
    if (abortControllerRef.current) {
      abortControllerRef.current.abort();
    }
    const controller = new AbortController();
    abortControllerRef.current = controller;

    try {
      const response = await api.get<WhatsAppOnboardingResponse>(
          '/api/auth/whatsapp/onboarding',
          { signal: controller.signal }
      );

      if (!isMountedRef.current || controller.signal.aborted) return;

      dispatch({ type: 'SET_ONBOARDING', payload: response.data });

      if (
          response.data.status !== 'READY' &&
          response.data.status !== 'FAILED'
      ) {
        pollingTimeoutRef.current = setTimeout(
            fetchOnboardingStatus,
            pollInterval
        );
      }
    } catch (err) {
      if (!isMountedRef.current || controller.signal.aborted) return;

      if (axios.isAxiosError(err)) {
        const axiosError = err as AxiosError<ProblemDetail>;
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
  }, [pollInterval]);

  // ── Retry Logic ─────────────────────────────
  const handleRetry = useCallback(async () => {
    if (isRetryingRef.current) return;
    isRetryingRef.current = true;
    dispatch({ type: 'START_RETRY' });

    try {
      await api.post('/api/auth/whatsapp/onboarding/retry');

      if (!isMountedRef.current) return;

      dispatch({ type: 'RETRY_SUCCESS' });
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
  }, [fetchOnboardingStatus]);

  // ── Auto-redirect when READY ────────────────
  useEffect(() => {
    if (status === 'READY') {
      redirectTimerRef.current = setTimeout(() => {
        if (isMountedRef.current) {
          router.push('/dashboard/products');
        }
      }, REDIRECT_DELAY_MS);
    }

    return () => {
      clearRedirectTimer();
    };
  }, [status, router, clearRedirectTimer]);

  // ── Visibility-Aware Polling ────────────────
  useEffect(() => {
    isMountedRef.current = true;

    const handleVisibilityChange = () => {
      clearPolling();
      if (document.visibilityState === 'visible' && !isReady && !isFailed) {
        void fetchOnboardingStatus();
      }
    };

    document.addEventListener('visibilitychange', handleVisibilityChange);
    void fetchOnboardingStatus();

    return () => {
      isMountedRef.current = false;
      clearPolling();
      clearRedirectTimer();
      document.removeEventListener('visibilitychange', handleVisibilityChange);
    };
  }, [clearPolling, clearRedirectTimer, fetchOnboardingStatus, isReady, isFailed]);

  // ── Render ──────────────────────────────────
  return (
      <div className="relative min-h-screen overflow-hidden bg-slate-50 flex flex-col justify-center items-center p-4">
        <div className="absolute top-0 -left-4 w-72 h-72 bg-brand-300 rounded-full mix-blend-multiply filter blur-2xl opacity-70 animate-blob" />
        <div className="absolute top-0 -right-4 w-72 h-72 bg-brand-400 rounded-full mix-blend-multiply filter blur-2xl opacity-70 animate-blob animation-delay-2000" />
        <div className="absolute -bottom-8 left-20 w-72 h-72 bg-emerald-300 rounded-full mix-blend-multiply filter blur-2xl opacity-70 animate-blob animation-delay-4000" />

        <div
            className="relative w-full max-w-lg glass-panel p-10 text-center space-y-6 rounded-3xl animate-fade-in-up z-10"
            role="region"
            aria-label="WhatsApp onboarding"
        >
          {/* Status Icon */}
          <div className="mx-auto flex items-center justify-center h-20 w-20 rounded-full ring-8 mb-6">
            {isReady ? (
                <div className="h-20 w-20 rounded-full bg-emerald-100 ring-8 ring-emerald-50 flex items-center justify-center">
                  <CheckCircle2 className="h-10 w-10 text-emerald-600" aria-hidden="true" />
                </div>
            ) : isFailed ? (
                <div className="h-20 w-20 rounded-full bg-red-100 ring-8 ring-red-50 flex items-center justify-center">
                  <AlertCircle className="h-10 w-10 text-red-600" aria-hidden="true" />
                </div>
            ) : (
                <div className="h-20 w-20 rounded-full bg-brand-100 ring-8 ring-brand-50 flex items-center justify-center">
                  <Loader2 className="h-10 w-10 text-brand-600 animate-spin" aria-hidden="true" />
                </div>
            )}
          </div>

          {/* Title */}
          <h1 className="text-3xl font-bold tracking-tight text-slate-900">
            {isReady
                ? 'WhatsApp Connected'
                : isFailed
                    ? 'QR Code Expired'
                    : 'Connect WhatsApp'}
          </h1>

          {/* Description */}
          <p className="text-slate-600 leading-relaxed text-lg">
            {isReady
                ? 'Your WhatsApp is now connected. Redirecting to your dashboard...'
                : isFailed
                    ? 'This QR code expired before being scanned. Generate a new code and scan it in WhatsApp.'
                    : 'Scan the QR code below in WhatsApp to activate your SmartTijara AI assistant.'}
          </p>

          {/* Live region for screen readers */}
          <div aria-live="polite" aria-atomic="true" className="sr-only">
            {isReady && 'WhatsApp connected successfully. Redirecting automatically.'}
            {isFailed && `Error: ${detail ?? 'QR code expired.'}`}
            {!isReady && !isFailed && detail}
          </div>

          {/* QR Code */}
          {!isFailed && (
              <div className="flex justify-center py-2">
                <div className="relative p-4 bg-white rounded-2xl shadow-sm border border-slate-100 group hover:shadow-md transition-shadow duration-300">
                  <div className="absolute -inset-0.5 bg-gradient-to-r from-brand-400 to-emerald-400 rounded-2xl blur opacity-30 group-hover:opacity-60 transition duration-1000 group-hover:duration-200" />
                  {qrCode ? (
                      <img
                          src={`data:image/png;base64,${qrCode}`}
                          alt="WhatsApp QR code for pairing. Open WhatsApp on your phone, go to Settings > Linked Devices, and scan this code."
                          className="relative w-64 h-64 object-contain rounded-xl bg-white"
                      />
                  ) : (
                      <div className="relative w-64 h-64 rounded-xl bg-white flex flex-col items-center justify-center gap-3 text-slate-600">
                        <Loader2 className="h-8 w-8 animate-spin text-brand-600" aria-hidden="true" />
                        <p className="text-sm font-medium">
                          {isLoading
                              ? 'Loading WhatsApp QR code...'
                              : 'Generating your QR code...'}
                        </p>
                      </div>
                  )}
                </div>
              </div>
          )}

          {/* Failed State */}
          {isFailed && (
              <div className="space-y-4">
                <div
                    className="rounded-2xl border border-red-200 bg-red-50/80 p-4 text-left flex items-start gap-3"
                    role="alert"
                >
                  <AlertCircle
                      className="h-5 w-5 text-red-600 mt-0.5 flex-shrink-0"
                      aria-hidden="true"
                  />
                  <div>
                    <p className="text-sm font-semibold text-red-800">
                      QR Code Expired
                    </p>
                    <p className="text-sm text-red-700">
                      {detail ??
                          'The previous QR code is no longer valid. Generate a new one to continue.'}
                    </p>
                  </div>
                </div>

                <button
                    type="button"
                    onClick={handleRetry}
                    disabled={isRetrying}
                    className="btn-brand w-full inline-flex items-center justify-center gap-2 disabled:cursor-not-allowed disabled:opacity-60"
                    aria-busy={isRetrying}
                >
                  {isRetrying ? (
                      <>
                        <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" />
                        <span>Generating...</span>
                      </>
                  ) : (
                      <>
                        <RotateCcw className="h-4 w-4" aria-hidden="true" />
                        <span>Generate New Code</span>
                      </>
                  )}
                </button>
              </div>
          )}

          {/* Success State */}
          {isReady && (
              <Link
                  href="/dashboard/products"
                  onClick={clearRedirectTimer}
                  className="btn-brand w-full inline-flex items-center justify-center"
              >
                Continue to Dashboard
              </Link>
          )}

          {/* Detail message */}
          {!isFailed && detail && !isReady && (
              <p className="text-sm text-slate-500">{detail}</p>
          )}
        </div>
      </div>
  );
}