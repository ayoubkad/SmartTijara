'use client';

import { useEffect, useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { ExternalLink, Loader2 } from 'lucide-react';
import { Button } from '@/components/ui/commerce';
import api, { authStorage } from '@/lib/api';
import { useAuthSession } from '@/hooks/useAuthSession';
import { instagramMediaLabel, instagramPermalink, type InstagramImportResult, type InstagramIntegration, type InstagramMediaPage } from '@/lib/instagramIntegration';

export function InstagramMediaControls({ integration }: { integration: InstagramIntegration }) {
  const session = useAuthSession();
  const queryClient = useQueryClient();
  const [open, setOpen] = useState(false);
  const [stories, setStories] = useState(false);
  const [before, setBefore] = useState<string | null>(null);
  const [result, setResult] = useState<InstagramImportResult | null>(null);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const queryKey = ['settings', 'instagram-media', session.sellerId, session.generation, integration.integrationId];
  const media = useQuery({
    queryKey: [...queryKey, stories && !!integration.storiesEnabled, before],
    queryFn: async ({ signal }) => (await api.get<InstagramMediaPage>('/api/integrations/instagram/media', {
      signal, params: { stories: stories && !!integration.storiesEnabled, ...(before ? { before } : {}) },
    })).data,
    enabled: open && !!integration.integrationId,
    staleTime: 5_000,
    retry: 1,
  });

  useEffect(() => {
    setBefore(null);
    setResult(null);
    setPending(false);
    setError(null);
  }, [session, integration.integrationId]);

  useEffect(() => {
    if (!integration.storiesEnabled) { setStories(false); setBefore(null); setResult(null); }
  }, [integration.storiesEnabled]);

  const importMedia = async (resume: boolean) => {
    if (pending || !integration.enabled || integration.status !== 'CONNECTED') return;
    setPending(true);
    setError(null);
    try {
      const response = await api.post<InstagramImportResult>('/api/integrations/instagram/media/import', {
        stories: stories && !!integration.storiesEnabled, ...(resume && result?.nextCursor ? { after: result.nextCursor } : {}),
      });
      if (!authStorage.isCurrentSession(session)) return;
      setResult(response.data);
      setBefore(null);
      await queryClient.invalidateQueries({ queryKey });
    } catch {
      if (authStorage.isCurrentSession(session)) setError('Import impossible. Vérifiez la connexion Instagram et réessayez.');
    } finally {
      if (authStorage.isCurrentSession(session)) setPending(false);
    }
  };

  if (!integration.integrationId) return null;
  const canImport = integration.enabled && integration.status === 'CONNECTED';
  return <details className="mt-4 w-full border-t border-border pt-3" onToggle={event => setOpen(event.currentTarget.open)}>
    <summary className="cursor-pointer text-sm font-semibold text-foreground">Publications Instagram</summary>
    {open && <div className="mt-3 space-y-3">
      <p className="text-sm text-muted-foreground">Les références des publications sont enregistrées ici. Les photos et vidéos restent sur Instagram.</p>
      {canImport && <div className="flex flex-wrap items-center gap-3">
        <Button className="min-h-11" disabled={pending} onClick={() => void importMedia(false)}>
          {pending && <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" />}
          {pending ? 'Import en cours…' : stories ? 'Actualiser les stories' : 'Actualiser les publications'}
        </Button>
        {integration.storiesEnabled && <label className="flex min-h-11 cursor-pointer items-center gap-2 text-sm"><input type="checkbox" checked={stories} disabled={pending || (result?.status === 'PARTIAL' && !!result.nextCursor)} onChange={event => { setStories(event.target.checked); setBefore(null); setResult(null); }} />Stories disponibles</label>}
      </div>}
      {error && <p className="text-sm text-destructive" role="alert">{error}</p>}
      {result && <div className="flex flex-wrap items-center gap-2 text-sm" role="status">
        <span>{result.imported} publication{result.imported === 1 ? '' : 's'} enregistrée{result.imported === 1 ? '' : 's'} dans cette étape. {result.status === 'PARTIAL' ? 'Import partiel.' : 'Import terminé.'}</span>
        {result.status === 'PARTIAL' && result.nextCursor && canImport && <Button className="min-h-11" disabled={pending} onClick={() => void importMedia(true)}>Continuer l’import</Button>}
        {result.status === 'PARTIAL' && !result.nextCursor && canImport && <span>Réessayez pour actualiser la liste.</span>}
      </div>}
      {media.isLoading ? <p className="text-sm text-muted-foreground" role="status">Chargement des publications…</p>
        : media.isError ? <div className="flex flex-wrap items-center gap-2 text-sm text-destructive" role="alert">Publications indisponibles.<Button className="min-h-11" onClick={() => void media.refetch()}>Réessayer</Button></div>
        : media.data?.items.length ? <ul className="divide-y divide-border rounded-lg border border-border px-3">
          {media.data.items.map(item => {
            const permalink = instagramPermalink(item.permalink);
            const date = item.timestamp ? new Date(item.timestamp) : null;
            return <li key={`${item.source}:${item.id}`} className="flex flex-wrap items-center justify-between gap-x-3 gap-y-1 py-2">
              <div className="min-w-0 text-sm"><span className="font-medium">{instagramMediaLabel(item)}</span>{date && Number.isFinite(date.getTime()) && <span className="ml-2 text-muted-foreground">{date.toLocaleDateString('fr-FR')}</span>}
                {item.children.length > 0 && <span className="ml-2 text-muted-foreground">{item.children.length} élément{item.children.length === 1 ? '' : 's'}{item.childrenPartial ? ' · liste partielle' : ''}</span>}
              </div>
              {permalink && <a href={permalink} target="_blank" rel="noopener noreferrer" className="inline-flex min-h-11 items-center gap-1 text-sm font-medium text-foreground underline underline-offset-4">Voir sur Instagram<ExternalLink className="h-3.5 w-3.5" aria-hidden="true" /><span className="sr-only"> (nouvel onglet)</span></a>}
            </li>;
          })}
        </ul> : <p className="text-sm text-muted-foreground">Aucune publication enregistrée.</p>}
      <div className="flex flex-wrap gap-2">
        {before && <Button className="min-h-11" onClick={() => setBefore(null)}>Revenir aux plus récentes</Button>}
        {media.data?.nextCursor && <Button className="min-h-11" onClick={() => setBefore(media.data!.nextCursor)}>Publications précédentes</Button>}
      </div>
    </div>}
  </details>;
}
