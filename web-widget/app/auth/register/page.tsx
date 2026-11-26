'use client';

import { useI18n } from '@/lib/i18n';

import React, { useCallback, useMemo, useState } from 'react';
import api, {
  authStorage,
  RegisterRequest,
  RegisterResponse,
} from '@/lib/api';
import { isValidPersonalPhone, normalizePhone } from '@/lib/phone';
import { AlertCircle, CheckCircle2, Loader2, Mail, Phone, RotateCcw, User } from 'lucide-react';
import { useRouter } from 'next/navigation';
import AuthShell from '../_components/auth-shell';
import { AuthButton, AuthField } from '../_components/auth-form';
import GoogleAuthButton from '../_components/google-auth-button';
import { useWhatsAppOnboarding } from '@/hooks/useWhatsAppOnboarding';

const EMAIL_REGEX = /^[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}$/;
const QR_EXPIRED_MESSAGE = 'integrations.qr.expired';
const WHATSAPP_SETUP_FAILED_MESSAGE = 'integrations.whatsapp.setupFailed';
const EMPTY_REGISTER_ERRORS = {
  name: '',
  email: '',
  personalPhone: '',
  password: '',
};

function computePasswordStrength(password: string): 'none' | 'weak' | 'medium' | 'strong' {
  if (!password) return 'none';
  if (password.length < 8) return 'weak';
  let score = 0;
  if (password.length >= 10) score += 1;
  if (/[A-Z]/.test(password) && /[a-z]/.test(password)) score += 1;
  if (/\d/.test(password)) score += 1;
  if (/[^A-Za-z0-9]/.test(password)) score += 1;
  if (score >= 2) return 'strong';
  return 'medium';
}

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
  const [fieldErrors, setFieldErrors] = useState(EMPTY_REGISTER_ERRORS);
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

  const passwordStrength = useMemo(
    () => computePasswordStrength(formData.password),
    [formData.password],
  );

  const validateField = useCallback((name: keyof typeof EMPTY_REGISTER_ERRORS, rawValue: string): string => {
    const trimmed = rawValue.trim();
    if (name === 'name') {
      if (!trimmed) return 'auth.required';
      return trimmed.length >= 2 ? '' : 'auth.minLength';
    }
    if (name === 'email') {
      if (!trimmed) return 'auth.required';
      return EMAIL_REGEX.test(trimmed.toLowerCase()) ? '' : 'auth.invalidEmail';
    }
    if (name === 'personalPhone') {
      if (!trimmed) return 'auth.required';
      return isValidPersonalPhone(trimmed) || normalizePhone(trimmed).length >= 8 ? '' : 'auth.phone.invalid';
    }
    if (name === 'password') {
      if (!rawValue) return 'auth.enterPassword';
      return rawValue.length >= 8 ? '' : 'auth.minLength';
    }
    return '';
  }, []);

  const handleChange = useCallback((event: React.ChangeEvent<HTMLInputElement>) => {
    const { name, value } = event.target;
    setError(null);
    setFieldErrors((prev) => ({ ...prev, [name]: '' }));
    setFormData((previous) => ({ ...previous, [name]: value }));
  }, []);

  const handleBlur = useCallback((event: React.FocusEvent<HTMLInputElement>) => {
    const fieldName = event.target.name as keyof typeof EMPTY_REGISTER_ERRORS;
    const value = event.target.value;
    if (!value.trim() && fieldName !== 'password') return;
    if (!value && fieldName === 'password') return;
    const err = validateField(fieldName, value);
    if (err) {
      setFieldErrors((prev) => ({ ...prev, [fieldName]: err }));
    }
  }, [validateField]);

  const handleSubmit = useCallback(async (event: React.FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    const nextErrors = {
      name: validateField('name', formData.name),
      email: validateField('email', formData.email),
      personalPhone: validateField('personalPhone', formData.personalPhone),
      password: validateField('password', formData.password),
    };
    setFieldErrors(nextErrors);
    if (nextErrors.name || nextErrors.email || nextErrors.personalPhone || nextErrors.password) {
      const firstInvalidName = (['name', 'email', 'personalPhone', 'password'] as const).find((k) => Boolean(nextErrors[k]));
      if (firstInvalidName) {
        const el = event.currentTarget.elements?.namedItem?.(firstInvalidName);
        if (el instanceof HTMLInputElement) el.focus();
      }
      return;
    }

    setIsLoading(true);
    setError(null);
    try {
      const { data } = await api.post<RegisterResponse>('/api/auth/register', normalizedFormData);
      authStorage.setSession(data.sessionMarker, data.sellerId, data.name);
      void router.prefetch('/dashboard');
      setOnboarding({
        status: data.qrCodeBase64 ? 'QR_READY' : 'INITIALIZING',
        qrCodeBase64: data.qrCodeBase64,
        errorMessage: null,
      });
      setHasRegistered(true);
    } catch {
      setError('auth.register.failed');
    } finally {
      setIsLoading(false);
    }
  }, [formData, normalizedFormData, router, setOnboarding, validateField]);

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
      <form className="auth-form" onSubmit={handleSubmit} noValidate aria-busy={isLoading}>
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
          onBlur={handleBlur}
          error={fieldErrors.name}
          aria-invalid={Boolean(fieldErrors.name)}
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
          onBlur={handleBlur}
          error={fieldErrors.email}
          aria-invalid={Boolean(fieldErrors.email)}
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
          onBlur={handleBlur}
          error={fieldErrors.personalPhone}
          aria-invalid={Boolean(fieldErrors.personalPhone)}
          placeholder="+212 6 00 00 00 00"
        />
        <div>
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
            onBlur={handleBlur}
            error={fieldErrors.password}
            aria-invalid={Boolean(fieldErrors.password)}
            placeholder={translate('auth.passwordMinPlaceholder')}
            hint={passwordStrength === 'none' ? translate('auth.passwordMinHint') : undefined}
            hintId="register-password-hint"
          />
          {passwordStrength !== 'none' && (
            <div className="auth-password-strength" role="status" aria-live="polite">
              <div className="auth-password-strength-bars" aria-hidden="true">
                <span className={`auth-password-strength-bar is-${passwordStrength}`} />
                <span
                  className={`auth-password-strength-bar ${
                    passwordStrength === 'medium' || passwordStrength === 'strong' ? `is-${passwordStrength}` : ''
                  }`}
                />
                <span
                  className={`auth-password-strength-bar ${
                    passwordStrength === 'strong' ? 'is-strong' : ''
                  }`}
                />
              </div>
              <div className="auth-password-strength-meta">
                <span>{translate('auth.password.strength.label')}</span>
                <span className={`auth-password-strength-value is-${passwordStrength}`}>
                  {translate(`auth.password.strength.${passwordStrength}`)}
                </span>
              </div>
            </div>
          )}
        </div>
        <AuthButton loading={isLoading} loadingLabel={translate('auth.register.loading')}>{translate('auth.register.submit')}</AuthButton>
      </form>
      <GoogleAuthButton disabled={isLoading} />
    </AuthShell>
  );
}
