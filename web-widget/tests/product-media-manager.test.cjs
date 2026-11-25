const { test } = require('node:test');
const assert = require('node:assert/strict');
const React = require('react');
const { act, create } = require('react-test-renderer');
const load = require('./load-typescript.cjs');

test('selecting or removing media does not request an upload signature', async () => {
  const calls = [];
  const revoked = [];
  URL.createObjectURL = () => 'blob:local-preview';
  URL.revokeObjectURL = (url) => { revoked.push(url); };
  const { ProductMediaManager } = load('app/dashboard/products/components/ProductMediaManager.tsx', {
    '@/lib/api': { longRunningApi: { post: async (url) => { calls.push(url); return { data: {} }; } } },
  }, { URL, File });
  const ref = React.createRef();
  let view;
  await act(async () => { view = create(React.createElement(ProductMediaManager, { ref, product: null })); });
  const input = view.root.findAllByType('input').find((node) => String(node.props.accept).includes('image'));
  const file = new File([new Uint8Array(4)], 'scarf.png', { type: 'image/png' });
  await act(async () => { input.props.onChange({ target: { files: [file], value: '' } }); });
  assert.equal(calls.length, 0);
  assert.equal(ref.current.snapshot().images[0].file, file);
  assert.equal(ref.current.snapshot().images[0].publicId, undefined);
  await act(async () => { view.root.findByProps({ 'aria-label': 'Retirer' }).props.onClick(); });
  assert.deepEqual(revoked, ['blob:local-preview']);
  assert.equal(calls.length, 0);
  assert.equal(ref.current.snapshot().images.length, 0);
  await act(async () => view.unmount());
});

test('a video longer than 25 seconds is rejected before any signature request', async () => {
  const calls = [];
  URL.createObjectURL = () => 'blob:video-preview';
  URL.revokeObjectURL = () => {};
  const video = { preload: '', duration: 26.2 };
  Object.defineProperty(video, 'src', { set() { video.onloadedmetadata?.(); } });
  const { ProductMediaManager } = load('app/dashboard/products/components/ProductMediaManager.tsx', {
    '@/lib/api': { longRunningApi: { post: async (url) => { calls.push(url); return { data: {} }; } } },
  }, { URL, document: { createElement: () => video } });
  let view;
  await act(async () => { view = create(React.createElement(ProductMediaManager, { product: null })); });
  const input = view.root.findAllByType('input').find((node) => String(node.props.accept).includes('video'));
  const file = new File([new Uint8Array(4)], 'clip.mp4', { type: 'video/mp4' });
  await act(async () => { await input.props.onChange({ target: { files: [file], value: '' } }); });
  assert.equal(calls.length, 0);
  assert.ok(view.root.findByProps({ role: 'status' }));
  await act(async () => view.unmount());
});

test('a video longer than 25 seconds is rejected before upload', () => {
  const media = load('app/dashboard/products/productMedia.ts');
  assert.equal(media.videoDurationDecision(26.2), 'too_long');
  assert.equal(media.videoDurationDecision(25), 'ok');
  assert.equal(media.videoDurationDecision(0), 'invalid');
});

test('cover selection and reorder keep a single cover', () => {
  const media = load('app/dashboard/products/productMedia.ts');
  const items = [{ id: 'a', isCover: true }, { id: 'b', isCover: false }, { id: 'c', isCover: false }];
  const moved = media.moveItem(items, 2, 0);
  assert.deepEqual(moved.map((item) => item.id), ['c', 'a', 'b']);
  const covered = media.withSingleCover(moved, 1);
  assert.deepEqual(covered.map((item) => item.isCover), [false, true, false]);
});

