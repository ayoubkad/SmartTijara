const { test } = require('node:test');
const assert = require('node:assert/strict');
const React = require('react');
const { act, create } = require('react-test-renderer');
const load = require('./load-typescript.cjs');

const styles = new Proxy({}, { get: (_, name) => String(name) });
const text = node => Array.isArray(node) ? node.map(text).join('')
  : typeof node === 'string' || typeof node === 'number' ? String(node) : (node?.children ?? []).map(text).join('');
const attachment = extra => ({ id: 'synthetic-attachment', position: 0, providerType: 'image', mediaType: 'image', status: 'READY', revision: 1, ...extra });
const access = extra => ({ url: 'https://res.cloudinary.com/synthetic/image/authenticated/example.png?signature=synthetic', expiresAt: '2099-01-01T00:00:00Z', ...extra });
const message = extra => ({ id: 'synthetic-message', role: 'CUSTOMER', content: '', createdAt: '2026-01-01T10:00:00Z', mediaRevision: 1, attachments: [attachment({ status: 'PENDING' })], ...extra });

function setup(getAccess = async () => access()) {
  const requests = [], listeners = new Map();
  const document = { body: { style: { overflow: '' } } };
  const window = { addEventListener: (name, callback) => listeners.set(name, callback), removeEventListener: name => listeners.delete(name) };
  const { MessageAttachment } = load('app/dashboard/customers/components/MessageAttachment.tsx', {
    '@/lib/api': { getConversationAttachmentAccess: (...args) => { requests.push(args); return getAccess(...args); } },
    '@/hooks/useDialogFocus': { useDialogFocus() {} },
    'react-dom': { createPortal: children => children }, './conversation-components.module.css': styles,
  }, { AbortController, URL, document, window });
  let view;
  const render = async extra => act(async () => {
    const element = React.createElement(MessageAttachment, { attachment: attachment(extra), conversationId: 'synthetic-conversation' });
    if (view) view.update(element); else view = create(element);
    for (let index = 0; index < 5; index++) await Promise.resolve();
  });
  return { render, requests, listeners, document, get view() { return view; }, unmount: () => act(() => view?.unmount()) };
}

test('incoming media updates retain immutable message fields and ignore stale revisions', () => {
  const { upsertMediaMessage } = load('app/dashboard/customers/utils/upsertDeliveryMessage.ts');
  const original = message();
  const before = new Map([[original.id, original]]);
  const changed = upsertMediaMessage(before, message({ content: 'must not replace content', createdAt: '2099-01-01T00:00:00Z', mediaRevision: 2, attachments: [attachment()] }));
  assert.equal(before.get(original.id).attachments[0].status, 'PENDING');
  assert.equal(changed.get(original.id).attachments[0].status, 'READY');
  assert.equal(changed.get(original.id).createdAt, original.createdAt);
  assert.equal(changed.get(original.id).content, original.content);
  assert.equal(upsertMediaMessage(changed, original), changed);
  assert.equal(upsertMediaMessage(changed, message({ mediaRevision: 3, attachments: undefined })), changed);
});

test('terminal delivery can receive newer media while retaining status and provider identity', () => {
  const { upsertDeliveryMessage } = load('app/dashboard/customers/utils/upsertDeliveryMessage.ts');
  for (const deliveryStatus of ['SENT', 'FAILED']) {
    const original = message({ id: 'provider-message', role: 'AI', deliveryStatus, clientSideCorrelationId: 'synthetic-request' });
    const before = new Map([[original.id, original]]);
    const updated = upsertDeliveryMessage(before, message({ id: 'ai.pending', role: 'AI', deliveryStatus: 'SENDING', clientSideCorrelationId: 'synthetic-request', mediaRevision: 2, attachments: [attachment()] }));
    assert.equal(updated.size, 1);
    assert.equal(updated.get(original.id).deliveryStatus, deliveryStatus);
    assert.equal(updated.get(original.id).attachments[0].status, 'READY');
    assert.equal(updated.get(original.id).createdAt, original.createdAt);
    assert.equal(updated.has('ai.pending'), false);
  }
});

