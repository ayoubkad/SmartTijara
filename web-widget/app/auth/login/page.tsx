'use client';

import { useI18n } from '@/lib/i18n';

import React, { useEffect, useRef, useState } from 'react';
import api, {
  authStorage,
  LoginRequest,
  LoginResponse,
  normalizePostLoginRedirect,
} from '@/lib/api';
import { AxiosError } from 'axios';
import { AlertCircle, Mail } from 'lucide-react';
import { useRouter } from 'next/navigation';
import AuthShell from '../_components/auth-shell';
import { AuthButton, AuthField } from '../_components/auth-form';
import GoogleAuthButton from '../_components/google-auth-button';

const EMAIL_REGEX = /^[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}$/;

const EMPTY_FIELD_ERRORS = { email: '', password: '' };

function normalizeEmail(email: string) {
  return email.trim().toLowerCase();
}

export default function LoginPage() {
  const { t: translate } = useI18n();
  const router = useRouter();
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [fieldErrors, setFieldErrors] = useState(EMPTY_FIELD_ERRORS);
  const [isPending, setIsPending] = useState(false);
  const submitting = useRef(false);

  useEffect(() => {
    if (typeof window === 'undefined') return;
    const code = new URLSearchParams(window.location.search).get('error');
    if (!code) return;
    setError(code === 'google_auth_cancelled'
      ? 'auth.googleCancelled'
      : 'auth.googleFailed');
  }, []);

  async function handleSubmit(e: React.FormEvent<HTMLFormElement>) {
    e.preventDefault();

    if (submitting.current) return;
    const nextErrors = {
      email: EMAIL_REGEX.test(normalizeEmail(email)) ? '' : 'auth.invalidEmail',
      password: password.length ? '' : 'auth.enterPassword',
    };
    setError(null);
    setFieldErrors(nextErrors);
    if (nextErrors.email || nextErrors.password) {
      const firstInvalid = e.currentTarget.elements.namedItem(nextErrors.email ? 'email' : 'password');
      if (firstInvalid instanceof HTMLInputElement) firstInvalid.focus();
      return;
    }
    submitting.current = true;
    setIsPending(true);
    try {
      const payload: LoginRequest = {
        email: normalizeEmail(email),
        password,
      };

      const response = await api.post<LoginResponse>('/api/auth/login', payload);

      if (response.status === 200 || response.status === 201) {
        const { sellerId, sessionMarker, name, redirectTo } = response.data;
        authStorage.setSession(sessionMarker, sellerId, name);
        router.replace(normalizePostLoginRedirect(redirectTo ?? '/dashboard/products'));
      }
    } catch (err) {
      const status = (err as AxiosError).response?.status;
      setFieldErrors(EMPTY_FIELD_ERRORS);
      setError(status === 401 ? 'auth.invalidCredentials' : 'auth.connectionFailed');
    } finally {
      submitting.current = false;
      setIsPending(false);
    }
  }

  return (
    <AuthShell
      mode="login"
      title={translate('auth.login.title')}
      subtitle={translate('auth.login.subtitle')}
    >
      {error && (
        <div className="auth-alert" role="alert">
          <AlertCircle aria-hidden="true" />
          <p>{translate(error)}</p>
        </div>
      )}
      <form className="auth-form" onSubmit={handleSubmit} noValidate aria-busy={isPending}>
        <AuthField
          id="email"
          name="email"
          label={translate('auth.email')}
          icon={<Mail aria-hidden="true" />}
          type="email"
          required
          autoComplete="email"
          inputMode="email"
          autoCapitalize="none"
          spellCheck={false}
          placeholder={translate('auth.emailPlaceholder')}
          value={email}
          onChange={(e) => {
            setError(null);
            setFieldErrors((f) => ({ ...f, email: '' }));
            setEmail(e.target.value);
          }}
          onBlur={() => {
            if (email.trim() && !EMAIL_REGEX.test(normalizeEmail(email))) {
              setFieldErrors((f) => ({ ...f, email: 'auth.invalidEmail' }));
            }
          }}
          error={fieldErrors.email}
          aria-invalid={Boolean(fieldErrors.email)}
        />
        <AuthField
          id="password"
          name="password"
          label={translate('auth.password')}
          type="password"
          required
          minLength={8}
          autoComplete="current-password"
          placeholder={translate('auth.passwordPlaceholder')}
          value={password}
          onChange={(e) => {
            setError(null);
            setFieldErrors((f) => ({ ...f, password: '' }));
            setPassword(e.target.value);
          }}
          onBlur={() => {
            if (password.length > 0 && password.length < 8) {
              setFieldErrors((f) => ({ ...f, password: 'auth.minLength' }));
            }
          }}
          error={fieldErrors.password}
          aria-invalid={Boolean(fieldErrors.password)}
        />
        <details className="auth-forgot">
          <summary>{translate('auth.forgot')}</summary>
          <p>{translate('auth.forgotHint')}</p>
        </details>
        <AuthButton loading={isPending} loadingLabel={translate('auth.loggingIn')}>{translate('auth.login')}</AuthButton>
      </form>
      <GoogleAuthButton disabled={isPending} />
    </AuthShell>
  );
}
