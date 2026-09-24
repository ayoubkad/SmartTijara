# Evidence log — Phase 7.0 experiments A–D

## Current status

Live A1 core results and two successive B observations are recorded below. The latest B results were supplied for this **docs-only update**; no Meta call was rerun here. The first B pass returned empty arrays, then a later pass returned two media items and two active Stories. OAuth denial, A2 refresh, B5 licensed audio, B6 lifecycle, C, and D remain open. The auth spike writes sanitized local call records to its ignored `out/evidence.local.jsonl`; copy only reviewed summaries here. Do not copy raw tokens, app secret, authorization code, raw callback URL, Authorization header, full customer identifiers, full CDN URLs, raw private messages, or customer/private data.

## Preparation record

```yaml
date: 2026-09-23
run_id: none — preparation only
api_version: UNSET — read current version from the Meta test app before running
account_type: BUSINESS — intended single test account, not yet verified
login_mode: Instagram Login
endpoint: none — preparation only
http_status: null
sanitized_request: {requested_scopes: [instagram_business_basic, instagram_business_manage_messages]}
sanitized_response: {live_test_performed: false}
relevant_headers: {}
classification: INCONCLUSIVE
notes: No app/account configuration in repository; no remote endpoint was called.
```

## Local callback verification (not Meta evidence)

The spike was copied to a temporary directory and started with **dummy** app values and `v99.0` solely to test its loopback callback. No Meta endpoint was contacted. The missing-state request returned HTTP 400; the local evidence contained no code, secret, or token value. This supports the local rejection path only and does not change the live A1 classification.

```yaml
date: 2026-09-23T12:17:37.548Z
run_id: 985a88d4facffe84
api_version: v99.0 — dummy local configuration, NOT the Meta test app version
account_type: BUSINESS — intended, unverified; no account contacted
login_mode: Instagram Login — local callback only
endpoint: GET /callback
http_status: 400
sanitized_request: {state: REDACTED, code_present: false}
sanitized_response: {state_valid: false, error: state_rejected}
relevant_headers: {}
classification: SUPPORTED
notes: Only the local missing-state rejection was observed; no Meta API or OAuth result was tested.
```

## Live A1 observations (Verified)

```yaml
date: 2026-09-23T22:01:21.830Z
run_id: 12fc0b28b10794dd
api_version: v25.0
account_type: BUSINESS
login_mode: Instagram Login
endpoint: POST /oauth/access_token
http_status: 200
sanitized_request: {client_id: REDACTED, client_secret: REDACTED, grant_type: authorization_code, redirect_uri: REDACTED, code: REDACTED}
sanitized_response: {token_returned: true, granted_scopes: [instagram_business_basic, instagram_business_manage_messages], both_requested_scopes_granted: true, granted_scopes_source: code_exchange_permissions}
relevant_headers: {date: "Wed, 23 Sep 2026 22:01:21 GMT"}
classification: SUPPORTED
notes: Short-lived token returned; both requested V1 scopes explicitly granted.
```

```yaml
date: 2026-09-23T22:01:22.176Z
run_id: 12fc0b28b10794dd
api_version: v25.0
account_type: BUSINESS
login_mode: Instagram Login
endpoint: GET /v25.0/me?fields=id,user_id,username,account_type
http_status: 200
sanitized_request: {fields: "id,user_id,username,account_type", access_token: REDACTED}
sanitized_response: {id: "ME_APP_SCOPED_A", user_id: "IG_ACCOUNT_A", username: "TEST_USER_A", account_type: "BUSINESS"}
relevant_headers: {date: "Wed, 23 Sep 2026 22:01:22 GMT", x-fb-trace-id: "ERFb55VhAfG", x-fb-request-id: "AARUFjFvZcrpfLXaIzSX7IU", x-app-usage: "[PRESENT_REDACTED]"}
classification: SUPPORTED
notes: me.id and me.user_id are separate observations; account_type is BUSINESS.
```

