#!/usr/bin/env node
// Development-only Instagram Login experiment. No production imports or routes.
import { createServer } from 'node:http';
import { randomBytes, timingSafeEqual } from 'node:crypto';
import { chmod, mkdir, readFile, rename, writeFile, appendFile } from 'node:fs/promises';
import { pathToFileURL } from 'node:url';

const SCOPES = Object.freeze([
  'instagram_business_basic',
  'instagram_business_manage_messages',
]);
const OUT = new URL('./out/', import.meta.url);
const EVIDENCE = new URL('./out/evidence.local.jsonl', import.meta.url);
const TOKEN_FILE = new URL('./out/token.local.json', import.meta.url);
const FETCH_TIMEOUT_MS = 15_000;
const STATE_LIFETIME_MS = 10 * 60_000;
const REFRESH_MIN_AGE_MS = 24 * 60 * 60_000;

function requireEnv(env, name) {
  const value = env[name];
  if (typeof value !== 'string' || !value.trim()) {
    throw new Error(`Missing ${name}`);
  }
  return value.trim();
}

function configuration(mode, env = process.env) {
  const apiVersion = requireEnv(env, 'IG_GRAPH_API_VERSION');
  if (!/^v\d+\.\d+$/.test(apiVersion)) {
    throw new Error('IG_GRAPH_API_VERSION must match v<number>.<number>');
  }
  const appId = requireEnv(env, 'IG_APP_ID');
  const appSecret = requireEnv(env, 'IG_APP_SECRET');
  if (appSecret.length === 64 && appSecret.slice(0, 32) === appSecret.slice(32)) {
    throw new Error('IG_APP_SECRET appears to be duplicated (64 chars); Meta App Secret is 32 hex characters');
  }
  const port = Number(env.IG_LISTEN_PORT || '8765');
  if (!Number.isInteger(port) || port < 1024 || port > 65535) {
    throw new Error('IG_LISTEN_PORT must be an integer from 1024 to 65535');
  }
  let redirectUri;
  if (mode === 'serve') {
    redirectUri = new URL(requireEnv(env, 'IG_REDIRECT_URI'));
    if (!['http:', 'https:'].includes(redirectUri.protocol) ||
        redirectUri.pathname !== '/callback' || redirectUri.search ||
        redirectUri.hash || redirectUri.username || redirectUri.password) {
      throw new Error('IG_REDIRECT_URI must be an HTTP(S) /callback URL without query or fragment');
    }
    if (redirectUri.protocol === 'http:' &&
        !['127.0.0.1', 'localhost'].includes(redirectUri.hostname)) {
      throw new Error('An HTTP redirect must be loopback; use HTTPS for a tunnel');
    }
    if (redirectUri.protocol === 'http:' && Number(redirectUri.port || 80) !== port) {
      throw new Error('Loopback redirect port must match IG_LISTEN_PORT');
    }
  }
  return { apiVersion, appId, appSecret, port, redirectUri, runId: randomBytes(8).toString('hex') };
}

function cleanIdentifier(value) {
  return typeof value === 'string' && /^[A-Za-z0-9_-]{1,80}$/.test(value)
    ? value : null;
}

function cleanUsername(value) {
  return typeof value === 'string' && /^[A-Za-z0-9._]{1,30}$/.test(value)
    ? value : null;
}

function cleanAccountType(value) {
  return ['BUSINESS', 'MEDIA_CREATOR', 'CREATOR', 'PERSONAL'].includes(value) ? value : null;
}

function cleanError(data) {
  const source = data && typeof data === 'object' && data.error &&
    typeof data.error === 'object' ? data.error : data;
  const rawType = source?.type ?? source?.error_type;
  const fbtraceId = source?.fbtrace_id ?? data?.fbtrace_id;
  return {
    kind: 'meta_error',
    code: Number.isInteger(source?.code) ? source.code : null,
    subcode: Number.isInteger(source?.error_subcode) ? source.error_subcode : null,
    type: typeof rawType === 'string' && /^[A-Za-z]{1,40}$/.test(rawType)
      ? rawType : null,
    is_transient: typeof source?.is_transient === 'boolean' ? source.is_transient : null,
    fbtrace_id: typeof fbtraceId === 'string' && /^[A-Za-z0-9_-]{1,80}$/.test(fbtraceId)
      ? fbtraceId : null,
    // Never include message, error_description, raw response, or request URL.
  };
}

