'use client';

import { useI18n } from '@/lib/i18n';

import { PageHeader, Button, Input, Badge } from '@/components/ui/commerce';
import { SettingsSkeleton } from '@/components/skeletons/SettingsSkeleton';
import React, { useEffect, useState, useTransition } from 'react';
import api, { authStorage, ProfileResponse, UpdateProfileRequest } from '@/lib/api';
import { fetchSellerProfile, invalidateSellerProfileCache } from '@/lib/sellerProfile';
import { useAuthSession } from '@/hooks/useAuthSession';
import { WhatsAppSettingsControls } from '@/components/WhatsAppDegradedMode';
import { InstagramSettingsControls } from '@/components/InstagramSettingsControls';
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
  Lock
} from 'lucide-react';


export default function SettingsPage() {
  const { t: translate } = useI18n();
  const session = useAuthSession();
  const [profile, setProfile] = useState<ProfileResponse | null>(null);
  const [formData, setFormData] = useState<UpdateProfileRequest>({
    name: '',
    personalPhone: '',
    currentPassword: '',
  });
  const [isLoading, setIsLoading] = useState(true);
  const [error, setError] = useState<'settings.loadFailed' | 'settings.saveFailed' | null>(null);
  const [success, setSuccess] = useState<'settings.saved' | null>(null);
  const [isPending, startTransition] = useTransition();
  const [activeSection, setActiveSection] = useState<'channel-connections' | 'profile-details' | 'subscription-plan'>('channel-connections');
  const [togglingChannel, setTogglingChannel] = useState<'WHATSAPP' | 'INSTAGRAM' | null>(null);

  const handleChannelAiToggle = async (channel: 'WHATSAPP' | 'INSTAGRAM', enabled: boolean) => {
    setTogglingChannel(channel);
    setError(null);
    try {
      const response = await api.patch<ProfileResponse>(`/api/auth/channel-ai/${channel}?enabled=${enabled}`);
      if (!authStorage.isCurrentSession(session)) return;
      setProfile(response.data);
      invalidateSellerProfileCache();
      void fetchSellerProfile(true, { force: true }).catch(() => {});
    } catch {
      if (!authStorage.isCurrentSession(session)) return;
      setError('settings.saveFailed');
    } finally {
      if (authStorage.isCurrentSession(session)) setTogglingChannel(null);
    }
  };

  // Helper to format Moroccan/Intl numbers for display (e.g., 212658957078 -> 0658 95 70 78)
  const formatPhoneForDisplay = (val: string) => {
    if (!val) return '';
    let d = val.replace(/\D/g, '');
    if (d.startsWith('212') && d.length === 12) {
      return `0${d.substring(3, 4)}${d.substring(4, 6)} ${d.substring(6, 8)} ${d.substring(8, 10)} ${d.substring(10, 12)}`;
    }
    return val;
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
    setProfile(null);
    setError(null);
    setSuccess(null);
    setIsLoading(true);
    void fetchSellerProfile(false, { force: true, signal: controller.signal }).then((profile) => {
      if (controller.signal.aborted || !authStorage.isCurrentSession(session)) return;
      setProfile(profile);
      setFormData({
        name: profile?.name || '',
        personalPhone: profile?.personalPhone || '',
        currentPassword: '',
      });
    }).catch((err) => {
      if (controller.signal.aborted || !authStorage.isCurrentSession(session)) return;

      setError('settings.loadFailed');
    }).finally(() => {
      if (!controller.signal.aborted && authStorage.isCurrentSession(session)) setIsLoading(false);
    });
    return () => controller.abort();
  }, [session]);

  function handleInputChange(e: React.ChangeEvent<HTMLInputElement>) {
    const { name, value } = e.target;
    setFormData(prev => ({ ...prev, [name]: value }));
    setError(null);
    setSuccess(null);
  }

  function handleSubmit(e: React.FormEvent) {
    e.preventDefault();
    setError(null);
    setSuccess(null);

    // If phone changed, maybe warn that password is good to have,
    // or just let the backend handle the verification.

    startTransition(async () => {
      try {
        const response = await api.put<ProfileResponse>('/api/auth/profile', formData);
        if (!authStorage.isCurrentSession(session)) return;
        setProfile(response.data);
        setSuccess('settings.saved');

        // Reset password field
        setFormData(prev => ({ ...prev, currentPassword: '' }));

        // Update local storage if name changed
        localStorage.setItem('seller_name', response.data.name);

        // Trigger a custom event to update the sidebar/header
        window.dispatchEvent(new Event('profileUpdate'));
        void fetchSellerProfile(true, { force: true }).catch(() => {});
      } catch (err) {
        if (!authStorage.isCurrentSession(session)) return;

        setError('settings.saveFailed');
      }
    });
  }

  if (isLoading) {
    return <SettingsSkeleton />;
  }

  return (
    <div className="ui-page commerce-settings-page">
      <PageHeader title={translate('settings.title')} description={translate('settings.description')} />

      <div className="commerce-settings-grid">
        <nav className="commerce-settings-nav" aria-label={translate('settings.sections')}>
          <a
            href="#channel-connections"
            onClick={(e) => scrollToSection(e, 'channel-connections')}
            className={`flex items-center gap-3 rounded-lg px-3 py-2.5 text-sm transition-colors ${
              activeSection === 'channel-connections'
                ? 'bg-[#0F3D3E]/8 text-[#0F3D3E] font-semibold border-s-2 border-[#0F3D3E]'
                : 'text-muted-foreground hover:bg-[#E3EFEF] hover:text-[#0F3D3E]'
            }`}
          >
            <Link2 className="h-4 w-4 shrink-0" aria-hidden="true" />
            <span>{translate('settings.connections')}</span>
          </a>
          <a
            href="#profile-details"
            onClick={(e) => scrollToSection(e, 'profile-details')}
            className={`flex items-center gap-3 rounded-lg px-3 py-2.5 text-sm transition-colors ${
              activeSection === 'profile-details'
                ? 'bg-[#0F3D3E]/8 text-[#0F3D3E] font-semibold border-s-2 border-[#0F3D3E]'
                : 'text-muted-foreground hover:bg-[#E3EFEF] hover:text-[#0F3D3E]'
            }`}
          >
            <User className="h-4 w-4 shrink-0" aria-hidden="true" />
            <span>{translate('settings.profile')}</span>
          </a>
          <a
            href="#subscription-plan"
            onClick={(e) => scrollToSection(e, 'subscription-plan')}
            className={`flex items-center gap-3 rounded-lg px-3 py-2.5 text-sm transition-colors ${
              activeSection === 'subscription-plan'
                ? 'bg-[#0F3D3E]/8 text-[#0F3D3E] font-semibold border-s-2 border-[#0F3D3E]'
                : 'text-muted-foreground hover:bg-[#E3EFEF] hover:text-[#0F3D3E]'
            }`}
          >
            <CreditCard className="h-4 w-4 shrink-0" aria-hidden="true" />
            <span>{translate('settings.subscription')}</span>
          </a>
        </nav>

        {/* Main Content Area */}
        <div className="min-w-0 space-y-6">
          <section id="channel-connections" className="commerce-settings-connections" aria-labelledby="connections-title">
            <div className="commerce-panel-heading">
              <h2 id="connections-title">{translate('settings.connections')}</h2>
              <p>{translate('settings.connectionsHint')}</p>
            </div>
            <WhatsAppSettingsControls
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
                <div className="flex items-center gap-2 rounded-full bg-success/10 px-4 py-1.5 text-sm font-semibold text-success " role="status" aria-live="polite">
                  <CheckCircle2 className="h-4 w-4" />
                  {translate(success)}
                </div>
              )}
            </div>

            {error && (
              <div role="alert" className="mb-6 flex items-start gap-3 rounded-lg bg-destructive/10 p-4 text-sm font-medium text-destructive border border-destructive/20">
                <AlertCircle className="mt-0.5 h-5 w-5 shrink-0" />
                <p>{translate(error)}</p>
              </div>
            )}

            <form onSubmit={handleSubmit} className="space-y-6">
              <div className="grid grid-cols-1 gap-6 sm:grid-cols-2">
                <div className="space-y-2">
                  <label htmlFor="name" className="text-sm font-medium text-slate-700">
                    {translate('auth.name')}</label>
                  <div className="relative group">
                    <User className="absolute start-3.5 top-1/2 -translate-y-1/2 h-4 w-4 text-slate-400 transition-colors group-focus-within:text-[#0F3D3E] pointer-events-none" />
                    <Input
                      id="name"
                      name="name"
                      type="text"
                      required
                      value={formData.name}
                      onChange={handleInputChange}
                      className="input-premium ps-10 w-full"
                      placeholder={translate('settings.namePlaceholder')}
                    />
                  </div>
                </div>

                <div className="space-y-2">
                  <label htmlFor="email" className="text-sm font-medium text-slate-700">
                    {translate('auth.email')}</label>
                  <div className="relative">
                    <Mail className="absolute start-3.5 top-1/2 -translate-y-1/2 h-4 w-4 text-slate-400 pointer-events-none" />
                    <Input
                      id="email"
                      type="email" dir="ltr"
                      readOnly
                      value={profile?.email || ''}
                      aria-describedby="email-help"
                      className="input-premium ps-10 pe-10 w-full cursor-not-allowed select-all"
                    />
                    <Lock className="absolute end-3.5 top-1/2 -translate-y-1/2 h-4 w-4 text-slate-400 pointer-events-none" />
                  </div>
                  <p id="email-help" className="text-xs text-slate-400 mt-1.5 flex items-center gap-1.5">
                    <Lock className="h-3 w-3 shrink-0 text-slate-400" />
                    <span>{translate('settings.emailHint')}</span>
                  </p>
                </div>

                <div className="space-y-2 sm:col-span-2">
                  <label htmlFor="personalPhone" className="text-sm font-medium text-slate-700">
                    <bdi>{translate('settings.whatsappPhone')}</bdi>
                  </label>
                  <div className="relative group" dir="ltr">
                    <Phone className="absolute start-3.5 top-1/2 -translate-y-1/2 h-4 w-4 text-slate-400 transition-colors group-focus-within:text-[#0F3D3E] pointer-events-none" />
                    <Input
                      id="personalPhone"
                      name="personalPhone"
                      type="tel" dir="ltr"
                      value={formData.personalPhone}
                      onChange={handleInputChange}
                      className="input-premium font-mono tabular-nums ps-10 w-full"
                      placeholder="+212600000000"
                    />
                  </div>
                  {formData.personalPhone && (
                     <p className="text-xs text-muted-foreground flex items-center gap-1.5 mt-1.5">
                        <span>{translate('settings.phoneDisplay')}</span>
                        <span className="font-semibold text-foreground font-mono tabular-nums"><bdi dir="ltr">{formatPhoneForDisplay(formData.personalPhone)}</bdi></span>
                     </p>
                  )}
                </div>

                {(formData.personalPhone || '').replace(/\D/g, '') !== (profile?.personalPhone || '').replace(/\D/g, '') && (
                  <div className="space-y-2 sm:col-span-2 pt-2 ">
                    <div className="rounded-xl bg-warning/10 border border-warning/20 p-3 text-xs font-semibold text-warning flex items-center gap-2 mb-2">
                      <Shield className="h-4 w-4 shrink-0 text-warning" />
                      {translate('settings.phoneConfirmation')}</div>
                    <div className="flex items-center justify-between">
                      <label htmlFor="currentPassword" className="text-sm font-medium text-slate-700">
                        {translate('settings.currentPassword')}</label>
                      <span className="text-xs text-warning font-bold bg-amber-100 px-2 py-0.5 rounded uppercase">{translate('settings.verification')}</span>
                    </div>
                    <Input
                      id="currentPassword"
                      name="currentPassword"
                      type="password" dir="ltr"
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
                <Button type="submit" variant="primary"
                  disabled={isPending}

                >
                  {isPending ? (
                    <>
                      <Loader2 className="h-5 w-5 animate-spin" />
                      {translate('auth.saving')}</>
                  ) : (
                    <>
                      <Save className="h-5 w-5" />
                      {translate('settings.save')}</>
                  )}
                </Button>
              </div>
            </form>
          </section>

          {/* Subscription Info Card */}
          <section id="subscription-plan" className="ui-card scroll-mt-6 p-5 sm:p-6">
            <div className="flex items-start gap-4">
              <div className="flex h-12 w-12 shrink-0 items-center justify-center rounded-2xl bg-muted text-primary">
                <Shield className="h-6 w-6" />
              </div>
              <div className="min-w-0 flex-1">
                <div className="flex flex-wrap items-center gap-2.5">
                  <h2 className="text-base font-semibold text-foreground">{translate('settings.subscription')}</h2>
                  <Badge tone="success" className="font-bold tracking-wide">
                    {translate('settings.active')}</Badge>
                </div>
                <p className="mt-1 text-sm text-muted-foreground">
                  {translate('settings.currentPlan')}{' '}<span className="font-bold text-primary">{translate(profile?.plan === 'PRO' ? 'settings.plan.pro' : profile?.plan === 'STARTER' ? 'settings.plan.starter' : 'settings.plan.free')}</span>.
                </p>

                <div className="mt-4 flex items-center gap-2.5 rounded-xl border border-border bg-slate-50/80 p-3 text-xs sm:text-sm text-muted-foreground">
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
