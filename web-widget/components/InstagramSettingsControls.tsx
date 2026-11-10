'use client';

import { useI18n } from '@/lib/i18n';

import { useEffect, useRef, useState } from 'react';
import { Instagram, Loader2 } from 'lucide-react';
import { useQueryClient } from '@tanstack/react-query';
import { Badge, Button } from '@/components/ui/commerce';
import api, { authStorage, longRunningApi } from '@/lib/api';
import { useAuthSession } from '@/hooks/useAuthSession';
import { useInstagramIntegration } from '@/hooks/useInstagramIntegration';
import { instagramStatusLabel, isInstagramAuthorizationUrl, type InstagramIntegration } from '@/lib/instagramIntegration';

export function InstagramSettingsControls({
  aiEnabled = true,
  onToggleAi,
  isTogglingAi = false,
}: {
  aiEnabled?: boolean;
  onToggleAi?: (enabled: boolean) => void;
  isTogglingAi?: boolean;
} = {}) {
  const { t: translate } = useI18n();
  const session = useAuthSession();
  const queryClient = useQueryClient();
  const { data, isLoading, isError, isFetching, refetch } = useInstagramIntegration();
  const [pending, setPending] = useState<'connect' | 'unified' | 'disconnect' | 'activate' | 'rollback' | null>(null);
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
    if (outcome === 'connected' || outcome === 'unified_activated') setSuccess('integrations.instagram.connected');
    else if (outcome === 'unified_pending' || outcome === 'unified_verified') setSuccess('integrations.instagram.migration.authorized');
    else setError(['denied', 'invalid_state', 'missing_permission', 'ineligible_account', 'account_in_use', 'account_mismatch', 'provider_error', 'no_accounts', 'ambiguous_accounts', 'identity_unverified'].includes(outcome) ? `integrations.instagram.outcome.${outcome}` : 'integrations.instagram.connectFailed');
    url.searchParams.delete('instagram');
    window.history.replaceState(window.history.state, '', `${url.pathname}${url.search}${url.hash}`);
    void queryClient.invalidateQueries({ queryKey: ['settings', 'instagram', session.sellerId, session.generation] });
  }, [queryClient, session]);

  const connect = async (mode?: 'UNIFIED_LOGIN' | 'INSTAGRAM_LOGIN') => {
    const targetMode = mode ?? (data?.unifiedEnabled ? 'UNIFIED_LOGIN' : (data?.connectionMode ?? 'INSTAGRAM_LOGIN'));
    if (pending || !data?.enabled || (targetMode === 'UNIFIED_LOGIN' && !data.unifiedEnabled)) return;
    setPending(targetMode === 'UNIFIED_LOGIN' ? 'unified' : 'connect');
    setError(null);
    setSuccess(null);
    try {
      const response = await api.post<{ authorizationUrl: string }>(targetMode === 'UNIFIED_LOGIN'
        ? '/api/integrations/instagram/connect/unified' : '/api/integrations/instagram/connect');
      if (!authStorage.isCurrentSession(session)) return;
      if (!isInstagramAuthorizationUrl(response.data.authorizationUrl)) throw new Error('Invalid authorization URL');
      window.location.assign(response.data.authorizationUrl);
    } catch {
      if (authStorage.isCurrentSession(session)) {
        setError('integrations.instagram.startFailed');
        setPending(null);
      }
    }
  };

  const changeMigration = async (action: 'activate' | 'rollback') => {
    if (pending || !(action === 'activate' ? data?.unifiedEnabled && data.migration?.canActivate : data?.migration?.canRollback)) return;
    setPending(action);
    setError(null);
    setSuccess(null);
    try {
      const response = await longRunningApi.post<InstagramIntegration>(`/api/integrations/instagram/migration/${action}`);
      if (!authStorage.isCurrentSession(session)) return;
      queryClient.setQueryData(['settings', 'instagram', session.sellerId, session.generation], response.data);
      const successKey = action === 'activate' ? 'integrations.instagram.migration.activated' : 'integrations.instagram.migration.rolledBack';
      setSuccess(successKey);
    } catch {
      if (authStorage.isCurrentSession(session)) setError('integrations.instagram.migration.actionFailed');
    } finally {
      if (authStorage.isCurrentSession(session)) setPending(null);
    }
  };

  const disconnect = async () => {
    if (pending || !window.confirm(translate('integrations.instagram.disconnectConfirm'))) return;
    setPending('disconnect');
    setError(null);
    setSuccess(null);
    try {
      const response = await api.post<InstagramIntegration>('/api/integrations/instagram/disconnect');
      if (!authStorage.isCurrentSession(session)) return;
      queryClient.setQueryData(['settings', 'instagram', session.sellerId, session.generation], response.data);
      setSuccess('integrations.instagram.disconnected');
    } catch {
      if (authStorage.isCurrentSession(session)) setError('integrations.instagram.disconnectFailed');
    } finally {
      if (authStorage.isCurrentSession(session)) setPending(null);
    }
  };

  const connected = data?.status === 'CONNECTED';
  const migration = data?.migration;
  const unifiedActive = data?.connectionMode === 'UNIFIED_LOGIN';
  const migrationPending = migration?.status === 'UNIFIED_PENDING' || migration?.status === 'UNIFIED_VERIFIED';
  const showMigration = connected && migrationPending;
  const migrationStatusKey = migration ? {
    UNIFIED_PENDING: 'integrations.instagram.migration.pending',
    UNIFIED_VERIFIED: migration.canActivate ? 'integrations.instagram.migration.verified' : 'integrations.instagram.migration.pending',
    UNIFIED_ACTIVE: 'integrations.instagram.migration.active',
    MIGRATION_FAILED: 'integrations.instagram.migration.failed',
  }[migration.status] : null;

  return <section id="instagram-integration" className="ui-card mb-6 flex flex-wrap items-center justify-between gap-3 p-4" aria-labelledby="instagram-settings-title">
    <div className="flex min-w-0 flex-1 basis-64 items-start gap-3">
      <Instagram className="mt-0.5 h-5 w-5 shrink-0 text-foreground" aria-hidden="true" />
      <div className="min-w-0">
        <div className="flex flex-wrap items-center gap-2">
          <h2 id="instagram-settings-title" className="text-base font-semibold">Instagram</h2>
          {data && <Badge tone={connected ? 'communication' : data.status === 'DISCONNECTED' || !data.enabled ? 'neutral' : 'warning'}>{instagramStatusLabel(data, translate)}</Badge>}
        </div>
        {data?.username ? <p className="mt-1 break-all text-sm text-muted-foreground" dir="ltr">@{data.username}</p> : !isLoading && !isError && <p className="mt-1 text-sm text-muted-foreground">{translate('integrations.instagram.accountHint')}</p>}
        {isLoading && <p className="mt-1 text-sm text-muted-foreground" role="status">{translate('integrations.checking')}</p>}
        {isError && <p className="mt-1 text-sm text-muted-foreground" role="alert">{translate('integrations.statusRetry')}</p>}
        {error && <p className="mt-2 text-sm text-destructive" role="alert">{translate(error)}</p>}
        {success && <p className="mt-2 text-sm text-success" role="status">{translate(success)}</p>}
      </div>
    </div>
    <div className="flex flex-wrap items-center gap-2">
      {isError ? <Button className="min-h-11" onClick={() => void refetch()}>{translate('integrations.retry')}</Button> : connected ? (
        <Button className="min-h-11" disabled={!!pending} onClick={() => void disconnect()}>{pending === 'disconnect' && <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" />}{pending === 'disconnect' ? translate('integrations.disconnecting') : translate('integrations.instagram.disconnect')}</Button>
      ) : <Button variant="primary" className="min-h-11" disabled={isLoading || !data?.enabled || !!pending || (unifiedActive && !data.unifiedEnabled)} onClick={() => void connect()}>
        {(pending === 'connect' || pending === 'unified') && <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" />}
        {pending === 'connect' || pending === 'unified' ? translate('auth.loggingIn') : data?.status && data.status !== 'DISCONNECTED' ? translate('integrations.instagram.reconnect') : translate('integrations.instagram.connect')}
      </Button>}
    </div>
    {onToggleAi && (
      <div className={`w-full border-t pt-3 mt-1 flex flex-wrap items-center justify-between gap-3 transition-colors ${
        aiEnabled
          ? 'border-border/60'
          : 'rounded-lg bg-amber-50/30 border-amber-100/80 px-3 pb-2.5'
      }`}>
        <div className="min-w-0 flex-1">
          <div className="flex flex-wrap items-center gap-2">
            <span className="text-sm font-semibold text-foreground">
              {translate('settings.channelAi.title')}
            </span>
            <span className={`inline-flex items-center gap-1.5 px-2.5 py-0.5 rounded-full text-xs font-medium ${
              aiEnabled
                ? 'bg-emerald-50 text-emerald-700 border border-emerald-200/80'
                : 'bg-amber-50 text-amber-800 border border-amber-200/90'
            }`}>
              <span
                aria-hidden="true"
                className={`h-1.5 w-1.5 shrink-0 rounded-full ${aiEnabled ? 'bg-emerald-500' : 'bg-amber-500'}`}
              />
              {translate(aiEnabled ? 'settings.channelAi.active' : 'settings.channelAi.paused')}
            </span>
          </div>
          <p className="mt-1 text-xs text-muted-foreground">
            {translate('settings.channelAi.instagramHint')}
          </p>
        </div>
        <button
          type="button"
          role="switch"
          aria-checked={aiEnabled}
          aria-label={translate('settings.channelAi.toggleAria')}
          disabled={isTogglingAi}
          onClick={() => onToggleAi(!aiEnabled)}
          className={`relative inline-flex h-6 w-11 shrink-0 cursor-pointer rounded-full border-2 border-transparent transition-colors duration-200 ease-in-out focus:outline-none focus:ring-2 focus:ring-[#0F3D3E] focus:ring-offset-2 disabled:opacity-50 ${
            aiEnabled ? 'bg-[#0F3D3E]' : 'bg-slate-300'
          }`}
        >
          <span
            aria-hidden="true"
            className={`pointer-events-none inline-block h-5 w-5 transform rounded-full bg-white shadow ring-0 transition duration-200 ease-in-out ${
              aiEnabled ? 'translate-x-5 rtl:-translate-x-5' : 'translate-x-0'
            }`}
          />
        </button>
      </div>
    )}
    {showMigration && migration && <div className="w-full border-t border-border pt-3" aria-labelledby="instagram-unified-title">
      <div className="flex flex-wrap items-center gap-2">
        <h3 id="instagram-unified-title" className="text-sm font-semibold">{translate('integrations.instagram.migration.title')}</h3>
        {migrationStatusKey && <Badge tone={migration.status === 'UNIFIED_ACTIVE' ? 'communication' : migration.status === 'MIGRATION_FAILED' ? 'warning' : 'neutral'}>{translate(migrationStatusKey)}</Badge>}
      </div>
      <p className="mt-1 text-sm text-muted-foreground">{translate(connected ? 'integrations.instagram.migration.hint' : 'integrations.instagram.migration.setupHint')}</p>
      {migration.username && !unifiedActive && <p className="mt-1 break-all text-sm text-muted-foreground" dir="ltr">@{migration.username}</p>}
      {!migration.canActivate && <p className="mt-2 text-sm text-muted-foreground" role="status">{translate(!migration.identityVerified ? 'integrations.instagram.migration.identityPending' : !migration.webhookVerified ? 'integrations.instagram.migration.eventPending' : 'integrations.instagram.migration.validationPending')}</p>}
      {migration.status === 'MIGRATION_FAILED' && <p className="mt-2 text-sm text-destructive" role="alert">{translate('integrations.instagram.migration.failedHint')}</p>}
      <div className="mt-3 flex flex-wrap items-center gap-2">
        <Button className="min-h-11" disabled={!!pending || isFetching} onClick={() => void refetch()}>
          {isFetching && <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" />}{translate('integrations.instagram.migration.refresh')}
        </Button>
        {data?.unifiedEnabled && !migration.canActivate && <Button className="min-h-11" disabled={!!pending || !data.enabled || isError} onClick={() => void connect('UNIFIED_LOGIN')}>
          {pending === 'unified' && <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" />}
          {pending === 'unified' ? translate('auth.loggingIn') : translate('integrations.instagram.migration.retry')}
        </Button>}
        <Button variant="primary" className="min-h-11" disabled={!!pending || !data?.unifiedEnabled || !migration.canActivate || isError} onClick={() => void changeMigration('activate')}>
          {pending === 'activate' && <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" />}{translate('integrations.instagram.migration.activate')}
        </Button>
      </div>
    </div>}
  </section>;
}
