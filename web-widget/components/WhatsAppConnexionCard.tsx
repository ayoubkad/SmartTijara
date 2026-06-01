'use client';

import Image from 'next/image';
import { CheckCircle2, Loader2, RefreshCw, Smartphone, WifiOff } from 'lucide-react';
import { useWhatsAppStatus } from '@/hooks/useWhatsAppStatus';
import { getQrStatusMessage, toQrImageSrc } from '@/lib/whatsappConnectivity';

function QrCodeSkeleton({ message }: { message: string }) {
  return (
    <div className="flex h-52 w-52 flex-col items-center justify-center gap-3 rounded-xl border border-dashed border-slate-300 bg-slate-50 px-4">
      <Loader2 className="h-8 w-8 animate-spin text-brand-600" />
      <p className="text-xs font-semibold text-slate-500 text-center">{message}</p>
    </div>
  );
}

function QrCodeDisplay({ qrcode }: { qrcode: string }) {
  return (
    <div className="rounded-2xl border border-slate-200 bg-white p-4 shadow-lg shadow-slate-200/60">
      <Image
        src={toQrImageSrc(qrcode)}
        alt="QR code de connexion WhatsApp"
        width={208}
        height={208}
        unoptimized
        className="h-52 w-52 object-contain"
      />
    </div>
  );
}

export function WhatsAppConnexionCard() {
  const { whatsappStatus, isLoading, isFetching } = useWhatsAppStatus();
  const {
    whatsappConnected,
    whatsappQrcode,
    connectivityState,
    qrStale,
  } = whatsappStatus;

  const statusMessage = getQrStatusMessage(whatsappStatus, { isFetching });
  const awaitingEvolution = !whatsappQrcode && !qrStale && connectivityState !== 'CONNECTED';

  if (isLoading) {
    return (
      <div className="rounded-3xl border border-slate-200 bg-white p-8 shadow-sm">
        <div className="flex min-h-[120px] items-center justify-center">
          <Loader2 className="h-8 w-8 animate-spin text-brand-600" />
        </div>
      </div>
    );
  }

  if (whatsappConnected) {
    return (
      <div className="rounded-3xl border border-emerald-200 bg-gradient-to-br from-emerald-50/80 to-white p-8 shadow-sm">
        <div className="flex items-start gap-4">
          <div className="flex h-12 w-12 shrink-0 items-center justify-center rounded-2xl bg-emerald-100 text-emerald-600">
            <CheckCircle2 className="h-6 w-6" />
          </div>
          <div className="flex-1 space-y-3">
            <span className="inline-flex items-center gap-2 rounded-full bg-emerald-100 px-3 py-1 text-xs font-bold uppercase tracking-wide text-emerald-800">
              🟢 Opérationnel — WhatsApp Connecté
            </span>
            <h3 className="text-lg font-bold text-slate-950">Connectivité WhatsApp</h3>
            <p className="text-sm leading-relaxed text-slate-600">
              Votre assistant IA gère actuellement vos conversations et commandes en autonomie.
            </p>
          </div>
        </div>
      </div>
    );
  }

  return (
    <div className="rounded-3xl border border-red-200 bg-gradient-to-br from-red-50/50 to-white p-8 shadow-sm">
      <div className="flex flex-col items-center text-center">
        <div className="flex h-12 w-12 items-center justify-center rounded-2xl bg-red-100 text-red-600">
          {qrStale ? <RefreshCw className="h-6 w-6" /> : <WifiOff className="h-6 w-6" />}
        </div>

        <span className="mt-4 inline-flex items-center gap-2 rounded-full bg-red-100 px-3 py-1 text-xs font-bold uppercase tracking-wide text-red-800">
          {connectivityState === 'AWAITING_SCAN'
            ? '📱 Scan requis — QR disponible'
            : '🔴 Déconnecté — Action Requise'}
        </span>

        <h3 className="mt-3 text-lg font-bold text-slate-950">Reconnecter WhatsApp</h3>

        <p className="mt-2 flex items-center justify-center gap-2 text-sm font-medium text-slate-600">
          <Smartphone className="h-4 w-4 shrink-0 text-slate-400" />
          Ouvrez WhatsApp sur votre téléphone &gt; Appareils connectés &gt; Connecter un appareil.
        </p>
        <p className="mt-1 text-xs text-slate-500" dir="rtl">
          حلّ WhatsApp ف téléfonك &gt; الأجهزة المرتبطة &gt; ربط جهاز.
        </p>

        <div className="mt-6 flex items-center justify-center">
          {whatsappQrcode ? (
            <QrCodeDisplay qrcode={whatsappQrcode} />
          ) : (
            <QrCodeSkeleton
              message={
                qrStale
                  ? 'QR expiré — régénération…'
                  : awaitingEvolution
                    ? 'Connexion à Evolution API…'
                    : 'Génération du QR code…'
              }
            />
          )}
        </div>

        <p className="mt-4 text-xs text-slate-500">{statusMessage}</p>
      </div>
    </div>
  );
}