test('several images render as a lazy carousel and a video renders a player', async () => {
  const { act } = require('react-test-renderer');
  const styles = new Proxy({}, { get: (_, name) => String(name) });
  const mountedSlides = [];
  const { ProductMediaCarousel } = load('app/dashboard/customers/components/ProductMediaCarousel.tsx', {
    './MessageAttachment': {
      MessageAttachment: ({ attachment }) => {
        mountedSlides.push(attachment.id);
        return React.createElement('span', null, attachment.id);
      },
    },
    './conversation-components.module.css': styles,
  });
  const images = [
    { id: 'first', position: 0, providerType: 'image', mediaType: 'image', status: 'READY', revision: 1 },
    { id: 'second', position: 1, providerType: 'image', mediaType: 'image', status: 'READY', revision: 1 },
    { id: 'third', position: 2, providerType: 'image', mediaType: 'image', status: 'READY', revision: 1 },
  ];
  const carousel = create(React.createElement(ProductMediaCarousel, { attachments: images, conversationId: 'conversation' }));
  const labels = carousel.root.findAllByType('button').map((node) => node.props['aria-label']);
  assert.ok(labels.includes('Média précédent'));
  assert.ok(labels.includes('Média suivant'));
  assert.deepEqual(mountedSlides, ['first']);
  const nextBtn = carousel.root.findByProps({ 'aria-label': 'Média suivant' });
  await act(async () => { nextBtn.props.onClick(); });
  assert.ok(mountedSlides.includes('second'));
  assert.equal(mountedSlides.includes('third'), false);
  await act(async () => { nextBtn.props.onClick(); });
  assert.ok(mountedSlides.includes('third'));
  carousel.unmount();

  const { MessageAttachment } = load('app/dashboard/customers/components/MessageAttachment.tsx', {
    '@/lib/api': { getConversationAttachmentAccess: async () => ({ url: 'https://res.cloudinary.com/demo/video/upload/clip.mp4', expiresAt: '2099-01-01T00:00:00Z' }) },
    '@/hooks/useDialogFocus': { useDialogFocus() {} },
    './conversation-components.module.css': styles,
  }, {
    document: { body: { style: {} } },
    window: { addEventListener() {}, removeEventListener() {} },
    AbortController,
    URL,
  });
  let view;
  await act(async () => {
    view = create(React.createElement(MessageAttachment, {
      conversationId: 'conversation',
      attachment: { id: 'clip', position: 2, providerType: 'video', mediaType: 'video', status: 'READY', revision: 1, thumbnailUrl: 'https://res.cloudinary.com/demo/poster.jpg' },
    }));
    for (let index = 0; index < 5; index += 1) await Promise.resolve();
  });
  const video = view.root.findByType('video');
  assert.equal(video.props.controls, true);
  assert.equal(video.props.poster, 'https://res.cloudinary.com/demo/poster.jpg');
  act(() => view.unmount());
});

