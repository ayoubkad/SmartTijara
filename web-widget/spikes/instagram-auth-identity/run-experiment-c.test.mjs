import assert from 'node:assert/strict';
import { createHmac } from 'node:crypto';
import { once } from 'node:events';
import { test } from 'node:test';
import { createExperimentCReceiver } from './run-experiment-c.mjs';

// These strings exist only in synthetic local fixtures. They are not Meta IDs or credentials.
const FIXTURE_KEY = 'synthetic-local-signing-key';
const FIXTURE_VERIFY_TOKEN = 'synthetic-local-verification-token';
const MERCHANT_APP_ID = 'fixture_merchant_app_scoped';
const MERCHANT_PROFESSIONAL_ID = 'fixture_merchant_professional';
const CUSTOMER_ID = 'fixture_customer_igsid';
const MESSAGE_TEXT = 'synthetic c1 message';

function messagePayload({
  entryId = MERCHANT_PROFESSIONAL_ID,
  recipientId = MERCHANT_PROFESSIONAL_ID,
  senderId = CUSTOMER_ID,
  mid = 'fixture_mid_a',
  timestamp = 1_700_000_000_000,
  text = MESSAGE_TEXT,
} = {}) {
  return {
    object: 'instagram',
    entry: [{
      id: entryId,
      time: timestamp,
      messaging: [{
        sender: { id: senderId },
        recipient: { id: recipientId },
        timestamp,
        message: { mid, text },
      }],
    }],
  };
}

async function openReceiver(t) {
  const records = [];
  const { server, state } = createExperimentCReceiver({
    appSecret: FIXTURE_KEY,
    verifyToken: FIXTURE_VERIFY_TOKEN,
    apiVersion: 'v25.0',
    runId: 'synthetic-test-run',
    merchantAppScopedId: MERCHANT_APP_ID,
    merchantProfessionalId: MERCHANT_PROFESSIONAL_ID,
    record: async (entry) => { records.push(entry); },
  });
  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  t.after(async () => {
    await new Promise((resolve, reject) => {
      server.close((error) => error ? reject(error) : resolve());
    });
  });
  const address = server.address();
  assert.ok(address && typeof address === 'object');
  return { baseUrl: `http://127.0.0.1:${address.port}/instagram/webhook`, records, state };
}

async function postPayload(baseUrl, body, signatureMode = 'valid') {
  const headers = { 'content-type': 'application/json' };
  if (signatureMode !== 'absent') {
    const signedBody = signatureMode === 'invalid' ? `${body}tampered` : body;
    headers['x-hub-signature-256'] = `sha256=${createHmac('sha256', FIXTURE_KEY).update(signedBody).digest('hex')}`;
  }
  return fetch(baseUrl, { method: 'POST', headers, body });
}

function safePart(record) {
  return record?.sanitized_response ?? record ?? {};
}

function assertNoFixtureData(records) {
  const serialized = JSON.stringify(records);
  for (const value of [
    FIXTURE_KEY, FIXTURE_VERIFY_TOKEN, MERCHANT_APP_ID,
    MERCHANT_PROFESSIONAL_ID, CUSTOMER_ID, MESSAGE_TEXT,
    'fixture_mid_a', 'fixture_mid_b', 'fixture_mid_c',
  ]) {
    assert.equal(serialized.includes(value), false, `evidence leaked synthetic private value`);
  }
}

test('Meta verification handshake returns the challenge only for the matching token', async (t) => {
  const { baseUrl, records } = await openReceiver(t);
  const valid = new URL(baseUrl);
  valid.searchParams.set('hub.mode', 'subscribe');
  valid.searchParams.set('hub.verify_token', FIXTURE_VERIFY_TOKEN);
  valid.searchParams.set('hub.challenge', 'synthetic-challenge');
  const accepted = await fetch(valid);
  assert.equal(accepted.status, 200);
  assert.equal(await accepted.text(), 'synthetic-challenge');

  valid.searchParams.set('hub.verify_token', 'wrong-synthetic-token');
  const refused = await fetch(valid);
  assert.equal(refused.status, 403);
  assert.notEqual(await refused.text(), 'synthetic-challenge');

  valid.searchParams.set('hub.verify_token', FIXTURE_VERIFY_TOKEN);
  valid.searchParams.set('hub.mode', 'unsubscribe');
  const wrongMode = await fetch(valid);
  assert.equal(wrongMode.status, 403);
  assertNoFixtureData(records);
});

