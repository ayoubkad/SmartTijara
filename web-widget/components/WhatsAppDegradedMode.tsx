'use client';

import { useI18n } from '@/lib/i18n';

import React, { useEffect, useRef, useState } from 'react';
import Link from 'next/link';
import Image from 'next/image';
import { AlertTriangle, Info, Loader2, RefreshCw, X } from 'lucide-react';
import { useQueryClient } from '@tanstack/react-query';
import api, { authStorage, type WhatsAppOnboardingResponse } from '@/lib/api';
import { useWhatsAppStatus } from '@/hooks/useWhatsAppStatus';
import { useWhatsAppActionCooldown } from '@/hooks/useWhatsAppActionCooldown';
import { useAuthSession } from '@/hooks/useAuthSession';
import { getWhatsAppRetryUntil, recordWhatsAppRateLimit } from '@/lib/whatsappActionCooldown';
import { invalidateSellerProfileCache } from '@/lib/sellerProfile';
import { useDialogFocus } from '@/hooks/useDialogFocus';
import { Button } from '@/components/ui/commerce';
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
  aiEnabled = true,
  onToggleAi,
  isTogglingAi = false,
}: {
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
  return <section className="ui-card mb-6 flex flex-wrap items-center justify-between gap-3 p-4" aria-labelledby="whatsapp-settings-title">
    <div className="min-w-0">
      <h2 id="whatsapp-settings-title" className="text-base font-semibold">{translate('integrations.whatsapp.channel')}</h2>
      <p className="mt-1 text-sm text-muted-foreground">{isLoading ? translate('integrations.checking') : isError ? translate('integrations.statusUnavailable') : getConnectivityLabel(whatsappStatus.connectivityState, translate)}</p>
      {error && <p role="alert" className="mt-2 text-sm text-destructive">{translate(error)}</p>}
    </div>
    <div className="flex flex-wrap gap-2">
      {error && whatsappStatus.connectivityState === 'DISCONNECTED_MANUAL' && <Button className="min-h-11" disabled={pending || retrySeconds > 0} onClick={disconnect}>{retrySeconds > 0 ? translate('integrations.retrySeconds', { count: formatNumber(retrySeconds) }) : pending ? translate('integrations.disconnecting') : translate('integrations.whatsapp.retryDisconnect')}</Button>}
      {whatsappStatus.whatsappConnected ? <Button className="min-h-11" disabled={pending || isLoading || retrySeconds > 0} onClick={disconnect}>{retrySeconds > 0 ? translate('integrations.retrySeconds', { count: formatNumber(retrySeconds) }) : pending ? translate('integrations.disconnecting') : translate('integrations.whatsapp.disconnect')}</Button> : <Button className="min-h-11" disabled={pending || isLoading || isError || retrySeconds > 0} onClick={requestWhatsAppReconnect}>{retrySeconds > 0 ? translate('integrations.retrySeconds', { count: formatNumber(retrySeconds) }) : translate('integrations.whatsapp.reconnect')}</Button>}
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
            {translate('settings.channelAi.whatsappHint')}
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
  </section>;
}