```yaml
date: 2026-09-23T22:01:22.555Z
run_id: 12fc0b28b10794dd
api_version: v25.0
account_type: BUSINESS
login_mode: Instagram Login
endpoint: GET /access_token (ig_exchange_token)
http_status: 200
sanitized_request: {grant_type: ig_exchange_token, client_secret: REDACTED, access_token: REDACTED}
sanitized_response: {token_returned: true, token_type: bearer, expires_in_seconds: 5184000, expires_at_derived: "2026-11-22T22:01:22.555Z"}
relevant_headers: {date: "Wed, 23 Sep 2026 22:01:22 GMT", x-fb-trace-id: "Bz2qrYDGTum", x-fb-request-id: "A634YNICaU-zKLmFdDqzlLu", x-app-usage: "[PRESENT_REDACTED]"}
classification: SUPPORTED
notes: Unversioned long-lived exchange returned 60-day bearer token (5,184,000s).
```

## Earlier live B observations — empty test account

| Test | Endpoint / Subject | Observed Result | Classification | Notes |
| --- | --- | --- | --- | --- |
| B1 base `/media` | `GET /v25.0/IG_ACCOUNT_A/media` | HTTP 200, `data: []`, count: 0 | SUPPORTED | Discovery endpoint is accessible with Instagram Login token; empty media array on newly provisioned test account. |
| B2 known media | `GET /v25.0/MEDIA_ID` | Not called (no media in account) | INCONCLUSIVE | Blocked on presence of owned test posts. |
| B3 `/stories` on empty account | `GET /v25.0/IG_ACCOUNT_A/stories` | HTTP 200, `data: []`, count: 0 | INCONCLUSIVE | Endpoint is accessible with Instagram Login token (`documentation_gap: true`); classified INCONCLUSIVE because an active Story was not confirmed on the test account. |
| B4 known Story | `GET /v25.0/STORY_ID` | Not called (no Story IDs returned) | INCONCLUSIVE | Blocked on presence of active owned Story. |
| B5 audio case | Licensed vs original audio | Not called (no test media) | INCONCLUSIVE | Pending safe licensed-audio sample. |
| B6 lifecycle | Active, deleted, expired 24h | Not called (PENDING 24h) | INCONCLUSIVE | Pending time passage and Story availability. |

## Latest live B observations — active media and Stories

The following sanitized results were supplied on **2026-09-24**. The exact execution timestamps, run ID, B2/B4 Graph HTTP statuses, fetch HTTP statuses, and response headers were not included in the supplied summary. Those fields remain `null` or `not supplied`; they are not inferred from successful fetches. The summary combines each Graph retrieval and CDN fetch outcome; separate CDN request records were not supplied. The API version was `v25.0` on `graph.instagram.com`, using the **same long-lived Instagram Login token** granted `instagram_business_basic` and `instagram_business_manage_messages`. `instagram_business_basic` is the relevant media permission. No additional media, Story, Facebook Login, Page, or Facebook permissions were added. Aliases below are stable only within this reported run.

