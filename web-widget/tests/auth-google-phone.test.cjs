const { test } = require('node:test');
const assert = require('node:assert/strict');
const React = require('react');
const { act, create } = require('react-test-renderer');
const loadTypescript = require('./load-typescript.cjs');

const phone = loadTypescript('lib/phone.ts');
const PasswordInput = loadTypescript('app/auth/_components/password-input.tsx').default;
const authForm = loadTypescript('app/auth/_components/auth-form.tsx', {
  './password-input': { __esModule: true, default: PasswordInput },
});

async function setupPhone({ sessionRedirect = '/auth/phone', post } = {}) {
  const calls = [];
  const redirects = [];
  let sessions = 0;
  let focused = false;
  let cleared = false;
  class Input { focus() { focused = true; } }
  const router = { replace: destination => redirects.push(destination) };
  const component = loadTypescript('app/auth/phone/page.tsx', {
    '@/lib/api': {
      __esModule: true,
      default: { post: async (url, payload) => {
        calls.push({ url, payload });
        return post ? post(url, payload) : { data: { phoneCompletionRequired: false } };
      } },
      authStorage: { clearSession: () => { cleared = true; } },
      normalizePostLoginRedirect: destination => destination,
      restoreAuthenticatedSession: async () => ({
        sellerId: 'seller-test', name: 'Merchant', token: 'test-jwt',
        redirectTo: ++sessions === 1 ? sessionRedirect : '/auth/onboarding',
      }),
    },
    '@/lib/phone': phone,
    '@/lib/sellerProfile': { invalidateSellerProfileCache() {} },
    'next/navigation': { useRouter: () => router },
    '../_components/auth-shell': ({ children }) => React.createElement('main', null, children),
    '../_components/auth-form': authForm,
  }, { HTMLInputElement: Input }).default;
  let view;
  await act(async () => { view = create(React.createElement(component)); });
  const event = { preventDefault() {}, currentTarget: { elements: { namedItem: () => new Input() } } };
  return { view, calls, redirects, event, focused: () => focused, cleared: () => cleared };
}

test('personal phone uses existing Moroccan normalization and gateway validation', () => {
  for (const value of ['0612345678', '+212 6 12 34 56 78', '00212 06 12 34 56 78', '612345678']) {
    assert.equal(phone.normalizePersonalPhone(value), '212612345678');
    assert.equal(phone.isValidPersonalPhone(value), true);
  }
  assert.equal(phone.isValidPersonalPhone(''), false);
  assert.equal(phone.isValidPersonalPhone('1234'), false);
  assert.equal(phone.isValidPersonalPhone('1234567890123456'), false);
});

test('Google button starts browser OAuth navigation as a secondary non-submit action', () => {
  let starts = 0;
  const Button = loadTypescript('app/auth/_components/google-auth-button.tsx', {
    '@/lib/api': { startGoogleAuthentication: () => starts++ },
  }).default;
  let view;
  act(() => { view = create(React.createElement(Button)); });
  try {
    const button = view.root.findByType('button');
    assert.equal(button.props.type, 'button');
    assert.ok(JSON.stringify(view.toJSON()).includes('Continuer avec Google'));
    act(() => button.props.onClick());
    assert.equal(starts, 1);
    assert.equal(view.root.findByType('button').props.disabled, true);
  } finally { act(() => view.unmount()); }
});

test('phone completion starts empty and invalid input never reaches the API', async () => {
  const state = await setupPhone();
  try {
    assert.equal(state.view.root.findByType('input').props.value, '');
    assert.equal(state.view.root.findByType('input').props.type, 'tel');
    await act(async () => state.view.root.findByType('form').props.onSubmit(state.event));
    assert.equal(state.calls.length, 0);
    assert.equal(state.focused(), true);
    const input = state.view.root.findByType('input');
    assert.equal(input.props['aria-invalid'], true);
    assert.equal(input.props['aria-describedby'], 'personalPhone-error');
  } finally { act(() => state.view.unmount()); }
});

test('manual phone is normalized and submitted without user id, then existing onboarding resumes', async () => {
  const state = await setupPhone();
  try {
    act(() => state.view.root.findByType('input').props.onChange({ target: { value: '06 12 34 56 78' } }));
    await act(async () => state.view.root.findByType('form').props.onSubmit(state.event));
    assert.equal(state.calls.length, 1);
    assert.equal(state.calls[0].url, '/api/auth/profile/phone');
    assert.equal(state.calls[0].payload.personalPhone, '212612345678');
    assert.deepEqual(Object.keys(state.calls[0].payload), ['personalPhone']);
    assert.deepEqual(state.redirects, ['/auth/onboarding']);
  } finally { act(() => state.view.unmount()); }
});

test('accounts with completed phone bypass the form using authoritative backend redirect', async () => {
  const state = await setupPhone({ sessionRedirect: '/dashboard' });
  try {
    assert.deepEqual(state.redirects, ['/dashboard']);
    assert.equal(state.view.root.findAllByType('input').length, 0);
    assert.equal(state.calls.length, 0);
  } finally { act(() => state.view.unmount()); }
});

test('server phone rejection remains associated with the field and permits correction', async () => {
  const state = await setupPhone({ post: async () => {
    throw { response: { status: 400, data: { detail: 'Numéro invalide.' } } };
  } });
  try {
    act(() => state.view.root.findByType('input').props.onChange({ target: { value: '0612345678' } }));
    await act(async () => state.view.root.findByType('form').props.onSubmit(state.event));
    assert.equal(state.view.root.findByType('input').props['aria-invalid'], true);
    assert.ok(JSON.stringify(state.view.toJSON()).includes('Vérifiez votre numéro de téléphone.'));
    assert.ok(!JSON.stringify(state.view.toJSON()).includes('Numéro invalide.'));
    act(() => state.view.root.findByType('input').props.onChange({ target: { value: '0712345678' } }));
    assert.equal(state.view.root.findByType('input').props['aria-invalid'], undefined);
    assert.equal(state.view.root.findByType('form').props['aria-busy'], false);
  } finally { act(() => state.view.unmount()); }
});

test('phone-step logout clears the cookie through the API before clearing browser storage', async () => {
  const state = await setupPhone();
  try {
    await act(async () => state.view.root.findAllByType('button').find(button => button.props.className === 'auth-logout').props.onClick());
    assert.equal(state.calls[0].url, '/api/auth/logout');
    assert.equal(state.cleared(), true);
    assert.deepEqual(state.redirects, ['/auth/login']);
  } finally { act(() => state.view.unmount()); }
});
