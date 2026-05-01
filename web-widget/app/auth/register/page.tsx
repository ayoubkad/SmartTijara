'use client';

import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import api, {
  authStorage,
  ProblemDetail,
  RegisterRequest,
  RegisterResponse,
  WhatsAppOnboardingResponse,
} from '@/lib/api';
import { AxiosError } from 'axios';
import {
  AlertCircle,
  ArrowRight,
  CheckCircle2,
  Loader2,
  Lock,
  Mail,
  RotateCcw,
  Store,
  User,
} from 'lucide-react';
import { useRouter } from 'next/navigation';
import Link from 'next/link';

const EMAIL_REGEX = /^[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}$/;
const QR_POLL_INTERVAL_MS = 3000;
const QR_TTL_MS = 60_000;
const QR_TTL_SECONDS = QR_TTL_MS / 1000;

export default function RegisterPage() {
  const router = useRouter();

  const pollingIntervalRef = useRef<number | null>(null);
  const qrExpiryTimeoutRef = useRef<number | null>(null);
  const countdownIntervalRef = useRef<number | null>(null);
  const qrFirstRenderedAtRef = useRef<number | null>(null);
  const currentQrValueRef = useRef<string | null>(null);
  const hasQrExpiredRef = useRef<boolean>(false);
  const isMountedRef = useRef<boolean>(false);

  const [formData, setFormData] = useState<RegisterRequest>({
    name: '',
    email: '',
    password: '',
  });
  const [isLoading, setIsLoading] = useState<boolean>(false);
  const [isRetrying, setIsRetrying] = useState<boolean>(false);
  const [error, setError] = useState<string | null>(null);
  const [successData, setSuccessData] = useState<RegisterResponse | null>(null);
  const [secondsRemaining, setSecondsRemaining] = useState<number>(QR_TTL_SECONDS);

  const clearPolling = useCallback(() => {
    if (pollingIntervalRef.current !== null) {
      window.clearInterval(pollingIntervalRef.current);
      pollingIntervalRef.current = null;
    }
  }, []);

  const clearQrTimers = useCallback(() => {
    if (qrExpiryTimeoutRef.current !== null) {
      window.clearTimeout(qrExpiryTimeoutRef.current);
      qrExpiryTimeoutRef.current = null;
    }
    if (countdownIntervalRef.current !== null) {
      window.clearInterval(countdownIntervalRef.current);
      countdownIntervalRef.current = null;
    }
  }, []);

  const handleQrExpired = useCallback(() => {
    if (hasQrExpiredRef.current) {
      return;
    }

    hasQrExpiredRef.current = true;
    clearPolling();
    clearQrTimers();
    authStorage.clearSession();
    setSuccessData(null);
    setError('Your WhatsApp QR code has expired. Please register again.');
    router.push('/auth/register?reason=qr_expired');
  }, [clearPolling, clearQrTimers, router]);

  const applyOnboardingState = useCallback((onboarding: WhatsAppOnboardingResponse) => {
    setSuccessData((current) => {
      if (!current) {
        return current;
      }

      return {
        ...current,
        qrCodeBase64: onboarding.qrCodeBase64,
        whatsappProvisioningStatus: onboarding.status,
        registrationMessage:
          onboarding.status === 'FAILED'
            ? onboarding.detail ?? 'WhatsApp QR code generation failed.'
            : current.registrationMessage,
      };
    });
  }, []);

  const fetchOnboardingStatus = useCallback(
    async (sellerId: string) => {
      try {
        const response = await api.get<WhatsAppOnboardingResponse>(`/api/whatsapp/onboarding/${sellerId}`);
        const onboarding = response.data;

        if (!isMountedRef.current || hasQrExpiredRef.current) {
          return;
        }

        applyOnboardingState(onboarding);

        if (onboarding.status === 'READY' || onboarding.status === 'FAILED') {
          clearPolling();
        }
        if (onboarding.status === 'READY') {
          clearQrTimers();
        }
      } catch (err) {
        if (!isMountedRef.current || hasQrExpiredRef.current) {
          return;
        }
        const axiosError = err as AxiosError<ProblemDetail>;
        if (axiosError.response?.status === 404) {
          clearPolling();
          setSuccessData((current) => {
            if (!current) {
              return current;
            }
            return {
              ...current,
              whatsappProvisioningStatus: 'FAILED',
              registrationMessage: 'WhatsApp onboarding endpoint is unavailable.',
            };
          });
          return;
        }
        throw err;
      }
    },
    [applyOnboardingState, clearPolling, clearQrTimers]
  );

  const normalizedFormData = useMemo(
    () => ({
      name: formData.name?.trim() ?? '',
      email: formData.email?.trim().toLowerCase() ?? '',
      password: formData.password ?? '',
    }),
    [formData]
  );

  const isFormValid = useMemo(() => {
    return (
      normalizedFormData.name.length >= 2 &&
      EMAIL_REGEX.test(normalizedFormData.email) &&
      normalizedFormData.password.length >= 8
    );
  }, [normalizedFormData]);

  const handleChange = useCallback((e: React.ChangeEvent<HTMLInputElement>) => {
    const { name, value } = e.target;
    setError(null);
    setFormData((prev) => ({ ...prev, [name]: value }));
  }, []);

  const handleSubmit = useCallback(
    async (e: React.FormEvent) => {
      e.preventDefault();

      if (!isFormValid) {
        setError('Please enter a valid name, email, and a password with at least 8 characters.');
        return;
      }

      setIsLoading(true);
      setError(null);
      hasQrExpiredRef.current = false;
      currentQrValueRef.current = null;
      qrFirstRenderedAtRef.current = null;
      clearQrTimers();

      try {
        const response = await api.post<RegisterResponse>('/api/auth/register', normalizedFormData);

        if (response.status === 201 || response.status === 200) {
          const { sellerId, token } = response.data;
          authStorage.setSession(token, sellerId);
          void router.prefetch('/dashboard/products');
          setSuccessData(response.data);
        }
      } catch (err) {
        const axiosError = err as AxiosError<ProblemDetail>;
        const detail = axiosError.response?.data?.detail ?? 'An unexpected error occurred during registration.';
        setError(detail);
      } finally {
        setIsLoading(false);
      }
    },
    [clearQrTimers, isFormValid, normalizedFormData, router]
  );

  const handleContinueToDashboard = useCallback(() => {
    if (successData?.whatsappProvisioningStatus === 'READY') {
      router.push('/dashboard/products');
    }
  }, [router, successData?.whatsappProvisioningStatus]);

  const handleRetryOnboarding = useCallback(async () => {
    const sellerId = authStorage.getSellerId() ?? successData?.sellerId;

    if (!sellerId || isRetrying || hasQrExpiredRef.current) {
      return;
    }

    setIsRetrying(true);
    setError(null);

    try {
      const response = await api.post<WhatsAppOnboardingResponse>(
        `/api/whatsapp/onboarding/${sellerId}/retry`
      );
      if (!isMountedRef.current || hasQrExpiredRef.current) {
        return;
      }

      applyOnboardingState(response.data);

      if (response.data.status !== 'READY' && response.data.status !== 'FAILED') {
        void fetchOnboardingStatus(sellerId);
      }
    } catch (err) {
      const axiosError = err as AxiosError<ProblemDetail>;
      const detail = axiosError.response?.data?.detail ?? 'Unable to retry WhatsApp onboarding.';
      setSuccessData((current) => {
        if (!current) {
          return current;
        }
        return {
          ...current,
          registrationMessage: detail,
        };
      });
    } finally {
      setIsRetrying(false);
    }
  }, [applyOnboardingState, fetchOnboardingStatus, isRetrying, successData?.sellerId]);

  useEffect(() => {
    isMountedRef.current = true;
    return () => {
      isMountedRef.current = false;
      clearPolling();
      clearQrTimers();
    };
  }, [clearPolling, clearQrTimers]);

  useEffect(() => {
    const reason = new URLSearchParams(window.location.search).get('reason');
    if (reason === 'qr_expired') {
      setError('Your WhatsApp QR code has expired. Please register again.');
    }
  }, []);

  useEffect(() => {
    const sellerId = authStorage.getSellerId() ?? successData?.sellerId;
    const status = successData?.whatsappProvisioningStatus;

    if (!sellerId || hasQrExpiredRef.current) {
      clearPolling();
      return;
    }
    if (status === 'READY' || status === 'FAILED') {
      clearPolling();
      return;
    }

    const poll = async () => {
      try {
        await fetchOnboardingStatus(sellerId);
      } catch (_error) {
        // Keep polling; transient failures can recover on next tick.
      }
    };

    void poll();
    clearPolling();
    pollingIntervalRef.current = window.setInterval(() => {
      void poll();
    }, QR_POLL_INTERVAL_MS);

    return () => {
      clearPolling();
    };
  }, [
    clearPolling,
    fetchOnboardingStatus,
    successData?.sellerId,
    successData?.whatsappProvisioningStatus,
  ]);

  useEffect(() => {
    const qrCodeBase64 = successData?.qrCodeBase64;
    if (!qrCodeBase64 || hasQrExpiredRef.current) {
      return;
    }

    if (currentQrValueRef.current === qrCodeBase64) {
      return;
    }

    currentQrValueRef.current = qrCodeBase64;
    qrFirstRenderedAtRef.current = Date.now();
    setSecondsRemaining(QR_TTL_SECONDS);
    clearQrTimers();

    qrExpiryTimeoutRef.current = window.setTimeout(() => {
      handleQrExpired();
    }, QR_TTL_MS);

    countdownIntervalRef.current = window.setInterval(() => {
      const start = qrFirstRenderedAtRef.current;
      if (!start) {
        return;
      }
      const elapsed = Date.now() - start;
      const remaining = Math.max(0, QR_TTL_MS - elapsed);
      setSecondsRemaining(Math.ceil(remaining / 1000));
    }, 1000);
  }, [clearQrTimers, handleQrExpired, successData?.qrCodeBase64]);

  if (successData) {
    const canContinue = successData.whatsappProvisioningStatus === 'READY';
    const hasFailed = successData.whatsappProvisioningStatus === 'FAILED';

    return (
      <div className="relative min-h-screen overflow-hidden bg-slate-50 flex flex-col justify-center items-center p-4">
        <div className="absolute top-0 -left-4 w-72 h-72 bg-brand-300 rounded-full mix-blend-multiply filter blur-2xl opacity-70 animate-blob"></div>
        <div className="absolute top-0 -right-4 w-72 h-72 bg-brand-400 rounded-full mix-blend-multiply filter blur-2xl opacity-70 animate-blob animation-delay-2000"></div>
        <div className="absolute -bottom-8 left-20 w-72 h-72 bg-emerald-300 rounded-full mix-blend-multiply filter blur-2xl opacity-70 animate-blob animation-delay-4000"></div>

        <div className="relative w-full max-w-lg glass-panel p-10 text-center space-y-6 rounded-3xl animate-fade-in-up z-10">
          <div className="mx-auto flex items-center justify-center h-20 w-20 rounded-full bg-brand-100 mb-8 ring-8 ring-brand-50">
            {canContinue ? (
              <CheckCircle2 className="h-10 w-10 text-brand-600" />
            ) : (
              <Loader2 className="h-10 w-10 text-brand-600 animate-spin" />
            )}
          </div>

          <h2 className="text-3xl font-bold tracking-tight text-slate-900">Registration Successful!</h2>

          <p className="text-slate-600 leading-relaxed text-lg">
            Welcome aboard, <span className="font-semibold text-slate-900">{successData.name}</span>.
            {successData.qrCodeBase64
              ? ' Scan this QR code with your WhatsApp to activate your SmartTijara AI assistant.'
              : ` ${successData.registrationMessage}`}
          </p>

          <div className="flex justify-center py-6">
            <div className="relative p-4 bg-white rounded-2xl shadow-sm border border-slate-100 group hover:shadow-md transition-shadow duration-300">
              <div className="absolute -inset-0.5 bg-gradient-to-r from-brand-400 to-emerald-400 rounded-2xl blur opacity-30 group-hover:opacity-60 transition duration-1000 group-hover:duration-200"></div>
              {successData.qrCodeBase64 ? (
                <div className="relative">
                  <img
                    src={`data:image/png;base64,${successData.qrCodeBase64}`}
                    alt="WhatsApp QR Code"
                    className="relative w-64 h-64 object-contain rounded-xl bg-white"
                  />
                  {!canContinue && (
                    <div className="absolute left-1/2 bottom-2 -translate-x-1/2 rounded-full bg-black/75 px-3 py-1 text-xs font-medium text-white">
                      Expires in {secondsRemaining}s
                    </div>
                  )}
                </div>
              ) : (
                <div className="relative w-64 h-64 rounded-xl bg-white flex flex-col items-center justify-center gap-3 text-slate-600">
                  <Loader2 className="h-8 w-8 animate-spin text-brand-600" />
                  <p className="text-sm font-medium">Generating your QR code...</p>
                </div>
              )}
            </div>
          </div>

          {hasFailed && (
            <div>
              <p className="mb-3 text-sm text-red-700">{successData.registrationMessage}</p>
              <button
                onClick={handleRetryOnboarding}
                disabled={isRetrying}
                className="w-full rounded-xl border border-slate-300 bg-white py-3 px-4 text-slate-700 font-semibold hover:bg-slate-50 disabled:opacity-60 disabled:cursor-not-allowed inline-flex items-center justify-center"
              >
                {isRetrying ? (
                  <>
                    <Loader2 className="animate-spin -ml-1 mr-2 h-4 w-4" />
                    Retrying...
                  </>
                ) : (
                  <>
                    <RotateCcw className="mr-2 h-4 w-4" />
                    Retry WhatsApp setup
                  </>
                )}
              </button>
            </div>
          )}

          <div className="pt-4">
            <button
              onClick={handleContinueToDashboard}
              disabled={!canContinue}
              className="btn-brand w-full flex justify-center items-center group disabled:opacity-60 disabled:cursor-not-allowed"
            >
              Continue to Dashboard
              <ArrowRight className="ml-2 h-4 w-4 group-hover:translate-x-1 transition-transform" />
            </button>
          </div>
        </div>
      </div>
    );
  }

  return (
    <div className="relative min-h-screen bg-slate-50 flex flex-col justify-center py-12 sm:px-6 lg:px-8 overflow-hidden">
      <div className="absolute top-1/4 -left-10 w-96 h-96 bg-brand-300 rounded-full mix-blend-multiply filter blur-3xl opacity-50 animate-blob"></div>
      <div className="absolute top-1/3 right-0 w-96 h-96 bg-brand-400 rounded-full mix-blend-multiply filter blur-3xl opacity-50 animate-blob animation-delay-2000"></div>
      <div className="absolute -bottom-32 left-1/2 w-96 h-96 bg-emerald-200 rounded-full mix-blend-multiply filter blur-3xl opacity-50 animate-blob animation-delay-4000"></div>

      <div className="relative sm:mx-auto sm:w-full sm:max-w-md z-10 animate-fade-in-up">
        <div className="flex justify-center">
          <div className="h-16 w-16 bg-gradient-to-br from-brand-400 to-brand-600 rounded-2xl flex items-center justify-center shadow-lg shadow-brand-500/30 transform -rotate-6 hover:rotate-0 transition-transform duration-300">
            <Store className="h-8 w-8 text-white" />
          </div>
        </div>
        <h2 className="mt-8 text-center text-4xl font-extrabold tracking-tight text-slate-900">
          Create your store
        </h2>
        <p className="mt-3 text-center text-base text-slate-500">
          Start your SmartTijara journey today
        </p>
      </div>

      <div
        className="relative mt-10 sm:mx-auto sm:w-full sm:max-w-[480px] z-10 animate-fade-in-up"
        style={{ animationDelay: '0.1s' }}
      >
        <div className="glass-panel py-10 px-8 sm:rounded-3xl sm:px-12">
          {error && (
            <div
              className="mb-6 bg-red-50/80 backdrop-blur-sm border border-red-200 rounded-xl p-4 flex items-start animate-fade-in-up"
              role="alert"
              aria-live="polite"
            >
              <AlertCircle className="h-5 w-5 text-red-600 mt-0.5 mr-3 flex-shrink-0" />
              <p className="text-sm text-red-800 font-medium">{error}</p>
            </div>
          )}

          <form className="space-y-6" onSubmit={handleSubmit}>
            <div>
              <label htmlFor="name" className="block text-sm font-semibold text-slate-700 mb-2">
                Full Name
              </label>
              <div className="relative">
                <div className="absolute inset-y-0 left-4 z-10 flex items-center pointer-events-none">
                  <User className="h-5 w-5 text-slate-400" />
                </div>
                <input
                  id="name"
                  name="name"
                  type="text"
                  autoComplete="name"
                  required
                  minLength={2}
                  maxLength={80}
                  placeholder="John Doe"
                  value={formData.name}
                  onChange={handleChange}
                  className="input-premium"
                />
              </div>
            </div>

            <div>
              <label htmlFor="email" className="block text-sm font-semibold text-slate-700 mb-2">
                Email Address
              </label>
              <div className="relative">
                <div className="absolute inset-y-0 left-4 z-10 flex items-center pointer-events-none">
                  <Mail className="h-5 w-5 text-slate-400" />
                </div>
                <input
                  id="email"
                  name="email"
                  type="email"
                  inputMode="email"
                  autoComplete="email"
                  autoCapitalize="none"
                  autoCorrect="off"
                  spellCheck={false}
                  required
                  placeholder="you@example.com"
                  value={formData.email}
                  onChange={handleChange}
                  className="input-premium"
                />
              </div>
            </div>

            <div>
              <label htmlFor="password" className="block text-sm font-semibold text-slate-700 mb-2">
                Password
              </label>
              <div className="relative">
                <div className="absolute inset-y-0 left-4 z-10 flex items-center pointer-events-none">
                  <Lock className="h-5 w-5 text-slate-400" />
                </div>
                <input
                  id="password"
                  name="password"
                  type="password"
                  autoComplete="new-password"
                  minLength={8}
                  maxLength={128}
                  required
                  placeholder="••••••••"
                  value={formData.password}
                  onChange={handleChange}
                  className="input-premium"
                />
              </div>
              <p className="mt-2 text-xs text-slate-500">Use at least 8 characters for a stronger password.</p>
            </div>

            <div className="pt-2">
              <button
                type="submit"
                disabled={isLoading || !isFormValid}
                className="btn-brand w-full flex justify-center items-center"
              >
                {isLoading ? (
                  <>
                    <Loader2 className="animate-spin -ml-1 mr-2 h-5 w-5 text-white" />
                    Creating account...
                  </>
                ) : (
                  'Create account'
                )}
              </button>
            </div>
          </form>

          <div className="mt-8 text-center">
            <p className="text-sm text-slate-500">
              Already have an account?{' '}
              <Link href="/auth/login" className="font-semibold text-brand-600 hover:text-brand-500 transition-colors">
                Sign in
              </Link>
            </p>
          </div>
        </div>
      </div>
    </div>
  );
}
