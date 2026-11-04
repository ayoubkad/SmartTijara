'use client';

import { useId } from 'react';
import { ChevronDown, Languages } from 'lucide-react';
import { useI18n } from '@/lib/i18n';

export default function LanguageSelector() {
  const { locale, setLocale, t } = useI18n();
  const id = useId();
  return <div className="locale-selector">
    <Languages className="locale-selector__icon" size={16} aria-hidden="true" />
    <label className="sr-only" htmlFor={id}>{t('common.language')}</label>
    <select id={id} lang={locale} value={locale} onChange={(event) => setLocale(event.target.value as 'ar' | 'fr')}>
      <option value="ar" lang="ar">العربية</option>
      <option value="fr" lang="fr">Français</option>
    </select>
    <ChevronDown className="locale-selector__chevron" size={14} aria-hidden="true" />
  </div>;
}
