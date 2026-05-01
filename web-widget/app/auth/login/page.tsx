'use client';

import React, { useState, useTransition } from 'react';
import api, { LoginRequest, LoginResponse, ProblemDetail } from '@/lib/api';
import { AxiosError } from 'axios';
import { Loader2, AlertCircle, Store, Mail, Lock } from 'lucide-react';
import { useRouter } from 'next/navigation';
import Link from 'next/link';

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
      setError('Please enter a valid email and password.');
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
          const { sellerId, token } = response.data;
          localStorage.setItem('sellerId', sellerId);
          localStorage.setItem('token', token);
          router.push('/dashboard/products');
        }
      } catch (err) {
        const axiosError = err as AxiosError<ProblemDetail>;
        const raw = axiosError.response?.data?.detail;
        const detail = typeof raw === 'string' ? raw : '';
        if (!detail) {
          setFieldErrors(EMPTY_FIELD_ERRORS);
          setError('Une erreur est survenue. Réessayez.');
          return;
        }
        const { fieldErrors: nextField, general } = parseLoginErrorDetail(detail);
        setFieldErrors(nextField);
        setError(general);
      }
    });
  }

  return (
      <div className="relative min-h-screen bg-slate-50 flex flex-col justify-center py-12 sm:px-6 lg:px-8 overflow-hidden">
        {/* Animated Background Blobs */}
        <div className="absolute top-1/4 -left-10 w-96 h-96 bg-brand-300 rounded-full mix-blend-multiply filter blur-3xl opacity-50 animate-blob" />
        <div className="absolute top-1/3 right-0 w-96 h-96 bg-brand-400 rounded-full mix-blend-multiply filter blur-3xl opacity-50 animate-blob animation-delay-2000" />
        <div className="absolute -bottom-32 left-1/2 w-96 h-96 bg-emerald-200 rounded-full mix-blend-multiply filter blur-3xl opacity-50 animate-blob animation-delay-4000" />

        <div className="relative sm:mx-auto sm:w-full sm:max-w-md z-10 animate-fade-in-up">
          <div className="flex justify-center">
            <div className="h-16 w-16 bg-gradient-to-br from-brand-400 to-brand-600 rounded-2xl flex items-center justify-center shadow-lg shadow-brand-500/30 transform -rotate-6 hover:rotate-0 transition-transform duration-300">
              <Store className="h-8 w-8 text-white" />
            </div>
          </div>
          <h2 className="mt-8 text-center text-4xl font-extrabold tracking-tight text-slate-900">
            Sign In
          </h2>
          <p className="mt-3 text-center text-base text-slate-500">
            Welcome back to SmartTijara
          </p>
        </div>

        <div className="relative mt-10 sm:mx-auto sm:w-full sm:max-w-[480px] z-10 animate-fade-in-up animation-delay-100">
          <div className="glass-panel py-10 px-8 sm:rounded-3xl sm:px-12">
            {error && (
                <div
                    className="mb-6 bg-red-50/80 backdrop-blur-sm border border-red-200 rounded-xl p-4 flex items-start animate-fade-in-up"
                    role="alert"
                    aria-live="polite"
                >
                  <AlertCircle className="h-5 w-5 text-red-600 mt-0.5 mr-3 flex-shrink-0" />
                  <p className="text-sm text-red-800 font-medium">{error}</p>
                </div>
            )}

            <form className="space-y-6" onSubmit={handleSubmit} noValidate>
              <div>
                <label htmlFor="email" className="block text-sm font-semibold text-slate-700 mb-2">
                  Email Address
                </label>
                <div className="relative">
                  <div className="absolute inset-y-0 left-4 z-10 flex items-center pointer-events-none">
                    <Mail className={`h-5 w-5 ${fieldErrors.email ? 'text-red-400' : 'text-slate-400'}`} />
                  </div>
                  <input
                      id="email"
                      name="email"
                      type="email"
                      inputMode="email"
                      autoComplete="email"
                      autoCapitalize="none"
                      autoCorrect="off"
                      spellCheck={false}
                      required
                      placeholder="you@example.com"
                      value={email}
                      onChange={(e) => {
                        setError(null);
                        setFieldErrors((f) => ({ ...f, email: '' }));
                        setEmail(e.target.value);
                      }}
                      aria-invalid={!!fieldErrors.email}
                      aria-describedby={fieldErrors.email ? 'email-error' : undefined}
                      className={`input-premium ${fieldErrors.email ? 'input-premium--error' : ''}`}
                  />
                </div>
                {fieldErrors.email ? (
                    <p id="email-error" className="mt-2 flex items-start gap-1.5 text-sm text-red-600" role="alert">
                      <AlertCircle className="h-4 w-4 shrink-0 mt-0.5" aria-hidden />
                      <span>{fieldErrors.email}</span>
                    </p>
                ) : null}
              </div>

              <div>
                <label htmlFor="password" className="block text-sm font-semibold text-slate-700 mb-2">
                  Password
                </label>
                <div className="relative">
                  <div className="absolute inset-y-0 left-4 z-10 flex items-center pointer-events-none">
                    <Lock className={`h-5 w-5 ${fieldErrors.password ? 'text-red-400' : 'text-slate-400'}`} />
                  </div>
                  <input
                      id="password"
                      name="password"
                      type="password"
                      autoComplete="current-password"
                      required
                      placeholder="••••••••"
                      value={password}
                      onChange={(e) => {
                        setError(null);
                        setFieldErrors((f) => ({ ...f, password: '' }));
                        setPassword(e.target.value);
                      }}
                      aria-invalid={!!fieldErrors.password}
                      aria-describedby={fieldErrors.password ? 'password-error' : undefined}
                      className={`input-premium ${fieldErrors.password ? 'input-premium--error' : ''}`}
                  />
                </div>
                {fieldErrors.password ? (
                    <p id="password-error" className="mt-2 flex items-start gap-1.5 text-sm text-red-600" role="alert">
                      <AlertCircle className="h-4 w-4 shrink-0 mt-0.5" aria-hidden />
                      <span>{fieldErrors.password}</span>
                    </p>
                ) : null}
              </div>

              <div className="pt-2">
                <button
                    type="submit"
                    disabled={isPending || !valid}
                    className="btn-brand w-full flex justify-center items-center"
                >
                  {isPending ? (
                      <>
                        <Loader2 className="animate-spin -ml-1 mr-2 h-5 w-5 text-white" />
                        Signing in...
                      </>
                  ) : (
                      'Sign in'
                  )}
                </button>
              </div>
            </form>

            <div className="mt-8 text-center">
              <p className="text-sm text-slate-500">
                Don't have an account?{' '}
                <Link href="/auth/register" className="font-semibold text-brand-600 hover:text-brand-500 transition-colors">
                  Create one
                </Link>
              </p>
            </div>
          </div>
        </div>
      </div>
  );
}
