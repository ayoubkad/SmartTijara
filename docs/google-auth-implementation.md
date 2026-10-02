# Google identity and required personal phone — implementation report

Date: 2026-10-01. This change extends the existing Spring Boot authentication authority.

## A–C. Existing architecture, phone, and database

SmartTijara has a single `Seller` account/tenant entity, password login and registration,
12-hour HS256 SmartTijara JWTs, bearer authentication, an existing HttpOnly `jwt` cookie,
CSRF cookies, tenant enrichment, rate limiting, and WhatsApp onboarding. The browser stores
only non-sensitive seller metadata in local storage; JWT authentication uses the HttpOnly cookie. There is no refresh-token endpoint,
external identity model, separate User entity, or disabled-account flag.

The personal merchant contact is `Seller.personalPhone`, mapped to `sellers.personal_phone`.
It is already nullable (V6), and `getPhoneNumber()` aliases it for existing notifications.
Password registration already stores this field through `PhoneNormalizer.normalizeMoroccan`.
Backend registration previously allowed an omitted phone; that password-only contract is
preserved. Required phone completion applies to Google-linked accounts.

Personal phone completion reuses the Moroccan normalizer and existing `PhoneNumberUtils`
validation: normalized digits, length 10–15. No OTP or new phone model is introduced.

V31 is necessary because the existing `password` column was NOT NULL and the Seller model
had no persistent external identity. It adds one nullable, unique `google_subject`, makes
password nullable, and checks that password or Google subject exists. The Seller can cleanly
hold this single additional credential, so an identity table is unnecessary. No existing
migration or phone column changes.

## D–G. OIDC and account resolution

`spring-boot-starter-oauth2-client` uses Spring's Google OIDC implementation. Google is
enabled when both backend environment variables `GOOGLE_CLIENT_ID` and
`GOOGLE_CLIENT_SECRET` are populated. No real credentials are added to tracked files.
Only `openid`, `profile`, and `email` scopes are requested.

The local endpoints remain:

- `http://localhost:8080/oauth2/authorization/google`
- `http://localhost:8080/login/oauth2/code/google`
- Frontend origin `http://localhost:3000`, configurable with `SMARTTIJARA_FRONTEND_URL`.

Google resolution uses provider `GOOGLE` and stable OIDC `sub`. Existing subjects resolve
first. A new link requires verified email, normalizes it with the existing email convention,
and locks the existing matching account. It changes only `google_subject`, preserving
seller/tenant UUID, password hash, personal phone, name, plan, business data, and onboarding.
Another subject cannot replace an established link. Unique subject/email constraints and
bounded retries in separate transactions prevent concurrent duplicate resolution.

New Google accounts share the existing seller initialization and registration event. They
start with null password, null personal phone, the FREE plan, and existing incomplete
WhatsApp onboarding. No fake credentials or phone values are generated.

## H–L. Phone, onboarding, JWT, and temporary state

After validated OIDC, `AuthService.authenticateSeller` issues the existing SmartTijara JWT.
Password and Google use the same JWT generation, roles, expiry, tenant principal, and
shared cookie helper. The JWT filter now also accepts that existing cookie, with an
explicit bearer header retaining priority. Google access/ID tokens never authenticate APIs,
and provider authorized clients/tokens are not retained.

The OAuth handshake uses a short-lived HTTP session for state/nonce only, with a five-minute
absolute and idle lifetime. Global security-context storage remains stateless. The temporary
session and OIDC security context are cleared on success/failure.

Missing/invalid SmartTijara personal phone routes to `/auth/phone`; a complete phone resumes
existing WhatsApp onboarding or the dashboard. The phone screen restores the existing
session metadata through protected `GET /api/auth/session`, using cookie authentication. It starts with an empty phone input.
The session read returns seller metadata and redirect state without exposing the JWT; it does not renew the validated JWT expiry or introduce a refresh-token mechanism.

`POST /api/auth/profile/phone` accepts only `{ "personalPhone": "..." }`. The controller
uses the authenticated seller; request user IDs never choose the target. A transaction
locks that seller, validates/normalizes manual input, and fills the existing personal phone
field. A valid stored phone cannot be overwritten by this completion endpoint. A subsequent
session read supplies the normal onboarding/dashboard redirect. Repeated Google login then
skips the completed phone step.

`OnboardingStatusFilter` checks required phone before its existing onboarding exemptions,
including when Redis says WhatsApp READY or mock delivery is enabled. While missing phone,
it permits only profile/session reads, phone completion, and logout. Protected business APIs,
prompt updates, and WhatsApp setup endpoints remain gated. Deleted sellers are rejected even
with a stale READY cache. Existing WhatsApp rules still apply after phone completion.

Google phone is never requested, read, imported, inferred, prefilled, or written. The domain
resolver accepts only subject, email, verified-email flag, and name, making phone claims
unavailable to it. Tests include hypothetical conflicting provider phone claims.

