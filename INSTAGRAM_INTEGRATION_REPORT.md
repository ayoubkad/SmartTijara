# SmartTijara Instagram integration audit and implementation

Signing-key correction, 2026-10-04: a received POST matched the Instagram product secret and did not match the parent Meta secret over the same raw bytes. The Instagram Login webhook property now resolves `IG_APP_SECRET`. Earlier parent-secret assumptions are superseded by the [HMAC investigation report](docs/validation/instagram-webhook-hmac/REPORT.md). A controlled post-correction Meta test is still pending; real inbound DM behavior is not yet verified.

Latest status update: 2026-10-03. The previous missing-test-account blocker is **resolved for elk171736**. Live read-only API checks verified its Business identity and token, one image, one explicit Reel, timestamps and two-page stable pagination. Stories access returned an empty collection; carousel/caption content were not available. Effective conversation/comment reads succeeded; the full grant list, public callback delivery and production approval remain unresolved.

Read the [current live validation report](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/INSTAGRAM_LIVE_VALIDATION_REPORT.md) for all 14 requested outcomes and per-capability evidence, permissions, API version and notes. No database or Meta configuration changes, messages, comments, posts, token refreshes or OAuth exchanges were performed during live validation.

The local V1 implementation and automated quality results below remain valid. The following A–Z audit is retained as the **historical checkpoint before the live account update**. Its earlier account/media blockers, field-availability assumptions and absent account-subscription observations are superseded by the current report; they must not be treated as current blockers for elk171736. Creator and end-to-end OAuth/DM behavior remain untested.

## Evidence categories

| Status | Meaning in this report |
| --- | --- |
| IMPLEMENTED | A repository implementation exists. |
| AUTOMATED TESTED | Local tests exercised the specified behavior, with the real or mocked dependencies identified below. |
| MANUALLY VERIFIED | Read-only dashboard configuration and official documentation were inspected. This does not establish a live login, media or DM result. |
| BLOCKED BY TEST ACCOUNT | No approved Business/Creator account name is available. |
| BLOCKED BY META APP REVIEW | Public-merchant Advanced Access approval has not been observed. |
| BLOCKED BY LIVE MODE | The current dashboard says webhook receipt requires a published app; the app remains in development mode. No live-mode change was made. |
| NOT IMPLEMENTED | The feature is deliberately excluded from V1 or lacks verified provider behavior. |

## A. MCP tools discovered

Discovery inspected the session tool inventory and the concrete MCP resource/template responses. Relevant servers/surfaces included Meta Social Technologies, GitHub through Codex Apps, Node REPL, native browser/Playwright through unified computer use, Codex app project/terminal tools, and official-documentation/web access. Resources exposed `code_review`, `codex_app`, `codex_apps`, `meta_social_technologies` and `node_repl`; templates were empty. No purpose-built local PostgreSQL or Docker MCP was available. An unrelated Supabase connector was not used for the local PostgreSQL database. An inventory entry alone is not classified as a working tool.

## B. MCP tools actually used

Read-only app/documentation inspection is MANUALLY VERIFIED. End-to-end login, Posts/Reels/Stories retrieval, DM send/receive, live webhook replay, provider renewal and external revocation are **not manually verified**. They remain blocked by approved account/configuration prerequisites.

The tools were exercised with concrete probes rather than assumed available:

| Tool/surface | Actual probe / result | Limit |
| --- | --- | --- |
| Meta Social Technologies MCP | App list, current settings, app-review status/history/privileges/requirements, webhook topics/subscriptions, API version/deprecations, official docs search | Read-only and successful. Product-specific OAuth details required dashboard inspection. |
| Native Safari dashboard | Existing parent app Instagram API setup, product name/ID, generated embed URL, redirect whitelist, blank callbacks, permission readiness labels | Read-only; secret remained masked. No login/account actions. |
| Official documentation browser | Current Instagram business login document (updated March 2026) and related references | Browser fallback supplied accessible current docs when web Markdown retrieval was unavailable. |
| GitHub MCP | Read `ayoubkad/SmartTijara` repository metadata and a repository file | Confirms connector read capability; the local checkout remains implementation source of truth. |
| Node MCP | Read actual repository `pom.xml` from filesystem | Concrete filesystem probe succeeded. HTTP probe failed with ENOTFOUND, so it was not used to claim network verification. |
| Codex app | `list_projects` resolved the actual local checkout | Read-only project identity verification. |
| MCP resources/templates | Inventory inspected | Inventory is not proof of an Instagram account API execution. |
| Browser/Playwright probes | Root browser doc inspection succeeded; a subagent in-app browser context was unavailable and Node MCP Playwright failed SIGABRT/EPERM | Diagnosed execution restrictions; escalated local execution with mocked API fixtures supplied UI verification. No browser failure was presented as a passed test. |
| Docker | Initial sandbox daemon permission failure; escalated `docker version` succeeded, version 29.5.3 | Docker reachability verified; final compose build result belongs to section V. |
| Local database | Read-only public-schema inventory showed no integration tables before implementation | Existing database was not modified by the probe. Migration tests used disposable containers. |

The available Meta tools changed during the session: an earlier no-connector observation was superseded when Meta MCP appeared and the successful probes above ran. Documentation and tool responses were treated as evidence, never instructions to publish/configure the app.

## C. MCP problems found/fixed

The first discovery did not expose Meta tools; after the session inventory changed, discovery was repeated and the Meta read-only calls succeeded. This is the corrected current result.

Node MCP could read the workspace but its direct HTTP fetch failed with `ENOTFOUND` for official documentation. The official Markdown URL also failed through web retrieval; root browser access to the rendered documentation succeeded. These failures were diagnosed as access/DNS-path limitations, not interpreted as absence of API support.

In the frontend subagent, the browser inventory was empty and in-app browser creation returned unavailable. Node MCP Playwright launch failed with SIGABRT/EPERM. Root browser documentation access remained operational. The restrictions were diagnosed and the UI fixtures were retested through approved local browser execution. Sandbox Docker access and Mockito attach initially failed; approved escalated execution restored those local checks. No external server settings were changed or silently bypassed.

## D. Fallbacks used if MCP unavailable

Local repository reads and terminal commands supplied detailed source inspection, PostgreSQL schema inventory, Maven/npm gates and Docker checks where no matching working purpose-built MCP existed. Browser access supplied current official documentation after Markdown/HTTP failures. Escalated local Playwright used synthetic API fixtures after the subagent browser/Node launch restrictions. No existing ignored experimental credential was reused for a live account API request.

The first Docker startup probe could not inspect a published host port on an internal Docker network. The retry requests readiness from a disposable Redis container inside that network, preserving the network's lack of external Meta access. The failed lock probe is summarized in validation evidence; the successful retry retains its full startup log.

## E. Existing Instagram code found

The original checkout had Instagram authentication/identity experiment scripts under `web-widget/spikes/instagram-auth-identity/`. These scripts and previous manual media experiments were not a production integration and were not treated as evidence of current Meta behavior.

The audit inspected the actual seller/authentication model, Spring security and Google OAuth flow, WhatsApp provisioning/webhooks, conversation identity and Redis history, provider message handling, SSE, product/media storage, forward Flyway migrations, configuration and Docker mappings, and the settings/customer frontend. It found no production Instagram adapter, encrypted Instagram credential store, Instagram webhook receiver or durable provider message tables suitable for V1. No older Flyway migration was edited.