test('large images are compressed to 1080px webp in parallel with batch media signatures and capture cloudinary response', async () => {
  const signatureCalls = [];
  const sent = [];
  const progress = [];
  let signatureStarted = false;
  let compressionFinishedBeforeSignatureRequest = false;
  class FakeXHR {
    constructor() { this.upload = {}; this.status = 200; this.responseText = ''; }
    open() {}
    send(body) {
      const file = body.get('file');
      const publicId = `${body.get('folder')}/${body.get('public_id')}`;
      sent.push({ file, eagerAsync: body.get('eager_async') });
      this.upload.onprogress?.({ lengthComputable: true, loaded: 40, total: 100 });
      this.responseText = JSON.stringify({
        public_id: publicId,
        version: 1732000999,
        signature: `cld-sig-${publicId}`,
        format: file.type === 'video/mp4' ? 'mp4' : 'webp',
        bytes: file.size,
        width: file.type === 'video/mp4' ? 640 : 1080,
        height: file.type === 'video/mp4' ? 360 : 540,
      });
      setTimeout(() => { this.onload?.(); }, 10);
    }
  }
  const canvas = {
    width: 0,
    height: 0,
    getContext() { return { fillStyle: '', fillRect() {}, drawImage() {} }; },
    toBlob(callback, type, quality) {
      assert.equal(type, 'image/webp');
      assert.equal(quality, 0.84);
      setTimeout(() => callback(new Blob([new Uint8Array(24 * 1024)], { type: 'image/webp' })), 15);
    },
  };
  const media = load('app/dashboard/products/productMedia.ts', {
    '@/lib/api': {
      longRunningApi: {
        post: async (url, body) => {
          signatureStarted = true;
          signatureCalls.push({ url, body });
          await new Promise((resolve) => setTimeout(resolve, 20));
          return {
            data: {
              signatures: body.items.map((item, idx) => ({
                cloudName: 'demo', apiKey: 'key', timestamp: 1, signature: 'sig',
                folder: 'smarttijara/products/seller',
                publicId: `smarttijara/products/seller/${item.mediaType}file0${idx}`,
                resourceType: item.mediaType,
                allowedFormats: ['jpg', 'png', 'webp', 'mp4'],
                eager: item.mediaType === 'video' ? 'f_mp4,vc_h264,ac_aac,c_limit,w_1280,h_1280,br_2m' : 'f_jpg,q_auto:good,w_1080,c_limit',
                maxFileSizeBytes: 1000,
              })),
            },
          };
        },
      },
    },
  }, {
    File, Blob, FormData, URL, XMLHttpRequest: FakeXHR,
    document: { createElement: () => canvas },
    createImageBitmap: async () => {
      compressionFinishedBeforeSignatureRequest = !signatureStarted;
      return { width: 3200, height: 1600, close() {} };
    },
  });
  const photo = new File([new Uint8Array(401 * 1024)], 'phone.png', { type: 'image/png' });
  const clip = new File([new Uint8Array(2048)], 'clip.mp4', { type: 'video/mp4' });
  const prepared = await media.uploadProductMediaDraft({
    images: [
      { key: 'existing', previewUrl: 'https://res.cloudinary.com/demo/image/upload/e.jpg', publicId: 'smarttijara/products/seller/existing', isCover: false, progress: null },
      { key: 'image', previewUrl: 'blob:image', isCover: true, file: photo, progress: null },
    ],
    video: { key: 'video', previewUrl: 'blob:video', durationSeconds: 4, file: clip, progress: null },
  }, (_key, ratio) => { if (typeof ratio === 'number') progress.push(ratio); });

  assert.equal(signatureCalls.length, 1);
  assert.equal(signatureCalls[0].url, '/api/products/media/signatures');
  assert.deepEqual(JSON.parse(JSON.stringify(signatureCalls[0].body)), { items: [{ mediaType: 'image' }, { mediaType: 'video' }] });
  assert.equal(compressionFinishedBeforeSignatureRequest, false);
  assert.equal(prepared.media.length, 3);
  assert.equal(prepared.media[0].publicId, 'smarttijara/products/seller/existing');
  assert.equal(prepared.media[0].version, undefined);
  assert.equal(prepared.media[1].resourceType, 'image');
  assert.equal(prepared.media[1].version, 1732000999);
  assert.equal(prepared.media[1].cloudinarySignature, 'cld-sig-smarttijara/products/seller/imagefile00');
  assert.equal(prepared.media[1].format, 'webp');
  assert.equal(prepared.media[1].width, 1080);
  assert.equal(prepared.media[1].height, 540);
  assert.equal(prepared.media[2].resourceType, 'video');
  assert.equal(canvas.width, 1080);
  assert.equal(canvas.height, 540);
  const imageUpload = sent.find((item) => item.file?.type === 'image/webp');
  assert.ok(imageUpload.file.size < photo.size);
  assert.equal(imageUpload.eagerAsync, 'true');
  assert.equal(sent.filter((item) => item.eagerAsync === 'true').length, 2);
  assert.ok(progress.some((ratio) => ratio > 0 && ratio < 1));
});