function cleanHeaders(headers) {
  const result = {};
  for (const name of ['date', 'x-fb-trace-id', 'x-fb-request-id', 'x-fb-api-version', 'retry-after']) {
    const value = headers?.get?.(name);
    if (value && /^[A-Za-z0-9 ,:._+\/-]{1,120}$/.test(value)) result[name] = value;
  }
  // Usage headers can contain account identifiers. Capture their presence, never raw values.
  for (const name of ['x-business-use-case-usage', 'x-app-usage']) {
    if (headers?.has?.(name)) result[name] = '[PRESENT_REDACTED]';
  }
  return result;
}

function grantedScopes(data) {
  const raw = data?.permissions ?? data?.scope ?? data?.scopes;
  let values = null;
  if (typeof raw === 'string') values = raw.split(/[ ,]+/);
  else if (Array.isArray(raw) && raw.every(value => typeof value === 'string')) values = raw;
  else if (Array.isArray(raw) && raw.every(value =>
    value && typeof value.permission === 'string' && typeof value.status === 'string')) {
    values = raw.filter(value => value.status === 'granted').map(value => value.permission);
  }
  if (!values) return null;
  // Only the two requested scope names are retained, even if an existing grant has more.
  return SCOPES.filter(scope => values.includes(scope));
}

function stateIsValid(expected, createdAt, received, now = Date.now()) {
  return typeof expected === 'string' && expected.length > 0 &&
    typeof received === 'string' && /^[0-9a-f]{64}$/.test(received) &&
    received.length === expected.length &&
    now >= createdAt && now - createdAt <= STATE_LIFETIME_MS &&
    timingSafeEqual(Buffer.from(received), Buffer.from(expected));
}

function tokenMetadata(data, observedAt) {
  const expiresIn = Number.isFinite(data?.expires_in) && data.expires_in >= 0
    ? Number(data.expires_in) : null;
  return {
    token_returned: typeof data?.access_token === 'string' && data.access_token.length > 0,
    token_type: data?.token_type === 'bearer' || data?.token_type === 'Bearer'
      ? 'bearer' : null,
    expires_in_seconds: expiresIn,
    expires_at_derived: expiresIn === null ? null
      : new Date(Date.parse(observedAt) + expiresIn * 1000).toISOString(),
  };
}

async function prepareOutput() {
  await mkdir(OUT, { recursive: true, mode: 0o700 });
  await chmod(OUT, 0o700);
  await appendFile(EVIDENCE, '', { mode: 0o600 });
  await chmod(EVIDENCE, 0o600);
}

async function record(config, entry) {
  const line = {
    date: new Date().toISOString(),
    run_id: config.runId,
    api_version: config.apiVersion,
    account_type: entry.account_type ?? 'BUSINESS (test account; unverified)',
    login_mode: 'Instagram Login',
    endpoint: entry.endpoint,
    http_status: entry.http_status ?? null,
    sanitized_request: entry.sanitized_request,
    sanitized_response: entry.sanitized_response,
    relevant_headers: entry.relevant_headers ?? {},
    classification: entry.classification,
    notes: entry.notes,
  };
  await appendFile(EVIDENCE, `${JSON.stringify(line)}\n`, { mode: 0o600 });
}

async function metaRequest(url, options = {}) {
  try {
    const response = await fetch(url, {
      ...options,
      redirect: 'error',
      signal: AbortSignal.timeout(FETCH_TIMEOUT_MS),
    });
    let data;
    try { data = await response.json(); } catch { data = null; }
    return { status: response.status, headers: cleanHeaders(response.headers), data };
  } catch {
    // fetch errors can contain URLs, including token query parameters.
    return { status: null, headers: {}, data: null, networkError: true };
  }
}

function shortTokenResult(data) {
  if (Array.isArray(data?.data)) return data.data[0] ?? null;
  return data && typeof data === 'object' ? data : null;
}

async function saveLongToken(config, token, receivedAt) {
  const temporary = new URL(`./out/token-${randomBytes(8).toString('hex')}.tmp`, import.meta.url);
  await writeFile(temporary, JSON.stringify({
    token, received_at: receivedAt, app_id: config.appId, api_version: config.apiVersion,
  }), { mode: 0o600, flag: 'wx' });
  await rename(temporary, TOKEN_FILE);
  await chmod(TOKEN_FILE, 0o600);
}

