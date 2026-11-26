# SmartTijara — read-only live Instagram validation

Report generated: 2026-10-03T21:52:40.796202+00:00. API collection snapshot: 2026-10-03T21:48:07.302454+00:00.

**The missing-test-account blocker is resolved for `elk171736`.** Its configured token successfully accessed the expected Business account. Remaining blockers concern runtime configuration, scope introspection, callback delivery and production approval. No database, Meta setting, account content or credentials were modified. All direct provider requests were GETs; no tokens, secrets, authorization codes, raw provider errors, CDN URLs or token-bearing paging URLs are included in this report.

The user manually verified tester acceptance, SmartTijara Dev-IG under Active Apps and Websites, visible account ID and the completed token-generation step. Those observations are trusted user evidence; the live account/profile results below were independently verified.

## Requested outcome summary

| Item | Status | Result |
| --- | --- | --- |
| 1. Test account | VERIFIED | elk171736 is BUSINESS; the API matches the expected test account. Accepted tester invitation and Active app are user-verified observations. |
| 2. Token | VERIFIED | Configured test token returned HTTP200 for the expected account and media. Expiry, issued-at and token application ID are not yet introspected. |
| 3. Granted permissions | BLOCKED | Exhaustive scope list unavailable. /me/permissions failed400/code100; associated debugger credentials are unavailable. Protected basic, conversation and comment reads succeeded. |
| 4. Posts | VERIFIED | One IMAGE, ID18141969007511149; HTTPS media/permalink fields and parseable timestamp returned. |
| 5. Reels | VERIFIED | One VIDEO with API-returned media_product_type=REELS, ID18344115142269860; media/thumbnail/permalink returned. |
| 6. Stories | NOT TESTED | Stories endpoint returned HTTP200 and data=[]; no current Story content available. Application feature flag remains disabled. |
| 7. Carousel | NOT TESTED | No CAROUSEL_ALBUM in the complete two-item feed. |
| 8. Pagination | VERIFIED | Forced limit1 produced two pages, two stable unique IDs, zero duplicates; limit50 returns both on one page. |
| 9. Webhooks | BLOCKED | Parent MCP subscription list empty; account messages subscription observed with unconfirmed app-ID mapping. Backend integration disabled, verify token unset, local unverified route403; no working public callback/real delivery verified. |
| 10. DMs readiness | BLOCKED | Conversation metadata GET succeeded200 with zero rows; actual receive/send not tested. Shared-inbox flow depends on backend configuration and verified callback. No DMs sent. |
| 11. Comments readiness | NOT TESTED | Comment metadata GET succeeded200 with zero rows. No comment content, reply or event tested. SmartTijara comment support remains not implemented. |
| 12. Import readiness | VERIFIED | Dry metadata compatibility for the live image and video: IDs/types/HTTPS fields/timestamps fit existing model. Actual persistence NOT TESTED; no DB writes. Current DTO omits caption and explicit Reel classification. |
| 13. Remaining blockers | BLOCKED | Secure OAuth/webhook/encryption runtime configuration; exact token scopes/expiry/app association; subscription identity and public callback; missing carousel/Story/caption-bearing samples; full receive/send tests. |
| 14. App Review/production | BLOCKED | Development mode, NO_SUBMISSION, no Advanced privileges observed, privacy/business prerequisites missing. Complete required callback/deletion work and real tester/reviewer evidence before owner-controlled submission/rollout. |

## Individual tests

All direct Instagram requests used `https://graph.instagram.com/v26.0/` with the token in an Authorization header. Returned media URLs and pagination URLs were kept private in memory. Read errors expose only HTTP status/code/subcode/type.