test('canvas compression falls back to jpeg when webp encoding returns png (Safari safeguard)', async () => {
  const attempts = [];
  const fillStyles = [];
  const canvas = {
    width: 0,
    height: 0,
    getContext() {
      return {
        set fillStyle(v) { fillStyles.push(v); },
        fillRect() {},
        drawImage() {},
      };
    },
    toBlob(callback, type) {
      attempts.push(type);
      if (type === 'image/webp') {
        callback(new Blob([new Uint8Array(600 * 1024)], { type: 'image/png' }));
      } else {
        callback(new Blob([new Uint8Array(40 * 1024)], { type: 'image/jpeg' }));
      }
    },
  };
  const media = load('app/dashboard/products/productMedia.ts', {
    '@/lib/api': { longRunningApi: {} },
  }, {
    File, Blob, URL,
    document: { createElement: () => canvas },
    createImageBitmap: async () => ({ width: 2000, height: 1000, close() {} }),
  });
  const photo = new File([new Uint8Array(450 * 1024)], 'alpha.png', { type: 'image/png' });
  const out = await media.compressProductImage(photo);
  assert.deepEqual(attempts, ['image/webp', 'image/jpeg']);
  assert.equal(out.type, 'image/jpeg');
  assert.ok(out.name.endsWith('.jpg'));
  assert.ok(fillStyles.includes('#ffffff'));
});

test('imageCompress worker scales to 1080px, uses OffscreenCanvas and handles Safari fallback', async () => {
  let posted = null;
  const converted = [];
  const workerGlobal = {
    onmessage: null,
    postMessage(msg) { posted = msg; },
    OffscreenCanvas: class FakeOffscreenCanvas {
      constructor(width, height) { this.width = width; this.height = height; }
      getContext() { return { fillStyle: '', fillRect() {}, drawImage() {} }; }
      async convertToBlob({ type, quality }) {
        converted.push({ width: this.width, height: this.height, type, quality });
        return new Blob([new Uint8Array(16 * 1024)], { type });
      }
    },
    createImageBitmap: async () => ({ width: 2160, height: 1080, close() {} }),
  };
  load('app/dashboard/products/imageCompress.worker.ts', {}, { ...workerGlobal, self: workerGlobal });
  assert.equal(typeof workerGlobal.onmessage, 'function');
  const file = new File([new Uint8Array(500 * 1024)], 'photo.png', { type: 'image/png' });
  await workerGlobal.onmessage({ data: { id: 7, file, maxEdge: 1080, webpQuality: 0.84, jpegQuality: 0.85 } });
  assert.equal(posted.id, 7);
  assert.equal(posted.blob.type, 'image/webp');
  assert.deepEqual(converted[0], { width: 1080, height: 540, type: 'image/webp', quality: 0.84 });

  // Also verify Safari PNG fallback inside worker
  const fallbackConverted = [];
  const safariWorkerGlobal = {
    onmessage: null,
    postMessage(msg) { posted = msg; },
    OffscreenCanvas: class SafariOffscreenCanvas {
      constructor(width, height) { this.width = width; this.height = height; }
      getContext() { return { fillStyle: '', fillRect() {}, drawImage() {} }; }
      async convertToBlob({ type, quality }) {
        fallbackConverted.push(type);
        if (type === 'image/webp') {
          return new Blob([new Uint8Array(600 * 1024)], { type: 'image/png' });
        }
        return new Blob([new Uint8Array(25 * 1024)], { type: 'image/jpeg', quality });
      }
    },
    createImageBitmap: async () => ({ width: 2160, height: 1080, close() {} }),
  };
  load('app/dashboard/products/imageCompress.worker.ts', {}, { ...safariWorkerGlobal, self: safariWorkerGlobal });
  await safariWorkerGlobal.onmessage({ data: { id: 8, file, maxEdge: 1080, webpQuality: 0.84, jpegQuality: 0.85 } });
  assert.equal(posted.id, 8);
  assert.equal(posted.blob.type, 'image/jpeg');
  assert.deepEqual(fallbackConverted, ['image/webp', 'image/jpeg']);
});

