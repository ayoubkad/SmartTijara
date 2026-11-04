'use client';

import { productCategoryLabel } from '../utils';
import { useI18n } from '@/lib/i18n';
import React, { useEffect, useRef, useState } from 'react';
import { AlertCircle, CheckCircle2, ChevronDown, Download, FileText, Loader2, UploadCloud, X } from 'lucide-react';
import { Badge, Button, GlassSurface } from '@/components/ui/commerce';
import { useDialogFocus } from '@/hooks/useDialogFocus';
import { useAuthSession } from '@/hooks/useAuthSession';
import { authStorage, type SessionSnapshot } from '@/lib/api';
import {
  analyzeProductCsv, executeProductCsvImport, downloadProductCsvTemplate, downloadCsvBlob,
  PRODUCT_CSV_FIELDS, PRODUCT_CSV_MAX_FILE_BYTES,
  missingProductCsvMappings, productCsvError, productCsvResultPhase, productCsvMessageKey, productCsvWarningKey,
  type ProductCsvAnalysis, type ProductCsvMappings, type ProductCsvImportResult,
  type ProductCsvPreviewRow, type ProductCsvRowError,
} from '@/lib/productImport';

type Phase = 'IDLE' | 'FILE_SELECTED' | 'ANALYZING' | 'MAPPING_REQUIRED' | 'READY_TO_IMPORT' | 'IMPORTING' | 'SUCCESS' | 'PARTIAL_SUCCESS' | 'ERROR';
interface ImportState {
  phase: Phase; file: File | null; analysis: ProductCsvAnalysis | null;
  mappings: ProductCsvMappings; result: ProductCsvImportResult | null; error: string | { key: string; fields: typeof PRODUCT_CSV_FIELDS[number][] } | null;
}
const initialState: ImportState = { phase: 'IDLE', file: null, analysis: null, mappings: {}, result: null, error: null };

function RowErrors({ errors }: { errors: ProductCsvRowError[] }) {
  const { t, formatNumber: count } = useI18n();
  if (!errors.length) return null;
  return <details className="rounded-lg border border-border bg-muted p-3">
    <summary className="flex cursor-pointer items-center gap-2 text-sm font-semibold text-foreground"><ChevronDown className="h-4 w-4 shrink-0" aria-hidden="true" /><span>{t('products.csv.viewErrors', { count: count(errors.length) })}</span></summary>
    <ul className="mt-3 space-y-2 text-sm text-muted-foreground">
      {errors.map((error, index) => <li key={`${error.rowNumber}-${error.field}-${index}`}>
        <span className="font-semibold text-foreground">{t('products.csv.row', { count: count(error.rowNumber) })}</span> — {t(productCsvMessageKey(error.code))}
      </li>)}
    </ul>
  </details>;
}

