const { test } = require('node:test');
const assert = require('node:assert/strict');
const ts = require('typescript');
const { audit, catalog, collectSource, placeholders, statusCoverage } = require('../scripts/check-localization.cjs');
const source = (content, filename = '/fixture.tsx') => ts.createSourceFile(filename, content, ts.ScriptTarget.Latest, true, ts.ScriptKind.TSX);

test('all domain catalogs have equal Arabic/French keys, nonempty values, unique keys and compatible interpolation', () => {
  const result = audit();
  assert.ok(result.summary.arabicKeys > 0);
  assert.equal(result.summary.arabicKeys, result.summary.frenchKeys);
  assert.deepEqual(result.catalogFindings, []);
  assert.deepEqual(result.missingKeys, []);
});

test('catalog audit detects duplicate keys and empty values instead of silently accepting overwritten JSON', () => {
  const result = catalog(source(`export const fr = { 'common.save': 'Enregistrer', 'common.save': 'Sauver', 'common.empty': '', 'common.bad': 'Bonjour {name'  }; export const ar = { 'common.save': 'حفظ' };`));
  assert.ok(result.findings.some(item => item.type === 'duplicate-key' && item.locale === 'fr'));
  assert.ok(result.findings.some(item => item.type === 'empty-value'));
  assert.ok(result.findings.some(item => item.type === 'invalid-placeholder'));
  assert.deepEqual(placeholders('{count} produits dans {store}'), ['count', 'store']);
});

test('AST source audit detects visible text, accessible labels, form hints and feedback but ignores styles and merchant expressions', () => {
  const tree = source(`function Example({ product }) { toastSuccess('Produit ajouté'); return <><button className={\`button \${true}\`} aria-label="Modifier">Supprimer</button><input placeholder="Rechercher…" /><p>{product.name}</p><img alt="Image du produit" /><span>WhatsApp</span></>; }`);
  const found = collectSource(tree, new Set(), new Set());
  assert.deepEqual(found.hardcoded.map(item => item.text).sort(), ['Produit ajouté', 'Modifier', 'Supprimer', 'Rechercher…', 'Image du produit'].sort());
  assert.ok(!found.hardcoded.some(item => item.text.includes('button')));
});

test('translation references validate literal and plural-family keys while reporting data-derived lookups for review', () => {
  const keys = new Set(['products.add', 'products.rows.one', 'products.rows.other']);
  const tree = source('t("products.add"); t("products.missing"); t(`products.rows.${plural}`); t(errorKey);');
  const found = collectSource(tree, keys, new Set(['products']));
  assert.deepEqual(found.missingKeys.map(item => item.key), ['products.missing']);
  assert.ok(found.dynamicReferences.some(item => item.resolvedKeys?.length === 2));
  assert.ok(found.dynamicReferences.some(item => item.expression === 'errorKey' && item.resolvedKeys === null));
});

test('all actual conversation and order statuses have frontend display mappings', () => {
  const statuses = statusCoverage();
  assert.ok(statuses.conversation.actual.length >= 5);
  assert.ok(statuses.orders.actual.length >= 4);
  assert.deepEqual(statuses.conversation.missing, []);
  assert.deepEqual(statuses.orders.missing, []);
});

test('route inventory includes hidden authentication and order-context entry points', () => {
  const result = audit();
  const routes = result.routes.map(item => item.route);
  for (const route of ['/', '/dashboard', '/dashboard/customers', '/dashboard/products', '/dashboard/settings', '/dashboard/personalization', '/auth', '/auth/login', '/auth/register', '/auth/phone', '/auth/onboarding', '/auth/google/callback']) assert.ok(routes.includes(route), route);
});

// Explicit sample-data exceptions are reported by the audit, never suppressed by a broad language regex.
test('no application-owned hardcoded copy remains in audited JSX, accessible controls or feedback', () => {
  const result = audit();
  assert.deepEqual(result.hardcoded, []);
  assert.ok(result.classifiedExceptions.every(item => item.reason.length > 0));
});

test('visible expression audit catches conditional labels and displayed initial state but ignores technical classes', () => {
  const tree = source("function Example() { const [message] = useState('Chargement du client'); return <><span>{ready ? 'Disponible' : 'En attente'}</span><p>{message}</p><div className={ready ? 'grid' : 'flex'} /></>; }");
  const found = collectSource(tree, new Set(), new Set());
  assert.deepEqual(found.hardcoded.map(item => item.text).sort(), ['Disponible', 'En attente', 'Chargement du client'].sort());
});
