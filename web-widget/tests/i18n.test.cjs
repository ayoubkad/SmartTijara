const test = require('node:test');
const assert = require('node:assert/strict');
const load = require('./load-typescript.cjs');

test('locale preference preserves valid preferences and legacy French accounts', () => {
  const { resolveLocale } = load('lib/i18n/preferences.ts');
  assert.equal(resolveLocale('fr', 'ar', true), 'fr');
  assert.equal(resolveLocale(null, 'fr', false), 'fr');
  assert.equal(resolveLocale(null, null, true), 'fr');
  assert.equal(resolveLocale(null, null, false), 'ar');
  assert.equal(resolveLocale('invalid', 'xx', false), 'ar');
});

test('currency presentation keeps exact decimal strings beyond the safe integer range', () => {
  const { numberForLocale } = load('lib/i18n/core.ts');
  for (const locale of ['ar', 'fr']) {
    const formatted = numberForLocale(locale, '9007199254740993.25', { style: 'currency', currency: 'MAD' });
    assert.equal(formatted.replace(/\D/g, ''), '900719925474099325');
  }
});
