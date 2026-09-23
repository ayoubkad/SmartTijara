'use client';

import { Suspense } from 'react';
import { useSearchParams } from 'next/navigation';
import {
  ONBOARDING_REASON_PARAM,
  resolveOnboardingBannerMessage,
} from '@/lib/api';
import { AlertCircle, CheckCircle2, Loader2, RotateCcw, ShieldCheck, Smartphone, Store } from 'lucide-react';
import { useWhatsAppOnboarding } from '@/hooks/useWhatsAppOnboarding';

const QR_EXPIRED_MESSAGE = 'Le code QR a expiré. Veuillez en générer un nouveau pour poursuivre la connexion.';
const SAFE_FAILURE_MESSAGE = 'Impossible de configurer WhatsApp pour le moment. Veuillez réessayer.';

function qrImageSrc(value: string) {
  return value.startsWith('data:image/') ? value : `data:image/png;base64,${value}`;
}

function OnboardingPageContent() {
  const searchParams = useSearchParams();
  const banner = resolveOnboardingBannerMessage(searchParams.get(ONBOARDING_REASON_PARAM));

  const { onboarding, isRetrying, retry } = useWhatsAppOnboarding({
    autoRedirect: true,
  });

  const connected = onboarding.status === 'CONNECTED';
  const expired = onboarding.status === 'EXPIRED';
  const failed = onboarding.status === 'FAILED';
  const showRetry = expired || failed;
  const isQrReady = onboarding.status === 'QR_READY' && Boolean(onboarding.qrCodeBase64);
  const warningMessage = expired ? QR_EXPIRED_MESSAGE : failed ? SAFE_FAILURE_MESSAGE : null;

  return (
    <div className="relative flex min-h-screen items-center justify-center bg-fond p-6 lg:p-12">
      <main className="w-full max-w-2xl rounded-lg border border-bordure bg-surface p-8 text-center shadow-premium lg:p-10">
        {banner && (
          <div className="mb-5 flex items-start rounded-lg border border-ai/20 bg-ai/10 p-3 text-left text-sm text-foreground" role="status">
            <AlertCircle className="mr-3 mt-0.5 h-5 w-5 shrink-0 text-ai" aria-hidden="true" />
            {banner}
          </div>
        )}
        <div className="mx-auto flex h-14 w-14 items-center justify-center rounded-lg border border-bordure bg-fond">
          <Store className="h-7 w-7 text-primaire" aria-hidden="true" />
        </div>
        <h1 className="mt-4 text-3xl font-bold text-encre">
          {connected ? 'WhatsApp connecté !' : 'Connectez votre WhatsApp'}
        </h1>
        <p className="mx-auto mt-2 max-w-md text-base text-muet">
          {connected ? 'Redirection vers votre tableau de bord…' : 'Scannez le code QR avec WhatsApp pour activer votre assistant.'}
        </p>

        <div className="mt-6 grid items-center gap-6 border-t border-bordure pt-6 lg:grid-cols-2">
          <div className="space-y-4 text-left">
            <p className="flex items-center gap-3 text-sm font-semibold text-encre">
              <Smartphone className="h-5 w-5 text-succes" aria-hidden="true" />
              Ouvrez WhatsApp sur votre téléphone
            </p>
            <p className="flex items-center gap-3 text-sm font-semibold text-encre">
              <ShieldCheck className="h-5 w-5 text-primaire" aria-hidden="true" />
              Appareils connectés → Connecter un appareil
            </p>
          </div>
          <div className="flex justify-center">
            {isQrReady && onboarding.qrCodeBase64 ? (
              <div className="relative h-52 w-52 overflow-hidden rounded-lg border border-bordure bg-surface p-3">
                {/* eslint-disable-next-line @next/next/no-img-element */}
                <img src={qrImageSrc(onboarding.qrCodeBase64)} alt="Code QR WhatsApp" className="h-full w-full object-contain" />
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
                  {connected ? 'Connexion confirmée' : showRetry ? 'QR non disponible' : 'Génération du QR…'}
                </span>
              </div>
            )}
          </div>
        </div>
        {warningMessage && (
          <div className="mt-5 flex items-start rounded-lg border border-warning/40 bg-warning/10 p-3 text-left text-sm font-medium text-warning-foreground" role="alert">
            <AlertCircle className="mr-3 mt-0.5 h-5 w-5 shrink-0" aria-hidden="true" />
            {warningMessage}
          </div>
        )}
        {showRetry && (
          <button type="button" onClick={retry} disabled={isRetrying} className="btn-brand mt-4 flex w-full items-center justify-center gap-2 py-3 disabled:opacity-60">
            {isRetrying ? (
              <><Loader2 className="h-5 w-5 animate-spin" aria-hidden="true" /> Régénération du code QR…</>
            ) : (
              <><RotateCcw className="h-5 w-5" aria-hidden="true" /> Générer un nouveau code QR</>
            )}
          </button>
        )}
      </main>
    </div>
  );
}

export default function WhatsAppOnboardingPage() {
  return <Suspense fallback={<div className="flex min-h-screen items-center justify-center bg-fond"><Loader2 className="h-8 w-8 animate-spin text-primaire" aria-label="Chargement" /></div>}><OnboardingPageContent /></Suspense>;
}