test('a signed C1 fixture records presence, aliases, and observed identity comparisons only', async (t) => {
  const { baseUrl, records } = await openReceiver(t);
  const response = await postPayload(baseUrl, JSON.stringify(messagePayload()));
  assert.equal(response.status, 200);

  const observation = records.map(safePart).find((value) => value.message_present === true);
  assert.ok(observation, 'signed inbound message should produce sanitized evidence');
  assert.equal(observation.entry_present, true);
  assert.equal(observation.entry_count, 1);
  assert.equal(observation.merchant_entry_id_present, true);
  assert.equal(observation.merchant_entry_id_alias, 'MERCHANT_ENTRY_A');
  assert.equal(observation.messaging_present, true);
  assert.equal(observation.sender_id_present, true);
  assert.equal(observation.sender_alias, 'CUSTOMER_IGSID_A');
  assert.equal(observation.recipient_id_present, true);
  assert.equal(observation.mid_present, true);
  assert.equal(observation.mid_alias, 'MESSAGE_A');
  assert.equal(observation.text_present, true);
  assert.equal(observation.text_length, MESSAGE_TEXT.length);
  assert.equal(observation.timestamp_present, true);
  assert.equal(observation.merchant_identity_comparison.webhook_entry_equals_me_user_id, true);
  assert.equal(observation.merchant_identity_comparison.webhook_entry_equals_me_id, false);
  assert.equal(observation.merchant_identity_comparison.recipient_equals_me_user_id, true);
  assert.equal(observation.merchant_identity_comparison.sender_equals_recipient, false);
  assertNoFixtureData(records);
});

test('identity comparisons report an observed mismatch without equating entry.id and user_id', async (t) => {
  const { baseUrl, records } = await openReceiver(t);
  const payload = messagePayload({ entryId: 'fixture_unmatched_entry', recipientId: MERCHANT_APP_ID });
  const response = await postPayload(baseUrl, JSON.stringify(payload));
  assert.equal(response.status, 200);
  const observation = records.map(safePart).find((value) => value.message_present === true);
  assert.ok(observation);
  assert.equal(observation.merchant_identity_comparison.webhook_entry_equals_me_user_id, false);
  assert.equal(observation.merchant_identity_comparison.webhook_entry_equals_me_id, false);
  assert.equal(observation.merchant_identity_comparison.recipient_equals_me_user_id, false);
  assert.equal(JSON.stringify(records).includes('fixture_unmatched_entry'), false);
  assertNoFixtureData(records);
});

test('duplicate payloads and duplicate mids are recognized by local in-memory observation', async (t) => {
  const { baseUrl, records } = await openReceiver(t);
  const first = JSON.stringify(messagePayload());
  const sameMidDifferentPayload = JSON.stringify(messagePayload({ text: 'second synthetic text' }));
  assert.equal((await postPayload(baseUrl, first)).status, 200);
  assert.equal((await postPayload(baseUrl, first)).status, 200);
  assert.equal((await postPayload(baseUrl, sameMidDifferentPayload)).status, 200);

  const observations = records.map(safePart).filter((value) => value.mid_present === true);
  assert.equal(observations.length, 3);
  assert.equal(observations[0].duplicate_detected, false);
  assert.equal(observations[1].duplicate_detected, true);
  assert.equal(observations[1].same_mid_detected, true);
  assert.equal(observations[2].same_mid_detected, true);
  assert.equal(JSON.stringify(records).includes('second synthetic text'), false);
  assertNoFixtureData(records);
});

test('two rapid messages with distinct mids are both retained without a duplicate flag', async (t) => {
  const { baseUrl, records } = await openReceiver(t);
  const first = JSON.stringify(messagePayload({ mid: 'fixture_mid_b', timestamp: 2_000 }));
  const second = JSON.stringify(messagePayload({ mid: 'fixture_mid_c', timestamp: 2_001 }));
  const responses = await Promise.all([
    postPayload(baseUrl, first),
    postPayload(baseUrl, second),
  ]);
  assert.deepEqual(responses.map((response) => response.status), [200, 200]);

  const observations = records.map(safePart).filter((value) => value.mid_present === true);
  assert.equal(observations.length, 2);
  assert.deepEqual(new Set(observations.map((value) => value.mid_alias)),
    new Set(['MESSAGE_A', 'MESSAGE_B']));
  assert.ok(observations.every((value) => value.duplicate_detected === false));
  assert.ok(observations.every((value) => value.same_mid_detected === false));
  assertNoFixtureData(records);
});

test('reverse-order synthetic deliveries are retained without a Meta ordering claim', async (t) => {
  const { baseUrl, records } = await openReceiver(t);
  const later = JSON.stringify(messagePayload({ mid: 'fixture_mid_b', timestamp: 2_000 }));
  const earlier = JSON.stringify(messagePayload({ mid: 'fixture_mid_c', timestamp: 1_000 }));
  assert.equal((await postPayload(baseUrl, later)).status, 200);
  assert.equal((await postPayload(baseUrl, earlier)).status, 200);

  const observations = records.map(safePart).filter((value) => value.mid_present === true);
  assert.equal(observations.length, 2);
  assert.equal(observations[0].reverse_order_detected, false);
  assert.equal(observations[1].reverse_order_detected, true);
  assert.equal(observations[0].mid_alias, 'MESSAGE_A');
  assert.equal(observations[1].mid_alias, 'MESSAGE_B');
  assertNoFixtureData(records);
});

