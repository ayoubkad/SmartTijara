'use client';

import { AlertCircle, CheckCircle2, Clock, Loader2, RotateCcw, Smartphone } from 'lucide-react';
import { useWhatsAppOnboarding } from '@/hooks/useWhatsAppOnboarding';

const QR_EXPIRED_MESSAGE = 'Le code QR a expiré. Veuillez en générer un nouveau pour poursuivre la connexion.';

function qrImageSrc(qrCode: string) {
  return qrCode.startsWith('data:image/') ? qrCode : `data:image/png;base64,${qrCode}`;
}

export function WhatsAppConnexionCard() {
  const { onboarding, isRetrying, retry, countdownSeconds } = useWhatsAppOnboarding({
    autoRedirect: false,
  });

  const connected = onboarding.status === 'CONNECTED';
  const expired = onboarding.status === 'EXPIRED';
  const failed = onboarding.status === 'FAILED';
  const needsRetry = expired || failed;
  const isQrReady = onboarding.status === 'QR_READY' && Boolean(onboarding.qrCodeBase64);

  return <div className={`rounded-3xl border p-8 shadow-sm ${connected ? 'border-emerald-200 bg-emerald-50/70' : needsRetry ? 'border-amber-200 bg-amber-50/60' : 'border-slate-200 bg-white'}`}>
    <div className="flex flex-col items-center text-center">
      <div className="flex h-12 w-12 items-center justify-center rounded-2xl bg-white text-brand-600 shadow-sm">{connected ? <CheckCircle2 className="h-6 w-6 text-emerald-600" /> : needsRetry ? <AlertCircle className="h-6 w-6 text-amber-600" /> : <Smartphone className="h-6 w-6" />}</div>
      <h3 className="mt-4 text-lg font-bold text-slate-950">{connected ? 'WhatsApp connecté' : 'Connexion WhatsApp'}</h3>
      <p className="mt-2 text-sm text-slate-600">{connected ? 'Votre assistant peut maintenant traiter les conversations.' : isQrReady ? 'Scannez le QR Code depuis WhatsApp > Appareils connectés.' : needsRetry ? onboarding.errorMessage ?? QR_EXPIRED_MESSAGE : 'Génération du QR Code…'}</p>
      {expired && <div className="mt-4 w-full rounded-xl border border-amber-200 bg-amber-50 p-3 text-left text-sm font-medium text-amber-900" role="alert">{QR_EXPIRED_MESSAGE}</div>}

      {!connected && (
        <div className="mt-6 flex flex-col items-center">
          {isQrReady && onboarding.qrCodeBase64 ? (
            <div className="flex flex-col items-center">
              <div className="relative h-52 w-52 overflow-hidden rounded-xl border border-slate-200 bg-white p-3 shadow-sm">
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
          ) : (
            <div className="flex h-52 w-52 flex-col items-center justify-center gap-3 rounded-xl border border-slate-200 bg-slate-50 text-slate-500">
              {needsRetry ? (
                <div className="flex flex-col items-center p-4 text-center">
                  <AlertCircle className="h-8 w-8 text-amber-600" />
                  <span className="mt-2 text-xs font-bold uppercase tracking-wider text-amber-950">Code QR expiré</span>
                  <span className="mt-1 text-[11px] text-amber-800">Le délai de 60s a expiré.</span>
                </div>
              ) : (
                <>
                  <Loader2 className="h-8 w-8 animate-spin text-brand-600" />
                  <span className="text-xs font-bold uppercase">Génération du QR…</span>
                </>
              )}
            </div>
          )}
        </div>
      )}

      {needsRetry && (
        <button type="button" onClick={retry} disabled={isRetrying} className="btn-brand mt-6 flex items-center gap-2 disabled:opacity-60">
          {isRetrying ? <><Loader2 className="h-4 w-4 animate-spin" /> Régénération du QR Code…</> : <><RotateCcw className="h-4 w-4" /> Générer un nouveau QR Code</>}
        </button>
      )}
    </div>
  </div>;
}
