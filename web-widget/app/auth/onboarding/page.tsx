'use client';

import { Suspense } from 'react';
import { useSearchParams } from 'next/navigation';
import {
  ONBOARDING_REASON_PARAM,
  resolveOnboardingBannerMessage,
} from '@/lib/api';
import { AlertCircle, CheckCircle2, Clock, Loader2, RotateCcw, ShieldCheck, Smartphone, Store } from 'lucide-react';
import { useWhatsAppOnboarding } from '@/hooks/useWhatsAppOnboarding';

const QR_EXPIRED_MESSAGE = 'Le code QR a expiré. Veuillez en générer un nouveau pour poursuivre la connexion.';
const SAFE_FAILURE_MESSAGE = "We couldn't set up WhatsApp right now. Please try again.";

function qrImageSrc(value: string) {
  return value.startsWith('data:image/') ? value : `data:image/png;base64,${value}`;
}

function OnboardingPageContent() {
  const searchParams = useSearchParams();
  const banner = resolveOnboardingBannerMessage(searchParams.get(ONBOARDING_REASON_PARAM));

  const { onboarding, isRetrying, retry, countdownSeconds } = useWhatsAppOnboarding({
    autoRedirect: true,
  });

  const connected = onboarding.status === 'CONNECTED';
  const expired = onboarding.status === 'EXPIRED';
  const failed = onboarding.status === 'FAILED';
  const showRetry = expired || failed;
  const isQrReady = onboarding.status === 'QR_READY' && Boolean(onboarding.qrCodeBase64);

  return <div className="relative flex min-h-screen items-center justify-center bg-slate-100 p-6 lg:p-12">
    <div className="w-full max-w-2xl rounded-lg border border-slate-200 bg-white p-8 text-center shadow-premium lg:p-12">
      {banner && <div className="mb-6 flex items-start rounded-lg border border-brand-200 bg-brand-50 p-4 text-left text-sm text-brand-900" role="status"><AlertCircle className="mr-3 mt-0.5 h-5 w-5 shrink-0" />{banner}</div>}
      <div className="mx-auto flex h-16 w-16 items-center justify-center rounded-lg border border-slate-200 bg-slate-50"><Store className="h-8 w-8 text-brand-700" /></div>
      <h1 className="mt-5 text-4xl font-bold text-slate-950">{connected ? 'WhatsApp connecté !' : 'Connectez votre WhatsApp'}</h1>
      <p className="mx-auto mt-3 max-w-md text-lg text-slate-500">{connected ? 'Redirection vers votre tableau de bord…' : 'Scannez le QR Code avec WhatsApp pour activer votre assistant.'}</p>

      {expired && <div className="mt-6 rounded-lg border border-amber-200 bg-amber-50 p-4 text-left text-sm font-medium text-amber-900" role="alert">{QR_EXPIRED_MESSAGE}</div>}
      <div className="mt-8 grid items-center gap-8 rounded-lg border border-slate-200 bg-slate-50 p-6 lg:grid-cols-2">
        <div className="space-y-5 text-left"><p className="flex items-center gap-3 text-sm font-semibold text-slate-950"><Smartphone className="h-5 w-5 text-emerald-700" /> Ouvrez WhatsApp sur votre téléphone</p><p className="flex items-center gap-3 text-sm font-semibold text-slate-950"><ShieldCheck className="h-5 w-5 text-brand-700" /> Appareils connectés → Connecter un appareil</p></div>
        <div className="flex justify-center">{isQrReady && onboarding.qrCodeBase64 ? (
          <div className="flex flex-col items-center">
            <div className="relative h-52 w-52 overflow-hidden rounded-lg border border-slate-200 bg-white p-3 shadow-sm">
              {/* eslint-disable-next-line @next/next/no-img-element */}
              <img src={qrImageSrc(onboarding.qrCodeBase64)} alt="Code QR WhatsApp" className="h-full w-full object-contain" />
            </div>
            <div className="mt-3 w-52 space-y-1.5">
              <div className="flex items-center justify-between text-xs font-semibold text-slate-600">
                <span className="flex items-center gap-1.5"><Clock className="h-3.5 w-3.5 animate-pulse text-brand-600" /> Expire dans</span>
                <span className={`font-mono font-bold ${countdownSeconds <= 10 ? 'text-red-600' : 'text-slate-900'}`}>
                  00:{String(countdownSeconds).padStart(2, '0')}
                </span>
              </div>
              <div className="h-1.5 w-full overflow-hidden rounded-full bg-slate-200">
                <div
                  className={`h-full transition-all duration-1000 ease-linear ${countdownSeconds <= 10 ? 'bg-red-500' : 'bg-brand-600'}`}
                  style={{ width: `${(countdownSeconds / 60) * 100}%` }}
                />
              </div>
            </div>
          </div>
        ) : <div className="flex h-52 w-52 flex-col items-center justify-center gap-3 rounded-lg border border-slate-200 bg-white text-slate-500">{showRetry ? <AlertCircle className="h-9 w-9 text-amber-600" /> : <Loader2 className="h-9 w-9 animate-spin text-brand-600" />}<span className="text-xs font-bold uppercase">{showRetry ? 'QR expiré' : 'Génération du QR…'}</span></div>}</div>
      </div>
      {showRetry && <div className="mt-6 space-y-4"><p className="text-sm text-red-700">{onboarding.errorMessage ?? SAFE_FAILURE_MESSAGE}</p><button type="button" onClick={retry} disabled={isRetrying} className="btn-brand flex w-full items-center justify-center gap-2 py-4 disabled:opacity-60">{isRetrying ? <><Loader2 className="h-5 w-5 animate-spin" /> Régénération du QR Code…</> : <><RotateCcw className="h-5 w-5" /> Générer un nouveau QR Code</>}</button></div>}
      {connected && <CheckCircle2 className="mx-auto mt-6 h-10 w-10 text-emerald-600" />}
    </div>
  </div>;
}

export default function WhatsAppOnboardingPage() {
  return <Suspense fallback={<div className="flex min-h-screen items-center justify-center bg-slate-100"><Loader2 className="h-8 w-8 animate-spin text-brand-600" /></div>}><OnboardingPageContent /></Suspense>;
}