| Capability | Status | Evidence | Permission used | Endpoint/API version | Notes |
| --- | --- | --- | --- | --- | --- |
| Secure source/session access | VERIFIED | Named .env test-token key privately readable; running backend environment has same named nonempty test-token key. This is presence verification, not token-value comparison. | None; source inspection | Local filesystem + sanitized Docker inspect | No token, secret or OAuth code displayed; production IG_* setup is empty. |
| Account identity/professional type | VERIFIED | HTTP200; username=elk171736; account_type=BUSINESS; user_id=17841422467399429; app-scoped id=28851942541158211 | instagram_business_basic; read capability exercised | GET graph.instagram.com/v26.0/me fields=id,user_id,username,account_type | These IDs came from API responses, not assumptions. App-scoped id is a user ID, not an app ID. |
| Token currently valid | VERIFIED | Multiple authenticated account/media GETs returned200 | Same existing Instagram user token | GET /v26.0/me; /v26.0/{user_id}/media | Valid at test time. No refresh/exchange or expiry guess. |
| Exact granted scope list | BLOCKED | Attempted /me/permissions returned400, code100, IGApiException. It does not establish missing grants. | Documented debug_token requires associated app access token or app developer user token | Attempted GET graph.instagram.com/v26.0/me/permissions; debug_token NOT CALLED | Configured inspection credential not available; full grant list, expiry and issued-app mapping unresolved. No speculative graph.instagram.com/debug_token call. |
| Image post | VERIFIED | ID18141969007511149; IMAGE; media_product_type=FEED; media URL/permalink present | instagram_business_basic read exercised | GET /v26.0/17841422467399429/media | No binary downloaded or product created. |
| Reel | VERIFIED | ID18344115142269860; VIDEO; provider explicitly returned media_product_type=REELS; thumbnail present | instagram_business_basic read exercised | GET /v26.0/{user_id}/media fields=id,caption,media_product_type | Verified for this token/version. No inference from filename or CDN URL. |
| Caption content | NOT TESTED | Fields request200; caption omitted on both returned media | basic read probe; general caption scope applicability unresolved | GET /v26.0/{user_id}/media fields=id,caption,media_product_type | No caption-bearing sample returned; cannot distinguish an absent caption from path/field behavior. Current importer neither requests nor retains captions. |
| Timestamps | VERIFIED | Reel2026-09-23T22:53:19+0000; image2026-09-23T22:27:59+0000; both parse to UTC | Previously fetched basic data | GET /v26.0/{user_id}/media fields=timestamp | Dry parsing matches the existing Java offset format; no stored history changed. |
| Carousel content/children | NOT TESTED | Complete feed has zero CAROUSEL_ALBUM records | basic; not exercised for a carousel sample | GET /v26.0/{user_id}/media fields=...children{...} | No claims about real children completeness or child pagination. Existing model supports children but does not follow nested child pages. |
| Stories endpoint read | VERIFIED | HTTP200, data=[] | basic-protected read exercised | GET /v26.0/17841422467399429/stories | Read access established for this account/token; does not prove Story content or Creator parity. |
| Actual Story content | NOT TESTED | Zero active Stories returned | No content sample to exercise | Same /v26.0/{user_id}/stories read | IG_STORIES_ENABLED remains false; no flag/account changes. |
| Pagination and stable IDs | VERIFIED | limit1: page1 one item+next, page2 one item+no next; 2 unique IDs,0 duplicates; same ID set as limit50 | basic read exercised | GET /v26.0/{user_id}/media?limit=1&after={private_cursor} | Only opaque after cursors used against fixed official host. Provider paging.next URLs were neither followed nor logged. |
| Conversation read capability | VERIFIED | HTTP200, data=[] | instagram_business_manage_messages-protected read exercised; explicit scope list not retrieved | GET /v26.0/17841422467399429/conversations platform=instagram fields=id limit=1 | No message contents fetched, DMs sent or customers contacted. Empty list is not receive/send verification. |
| Comment read capability | VERIFIED | HTTP200, data=[] | instagram_business_manage_comments-protected read exercised; explicit scope list not retrieved | GET /v26.0/18344115142269860/comments fields=id limit=1 | No comment text, replies/moderation or events tested. |
| Account subscription configuration | VERIFIED | HTTP200; id18119286322748914; subscribed_fields=[messages] | Existing user-token account read; exact subscription-read permission not independently established | GET /v26.0/{user_id}/subscribed_apps fields=id,name,subscribed_fields | Name not returned. Do not equate this ID to parent833060056537726 or known product1077109891836051; association unresolved. |
| Parent subscription configuration | VERIFIED | Fresh Meta MCP: subscriptions=[], total_count0 | Meta connector read permission; not Instagram token scopes | devtools_webhook_list list_subscriptions app833060056537726 | Separate from account-level subscription; neither result proves delivery. |
| Public callback reachability | BLOCKED | Backend exposes127.0.0.1:8080, IG_ENABLED=false; no verified working public Instagram callback | None | Local GET /actuator/health/readiness200; /api/integrations/instagram/webhook403 | Product-specific callback not safely reinspected. Parent generic callback fields null; do not infer product settings from them. |
| Verification challenge | BLOCKED | IG_WEBHOOK_VERIFY_TOKEN unset; integration disabled; no legitimate public challenge could be checked | Deployment verify secret, unavailable | Public SmartTijara GET webhook hub.* protocol NOT TESTED | GET without a verify token returned403; this is not a successful verification. |
| Real event delivery | BLOCKED | No working verified public callback or delivered event evidence | messages plus basic; complete production/test prerequisites unresolved | Meta POST event to public callback NOT TESTED | No webhook_test call or synthetic notification represented as real delivery; no events sent. |
| Import normalization readiness | VERIFIED | 2 live records have compatible numeric IDs, supported media types, HTTPS fields and parseable timestamps | Existing fetched data only | No DB operation; comparison with current InstagramMediaService/Media schema | Metadata-only image/video can fit current model without architectural changes. Caption and explicit product-type retention need small code/DTO extensions, not a new architecture. |
| Persisted import | NOT TESTED | No import endpoint invoked; no seller integration/message/media rows written | None | POST /api/integrations/instagram/media/import NOT CALLED | User read-only constraint respected. Credential setup and correct seller connection still needed. |
| Actual OAuth connection flow | BLOCKED | Running IG_APP_ID/IG_APP_SECRET/META_APP_SECRET/encryption/verify/redirect/version values are empty | OAuth requires two current V1 grants; grant capture is not available from existing dashboard token | No authorization/code exchange performed | An active Instagram authorization and test token do not establish that the current SmartTijara OAuth connection is configured. |
| Public merchant approval | BLOCKED | Fresh MCP dev_mode,is_live=false; NO_SUBMISSION; privileges empty; privacy/business prerequisites false | Public-merchant Advanced Access not observed | devtools_app; devtools_app_review read-only | Testing permission labels and successful tester reads are separate from production approval. |

## Configured, granted, tested and production-approved

| Scope | Configured | Granted | Tested | Production-approved |
| --- | --- | --- | --- | --- |
| instagram_business_basic | Previous product dashboard: Ready for testing; current review not approved | Exact token grant record BLOCKED; effective protected reads succeed | Profile, image/video media, product type, Stories edge and pagination VERIFIED | No approved privilege observed |
| instagram_business_manage_messages | Previous product dashboard: Ready for testing | Exact grant record BLOCKED; conversation-read capability succeeds | Conversation metadata GET VERIFIED; delivery/send NOT TESTED | No approved privilege observed |
| instagram_business_manage_comments | Previously displayed in generated embed; Add label; not requested by SmartTijara V1 | Exact grant record BLOCKED; comment-read capability succeeds | Comment metadata GET VERIFIED, zero rows; replies/events NOT TESTED | No approved privilege observed |

The successful protected reads establish usable capabilities for this token; they are not an exhaustive introspection result. Do not substitute dashboard configuration, stored scope names, or Meta MCP caller permissions for the Instagram token grant list. The application’s desired OAuth scope set remains basic + messages only. Publishing and insights were not tested or requested.

## Remaining work

