'use client';

import { useI18n } from '@/lib/i18n';
import { Button, Input, Badge } from '@/components/ui/commerce';
import { SettingsSkeleton } from '@/components/skeletons/SettingsSkeleton';
import React, { useEffect, useRef, useState, useTransition } from 'react';
import api, { authStorage, ProfileResponse, UpdateProfileRequest } from '@/lib/api';
import { isValidPersonalPhone } from '@/lib/phone';
import {
  cacheProfileSnapshot,
  fetchSellerProfile,
  getCachedSellerProfile,
  invalidateSellerProfileCache,
  PROFILE_REFRESH_EVENT,
  type ProfileRefreshDetail,
} from '@/lib/sellerProfile';
import { useAuthSession } from '@/hooks/useAuthSession';
import { toastSuccess } from '@/lib/appToast';
import { WhatsAppSettingsControls } from '@/components/WhatsAppDegradedMode';
import { InstagramSettingsControls } from '@/components/InstagramSettingsControls';
import { formatMoroccanPhone } from '@/app/dashboard/orders/orderUtils';
import {
  User,
  Mail,
  Phone,
  Shield,
  Save,
  Loader2,
  CheckCircle2,
  AlertCircle,
  Link2,
  CreditCard,
  Info,
  Lock,
} from 'lucide-react';

// Helper to format Moroccan/Intl numbers cleanly once (e.g., 212658957078 -> 0658 95 70 78)
function formatPhoneForDisplay(val: string): string {
  if (!val) return '';
  const d = val.replace(/\D/g, '');
  if (d.startsWith('212') && d.length === 12) {
    return `0${d.substring(3, 4)}${d.substring(4, 6)} ${d.substring(6, 8)} ${d.substring(8, 10)} ${d.substring(10, 12)}`;
  }
  return val;
}