test('delivery transition cannot erase newer stored media with an older snapshot', () => {
  const { upsertDeliveryMessage } = load('app/dashboard/customers/utils/upsertDeliveryMessage.ts');
  const original = message({ role: 'AI', deliveryStatus: 'SENDING', mediaRevision: 3, attachments: [attachment()] });
  const updated = upsertDeliveryMessage(new Map([[original.id, original]]), message({ role: 'AI', deliveryStatus: 'SENT' }));
  assert.equal(updated.get(original.id).deliveryStatus, 'SENT');
  assert.equal(updated.get(original.id).mediaRevision, 3);
  assert.equal(updated.get(original.id).attachments[0].status, 'READY');
});

test('pending and terminal unavailable attachments never request a private URL', async () => {
  const env = setup();
  try {
    for (const status of ['PENDING', 'PROCESSING', 'UNSUPPORTED', 'FAILED', 'EXPIRED']) {
      await env.render({ status });
      assert.equal(env.requests.length, 0);
      assert.equal(env.view.root.findAllByType('img').length, 0);
      assert.ok(text(env.view.toJSON()).length > 0);
    }
  } finally { env.unmount(); }
});

test('ready image uses an authorized access and opens an accessible closeable dialog', async () => {
  const env = setup();
  try {
    await env.render();
    assert.deepEqual(env.requests[0].slice(0, 2), ['synthetic-conversation', 'synthetic-attachment']);
    assert.equal(env.view.root.findByType('img').props.src, access().url);
    assert.equal(env.view.root.findByType('img').props.referrerPolicy, 'no-referrer');
    act(() => env.view.root.findByProps({ 'aria-label': 'Ouvrir l’image en grand' }).props.onClick());
    const dialog = env.view.root.findByProps({ role: 'dialog' });
    assert.equal(dialog.props['aria-modal'], 'true');
    assert.ok(dialog.props['aria-labelledby']);
    assert.equal(env.document.body.style.overflow, 'hidden');
    act(() => env.listeners.get('keydown')({ key: 'Escape' }));
    assert.equal(env.view.root.findAllByProps({ role: 'dialog' }).length, 0);
    assert.equal(env.document.body.style.overflow, '');
  } finally { env.unmount(); }
});

test('expired or unsafe access is explicit and renews only after the merchant retries', async () => {
  let response = access({ expiresAt: '2020-01-01T00:00:00Z' });
  const env = setup(async () => response);
  try {
    await env.render();
    assert.equal(env.requests.length, 1);
    assert.equal(env.view.root.findAllByType('img').length, 0);
    response = access({ url: 'https://lookaside.fbsbx.com/private-source' });
    await act(async () => env.view.root.findByType('button').props.onClick());
    assert.equal(env.requests.length, 2);
    assert.equal(env.view.root.findAllByType('img').length, 0);
    response = access();
    await act(async () => env.view.root.findByType('button').props.onClick());
    assert.equal(env.requests.length, 3);
    assert.equal(env.view.root.findAllByType('img').length, 1);
    act(() => env.view.root.findByType('img').props.onError());
    assert.equal(env.requests.length, 3);
    assert.equal(env.view.root.findAllByType('img').length, 0);
    assert.ok(text(env.view.toJSON()).includes('Recharger l’image'));
  } finally { env.unmount(); }
});

test('a private Cloudinary download URL is accepted without exposing the provider source', async () => {
  const signedDownload = access({ url: 'https://api.cloudinary.com/v1_1/synthetic/image/download?signature=synthetic&expires_at=4070908800' });
  const env = setup(async () => signedDownload);
  try {
    await env.render();
    assert.equal(env.requests.length, 1);
    assert.equal(env.view.root.findByType('img').props.src, signedDownload.url);
  } finally { env.unmount(); }
});

test('an access request completed after the attachment changed cannot expose the previous image', async () => {
  let resolveAccess;
  const env = setup(() => new Promise(resolve => { resolveAccess = resolve; }));
  try {
    await env.render();
    await env.render({ status: 'UNSUPPORTED', revision: 2 });
    await act(async () => resolveAccess(access()));
    assert.equal(env.requests[0][2].aborted, true);
    assert.equal(env.view.root.findAllByType('img').length, 0);
    assert.ok(text(env.view.toJSON()).includes('non prise en charge'));
  } finally { env.unmount(); }
});

