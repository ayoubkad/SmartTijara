#!/usr/bin/env node
// Development-only Experiment C receiver. No production imports or raw webhook files.
import { createServer } from 'node:http';
import { createServer as createPortProbe } from 'node:net';
import { createHmac, randomBytes, timingSafeEqual } from 'node:crypto';
import { appendFile, chmod, mkdir, readFile } from 'node:fs/promises';
import { createInterface } from 'node:readline';
import { pathToFileURL } from 'node:url';
import { cleanError, cleanHeaders } from './run.mjs';

const OUT = new URL('./out/', import.meta.url);
const EVIDENCE = new URL('./out/evidence.local.jsonl', import.meta.url);
const TOKEN_FILE = new URL('./out/token.local.json', import.meta.url);
const CALLBACK_PATH = '/instagram/webhook';
const MAX_BODY_BYTES = 256 * 1024;
const FETCH_TIMEOUT_MS = 15_000;
const MAX_SEEN = 1000;
const REPLY_TEXT = 'SmartTijara test reply';

function required(env, name) {
  const value = env[name];
  if (typeof value !== 'string' || !value.trim()) throw new Error(`Missing ${name}`);
  return value.trim();
}

function configuration(env = process.env) {
  const apiVersion = required(env, 'IG_GRAPH_API_VERSION');
  if (!/^v\d+\.\d+$/.test(apiVersion)) throw new Error('Invalid IG_GRAPH_API_VERSION');
  const appId = required(env, 'IG_APP_ID');
  const appSecret = required(env, 'IG_APP_SECRET');
  const verifyToken = required(env, 'IG_WEBHOOK_VERIFY_TOKEN');
  const port = Number(env.IG_LISTEN_PORT || '8765');
  if (!Number.isInteger(port) || port < 1024 || port > 65535) {
    throw new Error('Invalid IG_LISTEN_PORT');
  }
  return { apiVersion, appId, appSecret, verifyToken, port,
    runId: randomBytes(8).toString('hex') };
}

function safeId(value) {
  if (typeof value === 'string' && value.length > 0 && value.length <= 512) return value;
  if (Number.isSafeInteger(value) && value >= 0) return String(value);
  return null;
}

function aliasSuffix(index) {
  let n = index + 1;
  let suffix = '';
  while (n > 0) {
    n--;
    suffix = String.fromCharCode(65 + n % 26) + suffix;
    n = Math.floor(n / 26);
  }
  return suffix;
}

function aliasFor(map, raw, prefix) {
  if (!raw) return null;
  if (!map.has(raw) && map.size < 100) map.set(raw, `${prefix}_${aliasSuffix(map.size)}`);
  return map.get(raw) ?? null;
}

function remember(set, value) {
  if (!value) return false;
  const duplicate = set.has(value);
  if (!duplicate) {
    if (set.size >= MAX_SEEN) set.delete(set.values().next().value);
    set.add(value);
  }
  return duplicate;
}

function safeEquals(a, b) {
  if (!a || !b) return null;
  return a === b;
}

function constantTimeTextEquals(a, b) {
  const left = Buffer.from(typeof a === 'string' ? a : '');
  const right = Buffer.from(typeof b === 'string' ? b : '');
  return left.length === right.length && timingSafeEqual(left, right);
}

function verifySignature(body, header, appSecret) {
  if (typeof header !== 'string' || !/^sha256=[0-9a-f]{64}$/.test(header)) return false;
  const supplied = Buffer.from(header.slice(7), 'hex');
  const expected = createHmac('sha256', appSecret).update(body).digest();
  return timingSafeEqual(supplied, expected);
}

function storyReference(event, message) {
  const replyTo = message?.reply_to ?? event?.reply_to;
  const story = replyTo && typeof replyTo === 'object' ? replyTo.story : null;
  const storyId = safeId(story && typeof story === 'object' ? story.id : null);
  const storyOwner = safeId(story && typeof story === 'object'
    ? (story.owner?.id ?? story.owner) : null);
  return {
    replyToPresent: Boolean(replyTo),
    storyPresent: Boolean(story),
    storyId,
    storyOwner,
    storyUrlPresent: Boolean(story && typeof story === 'object' &&
      (typeof story.url === 'string' || typeof story.media_url === 'string')),
  };
}

