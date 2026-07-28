'use client';

import React, { useCallback, useMemo, useState } from 'react';
import api, {
  authStorage,
  ProblemDetail,
  RegisterRequest,
  RegisterResponse,
} from '@/lib/api';
import { normalizePhone } from '@/lib/phone';
import { AxiosError } from 'axios';
import { AlertCircle, ArrowRight, CheckCircle2, Clock, Loader2, Lock, Mail, Phone, RotateCcw, User } from 'lucide-react';
import { useRouter } from 'next/navigation';
import Link from 'next/link';
import AuthShell from '../_components/auth-shell';
import { useWhatsAppOnboarding } from '@/hooks/useWhatsAppOnboarding';

const EMAIL_REGEX = /^[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}$/;
const QR_EXPIRED_MESSAGE = 'Le code QR a expiré. Veuillez en générer un nouveau pour poursuivre la connexion.';
const WHATSAPP_SETUP_FAILED_MESSAGE = "We couldn't set up WhatsApp right now. Please try again.";

function toQrImageSrc(qrCodeBase64: string): string {
  return qrCodeBase64.startsWith('data:image/')
    ? qrCodeBase64
    : `data:image/png;base64,${qrCodeBase64}`;
}

export default function RegisterPage() {
  const router = useRouter();

  const [formData, setFormData] = useState<RegisterRequest>({
    name: '', email: '', password: '', personalPhone: '',
  });
  const [isLoading, setIsLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [hasRegistered, setHasRegistered] = useState(false);

  const { onboarding, setOnboarding, isRetrying, retry, countdownSeconds } = useWhatsAppOnboarding({
    autoRedirect: true,
  });

  const normalizedFormData = useMemo(() => ({
    name: formData.name.trim(),
    email: formData.email.trim().toLowerCase(),
    password: formData.password,
    personalPhone: normalizePhone(formData.personalPhone.trim()),
  }), [formData]);

  const isFormValid = useMemo(() => (
    normalizedFormData.name.length >= 2
    && EMAIL_REGEX.test(normalizedFormData.email)
    && normalizedFormData.password.length >= 8
    && normalizedFormData.personalPhone.length >= 5
  ), [normalizedFormData]);

  const handleChange = useCallback((event: React.ChangeEvent<HTMLInputElement>) => {
    const { name, value } = event.target;
    setError(null);
    setFormData((previous) => ({ ...previous, [name]: value }));
  }, []);

  const handleSubmit = useCallback(async (event: React.FormEvent) => {
    event.preventDefault();
    if (!isFormValid) {
      setError('Please enter a valid name, email, and a password with at least 8 characters.');
      return;
    }

    setIsLoading(true);
    setError(null);
    try {
      const { data } = await api.post<RegisterResponse>('/api/auth/register', normalizedFormData);
      authStorage.setSession(data.token, data.sellerId, data.name);
      void router.prefetch('/dashboard');
      setOnboarding({
        status: data.qrCodeBase64 ? 'QR_READY' : 'INITIALIZING',
        qrCodeBase64: data.qrCodeBase64,
        errorMessage: null,
      });
      setHasRegistered(true);
    } catch (requestError) {
      const axiosError = requestError as AxiosError<ProblemDetail>;
      setError(axiosError.response?.data?.detail ?? 'An unexpected error occurred during registration.');
    } finally {
      setIsLoading(false);
    }
  }, [isFormValid, normalizedFormData, router, setOnboarding]);

  if (hasRegistered) {
    const connected = onboarding.status === 'CONNECTED';
    const expired = onboarding.status === 'EXPIRED';
    const failed = onboarding.status === 'FAILED';
    const needsRetry = expired || failed;
    const isQrReady = onboarding.status === 'QR_READY' && Boolean(onboarding.qrCodeBase64);

    return (
      <div className="relative flex min-h-screen flex-col items-center justify-center overflow-hidden bg-slate-100 p-6 lg:p-12">
        <div className="w-full max-w-xl rounded-lg border border-slate-200 bg-white p-8 text-center shadow-premium lg:p-12">
          <div className="mx-auto flex h-20 w-20 items-center justify-center rounded-lg border border-slate-200 bg-slate-50">
            {connected ? <CheckCircle2 className="h-11 w-11 text-emerald-600" /> : needsRetry ? <AlertCircle className="h-11 w-11 text-amber-600" /> : <Loader2 className="h-11 w-11 animate-spin text-brand-600" />}
          </div>
          <h2 className="mt-8 text-3xl font-bold text-slate-950">{connected ? 'WhatsApp connecté' : 'Connectez votre WhatsApp'}</h2>
          <p className="mx-auto mt-3 max-w-md text-slate-600">
            {connected ? 'Redirection vers votre tableau de bord…' : isQrReady ? 'Scannez ce code avec WhatsApp pour finaliser la connexion.' : onboarding.status === 'INITIALIZING' ? 'Génération du QR Code…' : onboarding.errorMessage ?? WHATSAPP_SETUP_FAILED_MESSAGE}
          </p>

          {expired && (
            <div className="mt-5 rounded-lg border border-amber-200 bg-amber-50 p-4 text-left text-sm font-medium text-amber-900" role="alert">
              {QR_EXPIRED_MESSAGE}
            </div>
          )}

          <div className="flex justify-center py-6">
            {isQrReady && onboarding.qrCodeBase64 ? (
              <div className="flex flex-col items-center">
                <div className="relative h-64 w-64 overflow-hidden rounded-lg border border-slate-200 bg-white p-3 shadow-sm">
                  {/* eslint-disable-next-line @next/next/no-img-element */}
                  <img src={toQrImageSrc(onboarding.qrCodeBase64)} alt="Code QR WhatsApp" className="h-full w-full object-contain" />
                </div>
                <div className="mt-3 w-64 space-y-1.5">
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
              <div className="flex h-64 w-64 flex-col items-center justify-center gap-3 rounded-lg border border-slate-200 bg-slate-50 text-slate-500">
                {needsRetry ? <AlertCircle className="h-10 w-10 text-amber-600" /> : <Loader2 className="h-9 w-9 animate-spin text-brand-600" />}
                <p className="text-sm font-bold uppercase">{needsRetry ? 'QR non disponible' : 'Génération du QR…'}</p>
              </div>
            )}
          </div>

          {needsRetry && (
            <button type="button" onClick={retry} disabled={isRetrying} className="btn-brand flex w-full items-center justify-center gap-2 py-4 disabled:opacity-60">
              {isRetrying ? <><Loader2 className="h-5 w-5 animate-spin" /> Régénération du QR Code…</> : <><RotateCcw className="h-5 w-5" /> Générer un nouveau QR Code</>}
            </button>
          )}
        </div>
      </div>
    );
  }

  return (
    <AuthShell mode="register" title="Create account" subtitle="Join the future of WhatsApp commerce with a store built for growth.">
      {error && <div className="mb-6 flex items-start rounded-lg border border-red-200 bg-red-50 p-4" role="alert"><AlertCircle className="mr-3 mt-0.5 h-5 w-5 shrink-0 text-red-500" /><p className="text-sm font-medium text-red-700">{error}</p></div>}
      <form className="space-y-5" onSubmit={handleSubmit}>
        <Field id="name" label="Full Name" icon={<User className="h-5 w-5" />} value={formData.name} onChange={handleChange} placeholder="John Doe" />
        <Field id="email" label="Email Address" type="email" icon={<Mail className="h-5 w-5" />} value={formData.email} onChange={handleChange} placeholder="name@company.com" />
        <Field id="personalPhone" label="Personal Phone" type="tel" icon={<Phone className="h-5 w-5" />} value={formData.personalPhone} onChange={handleChange} placeholder="+212600000000" />
        <Field id="password" label="Password" type="password" icon={<Lock className="h-5 w-5" />} value={formData.password} onChange={handleChange} placeholder="••••••••" />
        <button type="submit" disabled={isLoading || !isFormValid} className="btn-brand group flex w-full items-center justify-center py-4 text-base">
          {isLoading ? <><Loader2 className="-ml-1 mr-2 h-5 w-5 animate-spin text-white" /> Creating account…</> : <>Get started <ArrowRight className="ml-2 h-5 w-5 transition-transform group-hover:translate-x-1" /></>}
        </button>
      </form>
      <div className="mt-8 border-t border-border pt-6 text-center"><p className="text-sm text-muted-foreground">Already have an account? <Link href="/auth/login" className="font-bold text-primary transition-colors hover:text-brand-700">Sign in</Link></p></div>
    </AuthShell>
  );
}

function Field({ id, label, icon, value, onChange, placeholder, type = 'text' }: {
  id: keyof RegisterRequest; label: string; icon: React.ReactNode; value: string; onChange: (event: React.ChangeEvent<HTMLInputElement>) => void; placeholder: string; type?: string;
}) {
  return <div className="space-y-2"><label htmlFor={id} className="block text-sm font-semibold text-foreground">{label}</label><div className="group relative"><div className="pointer-events-none absolute inset-y-0 left-0 flex items-center pl-4 text-muted-foreground">{icon}</div><input id={id} name={id} type={type} required value={value} onChange={onChange} placeholder={placeholder} className="input-premium pl-12" /></div></div>;
}
