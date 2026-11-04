import type { Locale, TranslationParams } from '@/lib/i18n/core';

export function formatConversationCount(count: number, locale: Locale, t: (key: string, params?: TranslationParams) => string): string {
  // French groups zero with one in CLDR; an empty inbox needs its own phrase.
  const category = count === 0 ? 'zero' : new Intl.PluralRules(locale).select(count);
  return t(`customers.conversationCount.${category}`, { count });
}
