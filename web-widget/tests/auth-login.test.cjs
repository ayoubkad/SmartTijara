const { test } = require('node:test');
const assert = require('node:assert/strict');
const React = require('react');
const { act, create } = require('react-test-renderer');
const loadTypescript = require('./load-typescript.cjs');

function setup(post) {
  let focused = false;
  class Input { focus() { focused = true; } }
  const PasswordInput = loadTypescript('app/auth/_components/password-input.tsx').default;
  const authForm = loadTypescript('app/auth/_components/auth-form.tsx', {
    './password-input': { __esModule: true, default: PasswordInput },
  });
  const Login = loadTypescript('app/auth/login/page.tsx', {
    '@/lib/api': { __esModule: true, default: { post }, authStorage: { setSession() {} }, normalizePostLoginRedirect: x => x },
    'next/navigation': { useRouter: () => ({ replace() {} }) },
    'next/link': ({ children, ...props }) => React.createElement('a', props, children),
    '../_components/auth-shell': ({ children }) => React.createElement('main', null, children),
    '../_components/auth-form': authForm,
    '../_components/google-auth-button': () => React.createElement('button', { type: 'button' }, 'Continuer avec Google'),
  }, { HTMLInputElement: Input }).default;
  let view;
  act(() => { view = create(React.createElement(Login)); });
  const event = { preventDefault() {}, currentTarget: { elements: { namedItem: () => new Input() } } };
  return { view, event, focused: () => focused };
}

test('missing credentials focus the first invalid field without making a request', async () => {
  let requests = 0;
  const { view, event, focused } = setup(() => { requests++; });
  try {
    await act(async () => view.root.findByType('form').props.onSubmit(event));
    assert.equal(requests, 0);
    assert.equal(focused(), true);
    assert.equal(view.root.findByProps({ id: 'email' }).props['aria-invalid'], true);
    assert.ok(JSON.stringify(view.toJSON()).includes('Saisissez votre mot de passe.'));
  } finally { act(() => view.unmount()); }
});

test('pending login stays busy, prevents duplicate requests and recovers after rejection', async () => {
  let rejectRequest;
  const calls = [];
  const { view, event } = setup((url, payload) => {
    calls.push({ url, payload });
    return new Promise((resolve, reject) => { rejectRequest = reject; });
  });
  try {
    act(() => {
      view.root.findByProps({ id: 'email' }).props.onChange({ target: { value: '  Demo@Example.com ' } });
      view.root.findAllByType('input').find(e => e.props.id === 'password').props.onChange({ target: { value: 'test-only' } });
    });
    let completion;
    act(() => { completion = view.root.findByType('form').props.onSubmit(event); });
    assert.equal(view.root.findByType('form').props['aria-busy'], true);
    assert.equal(view.root.findAllByType('button').find(b => b.props.type === 'submit').props.disabled, true);
    await act(async () => view.root.findByType('form').props.onSubmit(event));
    assert.equal(calls.length, 1);
    assert.equal(calls[0].payload.email, 'demo@example.com');
    assert.equal(calls[0].url, '/api/auth/login');
    await act(async () => {
      rejectRequest({ response: { status: 401 } });
      await completion;
    });
    assert.equal(view.root.findByType('form').props['aria-busy'], false);
    assert.ok(JSON.stringify(view.toJSON()).includes('Vérifiez vos identifiants'));
  } finally { act(() => view.unmount()); }
});
