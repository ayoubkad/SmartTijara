'use client';

import { useEffect, useState } from 'react';
import Link from 'next/link';
import { useRouter } from 'next/navigation';
import { AlertCircle, Loader2 } from 'lucide-react';
import { normalizePostLoginRedirect, restoreAuthenticatedSession } from '@/lib/api';
import AuthShell from '../../_components/auth-shell';

export default function GoogleCallbackPage() {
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
    <AuthShell mode="completion" title="Connexion à votre espace" subtitle="Votre compte Google est connecté.">
      {failed ? (
        <>
          <div className="auth-alert" role="alert">
            <AlertCircle aria-hidden="true" />
            <p>Impossible de terminer la connexion. Réessayez depuis la page de connexion.</p>
          </div>
          <Link className="auth-submit" href="/auth/login">Retour à la connexion</Link>
        </>
      ) : (
        <p className="auth-session-loading" role="status"><Loader2 className="animate-spin" aria-hidden="true" />Ouverture de votre espace…</p>
      )}
    </AuthShell>
  );
}
