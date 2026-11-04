'use client';

import { useI18n } from '@/lib/i18n';

import { useEffect, useState } from 'react';
import Link from 'next/link';
import { useRouter } from 'next/navigation';
import { AlertCircle, Loader2 } from 'lucide-react';
import { normalizePostLoginRedirect, restoreAuthenticatedSession } from '@/lib/api';
import AuthShell from '../../_components/auth-shell';

export default function GoogleCallbackPage() {
  const { t: translate } = useI18n();
  const router = useRouter();
  const [failed, setFailed] = useState(false);

  useEffect(() => {
    let active = true;
    void restoreAuthenticatedSession()
      .then((session) => {
        if (active) router.replace(normalizePostLoginRedirect(session.redirectTo));
      })
      .catch(() => { if (active) setFailed(true); });
    return () => { active = false; };
  }, [router]);

  return (
    <AuthShell mode="completion" title={translate('auth.callback.title')} subtitle={translate('auth.callback.subtitle')}>
      {failed ? (
        <>
          <div className="auth-alert" role="alert">
            <AlertCircle aria-hidden="true" />
            <p>{translate('auth.callback.failed')}</p>
          </div>
          <Link className="auth-submit" href="/auth/login">{translate('auth.callback.back')}</Link>
        </>
      ) : (
        <p className="auth-session-loading" role="status"><Loader2 className="animate-spin" aria-hidden="true" />{translate('auth.callback.loading')}</p>
      )}
    </AuthShell>
  );
}