export default function SettingsPage() {
  const { t: translate } = useI18n();
  const session = useAuthSession();
  const initialCachedProfile = getCachedSellerProfile();
  const [profile, setProfile] = useState<ProfileResponse | null>(initialCachedProfile);
  const [formData, setFormData] = useState<UpdateProfileRequest>({
    name: initialCachedProfile?.name || '',
    personalPhone: initialCachedProfile?.personalPhone ? formatPhoneForDisplay(initialCachedProfile.personalPhone) : '',
    currentPassword: '',
  });
  const [fieldErrors, setFieldErrors] = useState<{
    name?: 'settings.validation.nameRequired';
    personalPhone?: 'settings.validation.phoneInvalid';
  }>({});
  const [isInitialLoading, setIsInitialLoading] = useState(!initialCachedProfile);
  const hasLoadedOnceRef = useRef(Boolean(initialCachedProfile));
  const [error, setError] = useState<'settings.loadFailed' | 'settings.saveFailed' | null>(null);
  const [success, setSuccess] = useState<'settings.saved' | null>(null);
  const [isPending, startTransition] = useTransition();
  const [activeSection, setActiveSection] = useState<'channel-connections' | 'profile-details' | 'subscription-plan'>('channel-connections');
  const [togglingChannel, setTogglingChannel] = useState<'WHATSAPP' | 'INSTAGRAM' | null>(null);

  const handleChannelAiToggle = async (channel: 'WHATSAPP' | 'INSTAGRAM', enabled: boolean) => {
    const previousProfile = profile;
    setTogglingChannel(channel);
    setError(null);
    // Optimistically update the switch immediately with zero screen flash
    setProfile((prev) =>
      prev
        ? {
            ...prev,
            ...(channel === 'WHATSAPP' ? { whatsappAiEnabled: enabled } : { instagramAiEnabled: enabled }),
          }
        : prev,
    );
    try {
      const response = await api.patch<ProfileResponse>(`/api/auth/channel-ai/${channel}?enabled=${enabled}`);
      if (!authStorage.isCurrentSession(session)) return;
      setProfile(response.data);
      cacheProfileSnapshot(response.data);
      invalidateSellerProfileCache();
      void fetchSellerProfile(true, { force: true }).catch(() => {});
    } catch {
      if (!authStorage.isCurrentSession(session)) return;
      setProfile(previousProfile);
      setError('settings.saveFailed');
    } finally {
      if (authStorage.isCurrentSession(session)) setTogglingChannel(null);
    }
  };

  useEffect(() => {
    const handleScroll = () => {
      const sections = ['channel-connections', 'profile-details', 'subscription-plan'] as const;
      for (const sectionId of sections) {
        const el = document.getElementById(sectionId);
        if (el) {
          const rect = el.getBoundingClientRect();
          if (rect.top <= 200 && rect.bottom >= 100) {
            setActiveSection(sectionId);
            break;
          }
        }
      }
    };
    window.addEventListener('scroll', handleScroll, { passive: true });
    return () => window.removeEventListener('scroll', handleScroll);
  }, []);

  const scrollToSection = (e: React.MouseEvent<HTMLAnchorElement>, sectionId: 'channel-connections' | 'profile-details' | 'subscription-plan') => {
    e.preventDefault();
    setActiveSection(sectionId);
    const el = document.getElementById(sectionId);
    if (el) {
      el.scrollIntoView({ behavior: 'smooth', block: 'start' });
      window.history.replaceState(null, '', `#${sectionId}`);
    }
  };

  useEffect(() => {
    const controller = new AbortController();
    const cached = getCachedSellerProfile();
    if (cached) {
      setProfile(cached);
      if (!hasLoadedOnceRef.current) {
        setFormData({
          name: cached.name || '',
          personalPhone: cached.personalPhone ? formatPhoneForDisplay(cached.personalPhone) : '',
          currentPassword: '',
        });
      }
      hasLoadedOnceRef.current = true;
      setIsInitialLoading(false);
    } else if (!hasLoadedOnceRef.current) {
      setIsInitialLoading(true);
    }

    const onProfileRefresh = (event: Event) => {
      const detail = (event as CustomEvent<ProfileRefreshDetail>).detail;
      if (!detail?.profile || !authStorage.isCurrentSession(session) || detail.sellerId !== session.sellerId) return;
      const wasLoaded = hasLoadedOnceRef.current;
      setProfile(detail.profile);
      if (!wasLoaded) {
        setFormData({
          name: detail.profile.name || '',
          personalPhone: detail.profile.personalPhone ? formatPhoneForDisplay(detail.profile.personalPhone) : '',
          currentPassword: '',
        });
      }
      hasLoadedOnceRef.current = true;
      setIsInitialLoading(false);
    };
    window.addEventListener(PROFILE_REFRESH_EVENT, onProfileRefresh);

    void fetchSellerProfile(false, { signal: controller.signal }).then((loaded) => {
      if (controller.signal.aborted || !authStorage.isCurrentSession(session)) return;
      if (loaded) {
        const wasLoaded = hasLoadedOnceRef.current;
        setProfile(loaded);
        if (!wasLoaded) {
          setFormData({
            name: loaded.name || '',
            personalPhone: loaded.personalPhone ? formatPhoneForDisplay(loaded.personalPhone) : '',
            currentPassword: '',
          });
        }
        hasLoadedOnceRef.current = true;
      }
    }).catch(() => {
      if (controller.signal.aborted || !authStorage.isCurrentSession(session)) return;
      if (!hasLoadedOnceRef.current) setError('settings.loadFailed');
    }).finally(() => {
      if (!controller.signal.aborted && authStorage.isCurrentSession(session)) {
        setIsInitialLoading(false);
      }
    });
    return () => {
      window.removeEventListener(PROFILE_REFRESH_EVENT, onProfileRefresh);
      controller.abort();
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [session.sellerId, session.generation]);

  function handleInputChange(e: React.ChangeEvent<HTMLInputElement>) {
    const { name, value } = e.target;
    setFormData((prev) => ({ ...prev, [name]: value }));
    setFieldErrors((prev) => ({ ...prev, [name]: undefined }));
    setError(null);
    setSuccess(null);
  }

  function handleSubmit(e: React.FormEvent) {
    e.preventDefault();
    setError(null);
    setSuccess(null);

    const nextErrors: typeof fieldErrors = {};
    if (!formData.name.trim()) {
      nextErrors.name = 'settings.validation.nameRequired';
    }
    const trimmedPhone = (formData.personalPhone || '').trim();
    if (trimmedPhone && !isValidPersonalPhone(trimmedPhone)) {
      nextErrors.personalPhone = 'settings.validation.phoneInvalid';
    }
    if (nextErrors.name || nextErrors.personalPhone) {
      setFieldErrors(nextErrors);
      return;
    }

    startTransition(async () => {
      try {
        const response = await api.put<ProfileResponse>('/api/auth/profile', {
          ...formData,
          personalPhone: trimmedPhone,
        });
        if (!authStorage.isCurrentSession(session)) return;
        setProfile(response.data);
        cacheProfileSnapshot(response.data);
        setSuccess('settings.saved');
        toastSuccess('settings.saved');

        setFormData((prev) => ({
          ...prev,
          personalPhone: response.data.personalPhone ? formatPhoneForDisplay(response.data.personalPhone) : '',
          currentPassword: '',
        }));

        localStorage.setItem('seller_name', response.data.name);
        window.dispatchEvent(new Event('profileUpdate'));
        void fetchSellerProfile(true, { force: true }).catch(() => {});
      } catch {
        if (!authStorage.isCurrentSession(session)) return;
        setError('settings.saveFailed');
      }
    });
  }

  if (isInitialLoading && !profile) {
    return <SettingsSkeleton />;
  }

  const normalizedEnteredPhone = (formData.personalPhone || '').replace(/\D/g, '').replace(/^0/, '212');
  const normalizedStoredPhone = (profile?.personalPhone || '').replace(/\D/g, '').replace(/^0/, '212');
  const phoneChanged = normalizedEnteredPhone !== normalizedStoredPhone;

  return (
    <div className="ui-page commerce-settings-page">
      <div className="commerce-settings-grid">
        <nav className="commerce-settings-nav" aria-label={translate('settings.sections')}>
          {(
            [
              { id: 'channel-connections', icon: Link2, label: translate('settings.connections') },
              { id: 'profile-details', icon: User, label: translate('settings.profile') },
              { id: 'subscription-plan', icon: CreditCard, label: translate('settings.subscription') },
            ] as const
          ).map((item) => {
            const Icon = item.icon;
            const active = activeSection === item.id;
            return (
              <a
                key={item.id}
                href={`#${item.id}`}
                data-active={active}
                onClick={(e) => scrollToSection(e, item.id)}
                className={`relative flex items-center gap-2.5 rounded-lg px-3 py-2 text-sm transition-colors ${
                  active
                    ? 'bg-[#0F3D3E]/10 dark:bg-emerald-500/15 text-[#0F3D3E] dark:text-emerald-300 font-semibold'
                    : 'text-muted-foreground hover:bg-muted hover:text-foreground'
                }`}
              >
                <Icon className="h-4 w-4 shrink-0" aria-hidden="true" />
                <span>{item.label}</span>
              </a>
            );
          })}
        </nav>

        <div className="min-w-0 space-y-6">
          <section id="channel-connections" className="commerce-settings-connections" aria-labelledby="connections-title">
            <div className="commerce-panel-heading">
              <h2 id="connections-title">{translate('settings.connections')}</h2>
              <p>{translate('settings.connectionsHint')}</p>
            </div>
            <WhatsAppSettingsControls
              phoneNumber={profile?.personalPhone ? formatMoroccanPhone(profile.personalPhone) : null}
              aiEnabled={profile?.whatsappAiEnabled ?? true}
              onToggleAi={(enabled) => void handleChannelAiToggle('WHATSAPP', enabled)}
              isTogglingAi={togglingChannel === 'WHATSAPP'}
            />
            <InstagramSettingsControls
              aiEnabled={profile?.instagramAiEnabled ?? true}
              onToggleAi={(enabled) => void handleChannelAiToggle('INSTAGRAM', enabled)}
              isTogglingAi={togglingChannel === 'INSTAGRAM'}
            />
          </section>

          {/* Profile Form Card */}
          <section id="profile-details" className="ui-card scroll-mt-6 p-5 sm:p-6">
            <div className="mb-5 flex flex-wrap items-center justify-between gap-3">
              <h2 className="text-base font-semibold text-foreground">{translate('settings.personal')}</h2>
              {success && (
                <div className="flex items-center gap-2 rounded-full bg-emerald-500/10 px-3.5 py-1 text-xs font-semibold text-emerald-700 dark:text-emerald-300" role="status" aria-live="polite">
                  <CheckCircle2 className="h-4 w-4" />
                  {translate(success)}
                </div>
              )}
            </div>

            {error && (
              <div role="alert" className="mb-5 flex items-start gap-3 rounded-lg border border-destructive/20 bg-destructive/10 p-4 text-sm font-medium text-destructive">
                <AlertCircle className="mt-0.5 h-5 w-5 shrink-0" />
                <p>{translate(error)}</p>
              </div>
            )}

            <form onSubmit={handleSubmit} noValidate className="space-y-5">
              <div className="grid grid-cols-1 gap-5 sm:grid-cols-2">
                <div className="space-y-1.5">
                  <label htmlFor="name" className="text-sm font-medium text-foreground">
                    {translate('auth.name')}
                  </label>
                  <div className="relative group">
                    <User className="pointer-events-none absolute start-3.5 top-1/2 -translate-y-1/2 h-4 w-4 text-muted-foreground transition-colors group-focus-within:text-primary" />
                    <Input
                      id="name"
                      name="name"
                      type="text"
                      required
                      aria-invalid={!!fieldErrors.name}
                      aria-describedby={fieldErrors.name ? 'name-error' : undefined}
                      value={formData.name}
                      onChange={handleInputChange}
                      className="input-premium ps-10 w-full"
                      placeholder={translate('settings.namePlaceholder')}
                    />
                  </div>
                  {fieldErrors.name && (
                    <p id="name-error" role="alert" className="text-xs font-medium text-destructive">
                      {translate(fieldErrors.name)}
                    </p>
                  )}
                </div>

                <div className="space-y-1.5">
                  <label htmlFor="email" className="text-sm font-medium text-foreground">
                    {translate('auth.email')}
                  </label>
                  <div className="relative">
                    <Mail className="pointer-events-none absolute start-3.5 top-1/2 -translate-y-1/2 h-4 w-4 text-muted-foreground" />
                    <Input
                      id="email"
                      type="email"
                      dir="ltr"
                      readOnly
                      value={profile?.email || ''}
                      aria-describedby="email-help"
                      className="input-premium ps-10 pe-10 w-full cursor-not-allowed select-all !bg-slate-100/80 dark:!bg-white/[0.04] !text-slate-500 dark:!text-slate-300 !border-slate-200/80 dark:!border-white/10"
                    />
                    <Lock className="pointer-events-none absolute end-3.5 top-1/2 -translate-y-1/2 h-4 w-4 text-muted-foreground" />
                  </div>
                  <p id="email-help" className="mt-1 flex items-center gap-1.5 text-xs text-muted-foreground">
                    <Lock className="h-3 w-3 shrink-0" />
                    <span>{translate('settings.emailHint')}</span>
                  </p>
                </div>

                <div className="space-y-1.5 sm:col-span-2">
                  <label htmlFor="personalPhone" className="text-sm font-medium text-foreground">
                    <bdi>{translate('settings.whatsappPhone')}</bdi>
                  </label>
                  <div className="relative group" dir="ltr">
                    <Phone className="pointer-events-none absolute start-3.5 top-1/2 -translate-y-1/2 h-4 w-4 text-muted-foreground transition-colors group-focus-within:text-primary" />
                    <Input
                      id="personalPhone"
                      name="personalPhone"
                      type="tel"
                      dir="ltr"
                      aria-invalid={!!fieldErrors.personalPhone}
                      aria-describedby={fieldErrors.personalPhone ? 'phone-error' : 'phone-help'}
                      value={formData.personalPhone}
                      onChange={handleInputChange}
                      className="input-premium font-mono tabular-nums ps-10 w-full"
                      placeholder="+212600000000"
                    />
                  </div>
                  {fieldErrors.personalPhone ? (
                    <p id="phone-error" role="alert" className="text-xs font-medium text-destructive">
                      {translate(fieldErrors.personalPhone)}
                    </p>
                  ) : (
                    <p id="phone-help" className="text-xs text-muted-foreground">
                      {translate('settings.phoneHelper')}
                    </p>
                  )}
                </div>

                {phoneChanged && (
                  <div className="space-y-2 sm:col-span-2 pt-1">
                    <div className="mb-2 flex items-center gap-2 rounded-xl border border-amber-500/25 bg-amber-500/10 p-3 text-xs font-semibold text-amber-800 dark:text-amber-300">
                      <Shield className="h-4 w-4 shrink-0" />
                      {translate('settings.phoneConfirmation')}
                    </div>
                    <div className="flex items-center justify-between">
                      <label htmlFor="currentPassword" className="text-sm font-medium text-foreground">
                        {translate('settings.currentPassword')}
                      </label>
                      <span className="rounded bg-amber-500/15 px-2 py-0.5 text-xs font-bold uppercase text-amber-800 dark:text-amber-300">
                        {translate('settings.verification')}
                      </span>
                    </div>
                    <Input
                      id="currentPassword"
                      name="currentPassword"
                      type="password"
                      dir="ltr"
                      required
                      value={formData.currentPassword}
                      onChange={handleInputChange}
                      className="input-premium w-full"
                      placeholder={translate('settings.passwordPlaceholder')}
                    />
                  </div>
                )}
              </div>

              <div className="commerce-form-footer justify-end">
                <Button type="submit" variant="primary" disabled={isPending}>
                  {isPending ? (
                    <>
                      <Loader2 className="h-4 w-4 animate-spin" />
                      {translate('auth.saving')}
                    </>
                  ) : (
                    <>
                      <Save className="h-4 w-4" />
                      {translate('settings.save')}
                    </>
                  )}
                </Button>
              </div>
            </form>
          </section>

          {/* Subscription Info Card */}
          <section id="subscription-plan" className="ui-card scroll-mt-6 p-5 sm:p-6">
            <div className="flex items-start gap-4">
              <div className="flex h-11 w-11 shrink-0 items-center justify-center rounded-xl bg-accent text-primary dark:bg-emerald-500/15 dark:text-emerald-400">
                <Shield className="h-5 w-5" />
              </div>
              <div className="min-w-0 flex-1">
                <div className="flex flex-wrap items-center gap-2.5">
                  <h2 className="text-base font-semibold text-foreground">{translate('settings.subscription')}</h2>
                  <Badge tone="success" className="font-bold tracking-wide">
                    {translate('settings.active')}
                  </Badge>
                </div>
                <p className="mt-1 text-sm text-muted-foreground">
                  {translate('settings.currentPlan')}{' '}
                  <span className="font-bold text-primary">
                    {translate(profile?.plan === 'PRO' ? 'settings.plan.pro' : profile?.plan === 'STARTER' ? 'settings.plan.starter' : 'settings.plan.free')}
                  </span>.
                </p>

                <div className="mt-4 flex items-center gap-2.5 rounded-xl border border-border bg-muted/40 p-3 text-xs sm:text-sm text-muted-foreground">
                  <Info className="h-4 w-4 shrink-0 text-primary" aria-hidden="true" />
                  <span>{translate('settings.billingHint')}</span>
                </div>
              </div>
            </div>
          </section>
        </div>
      </div>
    </div>
  );
}
