import assert from 'node:assert/strict';
import { test } from 'node:test';
import {
  SCOPES, cleanError, cleanHeaders, configuration, grantedScopes, stateIsValid, tokenMetadata,
} from './run.mjs';

test('configuration requires a supplied API version and exact two-scope set', () => {
  assert.deepEqual(SCOPES, [
    'instagram_business_basic', 'instagram_business_manage_messages',
  ]);
  assert.throws(() => configuration('serve', {
    IG_APP_ID: 'test', IG_APP_SECRET: 'private',
    IG_REDIRECT_URI: 'http://127.0.0.1:8765/callback',
  }), /IG_GRAPH_API_VERSION/);
  assert.equal(configuration('serve', {
    IG_GRAPH_API_VERSION: 'v99.0', IG_APP_ID: 'test', IG_APP_SECRET: 'private',
    IG_REDIRECT_URI: 'http://127.0.0.1:8765/callback',
  }).apiVersion, 'v99.0');
});

test('state validation rejects missing, mismatch, and expired values', () => {
  const at = 1_000_000;
  const nonce = 'a'.repeat(64);
  assert.equal(stateIsValid(nonce, at, nonce, at + 100), true);
  assert.equal(stateIsValid(nonce, at, '', at + 100), false);
  assert.equal(stateIsValid(nonce, at, `${'a'.repeat(63)}b`, at + 100), false);
  assert.equal(stateIsValid(nonce, at, 'é'.repeat(64), at + 100), false);
  assert.equal(stateIsValid(nonce, at, nonce, at + 10 * 60_000 + 1), false);
  assert.equal(stateIsValid(null, at, nonce, at + 100), false); // consumed/replayed
});

test('usage headers are recorded as presence only', () => {
  const secret = 'ACCOUNT_IDENTIFIER_AND_PRIVATE_USAGE_DATA';
  const headers = new Headers({
    'x-business-use-case-usage': secret,
    'x-fb-trace-id': 'safe-trace-123',
  });
  const cleaned = cleanHeaders(headers);
  assert.equal(cleaned['x-business-use-case-usage'], '[PRESENT_REDACTED]');
  assert.equal(cleaned['x-fb-trace-id'], 'safe-trace-123');
  assert.equal(JSON.stringify(cleaned).includes(secret), false);
});

test('error and token evidence omit secret material', () => {
  const secret = 'SECRET_ACCESS_TOKEN';
  const error = cleanError({ error: {
    code: 190, error_subcode: 463, type: 'OAuthException', is_transient: false, message: secret,
    fbtrace_id: 'trace-graph-123',
  } });
  const oauthError = cleanError({
    code: 400, error_type: 'OAuthException', error_message: secret, fbtrace_id: 'trace-oauth-456',
  });
  const token = tokenMetadata({ access_token: secret, expires_in: 3600 },
    '2026-09-23T00:00:00.000Z');
  assert.equal(error.code, 190);
  assert.equal(error.is_transient, false);
  assert.equal(error.fbtrace_id, 'trace-graph-123');
  assert.equal(error.message, undefined);
  assert.equal(oauthError.code, 400);
  assert.equal(oauthError.type, 'OAuthException');
  assert.equal(oauthError.fbtrace_id, 'trace-oauth-456');
  assert.equal(oauthError.error_message, undefined);
  assert.equal(token.token_returned, true);
  assert.equal(token.expires_at_derived, '2026-09-23T01:00:00.000Z');
  assert.equal(JSON.stringify({ error, oauthError, token }).includes(secret), false);
});

test('configuration rejects duplicated app secret', () => {
  const secret32 = '0123456789abcdef0123456789abcdef';
  assert.throws(() => configuration('serve', {
    IG_GRAPH_API_VERSION: 'v25.0', IG_APP_ID: 'test',
    IG_APP_SECRET: secret32 + secret32,
    IG_REDIRECT_URI: 'http://127.0.0.1:8765/callback',
  }), /duplicated/i);
});

test('granted scopes are taken from returned permissions, not requested scopes', () => {
  assert.deepEqual(grantedScopes({ permissions: 'instagram_business_basic,instagram_business_manage_messages' }), SCOPES);
  assert.deepEqual(grantedScopes({ permissions: 'instagram_business_basic,other_scope' }), [SCOPES[0]]);
  assert.deepEqual(grantedScopes({ permissions: [
    { permission: SCOPES[0], status: 'granted' },
    { permission: SCOPES[1], status: 'declined' },
  ] }), [SCOPES[0]]);
  assert.equal(grantedScopes({ permissions: [{ unknown: 'shape' }] }), null);
  assert.equal(grantedScopes({}), null);
});
