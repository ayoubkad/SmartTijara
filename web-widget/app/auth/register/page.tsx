'use client';

import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import api, {
  authStorage,
  extractErrorMessage,
  ProblemDetail,
  RegisterRequest,
  RegisterResponse,
  WhatsAppOnboardingResponse,
} from '@/lib/api';
import { normalizePhone } from '@/lib/phone';
import { AxiosError } from 'axios';
import {
  AlertCircle,
  ArrowRight,
  CheckCircle2,
  Loader2,
  Lock,
  Mail,
  Phone,
  RotateCcw,
  User,
} from 'lucide-react';
import { useRouter } from 'next/navigation';
import Link from 'next/link';
import AuthShell from '../_components/auth-shell';

const EMAIL_REGEX = /^[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}$/;
const QR_POLL_INTERVAL_MS = 3000;
const QR_TTL_MS = 60_000;

export default function RegisterPage() {
  const router = useRouter();

  const pollingIntervalRef = useRef<number | null>(null);
  const qrExpiryTimeoutRef = useRef<number | null>(null);
  const qrFirstRenderedAtRef = useRef<number | null>(null);
  const currentQrValueRef = useRef<string | null>(null);
  const hasQrExpiredRef = useRef<boolean>(false);
  const isMountedRef = useRef<boolean>(false);

  const [formData, setFormData] = useState<RegisterRequest>({
    name: '',
    email: '',
    password: '',
    personalPhone: '',
  });
  const [isLoading, setIsLoading] = useState<boolean>(false);
  const [isRetrying, setIsRetrying] = useState<boolean>(false);
  const [error, setError] = useState<string | null>(null);
  const [successData, setSuccessData] = useState<RegisterResponse | null>(null);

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
  }, []);

  const handleQrExpired = useCallback(() => {
    if (hasQrExpiredRef.current) {
      return;
    }

    hasQrExpiredRef.current = true;
    clearPolling();
    clearQrTimers();

    setSuccessData((current) => {
      if (!current) return current;
      return {
        ...current,
        whatsappProvisioningStatus: 'FAILED',
        registrationMessage: 'Your WhatsApp QR code has expired. Please retry.',
      };
    });
  }, [clearPolling, clearQrTimers]);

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
      personalPhone: normalizePhone(formData.personalPhone?.trim() ?? ''),
    }),
    [formData]
  );

  const isFormValid = useMemo(() => {
    return (
      normalizedFormData.name.length >= 2 &&
      EMAIL_REGEX.test(normalizedFormData.email) &&
      normalizedFormData.password.length >= 8 &&
      normalizedFormData.personalPhone.length >= 5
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
          const { sellerId, token, name } = response.data;
          authStorage.setSession(token, sellerId, name);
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

    if (!sellerId || isRetrying) {
      return;
    }

    hasQrExpiredRef.current = false;
    currentQrValueRef.current = null;
    setIsRetrying(true);
    setError(null);
    setSuccessData((current) => {
      if (!current) return current;
      return {
        ...current,
        whatsappProvisioningStatus: 'PENDING',
        qrCodeBase64: null,
      };
    });

    try {
      const response = await api.post<WhatsAppOnboardingResponse>(
        `/api/whatsapp/onboarding/${sellerId}/retry`
      );
      if (!isMountedRef.current) {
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
          whatsappProvisioningStatus: 'FAILED',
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
    const token = authStorage.getToken();
    const status = successData?.whatsappProvisioningStatus;

    if (!sellerId || !token || hasQrExpiredRef.current) {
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
    clearQrTimers();

    qrExpiryTimeoutRef.current = window.setTimeout(() => {
      handleQrExpired();
    }, QR_TTL_MS);
  }, [clearQrTimers, handleQrExpired, successData?.qrCodeBase64]);

  if (successData) {
    const canContinue = successData.whatsappProvisioningStatus === 'READY';
    const hasFailed = successData.whatsappProvisioningStatus === 'FAILED';

    return (
      <div className="relative flex min-h-screen flex-col items-center justify-center overflow-hidden bg-slate-100 p-6 lg:p-12">
        <div className="animate-fade-in-up relative z-10 w-full max-w-xl overflow-hidden rounded-lg border border-slate-200 bg-white p-8 text-center shadow-premium lg:p-12">
          <div className="absolute left-0 top-0 h-1 w-full bg-slate-950" />
          
          <div className="mx-auto flex h-20 w-20 items-center justify-center rounded-lg border border-slate-200 bg-slate-50">
            {canContinue ? (
              <CheckCircle2 className="h-11 w-11 text-emerald-600" />
            ) : hasFailed ? (
              <AlertCircle className="h-11 w-11 text-red-600" />
            ) : (
              <Loader2 className="h-11 w-11 animate-spin text-brand-600" />
            )}
          </div>

          <div className="mt-8 space-y-2">
            <h2 className="text-4xl font-bold text-slate-950">Registration Successful</h2>
            <p className="text-lg text-slate-500">
              Welcome aboard, <span className="font-semibold text-slate-950">{successData.name}</span>.
            </p>
          </div>

          <p className="mx-auto mt-4 max-w-md leading-relaxed text-slate-600">
            {successData.qrCodeBase64
              ? 'Scan this QR code with your WhatsApp to activate your SmartTijara&apos;s AI assistant and start selling.'
              : ` ${successData.registrationMessage}`}
          </p>

          <div className="flex justify-center py-6">
            <div className="relative rounded-lg border border-slate-200 bg-white p-4 shadow-sm">
              {successData.qrCodeBase64 ? (
                <div className="relative">
                  {/* eslint-disable-next-line @next/next/no-img-element */}
                  <img
                    src={`data:image/png;base64,${successData.qrCodeBase64}`}
                    alt="WhatsApp QR Code"
                    className="relative h-64 w-64 rounded-lg object-contain"
                  />
                </div>
              ) : (
                <div className="relative flex h-64 w-64 flex-col items-center justify-center gap-4 rounded-lg bg-slate-50 text-slate-500">
                  <Loader2 className="h-9 w-9 animate-spin text-brand-600" />
                  <p className="text-sm font-bold uppercase">Generating QR...</p>
                </div>
              )}
            </div>
          </div>

          {hasFailed && (
            <div className="space-y-4 animate-fade-in-up">
              <div className="rounded-lg border border-red-200 bg-red-50 p-4 text-sm text-red-700">
                {successData.registrationMessage}
              </div>
              <button
                onClick={handleRetryOnboarding}
                disabled={isRetrying}
                className="btn-premium w-full"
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

          <div className="pt-6">
            <button
              onClick={handleContinueToDashboard}
              disabled={!canContinue}
              className="btn-brand flex w-full items-center justify-center py-4 text-lg disabled:cursor-not-allowed disabled:opacity-40"
            >
              Continue to Dashboard
              <ArrowRight className="ml-2 h-5 w-5 group-hover:translate-x-1 transition-transform" />
            </button>
          </div>
        </div>
      </div>
    );
  }

  return (
    <AuthShell
      mode="register"
      title="Create account"
      subtitle="Join the future of WhatsApp commerce with a store built for growth."
    >
      {error && (
        <div className="mb-6 flex items-start rounded-lg border border-red-200 bg-red-50 p-4" role="alert">
          <AlertCircle className="mr-3 mt-0.5 h-5 w-5 flex-shrink-0 text-red-500" />
          <p className="text-sm font-medium text-red-700">{error}</p>
        </div>
      )}

      <form className="space-y-5" onSubmit={handleSubmit}>
        <div className="space-y-2">
          <label htmlFor="name" className="block text-sm font-semibold text-foreground">
            Full Name
          </label>
          <div className="group relative">
            <div className="pointer-events-none absolute inset-y-0 left-0 flex items-center pl-4 transition-colors group-focus-within:text-primary">
              <User className="h-5 w-5 text-muted-foreground" />
            </div>
            <input
              id="name"
              name="name"
              type="text"
              required
              placeholder="John Doe"
              value={formData.name}
              onChange={handleChange}
              className="input-premium pl-12"
            />
          </div>
        </div>

        <div className="space-y-2">
          <label htmlFor="email" className="block text-sm font-semibold text-foreground">
            Email Address
          </label>
          <div className="group relative">
            <div className="pointer-events-none absolute inset-y-0 left-0 flex items-center pl-4 transition-colors group-focus-within:text-primary">
              <Mail className="h-5 w-5 text-muted-foreground" />
            </div>
            <input
              id="email"
              name="email"
              type="email"
              required
              placeholder="name@company.com"
              value={formData.email}
              onChange={handleChange}
              className="input-premium pl-12"
            />
          </div>
        </div>

        <div className="space-y-2">
          <label htmlFor="personalPhone" className="block text-sm font-semibold text-foreground">
            Personal Phone
          </label>
          <div className="group relative">
            <div className="pointer-events-none absolute inset-y-0 left-0 flex items-center pl-4 transition-colors group-focus-within:text-primary">
              <Phone className="h-5 w-5 text-muted-foreground" />
            </div>
            <input
              id="personalPhone"
              name="personalPhone"
              type="tel"
              required
              placeholder="+212600000000"
              value={formData.personalPhone}
              onChange={handleChange}
              className="input-premium pl-12"
            />
          </div>
        </div>

        <div className="space-y-2">
          <label htmlFor="password" className="block text-sm font-semibold text-foreground">
            Password
          </label>
          <div className="group relative">
            <div className="pointer-events-none absolute inset-y-0 left-0 flex items-center pl-4 transition-colors group-focus-within:text-primary">
              <Lock className="h-5 w-5 text-muted-foreground" />
            </div>
            <input
              id="password"
              name="password"
              type="password"
              required
              placeholder="••••••••"
              value={formData.password}
              onChange={handleChange}
              className="input-premium pl-12"
            />
          </div>
          <p className="pt-1 text-[10px] font-bold uppercase tracking-[0.14em] text-muted-foreground">
            Min. 8 characters
          </p>
        </div>

        <button
          type="submit"
          disabled={isLoading || !isFormValid}
          className="btn-brand group flex w-full items-center justify-center py-4 text-base"
        >
          {isLoading ? (
            <>
              <Loader2 className="-ml-1 mr-2 h-5 w-5 animate-spin text-white" />
              Creating account...
            </>
          ) : (
            <>
              Get started
              <ArrowRight className="ml-2 h-5 w-5 transition-transform group-hover:translate-x-1" />
            </>
          )}
        </button>
      </form>

      <div className="mt-8 border-t border-border pt-6 text-center">
        <p className="text-sm text-muted-foreground">
          Already have an account?{' '}
          <Link href="/auth/login" className="font-bold text-primary transition-colors hover:text-brand-700">
            Sign in
          </Link>
        </p>
      </div>
    </AuthShell>
  );
}
