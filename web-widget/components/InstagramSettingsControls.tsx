'use client';

import { useEffect, useRef, useState } from 'react';
import Link from 'next/link';
import { Instagram, Loader2 } from 'lucide-react';
import { useQueryClient } from '@tanstack/react-query';
import { Badge, Button } from '@/components/ui/commerce';
import api, { authStorage } from '@/lib/api';
import { useAuthSession } from '@/hooks/useAuthSession';
import { useInstagramIntegration } from '@/hooks/useInstagramIntegration';
import { instagramOutcomeMessage, instagramStatusLabel, isInstagramAuthorizationUrl, type InstagramIntegration } from '@/lib/instagramIntegration';
import { InstagramMediaControls } from './InstagramMediaControls';

export function InstagramSettingsControls() {
  const session = useAuthSession();
  const queryClient = useQueryClient();
  const { data, isLoading, isError, refetch } = useInstagramIntegration();
  const [pending, setPending] = useState<'connect' | 'disconnect' | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [success, setSuccess] = useState<string | null>(null);
  const handledSession = useRef<string | null>(null);

  useEffect(() => {
    if (!session.sellerId) return;
    const sessionKey = `${session.sellerId}:${session.generation}`;
    if (handledSession.current === sessionKey) return;
    handledSession.current = sessionKey;
    setError(null);
    setSuccess(null);
    setPending(null);
    const url = new URL(window.location.href);
    const outcome = url.searchParams.get('instagram');
    if (!outcome) return;
    if (outcome === 'connected') setSuccess('Instagram connecté.');
    else setError(instagramOutcomeMessage(outcome) ?? 'Impossible de connecter Instagram. Veuillez réessayer.');
    url.searchParams.delete('instagram');
    window.history.replaceState(window.history.state, '', `${url.pathname}${url.search}${url.hash}`);
    void queryClient.invalidateQueries({ queryKey: ['settings', 'instagram', session.sellerId, session.generation] });
  }, [queryClient, session]);

  const connect = async () => {
    if (pending || !data?.enabled) return;
    setPending('connect');
    setError(null);
    setSuccess(null);
    try {
      const response = await api.post<{ authorizationUrl: string }>('/api/integrations/instagram/connect');
      if (!authStorage.isCurrentSession(session)) return;
      if (!isInstagramAuthorizationUrl(response.data.authorizationUrl)) throw new Error('Invalid authorization URL');
      window.location.assign(response.data.authorizationUrl);
    } catch {
      if (authStorage.isCurrentSession(session)) {
        setError('Impossible de démarrer la connexion Instagram. Veuillez réessayer.');
        setPending(null);
      }
    }
  };

  const disconnect = async () => {
    if (pending || !window.confirm('Déconnecter Instagram ? Votre historique reste disponible. Vous pourrez reconnecter le compte à tout moment.')) return;
    setPending('disconnect');
    setError(null);
    setSuccess(null);
    try {
      const response = await api.post<InstagramIntegration>('/api/integrations/instagram/disconnect');
      if (!authStorage.isCurrentSession(session)) return;
      queryClient.setQueryData(['settings', 'instagram', session.sellerId, session.generation], response.data);
      setSuccess('Instagram déconnecté. Votre historique reste disponible.');
    } catch {
      if (authStorage.isCurrentSession(session)) setError('Impossible de déconnecter Instagram. Veuillez réessayer.');
    } finally {
      if (authStorage.isCurrentSession(session)) setPending(null);
    }
  };

  const connected = data?.status === 'CONNECTED';
  return <section id="instagram-integration" className="ui-card mb-6 flex flex-wrap items-center justify-between gap-3 p-4" aria-labelledby="instagram-settings-title">
    <div className="flex min-w-0 flex-1 items-start gap-3">
      <Instagram className="mt-0.5 h-5 w-5 shrink-0 text-foreground" aria-hidden="true" />
      <div className="min-w-0">
        <div className="flex flex-wrap items-center gap-2">
          <h2 id="instagram-settings-title" className="text-base font-semibold">Instagram</h2>
          {data && <Badge tone={connected ? 'communication' : data.status === 'DISCONNECTED' || !data.enabled ? 'neutral' : 'warning'}>{instagramStatusLabel(data)}</Badge>}
        </div>
        {data?.username ? <p className="mt-1 break-all text-sm text-muted-foreground" dir="ltr">@{data.username}</p> : !isLoading && !isError && <p className="mt-1 text-sm text-muted-foreground">Connectez un compte professionnel Business ou Creator pour recevoir et répondre aux messages.</p>}
        {isLoading && <p className="mt-1 text-sm text-muted-foreground" role="status">Vérification de la connexion…</p>}
        {isError && <p className="mt-1 text-sm text-muted-foreground" role="alert">État de connexion indisponible. Réessayez.</p>}
        {error && <p className="mt-2 text-sm text-destructive" role="alert">{error}</p>}
        {success && <p className="mt-2 text-sm text-success" role="status">{success}</p>}
      </div>
    </div>
    <div className="flex flex-wrap items-center gap-2">
      {isError ? <Button className="min-h-11" onClick={() => void refetch()}>Réessayer</Button> : connected ? <>
        <Link href="/dashboard/customers" className="ui-button ui-button--ghost min-h-11">Voir les conversations</Link>
        <Button className="min-h-11" disabled={!!pending} onClick={() => void disconnect()}>{pending === 'disconnect' && <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" />}{pending === 'disconnect' ? 'Déconnexion…' : 'Déconnecter Instagram'}</Button>
      </> : <Button variant="primary" className="min-h-11" disabled={isLoading || !data?.enabled || !!pending} onClick={() => void connect()}>
        {pending === 'connect' && <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" />}
        {pending === 'connect' ? 'Connexion…' : data?.status && data.status !== 'DISCONNECTED' ? 'Reconnecter Instagram' : 'Connecter Instagram'}
      </Button>}
    </div>
    {data && <InstagramMediaControls key={`${session.sellerId}:${session.generation}:${data.integrationId}`} integration={data} />}
  </section>;
}