```yaml
- date: 2026-09-24 # report date; exact request time not supplied
  run_id: not_supplied_latest_B
  api_version: v25.0
  account_type: BUSINESS
  login_mode: Instagram Login
  endpoint: GET /v25.0/IG_ACCOUNT_A/media
  http_status: 200
  sanitized_request: {account: IG_ACCOUNT_A, access_token: REDACTED}
  sanitized_response: {media_count: 2}
  relevant_headers: {} # not supplied
  classification: SUPPORTED
  notes: B1 returned two owned media items; observed types are established by B2, not a claim about Reels or carousels.

- date: 2026-09-24 # report date; exact request time not supplied
  run_id: not_supplied_latest_B
  api_version: v25.0
  account_type: BUSINESS
  login_mode: Instagram Login
  endpoint: GET /v25.0/MEDIA_VIDEO_A
  http_status: null # Graph status not supplied
  sanitized_request: {media: MEDIA_VIDEO_A, access_token: REDACTED}
  sanitized_response: {media_type: VIDEO, media_url_present: true, media_fetch: true}
  relevant_headers: {} # not supplied
  classification: SUPPORTED
  notes: B2 known VIDEO retrieval and media fetch succeeded for this sample; Reel status and carousel behavior were not established.

- date: 2026-09-24 # report date; exact request time not supplied
  run_id: not_supplied_latest_B
  api_version: v25.0
  account_type: BUSINESS
  login_mode: Instagram Login
  endpoint: GET /v25.0/MEDIA_IMAGE_A
  http_status: null # Graph status not supplied
  sanitized_request: {media: MEDIA_IMAGE_A, access_token: REDACTED}
  sanitized_response: {media_type: IMAGE, media_url_present: true, media_fetch: true}
  relevant_headers: {} # not supplied
  classification: SUPPORTED
  notes: B2 known IMAGE retrieval and media fetch succeeded for this sample; no universal media URL claim.

- date: 2026-09-24 # report date; exact request time not supplied
  run_id: not_supplied_latest_B
  api_version: v25.0
  account_type: BUSINESS
  login_mode: Instagram Login
  endpoint: GET /v25.0/IG_ACCOUNT_A/stories
  http_status: 200
  sanitized_request: {account: IG_ACCOUNT_A, access_token: REDACTED}
  sanitized_response: {active_story_count: 2}
  relevant_headers: {} # not supplied
  classification: SUPPORTED
  documentation_gap: true
  notes: B3 enumerated two active Stories with the same long-lived Instagram Login token; no Facebook Login or Page token.

- date: 2026-09-24 # report date; exact request time not supplied
  run_id: not_supplied_latest_B
  api_version: v25.0
  account_type: BUSINESS
  login_mode: Instagram Login
  endpoint: GET /v25.0/STORY_VIDEO_A
  http_status: null # Graph status not supplied
  sanitized_request: {story: STORY_VIDEO_A, access_token: REDACTED}
  sanitized_response: {media_type: VIDEO, media_url_present: true, media_fetch: true}
  relevant_headers: {} # not supplied
  classification: SUPPORTED
  notes: B4 known VIDEO Story retrieval and media fetch succeeded for this active sample.

- date: 2026-09-24 # report date; exact request time not supplied
  run_id: not_supplied_latest_B
  api_version: v25.0
  account_type: BUSINESS
  login_mode: Instagram Login
  endpoint: GET /v25.0/STORY_IMAGE_A
  http_status: null # Graph status not supplied
  sanitized_request: {story: STORY_IMAGE_A, access_token: REDACTED}
  sanitized_response: {media_type: IMAGE, media_url_present: true, media_fetch: true}
  relevant_headers: {} # not supplied
  classification: SUPPORTED
  notes: B4 known IMAGE Story retrieval and media fetch succeeded for this active sample.

- date: 2026-09-24 # report date; no request was made
  run_id: not_supplied_latest_B
  api_version: v25.0
  account_type: BUSINESS
  login_mode: Instagram Login
  endpoint: B5 licensed/copyrighted audio comparison
  http_status: null
  sanitized_request: {safe_licensed_audio_sample_tested: false}
  sanitized_response: {tested: false}
  relevant_headers: {}
  classification: INCONCLUSIVE
  notes: No safe licensed/copyrighted-audio sample was tested.

- date: 2026-09-24 # report date; later lifecycle requests pending
  run_id: not_supplied_latest_B
  api_version: v25.0
  account_type: BUSINESS
  login_mode: Instagram Login
  endpoint: B6 Story lifecycle and expiry
  http_status: null
  sanitized_request: {elapsed_window: PENDING_24_HOURS}
  sanitized_response: {completed: false}
  relevant_headers: {}
  classification: INCONCLUSIVE
  notes: PENDING 24h lifecycle window; no media_url lifetime has been established.
```

## Local Experiment C receiver regression — synthetic fixtures only

The isolated `run-experiment-c.test.mjs` suite passed **10/10** local tests on 2026-09-24. It used synthetic IDs, text, App Secret, verify token, and Story reference. The receiver returned the local HTTP statuses below and retained only aliases/presence in test evidence. **No Meta webhook, customer DM, profile call, outbound reply, or Story reply was observed.** These `SUPPORTED` labels apply solely to development receiver behavior; the corresponding live C1–C5 capabilities remain `INCONCLUSIVE`.

