const { test } = require('node:test');
const assert = require('node:assert/strict');
const React = require('react');
const { act, create } = require('react-test-renderer');
const load = require('./load-typescript.cjs');
const ig = load('lib/instagramIntegration.ts', {}, { URL });
const i18n = load('lib/i18n/core.ts');
const text = node => Array.isArray(node) ? node.map(text).join('')
  : typeof node === 'string' || typeof node === 'number' ? String(node) : (node?.children ?? []).map(text).join('');
const legacy = { enabled: true, status: 'CONNECTED', integrationId: 'existing-integration', accountId: 'existing-account',
  username: 'existing_shop', tokenExpiresAt: null, scopes: [], apiVersion: 'v26.0', connectionMode: 'INSTAGRAM_LOGIN', unifiedEnabled: true, migration: null };
const candidate = { status: 'UNIFIED_PENDING', accountId: 'existing-account', username: 'existing_shop',
  webhookVerified: false, identityVerified: true, canActivate: false, canRollback: false, failure: null };

function mount(data, options = {}) {
  const posts = [], longRunningPosts = [], caches = [], redirects = [], histories = [], invalidations = [], refreshes = [];
  const session = { sellerId: 'seller-a', generation: 3 };
  const queryClient = { invalidateQueries: query => { invalidations.push(query); return Promise.resolve(); },
    setQueryData: (key, value) => caches.push({ key, value }) };
  const window = { location: { href: `https://shop.example/dashboard/settings${options.search || ''}`, assign: url => redirects.push(url) },
    history: { state: null, replaceState: (...args) => histories.push(args) }, confirm: () => true };
  const api = { post: async path => {
    posts.push(path);
    if (options.post) return options.post(path);
    return { data: path.includes('/connect') ? { authorizationUrl: 'https://www.facebook.com/dialog/oauth?config_id=configuration&state=opaque' } : data };
  } };
  const longRunningApi = { defaults: { timeout: 90_000 }, post: async path => {
    longRunningPosts.push(path);
    return api.post(path);
  } };
  const { InstagramSettingsControls } = load('components/InstagramSettingsControls.tsx', {
    '@/lib/api': { __esModule: true, default: api, longRunningApi, authStorage: { isCurrentSession: () => options.currentSession !== false } },
    '@/hooks/useAuthSession': { useAuthSession: () => session },
    '@/hooks/useInstagramIntegration': { useInstagramIntegration: () => {
      const [queryData, setQueryData] = React.useState(data);
      return { data: queryData, isLoading: false, isError: false, isFetching: false, refetch: async () => {
        refreshes.push({ sellerId: session.sellerId, generation: session.generation });
        const next = options.refetch ? await options.refetch() : queryData;
        setQueryData(next);
        return { data: next, isError: false };
      } };
    } },
    '@tanstack/react-query': { useQueryClient: () => queryClient },
    '@/lib/i18n': { useI18n: () => ({ t: (key, params) => i18n.translateForLocale(options.locale || 'fr', key, params) }) },
    'next/link': ({ children, ...props }) => React.createElement('a', props, children),
    './InstagramMediaControls': { InstagramMediaControls: () => null },
  }, { window, URL });
  let view;
  act(() => { view = create(React.createElement(InstagramSettingsControls, options.props)); });
  return { view, posts, longRunningPosts, longRunningApiTimeout: longRunningApi.defaults.timeout, caches, redirects, histories, invalidations, refreshes,
    button: label => view.root.findAllByType('button').find(button => text(button) === label),
    close: () => act(() => view.unmount()) };
}

test('OAuth navigation permits only the exact legacy and Unified Login HTTPS destinations', () => {
  assert.equal(ig.isInstagramAuthorizationUrl('https://www.instagram.com/oauth/authorize?state=opaque'), true);
  assert.equal(ig.isInstagramAuthorizationUrl('https://www.facebook.com/dialog/oauth?config_id=example&state=opaque'), true);
  for (const url of ['https://www.facebook.com.evil.test/dialog/oauth', 'http://www.facebook.com/dialog/oauth',
    'https://www.facebook.com/dialog/oauth/other', 'https://user@www.facebook.com/dialog/oauth', 'https://www.facebook.com/other',
    'https://www.facebook.com:444/dialog/oauth']) assert.equal(ig.isInstagramAuthorizationUrl(url), false, url);
});

