'use client';

import { useI18n } from '@/lib/i18n';
import { Button, Card, Switch, Tabs } from '@/components/ui/commerce';
import { PersonalizationSkeleton } from '@/components/skeletons/PersonalizationSkeleton';
import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import Link from 'next/link';
import { useQuery } from '@tanstack/react-query';
import {
  AlertCircle,
  Bot,
  CheckCircle2,
  History,
  Loader2,
  Package,
  RotateCcw,
  Save,
  Send,
  ShieldAlert,
  Sliders,
  Sparkles,
  BookOpen,
} from 'lucide-react';
import api, { type PageResponse } from '@/lib/api';
import { useAuthSession } from '@/hooks/useAuthSession';
import { toastSuccess } from '@/lib/appToast';
import { formatRelativeTime } from '@/lib/formatRelativeTime';

interface PromptResponse {
  customPrompt: string;
  maxDiscountPercent?: number | null;
  studioConfig?: Partial<StudioConfig> | null;
  updatedAt?: string | null;
}

interface PreviewProduct {
  id: string;
  name: string;
  price: number;
  stockQuantity: number;
}

interface StudioConfig {
  agentName: string;
  tone: 'darija' | 'friendly' | 'professional';
  deliveryInfo: string;
  codRules: string;
  returnPolicy: string;
  openingHours: string;
  faqs: string;
  handoffComplaint: boolean;
  handoffWholesale: boolean;
  handoffCustom: boolean;
  fieldFullName: boolean;
  fieldPhone: boolean;
  fieldCity: boolean;
  fieldAddress: boolean;
  langDarija: boolean;
  langArabic: boolean;
  langFrench: boolean;
  avoidTopics: string;
  maxDiscount: number;
}

interface SimMessage {
  id: string;
  role: 'customer' | 'agent';
  text: string;
  time: string;
}

type StudioTab = 'persona' | 'knowledge' | 'behaviour' | 'guardrails';

const MAX_PROMPT_LENGTH = 2000;

const BIDI_NUMERIC_TOKEN = /(\+\d[\d\s-]{6,}\d|\b\d+(?:\s*[-–/]\s*\d+)+(?:h|j|s|%)?\b|\b\d+(?:[.,]\d+)?\s*(?:MAD|DH|د\.م\.|%))/gi;
const LRI = '\u2066';
const PDI = '\u2069';

function stripBidiIsolates(text: string): string {
  return text.replace(/[\u2066\u2069]/g, '');
}

function isolateNumericRuns(text: string): string {
  BIDI_NUMERIC_TOKEN.lastIndex = 0;
  return stripBidiIsolates(text).replace(BIDI_NUMERIC_TOKEN, (token) => `${LRI}${token}${PDI}`);
}

function visualIndexToRaw(visual: string, visualIndex: number): number {
  let raw = 0;
  const end = Math.min(visualIndex, visual.length);
  for (let index = 0; index < end; index += 1) {
    const char = visual[index];
    if (char !== LRI && char !== PDI) raw += 1;
  }
  return raw;
}

function rawIndexToVisual(raw: string, rawIndex: number): number {
  const visual = isolateNumericRuns(raw);
  let seen = 0;
  for (let index = 0; index < visual.length; index += 1) {
    if (seen === rawIndex) return index;
    const char = visual[index];
    if (char !== LRI && char !== PDI) seen += 1;
  }
  return visual.length;
}

function renderIsolatedBidiText(text: string): React.ReactNode {
  if (!text) return null;
  BIDI_NUMERIC_TOKEN.lastIndex = 0;
  const parts: React.ReactNode[] = [];
  let cursor = 0;
  for (const match of text.matchAll(BIDI_NUMERIC_TOKEN)) {
    const idx = match.index!;
    if (idx > cursor) parts.push(text.slice(cursor, idx));
    parts.push(
      <bdi key={idx} dir="ltr" className="tabular-nums [unicode-bidi:isolate]">
        {match[0]}
      </bdi>,
    );
    cursor = idx + match[0].length;
  }
  if (cursor < text.length) parts.push(text.slice(cursor));
  return parts;
}

const DEFAULT_STUDIO_CONFIG: StudioConfig = {
  agentName: 'Sara · SmartTijara',
  tone: 'darija',
  deliveryInfo: '',
  codRules: '',
  returnPolicy: '',
  openingHours: '',
  faqs: '',
  handoffComplaint: true,
  handoffWholesale: true,
  handoffCustom: true,
  fieldFullName: true,
  fieldPhone: true,
  fieldCity: true,
  fieldAddress: true,
  langDarija: true,
  langArabic: true,
  langFrench: true,
  avoidTopics: '',
  maxDiscount: 0,
};

