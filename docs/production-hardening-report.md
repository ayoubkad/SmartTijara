# SmartTijara production hardening report

Date: 2026-10-02. Baseline: `6e3691a0` on `main`, identical to the originally
checked-out `feature/intagrame` branch. The original working tree was clean.
No commits, pushes, history rewrites, or production deployment were performed.
The existing developer stack and its data volumes are preserved.

## 1. Executive summary

Implemented cookie-only browser authentication, credentialed SSE without URL
JWTs, explicit infrastructure secrets, optional Compose profiles, stricter image
optimization, repository cleanup, and a project-specific security policy.
Password, Google identity, phone completion, WhatsApp onboarding, Evolution,
CSRF, tenant-header enforcement, existing AI behavior, and dashboard/design
remain covered by existing and new tests. Final application verification passed
394 Java tests, 205 AI tests, 54 frontend Node tests, and five browser suites.
Cold Docker verification also passed for the seven-service core on fresh volumes,
including real cookie/CSRF authentication and valid migration/vector indexes.
This verification is local; no production deployment or GitHub CI run occurred.

## 2. Changes by priority

### P0

- Infrastructure credentials use environment variables. Core configuration
  fails when mandatory values are absent. Optional profiles have runtime secret
  guards because Compose interpolates disabled-profile variables too. Optional
  credentials cannot block core configuration, and optional services cannot
  start with upstream public credential defaults.
- Internal service secrets have no development fallback. Gateway and AI startup
  reject missing, weak, and former public default secrets with safe diagnostics.
- Provider/input error logs use fixed context, exception class, safe status and
  correlation identifiers. Removed raw exception messages/throwables, upstream
  bodies, signed media/backup URLs and raw failure tracing from reviewed gateway
  and AI paths. Synthetic-marker regressions cover rendered messages and
  traceback/throwable data, including malformed JSON and provider failures.
- Removed MinIO client dependency on unavailable prebuilt `minio/mc`. The
  initializer uses the official AWS CLI v2 S3 API, pinned to `2.37.8`, with an
  internal endpoint, authenticated readiness retries, idempotent bucket creation,
  and final access verification. Real creation failures do not become success.
- Anonymous MinIO server/client registry access was unavailable during checks.
  The optional server builds official upstream source at immutable commit
  `9e49d5e7a648f00e26f2246f4dc28e6b07f8c84a`, with a verified source checksum,
  pinned public Go/Alpine image digests, and the AGPL license retained.
- Fixed two additional cold-start/build defects exposed by Docker verification:
  the gateway Dockerfile no longer requires an ignored local Maven directory;
  a production Flyway customizer selects PostgreSQL session-scoped advisory
  locking so V22's concurrent index creation does not wait for its own lock
  transaction. Normal transactional migrations remain enabled.

### P1

- Browser JWT storage and automatic bearer-header generation removed. Existing
  legacy token keys are deleted from local/session storage without reading them.
  Seller ID/name are UI metadata, never an authentication authority.
- Login, registration and session JSON no longer expose the JWT. Internal DTO
  access remains available for cookie issuance. Existing explicit bearer
  authentication remains accepted for non-browser callers with existing tokens.
- Auth cookies default to HttpOnly, Secure, SameSite=Lax, Path=/. Production
  rejects disabling Secure cookies, including behind TLS termination. Local HTTP
  development requires an explicit opt-out. OAuth temporary cookies and CSRF
  cookies use consistent secure settings.
- Axios remains credentialed with its CSRF warmup/header behavior intact.
  Dashboard/profile/onboarding bootstrap uses server-authoritative cookie state.
  Logout expires the cookie, clears UI metadata, and closes streams.
- EventSource sends credentials; the conversation URL has no token parameter.
  The backend rejects query-only `access_token` authentication. Stream sharing
  includes non-sensitive account identity internally; logout/account changes
  close connections and cross-tab changes reload session context. This prevents
  reusing an open stream authenticated for the previous seller.
- Default Compose contains core application services and Evolution. Crawling and
  Langfuse/storage services use `crawl` and `observability` profiles. Core has no
  required dependency on disabled integrations. CI starts only seven core
  services, excluding Evolution, optional observability and crawling.