## M–N. Frontend

Login and registration reuse one white, bordered secondary “Continuer avec Google” button.
It performs full browser navigation to the backend. Existing password forms and auth design
remain. The dedicated phone step reuses AuthShell/AuthField/AuthButton, French copy, a real
label, `type=tel`, telephone autocomplete, associated validation errors, pending states,
visible focus, and a logout recovery action. It asks for no name, email, or password.

The dashboard checks sanitized `phoneCompletionRequired`; API error handling honors the
phone gate. Cookie-backed OAuth restores the same browser auth storage used by password
login. Logout clears both the backend cookie and browser auth state after API success.

## O–V. Files and verification

All paths below are repository-relative. Existing unrelated working-tree changes were
present before this request and were preserved.

Backend application and configuration:

```
.env.example
docker-compose.yml
api-gateway/pom.xml
api-gateway/src/main/resources/application.yml
api-gateway/src/main/resources/db/migration/V31__add_google_identity_to_sellers.sql
api-gateway/src/main/java/com/smarttijara/auth/AuthController.java
api-gateway/src/main/java/com/smarttijara/auth/AuthCookies.java
api-gateway/src/main/java/com/smarttijara/auth/AuthDTOs.java
api-gateway/src/main/java/com/smarttijara/auth/AuthService.java
api-gateway/src/main/java/com/smarttijara/auth/GoogleIdentityService.java
api-gateway/src/main/java/com/smarttijara/auth/GoogleOAuthFailureHandler.java
api-gateway/src/main/java/com/smarttijara/auth/GoogleOAuthSuccessHandler.java
api-gateway/src/main/java/com/smarttijara/auth/PhoneNumberUtils.java
api-gateway/src/main/java/com/smarttijara/auth/Seller.java
api-gateway/src/main/java/com/smarttijara/auth/SellerPersistenceService.java
api-gateway/src/main/java/com/smarttijara/auth/SellerRepository.java
api-gateway/src/main/java/com/smarttijara/config/GoogleOAuthConfiguration.java
api-gateway/src/main/java/com/smarttijara/config/GoogleOAuthProperties.java
api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java
api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java
api-gateway/src/main/java/com/smarttijara/security/OnboardingGateResponse.java
api-gateway/src/main/java/com/smarttijara/security/OnboardingStatusFilter.java
api-gateway/src/main/java/com/smarttijara/security/TemporaryOAuth2AuthorizationRequestRepository.java
```

Backend tests:

```
api-gateway/src/test/java/com/smarttijara/auth/AuthServicePhoneCompletionTest.java
api-gateway/src/test/java/com/smarttijara/auth/GoogleIdentityServiceTest.java
api-gateway/src/test/java/com/smarttijara/auth/GoogleOAuthHandlersTest.java
api-gateway/src/test/java/com/smarttijara/auth/SellerPersistenceServiceGoogleTest.java
api-gateway/src/test/java/com/smarttijara/migration/FlywayV31GoogleIdentityMigrationTest.java
api-gateway/src/test/java/com/smarttijara/security/GoogleOAuthDisabledSecurityIntegrationTest.java
api-gateway/src/test/java/com/smarttijara/security/GoogleOAuthSecurityIntegrationTest.java
api-gateway/src/test/java/com/smarttijara/security/JwtAuthFilterTest.java
api-gateway/src/test/java/com/smarttijara/security/OnboardingStatusFilterTest.java
api-gateway/src/test/java/com/smarttijara/security/TemporaryOAuth2AuthorizationRequestRepositoryTest.java
api-gateway/src/test/java/com/smarttijara/security/UrlSecurityValidatorTest.java
```

Frontend, tests, and documentation:

```
web-widget/lib/api.ts
web-widget/lib/phone.ts
web-widget/app/auth/login/page.tsx
web-widget/app/auth/register/page.tsx
web-widget/app/auth/_components/auth-shell.tsx
web-widget/app/auth/_components/google-auth-button.tsx
web-widget/app/auth/auth.css
web-widget/app/auth/google/callback/page.tsx
web-widget/app/auth/phone/page.tsx
web-widget/app/dashboard/layout.tsx
web-widget/tests/auth-login.test.cjs
web-widget/tests/auth-google-phone.test.cjs
web-widget/tests/auth-session.test.cjs
web-widget/tests/auth-google-phone.browser.cjs
web-widget/docs/frontend/AUTH_GOOGLE_PHONE_REVIEW.md
docs/google-auth-implementation.md
```

Generated evidence is in `web-widget/output/playwright/google-phone/`:
`login-390.png`, `login-430.png`, `login-1440.png`, `register-390.png`,
`register-430.png`, `register-1440.png`, `phone-390.png`, `phone-430.png`,
`phone-768.png`, `phone-1440.png`, `phone-error-390.png`,
`phone-keyboard-height-390.png`, `browser-results.json`, and `visual-lint.json`.
`backend-verification.json` records the final gate summary and backend test-class counts.
Next.js rebuilds also updated generated `.next` content and `tsconfig.tsbuildinfo`.

