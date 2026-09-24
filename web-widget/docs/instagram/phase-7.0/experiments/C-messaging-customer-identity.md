# Experiment C — Messaging & customer identity

## Question and boundary

Can one Instagram Business test account receive a customer-initiated DM, identify the merchant and customer without conflating their IDs, read the consented customer's minimal profile, and reply through **Instagram API with Instagram Login**? Does a Story reply carry a usable Story reference? Experiment B separately proved active Story enumeration for the tested Business account at `v25.0`.

This is a development-only, manual feasibility experiment. Use the current Graph API version configured for the Meta test app; substitute it for `{version}` below and record it in every observation. Request **only** `instagram_business_basic` and `instagram_business_manage_messages`. Use the Instagram User token from Experiment A, not Facebook Login or a Page token. Do not connect a webhook to production Conversation Intelligence, create a production endpoint or schema, persist customer profiles, or change Product, Order, Stock, Conversation, or WhatsApp behavior.

**Prerequisite:** Document the A1 Auth & Identity gate and confirm the one Business test account, exact granted permissions, and current API version before making C's live calls. A2 refresh may remain pending for its 24-hour age requirement. Set up only a development webhook receiver with a restricted test callback/tunnel, an ignored local scratch area, and test Instagram accounts controlled by the team. Configure the required messaging webhook subscription in the development app and record what was configured. Keep app secret and token server-side; verify the webhook signature before processing. Shut down the receiver and remove transient payloads after the run. C5 also requires a test Story; this does not authorize general media ingestion.

## Isolated receiver and operator sequence

The development-only [Experiment C harness](../../../../spikes/instagram-auth-identity/run-experiment-c.mjs) listens on `127.0.0.1:8765` by default at `/instagram/webhook`. Stop the earlier Auth listener on that port before starting C; the existing HTTPS tunnel can reuse the same local route if it points to port 8765. Set `IG_GRAPH_API_VERSION` explicitly to the current test-app version (`v25.0` for this run), plus `IG_APP_ID`, `IG_APP_SECRET`, and `IG_WEBHOOK_VERIFY_TOKEN` privately in the process environment. Do not paste secret values into shell history, committed files, terminal output, or this document. The harness uses the existing ignored `spikes/instagram-auth-identity/out/token.local.json` from A and rejects a mismatched app ID or API version. Start it with `node spikes/instagram-auth-identity/run-experiment-c.mjs serve` from the web-widget root.

Meta's current [webhook setup contract](https://developers.facebook.com/documentation/instagram-platform/webhooks/setup) has two steps: configure the test app's HTTPS callback URL and verify token in the Instagram webhook Dashboard, select `messages`, then subscribe this Business account through `POST /{IG_ID}/subscribed_apps` with `subscribed_fields=messages`. The receiver implements Meta's `hub.mode`, `hub.verify_token`, `hub.challenge` GET handshake and verifies `X-Hub-Signature-256` with the App Secret over raw POST bytes before parsing. After Dashboard verification, type `subscribe` into the harness to attempt the account subscription; it sends the token in a POST form and Authorization header, never in a URL. This safer credential placement is a live trial, not a documented guarantee for this endpoint; a rejection is `INCONCLUSIVE` until setup and transport are checked. The current official setup also describes Live app/Advanced Access requirements; do not classify an absent webhook as `UNSUPPORTED` while those conditions are unknown.

Once the team-controlled customer initiates a DM, use `profile` for C2 and `reply` for the fixed harmless C3 text. Confirm actual receipt on the customer account, then use `delivered-yes` or `delivered-no` to record that observation separately from API acceptance. After a Story reply with a Story ID, use `story` for the same-token known-ID lookup. `status` prints only booleans; `quit` closes the listener. Raw webhook bytes and customer identifiers stay in process memory and are discarded when the process exits. The ignored evidence file receives only allowlisted records. Do not run these commands before their stated prerequisites.

## Identity rules to test

| Source field | Meaning | Committed evidence |
| --- | --- | --- |
| `code_exchange.user_id` | Code-exchange identity; observe independently in A | Stable alias or presence only |
| `/me.id` | App-scoped ID | Stable alias or presence only |
| `/me.user_id` | Instagram Professional Account ID | Stable alias or presence only |
| `webhook.entry.id` | Merchant Instagram Professional Account ID | `MERCHANT_ENTRY_A`; compare to `/me.user_id` only within this run |
| `webhook.messaging.sender.id` | Customer Instagram-scoped user ID (IGSID) | `CUSTOMER_IGSID_A` |
| `message.mid` | External message ID | `MESSAGE_A`, `MESSAGE_B`, etc. |

