'use client';

import { useI18n } from '@/lib/i18n';

import { useEffect, useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { ExternalLink, Loader2 } from 'lucide-react';
import { Button } from '@/components/ui/commerce';
import { InstagramMediaGridSkeleton } from '@/components/skeletons/InstagramPostSkeleton';
import api, { authStorage } from '@/lib/api';
import { useAuthSession } from '@/hooks/useAuthSession';
import { instagramMediaLabel, instagramPermalink, type InstagramImportResult, type InstagramIntegration, type InstagramMediaPage } from '@/lib/instagramIntegration';

const mediaQuantityKeys = {
  imported: {
    zero: 'integrations.media.imported.zero', one: 'integrations.media.imported.one',
    two: 'integrations.media.imported.two', few: 'integrations.media.imported.few',
    many: 'integrations.media.imported.many', other: 'integrations.media.imported.other',
  },
  elements: {
    zero: 'integrations.media.elements.zero', one: 'integrations.media.elements.one',
    two: 'integrations.media.elements.two', few: 'integrations.media.elements.few',
    many: 'integrations.media.elements.many', other: 'integrations.media.elements.other',
  },
} as const;

export function InstagramMediaControls({ integration }: { integration: InstagramIntegration }) {
  const { t: translate, locale, formatDate } = useI18n();
  const quantityLabel = (kind: keyof typeof mediaQuantityKeys, count: number) => {
    const category = new Intl.PluralRules(locale).select(count);
    return translate(mediaQuantityKeys[kind][category], { count });
  };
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
      if (authStorage.isCurrentSession(session)) setError('integrations.media.importFailed');
    } finally {
      if (authStorage.isCurrentSession(session)) setPending(false);
    }
  };

  if (!integration.integrationId) return null;
  const canImport = integration.enabled && integration.status === 'CONNECTED';
  return <details className="mt-4 w-full border-t border-border pt-3" onToggle={event => setOpen(event.currentTarget.open)}>
    <summary className="cursor-pointer text-sm font-semibold text-foreground">{translate('integrations.media.title')}</summary>
    {open && <div className="mt-3 space-y-3">
      <p className="text-sm text-muted-foreground">{translate('integrations.media.hint')}</p>
      {canImport && <div className="flex flex-wrap items-center gap-3">
        <Button className="min-h-11" disabled={pending} onClick={() => void importMedia(false)}>
          {pending && <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" />}
          {pending ? translate('integrations.media.importing') : stories ? translate('integrations.media.refreshStories') : translate('integrations.media.refresh')}
        </Button>
        {integration.storiesEnabled && <label className="flex min-h-11 cursor-pointer items-center gap-2 text-sm"><input type="checkbox" checked={stories} disabled={pending || (result?.status === 'PARTIAL' && !!result.nextCursor)} onChange={event => { setStories(event.target.checked); setBefore(null); setResult(null); }} />{translate('integrations.media.stories')}</label>}
      </div>}
      {error && <p className="text-sm text-destructive" role="alert">{translate(error)}</p>}
      {result && <div className="flex flex-wrap items-center gap-2 text-sm" role="status">
        <span>{quantityLabel('imported', result.imported)} {result.status === 'PARTIAL' ? translate('integrations.media.partial') : translate('integrations.media.complete')}</span>
        {result.status === 'PARTIAL' && result.nextCursor && canImport && <Button className="min-h-11" disabled={pending} onClick={() => void importMedia(true)}>{translate('integrations.media.continue')}</Button>}
        {result.status === 'PARTIAL' && !result.nextCursor && canImport && <span>{translate('integrations.media.retry')}</span>}
      </div>}
      {media.isLoading ? (
        <div role="status" aria-busy="true">
          <span className="sr-only">{translate('integrations.media.loading')}</span>
          <InstagramMediaGridSkeleton count={4} />
        </div>
      )
        : media.isError ? <div className="flex flex-wrap items-center gap-2 text-sm text-destructive" role="alert">{translate('integrations.media.unavailable')}<Button className="min-h-11" onClick={() => void media.refetch()}>{translate('integrations.retry')}</Button></div>
        : media.data?.items.length ? <ul className="divide-y divide-border rounded-lg border border-border px-3">
          {media.data.items.map(item => {
            const permalink = instagramPermalink(item.permalink);
            const date = item.timestamp ? new Date(item.timestamp) : null;
            return <li key={`${item.source}:${item.id}`} className="flex flex-wrap items-center justify-between gap-x-3 gap-y-1 py-2">
              <div className="min-w-0 text-sm"><span className="font-medium">{instagramMediaLabel(item, translate)}</span>{date && Number.isFinite(date.getTime()) && <span className="ms-2 text-muted-foreground">{formatDate(date)}</span>}
                {item.children.length > 0 && <span className="ms-2 text-muted-foreground">{quantityLabel('elements', item.children.length)}{item.childrenPartial ? translate('integrations.media.partialList') : ''}</span>}
              </div>
              {permalink && <a href={permalink} target="_blank" rel="noopener noreferrer" className="inline-flex min-h-11 items-center gap-1 text-sm font-medium text-foreground underline underline-offset-4">{translate('integrations.media.open')}<ExternalLink className="h-3.5 w-3.5" aria-hidden="true" /><span className="sr-only"> {translate('integrations.newTab')}</span></a>}
            </li>;
          })}
        </ul> : <p className="text-sm text-muted-foreground">{translate('integrations.media.empty')}</p>}
      <div className="flex flex-wrap gap-2">
        {before && <Button className="min-h-11" onClick={() => setBefore(null)}>{translate('integrations.media.latest')}</Button>}
        {media.data?.nextCursor && <Button className="min-h-11" onClick={() => setBefore(media.data!.nextCursor)}>{translate('integrations.media.previous')}</Button>}
      </div>
    </div>}
  </details>;
}