1. Supply associated app/developer introspection credentials through a secure backend source, then inspect validity/expiry/app ID/scopes using the documented Debug Token contract. Do not paste secrets into chat. Do not assume that the Instagram product secret and parent signing secret are interchangeable.
2. Configure and enable the existing backend with IG_APP_ID, IG_APP_SECRET, META_APP_SECRET, IG_ENCRYPTION_KEY, IG_WEBHOOK_VERIFY_TOKEN, IG_REDIRECT_URI and IG_GRAPH_API_VERSION; retain secure values outside the repository. The manually generated test token is available, but does not replace these runtime settings.
3. Resolve subscription app identity18119286322748914 and configure a stable public HTTPS callback on the intended existing app. Verify the real GET challenge and signed incoming event separately. Do not assume the account subscription means the callback is working.
4. Obtain existing carousel, active Story and caption-bearing samples if available; no new content was published to create fixtures. Creator behavior remains NOT TESTED because this provided account is Business.
5. With functioning callback and explicit later authorization, test a real customer message and merchant reply. Until then do not claim bidirectional DMs or live webhook functionality. Comments remain excluded from V1.
6. Complete privacy/business verification, documented deauthorization/data deletion handling and permission-specific reviewer recordings before owner-controlled App Review/public rollout. Development mode and tester success are not production approval.

## Sources and evidence