test('productMedia delegates compression to Worker when Worker and OffscreenCanvas are supported', async () => {
  let workerCalled = false;
  const fakeWorker = {
    onmessage: null,
    onerror: null,
    postMessage(payload) {
      workerCalled = true;
      setTimeout(() => {
        this.onmessage?.({ data: { id: payload.id, blob: new Blob([new Uint8Array(20 * 1024)], { type: 'image/webp' }) } });
      }, 5);
    },
  };
  const media = load('app/dashboard/products/productMedia.ts', {
    '@/lib/api': { longRunningApi: {} },
    './imageCompressWorkerClient': { spawnImageCompressWorker: () => fakeWorker },
  }, {
    File, Blob, URL,
    Worker: function MockWorker() {},
    OffscreenCanvas: function MockOffscreenCanvas() {},
  });
  const photo = new File([new Uint8Array(450 * 1024)], 'large.jpg', { type: 'image/jpeg' });
  const compressed = await media.compressProductImage(photo);
  assert.equal(workerCalled, true);
  assert.equal(compressed.type, 'image/webp');
  assert.ok(compressed.size < photo.size);
});

test('ProductFormModal injects Cloudinary preconnect links idempotently when opened without requesting signatures', async () => {
  const appended = [];
  const head = {
    querySelector(selector) {
      return appended.find((node) => selector.includes(node.rel) && selector.includes(node.href)) ?? null;
    },
    appendChild(node) { appended.push(node); },
  };
  const signatureCalls = [];
  const { ProductFormModal } = load('app/dashboard/products/components/ProductFormModal.tsx', {
    '@/components/ui/commerce': { GlassSurface: ({ children }) => React.createElement('div', null, children) },
    '@/lib/api': { longRunningApi: { post: async (url) => { signatureCalls.push(url); return { data: {} }; } } },
    './ProductMediaManager': { ProductMediaManager: React.forwardRef(() => React.createElement('div')) },
  }, {
    document: {
      head,
      createElement: (tag) => ({ tagName: tag.toUpperCase(), rel: '', href: '', crossOrigin: '' }),
    },
  });

  const baseProps = {
    isOpen: false,
    editingProductId: null,
    isSubmitting: false,
    modalError: null,
    formData: { name: '', description: '', price: '', category: 'General', stockQuantity: '' },
    imagePreview: null,
    onClose() {},
    onDismissError() {},
    onImageChange() {},
    onInputChange() {},
    onSubmit() {},
  };
  let view;
  await act(async () => { view = create(React.createElement(ProductFormModal, baseProps)); });
  assert.equal(appended.length, 0);
  await act(async () => { view.update(React.createElement(ProductFormModal, { ...baseProps, isOpen: true })); });
  assert.equal(appended.length, 3);
  assert.ok(appended.some((l) => l.rel === 'dns-prefetch' && l.href === 'https://api.cloudinary.com'));
  assert.ok(appended.some((l) => l.rel === 'preconnect' && l.href === 'https://api.cloudinary.com' && l.crossOrigin === 'anonymous'));
  assert.ok(appended.some((l) => l.rel === 'preconnect' && l.href === 'https://res.cloudinary.com' && l.crossOrigin === 'anonymous'));
  await act(async () => { view.update(React.createElement(ProductFormModal, { ...baseProps, isOpen: false })); });
  await act(async () => { view.update(React.createElement(ProductFormModal, { ...baseProps, isOpen: true })); });
  assert.equal(appended.length, 3);
  assert.equal(signatureCalls.length, 0);
  await act(async () => view.unmount());
});