test('an image-only bubble renders attachments in provider order without requiring text', () => {
  const seen = [];
  const { ChatBubble } = load('app/dashboard/customers/components/ChatBubble.tsx', {
    '../utils/formatTime': { formatTime: () => '10:00' }, '../utils/isRtlText': { isRtlText: () => false },
    './MarkdownText': { MarkdownText: ({ content }) => content },
    './MessageAttachment': { MessageAttachment: props => { seen.push(props); return React.createElement('span', null, props.attachment.id); } },
    './conversation-components.module.css': styles,
  });
  let view;
  act(() => { view = create(React.createElement(ChatBubble, { conversationId: 'synthetic-conversation', message: message({ attachments: [attachment({ id: 'second', position: 1 }), attachment({ id: 'first', position: 0 })] }) })); });
  try {
    assert.deepEqual([...new Set(seen.map(item => item.attachment.id))], ['first']);
    act(() => view.root.findByProps({ 'aria-label': 'Média suivant' }).props.onClick());
    assert.deepEqual([...new Set(seen.map(item => item.attachment.id))], ['first', 'second']);
    assert.ok(seen.every(item => item.conversationId === 'synthetic-conversation'));
    assert.ok(!view.toJSON().children[0].props.className.includes('compactBubble'));
  } finally { act(() => view.unmount()); }
});

test('catalog product attachments render directly with bubble w_560 and lightbox w_1440 without calling /access', async () => {
  const catalogUrl = 'https://res.cloudinary.com/demo/image/upload/f_jpg,q_auto:good,w_1080,c_limit/smarttijara/products/s1/item.jpg';
  const env = setup();
  try {
    await env.render({ productId: 'prod-1', deliveryUrl: catalogUrl });
    assert.equal(env.requests.length, 0);
    assert.equal(
      env.view.root.findByType('img').props.src,
      'https://res.cloudinary.com/demo/image/upload/f_auto,q_auto,w_560,c_limit/smarttijara/products/s1/item.jpg',
    );
    act(() => env.view.root.findByProps({ 'aria-label': 'Ouvrir l’image en grand' }).props.onClick());
    const imgs = env.view.root.findAllByType('img');
    assert.equal(imgs.length, 2);
    assert.equal(
      imgs[1].props.src,
      'https://res.cloudinary.com/demo/image/upload/f_auto,q_auto,w_1440,c_limit/smarttijara/products/s1/item.jpg',
    );
  } finally { env.unmount(); }
});

test('catalog product video renders directly with f_auto poster without calling /access', async () => {
  const catalogVideo = 'https://res.cloudinary.com/demo/video/upload/f_mp4,vc_h264,ac_aac,c_limit,w_1280,h_1280,br_2m/smarttijara/products/s1/clip.mp4';
  const catalogThumb = 'https://res.cloudinary.com/demo/video/upload/so_0,f_jpg,w_640/smarttijara/products/s1/clip.jpg';
  const env = setup();
  try {
    await env.render({
      mediaType: 'video',
      providerType: 'video',
      productId: 'prod-1',
      deliveryUrl: catalogVideo,
      thumbnailUrl: catalogThumb,
    });
    assert.equal(env.requests.length, 0);
    const video = env.view.root.findByType('video');
    assert.equal(video.props.src, catalogVideo);
    assert.equal(
      video.props.poster,
      'https://res.cloudinary.com/demo/video/upload/so_0,f_auto,q_auto,w_640/smarttijara/products/s1/clip.jpg',
    );
  } finally { env.unmount(); }
});

test('private customer attachment ignores any deliveryUrl when productId is null and keeps signed api.cloudinary.com URL intact', async () => {
  const signedPrivate = 'https://api.cloudinary.com/v1_1/synthetic/image/download?signature=synthetic&expires_at=4070908800';
  const env = setup(async () => access({ url: signedPrivate }));
  try {
    await env.render({
      productId: null,
      deliveryUrl: 'https://res.cloudinary.com/demo/image/upload/should-be-ignored.jpg',
    });
    assert.equal(env.requests.length, 1);
    assert.equal(env.view.root.findByType('img').props.src, signedPrivate);
  } finally { env.unmount(); }
});