function Preview({ rows }: { rows: ProductCsvPreviewRow[] }) {
  const { t, formatCurrency, formatNumber } = useI18n();
  if (!rows.length) return null;
  return <section aria-labelledby="csv-preview-title" className="space-y-3">
    <div><h3 id="csv-preview-title" className="text-base font-semibold text-foreground">{t('products.csv.previewTitle')}</h3>
      <p className="mt-1 text-sm text-muted-foreground">{t('products.csv.previewHelp')}</p></div>
    <div className="hidden min-w-0 overflow-x-auto rounded-lg border border-border sm:block">
      <table className="w-full table-fixed text-start text-sm">
        <thead className="bg-muted text-muted-foreground"><tr>{[t('products.table.product'), t('products.field.price'), t('products.csv.field.stock'), t('products.csv.field.category')].map(label => <th key={label} className="p-3 font-semibold">{label}</th>)}</tr></thead>
        <tbody>{rows.map(row => <tr key={row.rowNumber} className="border-t border-border align-top">
          <td className="break-words p-3 text-foreground" dir="auto">{row.name || t('products.csv.nameMissing')}{!row.valid && <span className="mt-1 block text-xs text-destructive">{t('products.csv.correct')}</span>}</td>
          <td className="break-words p-3" dir="ltr">{row.price ? row.valid ? formatCurrency(row.price) : row.price : '—'}</td>
          <td className="break-words p-3" dir="ltr">{row.stock ? row.valid ? formatNumber(row.stock) : row.stock : '—'}</td>
          <td className="break-words p-3" dir="auto">{productCategoryLabel(row.category, t)}</td>
        </tr>)}</tbody>
      </table>
    </div>
    <ul className="space-y-2 sm:hidden" aria-label={t('products.csv.previewTitle')}>
      {rows.map(row => <li key={row.rowNumber} className="rounded-lg border border-border p-3">
        <div className="flex min-w-0 items-start justify-between gap-2"><p className="min-w-0 break-words font-semibold text-foreground" dir="auto">{row.name || t('products.csv.nameMissing')}</p>
          {!row.valid && <Badge tone="danger" className="shrink-0">{t('products.csv.correct')}</Badge>}</div>
        <dl className="mt-2 grid grid-cols-2 gap-2 text-sm"><div><dt className="text-muted-foreground">{t('products.field.price')}</dt><dd className="break-words" dir="ltr">{row.price ? row.valid ? formatCurrency(row.price) : row.price : '—'}</dd></div>
          <div><dt className="text-muted-foreground">{t('products.csv.field.stock')}</dt><dd dir="ltr">{row.stock ? row.valid ? formatNumber(row.stock) : row.stock : '—'}</dd></div>
          <div className="col-span-2"><dt className="text-muted-foreground">{t('products.csv.field.category')}</dt><dd className="break-words" dir="auto">{productCategoryLabel(row.category, t)}</dd></div></dl>
      </li>)}
    </ul>
  </section>;
}