function classifyContent(event, message) {
  const attachments = Array.isArray(message?.attachments) ? message.attachments : [];
  const kinds = attachments.map(item => item?.type).filter(type =>
    ['image', 'video', 'audio', 'file', 'document', 'media', 'ig_post', 'story', 'share',
      'fallback'].includes(type));
  const reaction = event?.reaction ?? message?.reaction;
  const attachmentReference = item => Boolean(item?.payload?.url || item?.payload?.id);
  const shared = attachments.some(item => ['ig_post', 'share'].includes(item?.type) &&
    attachmentReference(item)) || Boolean(message?.share?.id || message?.share?.url);
  return {
    attachment_present: attachments.length > 0,
    attachment_count: attachments.length,
    attachment_types: [...new Set(kinds)],
    media_reference_present: attachments.some(attachmentReference),
    pdf_indicator_present: attachments.some(item => ['file', 'document'].includes(item?.type) &&
      (item?.mime_type === 'application/pdf' || item?.payload?.mime_type === 'application/pdf')),
    reaction_present: Boolean(reaction),
    shared_media_reference_present: shared,
  };
}

function makeState() {
  return {
    entries: new Map(), senders: new Map(), mids: new Map(), stories: new Map(),
    seenPayloads: new Set(), seenMids: new Set(), lastTimestamp: null,
    customerId: null, customerLastMessageAt: null, storyId: null,
    lastReplyRecipient: null, lastReplyApiSuccess: false,
  };
}

function analyzePayload(payload, state, merchantAppScopedId, merchantProfessionalId) {
  const entries = Array.isArray(payload?.entry) ? payload.entry : [];
  const instagramObject = payload?.object === 'instagram';
  const observations = [];
  for (const entry of entries) {
    const entryId = safeId(entry?.id);
    const entryAlias = aliasFor(state.entries, entryId, 'MERCHANT_ENTRY');
    const events = Array.isArray(entry?.messaging) ? entry.messaging : [];
    for (const event of events) {
      const message = event?.message && typeof event.message === 'object' ? event.message : null;
      const senderId = safeId(event?.sender?.id);
      const recipientId = safeId(event?.recipient?.id);
      const mid = safeId(message?.mid);
      const senderAlias = aliasFor(state.senders, senderId, 'CUSTOMER_IGSID');
      const midAlias = aliasFor(state.mids, mid, 'MESSAGE');
      const story = storyReference(event, message);
      const storyAlias = aliasFor(state.stories, story.storyId, 'STORY_REPLY');
      const content = classifyContent(event, message);
      const timestamp = Number.isFinite(event?.timestamp) ? event.timestamp : null;
      const outOfOrder = timestamp !== null && state.lastTimestamp !== null &&
        timestamp < state.lastTimestamp;
      if (timestamp !== null) state.lastTimestamp = Math.max(state.lastTimestamp ?? timestamp, timestamp);
      const sameMid = remember(state.seenMids, mid);
      const textPresent = typeof message?.text === 'string';
      const candidate = Boolean(instagramObject && entryId && senderId && mid && textPresent &&
        !message?.is_echo &&
        senderId !== merchantProfessionalId && senderId !== merchantAppScopedId);
      if (candidate && !state.customerId) {
        state.customerId = senderId;
        state.customerLastMessageAt = timestamp;
      }
      if (instagramObject && story.storyId && senderId === state.customerId) {
        state.storyId = story.storyId;
      }
      const kind = story.storyPresent ? 'C5' : content.attachment_present ||
        content.reaction_present || content.shared_media_reference_present ? 'C4' :
        message ? 'C1' : 'UNKNOWN';
      observations.push({
        kind,
        entry_present: true,
        entry_count: entries.length,
        object_is_instagram: instagramObject,
        merchant_entry_id_present: Boolean(entryId),
        merchant_entry_id_alias: entryAlias,
        messaging_present: true,
        sender_id_present: Boolean(senderId),
        sender_alias: senderAlias,
        recipient_id_present: Boolean(recipientId),
        recipient_alias: safeEquals(recipientId, merchantProfessionalId) === true
          ? 'MERCHANT_PROFESSIONAL_A' : recipientId ? 'RECIPIENT_OTHER_A' : null,
        message_present: Boolean(message),
        mid_present: Boolean(mid),
        mid_alias: midAlias,
        text_present: textPresent,
        text_length: textPresent ? [...message.text].length : null,
        timestamp_present: timestamp !== null,
        merchant_identity_comparison: {
          webhook_entry_equals_me_user_id: safeEquals(entryId, merchantProfessionalId),
          webhook_entry_equals_me_id: safeEquals(entryId, merchantAppScopedId),
          recipient_equals_me_user_id: safeEquals(recipientId, merchantProfessionalId),
          sender_equals_recipient: safeEquals(senderId, recipientId),
        },
        duplicate_detected: sameMid,
        same_mid_detected: sameMid,
        reverse_order_detected: outOfOrder,
        unknown_event_safe_handling: kind === 'UNKNOWN',
        customer_initiated_text_candidate: candidate,
        story_reply_detected: story.storyPresent,
        reply_to_present: story.replyToPresent,
        story_reference_present: story.storyPresent,
        story_id_present: Boolean(story.storyId),
        story_alias: storyAlias,
        story_reference_url_present: story.storyUrlPresent,
        story_owner_equals_merchant: safeEquals(story.storyOwner, merchantProfessionalId),
        story_reply_sender_equals_customer: safeEquals(senderId, state.customerId),
        story_reply_entry_equals_me_user_id: safeEquals(entryId, merchantProfessionalId),
        ...content,
      });
    }
  }
  return { observations, entryCount: entries.length };
}

