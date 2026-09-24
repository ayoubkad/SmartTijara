# Experiment A — Instagram Auth & Identity

## Question

Can one Instagram Business test account complete Instagram Login using only `instagram_business_basic` and `instagram_business_manage_messages`, produce a usable Instagram identity, and yield a refreshable long-lived token? Which exact IDs and granted scopes does Meta return under the test app's current API version? **A1 Auth & Identity** can be decided immediately after the live flow. **A2 Token Refresh** remains pending until the token is at least 24 hours old.

## Setup

1. In the Meta development test app, select **Instagram API with Instagram Login**, record its current Graph API version, Instagram App ID, and exact registered OAuth redirect URI. Keep the app secret in a local secret manager. Do not use Facebook Login or a Page token.
2. Assign one Instagram **Business** test account the necessary app/test role. Record a pseudonym in committed notes; observe its actual username and IDs only in ignored local evidence. Do not authorize other accounts. Instagram Login also documents Creator (`MEDIA_CREATOR`) support, but a Creator result in this Business run is a **test setup mismatch**, not platform unsupported.
3. Supply the four required environment variables from [README.md](../README.md), start the isolated harness, and retain the generated `run_id` with each record. The harness binds only to loopback and has no production imports.

## Procedure

1. **State rejection:** request local `/callback?state=invalid&code=synthetic` and confirm HTTP 400, `state_valid: false`, and no Meta exchange. Repeat with a callback lacking state. The local tests exercise mismatch, expiry, and a consumed/missing state; never replay or retain a real code URL. Record each case actually exercised rather than claiming one rejection proves every case.
2. **Denial:** start a fresh `/start` flow and deny consent in the Instagram UI. Confirm a valid-state callback with a sanitized denial category. No exchange should occur.
3. **Approval:** start another `/start` flow with the one Business account, approve the two requested scopes, and observe a valid-state code callback. The code must remain in memory only.
4. **Code exchange:** capture status, allowlisted headers, access-token presence, `code_exchange.user_id` if returned, any explicit granted scopes, and expiry fields. Verify the explicit returned grant includes **both** requested scope names. If one or both are absent, mark grant verification `LIMITED`; the request scope list is not grant evidence. Documented code lifetime is one hour and single use, and the short-lived token is approximately one hour; measure returned expiry metadata rather than inventing it.
5. **Identity:** request versioned `/me?fields=id,user_id,username,account_type`. The spike retries `id,username,account_type` only if the combined request fails, recording both observations. Record `me.id`, `me.user_id`, username, and account type independently. The documented meanings are app-scoped ID for `me.id` and Professional Account ID for `me.user_id`; Meta documents the latter as the expected webhook professional account ID. **Actual equality with `webhook.entry.id` remains untested** until Experiment C. Username is not a primary key. Stop this Business-account run before long-lived exchange if `account_type` is not `BUSINESS`; classify Creator or other account type as a setup mismatch.
6. **Long-lived exchange:** use the short-lived token with `ig_exchange_token`. Record status, token presence, returned `expires_in`, and derived UTC expiry. The actual token goes only to the local ignored secret file.
7. **Refresh (A2):** after the saved long-lived token is at least 24 hours old, still valid, and retains `instagram_business_basic`, run `refresh`. Capture status, new token presence and expiry metadata, then repeat `/me` with the refreshed token. A run made too early is `INCONCLUSIVE` and does not prove refresh behavior. The documented long-lived duration is 60 days; record the actual returned `expires_in`.
8. **Sanitation review:** inspect the JSONL and terminal output. Confirm there are no access tokens, app secret, authorization codes, raw callback URLs, customer/private data, or raw Meta error messages. Record only sanitized error code, subcode, type, and relevant non-sensitive headers.

For every observation, fill the complete schema in [evidence-log.md](../evidence-log.md): date, run ID, API version, account type, login mode, endpoint, HTTP status, sanitized request, sanitized response, relevant headers, one of `SUPPORTED` / `LIMITED` / `UNSUPPORTED` / `INCONCLUSIVE`, and notes. A browser-owned Meta authorize HTTP status is `null` unless independently and safely observed. Replace raw identifiers in committed evidence with stable aliases such as `CODE_USER_A`, `ME_APP_SCOPED_A`, and `ME_PROFESSIONAL_B`; retain comparisons as per-run booleans. The alias map stays local and ignored.

## A1 Auth & Identity gate

The A1 gate is documented after the evidence log contains actual run results for state rejection, approval, denial, code exchange, `/me` identity, both **actually granted** scopes, long-lived exchange, and sanitation. Record token expiry metadata if returned. A1 can **pass** only when the Business account is verified, both grants are explicit, the Professional Account ID needed for later tests is observed without guessing, the long-lived token is obtained, and the evidence is sanitized. Missing grant proof or `me.user_id` keeps the relevant contract `LIMITED`/`INCONCLUSIVE` and B/C dependent calls blocked until resolved. Use `UNSUPPORTED` only for an explicit repeatable Meta platform rejection. The decision must name the configured API version and observed account type. A1 may pass before 24 hours, allowing B and C development tests with the valid token.

**A1 current gate: PENDING.** There is no live app/account configuration in this checkout. Do not proceed to Media or Stories live calls until A1 is documented.

## A2 Token Refresh gate

After the token is at least 24 hours old, record a successful refresh with expiry metadata and a successful repeated `/me` call using the returned token. A2 may remain pending while other Phase 7.0 documentation and development-safe experiments proceed.

**A2 current gate: PENDING.** No token has been obtained or aged for this run.
