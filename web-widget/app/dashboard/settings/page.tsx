'use client';

import React, { useEffect, useState, useTransition } from 'react';
import api, { ProfileResponse, UpdateProfileRequest, ProblemDetail } from '@/lib/api';
import { AxiosError } from 'axios';
import { WhatsAppConnexionCard } from '@/components/WhatsAppConnexionCard';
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
    void fetchProfile();
  }, []);

  async function fetchProfile() {
    try {
      setIsLoading(true);
      const response = await api.get<ProfileResponse>('/api/auth/profile');
      setProfile(response.data);
      setFormData({
        name: response.data.name,
        personalPhone: response.data.personalPhone || '',
        currentPassword: '',
      });
    } catch (err) {
      const axiosError = err as AxiosError<ProblemDetail>;
      setError(axiosError.response?.data?.detail || 'Failed to load profile.');
    } finally {
      setIsLoading(false);
    }
  }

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
        setProfile(response.data);
        setSuccess('Profile updated successfully!');
        
        // Reset password field
        setFormData(prev => ({ ...prev, currentPassword: '' }));
        
        // Update local storage if name changed
        localStorage.setItem('seller_name', response.data.name);
        
        // Trigger a custom event to update the sidebar/header
        window.dispatchEvent(new Event('profileUpdate'));
      } catch (err) {
        const axiosError = err as AxiosError<ProblemDetail>;
        setError(axiosError.response?.data?.detail || 'Failed to update profile.');
      }
    });
  }

  if (isLoading) {
    return (
      <div className="flex min-h-[60vh] flex-col items-center justify-center">
        <Loader2 className="h-10 w-10 animate-spin text-brand-600" />
        <p className="mt-4 text-slate-500 font-medium">Loading settings...</p>
      </div>
    );
  }

  return (
    <div className="mx-auto max-w-4xl p-6 lg:p-10 animate-fade-in-up">
      <div className="mb-10">
        <h1 className="text-3xl font-bold text-slate-950 tracking-tight">Account Settings</h1>
        <p className="text-slate-500 mt-2 text-lg">Manage your personal information and subscription plan.</p>
      </div>

      <div className="grid grid-cols-1 gap-8 lg:grid-cols-3">
        {/* Navigation Sidebar (Local) */}
        <div className="space-y-2">
          <button className="flex w-full items-center gap-3 rounded-xl bg-white p-4 text-sm font-semibold text-brand-700 shadow-sm border border-brand-100 transition-all">
            <User className="h-5 w-5" />
            Profile Information
          </button>
          <button className="flex w-full items-center gap-3 rounded-xl bg-transparent p-4 text-sm font-medium text-slate-600 transition-all hover:bg-white hover:text-slate-950">
            <Shield className="h-5 w-5" />
            Security
          </button>
          <button className="flex w-full items-center gap-3 rounded-xl bg-transparent p-4 text-sm font-medium text-slate-600 transition-all hover:bg-white hover:text-slate-950">
            <CreditCard className="h-5 w-5" />
            Billing & Plan
          </button>
        </div>

        {/* Main Content Area */}
        <div className="lg:col-span-2 space-y-8">
          {/* Profile Form Card */}
          <div className="rounded-3xl border border-slate-200 bg-white p-8 shadow-sm">
            <div className="mb-8 flex items-center justify-between">
              <h2 className="text-xl font-bold text-slate-950">Personal Details</h2>
              {success && (
                <div className="flex items-center gap-2 rounded-full bg-emerald-50 px-4 py-1.5 text-sm font-semibold text-emerald-700 animate-fade-in-up">
                  <CheckCircle2 className="h-4 w-4" />
                  {success}
                </div>
              )}
            </div>

            {error && (
              <div className="mb-8 flex items-start gap-3 rounded-2xl bg-red-50 p-4 text-sm font-medium text-red-700 border border-red-100 animate-shake">
                <AlertCircle className="mt-0.5 h-5 w-5 shrink-0" />
                <p>{error}</p>
              </div>
            )}

            <form onSubmit={handleSubmit} className="space-y-6">
              <div className="grid grid-cols-1 gap-6 sm:grid-cols-2">
                <div className="space-y-2">
                  <label htmlFor="name" className="text-sm font-bold uppercase tracking-wider text-slate-500">
                    Full Name
                  </label>
                  <div className="relative group">
                    <User className="absolute left-4 top-1/2 -translate-y-1/2 h-5 w-5 text-slate-400 transition-colors group-focus-within:text-brand-600" />
                    <input
                      id="name"
                      name="name"
                      type="text"
                      required
                      value={formData.name}
                      onChange={handleInputChange}
                      className="input-premium pl-12 w-full border-slate-200 bg-slate-50 focus:bg-white focus:ring-4 focus:ring-brand-100 focus:border-brand-500 transition-all"
                      placeholder="Your full name"
                    />
                  </div>
                </div>

                <div className="space-y-2">
                  <label htmlFor="email" className="text-sm font-bold uppercase tracking-wider text-slate-500">
                    Email Address
                  </label>
                  <div className="relative">
                    <Mail className="absolute left-4 top-1/2 -translate-y-1/2 h-5 w-5 text-slate-300" />
                    <input
                      id="email"
                      type="email"
                      disabled
                      value={profile?.email || ''}
                      className="w-full rounded-xl border border-slate-200 bg-slate-100 py-3 pl-12 pr-4 text-sm text-slate-500 cursor-not-allowed"
                    />
                  </div>
                  <p className="text-[11px] font-medium text-slate-400">Email cannot be changed manually.</p>
                </div>

                <div className="space-y-2 sm:col-span-2">
                  <label htmlFor="personalPhone" className="text-sm font-bold uppercase tracking-wider text-slate-500">
                    Personal Phone (WhatsApp)
                  </label>
                  <div className="relative group">
                    <Phone className="absolute left-4 top-1/2 -translate-y-1/2 h-5 w-5 text-slate-400 transition-colors group-focus-within:text-brand-600" />
                    <input
                      id="personalPhone"
                      name="personalPhone"
                      type="tel"
                      value={formData.personalPhone}
                      onChange={handleInputChange}
                      className="input-premium pl-12 w-full border-slate-200 bg-slate-50 focus:bg-white focus:ring-4 focus:ring-brand-100 focus:border-brand-500 transition-all"
                      placeholder="+212600000000"
                    />
                  </div>
                  {formData.personalPhone && (
                     <p className="text-xs text-slate-500 flex items-center gap-1.5 mt-1">
                        Display: <span className="font-bold text-slate-900">{formatPhoneForDisplay(formData.personalPhone)}</span>
                     </p>
                  )}
                </div>

                {formData.personalPhone.replace(/\D/g, '') !== (profile?.personalPhone || '').replace(/\D/g, '') && (
                  <div className="space-y-2 sm:col-span-2 pt-2 animate-fade-in-up">
                    <div className="rounded-xl bg-amber-50 border border-amber-200 p-3 text-xs font-semibold text-amber-800 flex items-center gap-2 mb-2">
                      <Shield className="h-4 w-4 shrink-0 text-amber-600" />
                      Confirmation requise car tu modifies ton numéro WhatsApp.
                    </div>
                    <div className="flex items-center justify-between">
                      <label htmlFor="currentPassword" className="text-sm font-bold uppercase tracking-wider text-slate-500">
                        Current Password
                      </label>
                      <span className="text-[10px] text-amber-700 font-bold bg-amber-100 px-2 py-0.5 rounded uppercase">Security Check</span>
                    </div>
                    <input
                      id="currentPassword"
                      name="currentPassword"
                      type="password"
                      required
                      value={formData.currentPassword}
                      onChange={handleInputChange}
                      className="input-premium w-full border-slate-200 bg-slate-50 focus:bg-white focus:ring-4 focus:ring-amber-100 focus:border-amber-500 transition-all"
                      placeholder="Entrez votre mot de passe actuel pour confirmer"
                    />
                  </div>
                )}
              </div>

              <div className="pt-4 border-t border-slate-100 flex justify-end">
                <button
                  type="submit"
                  disabled={isPending}
                  className="btn-brand flex items-center justify-center gap-2 px-8 py-3.5 shadow-glow-primary"
                >
                  {isPending ? (
                    <>
                      <Loader2 className="h-5 w-5 animate-spin" />
                      Saving...
                    </>
                  ) : (
                    <>
                      <Save className="h-5 w-5" />
                      Save Changes
                    </>
                  )}
                </button>
              </div>
            </form>
          </div>

          <WhatsAppConnexionCard />

          {/* Subscription Info Card */}
          <div className="rounded-3xl border border-slate-200 bg-white p-8 shadow-sm overflow-hidden relative">
            <div className="absolute top-0 right-0 p-1">
               <div className="bg-emerald-500 text-white text-[10px] font-bold px-3 py-1 rounded-bl-xl uppercase tracking-widest">
                  Active
               </div>
            </div>
            
            <div className="flex items-start gap-4">
              <div className="flex h-12 w-12 shrink-0 items-center justify-center rounded-2xl bg-brand-50 text-brand-600">
                <Shield className="h-6 w-6" />
              </div>
              <div>
                <h3 className="text-lg font-bold text-slate-950">Subscription Plan</h3>
                <p className="text-slate-500">You are currently on the <span className="font-bold text-brand-600">{profile?.plan}</span> plan.</p>
                
                <div className="mt-6 flex flex-wrap gap-3">
                   <button className="rounded-xl border border-slate-200 bg-white px-4 py-2 text-sm font-semibold text-slate-700 transition-all hover:bg-slate-50">
                      View Invoices
                   </button>
                   <button className="rounded-xl bg-slate-950 px-4 py-2 text-sm font-semibold text-white transition-all hover:bg-slate-800">
                      Upgrade Plan
                   </button>
                </div>
              </div>
            </div>
          </div>
        </div>
      </div>
    </div>
  );
}