async function readLimitedBody(req) {
  let length = 0;
  let tooLarge = false;
  const chunks = [];
  for await (const chunk of req) {
    length += chunk.length;
    if (length > MAX_BODY_BYTES) {
      tooLarge = true;
      continue;
    }
    chunks.push(chunk);
  }
  return tooLarge ? null : Buffer.concat(chunks);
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

function createExperimentCReceiver({ appSecret, verifyToken, apiVersion, runId,
  merchantAppScopedId = null, merchantProfessionalId = null, record = async () => {} }) {
  const state = makeState();
  const server = createServer((req, res) => {
    const handle = async () => {
      // Never log req.url: webhook query strings can contain verification material.
      const url = new URL(req.url, 'http://127.0.0.1');
      if (url.pathname === '/health' && req.method === 'GET') {
        return respond(res, 200, 'Experiment C receiver ready');
      }
      if (url.pathname !== CALLBACK_PATH) return respond(res, 404, 'Not found');
      if (req.method === 'GET') {
        const valid = url.searchParams.get('hub.mode') === 'subscribe' &&
          constantTimeTextEquals(url.searchParams.get('hub.verify_token'), verifyToken) &&
          typeof url.searchParams.get('hub.challenge') === 'string';
        await record({
          endpoint: `GET ${CALLBACK_PATH}`, http_status: valid ? 200 : 403,
          sanitized_request: { mode_is_subscribe: url.searchParams.get('hub.mode') === 'subscribe',
            verify_token_present: url.searchParams.has('hub.verify_token'),
            challenge_present: url.searchParams.has('hub.challenge') },
          sanitized_response: { verification_passed: valid },
          relevant_headers: {}, classification: valid ? 'SUPPORTED' : 'INCONCLUSIVE',
          notes: 'Development webhook verification handshake; no token or challenge value retained.',
        });
        return respond(res, valid ? 200 : 403,
          valid ? url.searchParams.get('hub.challenge') : 'Verification failed');
      }
      if (req.method !== 'POST') return respond(res, 405, 'Method not allowed');
      const signatureHeader = req.headers['x-hub-signature-256'];
      const signaturePresent = typeof signatureHeader === 'string';
      const body = await readLimitedBody(req);
      if (body === null) {
        await record({ endpoint: `POST ${CALLBACK_PATH}`, http_status: 413,
          sanitized_request: { signature_header_present: signaturePresent },
          sanitized_response: { processed: false, body_too_large: true },
          relevant_headers: {}, classification: 'SUPPORTED',
          notes: 'Development receiver rejected an oversized payload.' });
        return respond(res, 413, 'Payload too large');
      }
      const signatureValid = verifySignature(body, signatureHeader, appSecret);
      if (!signatureValid) {
        await record({ endpoint: `POST ${CALLBACK_PATH}`, http_status: 403,
          sanitized_request: { signature_header_present: signaturePresent },
          sanitized_response: { signature_valid: false, processed: false,
            invalid_signature_rejected: true },
          relevant_headers: {}, classification: 'SUPPORTED',
          notes: 'Local receiver rejected a missing or invalid signature before parsing.' });
        return respond(res, 403, 'Signature rejected');
      }
      let payload;
      try { payload = JSON.parse(body.toString('utf8')); } catch { payload = null; }
      if (!payload || typeof payload !== 'object' || Array.isArray(payload)) {
        await record({ endpoint: `POST ${CALLBACK_PATH}`, http_status: 400,
          sanitized_request: { signature_header_present: true, signature_valid: true },
          sanitized_response: { malformed_payload_rejected: true, processed: false },
          relevant_headers: {}, classification: 'SUPPORTED',
          notes: 'Local receiver rejected signed malformed JSON or non-object payload.' });
        return respond(res, 400, 'Malformed payload');
      }
      const digest = createHmac('sha256', appSecret).update(body).digest('hex');
      const duplicatePayload = remember(state.seenPayloads, digest);
      const analyzed = analyzePayload(payload, state, merchantAppScopedId, merchantProfessionalId);
      if (analyzed.observations.length === 0) {
        await record({ endpoint: `POST ${CALLBACK_PATH}`, http_status: 200,
          sanitized_request: { signature_header_present: true, signature_valid: true },
          sanitized_response: { entry_present: analyzed.entryCount > 0,
            entry_count: analyzed.entryCount, messaging_present: false,
            duplicate_detected: duplicatePayload, unknown_event_safe_handling: true },
          relevant_headers: {}, classification: 'INCONCLUSIVE',
          notes: 'Signed event shape had no recognized messaging event; raw body discarded.' });
      }
      for (const observation of analyzed.observations) {
        await record({ endpoint: `POST ${CALLBACK_PATH}`, http_status: 200,
          sanitized_request: { signature_header_present: true, signature_valid: true,
            event_kind: observation.kind },
          sanitized_response: { ...observation, duplicate_detected:
            duplicatePayload || observation.duplicate_detected },
          relevant_headers: {},
          classification: observation.object_is_instagram && observation.kind === 'C1' &&
            observation.customer_initiated_text_candidate ? 'SUPPORTED' :
            observation.object_is_instagram && observation.kind === 'C5' &&
              observation.story_reply_detected ? 'SUPPORTED' :
              observation.object_is_instagram && observation.kind === 'C4' ? 'SUPPORTED' :
                'INCONCLUSIVE',
          notes: observation.kind === 'C5'
            ? 'Signed Story reply structure observed; known-ID lookup is separate.'
            : observation.kind === 'C4'
              ? 'Signed additional message shape observed; type-specific fields only.'
              : observation.kind === 'UNKNOWN'
                ? 'Signed unknown messaging shape acknowledged without processing private content.'
                : 'Signed development webhook observed; local identity comparisons are per run.' });
      }
      return respond(res, 200, 'OK');
    };
    handle().catch(() => {
      if (!res.headersSent) respond(res, 500, 'Experiment error');
      else if (!res.writableEnded) res.end();
    });
  });
  server.requestTimeout = 10_000;
  return { server, state };
}

async function prepareOutput() {
  await mkdir(OUT, { recursive: true, mode: 0o700 });
  await chmod(OUT, 0o700);
  await appendFile(EVIDENCE, '', { mode: 0o600 });
  await chmod(EVIDENCE, 0o600);
}

async function requireFreePort(port) {
  const probe = createPortProbe();
  await new Promise((resolve, reject) => {
    probe.once('error', reject);
    probe.listen(port, '127.0.0.1', () => {
      probe.off('error', reject);
      resolve();
    });
  });
  await new Promise(resolve => probe.close(resolve));
}

function recorder(config) {
  return async entry => {
    const line = {
      date: new Date().toISOString(), run_id: config.runId,
      api_version: config.apiVersion, account_type: 'BUSINESS',
      login_mode: 'Instagram Login', endpoint: entry.endpoint,
      http_status: entry.http_status ?? null,
      sanitized_request: entry.sanitized_request,
      sanitized_response: entry.sanitized_response,
      relevant_headers: entry.relevant_headers ?? {},
      classification: entry.classification, notes: entry.notes,
    };
    await appendFile(EVIDENCE, `${JSON.stringify(line)}\n`, { mode: 0o600 });
  };
}

async function graphRequest(url, token, options = {}) {
  try {
    const response = await fetch(url, {
      ...options,
      headers: { ...options.headers, Authorization: `Bearer ${token}` },
      redirect: 'error', signal: AbortSignal.timeout(FETCH_TIMEOUT_MS),
    });
    let data;
    try { data = await response.json(); } catch { data = null; }
    return { status: response.status, headers: cleanHeaders(response.headers), data };
  } catch {
    return { status: null, headers: {}, data: null };
  }
}

async function loadToken(config) {
  const saved = JSON.parse(await readFile(TOKEN_FILE, 'utf8'));
  if (!saved || typeof saved.token !== 'string' || !saved.token ||
      saved.api_version !== config.apiVersion || saved.app_id !== config.appId ||
      !Number.isFinite(Date.parse(saved.received_at))) {
    throw new Error('Invalid local token metadata');
  }
  return saved.token;
}

async function merchantPreflight(config, token, record) {
  const fields = 'id,user_id,account_type';
  const url = new URL(`https://graph.instagram.com/${config.apiVersion}/me`);
  url.searchParams.set('fields', fields);
  const result = await graphRequest(url, token);
  const appScopedId = safeId(result.data?.id);
  const professionalId = safeId(result.data?.user_id);
  const business = result.status === 200 && result.data?.account_type === 'BUSINESS';
  await record({ endpoint: `GET /${config.apiVersion}/me`, http_status: result.status,
    sanitized_request: { fields, access_token: 'REDACTED' },
    sanitized_response: business ? {
      me_id_present: Boolean(appScopedId), me_user_id_present: Boolean(professionalId),
      me_id_equals_me_user_id: safeEquals(appScopedId, professionalId),
      account_type: 'BUSINESS',
    } : cleanError(result.data),
    relevant_headers: result.headers,
    classification: business && appScopedId && professionalId ? 'SUPPORTED' : 'INCONCLUSIVE',
    notes: 'Experiment C merchant preflight; IDs retained only in process memory.' });
  if (!business || !appScopedId || !professionalId) throw new Error('Merchant preflight failed');
  return { appScopedId, professionalId };
}

async function subscribeMessages(config, token, merchant, record) {
  const url = `https://graph.instagram.com/${config.apiVersion}/${encodeURIComponent(merchant.professionalId)}/subscribed_apps`;
  const form = new URLSearchParams({ subscribed_fields: 'messages', access_token: token });
  const result = await graphRequest(url, token, {
    method: 'POST', headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
    body: form,
  });
  const success = result.status === 200 && result.data?.success === true;
  await record({ endpoint: `POST /${config.apiVersion}/MERCHANT_PROFESSIONAL_A/subscribed_apps`,
    http_status: result.status,
    sanitized_request: { subscribed_fields: ['messages'], access_token: 'REDACTED' },
    sanitized_response: success ? { success: true } : cleanError(result.data),
    relevant_headers: result.headers,
    classification: success ? 'SUPPORTED' : 'INCONCLUSIVE',
    notes: 'Development Business-account webhook subscription; run after Dashboard callback verification.' });
  process.stdout.write(`Messaging subscription HTTP ${result.status ?? 'unavailable'}; sanitized evidence recorded.\n`);
}

async function customerProfile(config, token, state, record) {
  if (!state.customerId) return process.stdout.write('C2 awaits a signed customer-initiated DM.\n');
  const fields = 'name,username,profile_pic';
  const url = new URL(`https://graph.instagram.com/${config.apiVersion}/${encodeURIComponent(state.customerId)}`);
  url.searchParams.set('fields', fields);
  const result = await graphRequest(url, token);
  const success = result.status === 200 && !result.data?.error;
  await record({ endpoint: `GET /${config.apiVersion}/CUSTOMER_IGSID_A`, http_status: result.status,
    sanitized_request: { customer_alias: 'CUSTOMER_IGSID_A', fields },
    sanitized_response: success ? {
      name_present: result.data?.name != null,
      username_present: result.data?.username != null,
      profile_pic_present: result.data?.profile_pic != null,
    } : cleanError(result.data),
    relevant_headers: result.headers,
    classification: success ? 'SUPPORTED' : 'INCONCLUSIVE',
    notes: 'Customer-initiated test account only; profile values and picture URL discarded.' });
  process.stdout.write(`C2 profile HTTP ${result.status ?? 'unavailable'}; sanitized evidence recorded.\n`);
}

async function sendReply(config, token, merchant, state, record) {
  if (!state.customerId || !state.customerLastMessageAt) {
    return process.stdout.write('C3 awaits a signed customer-initiated DM.\n');
  }
  if (Date.now() - state.customerLastMessageAt >= 24 * 60 * 60_000) {
    return process.stdout.write('C3 normal response window elapsed; no send attempted.\n');
  }
  if (state.customerLastMessageAt > Date.now() + 5 * 60_000) {
    return process.stdout.write('C3 customer event timestamp is implausible; no send attempted.\n');
  }
  const url = `https://graph.instagram.com/${config.apiVersion}/${encodeURIComponent(merchant.professionalId)}/messages`;
  const result = await graphRequest(url, token, {
    method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ recipient: { id: state.customerId }, message: { text: REPLY_TEXT } }),
  });
  const success = result.status === 200 && !result.data?.error;
  const returnedRecipient = safeId(result.data?.recipient_id);
  const returnedMid = safeId(result.data?.message_id);
  state.lastReplyRecipient = state.customerId;
  state.lastReplyApiSuccess = success && Boolean(returnedMid) &&
    returnedRecipient === state.customerId;
  await record({ endpoint: `POST /${config.apiVersion}/MERCHANT_PROFESSIONAL_A/messages`,
    http_status: result.status,
    sanitized_request: { recipient_alias: 'CUSTOMER_IGSID_A', synthetic_text: true,
      text_length: REPLY_TEXT.length },
    sanitized_response: success ? {
      recipient_id_present: Boolean(returnedRecipient), message_id_present: Boolean(returnedMid),
      returned_recipient_equals_customer: safeEquals(returnedRecipient, state.customerId),
      client_delivery_observed: null,
    } : cleanError(result.data),
    relevant_headers: result.headers,
    classification: success && returnedRecipient === state.customerId && returnedMid ? 'SUPPORTED' :
      success ? 'LIMITED' : 'INCONCLUSIVE',
    notes: 'Harmless test reply within local 24-hour guard; client delivery requires separate observation.' });
  process.stdout.write(`C3 API HTTP ${result.status ?? 'unavailable'}; confirm delivery on the test customer account.\n`);
}