test('primary connect action initiates Unified Login when unified is available', async () => {
  const fixture = mount({ ...legacy, status: 'DISCONNECTED' });
  try {
    assert.ok(text(fixture.view.toJSON()).includes('@existing_shop'));
    assert.equal(fixture.button('Déconnecter Instagram'), undefined);
    assert.equal(fixture.button('Configurer Unified Login'), undefined);
    const connect = fixture.button('Connecter Instagram');
    assert.ok(connect);
    await act(async () => { await connect.props.onClick(); });
    assert.deepEqual(fixture.posts, ['/api/integrations/instagram/connect/unified']);
    assert.deepEqual(fixture.redirects, ['https://www.facebook.com/dialog/oauth?config_id=configuration&state=opaque']);
    assert.deepEqual(fixture.caches, []);
  } finally { fixture.close(); }
});

test('pending migration preserves legacy controls and blocks activation until the backend permits it', async () => {
  const fixture = mount({ ...legacy, migration: candidate });
  try {
    assert.ok(text(fixture.view.toJSON()).includes('Validation en attente'));
    assert.ok(fixture.button('Déconnecter Instagram'));
    const activate = fixture.button('Activer Unified Login');
    assert.ok(activate);
    assert.equal(activate.props.disabled, true);
    await act(async () => { await activate.props.onClick(); });
    assert.deepEqual(fixture.posts, []);
    assert.ok(text(fixture.view.toJSON()).includes('La connexion actuelle reste active'));
  } finally { fixture.close(); }
});

test('verified provider data still shows pending when activation has not been approved by backend verification', () => {
  const fixture = mount({ ...legacy, migration: { ...candidate, status: 'UNIFIED_VERIFIED', webhookVerified: true, canActivate: false } });
  try {
    assert.ok(text(fixture.view.toJSON()).includes('Validation en attente'));
    assert.ok(!text(fixture.view.toJSON()).includes('Prêt à activer'));
    assert.ok(text(fixture.view.toJSON()).includes('Les dernières vérifications de la connexion sont en cours'));
  } finally { fixture.close(); }
});

test('pending identity verification can be refreshed without disconnecting before an explicit activation', async () => {
  const verified = { ...legacy, migration: { ...candidate, status: 'UNIFIED_VERIFIED', identityVerified: true, webhookVerified: true, canActivate: true } };
  const fixture = mount({ ...legacy, migration: { ...candidate, identityVerified: false } }, { refetch: async () => verified });
  try {
    assert.equal(fixture.button('Activer Unified Login').props.disabled, true);
    const refresh = fixture.button('Actualiser la vérification');
    assert.ok(refresh);
    await act(async () => { await refresh.props.onClick(); });
    assert.deepEqual(fixture.refreshes, [{ sellerId: 'seller-a', generation: 3 }]);
    assert.deepEqual(fixture.posts, [], 'refresh never activates or disconnects');
    assert.equal(fixture.button('Activer Unified Login').props.disabled, false);
    assert.ok(fixture.button('Déconnecter Instagram'));
    assert.ok(text(fixture.view.toJSON()).includes('Prêt à activer'));
  } finally { fixture.close(); }
});

test('pending and gated migrations can retry Unified authorization while preserving the active legacy connection', async () => {
  for (const status of ['UNIFIED_PENDING', 'UNIFIED_VERIFIED']) {
    const fixture = mount({ ...legacy, migration: { ...candidate, status, identityVerified: false } });
    try {
      const retry = fixture.button('Réessayer Unified Login');
      assert.ok(retry, status);
      await act(async () => { await retry.props.onClick(); });
      assert.deepEqual(fixture.posts, ['/api/integrations/instagram/connect/unified']);
      assert.deepEqual(fixture.caches, []);
      assert.ok(fixture.button('Déconnecter Instagram'));
    } finally { fixture.close(); }
  }
});

