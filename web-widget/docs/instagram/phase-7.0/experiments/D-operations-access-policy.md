# Experiment D — Operations, access, and policy contract

## Boundary

This is a documentation and development-app observation exercise. It does not submit App Review, grant production access, create a production webhook or data-deletion endpoint, or establish a data-retention policy. Use Instagram Login and the two V1 permissions only. Record the date and the test app's current API version; preserve screenshots only if all credentials, account identifiers, and private data are removed.

For each observation use the complete schema in [the evidence log](../evidence-log.md): `date`, `run_id`, `api_version`, `account_type`, `login_mode`, `endpoint`, `http_status`, `sanitized_request`, `sanitized_response`, `relevant_headers`, `classification`, and `notes`. A dashboard or documentation observation has `http_status: null` and an endpoint such as `Meta App Dashboard > Access`; it is **documentary evidence**, not a live API result. The four allowed classifications remain `SUPPORTED`, `LIMITED`, `UNSUPPORTED`, and `INCONCLUSIVE`.

## D1 — Standard Access for the owned test account

1. Record the app's access level, Instagram app type, and roles in the Meta App Dashboard without capturing names, app IDs, or secrets in committed evidence.
2. After A1 passes, use the same owned Business test account and token for one safe `/me` request. Record status, safe error code/subcode/type/`is_transient`, selected trace and usage headers, and whether the expected identity fields appeared.
3. Classify only this account and access level. A successful owned-account request does not prove external merchant onboarding.

**Current result:** `INCONCLUSIVE`; no test app or live call is available.

## D2–D4 — External merchant access, App Review, Business Verification

The established Meta contract expects **Advanced Access**, **App Review**, and **Business Verification** before onboarding external merchant accounts. Record the current dashboard requirement for each V1 permission and the app's actual review/verification status. Do not test with a real merchant or claim approval from a development account's success. These are future launch requirements, not Phase 7.0 implementation tasks.

For each requirement create a separate evidence record with `endpoint: Meta App Dashboard > Permissions and Features` (or the actual dashboard location), `http_status: null`, a sanitized status, date, dashboard/API version if shown, and an official Meta documentation link. If the dashboard differs from the documented expectation, mark `INCONCLUSIVE` and record the discrepancy for investigation. No scope beyond `instagram_business_basic` and `instagram_business_manage_messages` is requested.

**Current results:** `INCONCLUSIVE` for Advanced Access, App Review, and Business Verification in this app; no dashboard observation is available.

## D5 — Rate limits and headers

During A, B, or C development calls, record only allowlisted response headers and the endpoint family. Distinguish Instagram Business Use Case limits from messaging-specific limits. Note whether a relevant usage header is present, absent, or redacted; capture safe numeric utilization only if its meaning is documented. Do not infer a fixed **200 calls/hour** rule or a general throughput guarantee from a small sample. An unobserved header is `INCONCLUSIVE`, not proof that the limit does not exist.

No load test is required for Phase 7.0. Do not generate traffic solely to discover a throttle threshold.

**Current result:** `INCONCLUSIVE`; no rate-limit headers have been observed.

## D6 — Disconnect and deauthorization

Document the test app's configured deauthorization callback, token revocation/disconnect path, and expected status handling from the current Meta dashboard and official guidance. A future safe live test should disconnect the **test account only**, capture a sanitized callback or dashboard event, then try a harmless `/me` request with the previously valid token. Record both observations separately. Do not infer that the grant was revoked merely because a local record was removed, or that SmartTijara disconnect works before this is tested.

**Current result:** `INCONCLUSIVE`; there is no development deauthorization receiver or live disconnect test.

## D7 — Data deletion and retention

Record current official Meta requirements for data-deletion callback/request handling and permitted retention of Instagram profile, message, media, and Story data. For Phase 7.0, the only local persisted secret is the ignored test token file; sanitized evidence retains presence flags and aliases. No customer profile, private message, CDN URL, or media object should be committed. The fact that a Story lives 24 hours does **not** establish a fixed `media_url` lifetime or permanent storage rights.

If a development deletion request is safely available, record its receipt and a local cleanup observation without customer data. Otherwise leave the live deletion behavior `INCONCLUSIVE`. Do not set a production retention period or build storage from inference.

**Current result:** `INCONCLUSIVE`; no deletion request or policy review has been recorded for this app.

## Decision

This experiment informs external-merchant readiness and operational obligations. It cannot pass from an owned test account's success alone. Copy reviewed observations to [evidence-log.md](../evidence-log.md) and update [PHASE_7_API_CONTRACT.md](../PHASE_7_API_CONTRACT.md) without treating documentation as live proof.

Official starting points: [Instagram API with Instagram Login](https://developers.facebook.com/docs/instagram-platform/instagram-api-with-instagram-login/), [Meta App Review](https://developers.facebook.com/docs/app-review/), and [Graph API rate limiting](https://developers.facebook.com/docs/graph-api/overview/rate-limiting/). Confirm the exact current requirements in the test app dashboard before recording a decision.