test('cloudinaryUrl helpers optimize public res.cloudinary.com URLs and never touch signed or external URLs', () => {
  const cdn = load('lib/cloudinaryUrl.ts');
  const rawImg = 'https://res.cloudinary.com/demo/image/upload/f_jpg,q_auto:good,w_1080,c_limit/smarttijara/products/s1/a.jpg';
  assert.equal(
    cdn.toCloudinaryImageUrl(rawImg, { width: 256 }),
    'https://res.cloudinary.com/demo/image/upload/f_auto,q_auto,w_256,c_limit/smarttijara/products/s1/a.jpg',
  );
  assert.equal(
    cdn.toCloudinaryImageUrl('https://res.cloudinary.com/demo/image/upload/v1700000/smarttijara/products/s1/a.jpg', { width: 128, square: true }),
    'https://res.cloudinary.com/demo/image/upload/f_auto,q_auto,w_128,h_128,c_fill,g_auto/v1700000/smarttijara/products/s1/a.jpg',
  );
  assert.equal(
    cdn.toCloudinaryVideoPosterUrl('https://res.cloudinary.com/demo/video/upload/f_mp4,vc_h264,ac_aac,c_limit,w_1280,h_1280,br_2m/smarttijara/products/s1/clip.mp4', 480),
    'https://res.cloudinary.com/demo/video/upload/so_0,f_auto,q_auto,w_480/smarttijara/products/s1/clip.jpg',
  );
  assert.equal(
    cdn.toCloudinaryVideoPosterUrl('https://res.cloudinary.com/demo/video/upload/so_0,f_jpg,w_640/smarttijara/products/s1/clip.jpg', 640),
    'https://res.cloudinary.com/demo/video/upload/so_0,f_auto,q_auto,w_640/smarttijara/products/s1/clip.jpg',
  );

  const signedPrivate = 'https://api.cloudinary.com/v1_1/demo/image/download?public_id=abc&signature=xyz';
  const signedDelivery = 'https://res.cloudinary.com/demo/image/upload/s--AbCdEf12--/smarttijara/products/s1/a.jpg';
  const external = 'https://cdn.example.test/catalog/scarf.png';
  const blobUrl = 'blob:http://localhost:3000/abc';
  assert.equal(cdn.toCloudinaryImageUrl(signedPrivate, { width: 560 }), signedPrivate);
  assert.equal(cdn.toCloudinaryImageUrl(signedDelivery, { width: 560 }), signedDelivery);
  assert.equal(cdn.toCloudinaryImageUrl(external, { width: 560 }), external);
  assert.equal(cdn.toCloudinaryImageUrl(blobUrl, { width: 560 }), blobUrl);
  assert.equal(cdn.toCloudinaryVideoPosterUrl(signedPrivate, 640), signedPrivate);
});

