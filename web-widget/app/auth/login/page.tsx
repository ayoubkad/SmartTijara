'use client';

import React, { useEffect, useRef, useState } from 'react';
import api, {
  authStorage,
  LoginRequest,
  LoginResponse,
  normalizePostLoginRedirect,
  ProblemDetail,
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

function parseLoginErrorDetail(detail: string): {
  fieldErrors: { email: string; password: string };
  general: string | null;
} {
  const lower = detail.toLowerCase();
  if (lower.includes('mot de passe') || lower.includes('password')) {
    return { fieldErrors: { email: '', password: detail }, general: null };
  }
  if (lower.includes('compte') || lower.includes('account') || lower.includes('email')) {
    return { fieldErrors: { email: detail, password: '' }, general: null };
  }
  return { fieldErrors: EMPTY_FIELD_ERRORS, general: detail };
}

export default function LoginPage() {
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
      ? 'La connexion Google a été annulée. Vous pouvez réessayer.'
      : 'La connexion Google n’a pas abouti. Réessayez ou utilisez votre e-mail et votre mot de passe.');
  }, []);

  async function handleSubmit(e: React.FormEvent<HTMLFormElement>) {
    e.preventDefault();

    if (submitting.current) return;
    const nextErrors = {
      email: EMAIL_REGEX.test(normalizeEmail(email)) ? '' : 'Saisissez une adresse e-mail valide.',
      password: password.length ? '' : 'Saisissez votre mot de passe.',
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
        const { sellerId, token, name, redirectTo } = response.data;
        authStorage.setSession(token, sellerId, name);
        router.replace(normalizePostLoginRedirect(redirectTo ?? '/dashboard/products'));
      }
    } catch (err) {
      const axiosError = err as AxiosError<ProblemDetail & { message?: string }>;
      const data = axiosError.response?.data;
      const detail = (typeof data?.detail === 'string' && data.detail) ||
                     (typeof data?.message === 'string' && data.message) ||
                     '';

      if (axiosError.response?.status === 401) {
        setFieldErrors(EMPTY_FIELD_ERRORS);
        setError('E-mail ou mot de passe incorrect. Vérifiez vos identifiants et réessayez.');
        return;
      }

      if (!detail) {
        setFieldErrors(EMPTY_FIELD_ERRORS);
        setError('Connexion impossible pour le moment. Vérifiez votre connexion et réessayez.');
        return;
      }
      const { fieldErrors: nextField, general } = parseLoginErrorDetail(detail);
      setFieldErrors(nextField);
      setError(general);
    } finally {
      submitting.current = false;
      setIsPending(false);
    }
  }

  return (
    <AuthShell
      mode="login"
      title="Heureux de vous revoir"
      subtitle="Connectez-vous et reprenez le fil de votre activité."
    >
      {error && (
        <div className="auth-alert" role="alert">
          <AlertCircle aria-hidden="true" />
          <p>{error}</p>
        </div>
      )}
      <form className="auth-form" onSubmit={handleSubmit} noValidate aria-busy={isPending}>
        <AuthField
          id="email"
          name="email"
          label="Adresse e-mail"
          icon={<Mail aria-hidden="true" />}
          type="email"
          required
          autoComplete="email"
          inputMode="email"
          autoCapitalize="none"
          spellCheck={false}
          placeholder="nom@entreprise.com"
          value={email}
          onChange={(e) => {
            setError(null);
            setFieldErrors((f) => ({ ...f, email: '' }));
            setEmail(e.target.value);
          }}
          error={fieldErrors.email}
          aria-invalid={Boolean(fieldErrors.email)}
        />
        <AuthField
          id="password"
          name="password"
          label="Mot de passe"
          type="password"
          required
          autoComplete="current-password"
          placeholder="Votre mot de passe"
          value={password}
          onChange={(e) => {
            setError(null);
            setFieldErrors((f) => ({ ...f, password: '' }));
            setPassword(e.target.value);
          }}
          error={fieldErrors.password}
          aria-invalid={Boolean(fieldErrors.password)}
        />
        <AuthButton loading={isPending} loadingLabel="Connexion…">Se connecter</AuthButton>
      </form>
      <GoogleAuthButton disabled={isPending} />
    </AuthShell>
  );
}
