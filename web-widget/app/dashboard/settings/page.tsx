'use client';

import { useI18n } from '@/lib/i18n';

import { PageHeader, Button, Input, Badge } from '@/components/ui/commerce';
import React, { useEffect, useState, useTransition } from 'react';
import api, { authStorage, ProfileResponse, UpdateProfileRequest } from '@/lib/api';
import { fetchSellerProfile } from '@/lib/sellerProfile';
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
  CreditCard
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
  const [error, setError] = useState<string | null>(null);
  const [success, setSuccess] = useState<string | null>(null);
  const [isPending, startTransition] = useTransition();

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
    const controller = new AbortController();
    setProfile(null);
    setError(null);
    setSuccess(null);
    setIsLoading(true);
    void fetchSellerProfile(false, { signal: controller.signal }).then((profile) => {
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
    return (
      <div className="flex min-h-[60vh] flex-col items-center justify-center">
        <Loader2 className="h-10 w-10 animate-spin text-primary" />
        <p className="mt-4 text-muted-foreground font-medium">{translate('settings.loading')}</p>
      </div>
    );
  }

  return (
    <div className="ui-page commerce-settings-page">
      <PageHeader title={translate('settings.title')} description={translate('settings.description')} />

      <div className="commerce-settings-grid">
        <nav className="commerce-settings-nav" aria-label={translate('settings.sections')}>
          <a href="#channel-connections"><Link2 className="h-4 w-4" aria-hidden="true" />{translate('settings.connections')}</a>
          <a href="#profile-details"><User className="h-4 w-4" aria-hidden="true" />{translate('settings.profile')}</a>
          <a href="#subscription-plan"><CreditCard className="h-4 w-4" aria-hidden="true" />{translate('settings.subscription')}</a>
        </nav>

        {/* Main Content Area */}
        <div className="min-w-0 space-y-6">
          <section id="channel-connections" className="commerce-settings-connections" aria-labelledby="connections-title">
            <div className="commerce-panel-heading">
              <h2 id="connections-title">{translate('settings.connections')}</h2>
              <p>{translate('settings.connectionsHint')}</p>
            </div>
            <WhatsAppSettingsControls />
            <InstagramSettingsControls />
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
                  <label htmlFor="name" className="text-sm font-medium text-muted-foreground">
                    {translate('auth.name')}</label>
                  <div className="relative group">
                    <User className="absolute start-4 top-1/2 -translate-y-1/2 h-5 w-5 text-muted-foreground transition-colors group-focus-within:text-primary" />
                    <Input
                      id="name"
                      name="name"
                      type="text"
                      required
                      value={formData.name}
                      onChange={handleInputChange}
                      className="input-premium ps-12 rtl:ps-4 rtl:pe-12 w-full border-border bg-muted focus:bg-white focus:ring-4 focus:ring-primary/15 focus:border-primary transition-[background-color,border-color,color,box-shadow,opacity]"
                      placeholder={translate('settings.namePlaceholder')}
                    />
                  </div>
                </div>

                <div className="space-y-2">
                  <label htmlFor="email" className="text-sm font-medium text-muted-foreground">
                    {translate('auth.email')}</label>
                  <div className="relative">
                    <Mail className="absolute start-4 top-1/2 -translate-y-1/2 h-5 w-5 text-muted-foreground" />
                    <Input
                      id="email"
                      type="email" dir="ltr"
                      readOnly
                      value={profile?.email || ''}
                      aria-describedby="email-help"
                      className="input-premium ps-12 rtl:ps-4 rtl:pe-12 text-muted-foreground"
                    />
                  </div>
                  <p id="email-help" className="text-xs font-medium text-muted-foreground">{translate('settings.emailHint')}</p>
                </div>

                <div className="space-y-2 sm:col-span-2">
                  <label htmlFor="personalPhone" className="text-sm font-medium text-muted-foreground">
                    {translate('settings.whatsappPhone')}</label>
                  <div className="relative group">
                    <Phone className="absolute start-4 top-1/2 -translate-y-1/2 h-5 w-5 text-muted-foreground transition-colors group-focus-within:text-primary" />
                    <Input
                      id="personalPhone"
                      name="personalPhone"
                      type="tel" dir="ltr"
                      value={formData.personalPhone}
                      onChange={handleInputChange}
                      className="input-premium ps-12 rtl:ps-4 rtl:pe-12 w-full border-border bg-muted focus:bg-white focus:ring-4 focus:ring-primary/15 focus:border-primary transition-[background-color,border-color,color,box-shadow,opacity]"
                      placeholder="+212600000000"
                    />
                  </div>
                  {formData.personalPhone && (
                     <p className="text-xs text-muted-foreground flex items-center gap-1.5 mt-1">
                        {translate('settings.phoneDisplay')}<span className="font-bold text-foreground"><bdi dir="ltr">{formatPhoneForDisplay(formData.personalPhone)}</bdi></span>
                     </p>
                  )}
                </div>

                {(formData.personalPhone || '').replace(/\D/g, '') !== (profile?.personalPhone || '').replace(/\D/g, '') && (
                  <div className="space-y-2 sm:col-span-2 pt-2 ">
                    <div className="rounded-xl bg-warning/10 border border-warning/20 p-3 text-xs font-semibold text-warning flex items-center gap-2 mb-2">
                      <Shield className="h-4 w-4 shrink-0 text-warning" />
                      {translate('settings.phoneConfirmation')}</div>
                    <div className="flex items-center justify-between">
                      <label htmlFor="currentPassword" className="text-sm font-medium text-muted-foreground">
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
                      className="input-premium w-full border-border bg-muted focus:bg-white focus:ring-4 focus:ring-amber-100 focus:border-amber-500 transition-[background-color,border-color,color,box-shadow,opacity]"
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
                  {translate('settings.currentPlan')}<span className="font-bold text-primary">{translate(profile?.plan === 'PRO' ? 'settings.plan.pro' : profile?.plan === 'STARTER' ? 'settings.plan.starter' : 'settings.plan.free')}</span>.
                </p>

                <p className="mt-4 rounded-lg border border-border bg-muted px-3 py-2 text-sm text-muted-foreground">
                  {translate('settings.billingHint')}</p>
              </div>
            </div>
          </section>
        </div>
      </div>
    </div>
  );
}