test('an already active Unified connection can explicitly activate a verified replacement credential', async () => {
  const fixture = mount({ ...legacy, connectionMode: 'UNIFIED_LOGIN',
    migration: { ...candidate, status: 'UNIFIED_VERIFIED', webhookVerified: true, canActivate: true } });
  try {
    const activate = fixture.button('Activer Unified Login');
    assert.equal(activate.props.disabled, false);
    await act(async () => { await activate.props.onClick(); });
    assert.deepEqual(fixture.posts, ['/api/integrations/instagram/migration/activate']);
  } finally { fixture.close(); }
});

test('a disconnected account is not described as an active connection during setup', () => {
  const fixture = mount({ ...legacy, status: 'DISCONNECTED' });
  try {
    assert.ok(!text(fixture.view.toJSON()).includes('La connexion actuelle reste active'));
  } finally { fixture.close(); }
});

test('verified migration requires an explicit activation and caches only the returned seller-scoped view', async () => {
  const response = { ...legacy, connectionMode: 'UNIFIED_LOGIN', migration: { ...candidate, status: 'UNIFIED_ACTIVE', canRollback: true } };
  const fixture = mount({ ...legacy, migration: { ...candidate, status: 'UNIFIED_VERIFIED', webhookVerified: true, canActivate: true } },
    { post: async () => ({ data: response }) });
  try {
    assert.deepEqual(fixture.posts, [], 'rendering never activates a connection');
    const activate = fixture.button('Activer Unified Login');
    assert.ok(activate);
    assert.equal(activate.props.disabled, false);
    await act(async () => { await activate.props.onClick(); });
    assert.deepEqual(fixture.posts, ['/api/integrations/instagram/migration/activate']);
    assert.equal(fixture.caches.length, 1);
    assert.deepEqual(Array.from(fixture.caches[0].key), ['settings', 'instagram', 'seller-a', 3]);
    assert.equal(fixture.caches[0].value, response);
  } finally { fixture.close(); }
});

test('migration activation uses the 90-second client', async () => {
  const activation = mount({ ...legacy,
    migration: { ...candidate, status: 'UNIFIED_VERIFIED', webhookVerified: true, canActivate: true } });
  try {
    await act(async () => { await activation.button('Activer Unified Login').props.onClick(); });
    assert.deepEqual(activation.longRunningPosts, ['/api/integrations/instagram/migration/activate']);
    assert.equal(activation.longRunningApiTimeout, 90_000);
  } finally { activation.close(); }
});

test('active Unified Login uses its own reconnect flow after token expiry and hides migration sub-section', async () => {
  const fixture = mount({ ...legacy, connectionMode: 'UNIFIED_LOGIN', status: 'TOKEN_EXPIRED',
    migration: { ...candidate, status: 'UNIFIED_ACTIVE', canRollback: true } });
  try {
    assert.equal(fixture.button('Revenir à la connexion précédente'), undefined);
    await act(async () => { await fixture.button('Reconnecter Instagram').props.onClick(); });
    assert.deepEqual(fixture.posts, ['/api/integrations/instagram/connect/unified']);
  } finally { fixture.close(); }
  const connectedUnified = mount({ ...legacy, connectionMode: 'UNIFIED_LOGIN', migration: { ...candidate, status: 'UNIFIED_ACTIVE', canRollback: true } });
  try {
    assert.ok(connectedUnified.button('Déconnecter Instagram'));
    assert.equal(connectedUnified.button('Revenir à la connexion précédente'), undefined);
    assert.ok(!text(connectedUnified.view.toJSON()).includes('Unified Login'));
  } finally { connectedUnified.close(); }
});

