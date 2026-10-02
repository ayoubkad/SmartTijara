const { test } = require('node:test');
const assert = require('node:assert/strict');
const { hasRemoteMatch } = require('next/dist/shared/lib/match-remote-pattern');
const loadTypescript = require('./load-typescript.cjs');
const config = loadTypescript('next.config.ts').default;
const allowed = source => hasRemoteMatch([], config.images.remotePatterns, new URL(source));

test('Next image optimizer allows uploaded Cloudinary product media', () => {
  assert.equal(allowed('https://res.cloudinary.com/smarttijara/image/upload/v123/product.jpg'), true);
  assert.equal(allowed('https://res.cloudinary.com/smarttijara/image/upload/c_fill,w_200/v123/product.webp'), true);
});

test('Next image optimizer rejects arbitrary HTTPS hosts, deceptive hostnames and non-image paths', () => {
  for (const source of [
    'https://example.test/product.jpg',
    'https://res.cloudinary.com.example.test/product.jpg',
    'http://res.cloudinary.com/smarttijara/image/upload/product.jpg',
    'https://res.cloudinary.com/smarttijara/raw/upload/file',
    'https://res.cloudinary.com:8443/smarttijara/image/upload/product.jpg',
  ]) assert.equal(allowed(source), false, source);
});