```yaml
- date: 2026-09-24
  run_id: synthetic-test-run
  api_version: v25.0 # fixture configuration, not a new Meta result
  account_type: BUSINESS (synthetic fixture)
  login_mode: Instagram Login (synthetic fixture)
  endpoint: LOCAL GET /instagram/webhook
  http_status: 200
  sanitized_request: {case: matching_verification_token, challenge_present: true}
  sanitized_response: {verification_passed: true}
  relevant_headers: {}
  classification: SUPPORTED
  notes: Local GET handshake echoed a synthetic challenge; the wrong token and mode returned 403 without revealing the token.

- date: 2026-09-24
  run_id: synthetic-test-run
  api_version: v25.0
  account_type: BUSINESS (synthetic fixture)
  login_mode: Instagram Login (synthetic fixture)
  endpoint: LOCAL POST /instagram/webhook
  http_status: 200
  sanitized_request: {case: signed_text_fixture, signature_header_present: true}
  sanitized_response: {entry_present: true, sender_alias: CUSTOMER_IGSID_A, mid_alias: MESSAGE_A, text_present: true, identity_comparisons_recorded_as_booleans: true}
  relevant_headers: {}
  classification: SUPPORTED
  notes: Local C1-shaped fixture sanitized and compared synthetic merchant identities; this is not a live inbound DM.

- date: 2026-09-24
  run_id: synthetic-test-run
  api_version: v25.0
  account_type: BUSINESS (synthetic fixture)
  login_mode: Instagram Login (synthetic fixture)
  endpoint: LOCAL POST /instagram/webhook
  http_status: 200
  sanitized_request: {case: duplicate_body_and_mid, signature_header_present: true}
  sanitized_response: {duplicate_detected: true, same_mid_detected: true}
  relevant_headers: {}
  classification: SUPPORTED
  notes: Second synthetic delivery was acknowledged and recognized in memory; no production dedupe store or Meta retry behavior proven.

- date: 2026-09-24
  run_id: synthetic-test-run
  api_version: v25.0
  account_type: BUSINESS (synthetic fixture)
  login_mode: Instagram Login (synthetic fixture)
  endpoint: LOCAL POST /instagram/webhook
  http_status: 200
  sanitized_request: {case: two_rapid_distinct_mids, signature_header_present: true}
  sanitized_response: {both_retained: true, distinct_mid_aliases: true, duplicate_detected: false}
  relevant_headers: {}
  classification: SUPPORTED
  notes: Two rapid synthetic fixture requests were both retained; no Meta delivery order conclusion.

- date: 2026-09-24
  run_id: synthetic-test-run
  api_version: v25.0
  account_type: BUSINESS (synthetic fixture)
  login_mode: Instagram Login (synthetic fixture)
  endpoint: LOCAL POST /instagram/webhook
  http_status: 200
  sanitized_request: {case: reverse_timestamp_order, signature_header_present: true}
  sanitized_response: {both_retained: true, reverse_order_detected: true}
  relevant_headers: {}
  classification: SUPPORTED
  notes: Local reverse-order fixture was flagged; no Meta ordering guarantee inferred.

- date: 2026-09-24
  run_id: synthetic-test-run
  api_version: v25.0
  account_type: BUSINESS (synthetic fixture)
  login_mode: Instagram Login (synthetic fixture)
  endpoint: LOCAL POST /instagram/webhook
  http_status: 403
  sanitized_request: {case: missing_signature, signature_header_present: false}
  sanitized_response: {invalid_signature_rejected: true, processed: false}
  relevant_headers: {}
  classification: SUPPORTED
  notes: Local unsigned fixture rejected before JSON parsing.

- date: 2026-09-24
  run_id: synthetic-test-run
  api_version: v25.0
  account_type: BUSINESS (synthetic fixture)
  login_mode: Instagram Login (synthetic fixture)
  endpoint: LOCAL POST /instagram/webhook
  http_status: 403
  sanitized_request: {case: invalid_signature, signature_header_present: true}
  sanitized_response: {invalid_signature_rejected: true, processed: false}
  relevant_headers: {}
  classification: SUPPORTED
  notes: Local bad-signature fixture rejected before JSON parsing; signature value discarded.

- date: 2026-09-24
  run_id: synthetic-test-run
  api_version: v25.0
  account_type: BUSINESS (synthetic fixture)
  login_mode: Instagram Login (synthetic fixture)
  endpoint: LOCAL POST /instagram/webhook
  http_status: 400
  sanitized_request: {case: signed_malformed_json, signature_header_present: true}
  sanitized_response: {malformed_payload_rejected: true, processed: false}
  relevant_headers: {}
  classification: SUPPORTED
  notes: Local malformed fixture rejected after signature verification; raw bytes discarded.

- date: 2026-09-24
  run_id: synthetic-test-run
  api_version: v25.0
  account_type: BUSINESS (synthetic fixture)
  login_mode: Instagram Login (synthetic fixture)
  endpoint: LOCAL POST /instagram/webhook
  http_status: 200
  sanitized_request: {case: unknown_event_shape, signature_header_present: true}
  sanitized_response: {unknown_event_safe_handling: true, private_content_processed: false}
  relevant_headers: {}
  classification: SUPPORTED
  notes: Unknown synthetic messaging and entry shapes acknowledged without copying raw fields.

- date: 2026-09-24
  run_id: synthetic-test-run
  api_version: v25.0
  account_type: BUSINESS (synthetic fixture)
  login_mode: Instagram Login (synthetic fixture)
  endpoint: LOCAL POST /instagram/webhook
  http_status: 200
  sanitized_request: {case: synthetic_pdf_attachment, signature_header_present: true}
  sanitized_response: {attachment_type: file, pdf_indicator_present: true, media_reference_present: true, raw_reference_retained: false}
  relevant_headers: {}
  classification: SUPPORTED
  notes: Local PDF-shaped fixture retained only metadata; no live document result was observed.

- date: 2026-09-24
  run_id: synthetic-test-run
  api_version: v25.0
  account_type: BUSINESS (synthetic fixture)
  login_mode: Instagram Login (synthetic fixture)
  endpoint: LOCAL POST /instagram/webhook
  http_status: 200
  sanitized_request: {case: synthetic_reaction, signature_header_present: true}
  sanitized_response: {reaction_present: true, raw_reaction_value_retained: false}
  relevant_headers: {}
  classification: SUPPORTED
  notes: Local reaction-shaped fixture retained presence only; no live reaction result was observed.

- date: 2026-09-24
  run_id: synthetic-test-run
  api_version: v25.0
  account_type: BUSINESS (synthetic fixture)
  login_mode: Instagram Login (synthetic fixture)
  endpoint: LOCAL POST /instagram/webhook
  http_status: 200
  sanitized_request: {case: synthetic_story_reply, signature_header_present: true}
  sanitized_response: {reply_to_present: true, story_id_present: true, story_alias: STORY_REPLY_A, raw_story_url_retained: false}
  relevant_headers: {}
  classification: SUPPORTED
  notes: Local Story-reply shape was sanitized; no live Story reply or known-ID lookup occurred.
```