The real filter-chain tests cover optional Google startup, identity-only scopes, state
mismatch/cancellation, temporary-session expiry, no stored Google authorized clients,
stateless context repositories, JWT bearer/cookie identity, tenant mismatch, private
products/conversations APIs, required-phone gates, CSRF, caller-supplied user ID isolation,
secure cookie/logout behavior, and unchanged session JWT expiry.

Domain tests cover linked/new users, verified/unverified email, safe password-account
linking, linking conflicts, unique-constraint retry/no duplicates, missing/invalid phone,
manual normalization/persistence, preserved existing phone, repeated login, password
regression, and preservation of a linked account during abandoned-registration checks.
The real PostgreSQL migration test upgrades V30 to V31, compares an existing seller row,
validates unique subject/email constraints and credential presence, permits null phone and
password for Google-only accounts, and validates old Flyway checksums.

An existing SSRF unit test depended on external CDN DNS and failed when
`res.cloudinary.com` did not resolve on this machine. Its DNS fixture is now deterministic;
additional tests confirm DNS failure and mixed public/private IP results remain denied.
The production SSRF validator is unchanged. The standalone migration test uses the same
nontransactional Flyway/locking settings as `application-test.yml`, required by legacy
concurrent index migrations.

Browser verification renders the compiled production Next.js UI and mocks API/OIDC state.
Fourteen focused Node tests and eleven browser scenario groups pass. All ten required
responsive captures pass actionable layout checks; extra captures cover a field error and
a compact keyboard-height viewport. Physical mobile keyboard behavior remains a manual
check. Preserved desktop decoration has existing raw lint findings, documented in the
frontend report; the new controls have no major findings.

Manual test matrix:

| Case | Automated evidence | Live Google result |
| --- | --- | --- |
| A: new Google account → phone → onboarding | Domain/handler/filter/browser tests | Not performed |
| B: second Google login skips completed phone | Domain and browser tests | Not performed |
| C: verified matching password account preserves phone/password/tenant | Identity and handler tests | Not performed |
| D: matching account missing phone requires completion | Identity/service/filter/browser tests | Not performed |
| E: Google cancellation returns friendly login error | Real callback state/failure chain and browser tests | Simulated |
| F: password login/register remain functional | Existing backend regressions plus compiled-browser tests | API fixtures in browser |
| G: hypothetical Google phone is ignored | OIDC handler claim fixture and preserved-domain phone tests | Covered without requesting a phone scope |

Final gates:

| Gate | Result |
| --- | --- |
| Repository CI command `mvn -B -ntp clean verify` | PASS: 375 tests in 47 classes; zero failures/errors/skips |
| PostgreSQL/Flyway startup and V30 → V31 migration tests | PASS: all existing checksums validate; existing row snapshot preserved |
| `npm run lint` | PASS |
| `npm run typecheck` | PASS |
| `npm run build` | PASS |
| Focused frontend Node tests | PASS: 14 |
| Compiled production browser scenarios | PASS: 11 groups; API/OIDC fixtures mocked |
| Requested responsive captures | PASS: all 10 widths/routes captured and reviewed |
| `git diff --check` | PASS |
| `docker compose --progress=plain build api-gateway web-widget --no-cache` | PASS: both final application images built |

The host Maven run used Temurin 23 with the repository's Java 21 release target; the Docker
build used the configured Temurin 21 Maven builder. Existing Java warnings and Next lint
deprecation/workspace-lockfile notices do not fail these gates. No production database data
or running application containers were changed by the isolated tests/builds.

## W. Limits and manual follow-up

Tests mock Google identity and use isolated test databases; live account selection and consent
on Google's site require a manual local test. Google Cloud credentials and redirect registration
must match the documented local URLs. Production frontend and API browser traffic must share the same hostname, normally through an HTTPS reverse proxy. Different ports work on localhost. Different subdomains are not sufficient: the frontend must be able to read the host-only `XSRF-TOKEN` cookie. Authentication and CSRF cookies default to Secure independently of the request scheme, and the production profile rejects disabling Secure authentication cookies. Plain HTTP development requires `SMARTTIJARA_AUTH_COOKIE_SECURE=false`. Configure both `NEXT_PUBLIC_API_URL` and `NEXT_PUBLIC_AI_API_URL` before building the frontend image; keep internal AI endpoints behind authenticated proxy routes.

The repository has no disabled-account field or refresh-token mechanism. No new account status
or refresh architecture is invented. Missing/deleted accounts are rejected. Logout removes the
browser cookie/storage; stateless bearer tokens retain the existing expiry/revocation behavior.
Google-only accounts cannot use password login, and the existing password confirmation rule
for replacing a completed phone is preserved; adding password setup/re-authentication is outside
this change.
