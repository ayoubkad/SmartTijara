const { test } = require('node:test');
const assert = require('node:assert/strict');
const load = require('./load-typescript.cjs');
const React = require('react');
const { act, create } = require('react-test-renderer');

test('WhatsApp mutations share Retry-After deadline without extending it for other failures', () => {
  let generation = 1;
  const window = new EventTarget();
  const cooldown = load('lib/whatsappActionCooldown.ts', {
    './api': { authStorage: { getGeneration: () => generation }, AUTH_SESSION_CHANGE_EVENT: 'session-change' },
  }, { window });
  let changes = 0;
  const stop = cooldown.subscribeWhatsAppCooldown(() => changes++);
  assert.equal(cooldown.recordWhatsAppRateLimit({ response: { status: 429, headers: { 'retry-after': '3' } } }, 10_000), true);
  assert.equal(cooldown.getWhatsAppRetryUntil(), 13_000);
  assert.equal(changes, 1);
  assert.equal(cooldown.recordWhatsAppRateLimit({ response: { status: 500 } }, 10_500), false);
  assert.equal(cooldown.getWhatsAppRetryUntil(), 13_000);
  cooldown.recordWhatsAppRateLimit({ response: { status: 429, headers: { 'retry-after': 'invalid' } } }, 10_500);
  assert.equal(cooldown.getWhatsAppRetryUntil(), 13_000);
  generation++;
  window.dispatchEvent(new Event('session-change'));
  assert.equal(cooldown.getWhatsAppRetryUntil(), 0);
  assert.equal(changes, 3);
  stop();
  window.dispatchEvent(new Event('session-change'));
  assert.equal(changes, 3);
});

test('WhatsApp cooldown honors a server HTTP date', () => {
  const cooldown = load('lib/whatsappActionCooldown.ts', {
    './api': { authStorage: { getGeneration: () => 1 }, AUTH_SESSION_CHANGE_EVENT: 'session-change' },
  });
  const now = Date.parse('2026-10-02T13:00:00Z');
  cooldown.recordWhatsAppRateLimit({ response: { status: 429, headers: { 'retry-after': 'Fri, 02 Oct 2026 13:00:05 GMT' } } }, now);
  assert.equal(cooldown.getWhatsAppRetryUntil(), now + 5_000);
});

test('countdown reaches zero and releases the action after the deadline', () => {
  let now = 10_000;
  let tick;
  let timerCleared = false;
  const listeners = new Set();
  let until = 0;
  const hook = load('hooks/useWhatsAppActionCooldown.ts', {
    '@/lib/whatsappActionCooldown': {
      getWhatsAppRetryUntil: () => until,
      subscribeWhatsAppCooldown: fn => { listeners.add(fn); return () => listeners.delete(fn); },
    },
  }, {
    Date: { now: () => now },
    setInterval: fn => { tick = fn; return 1; },
    clearInterval() { timerCleared = true; },
  });
  const Display = () => React.createElement('span', null, hook.useWhatsAppActionCooldown());
  let view;
  act(() => { view = create(React.createElement(Display)); });
  try {
    assert.equal(view.toJSON().children[0], '0');
    act(() => { until = now + 3_000; listeners.forEach(fn => fn()); });
    assert.equal(view.toJSON().children[0], '3');
    act(() => { now += 1_000; tick(); });
    assert.equal(view.toJSON().children[0], '2');
    act(() => { now += 2_000; tick(); });
    assert.equal(view.toJSON().children[0], '0');
    assert.equal(timerCleared, true);
  } finally { act(() => view.unmount()); }
});
