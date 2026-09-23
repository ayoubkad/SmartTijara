'use client';

import React, { useState, useTransition } from 'react';
import api, {
  authStorage,
  LoginRequest,
  LoginResponse,
  normalizePostLoginRedirect,
  ProblemDetail,
} from '@/lib/api';
import { AxiosError } from 'axios';
import { Loader2, AlertCircle, Mail, Lock, ArrowRight } from 'lucide-react';
import { useRouter } from 'next/navigation';
import Link from 'next/link';
import AuthShell from '../_components/auth-shell';

const EMAIL_REGEX = /^[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}$/;

const EMPTY_FIELD_ERRORS = { email: '', password: '' };

function normalizeEmail(email: string) {
  return email.trim().toLowerCase();
}

function isFormValid(email: string, password: string) {
  return EMAIL_REGEX.test(normalizeEmail(email)) && password.length > 0;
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
  const [isPending, startTransition] = useTransition();

  const valid = isFormValid(email, password);

  function handleSubmit(e: React.FormEvent) {
    e.preventDefault();

    if (!valid) {
      setError('Saisissez une adresse e-mail valide et votre mot de passe.');
      setFieldErrors(EMPTY_FIELD_ERRORS);
      return;
    }

    setError(null);
    setFieldErrors(EMPTY_FIELD_ERRORS);

    startTransition(async () => {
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
          setError('Email ou mot de passe incorrect.');
          return;
        }

        if (!detail) {
          setFieldErrors(EMPTY_FIELD_ERRORS);
          setError('Une erreur est survenue. Veuillez réessayer.');
          return;
        }
        const { fieldErrors: nextField, general } = parseLoginErrorDetail(detail);
        setFieldErrors(nextField);
        setError(general ?? 'Une erreur est survenue.');
      }
    });
  }

  return (
    <AuthShell
      mode="login"
      title="Heureux de vous revoir"
      subtitle="Saisissez vos identifiants pour accéder à votre tableau de bord SmartTijara."
    >
      {error && (
        <div
          className="mb-6 flex items-start rounded-lg border border-red-200 bg-red-50 p-4"
          role="alert"
        >
          <AlertCircle className="mr-3 mt-0.5 h-5 w-5 flex-shrink-0 text-red-500" />
          <p className="text-sm font-medium text-red-700">{error}</p>
        </div>
      )}

      <form className="space-y-5" onSubmit={handleSubmit} noValidate>
        <div className="space-y-2">
          <label htmlFor="email" className="block text-sm font-semibold text-foreground">
            Adresse e-mail
          </label>
          <div className="group relative">
            <div className="pointer-events-none absolute inset-y-0 left-0 flex items-center pl-4 transition-colors group-focus-within:text-primary">
              <Mail className={`h-5 w-5 ${fieldErrors.email ? 'text-red-400' : 'text-muted-foreground'}`} />
            </div>
            <input
              id="email"
              name="email"
              type="email"
              required
              autoComplete="email"
              inputMode="email"
              placeholder="nom@entreprise.com"
              value={email}
              onChange={(e) => {
                setError(null);
                setFieldErrors((f) => ({ ...f, email: '' }));
                setEmail(e.target.value);
              }}
              className={`input-premium pl-12 ${fieldErrors.email ? 'input-premium--error' : ''}`}
              aria-invalid={Boolean(fieldErrors.email)}
              aria-describedby={fieldErrors.email ? 'email-error' : undefined}
            />
          </div>
          {fieldErrors.email && (
            <p id="email-error" className="mt-1 flex items-center gap-1 text-xs text-red-500">
              <AlertCircle className="h-3 w-3" /> {fieldErrors.email}
            </p>
          )}
        </div>

        <div className="space-y-2">
          <div className="flex items-center justify-between">
            <label htmlFor="password" className="block text-sm font-semibold text-foreground">
              Mot de passe
            </label>
            <Link href="#" className="text-xs font-semibold text-primary transition-colors hover:text-brand-700">
              Mot de passe oublié ?
            </Link>
          </div>
          <div className="group relative">
            <div className="pointer-events-none absolute inset-y-0 left-0 flex items-center pl-4 transition-colors group-focus-within:text-primary">
              <Lock className={`h-5 w-5 ${fieldErrors.password ? 'text-red-400' : 'text-muted-foreground'}`} />
            </div>
            <input
              id="password"
              name="password"
              type="password"
              required
              autoComplete="current-password"
              placeholder="••••••••"
              value={password}
              onChange={(e) => {
                setError(null);
                setFieldErrors((f) => ({ ...f, password: '' }));
                setPassword(e.target.value);
              }}
              className={`input-premium pl-12 ${fieldErrors.password ? 'input-premium--error' : ''}`}
              aria-invalid={Boolean(fieldErrors.password)}
              aria-describedby={fieldErrors.password ? 'password-error' : undefined}
            />
          </div>
          {fieldErrors.password && (
            <p id="password-error" className="mt-1 flex items-center gap-1 text-xs text-red-500">
              <AlertCircle className="h-3 w-3" /> {fieldErrors.password}
            </p>
          )}
        </div>

        <button
          type="submit"
          disabled={isPending || !valid}
          className="btn-brand group flex w-full items-center justify-center py-4 text-base"
        >
          {isPending ? (
            <>
              <Loader2 className="-ml-1 mr-2 h-5 w-5 animate-spin text-white" />
              Connexion…
            </>
          ) : (
            <>
              Se connecter
              <ArrowRight className="ml-2 h-5 w-5 transition-transform group-hover:translate-x-1" />
            </>
          )}
        </button>
      </form>

      <div className="mt-8 border-t border-border pt-6 text-center">
        <p className="text-sm text-muted-foreground">
          Vous n&apos;avez pas de compte ?{' '}
          <Link href="/auth/register" className="font-bold text-primary transition-colors hover:text-brand-700">
            Créer un compte gratuitement
          </Link>
        </p>
      </div>
    </AuthShell>
  );
}
