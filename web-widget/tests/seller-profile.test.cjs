const { test } = require('node:test');
const assert = require('node:assert/strict');
const loadTypescript = require('./load-typescript.cjs');

test('cookie-authenticated profile bootstraps metadata without a JavaScript JWT or seller id', async () => {
  const calls = [];
  const sessions = [];
  const events = [];
  let complete;
  const profile = { id: 'seller-cookie', name: 'Merchant', whatsappStatus: 'READY' };
  const pending = new Promise(resolve => { complete = resolve; });
  const module = loadTypescript('lib/sellerProfile.ts', {
    '@/lib/api': {
      __esModule: true,
      default: { get: async (url, options) => { calls.push({ url, options }); await pending; return { data: profile }; } },
      authStorage: { setSession: (...values) => sessions.push(values) },
    },
  }, {
    window: { dispatchEvent: event => events.push(event.type) },
    Event: class { constructor(type) { this.type = type; } },
    sessionStorage: { setItem() {} },
  });
  const first = module.fetchSellerProfile();
  const second = module.fetchSellerProfile();
  assert.equal(calls.length, 1);
  complete();
  assert.equal(await first, profile);
  assert.equal(await second, profile);
  assert.deepEqual(sessions, [['seller-cookie', 'Merchant']]);
  assert.equal(calls[0].url, '/api/auth/profile');
  assert.deepEqual(events, ['smarttijara:profile-refresh']);
});
