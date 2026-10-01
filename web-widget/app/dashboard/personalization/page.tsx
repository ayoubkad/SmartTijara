'use client';

import { PageHeader, Button, Card } from '@/components/ui/commerce';
import React, { useEffect, useState } from 'react';
import { AxiosError } from 'axios';
import { AlertCircle, CheckCircle2, Loader2, Save, Sparkles } from 'lucide-react';
import api, { ProblemDetail } from '@/lib/api';

interface PromptResponse {
  customPrompt: string;
}

const MAX_PROMPT_LENGTH = 2000;

export default function PersonalizationPage() {
  const [customPrompt, setCustomPrompt] = useState('');
  const [isLoading, setIsLoading] = useState(true);
  const [isSaving, setIsSaving] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [success, setSuccess] = useState<string | null>(null);
  const [validationError, setValidationError] = useState<string | null>(null);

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
      setError(axiosError.response?.data?.detail || 'Impossible de charger les consignes.');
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
      setValidationError(`Les consignes ne peuvent pas dépasser ${MAX_PROMPT_LENGTH} caractères.`);
      return;
    }

    setValidationError(null);
  }

  async function handleSave(event: React.FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setError(null);
    setSuccess(null);

    if (customPrompt.length > MAX_PROMPT_LENGTH) {
      setValidationError(`Les consignes ne peuvent pas dépasser ${MAX_PROMPT_LENGTH} caractères.`);
      return;
    }

    setValidationError(null);
    setIsSaving(true);
    try {
      await api.put('/api/auth/prompt', { customPrompt });
      setSuccess('Consignes enregistrées.');
    } catch (err) {
      const axiosError = err as AxiosError<ProblemDetail>;
      setError(axiosError.response?.data?.detail || 'Impossible d’enregistrer les consignes.');
    } finally {
      setIsSaving(false);
    }
  }

  if (isLoading) {
    return (
      <div className="flex min-h-[60vh] flex-col items-center justify-center">
        <Loader2 className="h-10 w-10 animate-spin text-primary" />
        <p className="mt-4 font-medium text-muted-foreground">Chargement des consignes…</p>
      </div>
    );
  }

  return (
    <div className="ui-page mx-auto w-full max-w-6xl">
      <PageHeader title="Agent IA" description="Personnalisez les consignes de votre assistant commercial." />

      <Card className="p-5 sm:p-6">
        <div className="mb-6 flex items-center gap-3">
          <div className="flex h-10 w-10 items-center justify-center rounded-lg bg-ai/10 text-ai">
            <Sparkles className="h-5 w-5" />
          </div>
          <div>
            <h2 className="text-lg font-semibold tracking-tight text-foreground">Consignes de l’agent</h2>
            <p className="text-sm text-muted-foreground">Définissez le ton et les priorités de vos réponses.</p>
          </div>
        </div>

        {(error || validationError) && (
          <div className="mb-6 flex items-start gap-3 rounded-lg border border-red-100 bg-destructive/10 p-4 text-sm font-medium text-destructive" role="alert">
            <AlertCircle className="mt-0.5 h-5 w-5 shrink-0" />
            <p>{validationError || error}</p>
          </div>
        )}

        {success && (
          <div className="mb-6 flex items-center gap-3 rounded-lg border border-emerald-100 bg-success/10 p-4 text-sm font-semibold text-success" role="status" aria-live="polite">
            <CheckCircle2 className="h-5 w-5 shrink-0" />
            <p>{success}</p>
          </div>
        )}

        <form onSubmit={handleSave} className="space-y-5">
          <div className="space-y-2">
            <label
              htmlFor="customPrompt"
              className="text-sm font-medium text-muted-foreground"
            >
              Vos consignes
            </label>
            <textarea
              id="customPrompt"
              name="customPrompt"
              aria-invalid={!!validationError}
              aria-describedby="prompt-limit"
              value={customPrompt}
              onChange={handlePromptChange}
              dir="auto"
              rows={6}
              placeholder="Exemple : Répondez en darija lorsque le client utilise la darija. Privilégiez des réponses courtes et utiles."
              className={`commerce-input w-full min-h-[160px] resize-y rounded-lg border bg-muted p-4 text-sm text-foreground leading-relaxed sm:leading-7 outline-none transition-[background-color,border-color,color,box-shadow,opacity] placeholder:text-muted-foreground focus:bg-white focus:ring-4 ${
                'text-start [unicode-bidi:plaintext]'
              } ${
                validationError
                  ? 'border-destructive/30 focus:border-destructive focus:ring-destructive/15'
                  : 'border-border focus:border-primaire focus:ring-primaire/20'
              }`}
            />
            <div className="flex items-center justify-between text-xs">
              <p id="prompt-limit" className="text-muted-foreground">Limite : {MAX_PROMPT_LENGTH} caractères.</p>
              <p
                className={`${
                  customPrompt.length > MAX_PROMPT_LENGTH
                    ? 'font-bold text-destructive'
                    : 'tabular-nums text-muted-foreground'
                }`}
              >
                {customPrompt.length}/{MAX_PROMPT_LENGTH}
              </p>
            </div>
          </div>

          <div className="flex justify-end border-t border-border pt-4">
            <Button type="submit" variant="primary"
              disabled={isSaving || !!validationError}

            >
              {isSaving ? (
                <>
                  <Loader2 className="h-5 w-5 animate-spin" />
                  Enregistrement…
                </>
              ) : (
                <>
                  <Save className="h-5 w-5" />
                  Enregistrer les consignes
                </>
              )}
            </Button>
          </div>
        </form>
      </Card>
    </div>
  );
}
