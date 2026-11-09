'use client';

import { useI18n } from '@/lib/i18n';

import { PageHeader, Button, Card } from '@/components/ui/commerce';
import { PersonalizationSkeleton } from '@/components/skeletons/PersonalizationSkeleton';
import React, { useEffect, useState } from 'react';
import { AlertCircle, CheckCircle2, Loader2, Save, Bot, MessageSquare, Languages, ListChecks, Sparkles } from 'lucide-react';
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

  const insertSnippet = (snippetText: string) => {
    setCustomPrompt((prev) => {
      if (prev.includes(snippetText)) return prev;
      const separator = prev.trim() ? '\n\n' : '';
      const updated = prev + separator + snippetText;
      return updated.slice(0, MAX_PROMPT_LENGTH);
    });
  };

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
    return <PersonalizationSkeleton />;
  }

  const charUsagePercent = Math.min(100, Math.round((customPrompt.length / MAX_PROMPT_LENGTH) * 100));
  const activeSnippets = [
    { label: translate('agent.snippet.delivery'), text: translate('agent.snippet.deliveryText') },
    { label: translate('agent.snippet.tone'), text: translate('agent.snippet.toneText') },
    { label: translate('agent.snippet.order'), text: translate('agent.snippet.orderText') },
  ];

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
              <div className="flex items-center justify-between">
                <label
                  htmlFor="customPrompt"
                  className="text-sm font-medium text-muted-foreground"
                >
                  {translate('agent.yourInstructions')}
                </label>
                <div className="flex items-center gap-2">
                  <Sparkles className="h-3.5 w-3.5 text-primary" />
                  <span className="text-xs text-muted-foreground">{translate('agent.studio')}</span>
                </div>
              </div>

              {/* Helper template pills */}
              <div className="flex flex-wrap items-center gap-2 pb-1">
                {activeSnippets.map((snippet) => (
                  <button
                    key={snippet.label}
                    type="button"
                    onClick={() => insertSnippet(snippet.text)}
                    className="inline-flex items-center gap-1.5 rounded-full border border-slate-200/80 bg-slate-50 px-3 py-1 text-xs font-medium text-slate-700 hover:border-primary/40 hover:bg-[#E0F2F0] hover:text-[#0F3D3E] transition-colors"
                  >
                    <span>{snippet.label}</span>
                  </button>
                ))}
              </div>

              <textarea
                id="customPrompt"
                name="customPrompt"
                aria-invalid={!!validationError}
                aria-describedby={`prompt-limit${validationError || error ? ' prompt-error' : ''}`}
                value={customPrompt}
                onChange={handlePromptChange}
                dir="auto"
                style={{ unicodeBidi: 'plaintext' }}
                rows={7}
                placeholder={translate('agent.placeholder')}
                className={`w-full min-h-[220px] resize-none rounded-xl border p-4 text-sm leading-relaxed sm:leading-7 !outline-none focus:!outline-none transition-all placeholder:text-slate-400 text-start [unicode-bidi:plaintext] ${
                  validationError
                    ? 'border-destructive/40 bg-destructive/5 text-destructive focus:border-destructive focus:!shadow-[0_0_0_3px_rgba(239,68,68,0.15)]'
                    : 'bg-slate-50/40 text-slate-900 border-slate-200/95 hover:border-slate-300 focus:bg-white focus:!border-[#0F3D3E] focus:!shadow-[0_0_0_3px_rgba(15,61,62,0.12)]'
                }`}
              />

              {/* Progress bar + tabular counter */}
              <div className="space-y-1.5 pt-1">
                <div className="h-1.5 w-full overflow-hidden rounded-full bg-slate-100">
                  <div
                    className={`h-full transition-all duration-300 ${
                      customPrompt.length > MAX_PROMPT_LENGTH
                        ? 'bg-destructive'
                        : charUsagePercent > 85
                          ? 'bg-amber-500'
                          : 'bg-[#0F3D3E]'
                    }`}
                    style={{ width: `${charUsagePercent}%` }}
                  />
                </div>
                <div className="flex items-center justify-between text-xs">
                  <p id="prompt-limit" className="text-slate-400">{translate('agent.limit', { count: formatNumber(MAX_PROMPT_LENGTH) })}</p>
                  <p
                    className={`tabular-nums font-medium ${
                      customPrompt.length > MAX_PROMPT_LENGTH
                        ? 'font-bold text-destructive'
                        : 'text-slate-500'
                    }`}
                  >
                    <bdi dir="ltr">{formatNumber(customPrompt.length)} / {formatNumber(MAX_PROMPT_LENGTH)}</bdi>
                  </p>
                </div>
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
                    {translate('auth.saving')}
                  </>
                ) : (
                  <>
                    <Save className="h-5 w-5" />
                    {translate('agent.save')}
                  </>
                )}
              </Button>
            </div>
          </form>
        </Card>

        {/* Structured Enterprise guidance card */}
        <aside className="commerce-agent-guide rounded-xl border border-slate-200/80 bg-slate-50/80 p-5 shadow-sm" aria-labelledby="prompt-guide-title">
          <div className="mb-4">
            <h2 id="prompt-guide-title" className="text-base font-semibold text-foreground">{translate('agent.guide.title')}</h2>
            <p className="mt-1 text-xs text-muted-foreground leading-relaxed">{translate('agent.guide.description')}</p>
          </div>
          <div className="space-y-3.5">
            <div className="flex items-start gap-3 rounded-lg border border-slate-200/60 bg-white p-3.5 shadow-xs">
              <div className="flex h-8 w-8 shrink-0 items-center justify-center rounded-lg bg-[#E0F2F0] text-[#0F3D3E]">
                <Languages className="h-4 w-4" aria-hidden="true" />
              </div>
              <div className="min-w-0">
                <h3 className="text-sm font-semibold text-foreground">{translate('agent.guide.language')}</h3>
                <p className="mt-0.5 text-xs text-muted-foreground leading-relaxed">{translate('agent.guide.languageHint')}</p>
              </div>
            </div>
            <div className="flex items-start gap-3 rounded-lg border border-slate-200/60 bg-white p-3.5 shadow-xs">
              <div className="flex h-8 w-8 shrink-0 items-center justify-center rounded-lg bg-[#E0F2F0] text-[#0F3D3E]">
                <MessageSquare className="h-4 w-4" aria-hidden="true" />
              </div>
              <div className="min-w-0">
                <h3 className="text-sm font-semibold text-foreground">{translate('agent.guide.information')}</h3>
                <p className="mt-0.5 text-xs text-muted-foreground leading-relaxed">{translate('agent.guide.informationHint')}</p>
              </div>
            </div>
            <div className="flex items-start gap-3 rounded-lg border border-slate-200/60 bg-white p-3.5 shadow-xs">
              <div className="flex h-8 w-8 shrink-0 items-center justify-center rounded-lg bg-[#E0F2F0] text-[#0F3D3E]">
                <ListChecks className="h-4 w-4" aria-hidden="true" />
              </div>
              <div className="min-w-0">
                <h3 className="text-sm font-semibold text-foreground">{translate('agent.guide.priorities')}</h3>
                <p className="mt-0.5 text-xs text-muted-foreground leading-relaxed">{translate('agent.guide.prioritiesHint')}</p>
              </div>
            </div>
          </div>
        </aside>
      </div>
    </div>
  );
}
