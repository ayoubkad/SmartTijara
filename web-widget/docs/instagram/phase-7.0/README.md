# Phase 7.0 — Instagram API feasibility and contract

This is an evidence-driven, development-only feasibility phase for **Instagram API with Instagram Login**. It does not add an Instagram product feature, production route, database table, Flyway migration, catalogue integration, AI media pipeline, or Product, Order, Stock, Conversation, and WhatsApp behavior. The only executable code is [the isolated auth spike](../../../spikes/instagram-auth-identity/run.mjs); B, C, and D are development-safe experiment protocols awaiting the A1 gate and test credentials. Official documented expectations and live results are kept separate in the [final contract](./PHASE_7_API_CONTRACT.md).

## Boundary and test subject

- Use a **BUSINESS Meta test app** and start with **one Instagram Business test account** with a role on it. Instagram Login also documents Creator accounts, but this first run expects `BUSINESS`. A documented Instagram Login flow does not require a Facebook Page. For C's later messaging tests, use only team-controlled customer test accounts and sanitize webhook observations before saving evidence.
- Request exactly `instagram_business_basic` and `instagram_business_manage_messages`. The names match [Meta's Instagram API collection](https://www.postman.com/meta/instagram/folder/6raa77c/instagram-api-with-instagram-login); older `business_*` aliases are out of scope.
- Use the **Instagram App ID and Instagram App Secret** from the test app's Instagram Login setup. Record the **current Graph API version configured for that app** as `IG_GRAPH_API_VERSION` (for example, `vX.Y`, where `X.Y` comes from the dashboard). The harness has no version default. Meta's [Instagram API collection](https://www.postman.com/meta/instagram/documentation/6yqw8pt/instagram-api) uses versioned `graph.instagram.com` requests; the OAuth and token endpoints listed in the [Business Login guide](https://developers.facebook.com/docs/instagram-platform/instagram-api-with-instagram-login/business-login) are unversioned.
- Register `IG_REDIRECT_URI` as an exact OAuth redirect URI in the test app. The harness listens only on `127.0.0.1`; use a test-only HTTPS tunnel forwarding `/callback` if the app will not accept a loopback redirect. Keep tunnel access restricted to this experiment.

No Meta credentials or account are configured in this checkout. All live experiments are **INCONCLUSIVE** until the test app and accounts are supplied and results are recorded. Keep `code_exchange.user_id`, `me.id`, `me.user_id`, merchant `webhook.entry.id`, customer IGSID, and `message.mid` separate. Username is not a primary key.

## Run the isolated harness

Use Node.js 20 or newer. Supply `IG_APP_ID`, `IG_APP_SECRET`, `IG_GRAPH_API_VERSION`, and `IG_REDIRECT_URI` through a local secret manager or an untracked environment file. Do not type the app secret or tokens into a command that will enter shell history. Optional `IG_LISTEN_PORT` defaults to `8765` and must match a loopback redirect's port.

From `web-widget`:

```sh
node spikes/instagram-auth-identity/run.mjs serve
```

Open the printed local `/start` URL. Complete one denial and one approval in separate flows using the same Business test account. For a synthetic state rejection, while the server is running, call:

```sh
curl 'http://127.0.0.1:8765/callback?state=invalid&code=synthetic'
```

The synthetic value is not a real authorization code. The harness rejects it before any Meta request. After an approved callback, the harness exchanges the code, requests `/me?fields=id,user_id,username,account_type`, exchanges for a long-lived token, and saves that token only in a local ignored file. **A1 Auth & Identity** can be decided from the initial run; document that gate before any live B or C media/Story/messaging call. At least 24 hours after long-lived exchange, run **A2 Token Refresh**:

```sh
node spikes/instagram-auth-identity/run.mjs refresh
```

The local evidence file is `spikes/instagram-auth-identity/out/evidence.local.jsonl`; the local token file is `spikes/instagram-auth-identity/out/token.local.json`. The entire `out/` directory is ignored by Git and restricted to the local user. Transfer only **sanitized** observations into [evidence-log.md](./evidence-log.md); delete the local token after the experiment under your normal secret-retention procedure. Never commit `out/`, an environment file containing secrets, raw callback URLs, or screenshots showing codes or tokens.

## Experiment order and decisions

1. [A — Auth & merchant identity](./experiments/A-auth-identity.md): document the A1 gate first; A2 refresh can wait for token age.
2. [B — Media discovery and Stories](./experiments/B-media-stories.md): test `/{IG_ID}/stories` with the **same Instagram Login token**. This is a blocking documentation gap; no Facebook Login fallback.
3. [C — Messaging and customer identity](./experiments/C-messaging-customer-identity.md): use a development-only signed webhook receiver and test accounts; prioritize Story reply context.
4. [D — Operations, access, policy](./experiments/D-operations-access-policy.md): record access and review requirements, actual rate headers, deauthorization, and deletion obligations without production implementation.

The [API contract](./api-contract.md) separates the documented baseline from unresolved calls. [Evidence log](./evidence-log.md) contains the exact record format and current pending decisions. [PHASE_7_API_CONTRACT.md](./PHASE_7_API_CONTRACT.md) states whether Phase 7.1 may begin. **Do not continue to Media or Stories live calls until the A1 Auth & Identity gate is documented.**