Official documentation rechecked through Meta MCP: [Business Login](https://developers.facebook.com/documentation/instagram-platform/instagram-api-with-instagram-login/business-login), [Debug Token v26.0](https://developers.facebook.com/docs/graph-api/reference/v26.0/debug_token), [IG Media](https://developers.facebook.com/documentation/instagram-platform/reference/instagram-media), [Instagram Webhooks](https://developers.facebook.com/documentation/instagram-platform/webhooks).

The shared IG Media reference restricts caption/media_product_type descriptions to Facebook Login, while this live Instagram Login token returned REELS/FEED. The report records actual support for this token/version and does not generalize it to every account. Caption was omitted, so content availability remains unresolved.

- [account-initial.json](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/docs/validation/instagram/live-readonly/account-initial.json)
- [account-and-permissions.json](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/docs/validation/instagram/live-readonly/account-and-permissions.json)
- [live-readonly-results.json](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/docs/validation/instagram/live-readonly/live-readonly-results.json)
- [readiness-probes.json](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/docs/validation/instagram/live-readonly/readiness-probes.json)
- [subscription-detail.json](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/docs/validation/instagram/live-readonly/subscription-detail.json)
- [runtime-presence.json](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/docs/validation/instagram/live-readonly/runtime-presence.json)
- [meta-current-sanitized.json](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/docs/validation/instagram/live-readonly/meta-current-sanitized.json)

Implementation reference: [normalizer](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/main/java/com/smarttijara/instagram/InstagramMediaService.java:34), [API client](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/main/java/com/smarttijara/instagram/InstagramApiClient.java:98), [metadata schema](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/main/resources/db/migration/V37__integration_media_metadata.sql:1). Evidence under docs/ is ignored by the existing repository rule; this root report is trackable.

## Phase 2 — existing SmartTijara OAuth/import/messaging flow

Checkpoint: 2026-10-03T22:12:58Z. The preceding phase and its evidence are preserved. Account/media discovery was not repeated. The missing-test-account blocker remains resolved for `elk171736`; the previously verified account, media, Stories-edge and pagination evidence is retained. **The real merchant flow is BLOCKED by missing runtime inputs, not by `/me/permissions` or the account name.**

### Runtime configuration

The process environment, root `.env`, known frontend/local env files and running development backend were audited privately. The running backend is disabled. No tunnel process was present, no verified public development backend origin was available, and no authenticated seller/customer session was identified through the available browser inventory. Questions requesting secure source locations, public development URLs and seller/customer account names are pending; no secret values were requested.

A read-only aggregate query found zero Instagram integrations and zero stored Instagram credentials in the existing development database. With no credential key to rotate, the missing webhook verification token and 32-byte Base64 encryption key were generated privately in the ignored root `.env`; its permissions were set to owner read/write only. Existing credential values were preserved. The known existing Instagram product App ID and `v26.0` were set locally; `.env.example` now explicitly selects `v26.0`. Both Instagram and Stories remain disabled. App secrets were neither guessed nor substituted from the manual API test token.

| Variable | Local development source after preparation | Running backend at audit |
| --- | --- | --- |
| IG_ENABLED | CONFIGURED | CONFIGURED |
| IG_APP_ID | CONFIGURED | MISSING |
| IG_APP_SECRET | MISSING | MISSING |
| IG_GRAPH_API_VERSION | CONFIGURED | MISSING |
| IG_REDIRECT_URI | MISSING | MISSING |
| IG_SETTINGS_URI | CONFIGURED | CONFIGURED |
| IG_WEBHOOK_VERIFY_TOKEN | CONFIGURED | MISSING |
| META_APP_SECRET | MISSING | MISSING |
| IG_ENCRYPTION_KEY | CONFIGURED | MISSING |

`IG_ENABLED=false` and `IG_STORIES_ENABLED=false` were retained. CONFIGURED for one variable does not mean the complete integration configuration is valid. The local Settings URI is the existing loopback development value; it must be made consistent with the selected public development browser flow. The new values have not been loaded into the running backend; no service restart, development enablement, production enablement or production deployment was performed.

### Callback and browser contract

The existing Spring controller implements exactly `GET /api/integrations/instagram/callback`; the webhook controller implements GET verification and POST delivery at exactly `/api/integrations/instagram/webhook`. The intended public redirect must be `https://<development-backend-host>/api/integrations/instagram/callback`, and Meta Business Login settings, `IG_REDIRECT_URI` and that endpoint must match exactly. No alternate endpoint or query workaround was introduced. Product-specific redirect settings cannot be verified through the current generic parent-app MCP settings, so their equality is **BLOCKED** until the public origin and safe settings access are supplied.

Connect issues seller/revision-bound, single-use Redis state and a host-only HttpOnly, SameSite=Lax cookie scoped to the exact callback path. The browser-visible hostname used for Connect must match the callback hostname. The frontend uses build-time `NEXT_PUBLIC_API_URL`; a localhost Connect followed by a tunnel callback loses the state cookie. The selected UI/API origins must also satisfy the existing CSRF-cookie and browser SameSite rules. No browser or state protection was relaxed.

The callback sends only a safe outcome to Settings. Instagram OAuth codes, access tokens and ciphertext are absent from public integration DTOs and the frontend redirect; the Instagram client never persists its token in localStorage. The pre-existing seller JWT localStorage key is separate. These controls are **VERIFIED LOCAL** by code and tests, not a claim of a completed live browser authorization.

### Small metadata extension

Feed media requests now include optional `caption` and `media_product_type`. The existing JSONB metadata stores nullable `caption` and `mediaProductType`; no migration or second import path was added. Missing fields remain null and old JSONB records deserialize correctly. Product types are preserved exactly when they are bounded provider identifiers, including unknown future identifiers; malformed values become null. `VIDEO` never implies `REELS`. Stories request fields and its disabled feature flag are unchanged.

Optional caption persistence and explicit Reel classification are **VERIFIED LOCAL**. Live caption content remains **NOT TESTED**, because the retained live samples omitted captions. Real SmartTijara image/Reel persistence remains **BLOCKED** until a seller completes the existing OAuth flow. The current frontend tolerates the new fields and continues its existing Video label; no UI redesign was performed.

### Local lifecycle evidence

The new `oauthReconnectPreservesOwnedMediaAndConversationHistoryWithoutDuplicates` test uses the existing isolated PostgreSQL/Redis integration infrastructure and synthetic provider responses. It exercises the existing integration service, encrypted store, media importer and conversation infrastructure. It verifies two imports retain the same SQL media IDs; seller/integration ownership, stable external IDs, HTTPS URLs and timestamps are correct; no Product rows are created; disconnect clears credentials and blocks import/reply without provider calls; history remains readable; reconnect keeps the same integration/media/conversation/message IDs; replay creates no duplicate history; another seller cannot claim the retained account.

This is **VERIFIED LOCAL**. It does not use the manual test token, bypass the real OAuth flow, mutate the current development seller database or prove recipient delivery. Existing tests separately cover code/long-lived-token exchange contracts, seller/browser state binding, signed webhook handling, async inbox deduplication and Redis stream publication.

### Meta/subscription/webhook findings

Fresh read-only MCP checks still show parent app `833060056537726` in development mode, NO_SUBMISSION and zero parent webhook subscriptions. Generic parent callback fields are null; this does not establish the product-specific Business Login settings. MCP metadata reads for known product `1077109891836051` and previously observed subscription ID `18119286322748914` return authorization401. That establishes an access restriction, not an unintended subscription. Official Application metadata lookup is documented with an associated app access token; the required secure app credential is missing. No account discovery was repeated, and no unrelated subscription was deleted or changed.

The existing OAuth service subscribes the authenticated account using its newly exchanged OAuth credential before committing CONNECTED. The manual token was not imported into the integration store. Actual subscription identity and success therefore remain unresolved until that flow can run. No Meta webhook management mutation was attempted without a configured public callback and private verification token.

The current Instagram Login webhook guide specifies Live mode; a separate Messenger/Facebook Login guide describes role-scoped development events. This login-path distinction requires an actual permitted tester delivery check; it is not a reason to switch the app to Live automatically. No app-mode change was made. A local/synthetic challenge is not Meta verification, and synthetic signed fixtures are not real delivery.

### Requested capability matrix

| Capability | Result | Evidence / next requirement |
| --- | --- | --- |
| Business account | VERIFIED LIVE | Retained phase-1 `elk171736`, BUSINESS, professional ID17841422467399429; no rediscovery. |
| OAuth SmartTijara flow | BLOCKED | Missing app secrets, public redirect/equality and identified authenticated seller browser; state/cookie behavior VERIFIED LOCAL. |
| Token exchange | BLOCKED | Real authorization not executed; code/long-lived-token contracts VERIFIED LOCAL. Manual token not used as final integration credential. |
| Encrypted persistence | VERIFIED LOCAL | AES-GCM context/tamper tests and isolated SQL lifecycle; real OAuth credential persistence BLOCKED. |
| Image import | VERIFIED LOCAL | Existing importer writes synthetic IMAGE metadata with seller/integration ownership, timestamp and HTTPS checks; live persistence BLOCKED. |
| Reel import | VERIFIED LOCAL | Explicit REELS metadata retained in JSONB; provider VIDEO alone does not imply Reel; live persistence BLOCKED. |
| Idempotent reimport | VERIFIED LOCAL | Isolated PostgreSQL imports/reconnect retain stable integration/media IDs without duplicates or Product creation. |
| Story endpoint | VERIFIED LIVE | Retained phase-1 HTTP200/empty data; feature remains disabled. |
| Story content | NOT TESTED | No active Story sample available. |
| Carousel | NOT TESTED | No sample available; retained local normalization evidence does not imply live coverage. |
| Webhook verification | BLOCKED | No configured public callback/equality or running verification secret; no successful Meta GET challenge. |
| Real webhook delivery | BLOCKED | Callback/configuration and issuing-app mapping unresolved; no actual Meta-delivered event. |
| Inbound DM | BLOCKED | No verified callback and separate customer session; no test DM sent. Inbox/worker/SQL/Redis controls VERIFIED LOCAL. |
| Outbound DM | BLOCKED | No live inbound conversation or customer session; no reply sent. Existing send protection tested locally. |
| Disconnect | VERIFIED LOCAL | Ciphertext erased, actions blocked, integration/media/conversation/message history retained; live exercise deferred until DM validation. |
| Reconnect | VERIFIED LOCAL | Same seller/account/integration and stable media/history after isolated reconnect; real browser reconnect BLOCKED. |
| Tenant isolation | VERIFIED LOCAL | State binding, encryption context, SQL ownership/uniqueness and cross-seller history/account rejection; multi-seller live test NOT TESTED. |
| App Review | BLOCKED | Existing app development mode and NO_SUBMISSION; privacy/business/reviewer prerequisites remain outstanding. |
| Production readiness | BLOCKED | Real merchant OAuth/import/verified callback/DM delivery and review approval remain outstanding. Local gate success does not establish production readiness. |

Permissions remain separate from these flow results: basic effective capability **VERIFIED LIVE**; messages read capability **VERIFIED LIVE**, receive/send not yet verified; comments read capability **VERIFIED LIVE**, application behavior **NOT IMPLEMENTED / OUT OF V1**. Exact grant-list/expiry/app introspection remains separate and is not the reason for stopping enablement. Advanced Access has not been established.

### Required validation gates

| Command | Result |
| --- | --- |
| `cd api-gateway && mvn test` | VERIFIED LOCAL — 742 tests, 0 failures, 0 errors, 1 skipped manual RealtimeAuditHarness test. |
| `cd web-widget && npm run lint` | VERIFIED LOCAL — exit0. |
| `cd web-widget && npm run typecheck` | VERIFIED LOCAL — exit0. |
| `cd web-widget && npm run build` | VERIFIED LOCAL — exit0. |
| `git diff --check` | VERIFIED LOCAL — exit0. |
| `docker compose --progress=plain build api-gateway web-widget` | VERIFIED LOCAL — both images built, exit0; services not recreated or enabled. |

The focused metadata tests passed22/22 before the full gate; their count overlaps the full suite. No additional testing is represented as live provider evidence.

### Inputs needed to resume the authorized live sequence

1. An existing secure configuration location containing the correct Instagram product OAuth secret and parent Meta signing secret. Supply the location only; never paste values into chat.
2. The selected public development backend and dashboard origins, product-specific Meta redirect settings access, and matching frontend API configuration. Verify exact equality and cookie/CSRF behavior before setting `IG_ENABLED=true` or recreating development services.
3. The intended authenticated SmartTijara seller browser session and a separate customer Instagram account/session. Once configured, execute the existing real OAuth, import twice, Meta challenge, one customer DM, one takeover reply, then disconnect/reconnect in the user-authorized order. No account discovery, posts, carousel fixtures or unsolicited messages are needed.
4. Resolve issuing-app/subscription association using newly exchanged OAuth/app credentials before correcting a demonstrably unintended subscription. Preserve unrelated subscriptions.

Sanitized phase-2 evidence: [runtime source status](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/docs/validation/instagram/live-flow/local-configuration-status.json), [development DB baseline](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/docs/validation/instagram/live-flow/development-db-baseline.json), [current Meta MCP findings](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/docs/validation/instagram/live-flow/meta-readonly-current.json), [validation gates](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/docs/validation/instagram/live-flow/verification-gates.json).

Implementation changes: [feed API contract](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/main/java/com/smarttijara/instagram/InstagramApiClient.java:98), [JSONB normalizer](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/main/java/com/smarttijara/instagram/InstagramMediaService.java:102), [isolated lifecycle test](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/test/java/com/smarttijara/instagram/InstagramEnabledApplicationTest.java:125).

## Phase 3 — Cloudflare development tunnel validation

Checkpoint: 2026-10-03T23:52:10Z. Earlier phase evidence is retained. This phase uses the user-provided development origin `https://eos-towards-mile-met.trycloudflare.com`, not a production host. Account/media discovery was not repeated.

**Latest state: the local backend is healthy, but the public route is BLOCKED by HTTP530. Live OAuth/webhook work was stopped under the user's tunnel rule.** All required backend configuration is now present in the secure source and running development container; the earlier missing-app-secret blocker is superseded. Instagram and Stories remain disabled. A separate browser-origin/CSRF/state-cookie blocker and unverified product Meta redirect also remain.

### Tunnel checks before and after changes

Before changing configuration, both `GET http://127.0.0.1:8080/actuator/health/readiness` and the equivalent public Quick Tunnel path returned HTTP200, JSON `status=UP`, with matching responses. Local/public callback requests without authorization parameters also both returned the existing safe303 Settings redirect. This established matching observed Spring behavior before the development restart; no Meta configuration was changed.

After privately setting the exact backend redirect and recreating only the development `api-gateway`, the local readiness check returned HTTP200/UP and Docker reported the container running and healthy. The public readiness and webhook checks then returned HTTP530. A `cloudflared` process is present, but process presence alone does not prove that it serves this hostname or that its connector/routing is healthy. The cause and hostname mapping remain unresolved. No replacement tunnel/hostname was created, no tunnel process was restarted, and no Meta callback was configured after this failure.

| Checkpoint | LOCAL_BACKEND | PUBLIC_TUNNEL | Observation |
| --- | --- | --- | --- |
| Initial preflight | PASS | PASS | Both200/UP; matching Spring readiness and callback behavior. |
| Latest post-recreate check | PASS | FAIL | Local200/UP; public530. Latest result governs whether live tests may proceed. |

Plain webhook requests with `Accept: application/json` initially returned matching406 because the verification handler produces text/plain. This is content negotiation, not proof of a broken route. With `Accept: */*`, the latest local plain GET returned403 as expected for a disabled/unverified integration. The latest public GET returned530 before successful Spring handling could be established. No synthetic challenge was represented as real Meta verification.

### Required runtime variable audit

Only CONFIGURED/MISSING/INVALID classifications were returned for sensitive values. Source and running-container checks now agree on the required non-secret values and presence/format requirements:

| VARIABLE | STATUS |
| --- | --- |
| IG_APP_ID | CONFIGURED |
| IG_APP_SECRET | CONFIGURED |
| META_APP_SECRET | CONFIGURED |
| IG_GRAPH_API_VERSION | CONFIGURED |
| IG_REDIRECT_URI | CONFIGURED |
| IG_SETTINGS_URI | CONFIGURED |
| IG_WEBHOOK_VERIFY_TOKEN | CONFIGURED |
| IG_ENCRYPTION_KEY | CONFIGURED |
| IG_ENABLED | CONFIGURED |
| IG_STORIES_ENABLED | CONFIGURED |

`IG_APP_ID` matches the existing Instagram product ID1077109891836051, the version is `v26.0`, the Settings return is `http://localhost:3000/dashboard/settings`, and the encryption key privately decodes to32 bytes. Secret presence does not independently establish that a future Instagram OAuth exchange will succeed. The parent Meta signing credential did authenticate a read-only metadata request for the expected parent app (HTTP200).

The existing private verification/encryption values were retained. The only source configuration edits in this phase set the requested non-secret `IG_REDIRECT_URI` and explicitly retained both flags false. The ignored root `.env` remains owner-readable/writable only. The new configuration was loaded with `docker compose -f docker-compose.yml up -d --no-deps api-gateway`; no production service or compose file was used. No Instagram configuration error was observed in privately inspected startup logs, which were not displayed. An enabled integration startup has not been claimed: `IG_ENABLED=false` remains the actual source/runtime state.

### Redirect equality

| Component | Result |
| --- | --- |
| BACKEND_REDIRECT | `https://eos-towards-mile-met.trycloudflare.com/api/integrations/instagram/callback` — source and running container match. |
| Spring callback | Existing GET `/api/integrations/instagram/callback` — exact path match, no alternate endpoint or query workaround. |
| META_REDIRECT | BLOCKED — product-specific Business Login value has not been inspected in an authenticated dashboard. |
| MATCH | BLOCKED — backend/Spring equality established; Meta/backend equality is unverified, not an asserted mismatch. |

MCP still exposes generic parent settings rather than the product-specific Business Login redirect. The existing Meta app dashboard was opened safely in Codex and requires manual sign-in. No password, OAuth code or secret was requested; the tab is retained for user handoff with secrets to remain masked.

### Frontend origin and cookie contract

The local frontend `.env.local` uses `NEXT_PUBLIC_API_URL=http://localhost:8080`; the root compose build variable is absent and also defaults to that origin. The value is inlined at build time, so restarting the existing image does not change it. It does not meet the requested public-origin Connect requirement.

Simply changing it globally would break the existing security contract for the specified localhost UI/public API topology: `lib/api.ts` obtains the CSRF header from the frontend's `document.cookie`, which cannot read the public backend's host-scoped XSRF cookie. The OAuth state cookie is explicitly host-only, Secure, HttpOnly and SameSite=Lax. Lax cookies cannot be set by cross-site subresource responses, so a localhost Axios Connect request cannot establish the required public-host state cookie. The later top-level Meta GET callback cannot repair a failed Connect handshake. CORS permission does not share cookie jars.

No SameSite, HttpOnly, Secure, state or CSRF control was weakened, and no unrelated frontend networking was changed. A single browser-visible development origin for the existing dashboard and API is the concrete safe routing alternative; this changes the user's specified browser topology and remains pending their choice. No proxy or new integration path was installed. The available SmartTijara browser session displayed the sign-in screen, so an authenticated seller is not yet available there. The seller and separate customer account selection remain pending.

Primary cookie evidence: [HTTPWG cookie specification, SameSite](https://httpwg.org/http-extensions/draft-ietf-httpbis-rfc6265bis.html#section-4.1.2.7). Implementation evidence: [frontend CSRF handling](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/lib/api.ts:28), [request header handling](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/lib/api.ts:399), [OAuth cookie contract](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/main/java/com/smarttijara/instagram/InstagramIntegrationController.java:70), [build-time API origin](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/docker-compose.yml:290).

### Read-only Meta checks with the newly configured secure source

The parent app metadata read returned HTTP200 and SmartTijara Dev for833060056537726 using its privately derived app credential. The documented Debug Token request returned HTTP400/code2, including one bounded retry; exact grants, expiry and issuing-app identity therefore remain unresolved, without exposing raw errors or credentials. Metadata reads for1077109891836051 and18119286322748914 returned code100/subcode33; restricted/inaccessible metadata is not proof that the previous subscription belongs to an unintended app. A product credential tried against the Facebook Graph metadata path was rejected; that different API path is not validation of the Instagram OAuth exchange secret.

Current MCP still shows zero parent webhook subscriptions and cannot certify the product redirect. No account/media reads, subscription deletion/change, app creation, App Review submission or app publication occurred. The manual Instagram test token was used only for read-only introspection, never as a persisted final integration credential.

### Requested A–T results

| Capability | Result | Evidence / limitation |
| --- | --- | --- |
| A. Local backend reachability | VERIFIED LOCAL | HTTP200/UP after development recreate; container running/healthy. |
| B. Cloudflare backend reachability | BLOCKED | Initially200/UP, latest readiness530; live tests stopped. |
| C. Runtime configuration | VERIFIED LOCAL | Required source/runtime variables CONFIGURED; exact backend redirect and key format verified privately. |
| D. Redirect URI exact match | BLOCKED | Backend/Spring exact match; Meta product value requires authenticated dashboard verification. |
| E. Frontend public API origin | BLOCKED | Current localhost API value; prescribed cross-site flow conflicts with existing CSRF/state cookies. |
| F. IG_ENABLED state | VERIFIED LOCAL | False in secure source and running development container; Stories also false. |
| G. OAuth result | BLOCKED | Tunnel530, frontend topology, Meta redirect and authenticated seller unresolved; no real code exchange attempted. |
| H. Account verified | VERIFIED LIVE | Retained prior Business/profile evidence for elk171736 and ID17841422467399429; fresh OAuth-returned identity NOT TESTED. |
| I. Encrypted persistence | VERIFIED LOCAL | Passing isolated SQL/AES-GCM lifecycle; real seller OAuth credential persistence BLOCKED. |
| J. First import | BLOCKED | Real seller not connected; existing local image/Reel metadata tests pass. |
| K. Second/idempotent import | BLOCKED | Real first import unavailable; isolated PostgreSQL repeated-import evidence VERIFIED LOCAL. |
| L. Webhook callback reachability | BLOCKED | Local plain GET403; latest public530. Handler/path exists locally; no successful latest public delivery. |
| M. Meta webhook challenge | BLOCKED | No authenticated dashboard/verified public callback and integration disabled; no successful Meta challenge. |
| N. Real webhook delivery | BLOCKED | No actual Meta-delivered signed event/inbox/worker/SSE/UI evidence. |
| O. Inbound DM | BLOCKED | Predecessors and separate customer session unresolved; zero test DMs sent. |
| P. Outbound DM | BLOCKED | No live inbound conversation; zero test replies sent. |
| Q. Disconnect | NOT TESTED | Live lifecycle deferred until successful DM validation; prior local erasure/history/action tests pass. |
| R. Reconnect | NOT TESTED | No live connection/disconnect; prior local ownership/dedup/history test passes. |
| S. Tests/build results | VERIFIED LOCAL | All required commands actually rerun successfully after configuration change. |
| T. Remaining blockers | BLOCKED | Restore this public route; choose a security-compatible browser topology; verify product redirect; sign in as the intended seller and select the customer account. |

### Rerun quality gates

- `cd api-gateway && mvn test`:742 tests,0 failures,0 errors,1 skipped manual harness; exit0.
- `cd web-widget && npm run lint`: exit0.
- `cd web-widget && npm run typecheck`: exit0.
- `cd web-widget && npm run build`: exit0.
- `git diff --check`: exit0.
- `docker compose --progress=plain build api-gateway web-widget`: both images built; exit0. Cached Docker layers do not mean the build command was omitted.

No live account content, final integration credential, merchant import, DMs or comments were modified. If the Quick Tunnel hostname changes, stop and update the backend redirect, frontend API routing, Meta product redirect and Meta webhook callback consistently before resuming. This development checkpoint does not establish production readiness.

Sanitized evidence: [pre-recreate route/runtime checks](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/docs/validation/instagram/live-tunnel/tunnel-and-runtime.json), [source configuration status](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/docs/validation/instagram/live-tunnel/configuration-status.json), [latest readiness/runtime](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/docs/validation/instagram/live-tunnel/post-recreate-readiness-and-runtime.json), [process presence](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/docs/validation/instagram/live-tunnel/tunnel-process-presence.json), [actual gate results](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/docs/validation/instagram/live-tunnel/verification-gates.json), [Meta introspection](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/docs/validation/instagram/live-flow/meta-tunnel-introspection.json), [MCP settings](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/docs/validation/instagram/live-flow/meta-tunnel-current.json).

## Phase 4 — same-origin Caddy / final OAuth checkpoint

Date:2026-10-04, Africa/Casablanca. New user-provided public development origin: `https://carb-bizarre-ocean-pensions.trycloudflare.com`. Previous evidence is preserved; previous hostname/disabled-state findings are historical. The latest attachment ends mid-sentence in section11; its complete same-origin requirements and the previously authorized integration sequence were used without inventing additional instructions.

**Real OAuth remains BLOCKED.** All six initial reachability checks passed through the new topology, and the runtime configuration is now correct and enabled in development. Two verified Caddy defects were fixed. During the later post-fix checks the public host became unavailable to this session: DNS lookup for the exact supplied hostname failed (errno8). Under the user's STOP rule, no live OAuth, Meta configuration, import or message operation followed that failure. Hostname expiration/change is not assumed; the failed lookup must be resolved first.

### Initial service and routing verification

All checks were unauthenticated GETs, with raw bodies/cookies withheld from the report:

| Capability | Initial evidence |
| --- | --- |
| Next.js `127.0.0.1:3000/auth/login` | HTTP200, Next.js/SmartTijara response. |
| Spring `127.0.0.1:8080/actuator/health/readiness` | HTTP200, UP. |
| Caddy `127.0.0.1:8765/auth/login` | HTTP200, Next.js response, Caddy header. |
| Caddy `127.0.0.1:8765/actuator/health/readiness` | HTTP200, UP, Caddy header. |
| Public `/auth/login` | HTTP200, Next.js response through Caddy. |
| Public `/actuator/health/readiness` | HTTP200, UP through Caddy. |

The existing Caddy `handle` routing preserves backend path prefixes. The actual running frontend's served login bundle embeds the public Cloudflare API origin and no localhost API-origin match. The workspace `.next` and frontend `.env.local` were stale relative to that running container, so no runtime conclusion was drawn from them. Build/runtime API-origin consistency is verified at the served-bundle level; a real browser Connect request is still NOT TESTED.

### Verified minimal Caddy fixes

Before real login, two concrete blockers were independently reproduced:

1. Frontend CSRF warmup requests `/health`. Spring returned200 and an XSRF cookie, while Caddy/public `/health` returned404 without that cookie because it was routed to Next.js.
2. Spring produced a Secure XSRF cookie when receiving public HTTPS forwarding headers directly, but lost that Secure attribute through Caddy. The proxy did not trust the local cloudflared peer's forwarding information. This also affects existing JWT issuance through `request.isSecure()`.

Only [Caddyfile.dev](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/Caddyfile.dev:1) was edited. The exact `/health` path was added to the existing backend matcher; `/api/*`, `/actuator/*`, `/oauth2/*` and `/login/oauth2/*` were retained. For listener8765, forwarding trust is limited to127.0.0.1/32 and::1/128 with strict client-IP parsing. Existing user routing/comments and staged content were preserved. No Instagram service/controller, OAuth library, database architecture, SSE implementation or cookie/CSRF/state protection was changed.

Caddy v2.11.7 configuration validation and adaptation succeeded, confirming only the two loopback trust CIDRs. The existing development proxy was reloaded successfully without recreating the tunnel. Post-fix local `/health` returns200 through Caddy and the HTTPS-forwarded probe returns an XSRF cookie with Secure=true. Cookie values were never displayed or stored in evidence. This is VERIFIED LOCAL; the actual post-fix public cookie behavior remains BLOCKED by hostname reachability.

Primary configuration sources: [Caddy global server options](https://caddyserver.com/docs/caddyfile/options), [Caddy reverse-proxy forwarding behavior](https://caddyserver.com/docs/caddyfile/directives/reverse_proxy).

### Source and running Instagram configuration

| VARIABLE | STATUS |
| --- | --- |
| IG_ENABLED | CONFIGURED |
| IG_APP_ID | CONFIGURED |
| IG_APP_SECRET | CONFIGURED |
| IG_GRAPH_API_VERSION | CONFIGURED |
| IG_REDIRECT_URI | CONFIGURED |
| IG_SETTINGS_URI | CONFIGURED |
| IG_WEBHOOK_VERIFY_TOKEN | CONFIGURED |
| META_APP_SECRET | CONFIGURED |
| IG_ENCRYPTION_KEY | CONFIGURED |
| IG_STORIES_ENABLED | CONFIGURED |

SOURCE IG_ENABLED=true; RUNTIME IG_ENABLED=true. SOURCE/RUNTIME IG_STORIES_ENABLED=false. All source/runtime values agree. The required non-secret values match the supplied product ID1077109891836051, versionv26.0, public callback `/api/integrations/instagram/callback` and public Settings `/dashboard/settings`. The encryption key passes strict Base64 decoding to32 bytes. Sensitive values were inspected privately and reported only by presence/format classification; this does not prove a future provider OAuth exchange will succeed. These source/runtime values were already set by the user; this run did not change or re-enable them.

### Meta access and latest blocker

Meta Social Technologies tools are not exposed in the current available tool catalog, so this run does not claim a successful Meta MCP verification. A browser attempt to access the existing parent app displayed Meta's sign-in screen during navigation recovery. Exact product Business Login redirect equality remains unverified and requires manual authenticated dashboard access with secrets masked. No Meta app setting, subscription, app mode or App Review submission was changed.

The later public `/health` and readiness requests failed with URL connection errors. A host-level DNS-only diagnosis then failed for `carb-bizarre-ocean-pensions.trycloudflare.com`, errno8. The initial200 evidence is retained but does not override the latest failure. No replacement hostname was invented or tunnel restarted. If a different Quick Tunnel hostname is supplied, frontend API origin, backend redirect/Settings and Meta redirect/webhook configuration must be made consistent before live OAuth resumes.

### Current capability results

| Capability | Result | Evidence / limitation |
| --- | --- | --- |
| Local Next/Spring services | VERIFIED LOCAL | Required local login and readiness checks200/UP. |
| Local Caddy frontend/backend routing | VERIFIED LOCAL | Required8765 checks200; backend paths preserved. |
| Public development origin | BLOCKED | Initial frontend/backend200 through Caddy; latest hostname DNS lookup fails. |
| CSRF warmup routing | VERIFIED LOCAL | Fixed exact `/health` route now200 with XSRF cookie through Caddy. |
| Secure forwarded cookie handling | VERIFIED LOCAL | HTTPS-forwarded local Caddy probe yields Secure=true; public post-fix probe unavailable. |
| Actual served frontend API origin | VERIFIED LOCAL | Running login JS embeds the public origin; workspace build output not substituted for runtime evidence. |
| Real browser Connect network behavior | NOT TESTED | Public hostname and authenticated seller/Meta access prerequisites unresolved. |
| Required source/runtime configuration | VERIFIED LOCAL | All10 variables CONFIGURED, matching values/key format; dev enabled, Stories disabled. |
| Backend/Spring redirect equality | VERIFIED LOCAL | Exact public callback origin/path; no alternate callback. |
| Meta product redirect equality | BLOCKED | Needs authenticated Business Login settings; no current capable Meta MCP tool exposed. |
| Real SmartTijara OAuth/account return | BLOCKED | No real callback/code exchange or fresh OAuth-returned identity verified. |
| Long-lived/encrypted live credential | BLOCKED | No new OAuth credential persisted by this run; retained synthetic encryption/exchange tests are local evidence. |
| Real image/Reel import and reimport | BLOCKED | No connected authenticated seller flow executed by this run; local JSONB/idempotency tests pass. |
| Real Meta webhook challenge/delivery | BLOCKED | No current working public route or successful Meta challenge/event delivery. |
| Inbound/outbound DM | BLOCKED | No messages sent; callback/inbound conversation/customer session prerequisites unresolved. |
| Live disconnect/reconnect | NOT TESTED | Deferred until prior live flow and DM validation succeed; local lifecycle regression passes. |
| Tests/builds | VERIFIED LOCAL | All required gates executed successfully after Caddy fixes. |
| Production readiness | BLOCKED | Development preflight/local tests do not establish real OAuth/delivery or production approval. |

The manual Instagram test token was not used by this run as a final integration credential. No account/media rediscovery, provider writes, live merchant import or database credential inspection was performed. The previously verified Business account/media evidence remains historical live evidence, not a substitute for the fresh real OAuth result required here.

### Executed gates and next concrete steps

`mvn test`:742 tests,0 failures,0 errors,1 skipped manual harness. Frontend lint/typecheck/build, `git diff --check`, Caddy validate/reload and `docker compose --progress=plain build api-gateway web-widget` all exited0. Temporary raw local build logs were removed after the status/count summary was saved. The generated TypeScript build cache was restored; no user source/staged changes were reverted.

Restore reachability for the exact public origin, or supply its replacement. Then repeat public readiness and Secure-cookie checks, manually sign in to the public SmartTijara application as the intended seller, and authenticate the existing Meta dashboard to verify the exact Business Login redirect. At Meta/Instagram login or consent, the user completes that specific step manually. Only after these prerequisites may the existing Connect → callback → exchange → encrypted store → import/delivery sequence be verified.

Evidence: [initial six checks](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/docs/validation/instagram/final-oauth/initial-reachability.json), [private runtime audit](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/docs/validation/instagram/final-oauth/runtime-audit.json), [Caddy reload](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/docs/validation/instagram/final-oauth/caddy-reload.json), [post-fix routing/cookie checks](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/docs/validation/instagram/final-oauth/post-fix-proxy-cookies.json), [latest DNS diagnosis](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/docs/validation/instagram/final-oauth/latest-public-dns.json), [executed gate summary](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/docs/validation/instagram/final-oauth/verification-gates.json).