async function recordDelivery(state, record, observed) {
  if (!state.lastReplyRecipient || !state.lastReplyApiSuccess) {
    return process.stdout.write('No successful C3 API reply awaits delivery confirmation.\n');
  }
  await record({ endpoint: 'LOCAL customer-client delivery check', http_status: null,
    sanitized_request: { customer_alias: 'CUSTOMER_IGSID_A' },
    sanitized_response: { client_delivery_observed: observed }, relevant_headers: {},
    classification: observed ? 'SUPPORTED' : 'LIMITED',
    notes: 'Human observation on controlled test customer account; distinct from API acceptance.' });
  process.stdout.write('C3 customer-client observation recorded.\n');
}

async function safeCdnProbe(rawUrl) {
  try {
    const url = new URL(rawUrl);
    if (url.protocol !== 'https:' || !/(^|\.)(?:fbcdn\.net|cdninstagram\.com)$/.test(url.hostname)) {
      return { attempted: false, success: null, http_status: null };
    }
    const response = await fetch(url, { method: 'GET', headers: { Range: 'bytes=0-0' },
      redirect: 'error', signal: AbortSignal.timeout(FETCH_TIMEOUT_MS) });
    await response.body?.cancel();
    return { attempted: true, success: response.ok, http_status: response.status };
  } catch {
    return { attempted: true, success: false, http_status: null };
  }
}