These fields have **different roles**, even if two values happen to match in one run. Preserve their exact values only in temporary local memory needed to call Meta; do not commit them. Record per-run equality checks as booleans or `null` if unavailable, especially `entry.id == me.user_id`, and explain that a single match is not a platform-wide guarantee. Never use `username` as a primary key. Never merge an Instagram customer with a WhatsApp customer automatically; SmartTijara's internal seller + conversation model remains the canonical buyer context.

## Manual experiments

For **every** call or webhook observation, record the complete evidence schema below. Record a separate row for each message type and each retry; do not promote one successful event into a guarantee for other accounts, types, or access modes. If setup, permissions, or review level explains a failure ambiguously, classify it `INCONCLUSIVE`.

### C1 — Incoming text DM and identity separation

1. From one team-controlled customer test account, initiate a new DM to the Business account with harmless synthetic text. The customer must initiate the conversation; do not test unsolicited merchant messages.
2. Capture the actual development webhook event only long enough to extract `entry.id`, `messaging.sender.id`, `message.mid`, event timestamp, and `text_present: true/false`. Preserve synthetic text only if it is explicitly safe; presence alone is preferred. Record the receiver's HTTP acknowledgment status, the delivery timestamp, and safe signature-verification result. Do not commit the raw payload.
3. Assign separate stable aliases to merchant, IGSID, and message ID. Compare merchant `entry.id` with the A-run `/me.user_id` locally and record a boolean or `null`; keep `/me.id` and code-exchange `user_id` as separate observations. Record whether the sender is distinct from the merchant as a role check, without exposing either raw value.

Expected documented behavior: Instagram Login supports receiving customer-initiated DMs. Live result stays `INCONCLUSIVE` until the signed webhook is captured and the fields are observed.

### C2 — Minimal customer profile

After C1's real customer message, call `GET https://graph.instagram.com/{version}/{IGSID}?fields=name,username,profile_pic` using the **same Instagram Login token** and the exact IGSID from C1. Record HTTP status and only whether each field is present, absent, or `null`; record `profile_pic` URL presence only. Do not store `name`, `username`, the URL, or any downloaded profile image in committed evidence or a persistent customer store. A profile picture URL is temporary and must not become a permanent asset. If consent, app role, or access level is uncertain, mark the result `INCONCLUSIVE` and record the safe error metadata.

### C3 — Outbound text reply

Within the documented normal 24-hour response window after C1, call `POST https://graph.instagram.com/{version}/{IG_ID}/messages` with `recipient.id` set to the **customer IGSID**, never the merchant ID or `/me.id`. Send harmless test text. Record HTTP status, `recipient_id` presence, `message_id` presence, and whether the returned recipient corresponds to the test IGSID by a local boolean comparison. Do not commit the text or returned IDs. Test only the customer-initiated conversation; avoid testing outside-window sends unless explicitly planned as a separate safe policy experiment. Meta documents a 1000-byte Send API text limit; any future transport validation belongs in an Instagram adapter, not Conversation Intelligence.

### C4 — Additional message types, when practical

Using the same isolated conversation and the two allowed scopes, test separately: image, video, audio, PDF, reaction, and a shared **owned** Instagram post. Use team-owned, non-sensitive assets only. For each type record direction, transport or attachment type, HTTP/webhook status, safe type indicator, media/reference presence, and whether a message ID was returned or delivered. Record metadata presence instead of raw media URLs, private messages, or CDN URLs. Do not infer support for untested types. If a type requires additional access or a UI flow the development app lacks, leave that type `INCONCLUSIVE` rather than expanding permissions. Do not attempt group messaging; the documented contract excludes it.

### C5 — Story reply context (**high priority**)

Meta's current [Instagram webhook examples](https://developers.facebook.com/documentation/instagram-platform/webhooks/examples) show optional `message.reply_to.story` context. The live test must record the actual shape returned to this app.

1. Post a harmless Story on the **same Business test account** and have the team-controlled customer reply to it while the Story is active. Capture the actual signed webhook in the development receiver. Record `reply_to.story.id` presence, Story URL/reference presence, text presence, `message.mid` presence, timestamp, and the merchant/customer aliases. Do not commit the raw reply, full Story URL, full Story ID, or webhook payload.
2. If `reply_to.story.id` is present, call `GET https://graph.instagram.com/{version}/{story.id}` with the **same Instagram Login token**. Record HTTP status and allowlisted media metadata presence only. Do not silently switch to Facebook Login, add permissions, or change the host. If the Story ID is absent, explicitly record that the retrieval attempt was not possible.
3. Keep this result separate from Experiment B's live-proven `/{IG_ID}/stories` enumeration for the tested account. A successful event reference supports event-driven Story context for this one path; it does not prove permanent Story access. If live behavior succeeds while the relevant documentation is ambiguous, record `documentation_gap: true` alongside `SUPPORTED` for the exact observed path.

