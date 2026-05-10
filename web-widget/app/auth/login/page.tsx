'use client';

import React, { useState, useTransition } from 'react';
import api, { authStorage, LoginRequest, LoginResponse, ProblemDetail } from '@/lib/api';
import { AxiosError } from 'axios';
import { Loader2, AlertCircle, Store, Mail, Lock, ArrowRight, ShieldCheck, Zap, BarChart3 } from 'lucide-react';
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
          const { sellerId, token, name } = response.data;
          authStorage.setSession(token, sellerId, name);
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
    <div className="flex min-h-screen flex-col overflow-hidden bg-slate-50 lg:flex-row">
      {/* Left Side: Hero Section (Visible on LG+) */}
      <div className="relative hidden flex-col justify-between overflow-hidden border-r border-slate-200 bg-slate-950 p-12 lg:flex lg:w-1/2">
        <div className="absolute inset-0 opacity-20 [background-image:linear-gradient(rgba(255,255,255,.08)_1px,transparent_1px),linear-gradient(90deg,rgba(255,255,255,.08)_1px,transparent_1px)] [background-size:28px_28px]" />

        <div className="relative z-10">
          <div className="flex items-center gap-3">
            <div className="flex h-10 w-10 items-center justify-center rounded-lg bg-white">
              <Store className="h-6 w-6 text-slate-950" />
            </div>
            <span className="text-2xl font-bold text-white">SmartTijara</span>
          </div>
        </div>

        <div className="relative z-10 max-w-lg">
          <h1 className="text-5xl font-extrabold text-white leading-tight mb-6">
            Scale your business with <span className="text-transparent bg-clip-text bg-premium-gradient">AI Intelligence.</span>
          </h1>
          <p className="text-xl text-slate-400 mb-12">
            The all-in-one platform to manage your WhatsApp inventory, track sales, and grow your brand with ease.
          </p>

          <div className="grid grid-cols-1 gap-6">
            <div className="flex items-start gap-4 rounded-lg border border-white/10 bg-white/5 p-4 backdrop-blur-sm">
              <div className="flex h-10 w-10 shrink-0 items-center justify-center rounded-lg bg-brand-500/20">
                <ShieldCheck className="h-6 w-6 text-brand-300" />
              </div>
              <div>
                <h3 className="font-semibold text-white">Bank-grade security</h3>
                <p className="text-sm text-slate-400">Your data is encrypted and protected with industry-leading standards.</p>
              </div>
            </div>
            <div className="flex items-start gap-4 rounded-lg border border-white/10 bg-white/5 p-4 backdrop-blur-sm">
              <div className="flex h-10 w-10 shrink-0 items-center justify-center rounded-lg bg-emerald-500/20">
                <Zap className="h-6 w-6 text-emerald-300" />
              </div>
              <div>
                <h3 className="font-semibold text-white">Setup in 2 minutes</h3>
                <p className="text-sm text-slate-400">Quick onboarding process to get your store up and running instantly.</p>
              </div>
            </div>
            <div className="flex items-start gap-4 rounded-lg border border-white/10 bg-white/5 p-4 backdrop-blur-sm">
              <div className="flex h-10 w-10 shrink-0 items-center justify-center rounded-lg bg-amber-500/20">
                <BarChart3 className="h-6 w-6 text-amber-300" />
              </div>
              <div>
                <h3 className="font-semibold text-white">Real-time Insights</h3>
                <p className="text-sm text-slate-400">Track your performance with beautiful, actionable dashboards.</p>
              </div>
            </div>
          </div>
        </div>

        <div className="relative z-10 text-slate-500 text-sm">
          © {new Date().getFullYear()} SmartTijara Inc. All rights reserved.
        </div>
      </div>

      {/* Right Side: Login Form */}
      <div className="relative flex flex-1 flex-col justify-center overflow-y-auto p-8 sm:p-12 lg:p-24">
        {/* Mobile Header */}
        <div className="lg:hidden flex items-center justify-center gap-2 mb-12">
          <div className="flex h-10 w-10 items-center justify-center rounded-lg bg-slate-950">
            <Store className="h-6 w-6 text-white" />
          </div>
          <span className="text-2xl font-bold text-slate-950">SmartTijara</span>
        </div>

        <div className="w-full max-w-md mx-auto space-y-10 animate-fade-in-up">
          <div className="text-center lg:text-left">
            <h2 className="text-4xl font-bold text-slate-950">Welcome back</h2>
            <p className="mt-3 text-slate-400">Enter your credentials to access your dashboard</p>
          </div>

          <div className="card-glass rounded-lg p-8 sm:p-10">
            {error && (
              <div
                className="animate-fade-in-up mb-8 flex items-start rounded-lg border border-red-200 bg-red-50 p-4"
                role="alert"
              >
                <AlertCircle className="h-5 w-5 text-red-500 mt-0.5 mr-3 flex-shrink-0" />
                <p className="text-sm font-medium text-red-700">{error}</p>
              </div>
            )}

            <form className="space-y-6" onSubmit={handleSubmit} noValidate>
              <div className="space-y-2">
                <label htmlFor="email" className="block text-sm font-medium text-slate-700">
                  Email Address
                </label>
                <div className="relative group">
                  <div className="absolute inset-y-0 left-0 pl-4 flex items-center pointer-events-none group-focus-within:text-brand-400 transition-colors">
                    <Mail className={`h-5 w-5 ${fieldErrors.email ? 'text-red-400' : 'text-slate-500'}`} />
                  </div>
                  <input
                    id="email"
                    name="email"
                    type="email"
                    required
                    placeholder="name@company.com"
                    value={email}
                    onChange={(e) => {
                      setError(null);
                      setFieldErrors((f) => ({ ...f, email: '' }));
                      setEmail(e.target.value);
                    }}
                    className={`input-premium pl-12 ${fieldErrors.email ? 'input-premium--error' : ''}`}
                  />
                </div>
                {fieldErrors.email && (
                  <p className="text-xs text-red-400 mt-1 flex items-center gap-1">
                    <AlertCircle className="h-3 w-3" /> {fieldErrors.email}
                  </p>
                )}
              </div>

              <div className="space-y-2">
                <div className="flex items-center justify-between">
                  <label htmlFor="password" className="block text-sm font-medium text-slate-700">
                    Password
                  </label>
                  <Link href="#" className="text-xs font-medium text-brand-400 hover:text-brand-300 transition-colors">
                    Forgot password?
                  </Link>
                </div>
                <div className="relative group">
                  <div className="absolute inset-y-0 left-0 pl-4 flex items-center pointer-events-none group-focus-within:text-brand-400 transition-colors">
                    <Lock className={`h-5 w-5 ${fieldErrors.password ? 'text-red-400' : 'text-slate-500'}`} />
                  </div>
                  <input
                    id="password"
                    name="password"
                    type="password"
                    required
                    placeholder="••••••••"
                    value={password}
                    onChange={(e) => {
                      setError(null);
                      setFieldErrors((f) => ({ ...f, password: '' }));
                      setPassword(e.target.value);
                    }}
                    className={`input-premium pl-12 ${fieldErrors.password ? 'input-premium--error' : ''}`}
                  />
                </div>
                {fieldErrors.password && (
                  <p className="text-xs text-red-400 mt-1 flex items-center gap-1">
                    <AlertCircle className="h-3 w-3" /> {fieldErrors.password}
                  </p>
                )}
              </div>

              <button
                type="submit"
                disabled={isPending || !valid}
                className="btn-brand flex w-full items-center justify-center py-4 text-base"
              >
                {isPending ? (
                  <>
                    <Loader2 className="-ml-1 mr-2 h-5 w-5 animate-spin text-white" />
                    Authenticating...
                  </>
                ) : (
                  <>
                    Sign in
                    <ArrowRight className="ml-2 h-5 w-5 group-hover:translate-x-1 transition-transform" />
                  </>
                )}
              </button>
            </form>

            <div className="mt-10 border-t border-slate-200 pt-8 text-center">
              <p className="text-slate-400 text-sm">
                Don&apos;t have an account?{' '}
                <Link href="/auth/register" className="font-bold text-slate-950 transition-colors hover:text-brand-700">
                  Create one for free
                </Link>
              </p>
            </div>
          </div>
        </div>
      </div>
    </div>
  );
}