async function storyLookup(config, token, state, record) {
  if (!state.storyId) return process.stdout.write('C5 awaits a signed Story reply with a Story ID.\n');
  const fields = 'id,media_type,media_url,thumbnail_url,timestamp,owner';
  const url = new URL(`https://graph.instagram.com/${config.apiVersion}/${encodeURIComponent(state.storyId)}`);
  url.searchParams.set('fields', fields);
  const result = await graphRequest(url, token);
  const success = result.status === 200 && !result.data?.error;
  const mediaUrl = typeof result.data?.media_url === 'string' ? result.data.media_url : null;
  const probe = success && mediaUrl ? await safeCdnProbe(mediaUrl) :
    { attempted: false, success: null, http_status: null };
  await record({ endpoint: `GET /${config.apiVersion}/STORY_REPLY_A`, http_status: result.status,
    sanitized_request: { story_alias: 'STORY_REPLY_A', fields },
    sanitized_response: success ? {
      id_present: Boolean(result.data?.id),
      media_type: ['IMAGE', 'VIDEO'].includes(result.data?.media_type)
        ? result.data.media_type : null,
      media_url_present: Boolean(mediaUrl), timestamp_present: Boolean(result.data?.timestamp),
      owner_present: Boolean(result.data?.owner), media_fetch: probe,
    } : cleanError(result.data),
    relevant_headers: result.headers,
    classification: success ? 'SUPPORTED' : 'INCONCLUSIVE',
    notes: 'Story ID came from signed reply event; same Instagram Login token; CDN probe fetches at most one byte range.' });
  process.stdout.write(`C5 known-Story lookup HTTP ${result.status ?? 'unavailable'}; sanitized evidence recorded.\n`);
}