An unrun Story reply, missing event, or uncertain webhook setup is `INCONCLUSIVE`. This is a Phase 7.0 decision input, not a reason to build Story ingestion, media storage, or commerce behavior now.

### C6 — Webhook robustness

Use a sanitized synthetic fixture derived from the **shape** of C1, with new fake IDs and harmless text. Keep it in an ignored development-only scratch path if a file is needed.

1. Deliver the same signed fixture twice to the development receiver. Record whether both deliveries are acknowledged and whether a local, non-production observation keyed by `message.mid` recognizes the duplicate. Do not change production idempotency behavior.
2. Send two harmless DMs in rapid succession from the test customer and record their webhook delivery times, timestamps, and distinct `mid` aliases. This sample does not establish a Meta ordering guarantee.
3. Deliver two synthetic events in reverse timestamp order to the receiver and record whether the experimental observer retains both and flags the order difference. This is a local processing simulation, not evidence of Meta delivery order.
4. Submit a synthetic payload with an invalid webhook signature and record HTTP rejection and `processed: false`. Do not log the signature, secret, or raw body.

Classify each subtest separately. Local duplicate/signature results prove only the development receiver's behavior; a real duplicate Meta delivery is a separate observation if one occurs.

### C7 — Human Agent policy

Record the documented `human_agent` tag as a **human** response facility within seven days, subject to the appropriate production access/review. Keep it distinct from the normal 24-hour reply window. Record the test app's actual feature availability and review status. Do not send an outside-window production message or implement `human_agent` behavior in SmartTijara. If the development environment already supports a safe test, record the exact call, response, permission/access state, and classification; otherwise leave live support `INCONCLUSIVE` while retaining the documented expectation.

## Evidence and sanitation

Add a separate record per observation to [the evidence log](../evidence-log.md) after review. Preserve this exact shape, using `null` for unavailable HTTP status or fields:

```yaml
date: <UTC timestamp>
run_id: <local random correlation ID; no secret>
api_version: <current version configured for the test app>
account_type: BUSINESS
login_mode: Instagram Login
endpoint: <method + host/path, or development webhook callback; no secret query values>
http_status: <observed number or null>
sanitized_request: <allowlisted method, field names, synthetic type, ID aliases/presence>
sanitized_response: <allowlisted presence booleans, aliases, timestamps, safe error metadata>
relevant_headers: <allowlisted date, safe Meta trace/version/rate-limit headers only>
classification: SUPPORTED | LIMITED | UNSUPPORTED | INCONCLUSIVE
notes: <exact observation, setup/access limits, and remaining unknowns>
```

Allowed error metadata: numeric error code and subcode, safe error type, `is_transient`, and a safe trace identifier. Never copy Meta error descriptions verbatim. Never log access tokens, app secret, authorization codes, raw callback URLs, `Authorization` headers, full customer identifiers, raw private messages, raw webhook payloads, full CDN/profile/Story URLs, or customer media. A stable alias is for comparison within a run; keep its mapping out of committed files. Review both terminal output and the evidence record for leakage before committing.

`SUPPORTED` means the **exact** path was observed successfully. `LIMITED` means a path worked with a material field/type/window limitation. `UNSUPPORTED` requires repeatable platform-level rejection with setup and access verified. `INCONCLUSIVE` covers unrun work, ambiguous setup/access, and missing proof. `documentation_gap: true` is optional metadata, not a fifth classification. Record documented expectations separately from live results.

## Current result and gate

**Live C1–C7: INCONCLUSIVE / PENDING.** No live messaging or Story-reply evidence is recorded in this checkout. Synthetic local receiver tests pass for verification, signature rejection, duplicate `mid`, rapid and reversed fixtures, malformed payloads, unknown shapes, and Story-reply sanitization; these do not prove Meta delivery. The C gate needs a signed incoming DM, separate merchant/IGSID/`mid` observations, minimal profile outcome, customer-initiated outbound reply outcome, and an explicit C5 Story-reply result or limitation. C4 and a live C7 trial may remain individually pending if unavailable, with documented limitations. Experiment B's Story enumeration decision remains separate.
