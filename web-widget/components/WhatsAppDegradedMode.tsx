'use client';

import { useI18n } from '@/lib/i18n';

import React, { useEffect, useRef, useState } from 'react';
import Link from 'next/link';
import Image from 'next/image';
import { AlertTriangle, Info, Loader2, MessageCircle, RefreshCw, X } from 'lucide-react';
import { useQueryClient } from '@tanstack/react-query';
import api, { authStorage, type WhatsAppOnboardingResponse } from '@/lib/api';
import { useWhatsAppStatus } from '@/hooks/useWhatsAppStatus';
import { useWhatsAppActionCooldown } from '@/hooks/useWhatsAppActionCooldown';
import { useAuthSession } from '@/hooks/useAuthSession';
import { getWhatsAppRetryUntil, recordWhatsAppRateLimit } from '@/lib/whatsappActionCooldown';
import { invalidateSellerProfileCache } from '@/lib/sellerProfile';
import { useDialogFocus } from '@/hooks/useDialogFocus';
import { Badge, Button, Switch } from '@/components/ui/commerce';
import { getConnectivityLabel, requestWhatsAppReconnect, toQrImageSrc, WHATSAPP_RECONNECT_EVENT } from '@/lib/whatsappConnectivity';

export function WhatsAppDegradedMode() {
  const { t: translate, formatNumber, formatDate } = useI18n();
  const { whatsappStatus, isLoading, isError } = useWhatsAppStatus();
  const queryClient = useQueryClient();
  const bannerRef = useRef<HTMLDivElement>(null);
  const [dialogOpen, setDialogOpen] = useState(false);
  const [isReconnecting, setIsReconnecting] = useState(false);
  const [qrCode, setQrCode] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const reconnectingRef = useRef(false);
  const retrySeconds = useWhatsAppActionCooldown();
  const { generation } = useAuthSession();
  useDialogFocus('whatsapp-reconnect-title', dialogOpen);

  useEffect(() => {
    setDialogOpen(false);
    setQrCode(null);
    setError(null);
    setIsReconnecting(false);
    reconnectingRef.current = false;
  }, [generation]);

  useEffect(() => {
    const banner = bannerRef.current;
    if (!banner) return;
    const shell = banner.parentElement;
    const resize = () => shell?.style.setProperty('--whatsapp-banner-height', `${banner.getBoundingClientRect().height}px`);
    resize();
    const observer = new ResizeObserver(resize);
    observer.observe(banner);
    return () => {
      observer.disconnect();
      shell?.style.removeProperty('--whatsapp-banner-height');
    };
  }, [isLoading, isError, whatsappStatus.whatsappConnected]);

  useEffect(() => {
    if (whatsappStatus.whatsappConnected) {
      setDialogOpen(false);
      setQrCode(null);
    }
  }, [whatsappStatus.whatsappConnected]);

  useEffect(() => {
    const reconnect = async () => {
      if (reconnectingRef.current || getWhatsAppRetryUntil() > Date.now()) return;
      const session = authStorage.getSessionSnapshot();
      setDialogOpen(true);
      setError(null);
      setQrCode(null);
      setIsReconnecting(true);
      reconnectingRef.current = true;
      try {
        const response = await api.post<WhatsAppOnboardingResponse>('/api/auth/whatsapp/reconnect');
        if (!authStorage.isCurrentSession(session)) return;
        setQrCode(response.data.qrCodeBase64);
        setError(response.data.errorMessage ? 'integrations.whatsapp.setupFailed' : null);
        invalidateSellerProfileCache();
        await queryClient.invalidateQueries({ queryKey: ['settings', 'whatsapp-status', session.sellerId] }, { cancelRefetch: false });
      } catch (requestError) {
        if (!authStorage.isCurrentSession(session)) return;
        setError(recordWhatsAppRateLimit(requestError)
          ? 'integrations.whatsapp.rateLimit'
          : 'integrations.whatsapp.reconnectFailed');
      } finally {
        if (authStorage.isCurrentSession(session)) {
          setIsReconnecting(false);
          reconnectingRef.current = false;
        }
      }
    };
    window.addEventListener(WHATSAPP_RECONNECT_EVENT, reconnect);
    return () => window.removeEventListener(WHATSAPP_RECONNECT_EVENT, reconnect);
  }, [queryClient]);

  useEffect(() => {
    if (!dialogOpen) return;
    const onEscape = (event: KeyboardEvent) => { if (event.key === 'Escape') setDialogOpen(false); };
    window.addEventListener('keydown', onEscape);
    return () => window.removeEventListener('keydown', onEscape);
  }, [dialogOpen]);

  const state = whatsappStatus.connectivityState;
  const manual = state === 'DISCONNECTED_MANUAL';
  const shownQrCode = whatsappStatus.whatsappQrcode ?? qrCode;
  const connectedAt = whatsappStatus.lastConnectedAt ? new Date(whatsappStatus.lastConnectedAt) : null;
  const lastConnected = connectedAt && Number.isFinite(connectedAt.getTime())
    ? formatDate(connectedAt, { day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit' })
    : null;

  return <>
    {!isLoading && !isError && !whatsappStatus.whatsappConnected && <div ref={bannerRef}
      className={`whatsapp-degraded-banner ${manual ? 'whatsapp-degraded-banner--manual' : ''}`} role="status" aria-live="polite">
      {manual ? <Info className="h-4 w-4 shrink-0" aria-hidden="true" /> : <AlertTriangle className="h-4 w-4 shrink-0" aria-hidden="true" />}
      <div className="min-w-0 flex-1">
        <p className="text-sm font-semibold">{getConnectivityLabel(state, translate)}</p>
        <p className="text-xs text-muted-foreground">{translate('integrations.whatsapp.history')}{lastConnected && <span className="hidden sm:inline"> {translate('integrations.whatsapp.lastConnected')}{lastConnected}.</span>}</p>
      </div>
      <Button onClick={requestWhatsAppReconnect} className="min-h-11 shrink-0" disabled={isReconnecting || retrySeconds > 0} aria-label={translate('integrations.whatsapp.reconnect')}>
        <RefreshCw className="h-4 w-4" aria-hidden="true" /><span>{retrySeconds > 0 ? translate('integrations.retrySeconds', { count: formatNumber(retrySeconds) }) : translate('integrations.reconnect')}</span>
      </Button>
      <Link href="/dashboard/settings" className="hidden min-h-11 items-center px-2 text-sm font-medium underline sm:flex">{translate('settings.title')}</Link>
    </div>}
    {dialogOpen && <div className="fixed inset-0 z-[80] flex items-center justify-center bg-slate-950/40 p-4" onClick={() => setDialogOpen(false)}>
      <section role="dialog" aria-modal="true" aria-labelledby="whatsapp-reconnect-title" className="whatsapp-reconnect-dialog ui-card w-full max-w-sm p-5" onClick={event => event.stopPropagation()}>
        <div className="flex items-center justify-between gap-3">
          <h2 id="whatsapp-reconnect-title" className="text-lg font-semibold">{translate('integrations.whatsapp.reconnect')}</h2>
          <Button variant="ghost" className="h-11 w-11 shrink-0 p-0" aria-label={translate('integrations.whatsapp.close')} onClick={() => setDialogOpen(false)}><X className="h-5 w-5" /></Button>
        </div>
        {error ? <p role="alert" className="mt-3 text-sm text-destructive">{translate(error)}</p> : <p className="mt-3 text-sm text-muted-foreground">{translate('integrations.whatsapp.scanInstructions')}</p>}
        {shownQrCode && !error ? <Image unoptimized width={224} height={224} className="mx-auto mt-4 h-56 w-56" src={toQrImageSrc(shownQrCode)} alt={translate('integrations.whatsapp.qrAlt')} /> : !error && <p role="status" className="mt-5 flex items-center justify-center gap-2 text-sm"><Loader2 className="h-4 w-4 animate-spin" />{isReconnecting ? translate('integrations.preparing') : translate('integrations.qr.waiting')}</p>}
        {error && <Button className="mt-4 min-h-11" onClick={requestWhatsAppReconnect} disabled={isReconnecting || retrySeconds > 0}>{retrySeconds > 0 ? translate('integrations.retrySeconds', { count: formatNumber(retrySeconds) }) : translate('integrations.retry')}</Button>}
      </section>
    </div>}
  </>;
}

export function WhatsAppSettingsControls({
  phoneNumber = null,
  aiEnabled = true,
  onToggleAi,
  isTogglingAi = false,
}: {
  phoneNumber?: string | null;
  aiEnabled?: boolean;
  onToggleAi?: (enabled: boolean) => void;
  isTogglingAi?: boolean;
} = {}) {
  const { t: translate, formatNumber } = useI18n();
  const { whatsappStatus, isLoading, isError } = useWhatsAppStatus();
  const queryClient = useQueryClient();
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const retrySeconds = useWhatsAppActionCooldown();
  const { generation } = useAuthSession();
  useEffect(() => {
    setPending(false);
    setError(null);
  }, [generation]);
  const disconnect = async () => {
    if (pending || getWhatsAppRetryUntil() > Date.now() || !window.confirm(translate('integrations.whatsapp.disconnectConfirm'))) return;
    const session = authStorage.getSessionSnapshot();
    setPending(true);
    setError(null);
    try {
      const response = await api.post<{ providerDisconnected: boolean; errorMessage: string | null }>('/api/auth/whatsapp/disconnect');
      if (!authStorage.isCurrentSession(session)) return;
      setError(response.data.errorMessage ? 'integrations.whatsapp.setupFailed' : null);
      invalidateSellerProfileCache();
      await queryClient.invalidateQueries({ queryKey: ['settings', 'whatsapp-status', session.sellerId] }, { cancelRefetch: false });
      await queryClient.invalidateQueries({ queryKey: ['dashboard', 'overview', session.sellerId] }, { cancelRefetch: false });
    } catch (requestError) {
      if (!authStorage.isCurrentSession(session)) return;
      setError(recordWhatsAppRateLimit(requestError)
        ? 'integrations.whatsapp.rateLimit'
        : 'integrations.whatsapp.disconnectFailed');
    } finally { if (authStorage.isCurrentSession(session)) setPending(false); }
  };
  return <section id="whatsapp-integration" className="ui-card mb-6 flex flex-wrap items-center justify-between gap-3 p-4" aria-labelledby="whatsapp-settings-title">
    <div className="flex min-w-0 flex-1 basis-64 items-start gap-3">
      <div className="flex w-9 h-9 shrink-0 items-center justify-center rounded-lg border border-border bg-muted/50 text-primary dark:text-emerald-400">
        <MessageCircle className="h-4.5 w-4.5" aria-hidden="true" />
      </div>
      <div className="min-w-0">
        <div className="flex flex-wrap items-center gap-2">
          <h2 id="whatsapp-settings-title" className="text-base font-semibold text-foreground">{translate('integrations.whatsapp.channel')}</h2>
          {!isLoading && !isError && (
            whatsappStatus.whatsappConnected ? (
              <Badge tone="success">
                <span aria-hidden="true" className="h-1.5 w-1.5 shrink-0 rounded-full bg-current" />
                {translate('integrations.whatsapp.status.connected')}
              </Badge>
            ) : (
              <Badge tone={whatsappStatus.connectivityState === 'DISCONNECTED_MANUAL' ? 'neutral' : 'warning'}>
                {getConnectivityLabel(whatsappStatus.connectivityState, translate)}
              </Badge>
            )
          )}
        </div>
        {phoneNumber ? (
          <p className="mt-1 text-sm text-muted-foreground font-mono tabular-nums">
            <bdi dir="ltr" className="[unicode-bidi:isolate]">{phoneNumber}</bdi>
          </p>
        ) : !isLoading && !isError ? (
          <p className="mt-1 text-sm text-muted-foreground">{getConnectivityLabel(whatsappStatus.connectivityState, translate)}</p>
        ) : null}
        {isLoading && <p className="mt-1 text-sm text-muted-foreground" role="status">{translate('integrations.checking')}</p>}
        {isError && <p className="mt-1 text-sm text-muted-foreground" role="alert">{translate('integrations.statusUnavailable')}</p>}
        {error && <p role="alert" className="mt-2 text-sm text-destructive">{translate(error)}</p>}
      </div>
    </div>
    <div className="flex flex-wrap items-center gap-2">
      {error && whatsappStatus.connectivityState === 'DISCONNECTED_MANUAL' && <Button className="min-h-10" disabled={pending || retrySeconds > 0} onClick={disconnect}>{retrySeconds > 0 ? translate('integrations.retrySeconds', { count: formatNumber(retrySeconds) }) : pending ? translate('integrations.disconnecting') : translate('integrations.whatsapp.retryDisconnect')}</Button>}
      {whatsappStatus.whatsappConnected ? <Button className="min-h-10" disabled={pending || isLoading || retrySeconds > 0} onClick={disconnect}>{retrySeconds > 0 ? translate('integrations.retrySeconds', { count: formatNumber(retrySeconds) }) : pending ? translate('integrations.disconnecting') : translate('integrations.whatsapp.disconnect')}</Button> : <Button className="min-h-10" disabled={pending || isLoading || isError || retrySeconds > 0} onClick={requestWhatsAppReconnect}>{retrySeconds > 0 ? translate('integrations.retrySeconds', { count: formatNumber(retrySeconds) }) : translate('integrations.whatsapp.reconnect')}</Button>}
    </div>
    {onToggleAi && (
      <div className={`w-full border-t pt-3 mt-1 flex flex-wrap items-center justify-between gap-3 transition-colors ${
        aiEnabled
          ? 'border-border/60'
          : 'rounded-lg bg-amber-50/40 border-amber-200/70 dark:bg-amber-500/10 dark:border-amber-500/25 px-3 pb-2.5'
      }`}>
        <div className="min-w-0 flex-1">
          <div className="flex flex-wrap items-center gap-2">
            <span className="text-sm font-semibold text-foreground">
              {translate('settings.channelAi.title')}
            </span>
            <span className={`inline-flex items-center gap-1.5 px-2.5 py-0.5 rounded-full text-xs font-medium border ${
              aiEnabled
                ? 'bg-[var(--badge-success-bg)] text-[var(--badge-success-text)] border-[var(--badge-success-border)]'
                : 'bg-amber-50 text-amber-800 border-amber-200/90 dark:bg-amber-500/15 dark:text-amber-300 dark:border-amber-500/25'
            }`}>
              <span
                aria-hidden="true"
                className={`h-1.5 w-1.5 shrink-0 rounded-full ${aiEnabled ? 'bg-emerald-500' : 'bg-amber-500'}`}
              />
              {translate(aiEnabled ? 'settings.channelAi.active' : 'settings.channelAi.paused')}
            </span>
          </div>
          <p className="mt-1 text-xs text-muted-foreground">
            {translate('settings.channelAi.whatsappHint')}
          </p>
        </div>
        <Switch
          checked={aiEnabled}
          loading={isTogglingAi}
          onCheckedChange={onToggleAi}
          ariaLabel={translate('settings.channelAi.toggleAria')}
        />
      </div>
    )}
  </section>;
}
