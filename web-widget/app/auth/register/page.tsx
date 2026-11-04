'use client';

import { useI18n } from '@/lib/i18n';

import React, { useCallback, useMemo, useState } from 'react';
import api, {
  authStorage,
  RegisterRequest,
  RegisterResponse,
} from '@/lib/api';
import { normalizePhone } from '@/lib/phone';
import { AlertCircle, CheckCircle2, Loader2, Mail, Phone, RotateCcw, User } from 'lucide-react';
import { useRouter } from 'next/navigation';
import AuthShell from '../_components/auth-shell';
import { AuthButton, AuthField } from '../_components/auth-form';
import GoogleAuthButton from '../_components/google-auth-button';
import { useWhatsAppOnboarding } from '@/hooks/useWhatsAppOnboarding';

const EMAIL_REGEX = /^[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}$/;
const QR_EXPIRED_MESSAGE = 'integrations.qr.expired';
const WHATSAPP_SETUP_FAILED_MESSAGE = 'integrations.whatsapp.setupFailed';

function toQrImageSrc(qrCodeBase64: string): string {
  return qrCodeBase64.startsWith('data:image/')
    ? qrCodeBase64
    : `data:image/png;base64,${qrCodeBase64}`;
}

export default function RegisterPage() {
  const { t: translate } = useI18n();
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
      setError('auth.register.invalid');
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

      setError('auth.register.failed');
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
    const warningMessage = expired ? translate(QR_EXPIRED_MESSAGE) : failed ? translate(WHATSAPP_SETUP_FAILED_MESSAGE) : null;

    return (
      <AuthShell
        mode="register"
        title={connected ? translate('integrations.whatsapp.connected') : translate('integrations.whatsapp.connect')}
        subtitle={connected ? translate('integrations.whatsapp.ready') : isQrReady ? translate('integrations.whatsapp.scanCreated') : onboarding.status === 'INITIALIZING' ? translate('integrations.whatsapp.preparingCreated') : translate('integrations.whatsapp.resumeCreated')}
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
                <img src={toQrImageSrc(onboarding.qrCodeBase64)} alt={translate('integrations.qr.alt')} />
              </div>
            ) : (
              <div className="auth-qr-frame auth-qr-placeholder" role="status">
                {needsRetry ? <AlertCircle size={32} aria-hidden="true" /> : <Loader2 size={32} className="animate-spin" aria-hidden="true" />}
                <p>{needsRetry ? translate('integrations.qr.unavailable') : translate('integrations.qr.preparing')}</p>
              </div>
            )
          )}

          {isQrReady && (
            <ol className="auth-onboarding-steps">
              <li>{translate('integrations.whatsapp.openPhone')}</li>
              <li>{translate('integrations.whatsapp.devices')}</li>
              <li>{translate('integrations.whatsapp.linkDevice')}</li>
            </ol>
          )}

          {needsRetry && (
            <AuthButton
              type="button"
              onClick={retry}
              loading={isRetrying}
              loadingLabel={translate('integrations.qr.regenerating')}
              leadingIcon={<RotateCcw size={18} aria-hidden="true" />}
              showArrow={false}
            >
              {translate('integrations.qr.generate')}</AuthButton>
          )}
          {connected && <p className="auth-hint" role="status">{translate('integrations.redirecting')}</p>}
        </div>
      </AuthShell>
    );
  }

  return (
    <AuthShell mode="register" title={translate('auth.register.title')} subtitle={translate('auth.register.subtitle')}>
      {error && <div className="auth-alert" role="alert"><AlertCircle size={18} aria-hidden="true" /><p>{translate(error)}</p></div>}
      <form className="auth-form" onSubmit={handleSubmit} aria-busy={isLoading}>
        <AuthField
          id="name"
          name="name"
          label={translate('auth.name')}
          icon={<User size={18} aria-hidden="true" />}
          required
          minLength={2}
          autoComplete="name"
          value={formData.name}
          onChange={handleChange}
          placeholder={translate('auth.namePlaceholder')}
        />
        <AuthField
          id="email"
          name="email"
          label={translate('auth.email')}
          type="email"
          icon={<Mail size={18} aria-hidden="true" />}
          required
          autoComplete="email"
          autoCapitalize="none"
          spellCheck={false}
          inputMode="email"
          value={formData.email}
          onChange={handleChange}
          placeholder={translate('auth.emailPlaceholder')}
        />
        <AuthField
          id="personalPhone"
          name="personalPhone"
          label={translate('auth.personalPhone')}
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
          label={translate('auth.password')}
          type="password"
          required
          minLength={8}
          autoComplete="new-password"
          value={formData.password}
          onChange={handleChange}
          placeholder={translate('auth.passwordMinPlaceholder')}
          hint={translate('auth.passwordMinHint')}
          hintId="register-password-hint"
        />
        <AuthButton loading={isLoading} loadingLabel={translate('auth.register.loading')}>{translate('auth.register.submit')}</AuthButton>
      </form>
      <GoogleAuthButton disabled={isLoading} />
    </AuthShell>
  );
}