## Planned C observations

No live C1–C5 or C7 call was made during this harness-preparation turn. The table keeps each unrun capability `INCONCLUSIVE`; exact request times and HTTP statuses are `null` until the configured development app receives the corresponding test action.

| Test | Evidence required | Status before live run |
| --- | --- | --- |
| C1 inbound DM | Real signed development webhook from a customer-initiated DM | INCONCLUSIVE |
| C1 merchant `entry.id` | Presence and per-run comparison with `/me.user_id` and `/me.id` | INCONCLUSIVE |
| C1 customer IGSID | `messaging.sender.id` alias kept distinct from merchant identity | INCONCLUSIVE |
| C1 `message.mid` | Message ID presence and alias | INCONCLUSIVE |
| C2 profile | Minimal `name,username,profile_pic` presence/nullability after customer initiation | INCONCLUSIVE |
| C3 outbound reply | Customer IGSID as recipient, HTTP status, recipient/message ID presence | INCONCLUSIVE |
| C4 image | Safe attachment shape and `mid` presence | INCONCLUSIVE |
| C4 video | Safe attachment shape and `mid` presence | INCONCLUSIVE |
| C4 audio | Safe attachment shape and `mid` presence | INCONCLUSIVE |
| C4 PDF/document | Safe file/PDF indicator and `mid` presence | INCONCLUSIVE |
| C4 reaction | Separate `message_reactions` field configuration and safe event shape | INCONCLUSIVE |
| C4 shared owned media | Safe reference presence and owned-post confirmation | INCONCLUSIVE |
| C5 Story reply context | Actual `reply_to.story` and text/`mid` presence | INCONCLUSIVE |
| C5 Story ID presence | Actual Story ID presence and alias from reply | INCONCLUSIVE |
| C5 known Story lookup | Same-token lookup using the event-supplied Story ID | INCONCLUSIVE |
| C6 duplicate handling | Local synthetic receiver test passed; live Meta retry not observed | INCONCLUSIVE |
| C6 invalid-signature handling | Local synthetic receiver test passed; no live invalid request claimed | INCONCLUSIVE |
| C7 Human Agent | Official feature/access observation; live trial only if safe test access exists | INCONCLUSIVE |

