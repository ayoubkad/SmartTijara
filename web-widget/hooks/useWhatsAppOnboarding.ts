'use client';

import { useCallback, useEffect, useRef, useState } from 'react';
import { useRouter } from 'next/navigation';
import api, { authStorage, restoreAuthenticatedSession, WhatsAppOnboardingResponse } from '@/lib/api';
import { toastSuccess } from '@/lib/appToast';

const REGULAR_POLL_INTERVAL_MS = 1_500;
const MAX_CONSECUTIVE_FAILURES = 5;
const QR_LIFETIME_SECONDS = 60;
const QR_EXPIRED_MESSAGE = 'Le code QR a expiré. Veuillez en générer un nouveau pour poursuivre la connexion.';

interface UseWhatsAppOnboardingOptions {
  autoRedirect?: boolean;
  onConnected?: () => void;
}

export function useWhatsAppOnboarding(options?: UseWhatsAppOnboardingOptions) {
  const { autoRedirect = true, onConnected } = options ?? {};
  const router = useRouter();

  const [onboarding, setOnboarding] = useState<WhatsAppOnboardingResponse>({
    status: 'INITIALIZING',
    qrCodeBase64: null,
    errorMessage: null,
  });
  const [isRetrying, setIsRetrying] = useState(false);
  const [countdownSeconds, setCountdownSeconds] = useState<number>(QR_LIFETIME_SECONDS);

  const pollingTimerRef = useRef<number | null>(null);
  const countdownTimerRef = useRef<number | null>(null);
  const abortControllerRef = useRef<AbortController | null>(null);
  const qrReceivedAtRef = useRef<number | null>(null);

  const isMountedRef = useRef(false);
  const hasRedirectedRef = useRef(false);
  const consecutiveFailuresRef = useRef(0);

  const clearPolling = useCallback(() => {
    if (pollingTimerRef.current !== null) {
      window.clearInterval(pollingTimerRef.current);
      pollingTimerRef.current = null;
    }
    abortControllerRef.current?.abort();
    abortControllerRef.current = null;
  }, []);

  const clearCountdown = useCallback(() => {
    if (countdownTimerRef.current !== null) {
      window.clearInterval(countdownTimerRef.current);
      countdownTimerRef.current = null;
    }
  }, []);

  const completeConnection = useCallback(() => {
    if (hasRedirectedRef.current) return;
    hasRedirectedRef.current = true;
    clearPolling();
    clearCountdown();
    onConnected?.();
    if (autoRedirect) {
      toastSuccess('WhatsApp connecté avec succès !');
      router.push('/dashboard');
    }
  }, [autoRedirect, clearCountdown, clearPolling, onConnected, router]);

  const expireQrInUi = useCallback(() => {
    clearPolling();
    clearCountdown();
    setOnboarding({
      status: 'EXPIRED',
      qrCodeBase64: null,
      errorMessage: QR_EXPIRED_MESSAGE,
    });
  }, [clearCountdown, clearPolling]);

  const fetchStatus = useCallback(async (): Promise<WhatsAppOnboardingResponse | null> => {
    abortControllerRef.current?.abort();
    const controller = new AbortController();
    abortControllerRef.current = controller;

    try {
      const sellerId = authStorage.getSellerId()
        ?? (await restoreAuthenticatedSession()).sellerId;
      if (!isMountedRef.current || controller.signal.aborted) return null;
      const { data } = await api.get<WhatsAppOnboardingResponse>(
        `/api/whatsapp/onboarding/${sellerId}`,
        { signal: controller.signal },
      );
      if (!isMountedRef.current || controller.signal.aborted) return null;

      consecutiveFailuresRef.current = 0;
      setOnboarding((prev) => {
        // Track fresh QR timestamp when new Base64 payload arrives
        if (data.status === 'QR_READY' && data.qrCodeBase64 && data.qrCodeBase64 !== prev.qrCodeBase64) {
          qrReceivedAtRef.current = Date.now();
          setCountdownSeconds(QR_LIFETIME_SECONDS);
        }
        return {
          ...data,
          qrCodeBase64: data.status === 'QR_READY' ? data.qrCodeBase64 : prev.qrCodeBase64,
        };
      });

      if (data.status === 'CONNECTED') {
        completeConnection();
      } else if (data.status === 'EXPIRED') {
        expireQrInUi();
      } else if (data.status === 'FAILED') {
        clearPolling();
        clearCountdown();
      }

      return data;
    } catch {
      if (!isMountedRef.current || controller.signal.aborted) return null;
      if (document.visibilityState !== 'visible') return null;

      consecutiveFailuresRef.current += 1;
      if (consecutiveFailuresRef.current >= MAX_CONSECUTIVE_FAILURES) {
        expireQrInUi();
      }
      return null;
    }
  }, [clearCountdown, clearPolling, completeConnection, expireQrInUi]);

  // 1-Second Countdown Timer Effect when status is QR_READY
  useEffect(() => {
    if (onboarding.status !== 'QR_READY') {
      clearCountdown();
      return;
    }

    if (qrReceivedAtRef.current === null) {
      qrReceivedAtRef.current = Date.now();
    }

    clearCountdown();
    countdownTimerRef.current = window.setInterval(() => {
      if (!isMountedRef.current || document.visibilityState !== 'visible') return;

      const elapsedSeconds = Math.floor((Date.now() - (qrReceivedAtRef.current ?? Date.now())) / 1000);
      const remaining = Math.max(0, QR_LIFETIME_SECONDS - elapsedSeconds);
      setCountdownSeconds(remaining);

      if (remaining === 0) {
        expireQrInUi();
      }
    }, 1000);

    return clearCountdown;
  }, [clearCountdown, expireQrInUi, onboarding.status]);

  // Handle visibilitychange event: hard-reset counters and poll instantly when tab becomes visible
  useEffect(() => {
    const handleVisibilityChange = async () => {
      if (document.visibilityState === 'visible' && isMountedRef.current && !hasRedirectedRef.current) {
        if (onboarding.status === 'EXPIRED') return;
        consecutiveFailuresRef.current = 0;
        if (onboarding.status === 'QR_READY' && qrReceivedAtRef.current !== null) {
          const elapsedSeconds = Math.floor((Date.now() - qrReceivedAtRef.current) / 1000);
          setCountdownSeconds(Math.max(0, QR_LIFETIME_SECONDS - elapsedSeconds));
        }
        const freshData = await fetchStatus();
        if (freshData?.status === 'CONNECTED') {
          completeConnection();
        }
      }
    };
    document.addEventListener('visibilitychange', handleVisibilityChange);
    return () => {
      document.removeEventListener('visibilitychange', handleVisibilityChange);
    };
  }, [completeConnection, fetchStatus, onboarding.status]);

  // Poll only while a usable QR is being initialized or displayed. Expiration
  // is terminal until the merchant explicitly requests a new QR code.
  useEffect(() => {
    if (onboarding.status === 'CONNECTED'
      || onboarding.status === 'FAILED'
      || onboarding.status === 'EXPIRED') {
      clearPolling();
      return;
    }

    clearPolling();
    void fetchStatus();

    const poll = async () => {
      if (document.visibilityState !== 'visible') return;
      await fetchStatus();
    };

    pollingTimerRef.current = window.setInterval(() => void poll(), REGULAR_POLL_INTERVAL_MS);

    return clearPolling;
  }, [clearPolling, fetchStatus, onboarding.status]);

  const retry = useCallback(async () => {
    const sellerId = authStorage.getSellerId();
    if (!sellerId || isRetrying) return;

    setIsRetrying(true);
    consecutiveFailuresRef.current = 0;
    qrReceivedAtRef.current = null;
    setCountdownSeconds(QR_LIFETIME_SECONDS);

    // 1. Fast pre-check: see if already connected
    const currentData = await fetchStatus();
    if (currentData?.status === 'CONNECTED') {
      setIsRetrying(false);
      return;
    }

    setOnboarding({
      status: 'INITIALIZING',
      qrCodeBase64: null,
      errorMessage: null,
    });

    try {
      const { data } = await api.post<WhatsAppOnboardingResponse>(
        `/api/whatsapp/onboarding/${sellerId}/retry`,
      );
      if (!isMountedRef.current) return;
      qrReceivedAtRef.current = Date.now();
      setCountdownSeconds(QR_LIFETIME_SECONDS);
      setOnboarding(data);
      if (data.status === 'CONNECTED') {
        completeConnection();
      }
    } catch {
      setOnboarding({
        status: 'FAILED',
        qrCodeBase64: null,
        errorMessage: 'Impossible de régénérer le QR Code pour le moment. Veuillez réessayer.',
      });
    } finally {
      setIsRetrying(false);
    }
  }, [completeConnection, fetchStatus, isRetrying]);

  useEffect(() => {
    isMountedRef.current = true;
    return () => {
      isMountedRef.current = false;
      clearPolling();
      clearCountdown();
    };
  }, [clearCountdown, clearPolling]);

  return {
    onboarding,
    setOnboarding,
    isRetrying,
    retry,
    checkStatus: fetchStatus,
    countdownSeconds,
  };
}