async function readLongToken(config) {
  const parsed = JSON.parse(await readFile(TOKEN_FILE, 'utf8'));
  if (typeof parsed.token !== 'string' || !parsed.token ||
      !Number.isFinite(Date.parse(parsed.received_at)) ||
      parsed.app_id !== config.appId || parsed.api_version !== config.apiVersion) {
    throw new Error('Local token file is invalid');
  }
  return parsed;
}

async function getIdentity(config, token, context) {
  let observedType = null;
  for (const fields of ['id,user_id,username,account_type', 'id,username,account_type']) {
    const url = new URL(`https://graph.instagram.com/${config.apiVersion}/me`);
    url.searchParams.set('fields', fields);
    const result = await metaRequest(url, { headers: { Authorization: `Bearer ${token}` } });
    const identity = {
      id: cleanIdentifier(result.data?.id),
      user_id: cleanIdentifier(result.data?.user_id),
      username: cleanUsername(result.data?.username),
      account_type: cleanAccountType(result.data?.account_type),
    };
    const success = result.status === 200 && !result.data?.error;
    observedType = success ? identity.account_type : null;
    await record(config, {
      endpoint: `GET /${config.apiVersion}/me`,
      http_status: result.status,
      sanitized_request: { fields, access_token: '[REDACTED]' },
      sanitized_response: success ? identity : cleanError(result.data),
      relevant_headers: result.headers,
      account_type: identity.account_type ?? undefined,
      classification: !success ? 'INCONCLUSIVE'
        : identity.account_type !== 'BUSINESS' ? 'INCONCLUSIVE'
          : identity.id && identity.username &&
              (fields !== 'id,user_id,username,account_type' || identity.user_id)
            ? 'SUPPORTED' : 'LIMITED',
      notes: identity.account_type && identity.account_type !== 'BUSINESS'
        ? `${context}: test account mismatch; Creator or other type is not a platform rejection.`
        : `${context}: me.id and me.user_id are separate observations; no webhook ID equality assumed.`,
    });
    if (success || fields === 'id,username,account_type') break;
  }
  return observedType;
}

async function exchangeCode(config, code) {
  const form = new URLSearchParams({
    client_id: config.appId,
    client_secret: config.appSecret,
    grant_type: 'authorization_code',
    redirect_uri: config.redirectUri.toString(),
    code,
  });
  const result = await metaRequest('https://api.instagram.com/oauth/access_token', {
    method: 'POST',
    headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
    body: form,
  });
  const item = shortTokenResult(result.data);
  const observedAt = new Date().toISOString();
  const scopes = grantedScopes(item) ?? grantedScopes(result.data);
  const bothScopesGranted = scopes !== null && SCOPES.every(scope => scopes.includes(scope));
  const metadata = tokenMetadata(item, observedAt);
  await record(config, {
    endpoint: 'POST /oauth/access_token',
    http_status: result.status,
    sanitized_request: {
      client_id: '[REDACTED]', client_secret: '[REDACTED]',
      code: '[REDACTED]', redirect_uri: '[REDACTED]', grant_type: 'authorization_code',
    },
    sanitized_response: result.status === 200 ? {
      ...metadata,
      user_id: cleanIdentifier(item?.user_id),
      granted_scopes: scopes,
      both_requested_scopes_granted: bothScopesGranted,
      granted_scopes_source: scopes === null ? 'not_returned' : 'code_exchange_permissions',
    } : cleanError(result.data),
    relevant_headers: result.headers,
    classification: result.status === 200 && metadata.token_returned
      ? bothScopesGranted ? 'SUPPORTED' : 'LIMITED' : 'INCONCLUSIVE',
    notes: scopes === null
      ? 'Granted scopes were not present in the response; requested scopes are not proof of grant.'
      : 'Capture only explicit grant data returned by Meta; compare with requested scopes.',
  });
  return result.status === 200 && metadata.token_returned ? item.access_token : null;
}

async function exchangeLongToken(config, shortToken) {
  const url = new URL('https://graph.instagram.com/access_token');
  url.searchParams.set('grant_type', 'ig_exchange_token');
  url.searchParams.set('client_secret', config.appSecret);
  url.searchParams.set('access_token', shortToken);
  const result = await metaRequest(url);
  const observedAt = new Date().toISOString();
  const metadata = tokenMetadata(result.data, observedAt);
  await record(config, {
    endpoint: 'GET /access_token',
    http_status: result.status,
    sanitized_request: {
      grant_type: 'ig_exchange_token', client_secret: '[REDACTED]', access_token: '[REDACTED]',
    },
    sanitized_response: result.status === 200 ? metadata : cleanError(result.data),
    relevant_headers: result.headers,
    classification: result.status === 200 && metadata.token_returned
      ? metadata.expires_in_seconds === null ? 'LIMITED' : 'SUPPORTED' : 'INCONCLUSIVE',
    notes: 'Unversioned token endpoint; API version is the test app version recorded above.',
  });
  if (result.status === 200 && metadata.token_returned) {
    await saveLongToken(config, result.data.access_token, observedAt);
    return true;
  }
  return false;
}

