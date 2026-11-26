const { test } = require('node:test');
const assert = require('node:assert/strict');
const React = require('react');
const { act, create } = require('react-test-renderer');
const load = require('./load-typescript.cjs');

class DetailEvent extends Event {
  constructor(type, options) { super(type); this.detail = options.detail; }
}

test('visible app toast changes language while retaining existing event message compatibility', () => {
  const core = load('lib/i18n/core.ts');
  core.setActiveLocale('fr');
  const window = new EventTarget();
  window.setTimeout = () => 1;
  window.clearTimeout = () => {};
  const toasts = load('lib/appToast.ts', { '@/lib/i18n/core': core }, { window, CustomEvent: DetailEvent });
  const { default: Host } = load('components/ToastHost.tsx', { '@/lib/i18n': { useI18n: () => ({ t: core.translate }) } }, { window });
  let event;
  window.addEventListener(toasts.APP_TOAST_EVENT, value => { event = value.detail; });
  let view;
  act(() => { view = create(React.createElement(Host)); });
  try {
    act(() => toasts.toastSuccess('integrations.whatsapp.success'));
    assert.equal(event.message, core.translateForLocale('fr', 'integrations.whatsapp.success'));
    assert.equal(event.translationKey, 'integrations.whatsapp.success');
    assert.ok(JSON.stringify(view.toJSON()).includes(event.message));
    core.setActiveLocale('ar');
    act(() => view.update(React.createElement(Host)));
    const rendered = JSON.stringify(view.toJSON());
    assert.ok(rendered.includes(core.translate('integrations.whatsapp.success')));
    assert.ok(!rendered.includes(event.message));
  } finally { act(() => view.unmount()); }
});

test('legacy toast callers can still pass plain text and interpolated keys keep their values', () => {
  const core = load('lib/i18n/core.ts');
  core.setActiveLocale('ar');
  const window = new EventTarget();
  const toasts = load('lib/appToast.ts', { '@/lib/i18n/core': core }, { window, CustomEvent: DetailEvent });
  let event;
  window.addEventListener(toasts.APP_TOAST_EVENT, value => { event = value.detail; });
  toasts.toastError('Legacy consumer message');
  assert.equal(event.message, 'Legacy consumer message');
  assert.equal(event.translationKey, undefined);
  toasts.toastSuccess('products.quantity', { count: 3 });
  assert.equal(event.message, core.translate('products.quantity', { count: 3 }));
  assert.equal(event.params.count, 3);
});
