'use client';

import { useI18n } from '@/lib/i18n';

import { Suspense } from 'react';
import LanguageSelector from '@/components/LanguageSelector';
import { useSearchParams } from 'next/navigation';
import {
  ONBOARDING_REASON_PARAM,
  resolveOnboardingBannerMessage,
} from '@/lib/api';
import { AlertCircle, CheckCircle2, Loader2, RotateCcw, ShieldCheck, Smartphone, Store } from 'lucide-react';
import { useWhatsAppOnboarding } from '@/hooks/useWhatsAppOnboarding';

const QR_EXPIRED_MESSAGE = 'integrations.qr.expired';
const SAFE_FAILURE_MESSAGE = 'integrations.whatsapp.setupFailed';

function qrImageSrc(value: string) {
  return value.startsWith('data:image/') ? value : `data:image/png;base64,${value}`;
}

function OnboardingPageContent() {
  const { t: translate } = useI18n();
  const searchParams = useSearchParams();
  const banner = resolveOnboardingBannerMessage(searchParams.get(ONBOARDING_REASON_PARAM), translate);

  const { onboarding, isRetrying, retry } = useWhatsAppOnboarding({
    autoRedirect: true,
  });

  const connected = onboarding.status === 'CONNECTED';
  const expired = onboarding.status === 'EXPIRED';
  const failed = onboarding.status === 'FAILED';
  const showRetry = expired || failed;
  const isQrReady = onboarding.status === 'QR_READY' && Boolean(onboarding.qrCodeBase64);
  const warningMessage = expired ? translate(QR_EXPIRED_MESSAGE) : failed ? translate(SAFE_FAILURE_MESSAGE) : null;

  return (
    <div className="relative flex min-h-screen items-center justify-center bg-fond p-6 lg:p-12">
      <div className="absolute top-4 end-4"><LanguageSelector /></div>
      <main className="w-full max-w-2xl rounded-lg border border-bordure bg-surface p-8 text-center shadow-premium lg:p-10">
        {banner && (
          <div className="mb-5 flex items-start rounded-lg border border-ai/20 bg-ai/10 p-3 text-start text-sm text-foreground" role="status">
            <AlertCircle className="me-3 mt-0.5 h-5 w-5 shrink-0 text-ai" aria-hidden="true" />
            {banner}
          </div>
        )}
        <div className="mx-auto flex h-14 w-14 items-center justify-center rounded-lg border border-bordure bg-fond">
          <Store className="h-7 w-7 text-primaire" aria-hidden="true" />
        </div>
        <h1 className="mt-4 text-3xl font-bold text-encre">
          {connected ? translate('integrations.whatsapp.connectedExclamation') : translate('integrations.whatsapp.connect')}
        </h1>
        <p className="mx-auto mt-2 max-w-md text-base text-muet">
          {connected ? translate('integrations.dashboardRedirect') : translate('integrations.qr.scanAssistant')}
        </p>

        <div className="mt-6 grid items-center gap-6 border-t border-bordure pt-6 lg:grid-cols-2">
          <div className="space-y-4 text-start">
            <p className="flex items-center gap-3 text-sm font-semibold text-encre">
              <Smartphone className="h-5 w-5 text-succes" aria-hidden="true" />
              {translate('integrations.whatsapp.open')}</p>
            <p className="flex items-center gap-3 text-sm font-semibold text-encre">
              <ShieldCheck className="h-5 w-5 text-primaire" aria-hidden="true" />
              {translate('integrations.whatsapp.devicePath')}</p>
          </div>
          <div className="flex justify-center">
            {isQrReady && onboarding.qrCodeBase64 ? (
              <div className="relative h-52 w-52 overflow-hidden rounded-lg border border-bordure bg-surface p-3">
                {/* eslint-disable-next-line @next/next/no-img-element */}
                <img src={qrImageSrc(onboarding.qrCodeBase64)} alt={translate('integrations.qr.whatsappAlt')} className="h-full w-full object-contain" />
              </div>
            ) : (
              <div className="flex h-52 w-52 flex-col items-center justify-center gap-3 rounded-lg border border-dashed border-bordure bg-fond text-muet">
                {connected ? (
                  <CheckCircle2 className="h-9 w-9 text-succes" aria-hidden="true" />
                ) : showRetry ? (
                  <ShieldCheck className="h-9 w-9 text-muet" aria-hidden="true" />
                ) : (
                  <Loader2 className="h-9 w-9 animate-spin text-primaire" aria-hidden="true" />
                )}
                <span className="text-xs font-semibold uppercase">
                  {connected ? translate('integrations.connectionConfirmed') : showRetry ? translate('integrations.qr.notAvailable') : translate('integrations.qr.generating')}
                </span>
              </div>
            )}
          </div>
        </div>
        {warningMessage && (
          <div className="mt-5 flex items-start rounded-lg border border-warning/40 bg-warning/10 p-3 text-start text-sm font-medium text-warning-foreground" role="alert">
            <AlertCircle className="me-3 mt-0.5 h-5 w-5 shrink-0" aria-hidden="true" />
            {warningMessage}
          </div>
        )}
        {showRetry && (
          <button type="button" onClick={retry} disabled={isRetrying} className="btn-brand mt-4 flex w-full items-center justify-center gap-2 py-3 disabled:opacity-60">
            {isRetrying ? (
              <><Loader2 className="h-5 w-5 animate-spin" aria-hidden="true" /> {translate('integrations.qr.regenerating')}</>
            ) : (
              <><RotateCcw className="h-5 w-5" aria-hidden="true" /> {translate('integrations.qr.generate')}</>
            )}
          </button>
        )}
      </main>
    </div>
  );
}

export default function WhatsAppOnboardingPage() {
  const { t: translate } = useI18n();
  return <Suspense fallback={<div className="flex min-h-screen items-center justify-center bg-fond"><Loader2 className="h-8 w-8 animate-spin text-primaire" aria-label={translate('integrations.loading')} /></div>}><OnboardingPageContent /></Suspense>;
}
