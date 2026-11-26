const { test } = require('node:test');
const assert = require('node:assert/strict');
const vm = require('node:vm');
const React = require('react');
const { renderToStaticMarkup } = require('react-dom/server');
const load = require('./load-typescript.cjs');

const { localeBootstrap } = load('lib/i18n/bootstrap.ts');
const { resolveLocale } = load('lib/i18n/preferences.ts');
const core = load('lib/i18n/core.ts');

function bootstrap({ cookie = '', storage = {}, storageBlocked = false, initialLocale = 'ar' } = {}) {
  let persistedCookie;
  const document = {
    documentElement: { lang: initialLocale, dir: initialLocale === 'ar' ? 'rtl' : 'ltr', dataset: {} },
    get cookie() { return cookie; },
    set cookie(value) { persistedCookie = value; },
  };
  const window = {};
  vm.runInNewContext(localeBootstrap, {
    document, window, location: { protocol: 'https:' },
    localStorage: { getItem(key) { if (storageBlocked) throw new Error('Storage disabled'); return storage[key] ?? null; } },
  });
  return { document, window, persistedCookie };
}

for (const [name, input, expected] of [
  ['first visit', {}, 'ar'],
  ['valid French cookie', { cookie: 'other=1; smarttijara_locale=fr', storage: { smarttijara_locale: 'ar' } }, 'fr'],
  ['saved Arabic', { storage: { smarttijara_locale: 'ar', token: 'existing-account' } }, 'ar'],
  ['former French account', { storage: { token: 'existing-account' } }, 'fr'],
  ['legacy locale preference', { storage: { locale: 'fr' } }, 'fr'],
  ['legacy language preference', { storage: { language: 'fr' } }, 'fr'],
  ['invalid preference', { cookie: 'smarttijara_locale=en', storage: { smarttijara_locale: 'invalid' } }, 'ar'],
  ['blocked storage with French cookie', { cookie: 'smarttijara_locale=fr', storageBlocked: true }, 'fr'],
]) test(`locale bootstrap: ${name}`, () => {
  const result = bootstrap(input);
  assert.equal(result.window.__SMARTTIJARA_LOCALE__, expected);
  assert.equal(result.document.documentElement.lang, expected);
  assert.equal(result.document.documentElement.dir, expected === 'ar' ? 'rtl' : 'ltr');
  assert.ok(result.persistedCookie.startsWith(`smarttijara_locale=${expected};`));
  assert.ok(result.persistedCookie.endsWith('; Secure'));
  assert.equal(result.document.documentElement.dataset.localePending, expected === 'ar' ? undefined : 'true');
});

test('cookie/storage preference resolver respects an existing valid preference before account migration', () => {
  assert.equal(resolveLocale('fr', 'ar', true), 'fr');
  assert.equal(resolveLocale(undefined, 'ar', true), 'ar');
  assert.equal(resolveLocale(undefined, undefined, true), 'fr');
  assert.equal(resolveLocale(undefined, undefined, false), 'ar');
});

test('render helpers use their explicit locale instead of shared imperative state', () => {
  const t = (key, params) => core.translateForLocale('ar', key, params);
  const whatsapp = load('lib/whatsappConnectivity.ts');
  const instagram = load('lib/instagramIntegration.ts');
  const category = load('app/dashboard/products/utils.ts');
  assert.equal(whatsapp.getConnectivityLabel('CONNECTED', t), t('integrations.whatsapp.connected'));
  assert.equal(whatsapp.getQrStatusMessage({ whatsappConnected: false, whatsappQrcode: null, qrStale: false, connectivityState: 'CONNECTING' }, undefined, t), t('integrations.qr.generatingFull'));
  assert.equal(instagram.instagramMediaLabel({ mediaType: 'VIDEO', source: 'STORY' }, t), t('integrations.media.story', { type: t('integrations.media.video') }));
  assert.equal(instagram.instagramStatusLabel({ enabled: true, status: 'CONNECTED' }, t), t('integrations.instagram.status.connected'));
  assert.equal(category.productCategoryLabel('General', t), t('products.category.general'));
  assert.equal(category.productCategoryLabel('Merchant category', t), 'Merchant category');
});

test('server KPI render uses hook-bound Arabic formatters with no active-locale mutation', () => {
  const core = load('lib/i18n/core.ts');
  core.setActiveLocale('fr');
  const arabic = {
    t: (key, params) => core.translateForLocale('ar', key, params),
    formatNumber: (value, options) => core.numberForLocale('ar', value, options),
    formatCurrency: value => core.numberForLocale('ar', value, { style: 'currency', currency: 'MAD', maximumFractionDigits: 2 }),
  };
  const { StatsBar } = load('components/overview/StatsBar.tsx', {
    '@/lib/i18n': { useI18n: () => arabic },
    'next/link': ({ children, ...props }) => React.createElement('a', props, children),
  });
  const markup = renderToStaticMarkup(React.createElement(StatsBar, {
    metrics: { confirmed_revenue: 1234.5, confirmed_orders_count: 12, average_order_value: 102.875, orders_today_count: 3, whatsapp_conversations_count: 20, converted_customers_count: 12, requires_attention_count: 2, hot_leads_count: 5 },
    customersCount: 20, ordersDaily: [], loading: false,
  }));
  assert.ok(markup.includes(arabic.formatCurrency(1234.5)));
  assert.equal(core.getLocale(), 'fr');
});

test('formatConversionDetail uses grammatical singular, dual and plural forms in French and Arabic', () => {
  const core = load('lib/i18n/core.ts');
  const { formatConversionDetail } = load('components/overview/StatsBar.tsx', {
    'next/link': ({ children, ...props }) => React.createElement('a', props, children),
  });
  const tFr = (key, params) => core.translateForLocale('fr', key, params);
  const fmtFr = (val) => core.numberForLocale('fr', val);
  const tAr = (key, params) => core.translateForLocale('ar', key, params);
  const fmtAr = (val) => core.numberForLocale('ar', val);

  assert.equal(
    formatConversionDetail(0, 1, 'fr', tFr, fmtFr),
    '0 acheteur / 1 conversation · depuis le début',
  );
  assert.equal(
    formatConversionDetail(1, 0, 'fr', tFr, fmtFr),
    '1 acheteur / 0 conversation · depuis le début',
  );
  assert.equal(
    formatConversionDetail(2, 11, 'fr', tFr, fmtFr),
    '2 acheteurs / 11 conversations · depuis le début',
  );

  assert.equal(
    formatConversionDetail(0, 1, 'ar', tAr, fmtAr),
    '0 مشترٍ / محادثة واحدة · منذ البداية',
  );
  assert.equal(
    formatConversionDetail(0, 2, 'ar', tAr, fmtAr),
    '0 مشترٍ / محادثتان · منذ البداية',
  );
  assert.equal(
    formatConversionDetail(2, 5, 'ar', tAr, fmtAr),
    'مشتريان / 5 محادثات · منذ البداية',
  );
  assert.equal(
    formatConversionDetail(0, 11, 'ar', tAr, fmtAr),
    '0 مشترٍ / 11 محادثة · منذ البداية',
  );
});