test('catalog views, ProductMediaManager and ProductMediaPreviewModal serve f_auto,q_auto thumbnails and video posters', async () => {
  const rawImg = 'https://res.cloudinary.com/demo/image/upload/f_jpg,q_auto:good,w_1080,c_limit/smarttijara/products/s1/cover.jpg';
  const rawVid = 'https://res.cloudinary.com/demo/video/upload/f_mp4,vc_h264,ac_aac,c_limit,w_1280,h_1280,br_2m/smarttijara/products/s1/clip.mp4';
  const rawVidThumb = 'https://res.cloudinary.com/demo/video/upload/so_0,f_jpg,w_640/smarttijara/products/s1/clip.jpg';
  const product = {
    id: 'prod-1',
    name: 'Caftan',
    price: 250,
    stockQuantity: 4,
    category: 'Fashion',
    coverImageUrl: rawImg,
    images: [{ id: 'img-1', mediaType: 'image', publicId: 'p/1', url: rawImg, deliveryUrl: rawImg, thumbnailUrl: rawImg, position: 0, isCover: true }],
    video: { id: 'vid-1', mediaType: 'video', publicId: 'p/v', url: rawVid, deliveryUrl: rawVid, thumbnailUrl: rawVidThumb, durationSeconds: 8, position: 0, isCover: false },
  };

  const renderedImages = [];
  const FakeImage = (props) => {
    renderedImages.push(props);
    return React.createElement('img', { src: props.loader ? props.loader({ src: props.src, width: 128 }) : props.src });
  };
  const commerce = load('components/ui/commerce.tsx');
  const glyph = load('components/ui/dashboard-glyph.tsx');
  const { ProductMobileCards } = load('app/dashboard/products/components/ProductMobileCards.tsx', {
    '@/components/ui/commerce': commerce,
    '@/components/ui/dashboard-glyph': glyph,
    '@/components/ui/action-menu': { ActionMenu: () => null },
    'next/image': FakeImage,
  });
  const { ProductsCatalogView } = load('app/dashboard/products/components/ProductsCatalogView.tsx', {
    '@/components/ui/commerce': commerce,
    '@/components/ui/dashboard-glyph': glyph,
    '@/components/EmptyState': { EmptyState: () => null },
    'next/image': FakeImage,
  });

  const mobileView = create(React.createElement(ProductMobileCards, { products: [product], onEdit() {}, onDelete() {} }));
  const desktopView = create(React.createElement(ProductsCatalogView, {
    products: [product], filteredProducts: [product],
    stats: { total: 1, inStock: 1, lowStock: 1, outOfStock: 0, totalValue: 1000 },
    searchQuery: '', onSearchChange() {}, stockFilter: 'ALL', onStockFilterChange() {},
    sortBy: 'NAME', onSortChange() {}, onResetFilters() {}, onOpenAdd() {},
    isError: false, isFetching: false, isLastPage: true, currentPage: 0, totalPages: 1, totalElements: 1,
    onPrevPage() {}, onNextPage() {}, inlineStockId: null, inlineStockValue: '', isSavingInlineStock: false,
    onStartInlineStockEdit() {}, onInlineStockValueChange() {}, onCancelInlineStockEdit() {}, onCommitInlineStock() {},
    onEdit() {}, onDelete() {}, mobileCardsNode: null,
  }));

  assert.equal(renderedImages.length, 2);
  assert.equal(typeof renderedImages[0].loader, 'function');
  assert.equal(renderedImages[0].loader({ src: renderedImages[0].src, width: 160 }),
    'https://res.cloudinary.com/demo/image/upload/f_auto,q_auto,w_160,c_limit/smarttijara/products/s1/cover.jpg');
  assert.equal(typeof renderedImages[1].loader, 'function');
  assert.equal(renderedImages[1].loader({ src: renderedImages[1].src, width: 128 }),
    'https://res.cloudinary.com/demo/image/upload/f_auto,q_auto,w_128,h_128,c_fill,g_auto/smarttijara/products/s1/cover.jpg');
  mobileView.unmount();
  desktopView.unmount();

  const { ProductMediaManager } = load('app/dashboard/products/components/ProductMediaManager.tsx', {
    '@/lib/api': { longRunningApi: {} },
  }, { URL, File });
  let managerView;
  await act(async () => { managerView = create(React.createElement(ProductMediaManager, { product })); });
  const managerImg = managerView.root.findByType('img');
  const managerVideo = managerView.root.findByType('video');
  assert.equal(managerImg.props.src, 'https://res.cloudinary.com/demo/image/upload/f_auto,q_auto,w_256,c_limit/smarttijara/products/s1/cover.jpg');
  assert.equal(managerVideo.props.src, rawVid);
  assert.equal(managerVideo.props.poster, 'https://res.cloudinary.com/demo/video/upload/so_0,f_auto,q_auto,w_480/smarttijara/products/s1/clip.jpg');
  await act(async () => managerView.unmount());

  const { ProductMediaPreviewModal } = load('app/dashboard/products/components/ProductMediaPreviewModal.tsx');
  const previewView = create(React.createElement(ProductMediaPreviewModal, { product, onClose() {} }));
  const previewImg = previewView.root.findByType('img');
  const previewVideo = previewView.root.findByType('video');
  assert.equal(previewImg.props.src, 'https://res.cloudinary.com/demo/image/upload/f_auto,q_auto,w_1080,c_limit/smarttijara/products/s1/cover.jpg');
  assert.equal(previewVideo.props.src, rawVid);
  assert.equal(previewVideo.props.poster, 'https://res.cloudinary.com/demo/video/upload/so_0,f_auto,q_auto,w_640/smarttijara/products/s1/clip.jpg');
  previewView.unmount();
});
