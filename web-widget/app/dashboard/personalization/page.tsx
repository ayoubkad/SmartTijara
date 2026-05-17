'use client';

import React, { useEffect, useState } from 'react';
import { AxiosError } from 'axios';
import { AlertCircle, CheckCircle2, Loader2, Save, Sparkles } from 'lucide-react';
import api, { ProblemDetail } from '@/lib/api';

interface PromptResponse {
  customPrompt: string;
}

const MAX_PROMPT_LENGTH = 2000;
const ARABIC_REGEX = /[\u0600-\u06FF\u0750-\u077F\u08A0-\u08FF]/;

export default function PersonalizationPage() {
  const [customPrompt, setCustomPrompt] = useState('');
  const [isLoading, setIsLoading] = useState(true);
  const [isSaving, setIsSaving] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [success, setSuccess] = useState<string | null>(null);
  const [validationError, setValidationError] = useState<string | null>(null);
  const isArabicContent = ARABIC_REGEX.test(customPrompt);

  useEffect(() => {
    void fetchPrompt();
  }, []);

  async function fetchPrompt() {
    try {
      setIsLoading(true);
      setError(null);
      const response = await api.get<PromptResponse>('/api/auth/prompt');
      setCustomPrompt(response.data.customPrompt ?? '');
    } catch (err) {
      const axiosError = err as AxiosError<ProblemDetail>;
      setError(axiosError.response?.data?.detail || 'Failed to load custom instructions.');
    } finally {
      setIsLoading(false);
    }
  }

  function handlePromptChange(event: React.ChangeEvent<HTMLTextAreaElement>) {
    const nextValue = event.target.value;
    setError(null);
    setSuccess(null);
    setCustomPrompt(nextValue);

    if (nextValue.length > MAX_PROMPT_LENGTH) {
      setValidationError(`Custom instructions cannot exceed ${MAX_PROMPT_LENGTH} characters.`);
      return;
    }

    setValidationError(null);
  }

  async function handleSave(event: React.FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setError(null);
    setSuccess(null);

    if (customPrompt.length > MAX_PROMPT_LENGTH) {
      setValidationError(`Custom instructions cannot exceed ${MAX_PROMPT_LENGTH} characters.`);
      return;
    }

    setValidationError(null);
    setIsSaving(true);
    try {
      await api.put('/api/auth/prompt', { customPrompt });
      setSuccess('Agent instructions saved successfully.');
    } catch (err) {
      const axiosError = err as AxiosError<ProblemDetail>;
      setError(axiosError.response?.data?.detail || 'Failed to save custom instructions.');
    } finally {
      setIsSaving(false);
    }
  }

  if (isLoading) {
    return (
      <div className="flex min-h-[60vh] flex-col items-center justify-center">
        <Loader2 className="h-10 w-10 animate-spin text-brand-600" />
        <p className="mt-4 font-medium text-slate-500">Loading personalization settings...</p>
      </div>
    );
  }

  return (
    <div className="mx-auto max-w-5xl animate-fade-in-up p-6 lg:p-10">
      <div className="mb-8">
        <h1 className="text-3xl font-bold tracking-tight text-slate-950">Agent Customization</h1>
        <p className="mt-2 text-lg text-slate-500">
          Add custom instructions to guide your AI sales agent&apos;s tone, behavior, and priorities.
        </p>
      </div>

      <div className="rounded-lg border border-slate-200 bg-white p-6 shadow-sm lg:p-8">
        <div className="mb-6 flex items-center gap-3">
          <div className="flex h-10 w-10 items-center justify-center rounded-lg bg-brand-50 text-brand-600">
            <Sparkles className="h-5 w-5" />
          </div>
          <div>
            <h2 className="text-lg font-bold text-slate-950">Custom Prompt</h2>
            <p className="text-sm text-slate-500">This text is sent with your AI requests.</p>
          </div>
        </div>

        {(error || validationError) && (
          <div className="mb-6 flex items-start gap-3 rounded-lg border border-red-100 bg-red-50 p-4 text-sm font-medium text-red-700">
            <AlertCircle className="mt-0.5 h-5 w-5 shrink-0" />
            <p>{validationError || error}</p>
          </div>
        )}

        {success && (
          <div className="mb-6 flex items-center gap-3 rounded-lg border border-emerald-100 bg-emerald-50 p-4 text-sm font-semibold text-emerald-700">
            <CheckCircle2 className="h-5 w-5 shrink-0" />
            <p>{success}</p>
          </div>
        )}

        <form onSubmit={handleSave} className="space-y-5">
          <div className="space-y-2">
            <label
              htmlFor="customPrompt"
              className="text-sm font-bold uppercase tracking-wider text-slate-500"
            >
              Prompt Instructions
            </label>
            <textarea
              id="customPrompt"
              name="customPrompt"
              value={customPrompt}
              onChange={handlePromptChange}
              dir={isArabicContent ? 'rtl' : 'ltr'}
              rows={12}
              placeholder="Example: Always answer in Moroccan Darija when the customer uses Darija. Keep messages concise and focus on conversion."
              className={`w-full rounded-lg border bg-slate-50 p-4 text-sm text-slate-900 outline-none transition-all placeholder:text-slate-400 focus:bg-white focus:ring-4 ${
                isArabicContent ? 'text-right' : 'text-left'
              } ${
                validationError
                  ? 'border-red-300 focus:border-red-500 focus:ring-red-100'
                  : 'border-slate-200 focus:border-brand-500 focus:ring-brand-100'
              }`}
            />
            <div className="flex items-center justify-between text-xs">
              <p className="text-slate-400">Maximum length: {MAX_PROMPT_LENGTH} characters.</p>
              <p
                className={`font-semibold ${
                  customPrompt.length > MAX_PROMPT_LENGTH ? 'text-red-600' : 'text-slate-500'
                }`}
              >
                {customPrompt.length}/{MAX_PROMPT_LENGTH}
              </p>
            </div>
          </div>

          <div className="flex justify-end border-t border-slate-100 pt-4">
            <button
              type="submit"
              disabled={isSaving || !!validationError}
              className="btn-brand flex items-center justify-center gap-2 px-6 py-3 disabled:cursor-not-allowed disabled:opacity-60"
            >
              {isSaving ? (
                <>
                  <Loader2 className="h-5 w-5 animate-spin" />
                  Saving...
                </>
              ) : (
                <>
                  <Save className="h-5 w-5" />
                  Save Instructions
                </>
              )}
            </button>
          </div>
        </form>
      </div>
    </div>
  );
}