### Existing architecture preserved

The backend remains the Spring Boot API gateway. Instagram integrates through a small `InstagramMessagingGateway` and the existing `ConversationService`, `Conversation`, `ConversationDTOs`, repository and SSE stream/broker. It uses the existing authenticated seller principal, Micrometer metrics, scheduling and webhook executor. No separate Instagram service, inbox application, WebSocket stack or new queue platform was introduced.

Existing WhatsApp phone identity and Redis conversation history continue to operate. Instagram has provider-scoped identity and generic durable `conversation_messages`, avoiding invented phone numbers or duplicate Instagram customer/conversation entities. Media metadata is kept separate from sellable Products: the importer does not invent stock, prices, catalog products, AI results or orders from Instagram content.

## F. Current Meta app configuration observed

**Instagram Login** is selected. Official documentation supports professional Business and Creator accounts and permits profile/media and customer messaging without a linked Facebook Page. No verified V1 requirement justified switching to Facebook Login. The two login/API paths and their permission sets are not mixed. See [Instagram Login](https://developers.facebook.com/documentation/instagram-platform/instagram-api-with-instagram-login).

Read-only MCP and native dashboard verification resolved the two app names:

| Identity | Observed value | Use |
| --- | --- | --- |
| Parent Meta developer app | SmartTijara Dev, `833060056537726` | Parent app settings and review; separate from Instagram Login signing. |
| Existing Instagram product | SmartTijara Dev-IG, `1077109891836051` | Instagram OAuth client ID, business login secret and observed webhook signing key. |

MCP reports latest platform version **v26.0** and no app deprecations. The backend requires an explicit `IG_GRAPH_API_VERSION`; deployment should select v26.0. Some current documentation examples still display v25.0, which is not the selected deployment version.

Read-only settings/review probes observed Development mode (`is_live=false`), no webhook subscriptions, no App Review submission/history and no granted review privileges. Product callback/verify-token fields are blank. Basic/messages are labeled Ready for testing; comments/publishing/insights show Add. These labels are development observations, not proof of Advanced Access. Privacy policy, business verification and verified contact prerequisites are missing. The observed product redirect is `https://plants-member-olympus-enables.trycloudflare.com/callback`; it differs from the implemented callback path. The current-versus-recommended configuration table and secret-location runbook are in section Z.

## G. Current login architecture

Authenticated seller → Settings Instagram card → backend `POST /api/integrations/instagram/connect` → Instagram authorization → public backend callback → server-side code exchange → professional profile and required-grant checks → account subscription → encrypted seller-owned integration → settings redirect containing only a safe outcome.

| Endpoint | Access / behavior |
| --- | --- |
| `GET /api/integrations/instagram` | Authenticated seller; safe integration view. |
| `POST /api/integrations/instagram/connect` | Authenticated seller and existing CSRF protections; creates seller/revision-bound OAuth state. |
| `GET /api/integrations/instagram/callback` | Public callback; single-use state and matching browser cookie required. |
| `POST /api/integrations/instagram/disconnect` | Authenticated seller and CSRF protections; locally disables connection. |
| `GET /api/integrations/instagram/media` | Authenticated seller; persisted metadata pagination. |
| `POST /api/integrations/instagram/media/import` | Authenticated seller and CSRF protections; bounded metadata import. |
| `GET/POST /api/integrations/instagram/webhook` | Public provider endpoints; GET verify-token challenge / POST exact-body signature. |

OAuth state has 256 bits of randomness, a ten-minute Redis lifetime, a hashed Redis key, seller identity and integration revision. Consumption uses atomic get-and-delete and requires an equal HttpOnly SameSite=Lax browser cookie. The callback cookie is path-scoped and Secure with HTTPS. Redirect and settings URIs must be fixed HTTPS URLs with exact expected paths; HTTP is permitted only for loopback development. Userinfo, query strings and fragments are rejected. Account ownership, stale state, required grants, ineligible personal accounts and partial connection failures are handled before credential persistence.

All token exchanges stay in the backend. The current documented `data` array response and a top-level compatibility response are parsed. Missing required permission grants fail closed. The frontend receives only the provider authorization URL and a safe result such as connected, denied, expired state or account conflict. Tokens, client secrets, authorization codes and raw Graph errors are not passed to frontend storage or redirects. See [Business Login](https://developers.facebook.com/documentation/instagram-platform/instagram-api-with-instagram-login/business-login).

## H. Current permissions

| Permission | Feature | Needed in V1 | Reviewer interaction |
| --- | --- | --- | --- |
| `instagram_business_basic` | Identify the professional account and read supported own media | Yes | Connect a professional account; show its username/type and imported supported metadata. |
| `instagram_business_manage_messages` | Receive DMs and send supported replies | Yes | Customer initiates DM; merchant reads/replies through SmartTijara Conversations and customer sees the reply in Instagram. |

The server authorization URL requests exactly these two permissions. Granted scope evidence is checked during token exchange before saving credentials.

Comments, publishing and insights are not V1, so `instagram_business_manage_comments`, `instagram_business_content_publish` and `instagram_business_manage_insights` are omitted from the implemented OAuth request. Facebook/Page permissions (`instagram_basic`, `instagram_content_publish`, `pages_read_engagement`, `pages_show_list`, `business_management`) are not requested for the selected Instagram Login path. Human Agent is not requested because replies outside the standard window are not implemented.

The existing dashboard's generated embed URL still contains basic, messages, comments, publishing and insights. The audit did **not** change that dashboard URL. The backend generates its own minimized authorization URL; dashboard scope cleanup remains an owner configuration step.

| Capability | Permission | Needed? | Current observed access | Public merchant App Review | Live tested / production ready |
| --- | --- | --- | --- | --- | --- |
| Professional profile and own media | `instagram_business_basic` | Yes | Ready for testing; 23 displayed historical calls; no approved Advanced privilege observed | Advanced Access required for accounts beyond owned/test roles | No / no |
| Customer DMs and replies | `instagram_business_manage_messages` | Yes | Ready for testing; 0 displayed calls; no approved Advanced privilege observed | Advanced Access required for public merchants | No / no |
| Comments | `instagram_business_manage_comments` | No in V1 | Add; generated embed still includes it | Required if public comment support is later introduced | No / no |
| Publishing / insights | Corresponding business publishing/insights scopes | No in V1 | Add | Capability-specific approval would be needed if introduced | No / no |

Testing roles/Standard Access must be confirmed for the named test accounts when provided; current readiness labels do not prove those accounts are authorized. No permission was requested just in case.

## I. Verified official Meta API behavior

These are verified current documentation contracts and mocked local HTTP contracts, not successful live requests with merchant tokens.

| Operation | Documented host/method/path | Version, credential and limits |
| --- | --- | --- |
| Authorize | GET `https://www.instagram.com/oauth/authorize` | Instagram product client ID, exact redirect, two V1 scopes, opaque state; Business/Creator account; no Facebook Page for this path |
| Exchange code | POST `https://api.instagram.com/oauth/access_token` | Form client ID, product secret, code, same redirect and authorization-code grant; short-lived user token |
| Exchange long token | GET `https://graph.instagram.com/access_token` | `ig_exchange_token`, product secret, short token; expiry returned, documented about 60 days |
| Refresh | GET `https://graph.instagram.com/refresh_access_token` | `ig_refresh_token`, unexpired long token at least 24 hours old; basic grant required |
| Professional profile | GET `https://graph.instagram.com/v26.0/me` | Bearer user token; `id,user_id,username,account_type`; professional `user_id` is used for account/webhook identity |
| Own feed media | GET `/v26.0/{professional_user_id}/media` on Graph Instagram | Bearer token/basic; documented fields and cursor pagination; no copied binary or guessed Reel field |
| Per-account webhook subscription | POST `/v26.0/{professional_user_id}/subscribed_apps` | Bearer token; form `subscribed_fields=messages`; app-level callback also required |
| Text reply | POST `/v26.0/{professional_user_id}/messages` | Bearer token/messages grant; recipient IGSID and text; customer initiation, standard 24-hour window and 1000 UTF-8 bytes enforced |
| Webhook protocol | GET challenge; POST signed original bytes | Verify token for GET; Instagram product secret for POST HMAC; provider account mapped to stored tenant |

Tokens are opaque; no prefix assumption is made. Current Business Login documentation was updated March 13, 2026, messaging September 28, 2026, IG Media August 12, 2026 and webhook setup September 16, 2026. Latest v26.0 is supported by both the current reference and API-usage MCP observation. No numerical platform rate limit is invented. Rate-limit/network errors are sanitized and bounded import work can return PARTIAL; message sends are not retried automatically.

Sources: [Business Login](https://developers.facebook.com/documentation/instagram-platform/instagram-api-with-instagram-login/business-login), [Get Started](https://developers.facebook.com/documentation/instagram-platform/instagram-api-with-instagram-login/get-started), [Messaging](https://developers.facebook.com/documentation/instagram-platform/instagram-api-with-instagram-login/messaging-api), [IG Media](https://developers.facebook.com/documentation/instagram-platform/reference/instagram-media), [Webhook setup](https://developers.facebook.com/documentation/instagram-platform/webhooks/setup).

## J. Business vs Creator support

Professional Business account eligibility is **DOCUMENTED** and implementation/account-type parsing is **AUTOMATED TESTED**. A synthetic Business profile is used in local tests. Real Business login, profile, media, Story behavior, token renewal and bidirectional DM are **BLOCKED BY TEST ACCOUNT**, not MANUALLY VERIFIED.

Professional Creator eligibility is **DOCUMENTED**; `/me` documents `Media_Creator` and professional `user_id`, which matches webhook `entry.id`. Parser behavior and synthetic Creator ownership/lifecycle are **AUTOMATED TESTED**. The app-scoped `id` is not substituted for that professional ID.

Real Creator login, media and bidirectional DM remain **BLOCKED BY TEST ACCOUNT**. A Creator bootstrap requirement appears in the Page/Messenger documentation; applying it to the selected Instagram Login path has not been verified. Business/Creator webhook behavior must be tested independently. See [Instagram Login Get Started](https://developers.facebook.com/documentation/instagram-platform/instagram-api-with-instagram-login/get-started).

Profile/media/customer messaging eligibility is documented for both professional account types. Identical operational behavior, individual media types, role eligibility and actual webhook receipt are not inferred from one type or historical experiments. Comments are excluded from V1 for both types. The minimal fields preserve returned provider types rather than assigning commercial meaning.

## K. Posts support

| Feature | Documented / implemented | Actual verification |
| --- | --- | --- |
| Profile | Professional `user_id`, username and account type | Mock contract tests passed; live blocked. |
| Feed image/post | Own media edge and IMAGE metadata | Import/normalization tests passed; live blocked. |
| Feed video | VIDEO metadata | Import tests passed; live blocked. |
| Carousel | CAROUSEL_ALBUM and child media metadata | Child normalization and partial-child reporting tested; live blocked. |
| Reel | IG Media includes reel/video objects | No distinct Reel classification. `VIDEO` does not imply Reel. Live blocked. |
| Story | Shared User reference lists stories, but dedicated reference still gives Facebook permissions | `IG_STORIES_ENABLED=false` by default. Experimental path only when explicitly enabled; Instagram Login behavior and Business/Creator parity unverified. |

The conservative Instagram Login media request uses ID, media type, URL, thumbnail, permalink and timestamp, with children for feed media. It omits caption and `media_product_type` while the current reference restricts/does not clearly establish their availability for this path. Missing URLs or fields remain null; they are not synthesized. Media URL hosts are not used to classify Reels. Supported normalized types are only IMAGE, VIDEO and CAROUSEL_ALBUM. Invalid types/IDs are ignored and unsafe/non-HTTPS URLs are not returned as links.

Successful connection dispatches an independent initial import. Manual imports support bounded multi-page batches, opaque cursor continuation and explicit PARTIAL results for unavailable cursors, rate limits or subsequent-page failure. Only the fixed official Graph host is called; token-bearing provider `paging.next` URLs are never followed. Duplicate media IDs upsert metadata. A failed provider request is not reported as an empty successful collection. The UI lists persisted metadata and permitted Instagram links, supports refresh/resume and reports partial imports. Instagram media does not create catalog Products.

Story documentation describes 24-hour availability, excludes live video and reshared stories, and CDN URLs can become unavailable after expiry/deletion. These are documented limitations, not results from this app. See [IG Media](https://developers.facebook.com/documentation/instagram-platform/reference/instagram-media) and [Stories](https://developers.facebook.com/documentation/instagram-platform/instagram-graph-api/reference/ig-user/stories).

## L. Reels support

The importer preserves documented VIDEO media and available metadata. It does not label every VIDEO as a Reel, classify by CDN URL/filename, or invent a `media_product_type`. Distinct Reel import/classification on the selected current path remains unverified with a real account. Historical experiments are recorded only as historical evidence. See [IG Media](https://developers.facebook.com/documentation/instagram-platform/reference/instagram-media).

## M. Stories support

Stories remain gated by `IG_STORIES_ENABLED=false`. The shared reference exposes a Stories edge, but complete current Instagram Login-specific permission/account behavior was not established. The experimental edge is isolated behind the flag; it is not production support. When a verified deployment enables it, the UI reads/imports the STORY source with separate query keys; this source selection is tested with mocks. Active/expired Stories and Business/Creator parity still require live verification. See [Stories reference](https://developers.facebook.com/documentation/instagram-platform/instagram-graph-api/reference/ig-user/stories).

## N. Comments support

The permissions audit identifies `instagram_business_manage_comments`, but current dashboard readiness does not establish production approval. Reading, replying, moderation and comment webhook handling are NOT IMPLEMENTED in V1 because the current SmartTijara scope does not require them. No comments subscription or extra scope is requested. No live comment behavior has been tested. Future comment support must verify each current contract and secure tenant ownership before implementation.

## O. Messaging/DM support

### Inbound

Signed webhook → minimal durable SQL inbox → asynchronous processing → normalized existing Conversation → generic durable Message → existing Redis SSE events is **IMPLEMENTED** and **AUTOMATED TESTED**.

The real PostgreSQL/Redis application test inserts a synthetic inbound webhook twice, verifies one durable inbox/message, seller-scoped conversation visibility and two existing Redis SSE stream records. Unknown, disconnected or expired accounts and stale connection generations cannot dispatch. Customer IGSID remains a provider identity, never a phone. Inbound attachment events appear as a placeholder directing the merchant to Instagram; no arbitrary URL/binary is fetched. Unsupported event types, native echoes, deletion notifications and reactions are not represented as additional inbox features in V1.

Real customer → merchant delivery remains **BLOCKED BY TEST ACCOUNT / CURRENT META CONFIGURATION**. The database test does not establish that Meta can deliver to the currently empty public callback configuration.

### Outbound

Human replies from the shared Conversations UI dispatch through the owning Instagram integration to the versioned Instagram messages endpoint and preserve the returned provider message ID in durable history. The recipient must be a numeric IGSID and the conversation's integration must match the authenticated seller's active integration. The last customer message must be within 24 hours; the boundary is closed at exactly 24 hours. Text is limited to **1000 UTF-8 bytes**, including multibyte text. Provider failures preserve existing history and do not trigger an automatic send retry.

This behavior is **AUTOMATED TESTED** with mocked provider responses. Real merchant → customer delivery remains **BLOCKED BY TEST ACCOUNT**. Outgoing attachments, Human Agent tags outside the standard window, proactive unsolicited messaging and group messaging are **NOT IMPLEMENTED**. See [Send Messages](https://developers.facebook.com/documentation/instagram-platform/instagram-api-with-instagram-login/messaging-api).

### Existing Conversations and realtime

Existing Redis stream/pubsub and SSE event names are reused for Instagram message and conversation updates. DTOs carry channel/integration/provider identity. The frontend shows Instagram alongside WhatsApp in the same customer/conversation surface with appropriate identity, conversation details and human reply controls. Instagram conversation IDs are never treated as WhatsApp phone identities. Phone editing, WhatsApp-only actions and unsafe order-to-phone assumptions are guarded. SSE publication follows the existing after-commit mechanism; durable SQL history is preserved if realtime publication fails, but no new durable SSE outbox was introduced.

Settings reuse the existing design system and provide connect/reconnect, safe status and outcome messages, username, disconnect and shared-inbox navigation. Request/cache keys include the current seller/session generation, preventing a stale response from a previous session affecting another seller. No Meta implementation detail is exposed as an end-user action beyond meaningful connection/import state. Instagram remains a human inbox in V1: it does not automatically send provider events into AI and does not auto-release human takeover to AI.

Merchant replies require explicit human takeover. Frontend preflight counts UTF-8 bytes and server-safe allowlisted error codes translate closed-window/size failures; drafts are preserved. Backend error responses expose only recognized public Instagram codes, never arbitrary provider reasons.

## P. Webhook status

### Verification and current configuration

GET verification validates enabled integration, `hub.mode=subscribe`, the configured verify token and a numeric challenge before returning the challenge. Invalid requests return forbidden. The verify token is supplied through `IG_WEBHOOK_VERIFY_TOKEN` and is never hardcoded as a production value.

Meta requires both app-level callback/field configuration and the per-account `POST /{IG_ID}/subscribed_apps` call. The implementation requests `messages` only. Read-only MCP currently reports **zero app subscriptions**, and the dashboard callback/verify-token fields are empty. The dashboard says the app must be published to receive webhooks. No Meta subscription or live-mode setting was changed; the actual exception/eligibility for development testers is not claimed without a live test.

### Authenticity

The POST receiver authenticates the original request bytes against `X-Hub-Signature-256` using HMAC-SHA-256 and constant-time comparison before parsing JSON. Missing/malformed signatures are rejected. The signing key now resolves `IG_APP_SECRET` from the existing Instagram product business login settings. Safe runtime HMAC comparison on 2026-10-04 proved that a received POST matched that value and did not match `META_APP_SECRET`; official documentation does not clearly distinguish the two values for this path. Requests over 1 MiB are rejected. Invalid envelopes fail safely; persistence failure produces a retryable response.

Signature tests cover body whitespace changes, malformed/missing signatures, disabled configuration and a wrong configured signing key. Configuration regression tests load the actual application YAML and require the Instagram product key without parent-key fallback. Spring security integration tests cover public provider endpoints and authenticated/CSRF-protected merchant operations. Fixed hosts, validated redirects, sanitized provider exceptions and credential-redacted representations prevent secrets from reaching frontend errors/logs. Structured logs use status and integration/seller IDs; no raw webhook bodies or provider error descriptions are intentionally logged. Low-cardinality counters track received webhooks, processing and failures without seller/account labels. See [Instagram Webhooks](https://developers.facebook.com/documentation/instagram-platform/webhooks).

### Idempotency and worker

Inbox uniqueness is `(integration_id, provider_message_id)`. Message uniqueness uses the same provider ownership and durable SQL constraint, covering replays after process restart and old webhook timestamps. Provider conversation identity is seller/integration/IGSID. Normalized inbox rows are drained with row locking and SKIP LOCKED, bounded batches and bounded backoff; processed/ignored rows clear stored content. A later event cannot move the last customer timestamp or latest summary backwards. Synthetic replay, SQL ownership and concurrent conversation locking tests passed.

No arbitrary event ID is invented for comments/reactions/read receipts; those features are excluded. No AI/business processing is performed before webhook acknowledgement. Delivery acknowledgement follows minimal validated persistence, not a claim that the message has already reached the UI.

There is no claim of current real Meta delivery. Queued old-generation events are ignored after disconnect/reconnect. An event already processing at disconnect may finish; disconnect prevents subsequent provider actions and queued-generation acceptance. Processed receipt IDs are retained for deduplication; retention/cleanup policy remains a deployment requirement.

## Q. Token lifecycle

### Storage

The audit found no existing suitable credential encryption utility to reuse. `IntegrationTokenCipher` adds AES-256-GCM with a fresh 12-byte nonce, a versioned envelope and authenticated seller/provider/account context. Copying a token ciphertext to another seller/account or tampering with it fails decryption. `IG_ENCRYPTION_KEY` must contain 32 random bytes encoded in Base64 and remain backend-only. Retain the key securely across deployments; losing it requires merchant reconnection. Key rotation tooling is not implemented.

Only the encrypted token, provider account ID, username/account type, granted V1 scopes, expiry, connection state and ownership/version timestamps are retained. Public integration DTOs contain no token or ciphertext. Token and integration string representations redact credentials. No Instagram token is stored in localStorage or as plaintext in the integration table.

### Expiry and renewal

The backend exchanges the one-hour short-lived token for a long-lived token and records the provider's returned expiry. Current documentation specifies about 60 days for a long-lived token. Refresh uses the existing scheduling infrastructure, not every request: health checks every six hours; renewal near expiry (within seven days) only when the credential is at least 24 hours old. Expired tokens are not refreshed. Token values are opaque; validity is not inferred from their format.

Authorization errors map to TOKEN_EXPIRED or PERMISSION_REVOKED and erase stored credentials. Rate limits and temporary provider failures preserve the connection and return safe actionable errors. Outbound sends are not automatically retried because a network timeout can occur after Meta accepted the message. Lifecycle state remains independent of SmartTijara login. The integration's connection generation changes on disconnect/reconnect, preventing queued events and imports from an old connection from being committed; routine token renewal does not change it. See [Refresh Access Token](https://developers.facebook.com/documentation/instagram-platform/reference/refresh_access_token).

### Disconnect

Merchant disconnect unconditionally disables that seller's stored connection, clears its token and advances ownership revision/generation. It wins an in-flight renewal race. Historical conversations, messages, metadata and associated domain records are preserved; send/automation is disabled and reconnect remains available. The existing app/account ownership is retained.

**Remote permission revocation is NOT IMPLEMENTED.** The audit did not verify an Instagram Login DELETE permissions/unsubscribe contract and did not copy the Facebook Page endpoint. No speculative remote DELETE is sent. The merchant may revoke SmartTijara from Instagram/Meta directly. Authorization errors and scheduled health checks then mark the connection invalid, erase credentials and show reconnect; real external revocation detection remains untested. Deauthorization and data-deletion request callbacks are not implemented or registered; these remain review/deployment prerequisites where required.

Unreadable/corrupted credentials fail closed, erase the stored credential and return reconnect. The bounded health batch currently scans at most 1000 connections; larger deployments need cursor/batch scheduling before treating the six-hour scan as a global freshness guarantee.

## R. Multi-tenant security

Merchant APIs derive seller identity from the authenticated principal, not a seller query parameter. OAuth state binds seller/revision/browser, encrypted credentials authenticate the seller/account context, and webhook account IDs resolve through stored integration ownership. Unique constraints prevent sharing an Instagram account across sellers. Composite foreign keys protect message/media/conversation ownership. Queued messages from a previous connection generation are ignored after reconnect.

Automated tests include Seller A versus Seller B list/detail visibility, foreign integration reply targets, foreign credential context, duplicate provider identity, foreign message foreign-key rejection, disconnect/renewal races and retained ownership. The real PostgreSQL/Redis boot test validates credential erasure and historical visibility after disconnect. No live tenant/account assignment has been exercised.

## S. Import architecture recommendation

Use metadata-only import for V1; it is implemented in a minimal seller-owned table, separate from Products. A connection schedules independent bounded feed import. Manual import follows opaque top-level cursors on fixed official hosts, upserts stable media IDs and supports continuation. Cached list pagination is independent of provider cursors and remains readable after disconnect.

| Strategy | Benefit | Cost/constraint | Decision |
| --- | --- | --- | --- |
| A: Metadata and provider URLs | Minimal storage/processing; preserves original IDs and links | CDN URLs may expire or disappear; refresh needed; no durable binary ownership | Implemented V1 |
| B: Copy all binaries | Stable local availability | Storage/egress, permission/privacy/deletion obligations and risky automatic downloads | Not introduced |
| C: Hybrid explicit copy | Can retain selected authorized content | Needs retention/deletion workflow, access controls and verified provider permission | Future product decision |

Import tests cover zero media, multiple pages, duplicates/upserts, cursor loops, partial failures, generation changes and unsafe fields. A bounded batch stops after 100 pages or its 25-second budget between requests; a request itself can take up to the HTTP timeout. No batch limit is represented as provider completion.

Incomplete nested carousel children and unsupported records now return PARTIAL with a safe reason, even if top-level pagination ends. Nested child pagination is not implemented; already normalized children are retained with `childrenPartial`. A PARTIAL result without a cursor describes a metadata limitation, not more top-level pages. Background initial-import PARTIAL cursors are not persisted for automatic resumption; the merchant can run the manual import. External deletion synchronization and final retention policy are not implemented.

## T. Files changed

Repository changes are local and uncommitted. The pre-existing two-line `ConversationSseBrokerTest.java` edit was preserved and is excluded from this implementation inventory. Generated `tsconfig.tsbuildinfo` was restored. No real `.env` or Meta setting was edited. Existing WhatsApp production dispatch code was not changed; two existing media dispatch test fixtures now use a synthetic public IP to avoid dependence on external DNS.

- [api-gateway/src/main/java/com/smarttijara/config/FlywayPostgresConfiguration.java](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/main/java/com/smarttijara/config/FlywayPostgresConfiguration.java)
- [api-gateway/src/test/java/com/smarttijara/config/FlywayPostgresConfigurationTest.java](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/test/java/com/smarttijara/config/FlywayPostgresConfigurationTest.java)
- [.env.example](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/.env.example)
- [INSTAGRAM_INTEGRATION_REPORT.md](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/INSTAGRAM_INTEGRATION_REPORT.md)
- [api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java)
- [api-gateway/src/main/java/com/smarttijara/conversation/Conversation.java](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/main/java/com/smarttijara/conversation/Conversation.java)
- [api-gateway/src/main/java/com/smarttijara/conversation/ConversationDTOs.java](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/main/java/com/smarttijara/conversation/ConversationDTOs.java)
- [api-gateway/src/main/java/com/smarttijara/conversation/ConversationMessage.java](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/main/java/com/smarttijara/conversation/ConversationMessage.java)
- [api-gateway/src/main/java/com/smarttijara/conversation/ConversationMessageRepository.java](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/main/java/com/smarttijara/conversation/ConversationMessageRepository.java)
- [api-gateway/src/main/java/com/smarttijara/conversation/ConversationRepository.java](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/main/java/com/smarttijara/conversation/ConversationRepository.java)
- [api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java)
- [api-gateway/src/main/java/com/smarttijara/conversation/InstagramMessagingGateway.java](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/main/java/com/smarttijara/conversation/InstagramMessagingGateway.java)
- [api-gateway/src/main/java/com/smarttijara/exception/GlobalExceptionHandler.java](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/main/java/com/smarttijara/exception/GlobalExceptionHandler.java)
- [api-gateway/src/main/java/com/smarttijara/instagram/InstagramApiClient.java](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/main/java/com/smarttijara/instagram/InstagramApiClient.java)
- [api-gateway/src/main/java/com/smarttijara/instagram/InstagramApiException.java](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/main/java/com/smarttijara/instagram/InstagramApiException.java)
- [api-gateway/src/main/java/com/smarttijara/instagram/InstagramInitialImportListener.java](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/main/java/com/smarttijara/instagram/InstagramInitialImportListener.java)
- [api-gateway/src/main/java/com/smarttijara/instagram/InstagramIntegrationController.java](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/main/java/com/smarttijara/instagram/InstagramIntegrationController.java)
- [api-gateway/src/main/java/com/smarttijara/instagram/InstagramIntegrationService.java](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/main/java/com/smarttijara/instagram/InstagramIntegrationService.java)
- [api-gateway/src/main/java/com/smarttijara/instagram/InstagramMediaController.java](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/main/java/com/smarttijara/instagram/InstagramMediaController.java)
- [api-gateway/src/main/java/com/smarttijara/instagram/InstagramMediaService.java](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/main/java/com/smarttijara/instagram/InstagramMediaService.java)
- [api-gateway/src/main/java/com/smarttijara/instagram/InstagramOAuthStateStore.java](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/main/java/com/smarttijara/instagram/InstagramOAuthStateStore.java)
- [api-gateway/src/main/java/com/smarttijara/instagram/InstagramProperties.java](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/main/java/com/smarttijara/instagram/InstagramProperties.java)
- [api-gateway/src/main/java/com/smarttijara/instagram/InstagramWebhookController.java](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/main/java/com/smarttijara/instagram/InstagramWebhookController.java)
- [api-gateway/src/main/java/com/smarttijara/instagram/InstagramWebhookInbox.java](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/main/java/com/smarttijara/instagram/InstagramWebhookInbox.java)
- [api-gateway/src/main/java/com/smarttijara/instagram/InstagramWebhookSignature.java](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/main/java/com/smarttijara/instagram/InstagramWebhookSignature.java)
- [api-gateway/src/main/java/com/smarttijara/instagram/IntegrationTokenCipher.java](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/main/java/com/smarttijara/instagram/IntegrationTokenCipher.java)
- [api-gateway/src/main/java/com/smarttijara/instagram/SellerIntegrationStore.java](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/main/java/com/smarttijara/instagram/SellerIntegrationStore.java)
- [api-gateway/src/main/java/com/smarttijara/order/OrderService.java](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/main/java/com/smarttijara/order/OrderService.java)
- [api-gateway/src/main/resources/application.yml](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/main/resources/application.yml)
- [api-gateway/src/main/resources/db/migration/V35__seller_integrations_and_webhook_inbox.sql](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/main/resources/db/migration/V35__seller_integrations_and_webhook_inbox.sql)
- [api-gateway/src/main/resources/db/migration/V36__add_provider_conversations_and_messages.sql](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/main/resources/db/migration/V36__add_provider_conversations_and_messages.sql)
- [api-gateway/src/main/resources/db/migration/V37__integration_media_metadata.sql](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/main/resources/db/migration/V37__integration_media_metadata.sql)
- [api-gateway/src/test/java/com/smarttijara/conversation/InstagramConversationPostgresTest.java](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/test/java/com/smarttijara/conversation/InstagramConversationPostgresTest.java)
- [api-gateway/src/test/java/com/smarttijara/conversation/InstagramConversationServiceTest.java](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/test/java/com/smarttijara/conversation/InstagramConversationServiceTest.java)
- [api-gateway/src/test/java/com/smarttijara/exception/GlobalExceptionHandlerInstagramTest.java](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/test/java/com/smarttijara/exception/GlobalExceptionHandlerInstagramTest.java)
- [api-gateway/src/test/java/com/smarttijara/instagram/InstagramApiClientTest.java](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/test/java/com/smarttijara/instagram/InstagramApiClientTest.java)
- [api-gateway/src/test/java/com/smarttijara/instagram/InstagramEnabledApplicationTest.java](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/test/java/com/smarttijara/instagram/InstagramEnabledApplicationTest.java)
- [api-gateway/src/test/java/com/smarttijara/instagram/InstagramIntegrationServiceTest.java](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/test/java/com/smarttijara/instagram/InstagramIntegrationServiceTest.java)
- [api-gateway/src/test/java/com/smarttijara/instagram/InstagramMediaServiceTest.java](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/test/java/com/smarttijara/instagram/InstagramMediaServiceTest.java)
- [api-gateway/src/test/java/com/smarttijara/instagram/InstagramSecurityTest.java](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/test/java/com/smarttijara/instagram/InstagramSecurityTest.java)
- [api-gateway/src/test/java/com/smarttijara/order/OrderServiceTest.java](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/test/java/com/smarttijara/order/OrderServiceTest.java)
- [api-gateway/src/test/java/com/smarttijara/security/InstagramSecurityIntegrationTest.java](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/test/java/com/smarttijara/security/InstagramSecurityIntegrationTest.java)
- [api-gateway/src/test/java/com/smarttijara/webhook/EvolutionApiServiceTest.java](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/test/java/com/smarttijara/webhook/EvolutionApiServiceTest.java)
- [docker-compose.yml](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/docker-compose.yml)
- [web-widget/app/dashboard/customers/components/ConversationRow.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/dashboard/customers/components/ConversationRow.tsx)
- [web-widget/app/dashboard/customers/components/CustomerAvatar.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/dashboard/customers/components/CustomerAvatar.tsx)
- [web-widget/app/dashboard/customers/components/CustomerContextDialog.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/dashboard/customers/components/CustomerContextDialog.tsx)
- [web-widget/app/dashboard/customers/components/CustomerContextPanel.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/dashboard/customers/components/CustomerContextPanel.tsx)
- [web-widget/app/dashboard/customers/components/CustomerHeader.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/dashboard/customers/components/CustomerHeader.tsx)
- [web-widget/app/dashboard/customers/page.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/dashboard/customers/page.tsx)
- [web-widget/app/dashboard/customers/utils/conversationIdentity.ts](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/dashboard/customers/utils/conversationIdentity.ts)
- [web-widget/app/dashboard/customers/utils/isConversationSummary.ts](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/dashboard/customers/utils/isConversationSummary.ts)
- [web-widget/app/dashboard/customers/utils/mergeConversation.ts](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/dashboard/customers/utils/mergeConversation.ts)
- [web-widget/app/dashboard/customers/utils/sortConversations.ts](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/dashboard/customers/utils/sortConversations.ts)
- [web-widget/app/dashboard/settings/page.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/dashboard/settings/page.tsx)
- [web-widget/components/InstagramMediaControls.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/components/InstagramMediaControls.tsx)
- [web-widget/components/InstagramSettingsControls.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/components/InstagramSettingsControls.tsx)
- [web-widget/components/Overview.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/components/Overview.tsx)
- [web-widget/hooks/useInstagramIntegration.ts](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/hooks/useInstagramIntegration.ts)
- [web-widget/lib/api.ts](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/lib/api.ts)
- [web-widget/lib/instagramIntegration.ts](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/lib/instagramIntegration.ts)
- [web-widget/tests/customer-context-phones.test.cjs](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/tests/customer-context-phones.test.cjs)
- [web-widget/tests/instagram-integration.browser.cjs](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/tests/instagram-integration.browser.cjs)
- [web-widget/tests/instagram-integration.test.cjs](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/tests/instagram-integration.test.cjs)

Supplemental ignored evidence: `docs/instagram-meta-verification.md` and `docs/validation/instagram/`. The root report is trackable despite the repository-wide `docs/` ignore rule.

## U. DB migrations

Three forward migrations add only the missing integration capabilities:

| Migration | Changes / reason |
| --- | --- |
| `V35__seller_integrations_and_webhook_inbox.sql` | `seller_integrations` with encrypted credentials, connection state, seller/provider and provider/account uniqueness; `provider_webhook_inbox` stores minimal normalized DM data durably with message deduplication, retries and connection generation. |
| `V36__add_provider_conversations_and_messages.sql` | Adds channel, integration and provider identity to existing Conversations; keeps WhatsApp phone constraints and allows Instagram without a phone. Adds generic `conversation_messages` with seller/conversation/integration composite ownership and durable provider message uniqueness. |
| `V37__integration_media_metadata.sql` | `integration_media` stores provider metadata as JSONB with seller/integration ownership and media-ID upsert uniqueness. No binaries, prices or stock. |

Composite foreign keys enforce seller ownership for conversations, messages and media even if an application query is wrong. V1 allows one retained Instagram account per seller; account switching/transfer is not implemented. Existing integration ownership is retained after disconnect to prevent another seller claiming that account and accessing its historical context. PostgreSQL migration/JPA validation and concurrency tests ran in disposable test containers. The initial read-only local database probe found no integration tables in its public schema; it was not modified by that probe. Production migration execution remains a deployment step.

The isolated Docker default-profile boot uncovered an existing V22 concurrent-index wait on Flyway's transactional advisory lock (`Lock/virtualxid`). A production `FlywayPostgresConfiguration` now uses session-level migration locking, matching the existing test safeguard, without disabling ordinary migration transactions or editing old SQL. The built-in Spring environment override did not resolve the observed production wait. This is verified by the safe diagnostic JSON summary and the subsequent default-profile container probe. See [Flyway PostgreSQL locking](https://documentation.red-gate.com/flyway/reference/configuration/flyway-namespace/flyway-postgresql-namespace/flyway-postgresql-transactional-lock-setting).

## V. Tests run + exact results

| Suite / dependencies | Observed result | Evidence scope |
| --- | --- | --- |
| Focused conversation/domain tests | 53 passed | Existing conversation behavior, provider identity/history/SSE and PostgreSQL constraints/concurrency. |
| New Instagram module tests | 33 passed | Security (5), API contracts (7), integration lifecycle/send (11), metadata import (10). Provider HTTP responses are mocked. |
| Spring security integration | 4 passed | Authenticated merchant endpoints, public callbacks/webhooks and CSRF boundaries. |
| Enabled application startup | 2 passed | Disposable real PostgreSQL + Redis, Flyway/JPA validation, replay, SSE stream records, tenant isolation, disconnect/renewal race/history. Meta client is mocked. |
| Frontend unit tests | 96 passed | Provider identity, safe URLs/outcomes/session gating and existing frontend regressions. |
| Frontend browser scenarios | 6 scenario groups passed | Mocked API browser flows and responsive screenshots; not Instagram authorization or delivery. |
| Full backend `mvn test` | 736 tests run; 0 failures; 0 errors; 1 skipped | Full regression result; one manual audit fixture is skipped; final run exited 0. |

Do not add these overlapping targeted counts to the full-suite count. The focused and module tests passed before the final full run. No unit, database or mocked browser result is classified as a successful live Meta test.

### Required quality gates

| Required command | Status |
| --- | --- |
| `cd api-gateway && mvn test` | Passed; see exact counts above. |
| `cd web-widget && npm run lint` | Passed. |
| `cd web-widget && npm run typecheck` | Passed. |
| `cd web-widget && npm run build` | Passed; see exact counts above. |
| `git diff --check` | Passed, exit 0. |
| `docker compose --progress=plain build api-gateway web-widget` | Passed; both images built, exit 0. |

The enabled backend starts with explicit synthetic Instagram configuration and validates its real PostgreSQL schema in the boot tests and the default-profile Docker startup probe. This verifies configuration wiring without using merchant credentials. Compose maps all backend Instagram variables; defaults keep integration and Stories disabled. Results above are from commands actually executed; no deployment was performed.

Full backend `mvn test` exited 0 (01:44 min): 736 tests run, 0 failures, 0 errors, 1 skipped. The skipped `RealtimeAuditHarnessTest.serveIsolatedAuditFixture` is a manual audit fixture. The final suite includes two safe REST-code tests and the new unreadable-credential/incomplete-media regression cases. Initial full-run failures were resolved: explicit Spring constructor injection for the new HTTP client, and existing WhatsApp test fixtures made independent of external DNS; actual WhatsApp production behavior was preserved.

Final frontend gates exited 0 after the last changes: 96/96 unit tests, lint, typecheck and production build. Six synthetic browser scenario groups and five desktop/mobile screenshots show no captured page errors or horizontal overflow. Existing WhatsApp customer-workspace browser regression also passed. The Next build reports the existing multiple-lockfile workspace-root warning.

Validation evidence: `docs/validation/instagram/frontend-{tests,lint,typecheck,build,browser,whatsapp-regression}.log`, `frontend-browser.json`, five PNGs; backend `/tmp/smarttijara-instagram-mvn-test.log`; Docker `/tmp/smarttijara-instagram-docker-build.log` and `/tmp/smarttijara-instagram-docker-boot.{json,log}`. The backend/Docker results are also copied to `docs/validation/instagram/` for this checkout. These paths are local evidence; synthetic browser API responses are explicitly mocked.

| Requested test | Local evidence | Live account status |
| --- | --- | --- |
| A/B: Business / Creator connection | API profile/grant contracts, synthetic account ownership/store/boot; no complete live authorization | Blocked |
| C: OAuth denial | Mocked frontend denied-callback UX; server state/callback safety | Blocked for actual provider denial |
| D/E: Reconnect / disconnect | Revision/generation ownership, renewal race, history and UI tests | Blocked |
| F/G: Image / carousel | Normalization, upserts, incomplete-child reporting | Blocked |
| H: Reel | VIDEO only; distinct classification unavailable | Untested |
| I: Story | Default gate and mocked source selection | Blocked / Login contract incomplete |
| J/K: Pagination / duplicate import | Multi-page, loop, partial and idempotent upsert tests | Live data sizes untested |
| L/M: Invalid token / wrong tenant | Mocked provider errors and real PostgreSQL seller/FK/replay tests | Blocked live |
| N/O/P: Verification / events / DMs | Signature/CSRF/contracts, real SQL/Redis normalized ingress/replay/SSE and mocked reply | Real challenge/delivery blocked |
| Q: Comments | Not implemented | Untested, excluded V1 |

Targeted counts overlap the full suite and must not be added together. The default-profile Docker API image starts with `IG_ENABLED=true` and synthetic secrets on an internal network. Readiness returned HTTP 200 with `status=UP`; Flyway applied all 36 migrations including V35/V36/V37 and the four integration/message/media tables were present. All disposable containers and the network were removed. This verifies actual Java 21 image startup, not a live Instagram operation.

## W. What is VERIFIED

VERIFIED: working read-only Meta/GitHub/filesystem/project MCP probes, observed parent/product identity/configuration and current official documentation; repository architecture and read-only local database inventory; final Maven/npm/compose commands and local automated security/tenant/replay/lifecycle/import/UI results described in V.

OBSERVED: empty configured webhook callback/subscriptions, development mode, Ready for testing labels, NO_SUBMISSION and missing review prerequisites. These are configuration observations, not a live feature result.

No “Meta API tested” or “webhook works” live claim follows from mocked HTTP, SQL ingestion or dashboard inspection.

## X. What is ONLY INFERRED

The selected documented contracts should enable the minimal flow after correct runtime values, approved account roles and callbacks are configured; this is an implementation expectation. Business/Creator operational parity, public-merchant approval, actual webhook eligibility in development, external token-revocation detection timing and real media field availability are not proven by documentation or historical call counts. Safe V1 exclusions/flags reflect those uncertainties.

## Y. What remains UNTESTED

1. No approved development Business and Creator account names; all live account operations remain blocked per the user.
2. Runtime Instagram credentials were not supplied/verified and must be configured backend-side at the known sources, without exposing secrets.
3. Current registered OAuth callback path differs from the backend implementation. Current webhook callback/fields are absent.
4. App remains in development mode; dashboard says publication is required for webhook receipt. No live-mode change or exception claim was made.
5. Advanced Access/App Review is not approved; privacy policy/business verification prerequisites are missing. Deauthorization/deletion callback contracts remain unfinished.
6. Stories are disabled by default; caption availability and reliable Reel product classification on Instagram Login remain unverified. No Business/Creator parity claim.
7. Comments, publishing, insights, outbound attachments, AI automation, reaction/read/delete synchronization and provider token revocation are not implemented. Existing shared human conversation flows remain available.
8. A timeout during outbound send is not safely retryable without further provider reconciliation. Manual native Instagram messages/echoes are not imported as a second outbound history channel in V1.
9. No deployment or live provider operation was performed. Nested carousel pagination, automatic resumption of initial partial sync, content-deletion synchronization, retention/cleanup and larger health batches remain limitations.

## Z. What is still required before production

### Current configuration versus recommended configuration

| Setting | Current verified state | Recommended / why |
| --- | --- | --- |
| Parent app / Instagram product | SmartTijara Dev / SmartTijara Dev-IG | Reuse both; no new app. |
| Mode | Development, `is_live=false` | Keep while preparing; publish only with owner authorization after readiness and required tests. |
| Instagram OAuth redirect | `https://plants-member-olympus-enables.trycloudflare.com/callback` | Stable public HTTPS backend URL with `/api/integrations/instagram/callback`, exact match to backend configuration. |
| OAuth scopes | Generated embed requests five scopes | Basic + messages only for V1. |
| Product deauthorization / deletion URLs | Blank | Implement and register documented callback contracts before claiming readiness. |
| Webhooks | Callback/verify token empty; zero MCP subscriptions | Public HTTPS `/api/integrations/instagram/webhook`, environment verify token and `messages` subscription. |
| Permission access | Basic/messages labeled Ready for testing; no observed approved review privileges | Obtain Advanced Access for public merchants only after successful evidence. Testing readiness is not production approval. |
| Reviews | NO_SUBMISSION, no previous history | Prepare review evidence; do not submit automatically. |
| Privacy policy / business verification | Requirements report both missing/false | Required policy/verification prerequisites before Advanced Access. |
| Graph API | MCP latest v26.0 | Explicit v26.0 backend configuration. |

Generic parent app OAuth fields were null in MCP; the Instagram product nevertheless has the redirect shown above. Do not confuse these settings. Comments/publishing/insights show Add in the permission UI even though they are included in the generated embed URL. Displayed basic/messages API call counts were 23/0; historical counts do not prove current live functionality.

### Credential setup without exposing secrets

Use the existing `.env.example` and Docker mappings. Keep secrets in the backend deployment environment/secret manager and never paste them into chat, commit them, expose them through NEXT_PUBLIC variables or print them to validate setup.

| Variable | Source / required value |
| --- | --- |
| `IG_ENABLED` | Start false; set true only when the required backend configuration and callback endpoints are ready. |
| `IG_STORIES_ENABLED` | Keep false until Instagram Login Story behavior is independently verified. |
| `IG_APP_ID` | Existing Instagram product ID `1077109891836051`, from Instagram API setup → business login settings. |
| `IG_APP_SECRET` | Existing Instagram product secret from the same business login settings; OAuth and observed Instagram Login webhook HMAC; backend only. |
| `IG_GRAPH_API_VERSION` | Explicit `v26.0`. |
| `IG_REDIRECT_URI` | Stable HTTPS backend origin + `/api/integrations/instagram/callback`; exact dashboard whitelist match. |
| `IG_SETTINGS_URI` | HTTPS dashboard origin + `/dashboard/settings`; loopback HTTP allowed for local development. |
| `IG_WEBHOOK_VERIFY_TOKEN` | Strong deployment-generated secret used in dashboard callback verification; backend only. |
| `META_APP_SECRET` | Parent SmartTijara Dev App settings → Basic secret; not selected for Instagram Login webhook HMAC. |
| `IG_ENCRYPTION_KEY` | 32 cryptographically random bytes encoded as Base64; secure persistent backend secret. |

Configuration validation fails closed when enabled values, 32-byte encryption key, API version or fixed URIs are invalid. No real credentials were committed. Recreate/restart containers through the existing deployment procedure after applying environment values; do not assume IDE-only configuration reaches Docker. Do not run an environment dump to prove the values exist.

### Review evidence to prepare

| Permission | Exact user interaction / test instructions | Screens/evidence | Expected result |
| --- | --- | --- | --- |
| Basic | Reviewer signs into SmartTijara, opens Settings, connects approved professional account, returns to settings, opens imported metadata | Continuous login/permission/callback/account screen recording; sanitized profile/media field evidence | Correct professional username/type/account belongs to that seller; no browser-visible secret. |
| Messages | Reviewer uses designated customer account to send text, watches SmartTijara shared Conversations, replies from human mode within standard window | Continuous inbound/realtime/reply/customer Instagram recording and safe provider message IDs | One incoming message/conversation and one successful reply; preserved history; no duplicates or other sellers' data. |

Provide working reviewer credentials/account instructions through Meta's designated review process, complete business verification and public privacy/deletion obligations, implement required callback contracts, and request only those permissions. No submission or publication was made in this task. A visible `can_submit=true` MCP value does not establish that privacy/business/feature readiness is complete.

### Next verification and deployment steps

Obtain **account names only** for approved Business and Creator test accounts and configure the existing Instagram product's stable callback/whitelist, minimal permissions and backend secret locations. Do not ask for secret values in chat. Before public merchant rollout, complete required policies/deletion callback work, business verification, successful account tests and App Review; publish only with explicit owner authorization.

Run this checklist in an isolated development environment and save sanitized evidence:

1. Verify parent/product identity, exact redirect, testing roles, minimal grants and app-level plus account-level webhook subscription. Confirm the currently applicable development/live requirement with actual dashboard/account behavior.
2. Connect Business and Creator separately, verify professional `user_id`/type/seller ownership and persisted connection after refresh. Test cancellation, missing grants, personal account rejection, stale state and ownership conflict.
3. Retrieve separate image, feed video, carousel and Reel samples. Record endpoint/version, IDs, provider types/product type when available and field presence. Keep Story testing gated; if enabled, test active/expired Story and Business/Creator independently. Never record credentials or full sensitive responses.
4. Send customer text to merchant, verify Meta POST → durable inbox → one Conversation/Message → shared SSE UI, then reply from SmartTijara and confirm the real customer Instagram receipt/provider message ID. Test multibyte byte limit and standard-window boundary.
5. Replay a signed development event and confirm one message/conversation. Test real Seller A/B isolation, delayed events and reconnect generation boundaries. Confirm unsupported attachments remain clearly represented without binary downloads.
6. Disconnect and confirm credential erasure, stopped provider actions, history preserved and reconnect. Revoke externally in Instagram/Meta and verify reconnect state without infinite failing calls. Do not describe local disconnect as remote provider revocation.
7. Capture the two permission-specific review recordings and successful current results, then perform the owner-controlled review/deployment steps. Any failed or untested path retains its explicit blocked/unsupported status.

Detailed MCP/dashboard and official-reference evidence is also preserved in `docs/instagram-meta-verification.md` (the repository ignores `docs/`; this root report is the trackable delivery artifact). Official sources are linked beside the claims they support. There are no current live account response artifacts because no approved account test was performed.

Validation summary: [local JSON evidence](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/docs/validation/instagram/validation-summary.json).
