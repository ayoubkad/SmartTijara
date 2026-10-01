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
import { AlertCircle, CheckCircle2, Loader2, Mail, Phone, RotateCcw, User } from 'lucide-react';
import { useRouter } from 'next/navigation';
import AuthShell from '../_components/auth-shell';
import { AuthButton, AuthField } from '../_components/auth-form';
import GoogleAuthButton from '../_components/google-auth-button';
import { useWhatsAppOnboarding } from '@/hooks/useWhatsAppOnboarding';

const EMAIL_REGEX = /^[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}$/;
const QR_EXPIRED_MESSAGE = 'Le code QR a expiré. Veuillez en générer un nouveau pour poursuivre la connexion.';
const WHATSAPP_SETUP_FAILED_MESSAGE = 'Impossible de configurer WhatsApp pour le moment. Veuillez réessayer.';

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

  const { onboarding, setOnboarding, isRetrying, retry } = useWhatsAppOnboarding({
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
      setError('Vérifiez votre nom, votre e-mail et votre numéro de téléphone. Le mot de passe doit contenir au moins 8 caractères.');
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
      setError(axiosError.response?.data?.detail ?? 'Une erreur inattendue est survenue pendant la création du compte.');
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
    const warningMessage = expired ? QR_EXPIRED_MESSAGE : failed ? WHATSAPP_SETUP_FAILED_MESSAGE : null;

    return (
      <AuthShell
        mode="register"
        title={connected ? 'WhatsApp connecté' : 'Connectez votre WhatsApp'}
        subtitle={connected ? 'Votre espace est prêt. Redirection vers votre tableau de bord…' : isQrReady ? 'Votre compte est créé. Scannez ce code pour connecter vos conversations.' : onboarding.status === 'INITIALIZING' ? 'Votre compte est créé. Nous préparons votre code QR…' : 'Votre compte est créé. Reprenez la connexion à WhatsApp.'}
      >
        <div className="auth-onboarding" aria-busy={isRetrying || onboarding.status === 'INITIALIZING'}>
          <div className="auth-onboarding-icon" aria-hidden="true">
            {connected ? <CheckCircle2 size={28} /> : needsRetry ? <AlertCircle size={28} /> : <Phone size={28} />}
          </div>

          {warningMessage && <div className="auth-warning" role="alert">{warningMessage}</div>}

          {!connected && (
            isQrReady && onboarding.qrCodeBase64 ? (
              <div className="auth-qr-frame">
                {/* eslint-disable-next-line @next/next/no-img-element */}
                <img src={toQrImageSrc(onboarding.qrCodeBase64)} alt="Code QR à scanner avec WhatsApp" />
              </div>
            ) : (
              <div className="auth-qr-frame auth-qr-placeholder" role="status">
                {needsRetry ? <AlertCircle size={32} aria-hidden="true" /> : <Loader2 size={32} className="animate-spin" aria-hidden="true" />}
                <p>{needsRetry ? 'Code QR indisponible' : 'Préparation du code QR…'}</p>
              </div>
            )
          )}

          {isQrReady && (
            <ol className="auth-onboarding-steps">
              <li>Ouvrez WhatsApp sur votre téléphone.</li>
              <li>Dans le menu ou les réglages, choisissez « Appareils connectés ».</li>
              <li>Appuyez sur « Associer un appareil », puis scannez le code.</li>
            </ol>
          )}

          {needsRetry && (
            <AuthButton
              type="button"
              onClick={retry}
              loading={isRetrying}
              loadingLabel="Régénération du code QR…"
              leadingIcon={<RotateCcw size={18} aria-hidden="true" />}
              showArrow={false}
            >
              Générer un nouveau code QR
            </AuthButton>
          )}
          {connected && <p className="auth-hint" role="status">Redirection en cours…</p>}
        </div>
      </AuthShell>
    );
  }

  return (
    <AuthShell mode="register" title="Créez votre espace" subtitle="Commencez à simplifier votre commerce.">
      {error && <div className="auth-alert" role="alert"><AlertCircle size={18} aria-hidden="true" /><p>{error}</p></div>}
      <form className="auth-form" onSubmit={handleSubmit} aria-busy={isLoading}>
        <AuthField
          id="name"
          name="name"
          label="Nom complet"
          icon={<User size={18} aria-hidden="true" />}
          required
          minLength={2}
          autoComplete="name"
          value={formData.name}
          onChange={handleChange}
          placeholder="Nom et prénom"
        />
        <AuthField
          id="email"
          name="email"
          label="Adresse e-mail"
          type="email"
          icon={<Mail size={18} aria-hidden="true" />}
          required
          autoComplete="email"
          autoCapitalize="none"
          spellCheck={false}
          inputMode="email"
          value={formData.email}
          onChange={handleChange}
          placeholder="nom@entreprise.com"
        />
        <AuthField
          id="personalPhone"
          name="personalPhone"
          label="Téléphone personnel"
          type="tel"
          icon={<Phone size={18} aria-hidden="true" />}
          required
          minLength={5}
          autoComplete="tel"
          inputMode="tel"
          value={formData.personalPhone}
          onChange={handleChange}
          placeholder="+212 6 00 00 00 00"
        />
        <AuthField
          id="password"
          name="password"
          label="Mot de passe"
          type="password"
          required
          minLength={8}
          autoComplete="new-password"
          value={formData.password}
          onChange={handleChange}
          placeholder="Au moins 8 caractères"
          hint="Utilisez au moins 8 caractères."
          hintId="register-password-hint"
        />
        <AuthButton loading={isLoading} loadingLabel="Création du compte…">Créer mon compte</AuthButton>
      </form>
      <GoogleAuthButton disabled={isLoading} />
    </AuthShell>
  );
}