```yaml
date: 2026-09-24
run_id: not_started_C7
api_version: v25.0
account_type: BUSINESS
login_mode: Instagram Login
endpoint: Human Agent app feature/access inspection — not performed
http_status: null
sanitized_request: {feature_present_in_app: inconclusive, required_access_known: false, live_test_performed: false}
sanitized_response: {result: not_observed}
relevant_headers: {}
classification: INCONCLUSIVE
notes: No Dashboard feature/access state or safe live Human Agent trial was observed; no extra permission was requested.
```

## Planned D observations

| Test | Evidence required | Status before live run |
| --- | --- | --- |
| D1 Standard Access | Owned test account app role/access and safe `/me` outcome | INCONCLUSIVE |
| D2–D4 external access | Separate dashboard/docs observations for Advanced Access, App Review, Business Verification | INCONCLUSIVE |
| D5 limits | Actually observed safe usage/rate headers by endpoint family; no fixed calls/hour assumption | INCONCLUSIVE |
| D6 deauthorization | Development callback/disconnect and post-disconnect harmless `/me` result | INCONCLUSIVE |
| D7 deletion/retention | Current policy requirements and safe test cleanup if available; no inferred media rights | INCONCLUSIVE |

## Record template

Use this shape for **each test observation**, including explicitly unrun cases. Preserve the actual date, exact configured API version, endpoint, HTTP status, selected headers, classification, and a short explanation. Use `null` where no status or field was returned; never invent a response. If comparing identities, use stable aliases and per-run equality booleans; keep the alias map in ignored local storage. For documentation/dashboard observations, set `http_status: null` and name that source in `endpoint`/`notes`.

```yaml
date: <UTC timestamp>
run_id: <local random run ID for correlation, no secret>
api_version: <version from test app, e.g. vX.Y>
account_type: <observed BUSINESS or intended/unverified>
login_mode: Instagram Login
endpoint: <method and path; omit query tokens and codes>
http_status: <number or null>
sanitized_request: <allowlisted fields with secrets marked REDACTED>
sanitized_response: <allowlisted identity, scope, expiry, or error fields>
relevant_headers: <date/Meta trace or version/retry headers only>
classification: SUPPORTED | LIMITED | UNSUPPORTED | INCONCLUSIVE
notes: <what this result proves and what remains unknown>
# optional: documentation_gap: true
```

`SUPPORTED` means the exact capability was observed; `LIMITED` means a partial response or a documented/observed material limit with its basis named; `UNSUPPORTED` needs an explicit repeatable platform-level rejection after configuration checks; `INCONCLUSIVE` covers unrun tests, unknown configuration, network errors, and missing proof. `PENDING` belongs in notes, not the classification. A requested scope is never recorded as granted without an explicit grant observation. Official documentation is recorded as a documented expectation and never represented as a live result.

## Gate decisions

- **A1 core Auth & Identity: PASSED for the recorded approval path.** The Business test account completed Instagram Login under v25.0: OAuth approval led to code exchange HTTP 200 with explicit grant of both scopes (`instagram_business_basic`, `instagram_business_manage_messages`), `/me` returned app-scoped ID, Professional Account ID (`user_id`), username, and `account_type: BUSINESS`, and long-lived exchange returned a 60-day token (5,184,000s). State rejection was verified locally with dummy configuration, not as a Meta API result. **OAuth denial remains INCONCLUSIVE**; this core result does not claim the full denial checklist was tested.
- **A2 Token Refresh: PENDING.** No eligible-age refresh and repeated `/me` trial has been recorded.
- **B Story discovery: SUPPORTED for the tested Business account and v25.0 (`documentation_gap: true`).** The later `GET /{IG_ID}/stories` returned HTTP 200 with two active Stories using the same long-lived Instagram Login token. Known IMAGE and VIDEO Story retrieval and media fetch also succeeded. Story catalogue import is **FEASIBLE for these live-proven cases**; licensed audio and lifecycle remain INCONCLUSIVE.
- **C Messaging and Story reply: PENDING.** The local receiver passed synthetic robustness checks, but no Meta DM or Story-reply webhook, customer profile request, outbound reply, or event-supplied known Story lookup has been observed. C1–C5 and C7 remain INCONCLUSIVE; C6 support is local receiver behavior only.
- **D operations/access: PENDING.** No app dashboard or access-level observation is recorded.

The [final Phase 7 API contract](./PHASE_7_API_CONTRACT.md) consolidates these decisions. **Experiment C may proceed.** Phase 7.1 remains blocked on other open gates, including messaging/Story reply identity, not on B3/B4 feasibility.