export default function PersonalizationPage() {
  const { t: translate, locale, formatNumber, formatCurrency, formatDate } = useI18n();
  const session = useAuthSession();

  const [activeTab, setActiveTab] = useState<StudioTab>('persona');
  const [customPrompt, setCustomPrompt] = useState('');
  const [savedPrompt, setSavedPrompt] = useState('');
  const [previousPrompt, setPreviousPrompt] = useState<string | null>(null);
  const [studioConfig, setStudioConfig] = useState<StudioConfig>(DEFAULT_STUDIO_CONFIG);
  const [savedStudioConfig, setSavedStudioConfig] = useState<StudioConfig>(DEFAULT_STUDIO_CONFIG);

  const [isInitialLoading, setIsInitialLoading] = useState(true);
  const hasLoadedPromptRef = useRef(false);
  const [isSaving, setIsSaving] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [success, setSuccess] = useState<string | null>(null);
  const [validationError, setValidationError] = useState<string | null>(null);
  const [lastSavedAt, setLastSavedAt] = useState<string | null>(null);
  const [nowTick, setNowTick] = useState<number>(() => Date.now());

  // Live Simulator state
  const [simInput, setSimInput] = useState('');
  const [isSimTyping, setIsSimTyping] = useState(false);
  const [simMessages, setSimMessages] = useState<SimMessage[]>([]);
  const simScrollRef = useRef<HTMLDivElement | null>(null);

  const promptSavedStorageKey = session.sellerId ? `smarttijara_prompt_saved_at:${session.sellerId}` : null;
  const previousPromptKey = session.sellerId ? `smarttijara_prompt_prev:${session.sellerId}` : null;
  const studioConfigKey = session.sellerId ? `smarttijara_studio_cfg:${session.sellerId}` : null;

  const { data: productsPage } = useQuery<PageResponse<PreviewProduct>>({
    queryKey: ['products', 'agent-studio', session.sellerId, session.generation],
    queryFn: async ({ signal }) => {
      const res = await api.get<PageResponse<PreviewProduct>>('/api/products', {
        params: { page: 0, size: 5 },
        signal,
      });
      return res.data;
    },
    enabled: Boolean(session.sellerId),
    staleTime: 60_000,
  });

  const indexedProductsCount = productsPage?.totalElements ?? productsPage?.content?.length ?? 0;
  const sampleProducts = useMemo(() => productsPage?.content ?? [], [productsPage?.content]);

  useEffect(() => {
    try {
      if (promptSavedStorageKey) setLastSavedAt(localStorage.getItem(promptSavedStorageKey));
      if (previousPromptKey) setPreviousPrompt(localStorage.getItem(previousPromptKey));
      if (studioConfigKey) {
        const raw = localStorage.getItem(studioConfigKey);
        if (raw) {
          const parsed = { ...DEFAULT_STUDIO_CONFIG, ...JSON.parse(raw) } as StudioConfig;
          setStudioConfig(parsed);
          setSavedStudioConfig(parsed);
        }
      }
    } catch {}
  }, [promptSavedStorageKey, previousPromptKey, studioConfigKey]);

  useEffect(() => {
    if (!lastSavedAt) return;
    setNowTick(Date.now());
    const interval = window.setInterval(() => setNowTick(Date.now()), 30_000);
    return () => window.clearInterval(interval);
  }, [lastSavedAt]);

  const fetchPrompt = useCallback(async () => {
    try {
      if (!hasLoadedPromptRef.current) setIsInitialLoading(true);
      setError(null);
      const response = await api.get<PromptResponse>('/api/auth/prompt');
      const loaded = response.data.customPrompt ?? '';
      setCustomPrompt(loaded);
      setSavedPrompt(loaded);
      if (
        response.data.studioConfig ||
        typeof response.data.maxDiscountPercent === 'number'
      ) {
        setStudioConfig((prev) => {
          const merged: StudioConfig = {
            ...DEFAULT_STUDIO_CONFIG,
            ...prev,
            ...(response.data.studioConfig ?? {}),
            maxDiscount:
              typeof response.data.maxDiscountPercent === 'number'
                ? response.data.maxDiscountPercent
                : typeof response.data.studioConfig?.maxDiscount === 'number'
                  ? response.data.studioConfig.maxDiscount
                  : prev.maxDiscount,
          };
          setSavedStudioConfig(merged);
          try {
            if (studioConfigKey) {
              localStorage.setItem(studioConfigKey, JSON.stringify(merged));
            }
          } catch {}
          return merged;
        });
      }
      hasLoadedPromptRef.current = true;
      if (response.data.updatedAt) {
        setLastSavedAt(response.data.updatedAt);
      }
    } catch {
      if (!hasLoadedPromptRef.current) setError('agent.loadFailed');
    } finally {
      setIsInitialLoading(false);
    }
  }, [studioConfigKey]);

  useEffect(() => {
    void fetchPrompt();
  }, [fetchPrompt]);

  const nowTimeLabel = useCallback(
    () => formatDate(new Date(), { hour: '2-digit', minute: '2-digit' }),
    [formatDate],
  );

  // Initialize simulator welcome bubble when locale or agent name changes (if no user turns yet)
  useEffect(() => {
    setSimMessages((prev) => {
      const hasCustomerTurns = prev.some((m) => m.role === 'customer');
      if (hasCustomerTurns) return prev;
      return [
        {
          id: 'welcome',
          role: 'agent',
          text: translate('agent.preview.welcome', { name: studioConfig.agentName || 'SmartTijara' }),
          time: nowTimeLabel(),
        },
      ];
    });
  }, [locale, studioConfig.agentName, translate, nowTimeLabel]);

  useEffect(() => {
    if (simScrollRef.current) {
      simScrollRef.current.scrollTop = simScrollRef.current.scrollHeight;
    }
  }, [simMessages, isSimTyping]);

  const isDirty = customPrompt !== savedPrompt || JSON.stringify(studioConfig) !== JSON.stringify(savedStudioConfig);

  function handlePromptChange(event: React.ChangeEvent<HTMLTextAreaElement>) {
    const visual = event.target.value;
    const visualCaret = event.target.selectionStart ?? visual.length;
    const rawCaret = visualIndexToRaw(visual, visualCaret);
    const nextValue = stripBidiIsolates(visual);
    setError(null);
    setSuccess(null);
    setCustomPrompt(nextValue);
    window.requestAnimationFrame(() => {
      const field = document.getElementById('customPrompt');
      if (!(field instanceof HTMLTextAreaElement)) return;
      const nextCaret = rawIndexToVisual(nextValue, rawCaret);
      field.setSelectionRange(nextCaret, nextCaret);
    });

    if (nextValue.length > MAX_PROMPT_LENGTH) {
      setValidationError('agent.tooLong');
      return;
    }
    setValidationError(null);
  }

  const updateStudioField = <K extends keyof StudioConfig>(key: K, value: StudioConfig[K]) => {
    setSuccess(null);
    setStudioConfig((prev) => ({ ...prev, [key]: value }));
  };

  const insertSnippet = (snippetText: string) => {
    setCustomPrompt((prev) => {
      if (prev.includes(snippetText)) return prev;
      const separator = prev.trim() ? '\n\n' : '';
      const updated = (prev + separator + snippetText).slice(0, MAX_PROMPT_LENGTH);
      setValidationError(null);
      return updated;
    });
  };

  const syncStructuredKnowledgeToPrompt = () => {
    const lines: string[] = [];
    if (studioConfig.deliveryInfo.trim()) lines.push(`- ${studioConfig.deliveryInfo.trim()}`);
    if (studioConfig.codRules.trim()) lines.push(`- ${studioConfig.codRules.trim()}`);
    if (studioConfig.returnPolicy.trim()) lines.push(`- ${studioConfig.returnPolicy.trim()}`);
    if (studioConfig.openingHours.trim()) lines.push(`- ${studioConfig.openingHours.trim()}`);
    if (studioConfig.faqs.trim()) lines.push(`- ${studioConfig.faqs.trim()}`);
    if (studioConfig.avoidTopics.trim()) lines.push(`- ${studioConfig.avoidTopics.trim()}`);
    if (lines.length === 0) return;
    insertSnippet(lines.join('\n'));
    setActiveTab('persona');
  };

  const persistPromptValue = async (promptToSave: string, configToSave: StudioConfig, enableUndo = true) => {
    if (promptToSave.length > MAX_PROMPT_LENGTH) {
      setValidationError('agent.tooLong');
      return;
    }
    const priorPrompt = savedPrompt;
    const priorConfig = savedStudioConfig;

    // Optimistic UI state
    setValidationError(null);
    setError(null);
    setIsSaving(true);
    try {
      await api.put('/api/auth/prompt', {
        customPrompt: promptToSave,
        maxDiscountPercent: configToSave.maxDiscount,
        studioConfig: configToSave,
      });
      const savedIso = new Date().toISOString();
      setSavedPrompt(promptToSave);
      setSavedStudioConfig(configToSave);
      setLastSavedAt(savedIso);
      setNowTick(Date.now());

      if (priorPrompt !== promptToSave && priorPrompt.trim()) {
        setPreviousPrompt(priorPrompt);
        try {
          if (previousPromptKey) localStorage.setItem(previousPromptKey, priorPrompt);
        } catch {}
      }
      try {
        if (promptSavedStorageKey) localStorage.setItem(promptSavedStorageKey, savedIso);
        if (studioConfigKey) localStorage.setItem(studioConfigKey, JSON.stringify(configToSave));
      } catch {}

      setSuccess('agent.saved');
      toastSuccess(
        'agent.savedToast',
        undefined,
        enableUndo && priorPrompt !== promptToSave
          ? {
              undoLabelKey: 'common.undo',
              onUndo: () => {
                setCustomPrompt(priorPrompt);
                setStudioConfig(priorConfig);
                void persistPromptValue(priorPrompt, priorConfig, false);
              },
            }
          : undefined,
      );
    } catch {
      setError('agent.saveFailed');
    } finally {
      setIsSaving(false);
    }
  };

  async function handleSave(event?: React.FormEvent<HTMLFormElement>) {
    event?.preventDefault();
    await persistPromptValue(customPrompt, studioConfig, true);
  }

  const handleDiscardChanges = () => {
    setCustomPrompt(savedPrompt);
    setStudioConfig(savedStudioConfig);
    setValidationError(null);
    setError(null);
  };

  const handleRestorePreviousVersion = () => {
    if (!previousPrompt) return;
    setCustomPrompt(previousPrompt);
    setValidationError(null);
    toastSuccess('agent.version.restoredToast');
  };

  const buildSimulatedReply = (input: string): string => {
    const lower = input.toLocaleLowerCase();
    const asksDiscount = /takhfid|remise|promo|discount|تخفيض|نقص|solde/.test(lower);
    const asksCatalogOrPrice = /taman|prix|price|ch7al|شحال|ثمن|سعر|produit|stock|كاين|متوفر|catalogue/.test(lower);
    const looksDarijaOrAr = /[\u0600-\u06FF]|salam|ch7al|bghit|wach|taman|3afak|merhba/.test(lower);

    if (asksDiscount) {
      return studioConfig.maxDiscount <= 0
        ? translate('agent.preview.replyDiscountZero')
        : translate('agent.preview.replyDiscountAllowed', { max: formatNumber(studioConfig.maxDiscount) });
    }

    const deliverySummary = studioConfig.deliveryInfo.trim() || translate('agent.snippet.deliveryText');

    if (asksCatalogOrPrice && sampleProducts.length > 0) {
      const top = sampleProducts[0];
      const formattedPrice = formatCurrency(top.price || 0);
      if (studioConfig.tone === 'darija' || looksDarijaOrAr) {
        return translate('agent.preview.replyCatalogDarija', { product: top.name, price: formattedPrice });
      }
      return translate('agent.preview.replyCatalogFr', {
        product: top.name,
        price: formattedPrice,
        delivery: deliverySummary,
      });
    }

    const requiredFields = [
      studioConfig.fieldFullName ? translate('agent.behaviour.fieldFullName') : null,
      studioConfig.fieldPhone ? translate('agent.behaviour.fieldPhone') : null,
      studioConfig.fieldCity ? translate('agent.behaviour.fieldCity') : null,
      studioConfig.fieldAddress ? translate('agent.behaviour.fieldAddress') : null,
    ]
      .filter(Boolean)
      .join(' · ');

    return translate('agent.preview.replyGeneric', {
      delivery: deliverySummary,
      fields: requiredFields || translate('agent.behaviour.fieldPhone'),
    });
  };

  const sendSimMessage = (rawText: string) => {
    const trimmed = rawText.trim();
    if (!trimmed || isSimTyping) return;
    const customerMsg: SimMessage = {
      id: `cust-${Date.now()}`,
      role: 'customer',
      text: trimmed,
      time: nowTimeLabel(),
    };
    setSimMessages((prev) => [...prev, customerMsg]);
    setSimInput('');
    setIsSimTyping(true);

    const replyText = buildSimulatedReply(trimmed);
    window.setTimeout(() => {
      setSimMessages((prev) => [
        ...prev,
        {
          id: `ai-${Date.now()}`,
          role: 'agent',
          text: replyText,
          time: nowTimeLabel(),
        },
      ]);
      setIsSimTyping(false);
    }, 380);
  };

  if (isInitialLoading && !hasLoadedPromptRef.current) {
    return <PersonalizationSkeleton />;
  }

  const charUsagePercent = Math.min(100, Math.round((customPrompt.length / MAX_PROMPT_LENGTH) * 100));
  const activeSnippets = [
    { label: translate('agent.snippet.delivery'), text: translate('agent.snippet.deliveryText') },
    { label: translate('agent.snippet.tone'), text: translate('agent.snippet.toneText') },
    { label: translate('agent.snippet.order'), text: translate('agent.snippet.orderText') },
  ];

  return (
    <div className="ui-page commerce-agent-page pb-24">
      {/* ─── Two-Pane AI Studio (Left: Tabbed Config · Right: Live WhatsApp Simulator) ─── */}
      <div className="grid grid-cols-1 items-start gap-6 xl:grid-cols-[minmax(0,1.25fr)_400px]">
        <Card className="min-w-0 p-5 sm:p-6">
          <div className="mb-5 flex flex-wrap items-center justify-between gap-3">
            <Tabs<StudioTab>
              value={activeTab}
              onValueChange={setActiveTab}
              ariaLabel={translate('agent.studio')}
              items={[
                { value: 'persona', label: translate('agent.tab.persona'), icon: Sparkles },
                { value: 'knowledge', label: translate('agent.tab.knowledge'), icon: BookOpen },
                { value: 'behaviour', label: translate('agent.tab.behaviour'), icon: Sliders },
                { value: 'guardrails', label: translate('agent.tab.guardrails'), icon: ShieldAlert },
              ]}
            />
          </div>

          {(error || validationError) && (
            <div id="prompt-error" className="mb-5 flex items-start gap-3 rounded-lg border border-destructive/20 bg-destructive/10 p-4 text-sm font-medium text-destructive" role="alert">
              <AlertCircle className="mt-0.5 h-5 w-5 shrink-0" />
              <p>{translate(validationError || error || '', { count: formatNumber(MAX_PROMPT_LENGTH) })}</p>
            </div>
          )}

          {success && !isDirty && (
            <div className="mb-5 flex items-center gap-3 rounded-lg border border-emerald-500/25 bg-emerald-500/10 p-3.5 text-xs font-semibold text-emerald-700 dark:text-emerald-300" role="status" aria-live="polite">
              <CheckCircle2 className="h-4 w-4 shrink-0" />
              <p>{translate(success)}</p>
            </div>
          )}

          <form onSubmit={(e) => void handleSave(e)} className="space-y-6">
            {/* TAB 1: PERSONA & TONE + INSTRUCTION EDITOR */}
            {activeTab === 'persona' && (
              <div className="space-y-5">
                <div className="space-y-4">
                  <div className="space-y-1.5 sm:max-w-sm">
                    <label htmlFor="agentName" className="text-xs font-semibold text-foreground">
                      {translate('agent.persona.nameLabel')}
                    </label>
                    <input
                      id="agentName"
                      type="text"
                      dir="auto"
                      value={studioConfig.agentName}
                      onChange={(e) => updateStudioField('agentName', e.target.value)}
                      placeholder={translate('agent.persona.namePlaceholder')}
                      className="input-premium"
                    />
                  </div>

                  <div className="space-y-2">
                    <span className="block text-xs font-semibold text-foreground">
                      {translate('agent.persona.toneLabel')}
                    </span>
                    <div className="flex flex-wrap gap-2">
                      {(
                        [
                          { id: 'darija', label: translate('agent.persona.toneDarija') },
                          { id: 'friendly', label: translate('agent.persona.toneFriendly') },
                          { id: 'professional', label: translate('agent.persona.toneProfessional') },
                        ] as const
                      ).map((preset) => {
                        const selected = studioConfig.tone === preset.id;
                        return (
                          <button
                            key={preset.id}
                            type="button"
                            onClick={() => updateStudioField('tone', preset.id)}
                            className={`inline-flex items-center rounded-lg border px-3.5 py-2 text-xs font-medium transition-all ${
                              selected
                                ? 'bg-[#0F3D3E]/8 border-[#0F3D3E]/40 text-[#0F3D3E] dark:bg-emerald-500/10 dark:border-emerald-500/30 dark:text-emerald-400 font-semibold'
                                : 'bg-slate-100 dark:bg-white/5 border-slate-200 dark:border-white/10 text-slate-700 dark:text-slate-300 hover:bg-slate-200/70 dark:hover:bg-white/10'
                            }`}
                          >
                            {preset.label}
                          </button>
                        );
                      })}
                    </div>
                  </div>
                </div>

                {/* Primary Instruction Editor */}
                <div className="space-y-2 pt-1">
                  <div className="flex flex-wrap items-center justify-between gap-2">
                    <label htmlFor="customPrompt" className="text-sm font-semibold text-foreground">
                      {translate('agent.yourInstructions')}
                    </label>
                    {previousPrompt && previousPrompt !== customPrompt && (
                      <button
                        type="button"
                        onClick={handleRestorePreviousVersion}
                        className="inline-flex items-center gap-1.5 text-xs font-medium text-primary hover:underline"
                      >
                        <History className="h-3.5 w-3.5" aria-hidden="true" />
                        <span>{translate('agent.version.restore')}</span>
                      </button>
                    )}
                  </div>

                  {/* Quick-insert snippet chips */}
                  <div className="flex flex-wrap items-center gap-2 pb-1">
                    {activeSnippets.map((snippet) => (
                      <button
                        key={snippet.label}
                        type="button"
                        onClick={() => insertSnippet(snippet.text)}
                        className="inline-flex items-center gap-1.5 rounded-full border border-slate-200 bg-slate-100 px-3 py-1 text-xs font-medium text-slate-700 hover:border-slate-300 hover:bg-slate-200/70 dark:border-white/10 dark:bg-white/5 dark:text-slate-300 dark:hover:bg-white/10 transition-colors"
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
                    value={isolateNumericRuns(customPrompt)}
                    onChange={handlePromptChange}
                    dir="auto"
                    style={{ unicodeBidi: 'plaintext' }}
                    rows={8}
                    placeholder={translate('agent.placeholder')}
                    className={`w-full min-h-[210px] resize-none rounded-xl border p-4 text-sm leading-relaxed !outline-none focus:!outline-none transition-all placeholder:text-muted-foreground/70 text-start ${
                      validationError
                        ? 'border-destructive/50 bg-destructive/5 text-destructive'
                        : 'border-border bg-muted/25 text-foreground hover:border-input focus:bg-card focus:border-ring focus:ring-2 focus:ring-ring/15'
                    }`}
                  />

                  <div className="space-y-1.5 pt-1">
                    <div className="h-1.5 w-full overflow-hidden rounded-full bg-muted">
                      <div
                        className={`h-full transition-all duration-300 ${
                          customPrompt.length > MAX_PROMPT_LENGTH
                            ? 'bg-destructive'
                            : charUsagePercent > 85
                              ? 'bg-amber-500'
                              : 'bg-primary'
                        }`}
                        style={{ width: `${charUsagePercent}%` }}
                      />
                    </div>
                    <div className="flex items-center justify-between text-xs">
                      <p id="prompt-limit" className="text-muted-foreground">
                        {translate('agent.limit', { count: formatNumber(MAX_PROMPT_LENGTH) })}
                      </p>
                      <p
                        className={`tabular-nums font-medium ${
                          customPrompt.length > MAX_PROMPT_LENGTH ? 'font-bold text-destructive' : 'text-muted-foreground'
                        }`}
                      >
                        <bdi dir="ltr">{formatNumber(customPrompt.length)} / {formatNumber(MAX_PROMPT_LENGTH)}</bdi>
                      </p>
                    </div>
                  </div>
                </div>
              </div>
            )}

            {/* TAB 2: KNOWLEDGE BASE */}
            {activeTab === 'knowledge' && (
              <div className="space-y-4">
                <div className="flex flex-wrap items-center justify-between gap-3 rounded-xl border border-slate-200/80 bg-slate-50/80 dark:border-white/10 dark:bg-white/[0.03] p-4">
                  <div className="flex items-center gap-3">
                    <div className="flex h-9 w-9 shrink-0 items-center justify-center rounded-lg bg-slate-200/70 text-slate-700 dark:bg-white/[0.08] dark:text-slate-200">
                      <Package className="h-4.5 w-4.5" aria-hidden="true" />
                    </div>
                    <div>
                      <p className="text-sm font-semibold text-foreground">{translate('agent.knowledge.productsSync')}</p>
                      <p className="text-xs text-muted-foreground">
                        {translate('agent.knowledge.productsCount', { count: formatNumber(indexedProductsCount) })}
                      </p>
                    </div>
                  </div>
                  <Link href="/dashboard/products" className="ui-button ui-button--secondary text-xs">
                    {translate('overview.manage')}
                  </Link>
                </div>

                <div className="grid grid-cols-1 gap-4 sm:grid-cols-2">
                  <div className="space-y-1.5">
                    <label htmlFor="kb-delivery" className="text-xs font-semibold text-foreground">
                      {translate('agent.knowledge.deliveryLabel')}
                    </label>
                    <textarea
                      id="kb-delivery"
                      dir="auto"
                      rows={3}
                      value={studioConfig.deliveryInfo}
                      onChange={(e) => updateStudioField('deliveryInfo', e.target.value)}
                      placeholder={translate('agent.knowledge.deliveryPlaceholder')}
                      className="input-premium min-h-[100px] h-auto resize-none leading-relaxed"
                    />
                  </div>
                  <div className="space-y-1.5">
                    <label htmlFor="kb-cod" className="text-xs font-semibold text-foreground">
                      {translate('agent.knowledge.codLabel')}
                    </label>
                    <textarea
                      id="kb-cod"
                      dir="auto"
                      rows={3}
                      value={studioConfig.codRules}
                      onChange={(e) => updateStudioField('codRules', e.target.value)}
                      placeholder={translate('agent.knowledge.codPlaceholder')}
                      className="input-premium min-h-[100px] h-auto resize-none leading-relaxed"
                    />
                  </div>
                  <div className="space-y-1.5">
                    <label htmlFor="kb-returns" className="text-xs font-semibold text-foreground">
                      {translate('agent.knowledge.returnsLabel')}
                    </label>
                    <textarea
                      id="kb-returns"
                      dir="auto"
                      rows={3}
                      value={studioConfig.returnPolicy}
                      onChange={(e) => updateStudioField('returnPolicy', e.target.value)}
                      placeholder={translate('agent.knowledge.returnsPlaceholder')}
                      className="input-premium min-h-[100px] h-auto resize-none leading-relaxed"
                    />
                  </div>
                  <div className="space-y-1.5">
                    <label htmlFor="kb-hours" className="text-xs font-semibold text-foreground">
                      {translate('agent.knowledge.hoursLabel')}
                    </label>
                    <textarea
                      id="kb-hours"
                      dir="auto"
                      rows={3}
                      value={studioConfig.openingHours}
                      onChange={(e) => updateStudioField('openingHours', e.target.value)}
                      placeholder={translate('agent.knowledge.hoursPlaceholder')}
                      className="input-premium min-h-[100px] h-auto resize-none leading-relaxed"
                    />
                  </div>
                </div>

                <div className="space-y-1.5">
                  <label htmlFor="kb-faqs" className="text-xs font-semibold text-foreground">
                    {translate('agent.knowledge.faqLabel')}
                  </label>
                  <textarea
                    id="kb-faqs"
                    dir="auto"
                    rows={4}
                    value={studioConfig.faqs}
                    onChange={(e) => updateStudioField('faqs', e.target.value)}
                    placeholder={translate('agent.knowledge.faqPlaceholder')}
                    className="input-premium min-h-[112px] h-auto resize-none leading-relaxed"
                  />
                </div>

                <div className="flex justify-end">
                  <Button type="button" variant="secondary" onClick={syncStructuredKnowledgeToPrompt}>
                    <Sparkles className="h-4 w-4" aria-hidden="true" />
                    {translate('agent.knowledge.syncToPrompt')}
                  </Button>
                </div>
              </div>
            )}

            {/* TAB 3: BEHAVIOUR */}
            {activeTab === 'behaviour' && (
              <div className="space-y-6">
                <div className="space-y-2.5">
                  <h3 className="text-sm font-semibold text-foreground">{translate('agent.behaviour.handoffTitle')}</h3>
                  <div className="space-y-2">
                    {(
                      [
                        { key: 'handoffComplaint', label: translate('agent.behaviour.handoffComplaint') },
                        { key: 'handoffWholesale', label: translate('agent.behaviour.handoffWholesale') },
                        { key: 'handoffCustom', label: translate('agent.behaviour.handoffCustom') },
                      ] as const
                    ).map((item) => (
                      <div key={item.key} className="flex items-center justify-between rounded-lg border border-border bg-muted/25 px-3.5 py-2.5">
                        <span className="text-sm text-foreground">{item.label}</span>
                        <Switch
                          checked={studioConfig[item.key]}
                          onCheckedChange={(val) => updateStudioField(item.key, val)}
                          ariaLabel={item.label}
                        />
                      </div>
                    ))}
                  </div>
                </div>

                <div className="space-y-2.5">
                  <h3 className="text-sm font-semibold text-foreground">{translate('agent.behaviour.orderFieldsTitle')}</h3>
                  <div className="grid grid-cols-2 gap-2 sm:grid-cols-4">
                    {(
                      [
                        { key: 'fieldFullName', label: translate('agent.behaviour.fieldFullName') },
                        { key: 'fieldPhone', label: translate('agent.behaviour.fieldPhone') },
                        { key: 'fieldCity', label: translate('agent.behaviour.fieldCity') },
                        { key: 'fieldAddress', label: translate('agent.behaviour.fieldAddress') },
                      ] as const
                    ).map((field) => {
                      const active = studioConfig[field.key];
                      return (
                        <button
                          key={field.key}
                          type="button"
                          aria-pressed={active}
                          onClick={() => updateStudioField(field.key, !active)}
                          className={`flex items-center justify-center gap-1.5 rounded-lg border px-3 py-2 text-xs font-medium transition-colors ${
                            active
                              ? 'bg-[#0F3D3E]/8 border-[#0F3D3E]/40 text-[#0F3D3E] dark:bg-emerald-500/10 dark:border-emerald-500/30 dark:text-emerald-400 font-semibold'
                              : 'bg-slate-100 dark:bg-white/5 border-slate-200 dark:border-white/10 text-slate-700 dark:text-slate-300 hover:bg-slate-200/70 dark:hover:bg-white/10'
                          }`}
                        >
                          {active && <CheckCircle2 className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />}
                          <span>{field.label}</span>
                        </button>
                      );
                    })}
                  </div>
                </div>

                <div className="space-y-2.5">
                  <h3 className="text-sm font-semibold text-foreground">{translate('agent.behaviour.languagesTitle')}</h3>
                  <div className="grid grid-cols-1 gap-2 sm:grid-cols-3">
                    {(
                      [
                        { key: 'langDarija', label: translate('agent.behaviour.langDarija') },
                        { key: 'langArabic', label: translate('agent.behaviour.langArabic') },
                        { key: 'langFrench', label: translate('agent.behaviour.langFrench') },
                      ] as const
                    ).map((lang) => {
                      const active = studioConfig[lang.key];
                      return (
                        <button
                          key={lang.key}
                          type="button"
                          aria-pressed={active}
                          onClick={() => updateStudioField(lang.key, !active)}
                          className={`flex items-center justify-between rounded-lg border px-3.5 py-2.5 text-xs font-medium transition-colors ${
                            active
                              ? 'bg-[#0F3D3E]/8 border-[#0F3D3E]/40 text-[#0F3D3E] dark:bg-emerald-500/10 dark:border-emerald-500/30 dark:text-emerald-400 font-semibold'
                              : 'bg-slate-100 dark:bg-white/5 border-slate-200 dark:border-white/10 text-slate-700 dark:text-slate-300 hover:bg-slate-200/70 dark:hover:bg-white/10'
                          }`}
                        >
                          <span>{lang.label}</span>
                          {active && <CheckCircle2 className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />}
                        </button>
                      );
                    })}
                  </div>
                </div>
              </div>
            )}

            {/* TAB 4: GUARDRAILS */}
            {activeTab === 'guardrails' && (
              <div className="space-y-5">
                <div className="space-y-1.5">
                  <label htmlFor="guard-avoid" className="text-xs font-semibold text-foreground">
                    {translate('agent.guardrails.avoidLabel')}
                  </label>
                  <textarea
                    id="guard-avoid"
                    dir="auto"
                    rows={4}
                    value={studioConfig.avoidTopics}
                    onChange={(e) => updateStudioField('avoidTopics', e.target.value)}
                    placeholder={translate('agent.guardrails.avoidPlaceholder')}
                    className="input-premium min-h-[112px] h-auto resize-none leading-relaxed"
                  />
                </div>

                <div className="space-y-2">
                  <div className="flex items-center justify-between">
                    <label className="text-xs font-semibold text-foreground">
                      {translate('agent.guardrails.maxDiscountLabel')}
                    </label>
                    <span className="rounded-md border border-slate-200/80 bg-slate-100 px-2 py-0.5 text-xs font-bold tabular-nums text-slate-800 dark:border-white/10 dark:bg-white/[0.06] dark:text-slate-200">
                      {formatNumber(studioConfig.maxDiscount)}%
                    </span>
                  </div>
                  <div className="flex flex-wrap gap-2">
                    {[0, 5, 10, 15, 20].map((pct) => (
                      <button
                        key={pct}
                        type="button"
                        onClick={() => updateStudioField('maxDiscount', pct)}
                        className={`rounded-lg border px-3.5 py-2 text-xs font-semibold tabular-nums transition-colors ${
                          studioConfig.maxDiscount === pct
                            ? 'bg-[#0F3D3E]/8 border-[#0F3D3E]/40 text-[#0F3D3E] dark:bg-emerald-500/10 dark:border-emerald-500/30 dark:text-emerald-400'
                            : 'bg-slate-100 dark:bg-white/5 border-slate-200 dark:border-white/10 text-slate-700 dark:text-slate-300 hover:bg-slate-200/70 dark:hover:bg-white/10'
                        }`}
                      >
                        {formatNumber(pct)}%
                      </button>
                    ))}
                  </div>
                  <p className="text-xs text-muted-foreground">{translate('agent.guardrails.maxDiscountHint')}</p>
                </div>
              </div>
            )}

            {/* Form Footer + Versioning */}
            <div className="commerce-form-footer items-start">
              <p className="text-xs text-muted-foreground sm:pt-2.5">{translate('agent.applyHint')}</p>
              <div className="flex w-full sm:w-auto flex-col items-stretch sm:items-end gap-1.5">
                <Button type="submit" variant="primary" disabled={isSaving || !!validationError}>
                  {isSaving ? (
                    <>
                      <Loader2 className="h-4 w-4 animate-spin" />
                      {translate('auth.saving')}
                    </>
                  ) : (
                    <>
                      <Save className="h-4 w-4" />
                      {translate('agent.save')}
                    </>
                  )}
                </Button>
                {lastSavedAt && (
                  <p className="text-xs text-muted-foreground text-center sm:text-end tabular-nums">
                    {translate('agent.lastModified', {
                      time: formatRelativeTime(lastSavedAt, { now: new Date(nowTick), locale }),
                    })}
                  </p>
                )}
              </div>
            </div>
          </form>
        </Card>

        {/* ─── Right Pane: Live WhatsApp-Style Preview Chat ─────────────────── */}
        <aside className="xl:sticky xl:top-6 overflow-hidden rounded-2xl border border-slate-200/80 dark:border-white/10 bg-card shadow-sm">
          {/* Simulator Header */}
          <div className="flex items-center justify-between gap-2 bg-slate-50/80 dark:bg-white/[0.03] border-b border-slate-200/80 dark:border-white/10 px-4 py-3 text-slate-900 dark:text-slate-100">
            <div className="flex items-center gap-2.5 min-w-0">
              <div className="relative flex h-9 w-9 shrink-0 items-center justify-center rounded-full bg-slate-200/80 text-slate-700 ring-1 ring-slate-300/60 dark:bg-white/[0.08] dark:text-slate-200 dark:ring-white/10">
                <Bot className="h-4.5 w-4.5" aria-hidden="true" />
              </div>
              <div className="min-w-0">
                <p className="truncate text-sm font-semibold leading-tight text-slate-900 dark:text-slate-100">
                  {studioConfig.agentName || translate('agent.preview.title')}
                </p>
                <p className="mt-0.5 flex items-center gap-1.5 truncate text-xs text-slate-600 dark:text-slate-300">
                  <span aria-hidden="true" className="h-2 w-2 shrink-0 rounded-full bg-emerald-500" />
                  <span>{translate('agent.preview.online')}</span>
                </p>
              </div>
            </div>
            <button
              type="button"
              onClick={() =>
                setSimMessages([
                  {
                    id: `welcome-${Date.now()}`,
                    role: 'agent',
                    text: translate('agent.preview.welcome', { name: studioConfig.agentName || 'SmartTijara' }),
                    time: nowTimeLabel(),
                  },
                ])
              }
              aria-label={translate('agent.preview.reset')}
              title={translate('agent.preview.reset')}
              className="flex h-8 w-8 shrink-0 items-center justify-center rounded-lg text-slate-500 hover:bg-slate-200/60 hover:text-slate-900 dark:text-slate-400 dark:hover:bg-white/[0.08] dark:hover:text-slate-100 transition-colors"
            >
              <RotateCcw className="h-4 w-4" aria-hidden="true" />
            </button>
          </div>

          {/* Simulator Thread */}
          <div
            ref={simScrollRef}
            className="whatsapp-chat-bg dark:!bg-[#0B0F17] dark:!bg-none custom-scrollbar flex h-[340px] flex-col gap-2.5 overflow-y-auto p-4"
          >
            {simMessages.map((msg) => (
              <div
                key={msg.id}
                dir="auto"
                className={`flex flex-col max-w-[85%] rounded-2xl px-3.5 py-2.5 text-sm shadow-2xs ${
                  msg.role === 'customer'
                    ? 'self-end bg-white border border-slate-200/80 text-slate-900 dark:bg-white/[0.06] dark:border-white/10 dark:text-slate-100'
                    : 'self-start bg-slate-100/90 border border-slate-200/80 text-slate-900 dark:bg-slate-800/70 dark:border-white/10 dark:text-slate-100'
                }`}
              >
                <p dir="auto" style={{ unicodeBidi: 'plaintext' }} className="whitespace-pre-wrap leading-relaxed break-words">
                  {renderIsolatedBidiText(msg.text)}
                </p>
                <span dir="ltr" className="mt-1 self-end text-xs tabular-nums text-muted-foreground [unicode-bidi:isolate]">
                  {msg.time}
                </span>
              </div>
            ))}
            {isSimTyping && (
              <div className="self-start rounded-2xl border border-border bg-card px-4 py-2.5 text-xs text-muted-foreground">
                •••
              </div>
            )}
          </div>

          {/* Quick Test Prompts */}
          <div className="flex flex-wrap gap-1.5 border-t border-border bg-muted/35 px-3 py-2">
            {(['agent.preview.sample1', 'agent.preview.sample2', 'agent.preview.sample3'] as const).map((sampleKey) => {
              const sampleText = translate(sampleKey);
              return (
                <button
                  key={sampleKey}
                  type="button"
                  onClick={() => sendSimMessage(sampleText)}
                  className="max-w-full truncate rounded-full border border-border bg-card px-2.5 py-1 text-xs font-medium text-muted-foreground hover:border-primary/40 hover:text-foreground transition-colors"
                >
                  <bdi>{sampleText}</bdi>
                </button>
              );
            })}
          </div>

          {/* Simulator Input */}
          <form
            onSubmit={(e) => {
              e.preventDefault();
              sendSimMessage(simInput);
            }}
            className="flex items-center gap-2 border-t border-border bg-card p-3"
          >
            <input
              type="text"
              dir="auto"
              value={simInput}
              onChange={(e) => setSimInput(e.target.value)}
              placeholder={translate('agent.preview.placeholder')}
              aria-label={translate('agent.preview.placeholder')}
              className="input-premium flex-1 h-9 text-xs"
            />
            <button
              type="submit"
              disabled={!simInput.trim() || isSimTyping}
              aria-label={translate('agent.preview.send')}
              className="flex h-9 w-9 shrink-0 items-center justify-center rounded-lg bg-primary text-primary-foreground disabled:opacity-50 transition-opacity"
            >
              <Send className="h-4 w-4 rtl:-scale-x-100" aria-hidden="true" />
            </button>
          </form>
        </aside>
      </div>

      {/* ─── Sticky Unsaved-Changes Bar ──────────────────────────────────────── */}
      {isDirty && (
        <div
          role="region"
          aria-label={translate('agent.unsaved.message')}
          className="fixed inset-x-4 bottom-20 lg:bottom-6 z-40 mx-auto flex max-w-2xl flex-wrap items-center justify-between gap-3 rounded-xl border border-border bg-card/95 px-4 py-3 shadow-xl backdrop-blur-md animate-fade-in-up"
        >
          <div className="flex items-center gap-2.5 text-sm font-medium text-foreground">
            <span aria-hidden="true" className="h-2 w-2 rounded-full bg-amber-500" />
            <span>{translate('agent.unsaved.message')}</span>
          </div>
          <div className="flex items-center gap-2">
            <Button type="button" variant="ghost" onClick={handleDiscardChanges} disabled={isSaving}>
              {translate('agent.unsaved.discard')}
            </Button>
            <Button type="button" variant="primary" onClick={() => void handleSave()} disabled={isSaving || !!validationError}>
              {isSaving ? <Loader2 className="h-4 w-4 animate-spin" /> : <Save className="h-4 w-4" />}
              {translate('agent.save')}
            </Button>
          </div>
        </div>
      )}
    </div>
  );
}