test('migration errors and callback outcomes are localized without exposing provider diagnostics', () => {
  const fixture = mount({ ...legacy, migration: { ...candidate, status: 'MIGRATION_FAILED', failure: 'secret-token-provider-exception' } },
    { locale: 'ar', search: '?instagram=ambiguous_accounts&tab=channels' });
  try {
    const rendered = text(fixture.view.toJSON());
    assert.ok(rendered.includes('تمت مشاركة أكثر من حساب Instagram'));
    assert.ok(!rendered.includes('secret-token-provider-exception'));
    assert.ok(!rendered.includes('integrations.instagram.'));
    assert.deepEqual(fixture.histories[0], [null, '', '/dashboard/settings?tab=channels']);
  } finally { fixture.close(); }
});

test('a stale seller session cannot navigate or cache a migration response', async () => {
  const fixture = mount({ ...legacy, status: 'DISCONNECTED' }, { currentSession: false });
  try {
    const connect = fixture.button('Connecter Instagram');
    assert.ok(connect);
    await act(async () => { await connect.props.onClick(); });
    assert.deepEqual(fixture.redirects, []);
    assert.deepEqual(fixture.caches, []);
  } finally { fixture.close(); }
  const activation = mount({ ...legacy, migration: { ...candidate, status: 'UNIFIED_VERIFIED', canActivate: true } }, { currentSession: false });
  try {
    await act(async () => { await activation.button('Activer Unified Login').props.onClick(); });
    assert.deepEqual(activation.caches, []);
  } finally { activation.close(); }
});

test('legacy-only configuration retains its existing connect action and hides migration controls', async () => {
  const fixture = mount({ ...legacy, status: 'DISCONNECTED', unifiedEnabled: false });
  try {
    assert.equal(fixture.button('Configurer Unified Login'), undefined);
    await act(async () => { await fixture.button('Connecter Instagram').props.onClick(); });
    assert.deepEqual(fixture.posts, ['/api/integrations/instagram/connect']);
  } finally { fixture.close(); }
});

test('Unified Login reconnection stays disabled when its configuration is unavailable', () => {
  const fixture = mount({ ...legacy, status: 'TOKEN_EXPIRED', connectionMode: 'UNIFIED_LOGIN', unifiedEnabled: false,
    migration: { ...candidate, status: 'UNIFIED_ACTIVE', canRollback: true } });
  try {
    assert.equal(fixture.button('Reconnecter Instagram').props.disabled, true);
    assert.equal(fixture.button('Revenir à la connexion précédente'), undefined);
  } finally { fixture.close(); }
});

test('a rejected activation shows recovery copy and never displays the raw provider error', async () => {
  const fixture = mount({ ...legacy, migration: { ...candidate, status: 'UNIFIED_VERIFIED', canActivate: true } },
    { post: async () => { throw new Error('private-provider-error-and-token'); } });
  try {
    await act(async () => { await fixture.button('Activer Unified Login').props.onClick(); });
    const rendered = text(fixture.view.toJSON());
    assert.ok(rendered.includes('Cette modification n’a pas pu être appliquée'));
    assert.ok(!rendered.includes('private-provider-error-and-token'));
    assert.deepEqual(fixture.caches, []);
  } finally { fixture.close(); }
});

test('connected Instagram header omits redundant conversations link and surfaces active/paused AI pill', () => {
  const toggled = [];
  const activeFixture = mount(legacy, { props: { aiEnabled: true, onToggleAi: next => toggled.push(next) } });
  try {
    const rendered = text(activeFixture.view.toJSON());
    assert.ok(!rendered.includes('Voir les conversations'));
    assert.ok(activeFixture.button('Déconnecter Instagram'));
    assert.ok(rendered.includes('Actif'));
    const toggle = activeFixture.view.root.findByProps({ role: 'switch' });
    assert.equal(toggle.props['aria-checked'], true);
    act(() => toggle.props.onClick());
    assert.deepEqual(toggled, [false]);
  } finally { activeFixture.close(); }

  const pausedFixture = mount(legacy, { props: { aiEnabled: false, onToggleAi() {} } });
  try {
    const rendered = text(pausedFixture.view.toJSON());
    assert.ok(rendered.includes('En pause'));
    assert.equal(pausedFixture.view.root.findByProps({ role: 'switch' }).props['aria-checked'], false);
  } finally { pausedFixture.close(); }
});
