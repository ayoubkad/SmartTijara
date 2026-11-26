const { test } = require('node:test');
const assert = require('node:assert/strict');
const React = require('react');
const { create, act } = require('react-test-renderer');
const load = require('./load-typescript.cjs');
const styles = new Proxy({}, { get: (_, key) => String(key) });
const text = node => Array.isArray(node) ? node.map(text).join('') : typeof node === 'string' || typeof node === 'number' ? String(node) : (node?.children ?? []).map(text).join('');
const { MarkdownText } = load('app/dashboard/customers/components/MarkdownText.tsx');
const examples = [
  'Ok Bghite Samsung Galaxy S26 wx Kayen?',
  'وعليكم السلام! Samsung Galaxy S26 متوفر عندنا.',
  'كاين عندنا iPhone 18 Pro Max، الثمن ديالو 20000.00 درهم.',
  'Chocolat Noir 70% 100g',
  'https://shop.example.com/a_very_long_catalog_path/product_with_underscores?model=S26&quantity=2',
  'X'.repeat(300),
];

test('plain mixed-script prose remains exact, unsplit content with native block direction', () => {
  for (const content of [...examples, examples.slice(0, 4).join('\n'), '  Bonjour  !\n\nمرحبا  Samsung  ']) {
    let view;
    act(() => { view = create(React.createElement(MarkdownText, { content })); });
    try {
      assert.equal(text(view.toJSON()), content);
      assert.equal(view.root.findAllByType('bdi').length, 0, 'historical prose must not be regex-split into assumed identifiers');
      assert.equal(view.toJSON().props.dir, 'auto');
      assert.ok(!JSON.stringify(view.toJSON()).includes('text-right'));
      assert.ok(!JSON.stringify(view.toJSON()).includes('text-left'));
    } finally { act(() => view.unmount()); }
  }
});

test('safe markdown formatting and lists remain available without interpreting HTML', () => {
  const content = '**Bonjour** *merci* `CMD-000101`\n- Samsung Galaxy S26\n- iPhone 18 Pro Max\n<img src=x onerror=alert(1)>';
  let view;
  act(() => { view = create(React.createElement(MarkdownText, { content })); });
  try {
    assert.equal(view.root.findAllByType('strong').length, 1);
    assert.equal(view.root.findAllByType('em').length, 1);
    assert.equal(view.root.findAllByType('code').length, 1);
    assert.equal(view.root.findAllByType('li').length, 2);
    assert.equal(view.root.findAllByType('img').length, 0);
    assert.ok(text(view.toJSON()).includes('<img src=x onerror=alert(1)>'));
  } finally { act(() => view.unmount()); }
});

test('role placement ignores UI locale and metadata owns sender, time and outbound status', () => {
  let locale = 'fr';
  const { translateForLocale } = load('lib/i18n/core.ts');
  const { ChatBubble } = load('app/dashboard/customers/components/ChatBubble.tsx', {
    '@/lib/i18n': { useI18n: () => ({ locale, t: (key, params) => translateForLocale(locale, key, params), formatDate: () => '14:20' }) },
    './MarkdownText': { MarkdownText },
    './MessageAttachment': { MessageAttachment: () => null },
    './conversation-components.module.css': { __esModule: true, default: styles },
  });
  for (const role of ['CUSTOMER', 'AI', 'HUMAN']) {
    let view;
    const message = { id: `message-${role}`, role, content: examples[role === 'CUSTOMER' ? 1 : 0], createdAt: '2026-11-04T14:20:00Z', deliveryStatus: 'SENT' };
    act(() => { view = create(React.createElement(ChatBubble, { message })); });
    try {
      const placement = view.toJSON().props.className;
      assert.ok(placement.includes(role === 'CUSTOMER' ? 'incoming' : 'outgoing'));
      assert.equal(view.root.findAllByType('svg').length, 0, 'decorative bubble tails are removed');
      const metadata = view.root.findByProps({ className: 'messageMetadata' });
      assert.ok(text(metadata).includes('14:20'));
      assert.ok(text(metadata).includes(role === 'CUSTOMER' ? 'Client' : role === 'HUMAN' ? 'Vous' : 'Agent IA'));
      assert.equal(metadata.findAllByProps({ role: 'status' }).length, role === 'CUSTOMER' ? 0 : 1);
      assert.equal(view.root.findByProps({ className: 'messageContent' }).props.dir, 'auto');
      locale = 'ar';
      act(() => view.update(React.createElement(ChatBubble, { message: { ...message } })));
      assert.equal(view.toJSON().props.className, placement);
      assert.equal(text(view.root.findByProps({ className: 'messageContent' })), message.content);
    } finally { act(() => view.unmount()); locale = 'fr'; }
  }
});

test('composer surface preserves its children without allocating a canvas or installing observers', () => {
  const forbidden = () => { throw new Error('CSS-only composer must not create observers'); };
  const { ComposerGlass } = load('app/dashboard/customers/components/ComposerGlass.tsx', {
    '@/components/ui/commerce': { GlassSurface: ({ children, ...props }) => React.createElement('div', props, children) },
    '../customers.module.css': { __esModule: true, default: styles },
  }, { document: { createElement: forbidden }, ResizeObserver: forbidden, MutationObserver: forbidden, window: {}, navigator: { userAgent: 'Chrome/150' }, CSS: { supports: () => true }, matchMedia: forbidden });
  let view;
  act(() => { view = create(React.createElement(ComposerGlass, null, React.createElement('textarea', { defaultValue: 'Draft kept' }))); });
  try {
    assert.equal(view.root.findAllByType('textarea').length, 1);
    assert.equal(view.root.findAllByType('svg').length, 0);
    assert.equal(view.root.findAllByType('canvas').length, 0);
    assert.equal(view.root.findAllByType('span').length, 0, 'no hidden refraction decoration is mounted');
    assert.equal(view.toJSON().props.className, 'composerField');
  } finally { act(() => view.unmount()); }
});
