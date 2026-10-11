'use client';

import { PageHeader, Button, Input, Badge } from '@/components/ui/commerce';
import React, { useEffect, useState, useTransition } from 'react';
import api, { authStorage, ProfileResponse, UpdateProfileRequest, ProblemDetail } from '@/lib/api';
import { fetchSellerProfile } from '@/lib/sellerProfile';
import { useAuthSession } from '@/hooks/useAuthSession';
import { AxiosError } from 'axios';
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
  CreditCard
} from 'lucide-react';


export default function SettingsPage() {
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
      const axiosError = err as AxiosError<ProblemDetail>;
      setError(axiosError.response?.data?.detail || 'Impossible de charger le profil.');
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
        setSuccess('Profil mis à jour.');

        // Reset password field
        setFormData(prev => ({ ...prev, currentPassword: '' }));

        // Update local storage if name changed
        localStorage.setItem('seller_name', response.data.name);

        // Trigger a custom event to update the sidebar/header
        window.dispatchEvent(new Event('profileUpdate'));
        void fetchSellerProfile(true, { force: true }).catch(() => {});
      } catch (err) {
        if (!authStorage.isCurrentSession(session)) return;
        const axiosError = err as AxiosError<ProblemDetail>;
        setError(axiosError.response?.data?.detail || 'Impossible de mettre à jour le profil.');
      }
    });
  }

  if (isLoading) {
    return (
      <div className="flex min-h-[60vh] flex-col items-center justify-center">
        <Loader2 className="h-10 w-10 animate-spin text-primary" />
        <p className="mt-4 text-muted-foreground font-medium">Chargement des paramètres…</p>
      </div>
    );
  }

  return (
    <div className="ui-page mx-auto w-full max-w-6xl">
      <PageHeader title="Paramètres" description="Gérez vos connexions, votre profil et votre abonnement." />
      <WhatsAppSettingsControls />
      <InstagramSettingsControls />

      <div className="grid grid-cols-1 gap-6 lg:grid-cols-[200px_minmax(0,1fr)]">
        <nav className="space-y-2 lg:sticky lg:top-6 lg:self-start" aria-label="Sections des paramètres">
          <a href="#profile-details" className="flex w-full items-center gap-3 rounded-xl border border-bordure bg-white p-4 text-sm font-semibold text-primaire shadow-sm transition-colors hover:border-bordure hover:bg-fond">
            <User className="h-5 w-5" />
            Profil
          </a>
          <a href="#subscription-plan" className="flex w-full items-center gap-3 rounded-xl p-4 text-sm font-medium text-muted-foreground transition-colors hover:bg-white hover:text-foreground">
            <CreditCard className="h-5 w-5" />
            Abonnement
          </a>
        </nav>

        {/* Main Content Area */}
        <div className="min-w-0 space-y-6">
          {/* Profile Form Card */}
          <section id="profile-details" className="scroll-mt-6 rounded-xl border border-border bg-white p-5 shadow-premium sm:p-6">
            <div className="mb-5 flex flex-wrap items-center justify-between gap-3">
              <h2 className="text-xl font-semibold tracking-tight text-foreground">Informations personnelles</h2>
              {success && (
                <div className="flex items-center gap-2 rounded-full bg-success/10 px-4 py-1.5 text-sm font-semibold text-success animate-fade-in-up" role="status" aria-live="polite">
                  <CheckCircle2 className="h-4 w-4" />
                  {success}
                </div>
              )}
            </div>

            {error && (
              <div className="mb-8 flex items-start gap-3 rounded-2xl bg-destructive/10 p-4 text-sm font-medium text-destructive border border-red-100 animate-shake">
                <AlertCircle className="mt-0.5 h-5 w-5 shrink-0" />
                <p>{error}</p>
              </div>
            )}

            <form onSubmit={handleSubmit} className="space-y-6">
              <div className="grid grid-cols-1 gap-6 sm:grid-cols-2">
                <div className="space-y-2">
                  <label htmlFor="name" className="text-sm font-medium text-muted-foreground">
                    Nom complet
                  </label>
                  <div className="relative group">
                    <User className="absolute left-4 top-1/2 -translate-y-1/2 h-5 w-5 text-muted-foreground transition-colors group-focus-within:text-primary" />
                    <Input
                      id="name"
                      name="name"
                      type="text"
                      required
                      value={formData.name}
                      onChange={handleInputChange}
                      className="input-premium pl-12 w-full border-border bg-muted focus:bg-white focus:ring-4 focus:ring-primary/15 focus:border-primary transition-[background-color,border-color,color,box-shadow,opacity]"
                      placeholder="Votre nom complet"
                    />
                  </div>
                </div>

                <div className="space-y-2">
                  <label htmlFor="email" className="text-sm font-medium text-muted-foreground">
                    Adresse e-mail
                  </label>
                  <div className="relative">
                    <Mail className="absolute left-4 top-1/2 -translate-y-1/2 h-5 w-5 text-slate-300" />
                    <Input
                      id="email"
                      type="email"
                      disabled
                      value={profile?.email || ''}
                      className="w-full rounded-xl border border-border bg-muted py-3 pl-12 pr-4 text-sm text-muted-foreground cursor-not-allowed"
                    />
                  </div>
                  <p className="text-xs font-medium text-muted-foreground">L’adresse e-mail ne peut pas être modifiée ici.</p>
                </div>

                <div className="space-y-2 sm:col-span-2">
                  <label htmlFor="personalPhone" className="text-sm font-medium text-muted-foreground">
                    Téléphone WhatsApp
                  </label>
                  <div className="relative group">
                    <Phone className="absolute left-4 top-1/2 -translate-y-1/2 h-5 w-5 text-muted-foreground transition-colors group-focus-within:text-primary" />
                    <Input
                      id="personalPhone"
                      name="personalPhone"
                      type="tel"
                      value={formData.personalPhone}
                      onChange={handleInputChange}
                      className="input-premium pl-12 w-full border-border bg-muted focus:bg-white focus:ring-4 focus:ring-primary/15 focus:border-primary transition-[background-color,border-color,color,box-shadow,opacity]"
                      placeholder="+212600000000"
                    />
                  </div>
                  {formData.personalPhone && (
                     <p className="text-xs text-muted-foreground flex items-center gap-1.5 mt-1">
                        Affichage : <span className="font-bold text-foreground">{formatPhoneForDisplay(formData.personalPhone)}</span>
                     </p>
                  )}
                </div>

                {(formData.personalPhone || '').replace(/\D/g, '') !== (profile?.personalPhone || '').replace(/\D/g, '') && (
                  <div className="space-y-2 sm:col-span-2 pt-2 animate-fade-in-up">
                    <div className="rounded-xl bg-warning/10 border border-warning/20 p-3 text-xs font-semibold text-warning flex items-center gap-2 mb-2">
                      <Shield className="h-4 w-4 shrink-0 text-warning" />
                      Confirmation requise car tu modifies ton numéro WhatsApp.
                    </div>
                    <div className="flex items-center justify-between">
                      <label htmlFor="currentPassword" className="text-sm font-medium text-muted-foreground">
                        Mot de passe actuel
                      </label>
                      <span className="text-xs text-warning font-bold bg-amber-100 px-2 py-0.5 rounded uppercase">Vérification</span>
                    </div>
                    <Input
                      id="currentPassword"
                      name="currentPassword"
                      type="password"
                      required
                      value={formData.currentPassword}
                      onChange={handleInputChange}
                      className="input-premium w-full border-border bg-muted focus:bg-white focus:ring-4 focus:ring-amber-100 focus:border-amber-500 transition-[background-color,border-color,color,box-shadow,opacity]"
                      placeholder="Entrez votre mot de passe actuel pour confirmer"
                    />
                  </div>
                )}
              </div>

              <div className="pt-4 border-t border-border flex justify-end">
                <Button type="submit" variant="primary"
                  disabled={isPending}

                >
                  {isPending ? (
                    <>
                      <Loader2 className="h-5 w-5 animate-spin" />
                      Enregistrement…
                    </>
                  ) : (
                    <>
                      <Save className="h-5 w-5" />
                      Enregistrer les modifications
                    </>
                  )}
                </Button>
              </div>
            </form>
          </section>

          {/* Subscription Info Card */}
          <section id="subscription-plan" className="scroll-mt-6 rounded-xl border border-border bg-white p-5 shadow-premium sm:p-6">
            <div className="flex items-start gap-4">
              <div className="flex h-12 w-12 shrink-0 items-center justify-center rounded-2xl bg-muted text-primary">
                <Shield className="h-6 w-6" />
              </div>
              <div className="min-w-0 flex-1">
                <div className="flex flex-wrap items-center gap-2.5">
                  <h3 className="text-lg font-semibold tracking-tight text-foreground">Abonnement</h3>
                  <Badge tone="success" className="font-bold tracking-wide">
                    Actif
                  </Badge>
                </div>
                <p className="mt-1 text-sm text-muted-foreground">
                  Votre formule actuelle : <span className="font-bold text-primary">{profile?.plan || 'FREE'}</span>.
                </p>

                <p className="mt-4 rounded-lg border border-border bg-muted px-3 py-2 text-sm text-muted-foreground">
                  Les options de facturation seront disponibles ici lorsqu’elles seront activées pour votre compte.
                </p>
              </div>
            </div>
          </section>
        </div>
      </div>
    </div>
  );
}