- The production image receives both browser gateway and AI URLs at build time.
  The optional GPU server has an explicit `llm` profile; the obsolete Chroma
  dependency was removed from the overlay.

### P2

- Next.js remote image optimization permits only HTTPS `res.cloudinary.com`,
  standard port and `/image/upload/**` paths, proven by repository upload code.
  Live checks accepted a Cloudinary image (200) and rejected an unapproved host
  (400). No landing/dashboard visual source was redesigned.
- Patched Next/eslint-config-next to 15.5.24, Axios to 1.20.0 and PostCSS to
  8.5.23 after audit found a critical AVIF image-optimizer advisory. This stays
  within existing major versions. Next's patched optimizer mitigates AVIF input.
  See the [official Next.js advisory](https://github.com/vercel/next.js/security/advisories/GHSA-2xp9-vwfh-vxw4).
- Removed obsolete root patch scripts and generated artifacts after searching
  CI, package/Maven/Docker configuration, documentation and developer tooling.
  Useful diagnostics moved into `scripts/debug/`; global test entry points remain.
- Removed tracked TypeScript build cache and generated Playwright CLI traces.
  Cookie jars, patches, build caches, traces and interrupted k6 credential
  temporary files are ignored.
- Rewrote SECURITY.md for `main`, private GitHub reporting when enabled,
  responsible disclosure, scope, a seven-day acknowledgement target, and secret
  redaction. No release versions or private email address were invented.

## 3. Files changed and cleanup decisions

The complete path inventory is appended below. Main areas are gateway security
and migration startup, AI internal credentials, browser authentication/SSE,
Docker/CI/configuration, operational tooling, tests and relevant documentation.
CodeQL, Qodana workflow files and `qodana.yaml` remain unchanged.

| Root item | Decision | Reason |
| --- | --- | --- |
| `cookies.txt`, `diff.patch` | DELETE + IGNORE | Generated debug exports; no executable dependency |
| `fix_*`, `patch_*`, `update_evolution_webhook.py` | DELETE | Unreferenced one-off source rewrites, superseded by checked-in source |
| `script.js` | DELETE | Unrelated QuickPizza example |
| `test_db.py` | DELETE | Empty database probe with no actual assertion |
| `test_post.py`, `test_request.py` | DELETE | Fixed-tenant manual HTTP probes, superseded by scoped application tests |
| `reproduce_crash.py` | MOVE | Retained as `scripts/debug/reproduce_chat_validation.py`, using synthetic identity |
| `test_redis_set.py` | MOVE | Retained as `scripts/debug/redis_set_nx.py`, explicit URL and unique temporary key |
| `test_serialize.java` | MOVE | Standalone Jackson diagnostic retained under `scripts/debug/` |
| `ci_full_test.sh`, `run_fastapi_tests.sh`, `stress_test.mjs`, root configs/docs | KEEP | Intentional global developer entry points and configuration |
| `web-widget/tsconfig.tsbuildinfo`, `.playwright-cli/` traces | DELETE/UNTRACK + IGNORE | Generated caches/traces |

## 4. Authentication architecture before and after

Before: HttpOnly JWT cookie plus the same JWT in browser localStorage, bearer
headers generated from that store, and a main JWT in the SSE URL.

After: HttpOnly Secure JWT cookie plus readable CSRF cookie/header and
credentialed Axios/EventSource requests. Session JSON contains metadata, browser
storage contains only UI metadata, and stream URLs contain no credentials.
Google still resolves OIDC identity into the same SmartTijara seller/JWT cookie;
provider tokens are not retained. Existing OAuth state/nonce and five-minute
handshake storage remain protected. Session reads do not extend JWT lifetime.

Compatibility: external clients consuming the old JSON `token` field must
migrate to cookies. Non-browser load-test fixtures now obtain the issued cookie
without exposing a token to browser JavaScript. Logout removes browser access;
it does not revoke a previously stolen stateless bearer token before expiry.

## 5. Docker architecture before and after

Before: a default full infrastructure stack and CI `compose up` coupled core
validation to MinIO/Langfuse/ClickHouse/Firecrawl pulls and public secret defaults.

After: core services and optional profiles, explicit secrets, guarded optional
startup, health-based ordering, production secure-cookie enforcement, and an
isolated CI overlay with disposable random credentials. The vector initializer
waits for gateway readiness after Flyway. The core smoke starts PostgreSQL,
Redis, gateway, vector-index, FastAPI, worker and dashboard. It needs no provider
account or connected WhatsApp session. CI also runs Node auth tests, a production
browser auth fixture and real gateway cookie/CSRF checks.

## 6. Security decisions and improvements

CSRF was not disabled; only the existing separately authenticated internal and
webhook routes retain exemptions. Trusted finite CORS origins remain required.
Authenticated seller identity continues to reject conflicting tenant headers.
Removed WhatsApp media-key and raw-message logging. Reviewed provider, webhook,
internal and generic-error logs omit exception/payload contents and attached
throwables, which can otherwise contain secrets. AI failure traces and
escalation reasons use fixed context/class while classification and fallback
behavior remain unchanged. AI internal credentials are attached only to internal
paths on the configured gateway origin, preventing credential forwarding to an
unrelated URL. Operational scripts require explicit infrastructure credentials,
sanitize failures, and create ignored k6 fixtures atomically with mode 0600.
CI Python tests use a synthetic provider-key placeholder instead of injecting
the repository's real Gemini secret; provider calls remain mocked.

Production browser/gateway traffic must share a hostname so frontend JavaScript
can read the host-only CSRF cookie. Different subdomains are not supported merely
by enabling CORS. Prefer an HTTPS reverse proxy on one origin. Existing FastAPI
merchant-ID browser routes must remain private behind authenticated proxy
routing; direct exposure is a pre-existing tenant-authentication gap.

## 7. Commands and exact verification results

| Command/check | Result |
| --- | --- |
| Baseline `git status`, `git log -1 --oneline` | Clean tree; `6e3691a0`; main matched original branch |
| Final Java21 `mvn -B -ntp -o clean verify` in official Maven/Temurin21 container | 394 tests, 51 suites, 0 failures/errors/skips; BUILD SUCCESS, 2m40s (earlier online verify: 385 passed) |
| Final targeted Java secret-log checks and related tests | 48 passed, 0 failures/errors/skips; 30.703s; earlier broader targeted set: 69 passed |
| Final AI `venv_311/bin/python -m pytest -q` with fresh pgvector15/Redis and existing SQL schema | 205 passed, 0 skipped, 2 existing deprecation warnings; 10.32s (earlier full suite: 191 passed) |
| Final targeted AI security/logging and related tests | 107 passed; 6.98s; 14 new captured-log regressions in final suite |
| `npm ci` with final lockfile | PASS |
| `npm run lint` | PASS, no ESLint warnings |
| `npm run typecheck` | PASS |
| `npm run build` on Next15.5.24 | PASS |
| `npm test` | 54 passed, 0 failed |
| Five existing browser runners | PASS using production Next and Chrome154.0.8037.58; synthetic provider/API fixtures |
| Auth browser | 13 flow checks, 10 captures: Google/session/phone/password/register/logout/onboarding/dashboard/SSE/navigation |
| Commerce browser | 20 surface/viewport checks |
| Live Next image optimizer | approved Cloudinary 200/image/jpeg; unapproved host 400 |
| `python3 -m unittest discover -s scripts/infra/tests -v` | 11 passed; final continuation run 5.495s |
| `PYTHONPATH=ai-service ...python -m unittest discover -s scripts/tests -v` | 10 passed; final continuation run 0.022s |
| `docker compose config --quiet` | PASS |
| Core/optional/production/CI Compose model checks | PASS; missing core secret rejected, optional secrets do not block core |
| Real gateway cookie/CSRF smoke after final cold rebuild | PASS register/login/session/logout, CSRF rejection, cookie expiry, no JWT JSON |
| AWSCLI initializer with clean existing official MinIO server | PASS two idempotent runs; no account credentials needed |
| Final cold seven-service Docker smoke | PASS `compose up --wait --wait-timeout 300 --build`; PostgreSQL/Redis/gateway/web/AI API/worker healthy, vector-index exited 0, AI `/ready` 200; fresh volumes and random loopback ports (CI timeout is 600s) |
| Cold PostgreSQL migration/index check | PASS V22 and V31 applied; concurrent WhatsApp and HNSW indexes valid |
| Pinned-source MinIO build/initializer | PASS source image build, exact release/commit, readiness, actual AWSCLI2.37.8 initializer twice, invalid credentials rejected (exit 1); disposable resources removed |
| Shell/Python syntax and `git diff --check` | PASS |
| Production-source token-storage and `access_token` searches | No JWT persistence or SSE query-token path; deliberate legacy cleanup fixtures remain in tests |
| CodeQL/Qodana | Configurations unchanged; remote GitHub jobs not executed from this checkout |

Browser runners: `auth-google-phone.browser.cjs`,
`customer-workspace.browser.cjs`, `commerce-visual.browser.cjs`,
`cross-page-polish.browser.cjs`, and `final-polish.browser.cjs`. They used
`PLAYWRIGHT_BROWSER_CHANNEL=chrome`, an isolated production preview port, and
synthetic accounts. Managed Chromium download stalled; installed Chrome ran all
suites successfully. Java tests used isolated Testcontainers and the official
Java21 runtime; no existing database was used. AI tests used fresh disposable
containers and explicitly disabled observability credentials/exporters.

Final core invocation used the CI overlay with an isolated project and generated
private environment file:

```sh
SMARTTIJARA_CI_ENV_FILE=/tmp/smarttijara-hardening-final.env \
CI_POSTGRES_PORT=0 CI_REDIS_PORT=0 CI_GATEWAY_PORT=0 CI_AI_PORT=0 CI_WEB_PORT=0 \
docker compose --env-file /tmp/smarttijara-hardening-final.env \
  -p smarttijara-hardening-final -f docker-compose.yml -f docker-compose.ci.yml \
  up --wait --wait-timeout 300 --build \
  postgres redis api-gateway vector-index fastapi fastapi-worker web-widget
python3 scripts/infra/smoke_cookie_auth.py http://127.0.0.1:<random-gateway-port>
```

Sanitized local evidence is retained under `web-widget/output/hardening/`, an
ignored artifact directory. Its core health, cookie smoke and migration logs
contain results without credentials. Core images were rebuilt after both final
logging audits; the second cold startup and cookie/migration checks passed on
that exact application source. The disposable core project, MinIO verification
resources and temporary credentials were removed after verification; the
existing developer stack and volumes were untouched.

## 8. Initial failures and root causes

- Four registration integration tests assumed WireMock was at localhost when
  Maven itself ran inside Docker. They now use `wireMock.getHost()`, obtain the
  authentication cookie instead of JSON JWT, and pass in the complete suite.
- Old visual test fixtures used obsolete dialog roles, menu labels and tab order.
  Updated interactions/assertions to the existing product UI without changing
  production UI or removing coverage; all five runners pass.
- Cold Docker startup exposed a Flyway transactional advisory lock/concurrent
  index deadlock masked by test-only configuration. Replaced that test-only
  workaround with production configuration and a true Boot cold-migration test.
- Gateway image build exposed the ignored Maven-cache COPY prerequisite and
  local Docker Maven TLS/network failures. Source no longer depends on that
  directory or disables TLS; cache seeding for local verification is separate
  from the committed Dockerfile.
- A first isolated AI run inherited Langfuse exporter state and emitted a
  shutdown logging error after all tests passed. Explicitly disabled that state
  and reran: 191 passed with only two deprecation warnings.
- Final security review demonstrated that CR/LF sanitization still logs secrets
  embedded in provider error bodies and Jackson malformed-input exceptions.
  Fixed the reviewed logs and added captured-log regressions; final Java verify
  passes all 394 tests, including nine added logging cases.
- New AI log-regression fixture initially passed batch arguments in the wrong
  order; corrected to explicit keywords. Preserving the existing private DLQ
  diagnostics then exposed a missed raw inference-handler logger in single and
  batch regressions. Replaced it with class/context/correlation diagnostics.
  Final targeted 107 and complete 205 tests pass, including 14 new logging cases.

No remaining application test failure is recorded. Docker build/start evidence
and any environment-specific failure are qualified above rather than inferred
from passing application tests.

## 9. Remaining risks and technical debt

- Rotate previously exposed infrastructure/internal credentials and inspect
  historical Git/log copies. Current-tree cleanup does not erase old exposure.
  Environment changes do not update credentials inside existing database volumes;
  rotate roles/services deliberately and validate backups first.
- MinIO community repositories are archived. Source pinning makes the optional
  stack reproducible; it does not provide an ongoing supported storage lifecycle.
- Final npm audit has six transitive findings: four high (`brace-expansion`,
  `browserslist`, `js-yaml`, `sharp`), one moderate and one low. No critical finding
  remains. Sharp0.34.5 was not forcibly replaced across Next's native dependency
  contract; patched Next mitigates the verified AVIF input issue.
- FastAPI dashboard/WhatsApp merchant-ID endpoints lack their own tenant-auth
  dependency. Keep them behind authenticated proxy routing; do not publish the
  internal service directly. A gateway-owned routing/authentication change needs
  a focused follow-up.
- Live Google consent/token exchange, real WhatsApp pairing, Gemini calls and
  full Firecrawl/Langfuse runtime integration were not exercised using real
  credentials. Existing/new tests cover application integration contracts.
- Legacy Evolution `webhook_secret` query authentication remains for compatibility;
  automatic provisioning and documentation prefer the outbound secret header.
- Stateless JWT logout does not revoke a stolen token; no refresh/revocation
  architecture was invented. JSON-token consumers require migration to cookies.
- DLQ replay retains existing fallback behavior when an explicitly configured
  database is unreachable, so conversation-drift checks can be unavailable.
- Existing private Redis DLQ payloads retain raw messages and `final_error`
  diagnostics for replay compatibility. Treat those records as sensitive, with
  restricted access and retention. Failure logs, public responses, escalation
  diagnostics and failure tracing omit those contents.
- No new SQL migration: Flyway SQL files remain unchanged. Compose2.24.4+ is
  required for the isolated overlay reset/override tags.

## 10. Recommended next step

Review the working-tree diff and rotate previously public secrets before any
production rollout. Configure same-host HTTPS routing and an authenticated AI
boundary, then run the final core CI and targeted staging Google/WhatsApp flows.
Handle remaining dependency advisories and supported object-storage selection
as separate scoped changes. Run actual GitHub CodeQL/Qodana/CI after a human
chooses to commit/push; this task did neither.

### Existing installation startup follow-up

The user's existing gateway later failed in a restart loop because its private
`.env` still supplied the former public internal secret. The new validator
correctly rejected that value; PostgreSQL/Flyway and the healthcheck were working.
Replaced only `SMARTTIJARA_INTERNAL_API_SECRET` with a cryptographically random
value, set `.env` permissions to `0600`, and recreated the gateway and both AI
roles with the shared value. Resumed the blocked dashboard and vector job.
Gateway/AI/dashboard now return HTTP 200, gateway readiness is `UP`, all four
application containers are healthy with zero restarts, and vector-index exited
0. The read-only internal-auth check rejects a request without the secret (401)
and reaches UUID validation with it (400). PostgreSQL/Redis data volumes were
retained; no test account or data record was created. The targeted repair used
`--no-deps`; a subsequent full Compose launch refreshed the PostgreSQL container
environment while retaining its data volume.
The deployment guide now explains this upgrade requirement and why `restart`
does not refresh container environment values. No security validator was relaxed.

## Complete path inventory

### Added or modified

- `.env.example` (modified)
- `.github/workflows/ci.yml` (modified)
- `.gitignore` (modified)
- `.qoder/repowiki/en/content/API Gateway Service/Authentication & Authorization.md` (modified)
- `.qoder/repowiki/en/content/Project Overview/Project Overview.md` (modified)
- `.qoder/repowiki/en/content/Security & Authentication/Authentication Flows & User Management.md` (modified)
- `.qoder/repowiki/en/content/Security & Authentication/JWT Configuration & Token Management.md` (modified)
- `.qoder/repowiki/en/content/Web Widget/Authentication System.md` (modified)
- `.qoder/repowiki/en/content/Web Widget/Customer Widget.md` (modified)
- `.qoder/repowiki/knowledge/en/SmartTijara Omnichannel Commerce Platform/_module.yaml` (modified)
- `GEMINI.md` (modified)
- `README.md` (modified)
- `SECURITY.md` (modified)
- `ai-service/app/chat_worker.py` (modified)
- `ai-service/app/config.py` (modified)
- `ai-service/app/db.py` (modified)
- `ai-service/app/langfuse_tracing.py` (modified)
- `ai-service/app/main.py` (modified)
- `ai-service/app/url_validator.py` (modified)
- `ai-service/app/worker.py` (modified)
- `ai-service/conftest.py` (modified)
- `ai-service/scripts/replay_dlq.py` (modified)
- `ai-service/test_chat_worker.py` (modified)
- `ai-service/test_internal_auth.py` (new)
- `ai-service/test_safe_logging.py` (new)
- `api-gateway/Dockerfile` (modified)
- `api-gateway/src/main/java/com/smarttijara/auth/AbandonedOnboardingCleanupJob.java` (modified)
- `api-gateway/src/main/java/com/smarttijara/auth/AuthController.java` (modified)
- `api-gateway/src/main/java/com/smarttijara/auth/AuthCookies.java` (modified)
- `api-gateway/src/main/java/com/smarttijara/auth/AuthDTOs.java` (modified)
- `api-gateway/src/main/java/com/smarttijara/auth/AuthService.java` (modified)
- `api-gateway/src/main/java/com/smarttijara/auth/EvolutionInstanceWebhookConfigurer.java` (modified)
- `api-gateway/src/main/java/com/smarttijara/auth/EvolutionOnboardingClient.java` (modified)
- `api-gateway/src/main/java/com/smarttijara/auth/EvolutionWebhookStartupSynchronizer.java` (modified)
- `api-gateway/src/main/java/com/smarttijara/auth/GoogleOAuthSuccessHandler.java` (modified)
- `api-gateway/src/main/java/com/smarttijara/auth/SellerPersistenceService.java` (modified)
- `api-gateway/src/main/java/com/smarttijara/auth/WhatsAppHealthCheckJob.java` (modified)
- `api-gateway/src/main/java/com/smarttijara/auth/WhatsAppProvisioningService.java` (modified)
- `api-gateway/src/main/java/com/smarttijara/config/FlywayPostgresConfiguration.java` (new)
- `api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java` (modified)
- `api-gateway/src/main/java/com/smarttijara/config/SecurityConfigurationValidator.java` (new)
- `api-gateway/src/main/java/com/smarttijara/conversation/ConversationHistoryService.java` (modified)
- `api-gateway/src/main/java/com/smarttijara/conversation/ConversationInternalController.java` (modified)
- `api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java` (modified)
- `api-gateway/src/main/java/com/smarttijara/conversation/FailedAgentReplyService.java` (modified)
- `api-gateway/src/main/java/com/smarttijara/conversation/InternalConversationController.java` (modified)
- `api-gateway/src/main/java/com/smarttijara/exception/GlobalExceptionHandler.java` (modified)
- `api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java` (modified)
- `api-gateway/src/main/java/com/smarttijara/security/UrlSecurityValidator.java` (modified)
- `api-gateway/src/main/java/com/smarttijara/webhook/EvolutionApiService.java` (modified)
- `api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java` (modified)
- `api-gateway/src/main/java/com/smarttijara/webhook/InternalChatController.java` (modified)
- `api-gateway/src/main/java/com/smarttijara/webhook/LiveChatDebouncer.java` (modified)
- `api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java` (modified)
- `api-gateway/src/main/java/com/smarttijara/webhook/NotificationController.java` (modified)
- `api-gateway/src/main/resources/application.yml` (modified)
- `api-gateway/src/test/java/com/smarttijara/auth/AuthControllerLoginTest.java` (modified)
- `api-gateway/src/test/java/com/smarttijara/auth/AuthControllerRegisterTest.java` (modified)
- `api-gateway/src/test/java/com/smarttijara/auth/AuthCookiesTest.java` (new)
- `api-gateway/src/test/java/com/smarttijara/auth/ProviderAndInputLogSecurityTest.java` (new)
- `api-gateway/src/test/java/com/smarttijara/auth/RegistrationOnboardingTest.java` (modified)
- `api-gateway/src/test/java/com/smarttijara/config/SecurityConfigurationValidatorTest.java` (new)
- `api-gateway/src/test/java/com/smarttijara/conversation/ConversationServiceCustomerTest.java` (modified)
- `api-gateway/src/test/java/com/smarttijara/migration/FlywayProductionConfigurationTest.java` (new)
- `api-gateway/src/test/java/com/smarttijara/security/GoogleOAuthSecurityIntegrationTest.java` (modified)
- `api-gateway/src/test/java/com/smarttijara/security/JwtAuthFilterTest.java` (modified)
- `api-gateway/src/test/java/com/smarttijara/testsupport/SafeLogCapture.java` (new)
- `api-gateway/src/test/resources/application-test.yml` (modified)
- `ci_full_test.sh` (modified)
- `docker-compose.ci.yml` (new)
- `docker-compose.prod.yml` (modified)
- `docker-compose.sre.yml` (modified)
- `docker-compose.yml` (modified)
- `docs/docker-deployment.md` (new)
- `docs/google-auth-implementation.md` (modified)
- `docs/production-hardening-report.md` (new)
- `infrastructure/minio/Dockerfile` (new)
- `monitoring/k6/prepare_tenants.py` (modified)
- `scripts/db/ensure_vector_index.sh` (modified)
- `scripts/debug/README.md` (new)
- `scripts/debug/redis_set_nx.py` (new)
- `scripts/debug/reproduce_chat_validation.py` (new)
- `scripts/debug/test_serialize.java` (new)
- `scripts/infra/create_ci_env.py` (new)
- `scripts/infra/init_langfuse_bucket.sh` (new)
- `scripts/infra/smoke_cookie_auth.py` (new)
- `scripts/infra/tests/test_compose_profiles.py` (new)
- `scripts/infra/tests/test_minio_init.py` (new)
- `scripts/tests/test_operational_secrets.py` (new)
- `web-widget/Dockerfile` (modified)
- `web-widget/app/auth/login/page.tsx` (modified)
- `web-widget/app/auth/register/page.tsx` (modified)
- `web-widget/app/dashboard/customers/hooks/useConversationStream.ts` (modified)
- `web-widget/app/dashboard/layout.tsx` (modified)
- `web-widget/docs/frontend/AUTH_GOOGLE_PHONE_REVIEW.md` (modified)
- `web-widget/hooks/useDashboardOverview.ts` (modified)
- `web-widget/hooks/useWhatsAppEventStream.ts` (modified)
- `web-widget/hooks/useWhatsAppOnboarding.ts` (modified)
- `web-widget/lib/api.ts` (modified)
- `web-widget/lib/eventStream.ts` (modified)
- `web-widget/lib/sellerProfile.ts` (modified)
- `web-widget/next.config.ts` (modified)
- `web-widget/package-lock.json` (modified)
- `web-widget/package.json` (modified)
- `web-widget/tests/auth-google-phone.browser.cjs` (modified)
- `web-widget/tests/auth-google-phone.test.cjs` (modified)
- `web-widget/tests/auth-session.test.cjs` (modified)
- `web-widget/tests/commerce-visual.browser.cjs` (modified)
- `web-widget/tests/cross-page-polish.browser.cjs` (modified)
- `web-widget/tests/customer-workspace.browser.cjs` (modified)
- `web-widget/tests/dashboard-realtime.test.cjs` (modified)
- `web-widget/tests/event-stream.test.cjs` (modified)
- `web-widget/tests/final-polish.browser.cjs` (modified)
- `web-widget/tests/image-policy.test.cjs` (new)
- `web-widget/tests/seller-profile.test.cjs` (new)

### Removed or moved from old path

- `api-gateway/src/test/java/com/smarttijara/testsupport/TestFlywayPostgresConfiguration.java` (removed)
- `cookies.txt` (removed)
- `diff.patch` (removed)
- `fix_active_status.py` (removed)
- `fix_frontend.py` (removed)
- `patch_connection.py` (removed)
- `patch_controller_test.py` (removed)
- `patch_fastapi.py` (removed)
- `patch_fastapi_refresh.py` (removed)
- `patch_lenient.py` (removed)
- `patch_main.py` (removed)
- `patch_main_final.py` (removed)
- `patch_main_restore.py` (removed)
- `patch_mocks.py` (removed)
- `patch_qrcode_test.py` (removed)
- `patch_service.py` (removed)
- `patch_service2.py` (removed)
- `patch_test.py` (removed)
- `patch_test_safe.py` (removed)
- `patch_tests.py` (removed)
- `reproduce_crash.py` (removed)
- `script.js` (removed)
- `test_db.py` (removed)
- `test_post.py` (removed)
- `test_redis_set.py` (removed)
- `test_request.py` (removed)
- `test_serialize.java` (removed)
- `update_evolution_webhook.py` (removed)
- `web-widget/.playwright-cli/console-2026-09-29T12-19-41-765Z.log` (removed)
- `web-widget/.playwright-cli/console-2026-09-29T12-26-54-366Z.log` (removed)
- `web-widget/.playwright-cli/console-2026-09-29T15-09-01-741Z.log` (removed)
- `web-widget/.playwright-cli/console-2026-10-01T19-06-33-063Z.log` (removed)
- `web-widget/.playwright-cli/console-2026-10-01T19-15-50-558Z.log` (removed)
- `web-widget/.playwright-cli/console-2026-10-01T19-25-54-181Z.log` (removed)
- `web-widget/.playwright-cli/console-2026-10-01T19-51-52-887Z.log` (removed)
- `web-widget/.playwright-cli/console-2026-10-01T19-52-02-756Z.log` (removed)
- `web-widget/.playwright-cli/console-2026-10-01T19-58-49-552Z.log` (removed)
- `web-widget/.playwright-cli/console-2026-10-01T20-19-27-900Z.log` (removed)
- `web-widget/.playwright-cli/console-2026-10-01T20-20-24-815Z.log` (removed)
- `web-widget/.playwright-cli/console-2026-10-01T20-28-45-575Z.log` (removed)
- `web-widget/.playwright-cli/console-2026-10-01T20-32-03-233Z.log` (removed)
- `web-widget/.playwright-cli/page-2026-09-29T12-19-46-590Z.yml` (removed)
- `web-widget/.playwright-cli/page-2026-09-29T12-26-55-025Z.yml` (removed)
- `web-widget/.playwright-cli/page-2026-09-29T15-09-02-149Z.yml` (removed)
- `web-widget/.playwright-cli/page-2026-10-01T19-06-40-839Z.yml` (removed)
- `web-widget/.playwright-cli/page-2026-10-01T19-15-31-899Z.yml` (removed)
- `web-widget/.playwright-cli/page-2026-10-01T19-15-51-445Z.yml` (removed)
- `web-widget/.playwright-cli/page-2026-10-01T19-16-16-770Z.yml` (removed)
- `web-widget/.playwright-cli/page-2026-10-01T19-17-23-627Z.yml` (removed)
- `web-widget/.playwright-cli/page-2026-10-01T19-17-46-915Z.yml` (removed)
- `web-widget/.playwright-cli/page-2026-10-01T19-19-15-719Z.yml` (removed)
- `web-widget/.playwright-cli/page-2026-10-01T19-19-58-186Z.yml` (removed)
- `web-widget/.playwright-cli/page-2026-10-01T19-20-05-245Z.yml` (removed)
- `web-widget/.playwright-cli/page-2026-10-01T19-20-26-607Z.yml` (removed)
- `web-widget/.playwright-cli/page-2026-10-01T19-22-46-959Z.yml` (removed)
- `web-widget/.playwright-cli/page-2026-10-01T19-25-54-374Z.yml` (removed)
- `web-widget/.playwright-cli/page-2026-10-01T19-51-57-109Z.yml` (removed)
- `web-widget/.playwright-cli/page-2026-10-01T19-52-04-237Z.yml` (removed)
- `web-widget/.playwright-cli/page-2026-10-01T19-54-59-274Z.yml` (removed)
- `web-widget/.playwright-cli/page-2026-10-01T19-58-50-423Z.yml` (removed)
- `web-widget/.playwright-cli/page-2026-10-01T19-59-00-659Z.yml` (removed)
- `web-widget/.playwright-cli/page-2026-10-01T20-19-31-499Z.yml` (removed)
- `web-widget/.playwright-cli/page-2026-10-01T20-20-24-985Z.yml` (removed)
- `web-widget/.playwright-cli/page-2026-10-01T20-23-40-631Z.yml` (removed)
- `web-widget/.playwright-cli/page-2026-10-01T20-28-45-956Z.yml` (removed)
- `web-widget/.playwright-cli/page-2026-10-01T20-32-03-464Z.yml` (removed)
- `web-widget/tsconfig.tsbuildinfo` (removed)
