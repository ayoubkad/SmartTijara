'use client';

import { useI18n } from '@/lib/i18n';

import { useEffect, useRef, useState, type FormEvent } from 'react';
import { useRouter } from 'next/navigation';
import { AxiosError } from 'axios';
import { AlertCircle, CheckCircle2, Loader2, Phone } from 'lucide-react';
import api, {
  authStorage,
  normalizePostLoginRedirect,
  restoreAuthenticatedSession,
  type ProblemDetail,
  type ProfileResponse,
} from '@/lib/api';
import { isValidPersonalPhone, normalizePersonalPhone } from '@/lib/phone';
import { invalidateSellerProfileCache } from '@/lib/sellerProfile';
import AuthShell from '../_components/auth-shell';
import { AuthButton, AuthField } from '../_components/auth-form';

export default function PhoneCompletionPage() {
  const { t: translate } = useI18n();
  const router = useRouter();
  const [ready, setReady] = useState(false);
  const [personalPhone, setPersonalPhone] = useState('');
  const [fieldError, setFieldError] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [isPending, setIsPending] = useState(false);
  const submitting = useRef(false);

  useEffect(() => {
    let active = true;
    void restoreAuthenticatedSession()
      .then((session) => {
        if (!active) return;
        if (session.redirectTo !== '/auth/phone') {
          router.replace(normalizePostLoginRedirect(session.redirectTo));
          return;
        }
        setReady(true);
      })
      .catch(() => {
        if (active) setError('auth.phone.loadFailed');
      });
    return () => { active = false; };
  }, [router]);

  async function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (submitting.current || !ready) return;
    setError(null);
    if (!isValidPersonalPhone(personalPhone)) {
      setFieldError('auth.phone.invalid');
      const input = event.currentTarget.elements.namedItem('personalPhone');
      if (input instanceof HTMLInputElement) input.focus();
      return;
    }
    submitting.current = true;
    setIsPending(true);
    setFieldError('');
    try {
      await api.post<ProfileResponse>('/api/auth/profile/phone', {
        personalPhone: normalizePersonalPhone(personalPhone),
      });
      invalidateSellerProfileCache();
      const session = await restoreAuthenticatedSession();
      router.replace(normalizePostLoginRedirect(session.redirectTo));
    } catch (requestError) {
      const response = (requestError as AxiosError<ProblemDetail>).response;
      if (response?.status === 400) {
        setFieldError('auth.phone.check');
      } else {
        setError('auth.phone.saveFailed');
      }
    } finally {
      submitting.current = false;
      setIsPending(false);
    }
  }

  async function handleLogout() {
    if (submitting.current) return;
    submitting.current = true;
    setIsPending(true);
    try {
      await api.post('/api/auth/logout');
      authStorage.clearSession();
      router.replace('/auth/login');
    } catch {
      setError('auth.logoutFailed');
    } finally {
      submitting.current = false;
      setIsPending(false);
    }
  }

  return (
    <AuthShell mode="completion" title={translate('auth.phone.title')} subtitle={translate('auth.phone.subtitle')}>
      {ready && <p className="auth-connected"><CheckCircle2 size={18} aria-hidden="true" />{translate('auth.googleConnected')}</p>}
      {error && <div className="auth-alert" role="alert"><AlertCircle aria-hidden="true" /><p>{translate(error)}</p></div>}
      {ready ? (
        <form className="auth-form" onSubmit={handleSubmit} noValidate aria-busy={isPending}>
          <AuthField
            id="personalPhone"
            name="personalPhone"
            label={translate('auth.personalPhone')}
            type="tel"
            autoComplete="tel"
            inputMode="tel"
            required
            disabled={isPending}
            icon={<Phone aria-hidden="true" />}
            placeholder="+212 6 00 00 00 00"
            value={personalPhone}
            onChange={(event) => {
              setPersonalPhone(event.target.value);
              setFieldError('');
              setError(null);
            }}
            error={fieldError}
            hint={translate('auth.phone.hint')}
          />
          <AuthButton loading={isPending} loadingLabel={translate('auth.saving')}>{translate('auth.continue')}</AuthButton>
        </form>
      ) : !error && (
        <p className="auth-session-loading" role="status"><Loader2 className="animate-spin" aria-hidden="true" />{translate('auth.accountLoading')}</p>
      )}
      <button className="auth-logout" type="button" disabled={isPending} onClick={handleLogout}>{translate('auth.logout')}</button>
    </AuthShell>
  );
}
