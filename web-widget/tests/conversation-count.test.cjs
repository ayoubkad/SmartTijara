const test = require('node:test');
const assert = require('node:assert/strict');
const load = require('./load-typescript.cjs');

test('conversation totals distinguish French zero/one and Arabic zero/one/two/few/many without losing count', () => {
  const { formatConversationCount } = load('app/dashboard/customers/utils/formatConversationCount.ts');
  const { translateForLocale } = load('lib/i18n/core.ts');
  const count = (value, locale) => formatConversationCount(value, locale, (key, params) => translateForLocale(locale, key, params));
  assert.equal(count(0, 'fr'), 'Aucune conversation');
  assert.equal(count(1, 'fr'), 'Une conversation');
  assert.equal(count(2, 'fr'), '2 conversations');
  assert.equal(count(0, 'ar'), 'لا توجد محادثات');
  assert.equal(count(1, 'ar'), 'محادثة واحدة');
  assert.equal(count(2, 'ar'), 'محادثتان');
  assert.equal(count(3, 'ar'), '3 محادثات');
  assert.equal(count(11, 'ar'), '11 محادثة');
});