async function serve() {
  const config = configuration();
  await requireFreePort(config.port);
  await prepareOutput();
  const record = recorder(config);
  const token = await loadToken(config);
  const merchant = await merchantPreflight(config, token, record);
  const { server, state } = createExperimentCReceiver({
    appSecret: config.appSecret, verifyToken: config.verifyToken,
    apiVersion: config.apiVersion, runId: config.runId,
    merchantAppScopedId: merchant.appScopedId,
    merchantProfessionalId: merchant.professionalId, record,
  });
  await new Promise((resolve, reject) => {
    server.once('error', reject);
    server.listen(config.port, '127.0.0.1', () => {
      server.off('error', reject);
      resolve();
    });
  });
  process.stdout.write(`Experiment C receiver ready on localhost port ${config.port}, path ${CALLBACK_PATH}.\n`);
  process.stdout.write(`API version ${config.apiVersion}; run ID ${config.runId}.\n`);
  process.stdout.write('Commands: subscribe, profile, reply, story, delivered-yes, delivered-no, status, quit.\n');
  const cli = createInterface({ input: process.stdin, output: process.stdout, terminal: process.stdin.isTTY });
  for await (const line of cli) {
    const command = line.trim();
    try {
      if (command === 'subscribe') await subscribeMessages(config, token, merchant, record);
      else if (command === 'profile') await customerProfile(config, token, state, record);
      else if (command === 'reply') await sendReply(config, token, merchant, state, record);
      else if (command === 'story') await storyLookup(config, token, state, record);
      else if (command === 'delivered-yes') await recordDelivery(state, record, true);
      else if (command === 'delivered-no') await recordDelivery(state, record, false);
      else if (command === 'status') process.stdout.write(
        `C1 customer observed=${Boolean(state.customerId)}; C5 Story ID observed=${Boolean(state.storyId)}.\n`);
      else if (command === 'quit') { server.close(); break; }
      else if (command) process.stdout.write('Unknown command.\n');
    } catch {
      process.stderr.write('Experiment C command failed; raw details suppressed.\n');
    }
  }
}

if (process.argv[1] && pathToFileURL(process.argv[1]).href === import.meta.url) {
  if (process.argv[2] !== 'serve') {
    process.stderr.write('Usage: node run-experiment-c.mjs serve\n');
    process.exitCode = 1;
  } else {
    serve().catch(() => {
      process.stderr.write('Experiment C could not start. Check local configuration and token file.\n');
      process.exitCode = 1;
    });
  }
}

export { configuration, createExperimentCReceiver, verifySignature, analyzePayload };