test('signed Story reply preserves C5 context while evidence omits private values', async (t) => {
  const { baseUrl, records } = await openReceiver(t);
  const storyId = 'fixture_story_reply_id';
  const storyText = 'synthetic story reply';
  const storyUrl = 'https://invalid.example/fixture_story_url_marker';
  const storyMid = 'fixture_story_reply_mid';
  const payload = messagePayload({ mid: storyMid, text: storyText });
  payload.entry[0].messaging[0].message.reply_to = {
    story: { id: storyId, url: storyUrl, owner: { id: MERCHANT_PROFESSIONAL_ID } },
  };
  assert.equal((await postPayload(baseUrl, JSON.stringify(payload))).status, 200);

  const observation = records.map(safePart).find((value) => value.story_reply_detected === true);
  assert.ok(observation, 'signed Story reply should produce sanitized C5 evidence');
  assert.equal(observation.reply_to_present, true);
  assert.equal(observation.story_reference_present, true);
  assert.equal(observation.story_id_present, true);
  assert.equal(observation.story_alias, 'STORY_REPLY_A');
  assert.equal(observation.story_reference_url_present, true);
  assert.equal(observation.mid_present, true);
  assert.equal(observation.mid_alias, 'MESSAGE_A');
  assert.equal(observation.text_present, true);
  assert.equal(observation.sender_id_present, true);
  assert.equal(observation.story_reply_sender_equals_customer, true);
  assert.equal(observation.story_reply_entry_equals_me_user_id, true);
  assert.equal(observation.story_owner_equals_merchant, true);
  const serialized = JSON.stringify(records);
  for (const privateValue of [storyId, storyText, storyUrl, storyMid]) {
    assert.equal(serialized.includes(privateValue), false, 'Story reply evidence leaked a fixture value');
  }
  assertNoFixtureData(records);
});

test('C4 attachment and reaction fixtures retain only type and presence metadata', async (t) => {
  const { baseUrl, records } = await openReceiver(t);
  const attachmentReference = 'fixture_private_attachment_reference';
  const pdf = messagePayload();
  delete pdf.entry[0].messaging[0].message.text;
  pdf.entry[0].messaging[0].message.attachments = [{
    type: 'file', payload: { url: attachmentReference, mime_type: 'application/pdf' },
  }];
  assert.equal((await postPayload(baseUrl, JSON.stringify(pdf))).status, 200);
  const reaction = messagePayload({ mid: 'fixture_mid_b' });
  delete reaction.entry[0].messaging[0].message.text;
  reaction.entry[0].messaging[0].reaction = { reaction: 'synthetic_reaction_value' };
  assert.equal((await postPayload(baseUrl, JSON.stringify(reaction))).status, 200);
  const observations = records.map(safePart).filter(value => value.kind === 'C4');
  assert.equal(observations.length, 2);
  assert.equal(observations[0].attachment_types[0], 'file');
  assert.equal(observations[0].pdf_indicator_present, true);
  assert.equal(observations[0].media_reference_present, true);
  assert.equal(observations[1].reaction_present, true);
  assert.equal(JSON.stringify(records).includes(attachmentReference), false);
  assert.equal(JSON.stringify(records).includes('synthetic_reaction_value'), false);
  assertNoFixtureData(records);
});

test('missing or invalid signatures and signed malformed JSON are rejected', async (t) => {
  const { baseUrl, records } = await openReceiver(t);
  const body = JSON.stringify(messagePayload());
  assert.equal((await postPayload(baseUrl, body, 'absent')).status, 403);
  assert.equal((await postPayload(baseUrl, body, 'invalid')).status, 403);
  assert.equal((await postPayload(baseUrl, '{malformed', 'valid')).status, 400);
  const observations = records.map(safePart);
  assert.equal(observations.filter((value) => value.invalid_signature_rejected === true).length, 2);
  assert.ok(observations.some((value) => value.malformed_payload_rejected === true));
  assert.ok(observations.every((value) => value.processed === false));
  assert.equal(observations.some((value) => value.mid_present === true), false);
  assertNoFixtureData(records);
});

test('a signed unknown event is acknowledged and handled without raw payload logging', async (t) => {
  const { baseUrl, records } = await openReceiver(t);
  const body = JSON.stringify({ object: 'instagram', entry: [{ id: MERCHANT_PROFESSIONAL_ID, messaging: [{ unknown: 'synthetic unknown event' }] }] });
  assert.equal((await postPayload(baseUrl, body)).status, 200);
  const noMessaging = JSON.stringify({ object: 'instagram', entry: [{ id: MERCHANT_PROFESSIONAL_ID, changes: [{ field: 'synthetic_unknown' }] }] });
  assert.equal((await postPayload(baseUrl, noMessaging)).status, 200);
  assert.equal(records.map(safePart).filter((value) => value.unknown_event_safe_handling === true).length, 2);
  assert.equal(JSON.stringify(records).includes('synthetic unknown event'), false);
  assertNoFixtureData(records);
});