export function ProductCsvImportDialog({ onClose, onImported }: { onClose: () => void; onImported: () => Promise<void> | void }) {
  const { t, locale, formatNumber: count } = useI18n();
  const plural = (key: string, value: number) => t(`products.csv.${key}.${new Intl.PluralRules(locale).select(value)}`, { count: count(value) });
  const session = useAuthSession();
  const [state, setState] = useState<ImportState>(initialState);
  const [templateLoading, setTemplateLoading] = useState(false);
  const [templateError, setTemplateError] = useState<string | null>(null);
  const [refreshNotice, setRefreshNotice] = useState<string | null>(null);
  const fileInput = useRef<HTMLInputElement>(null);
  const operation = useRef<AbortController | null>(null);
  const templateOperation = useRef<AbortController | null>(null);
  const version = useRef(0);
  const executeLocked = useRef(false);
  const fileOwner = useRef<{ file: File; session: SessionSnapshot } | null>(null);
  const mounted = useRef(true);
  useDialogFocus('import-modal-title');

  useEffect(() => {
    mounted.current = true;
    return () => { mounted.current = false; operation.current?.abort(); templateOperation.current?.abort(); };
  }, []);

  useEffect(() => {
    version.current++;
    operation.current?.abort();
    templateOperation.current?.abort();
    templateOperation.current = null;
    executeLocked.current = false;
    fileOwner.current = null;
    setState(initialState);
    setTemplateLoading(false);
    setTemplateError(null);
    setRefreshNotice(null);
  }, [session.generation]);

  const close = () => {
    if (executeLocked.current) return;
    version.current++;
    operation.current?.abort();
    onClose();
  };

  useEffect(() => {
    const onEscape = (event: KeyboardEvent) => {
      if (event.key === 'Escape' && !executeLocked.current) {
        version.current++;
        operation.current?.abort();
        onClose();
      }
    };
    window.addEventListener('keydown', onEscape);
    return () => window.removeEventListener('keydown', onEscape);
  }, [onClose]);

  const analyze = async (file: File, mappings?: ProductCsvMappings) => {
    const owner = fileOwner.current;
    if (executeLocked.current || !owner || owner.file !== file || !authStorage.isCurrentSession(owner.session)) return;
    operation.current?.abort();
    const controller = new AbortController();
    operation.current = controller;
    const requestVersion = ++version.current;
    const identity = owner.session;
    const current = () => mounted.current && requestVersion === version.current && !controller.signal.aborted && authStorage.isCurrentSession(identity);
    setState(previous => ({ ...previous, phase: 'ANALYZING', file, error: null, result: null }));
    try {
      const analysis = await analyzeProductCsv(file, mappings, controller.signal);
      if (!current()) return;
      const ready = analysis.canImport && !analysis.requiresConfirmation;
      const phase: Phase = ready ? 'READY_TO_IMPORT' : analysis.status === 'ERROR' ? 'ERROR' : 'MAPPING_REQUIRED';
      setState({ phase, file, analysis, mappings: analysis.mappings, result: null, error: phase === 'ERROR' ? productCsvMessageKey(analysis.code, 'products.csv.errors.analyze') : null });
    } catch (error) {
      if (!current()) return;
      const failure = productCsvError(error, 'products.csv.errors.analyze');
      setState(previous => ({ ...previous, phase: 'ERROR', analysis: failure.analysis ?? previous.analysis, result: failure.result, error: failure.messageKey }));
    }
  };

  const chooseFile = (event: React.ChangeEvent<HTMLInputElement>) => {
    const file = event.target.files?.[0];
    event.target.value = '';
    if (!file || executeLocked.current) return;
    fileOwner.current = { file, session: authStorage.getSessionSnapshot() };
    version.current++;
    operation.current?.abort();
    setRefreshNotice(null);
    setTemplateError(null);
    if (!file.size || file.size > PRODUCT_CSV_MAX_FILE_BYTES) {
      setState({ ...initialState, phase: 'ERROR', file, error: file.size ? 'products.csv.errors.fileTooLarge' : 'products.csv.errors.empty' });
      return;
    }
    setState({ ...initialState, phase: 'FILE_SELECTED', file });
    void analyze(file);
  };

  const template = async () => {
    if (templateOperation.current) return;
    const controller = new AbortController();
    templateOperation.current = controller;
    const identity = authStorage.getSessionSnapshot();
    setTemplateLoading(true);
    setTemplateError(null);
    try {
      const blob = await downloadProductCsvTemplate(controller.signal);
      if (mounted.current && !controller.signal.aborted && authStorage.isCurrentSession(identity)) downloadCsvBlob(blob, 'products_template.csv');
    } catch (error) {
      if (mounted.current && !controller.signal.aborted && authStorage.isCurrentSession(identity)) setTemplateError(productCsvError(error, 'products.csv.errors.template').messageKey);
    } finally {
      if (templateOperation.current === controller) templateOperation.current = null;
      if (mounted.current && authStorage.isCurrentSession(identity)) setTemplateLoading(false);
    }
  };

  const confirmMappings = () => {
    if (!state.analysis || !state.file || executeLocked.current) return;
    const missing = missingProductCsvMappings(state.analysis, state.mappings);
    if (missing.length) {
      setState(previous => ({ ...previous, error: { key: 'products.csv.missingMappings', fields: missing } }));
      return;
    }
    const values = Object.values(state.mappings);
    if (new Set(values).size !== values.length) {
      setState(previous => ({ ...previous, error: 'products.csv.errors.uniqueMapping' }));
      return;
    }
    void analyze(state.file, state.mappings);
  };

  const execute = async () => {
    if (executeLocked.current || state.phase !== 'READY_TO_IMPORT' || !state.file || !state.analysis?.canImport || state.analysis.validRows <= 0) return;
    const owner = fileOwner.current;
    if (!owner || owner.file !== state.file || !authStorage.isCurrentSession(owner.session)) return;
    executeLocked.current = true;
    const identity = owner.session;
    const requestVersion = ++version.current;
    const controller = new AbortController();
    operation.current = controller;
    const current = () => mounted.current && requestVersion === version.current && !controller.signal.aborted && authStorage.isCurrentSession(identity);
    setState(previous => ({ ...previous, phase: 'IMPORTING', error: null }));
    try {
      const result = await executeProductCsvImport(state.file, state.mappings, controller.signal);
      if (!current()) return;
      const phase = productCsvResultPhase(result);
      setState(previous => ({ ...previous, phase, result, error: phase === 'ERROR'
        ? result.importedCount === 0 ? 'products.csv.errors.zeroImported'
          : 'products.csv.errors.uncertain'
        : null }));
      if (phase !== 'ERROR') {
        // Persistence is complete. A slow catalog refetch must not trap the
        // merchant in a finished dialog; the completed phase blocks resubmit.
        executeLocked.current = false;
        try { await onImported(); }
        catch { if (current()) setRefreshNotice('products.csv.refreshNotice'); }
      }
    } catch (error) {
      if (!current()) return;
      const failure = productCsvError(error, 'products.csv.errors.uncertain');
      setState(previous => ({ ...previous, phase: 'ERROR', analysis: failure.analysis ?? previous.analysis, result: failure.result, error: failure.messageKey }));
    } finally {
      if (requestVersion === version.current) executeLocked.current = false;
    }
  };

  const importing = state.phase === 'IMPORTING';
  const analyzing = state.phase === 'ANALYZING';
  const completed = state.phase === 'SUCCESS' || state.phase === 'PARTIAL_SUCCESS';
  const analysis = state.analysis;
  const showMapping = state.phase === 'MAPPING_REQUIRED';
  const errors = state.result?.rowErrors ?? analysis?.rowErrors ?? [];
  const warnings = state.result?.warnings ?? analysis?.warnings ?? [];
  const mappingRequired = Boolean(analysis?.requiresConfirmation || analysis?.missingFields.length);

  return <div className="product-csv-import-dialog fixed inset-0 z-[100] flex items-center justify-center p-4" role="dialog" aria-modal="true" aria-labelledby="import-modal-title">
    <button type="button" className="ui-dialog-backdrop absolute inset-0" onClick={close} disabled={importing} aria-label={t('products.csv.close')} tabIndex={-1} />
    <GlassSurface variant="dialog" className="relative flex max-h-[90dvh] w-full max-w-3xl flex-col overflow-hidden">
      <div className="flex shrink-0 items-center justify-between gap-3 border-b border-border p-4 sm:p-5">
        <div className="min-w-0"><h2 id="import-modal-title" className="text-lg font-semibold text-foreground sm:text-xl">{t('products.csv.title')}</h2>
          <p className="mt-1 text-sm text-muted-foreground">{t('products.csv.description')}</p></div>
        <Button variant="ghost" onClick={close} disabled={importing} aria-label={t('products.csv.close')} className="shrink-0 px-2"><X className="h-5 w-5" aria-hidden="true" /></Button>
      </div>
      <div className="min-h-0 min-w-0 space-y-5 overflow-y-auto p-4 sm:p-6" aria-busy={analyzing || importing}>
        <div className="flex flex-col gap-3 rounded-lg border border-border bg-muted p-3 sm:flex-row sm:items-center sm:justify-between">
          <div><p className="text-sm font-semibold text-foreground">{t('products.csv.templateTitle')}</p><p className="mt-1 text-sm text-muted-foreground">{t('products.csv.templateHelp')}</p></div>
          <Button onClick={() => void template()} disabled={templateLoading} className="shrink-0 text-xs uppercase">
            {templateLoading ? <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" /> : <Download className="h-4 w-4" aria-hidden="true" />} {t('products.csv.downloadTemplate')}
          </Button>
        </div>
        {templateError && <p role="alert" className="text-sm text-destructive">{t(templateError)}</p>}
        <input ref={fileInput} id="products-csv" type="file" accept=".csv,text/csv,text/tab-separated-values" className="sr-only" tabIndex={-1} onChange={chooseFile} disabled={importing} aria-label={t('products.csv.fileLabel')} />
        <div className="flex min-w-0 flex-col gap-3 rounded-lg border border-dashed border-input p-4 sm:flex-row sm:items-center sm:justify-between">
          <div className="flex min-w-0 items-start gap-3"><FileText className="mt-0.5 h-5 w-5 shrink-0 text-primary" aria-hidden="true" /><div className="min-w-0">
            <p className="break-all text-sm font-semibold text-foreground">{state.file?.name || t('products.csv.chooseCatalog')}</p><p className="mt-1 text-sm text-muted-foreground">{t('products.csv.limits')}</p></div></div>
          <Button onClick={() => fileInput.current?.click()} disabled={importing} className="shrink-0"><UploadCloud className="h-4 w-4" aria-hidden="true" />{state.file ? t('products.csv.chooseAnother') : t('products.csv.chooseFile')}</Button>
        </div>
        {state.error && <div role="alert" className="flex items-start gap-3 rounded-lg border border-destructive/20 bg-destructive/10 p-3 text-sm text-destructive"><AlertCircle className="mt-0.5 h-5 w-5 shrink-0" aria-hidden="true" /><p>{typeof state.error === 'string' ? t(state.error) : t(state.error.key, { fields: state.error.fields.map(field => t(`products.csv.field.${field}`)).join(locale === 'ar' ? '، ' : ', ') })}</p></div>}
        {(analyzing || importing) && <div role="status" className="flex items-center gap-2 text-sm text-muted-foreground"><Loader2 className="h-5 w-5 animate-spin" aria-hidden="true" />{analyzing ? t('products.csv.analyzing') : t('products.csv.importing')}</div>}
        {completed && state.result && <div role="status" className={`flex items-start gap-3 rounded-lg border p-4 ${state.phase === 'PARTIAL_SUCCESS' ? 'border-warning/20 bg-warning/10 text-warning' : 'border-success/20 bg-success/10 text-success'}`}>
          <CheckCircle2 className="mt-0.5 h-5 w-5 shrink-0" aria-hidden="true" /><div><p className="font-semibold">{plural(state.phase === 'SUCCESS' ? 'importedSuccess' : 'imported', state.result.importedCount)}</p>
            {state.result.invalidRows > 0 && <p className="mt-1 text-sm">{plural('failedRows', state.result.invalidRows)}</p>}
            <p className="mt-1 text-sm">{t('products.csv.assistantAvailability')}</p></div>
        </div>}
        {refreshNotice && <p role="status" className="text-sm text-muted-foreground">{t(refreshNotice)}</p>}
        {state.phase === 'READY_TO_IMPORT' && analysis && <div role="status" className="rounded-lg border border-border bg-muted p-3">
          <p className="text-sm font-semibold text-foreground">{analysis.officialTemplate ? t('products.csv.official') : t('products.csv.compatible')}</p>
          <p className="mt-1 text-sm text-muted-foreground">{analysis.officialTemplate ? t('products.csv.officialHelp') : t('products.csv.compatibleHelp')}</p>
        </div>}
        {analysis && !analyzing && !completed && <div className="flex flex-wrap gap-2" aria-label={t('products.csv.analysisSummary')}>
          <Badge tone="neutral">{t('products.csv.detectedRows', { count: count(analysis.rowCount) })}</Badge>
          {showMapping ? <Badge tone="neutral">{t('products.csv.validationAfterMapping')}</Badge> : <>
            <Badge tone="neutral">{t('products.csv.validRows', { count: count(analysis.validRows) })}</Badge>
            {analysis.invalidRows > 0 && <Badge tone="warning">{t('products.csv.invalidRows', { count: count(analysis.invalidRows) })}</Badge>}
          </>}
        </div>}
        {showMapping && analysis && <section className="space-y-4" aria-labelledby="csv-mapping-title">
          <div><h3 id="csv-mapping-title" className="text-base font-semibold text-foreground">{mappingRequired ? t('products.csv.checkRequired') : t('products.csv.editMappings')}</h3><p className="mt-1 text-sm text-muted-foreground">{mappingRequired ? t('products.csv.mappingRequiredHelp') : t('products.csv.mappingEditHelp')}</p>
            {analysis.missingFields.length > 0 && <p className="mt-2 text-sm text-warning">{t('products.csv.missingColumns', { fields: analysis.missingFields.map(field => t(`products.csv.field.${field}`)).join(locale === 'ar' ? '، ' : ', ') })}</p>}</div>
          <div className="grid gap-4 sm:grid-cols-2">{PRODUCT_CSV_FIELDS.map(field => {
            const detected = analysis.detectedMappings[field];
            const required = analysis.requiredFields.includes(field);
            return <div key={field} className="min-w-0 space-y-1.5"><label htmlFor={`csv-column-${field}`} className="block text-sm font-semibold text-foreground">{t(`products.csv.field.${field}`)}{required && <span className="font-normal text-muted-foreground">{t('products.csv.required')}</span>}</label>
              <select id={`csv-column-${field}`} className="ui-input w-full min-w-0" value={state.mappings[field] === undefined ? '' : String(state.mappings[field])} onChange={event => setState(previous => {
                const mappings = { ...previous.mappings };
                if (!event.target.value) delete mappings[field]; else mappings[field] = Number(event.target.value);
                return { ...previous, mappings };
              })}>
                <option value="">{required ? t('products.csv.chooseColumn') : field === 'category' ? t('products.csv.unusedGeneral') : t('products.csv.unused')}</option>
                {analysis.headers.map(header => <option key={header.index} value={header.index}>{header.original || t('products.csv.column', { count: count(header.index + 1) })}</option>)}
              </select>
              <p className="text-xs text-muted-foreground">{detected?.requiresConfirmation ? t('products.csv.ambiguous') : detected?.sourceIndex !== null && detected?.sourceIndex !== undefined && detected.confidence >= 0.95 ? t('products.csv.detected') : required ? t('products.csv.selectMatching') : t('products.csv.optional')}</p>
            </div>;
          })}</div>
        </section>}
        {!showMapping && !analyzing && !completed && analysis && <Preview rows={analysis.preview} />}
        {!analyzing && <RowErrors errors={errors} />}
        {!analyzing && warnings.length > 0 && <ul className="space-y-1 text-sm text-muted-foreground" aria-label={t('products.csv.fileInformation')}>{warnings.map((warning, index) => <li key={index}>{t(productCsvWarningKey(warning))}</li>)}</ul>}
        {state.phase === 'READY_TO_IMPORT' && analysis && <p className="text-sm text-muted-foreground">{analysis.invalidRows > 0 ? analysis.validRows === 1 ? t('products.csv.onlyOneValidRow') : t('products.csv.onlyValidRows', { count: count(analysis.validRows) }) : t('products.csv.reviewConfirm')}</p>}
      </div>
      <div className="flex shrink-0 flex-col-reverse gap-2 border-t border-border bg-muted p-4 sm:flex-row sm:items-center sm:justify-between sm:p-5">
        <Button variant="ghost" onClick={close} disabled={importing}>{completed ? t('products.actions.close') : t('products.actions.cancel')}</Button>
        <div className="flex min-w-0 flex-col gap-2 sm:flex-row">
          {state.phase === 'ERROR' && analysis && analysis.headers.length > 0 && analysis.rowCount > 0 && <Button onClick={() => setState(previous => ({ ...previous, phase: 'MAPPING_REQUIRED' }))}>{t('products.csv.configureMappings')}</Button>}
          {state.phase === 'READY_TO_IMPORT' && <Button onClick={() => setState(previous => ({ ...previous, phase: 'MAPPING_REQUIRED' }))}>{t('products.csv.editMappings')}</Button>}
          {showMapping ? <Button variant="primary" onClick={confirmMappings}>{t('products.csv.verifyMappings')}</Button>
            : !completed && <Button variant="primary" onClick={() => void execute()} disabled={state.phase !== 'READY_TO_IMPORT'}>{importing ? t('products.csv.importPending') : state.phase === 'READY_TO_IMPORT' && analysis ? plural('importCount', analysis.validRows) : t('products.csv.import')}</Button>}
        </div>
      </div>
    </GlassSurface>
  </div>;
}