function respond(res, status, body) {
  res.writeHead(status, {
    'Content-Type': 'text/plain; charset=utf-8',
    'Cache-Control': 'no-store',
    'Referrer-Policy': 'no-referrer',
    'X-Content-Type-Options': 'nosniff',
  });
  res.end(body);
}

async function serve(config) {
  let activeState = null;
  let stateCreatedAt = 0;
  const server = createServer((req, res) => {
    const handle = async () => {
      // The raw request URL can contain an authorization code. Never print it.
      const url = new URL(req.url, 'http://127.0.0.1');
      if (req.method !== 'GET') return respond(res, 405, 'Method not allowed');
      if (url.pathname === '/') {
        return respond(res, 200, 'Instagram Auth & Identity spike. Visit /start for the single Business test account.');
      }
      if (url.pathname === '/start') {
        activeState = randomBytes(32).toString('hex');
        stateCreatedAt = Date.now();
        const authorize = new URL('https://www.instagram.com/oauth/authorize');
        authorize.searchParams.set('client_id', config.appId);
        authorize.searchParams.set('redirect_uri', config.redirectUri.toString());
        authorize.searchParams.set('response_type', 'code');
        authorize.searchParams.set('scope', SCOPES.join(','));
        authorize.searchParams.set('state', activeState);
        authorize.searchParams.set('force_reauth', 'true');
        await record(config, {
          endpoint: 'GET /oauth/authorize', http_status: null,
          sanitized_request: {
            client_id: '[REDACTED]', redirect_uri: '[REDACTED]',
            response_type: 'code', scope: SCOPES, state: '[REDACTED]', force_reauth: true,
          },
          sanitized_response: { local_redirect_issued: true, remote_http_status_observed: false },
          classification: 'INCONCLUSIVE',
          notes: 'Browser-owned Meta authorization request; callback records the observed result.',
        });
        res.writeHead(302, {
          Location: authorize.toString(),
          'Cache-Control': 'no-store',
          'Referrer-Policy': 'no-referrer',
        });
        return res.end();
      }
      if (url.pathname !== '/callback') return respond(res, 404, 'Not found');
      const receivedState = url.searchParams.get('state') ?? '';
      const isValid = stateIsValid(activeState, stateCreatedAt, receivedState);
      if (!isValid) {
        await record(config, {
          endpoint: 'GET /callback', http_status: 400,
          sanitized_request: { state: '[REDACTED]', code_present: url.searchParams.has('code') },
          sanitized_response: { state_valid: false, error: 'state_rejected' },
          classification: 'SUPPORTED',
          notes: 'Harness rejected this invalid state before code exchange; the exact failure case is not inferred.',
        });
        return respond(res, 400, 'Invalid or expired state. Start a new flow.');
      }
      activeState = null; // one use, including denial
      const hasOAuthError = url.searchParams.has('error') || url.searchParams.has('error_reason');
      if (hasOAuthError) {
        const denied = url.searchParams.get('error') === 'access_denied' ||
          url.searchParams.get('error_reason') === 'user_denied';
        await record(config, {
          endpoint: 'GET /callback', http_status: 200,
          sanitized_request: { state: '[REDACTED]', error_present: true },
          sanitized_response: { state_valid: true, oauth_denied: denied,
            error: denied ? 'authorization_denied' : 'oauth_error' },
          classification: denied ? 'SUPPORTED' : 'INCONCLUSIVE',
          notes: 'Meta redirected with an OAuth error; raw error text was discarded.',
        });
        return respond(res, 200, 'Authorization result recorded with sanitized error.');
      }
      const rawCode = url.searchParams.get('code');
      const code = rawCode ? rawCode.replace(/#.*$/, '') : null;
      if (!code) {
        await record(config, {
          endpoint: 'GET /callback', http_status: 400,
          sanitized_request: { state: '[REDACTED]', code_present: false },
          sanitized_response: { state_valid: true, error: 'code_missing' },
          classification: 'INCONCLUSIVE',
          notes: 'Valid state, but no approval code or denial indicator was returned.',
        });
        return respond(res, 400, 'No authorization result received.');
      }
      await record(config, {
        endpoint: 'GET /callback', http_status: 200,
        sanitized_request: { state: '[REDACTED]', code: '[REDACTED]' },
        sanitized_response: { state_valid: true, oauth_approved: true, code_present: true },
        classification: 'SUPPORTED',
        notes: 'Approval inferred from valid-state code callback; code is held in memory only.',
      });
      const shortToken = await exchangeCode(config, code);
      if (!shortToken) return respond(res, 200, 'Approval captured; code exchange failed. See sanitized evidence.');
      const accountType = await getIdentity(config, shortToken, 'short-lived token');
      if (accountType !== 'BUSINESS') {
        return respond(res, 200, 'Identity recorded. Only a Business test account may continue.');
      }
      const longTokenSaved = await exchangeLongToken(config, shortToken);
      return respond(res, 200, longTokenSaved
        ? 'Auth and identity captured. Long-lived token stored in ignored local secret file.'
        : 'Auth and identity captured. Long-lived token exchange failed; see sanitized evidence.');
    };
    handle().catch(() => {
      if (!res.headersSent) respond(res, 500, 'Experiment error; no raw details logged.');
      else if (!res.writableEnded) res.end();
    });
  });
  server.on('error', () => process.stderr.write('Could not start local listener.\n'));
  server.listen(config.port, '127.0.0.1', () => {
    process.stdout.write(`Local spike ready: http://127.0.0.1:${config.port}/start\n`);
    process.stdout.write(`Test app API version: ${config.apiVersion}; requested scopes: ${SCOPES.join(', ')}\n`);
  });
}

async function refresh(config) {
  const saved = await readLongToken(config);
  const age = Date.now() - Date.parse(saved.received_at);
  if (age < REFRESH_MIN_AGE_MS) {
    await record(config, {
      endpoint: 'GET /refresh_access_token', http_status: null,
      sanitized_request: { grant_type: 'ig_refresh_token', access_token: '[REDACTED]' },
      sanitized_response: { attempted: false, reason: 'token_younger_than_24_hours' },
      classification: 'INCONCLUSIVE',
      notes: 'Refresh deferred until token age reaches 24 hours.',
    });
    process.stdout.write('Refresh deferred: token is younger than 24 hours.\n');
    return;
  }
  const url = new URL('https://graph.instagram.com/refresh_access_token');
  url.searchParams.set('grant_type', 'ig_refresh_token');
  url.searchParams.set('access_token', saved.token);
  const result = await metaRequest(url);
  const observedAt = new Date().toISOString();
  const metadata = tokenMetadata(result.data, observedAt);
  await record(config, {
    endpoint: 'GET /refresh_access_token', http_status: result.status,
    sanitized_request: { grant_type: 'ig_refresh_token', access_token: '[REDACTED]' },
    sanitized_response: result.status === 200 ? metadata : cleanError(result.data),
    relevant_headers: result.headers,
    classification: result.status === 200 && metadata.token_returned
      ? metadata.expires_in_seconds === null ? 'LIMITED' : 'SUPPORTED' : 'INCONCLUSIVE',
    notes: 'Refresh only attempted for a locally stored token at least 24 hours old.',
  });
  if (result.status === 200 && metadata.token_returned) {
    await saveLongToken(config, result.data.access_token, observedAt);
    await getIdentity(config, result.data.access_token, 'refreshed token');
    process.stdout.write('Refresh and identity check recorded.\n');
  } else {
    process.stdout.write('Refresh failed; sanitized evidence recorded.\n');
  }
}

async function main() {
  const mode = process.argv[2];
  if (!['serve', 'refresh'].includes(mode)) {
    throw new Error('Usage: node spikes/instagram-auth-identity/run.mjs serve|refresh');
  }
  const config = configuration(mode);
  await prepareOutput();
  if (mode === 'serve') await serve(config);
  else await refresh(config);
}

if (process.argv[1] && pathToFileURL(process.argv[1]).href === import.meta.url) {
  main().catch(() => {
    // Even malformed local secret files must not leak their contents through errors.
    process.stderr.write('Experiment could not start. Check required configuration and local secret files.\n');
    process.exitCode = 1;
  });
}

export { SCOPES, cleanError, cleanHeaders, configuration, grantedScopes, stateIsValid, tokenMetadata };
