# Provisional API contract — Phase 7.0

This records **documented expectations and falsifiable live tests**, not a production integration contract. The login mode is **Instagram Login / Business Login for Instagram** on `graph.instagram.com`, using only `instagram_business_basic` and `instagram_business_manage_messages`. The Meta app type is `BUSINESS`; this first test account is Instagram `BUSINESS`. The Graph API version must be read from the current test app and provided at run time as `IG_GRAPH_API_VERSION`; no historical version is hardcoded. Creator (`MEDIA_CREATOR`) is a documented Professional account type, but a Creator result in this Business test is a setup mismatch. Instagram Login does not require a Facebook Page. [Meta's Instagram API collection](https://www.postman.com/meta/instagram/folder/6raa77c/instagram-api-with-instagram-login) documents the Instagram Login scope family and account model.

| Step | Endpoint | Sanitized request | Fields to observe |
| --- | --- | --- | --- |
| Consent | `GET https://www.instagram.com/oauth/authorize` | Instagram App ID, exact redirect URI, `response_type=code`, the two scopes, random state, `force_reauth=true` for separate denial/approval trials | Approval callback with code, or denial callback with error. Browser HTTP status is not observable by the local harness. |
| Callback | local `GET /callback` | State presence and validity; code **presence only** | Reject missing, mismatched, expired, or replayed state before exchange. Do not retain code. |
| Code exchange | `POST https://api.instagram.com/oauth/access_token` | App ID, app secret, code, redirect URI, `grant_type=authorization_code` | Access-token presence, `user_id` if returned, explicit `permissions`/scopes if returned, expiry metadata if returned. Raw credentials and token are never evidence. |
| Identity | `GET https://graph.instagram.com/{IG_GRAPH_API_VERSION}/me?fields=id,user_id,username,account_type` | Short-lived Instagram User token in Authorization header | Observe `me.id`, `me.user_id`, username, and `account_type` separately; only `BUSINESS` proceeds in this run. If the combined request fails, the spike records a smaller-field fallback without claiming `user_id`. |
| Long-lived exchange | `GET https://graph.instagram.com/access_token` | `grant_type=ig_exchange_token`, app secret, short-lived token | New token presence, `token_type`, `expires_in`, derived expiry timestamp. |
| Refresh | `GET https://graph.instagram.com/refresh_access_token` | `grant_type=ig_refresh_token`, valid long-lived token at least 24 hours old | New token presence and expiry; repeat `/me` with the refreshed token. |

The OAuth and token URLs are unversioned in Meta's [Business Login guide](https://developers.facebook.com/docs/instagram-platform/instagram-api-with-instagram-login/business-login), [access-token reference](https://developers.facebook.com/docs/instagram-platform/reference/access_token), and [refresh-token reference](https://developers.facebook.com/docs/instagram-platform/reference/refresh_access_token). Versioned `graph.instagram.com` paths follow [Meta's Instagram API collection](https://www.postman.com/meta/instagram/documentation/6yqw8pt/instagram-api). The documented code lifetime is one hour and single use, short-lived token approximately one hour, long-lived token 60 days, and refresh eligibility at 24 hours while valid with `instagram_business_basic`. These lifetimes are documented expectations; record returned metadata and actual refresh behavior independently.

## Identity and permission rules

- Keep `code_exchange.user_id`, `me.id`, `me.user_id`, and `webhook.entry.id` as separately named observations. The documented meaning of `me.id` is app-scoped ID; `me.user_id` is the Instagram Professional Account ID that Meta expects in webhook notifications. The actual relationship to this app's webhook `entry.id` remains untested until Experiment C. A matching value in one run is evidence only for that run; never collapse these fields into one database key by assumption.
- Username is display information, never the primary key.
- Record the public test account username only in the ignored local evidence; use a pseudonym in committed summaries. No customer identifiers or private data are collected.
- Requested scopes do not prove granted scopes. The harness captures an explicit `permissions`, `scope`, or `scopes` value from the code exchange if Meta returns one, retaining only the two requested names. If none is returned, record `LIMITED`; do not mark the grant verified based on the consent URL or a successful `/me` call. A separate sanitized observation from a Meta token inspection tool may be added to the evidence log if needed, clearly naming its source.
- Token expiry is recorded as the returned `expires_in` and a **derived** UTC timestamp calculated at receipt. A missing expiry is `null`, not a guessed one-hour or 60-day duration. Refresh eligibility is checked from the locally recorded receipt time.

## Media and Story contract

The following are **documented expectations**, not live proof for SmartTijara. Test instructions and the Story discovery decision are in [Experiment B](./experiments/B-media-stories.md).

| Capability | Endpoint and V1 permission | Documented expectation / unresolved point |
| --- | --- | --- |
| Base media discovery | `GET /{IG_ID}/media`; `instagram_business_basic` | Discover owned base media; this edge excludes Story IG Media. Observe actual post, Reel, and carousel examples separately. |
| Known media retrieval | `GET /{IG_MEDIA_ID}?fields=id,media_type,media_url,thumbnail_url,timestamp,owner`; `instagram_business_basic` | Known media metadata can be requested. `media_url` can be omitted for copyrighted or flagged content, including licensed Reel audio; do not assume URL presence. |
| Story enumeration | `GET /{IG_ID}/stories` with **the same Instagram Login token** | **Blocking documentation gap:** the collected `/stories` reference describes Facebook Login permissions. Instagram Login behavior must be tested live; no host or login-mode switch. |
| Known Story retrieval | `GET /{STORY_MEDIA_ID}` if a legitimate ID is available | Test image and video Stories separately, including URL presence and safe content fetch. A Story reply may supply an ID even if enumeration is limited. |
| Lifecycle | Known Story and safe CDN fetch repeated over time | Stories live 24 hours; source deletion/expiration can end CDN availability. The `media_url` lifetime itself is **not established** as a fixed 24/72-hour rule. No polling interval or retention right follows from this. |

Do not create an `ExternalMedia` table, availability enum, permanent storage, Story scheduler, or AI extraction pipeline in Phase 7.0. Media discovery and media retrieval are separate capabilities.

## Messaging and customer identity contract

The [Meta Instagram API collection's Send API section](https://www.postman.com/meta/instagram/documentation/6yqw8pt/instagram-api) documents customer-initiated conversations, `instagram_business_manage_messages`, and versioned `graph.instagram.com` message paths. [Experiment C](./experiments/C-messaging-customer-identity.md) checks this app's actual behavior with team-controlled accounts.

| Concept | Documented meaning / expected endpoint | Phase 7.0 rule |
| --- | --- | --- |
| Merchant | `webhook.entry.id` = Professional Account ID | Compare with `me.user_id` only as a per-run observed boolean; do not infer equality with `me.id`. |
| Customer | `webhook.messaging.sender.id` = Instagram-scoped user ID (IGSID) | Distinct from merchant ID. Do not automatically merge with a WhatsApp customer. |
| Message | `message.mid` = external message ID | Keep separate from merchant/customer IDs; test duplicate handling locally. |
| Customer profile | `GET /{IGSID}?fields=name,username,profile_pic` after the customer messages | Record presence/nullability only. `profile_pic` URL is temporary; no profile persistence in this phase. |
| Outbound text | `POST /{IG_ID}/messages`, `recipient.id = IGSID` | Customer initiates; normal response window 24 hours. Documented text transport limit 1000 bytes belongs to a future Instagram adapter. |
| Human Agent | `human_agent` tag for a human response within seven days | Subject to appropriate access/review; no production implementation now. |
| Story reply | Webhook `reply_to.story.id` and Story reference if actually returned | High-priority live question. A known-ID fetch does not prove Story enumeration. |

Instagram Login messaging is documented for text, links, image, video, audio, PDF, reactions, stickers, templates, and owned Instagram posts; test only safe examples actually available. Group messaging is not supported in the documented contract. Preserve the distinction between normal 24-hour response and Human Agent. Do not wire DMs to production Conversation Intelligence or OrderService in Phase 7.0.

## Operations, optional scope, and future architecture

An owned development test account may use Standard Access. External merchants will require the app's actual Advanced Access, App Review, and Business Verification path to be checked and documented; owned-account success does not prove external onboarding. Observe rate-limit headers by endpoint family; do not assume a fixed 200 calls/hour. Deauthorization, deletion callbacks, and retention obligations need their own evidence, as described in [Experiment D](./experiments/D-operations-access-policy.md).

`instagram_business_manage_insights` is a **future optional capability**, not a V1 or Phase 7.0 requested scope. Story Insights and Story discovery are different; a Story Insights webhook documented only for Facebook Login cannot prove Instagram Login Story enumeration.

The future conceptual path is Instagram webhook/media → Instagram adapter → `NormalizedMessage` / `ProductObservation` → existing SmartTijara domains. `ExternalMedia`, `ProductObservation`, and `Product` remain distinct concepts. Merchant canonical product data wins by default; Instagram source material must not silently overwrite name, description, price, or stock. No automatic cross-channel customer merge. These are decisions for future design, **not** schema or code implemented here.

## Error and evidence shape

Every observed call writes one JSONL record containing `date`, `run_id`, `api_version`, `account_type`, `login_mode`, `endpoint`, `http_status`, `sanitized_request`, `sanitized_response`, `relevant_headers`, `classification`, and `notes`. `http_status: null` means the browser-owned status was not observed or no network call was made. Classifications are `SUPPORTED`, `LIMITED`, `UNSUPPORTED`, or `INCONCLUSIVE`; a failure caused by unknown app configuration is `INCONCLUSIVE` rather than an unsupported-platform claim.

Only allowlisted identity aliases/presence, token **presence/expiry metadata**, granted scope names, numeric error code/subcode, safe error type, `is_transient`, and selected non-sensitive response headers enter committed evidence. Access tokens, app secret, authorization code, raw callback URL, Authorization header, full customer identifiers, full CDN URLs, raw private messages, Meta error message/description, and arbitrary response bodies are never logged. Local A evidence may retain merchant test IDs in ignored, user-restricted storage so comparisons can be made; committed summaries use stable aliases. This follows the repository's rule to sanitize third-party errors.
