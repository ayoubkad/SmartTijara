// Render the real settings card with isolated API boundaries, then inspect it in
// Chromium using the existing compiled app CSS. No server or provider is called.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const React = require('react');
const { renderToStaticMarkup } = require('react-dom/server');
const load = require('./load-typescript.cjs');
const launchBrowser = require('./browser-runtime.cjs');
const auditRendered = require('./commerce-accessibility.cjs');
const i18n = load('lib/i18n/core.ts');
const root = path.resolve(__dirname, '..');
const active = { enabled: true, status: 'CONNECTED', integrationId: 'synthetic-integration', accountId: 'synthetic-account',
  username: 'boutique_test', scopes: [], connectionMode: 'INSTAGRAM_LOGIN', unifiedEnabled: true, migration: null };
const candidate = { status: 'UNIFIED_PENDING', accountId: 'synthetic-account', username: 'boutique_test',
  webhookVerified: false, identityVerified: true, canActivate: false, canRollback: false, failure: null };
const states = {
  legacy: active,
  pending: { ...active, migration: candidate },
  identity: { ...active, migration: { ...candidate, identityVerified: false } },
  verified: { ...active, migration: { ...candidate, status: 'UNIFIED_VERIFIED', webhookVerified: true, canActivate: true } },
  gated: { ...active, migration: { ...candidate, status: 'UNIFIED_VERIFIED', webhookVerified: true, canActivate: false } },
  unified: { ...active, connectionMode: 'UNIFIED_LOGIN', migration: { ...candidate, status: 'UNIFIED_ACTIVE', canRollback: true } },
  failed: { ...active, migration: { ...candidate, status: 'MIGRATION_FAILED', failure: 'provider-detail-must-stay-private' } },
  reconnect: { ...active, status: 'TOKEN_EXPIRED', connectionMode: 'UNIFIED_LOGIN', migration: { ...candidate, status: 'UNIFIED_ACTIVE', canRollback: true } },
  reauthorized: { ...active, connectionMode: 'UNIFIED_LOGIN', migration: { ...candidate, status: 'UNIFIED_VERIFIED', webhookVerified: true, canActivate: true } },
};

async function run(options = {}) {
  const cssPath = path.join(root, '.next/static/css');
  assert.ok(fs.existsSync(cssPath), 'Run the normal frontend build first to provide the app stylesheet.');
  const css = fs.readdirSync(cssPath).filter(file => file.endsWith('.css')).map(file => fs.readFileSync(path.join(cssPath, file), 'utf8')).join('\n');
  const output = options.output || path.join(root, 'output/playwright/instagram-unified-login');
  fs.mkdirSync(output, { recursive: true });
  const browser = await launchBrowser();
  const reports = [];
  try {
    const context = await browser.newContext();
    await context.route('**/*', route => route.abort());
    const page = await context.newPage();
    for (const locale of ['fr', 'ar']) {
      for (const [name, data] of Object.entries(states)) {
        const { InstagramSettingsControls } = load('components/InstagramSettingsControls.tsx', {
          '@/lib/api': { __esModule: true, default: { post() { throw new Error('No API calls permitted'); } }, authStorage: { isCurrentSession: () => true } },
          '@/hooks/useAuthSession': { useAuthSession: () => ({ sellerId: 'synthetic-seller', generation: 1 }) },
          '@/hooks/useInstagramIntegration': { useInstagramIntegration: () => ({ data, isLoading: false, isError: false }) },
          '@tanstack/react-query': { useQueryClient: () => ({}) },
          '@/lib/i18n': { useI18n: () => ({ t: (key, params) => i18n.translateForLocale(locale, key, params) }) },
          'next/link': ({ children, ...props }) => React.createElement('a', props, children),
          './InstagramMediaControls': { InstagramMediaControls: () => null },
        });
        const markup = renderToStaticMarkup(React.createElement(InstagramSettingsControls));
        assert.ok(!markup.includes('provider-detail-must-stay-private'));
        for (const width of [1440, 390]) {
          await page.setViewportSize({ width, height: 1000 });
          await page.setContent(`<!doctype html><html lang="${locale}" dir="${locale === 'ar' ? 'rtl' : 'ltr'}"><head><meta charset="utf-8"><style>${css}</style></head><body class="commerce-app"><main style="padding:24px;max-width:1100px;margin:auto">${markup}</main></body></html>`);
          const lint = await page.evaluate(auditRendered, '#instagram-integration *');
          assert.deepEqual(lint, [], `${locale}/${name}/${width}: contrast and text size`);
          assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), `${locale}/${name}/${width}: horizontal overflow`);
          assert.ok(await page.getByText('@boutique_test', { exact: true }).first().evaluate(element => element.getBoundingClientRect().height <= parseFloat(getComputedStyle(element).lineHeight) * 1.2), `${locale}/${name}/${width}: account label has room beside the actions`);
          if (['pending', 'gated', 'identity'].includes(name)) {
            assert.equal(await page.getByRole('button', { name: i18n.translateForLocale(locale, 'integrations.instagram.migration.activate') }).isDisabled(), true);
            assert.equal(await page.getByRole('button', { name: i18n.translateForLocale(locale, 'integrations.instagram.migration.refresh') }).count(), 1);
            assert.equal(await page.getByRole('button', { name: i18n.translateForLocale(locale, 'integrations.instagram.migration.retry') }).count(), 1);
          }
          if (['verified', 'reauthorized'].includes(name)) assert.equal(await page.getByRole('button', { name: i18n.translateForLocale(locale, 'integrations.instagram.migration.activate') }).isDisabled(), false);
          const file = path.join(output, `${locale}-${name}-${width}.png`);
          await page.locator('#instagram-integration').screenshot({ path: file });
          reports.push({ locale, state: name, width, screenshot: file, lint });
        }
      }
    }
    fs.writeFileSync(path.join(output, 'report.json'), JSON.stringify({ scope: 'Isolated real component render; existing app CSS; no server/provider calls.', cases: reports }, null, 2));
    return { cases: reports.length, output };
  } finally { await browser.close(); }
}

module.exports = { run };
if (require.main === module) run().then(report => console.log(JSON.stringify(report))).catch(error => { console.error(error); process.exitCode = 1; });
