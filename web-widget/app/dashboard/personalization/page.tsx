'use client';

import { useI18n } from '@/lib/i18n';

import { PageHeader, Button, Card } from '@/components/ui/commerce';
import React, { useEffect, useState } from 'react';
import { AlertCircle, CheckCircle2, Loader2, Save, Bot, MessageSquare, Languages, ListChecks } from 'lucide-react';
import api from '@/lib/api';

interface PromptResponse {
  customPrompt: string;
}

const MAX_PROMPT_LENGTH = 2000;

export default function PersonalizationPage() {
  const { t: translate, formatNumber } = useI18n();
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

      setError('agent.loadFailed');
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
      setValidationError('agent.tooLong');
      return;
    }

    setValidationError(null);
  }

  async function handleSave(event: React.FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setError(null);
    setSuccess(null);

    if (customPrompt.length > MAX_PROMPT_LENGTH) {
      setValidationError('agent.tooLong');
      return;
    }

    setValidationError(null);
    setIsSaving(true);
    try {
      await api.put('/api/auth/prompt', { customPrompt });
      setSuccess('agent.saved');
    } catch (err) {

      setError('agent.saveFailed');
    } finally {
      setIsSaving(false);
    }
  }

  if (isLoading) {
    return (
      <div className="flex min-h-[60vh] flex-col items-center justify-center">
        <Loader2 className="h-10 w-10 animate-spin text-primary" />
        <p className="mt-4 font-medium text-muted-foreground">{translate('agent.loading')}</p>
      </div>
    );
  }

  return (
    <div className="ui-page commerce-agent-page">
      <PageHeader title={translate('agent.title')} description={translate('agent.description')} />

      <div className="commerce-agent-grid">
      <Card className="min-w-0 p-5 sm:p-6">
        <div className="mb-6 flex items-center gap-3">
          <div className="flex h-10 w-10 items-center justify-center rounded-lg bg-muted text-primary">
            <Bot className="h-5 w-5" aria-hidden="true" />
          </div>
          <div>
            <h2 className="text-lg font-semibold tracking-tight text-foreground">{translate('agent.instructions')}</h2>
            <p className="text-sm text-muted-foreground">{translate('agent.instructionsHint')}</p>
          </div>
        </div>

        {(error || validationError) && (
          <div id="prompt-error" className="mb-6 flex items-start gap-3 rounded-lg border border-destructive/20 bg-destructive/10 p-4 text-sm font-medium text-destructive" role="alert">
            <AlertCircle className="mt-0.5 h-5 w-5 shrink-0" />
            <p>{translate(validationError || error || '', { count: formatNumber(MAX_PROMPT_LENGTH) })}</p>
          </div>
        )}

        {success && (
          <div className="mb-6 flex items-center gap-3 rounded-lg border border-success/20 bg-success/10 p-4 text-sm font-semibold text-success" role="status" aria-live="polite">
            <CheckCircle2 className="h-5 w-5 shrink-0" />
            <p>{translate(success)}</p>
          </div>
        )}

        <form onSubmit={handleSave} className="space-y-5">
          <div className="space-y-2">
            <label
              htmlFor="customPrompt"
              className="text-sm font-medium text-muted-foreground"
            >
              {translate('agent.yourInstructions')}</label>
            <textarea
              id="customPrompt"
              name="customPrompt"
              aria-invalid={!!validationError}
              aria-describedby={`prompt-limit${validationError || error ? ' prompt-error' : ''}`}
              value={customPrompt}
              onChange={handlePromptChange}
              dir="auto"
              rows={6}
              placeholder={translate('agent.placeholder')}
              className={`commerce-input w-full min-h-[220px] resize-y rounded-lg border bg-card p-4 text-sm text-foreground leading-relaxed sm:leading-7 outline-none transition-[background-color,border-color,color,box-shadow,opacity] placeholder:text-muted-foreground focus:bg-card focus:ring-4 ${
                'text-start [unicode-bidi:plaintext]'
              } ${
                validationError
                  ? 'border-destructive/30 focus:border-destructive focus:ring-destructive/15'
                  : 'border-border focus:border-primaire focus:ring-primaire/20'
              }`}
            />
            <div className="flex items-center justify-between text-xs">
              <p id="prompt-limit" className="text-muted-foreground">{translate('agent.limit', { count: formatNumber(MAX_PROMPT_LENGTH) })}</p>
              <p
                className={`${
                  customPrompt.length > MAX_PROMPT_LENGTH
                    ? 'font-bold text-destructive'
                    : 'tabular-nums text-muted-foreground'
                }`}
              >
                <bdi dir="ltr">{formatNumber(customPrompt.length)}/{formatNumber(MAX_PROMPT_LENGTH)}</bdi>
              </p>
            </div>
          </div>

          <div className="commerce-form-footer">
            <p className="text-xs text-muted-foreground">{translate('agent.applyHint')}</p>
            <Button type="submit" variant="primary"
              disabled={isSaving || !!validationError}

            >
              {isSaving ? (
                <>
                  <Loader2 className="h-5 w-5 animate-spin" />
                  {translate('auth.saving')}</>
              ) : (
                <>
                  <Save className="h-5 w-5" />
                  {translate('agent.save')}</>
              )}
            </Button>
          </div>
        </form>
      </Card>
      <aside className="commerce-agent-guide" aria-labelledby="prompt-guide-title">
        <h2 id="prompt-guide-title">{translate('agent.guide.title')}</h2>
        <p>{translate('agent.guide.description')}</p>
        <div><Languages aria-hidden="true" /><h3>{translate('agent.guide.language')}</h3><p>{translate('agent.guide.languageHint')}</p></div>
        <div><MessageSquare aria-hidden="true" /><h3>{translate('agent.guide.information')}</h3><p>{translate('agent.guide.informationHint')}</p></div>
        <div><ListChecks aria-hidden="true" /><h3>{translate('agent.guide.priorities')}</h3><p>{translate('agent.guide.prioritiesHint')}</p></div>
      </aside>
      </div>
    </div>
  );
}
