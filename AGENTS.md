# AGENTS.md

## Architecture & Service Boundaries

SmartTijara is a multi-tenant omnichannel AI sales platform (WhatsApp via Evolution API, Instagram via Meta Graph API, and Web Dashboard):

- **`api-gateway/`** (Java 21, Spring Boot 3.2): Central entry point (`:8080`), JWT + CSRF security, WhatsApp/Instagram webhooks, product/order/conversation state, SSE broker, and Redis Stream producer. Organized by domain under `com.smarttijara.<domain>`. Owns all PostgreSQL schema migrations via Flyway (`api-gateway/src/main/resources/db/migration/`).
- **`ai-service/`** (Python 3.11, FastAPI): Gemini (`gemini-2.5-flash`) sales agent (`:8001`), hybrid RAG over PostgreSQL `pgvector` (`intfloat/multilingual-e5-base`, 768 dims), and Redis Stream workers (`app/chat_worker.py`, `app/worker.py`). Runtime role is controlled by `AI_SERVICE_ROLE` (`api` vs `workers` in Compose; defaults to `all` locally). Calls back into `api-gateway` `/api/internal/**` using the `X-SmartTijara-Internal-Secret` header (`SMARTTIJARA_INTERNAL_API_SECRET`).
- **`web-widget/`** (Next.js 15, React 18, TypeScript): Seller dashboard and real-time inbox (`:3000`) localized in Arabic (`ar`) and French (`fr`).
- **`Caddyfile.dev`**: Local reverse proxy on `:8765` routing `/health`, `/api/*`, `/actuator/*`, `/oauth2/*`, `/login/oauth2/*` to `api-gateway:8080`, three allowlisted GET routes under `/ai-api/api/v1/*` to `ai-service:8001`, and everything else to `web-widget:3000`.

## Build, Lint, Typecheck & Test Commands

### `api-gateway` (Java / Maven)
- **No Maven Wrapper**: `api-gateway/mvnw` does not exist (despite older docs referencing `./mvnw`). Always invoke `mvn` directly.
- **Build (skip tests)**: `cd api-gateway && mvn -B -ntp clean package -DskipTests`
- **Run all tests**: `cd api-gateway && mvn -B -ntp test` (CI runs `mvn -B -ntp clean verify -Dsmarttijara.test.postgres.image=pgvector/pgvector:pg15`)
- **Run a single test**: `cd api-gateway && mvn -Dtest=ClassName#methodName test`
- **Test prerequisites**: `*PostgresTest`, `*MigrationTest`, and `*IntegrationTest` classes use Testcontainers (`PgVectorPostgresContainer` with `pgvector/pgvector:pg15`) or connect to local PostgreSQL (`pgvector` + `pgcrypto` extensions required) and Redis.

### `ai-service` (Python / FastAPI)
- **Virtualenv**: Use `ai-service/venv_311/bin/pytest` (or `venv_311/bin/python`) when running on the host.
- **Lint (CI check)**: `cd ai-service && flake8 . --count --select=E9,F63,F7,F82 --show-source --statistics`
- **Run all tests**: `cd ai-service && ./venv_311/bin/pytest -v`
- **Run a single test**: `cd ai-service && ./venv_311/bin/pytest test_file.py -k test_name` (test files live at `ai-service/test_*.py`, not in a `tests/` subfolder).
- **Test fixtures & DB**: `conftest.py` auto-mocks `sentence_transformers` with synthetic 768-d vectors and sets a dummy `GEMINI_API_KEY`. Tests touching `postgres_db` or Redis expect `localhost:5432` (default `testuser`/`testpassword`/`testdb` with `pgcrypto`, `vector`, and `api-gateway` Flyway migrations applied) and `localhost:6379`.

### `web-widget` (Next.js / TypeScript)
- **Full CI verification order**:
  ```bash
  cd web-widget && npm run lint && npm run typecheck && node --test tests/*.test.cjs && npm run build
  ```
- **Run a single unit/component test**: `node --test web-widget/tests/<name>.test.cjs`
  - Unit tests use Node's built-in test runner and `tests/load-typescript.cjs`, which transpiles TS/TSX on the fly inside `node:vm` with `react-test-renderer` and defaults `lib/i18n/core.ts` to `'fr'` (unless testing `lib/i18n/` directly).
- **Run a browser test**: `node web-widget/tests/<name>.browser.cjs` (uses Playwright via `tests/browser-runtime.cjs`; honors `CHROME_PATH`).
- **Localization audit**: `cd web-widget && npm run check:localization` (strict AST audit verifying `ar`/`fr` translation key parity and rejecting hardcoded visible UI strings).
- **Hero SVG validation**: `cd web-widget && npm run assets:hero:check` (enforced by `web-widget/Dockerfile` before `next build`; regenerate with `npm run assets:hero`).

### Staging & Full-Stack Verification
- **Staging config & safeguard tests**:
  ```bash
  python3 -m unittest discover -s scripts/staging/tests -p 'test_*.py'
  bash -n scripts/staging/*.sh
  python3 scripts/staging/tests/validate_template.py
  ```
- **End-to-end stack test** (requires running Docker stack): `./ci_full_test.sh`

## Critical Codebase Invariants

### 1. Multi-Tenant Data Isolation
- Every query on tenant-scoped tables (`products`, `conversations`, `conversation_messages`, `product_embeddings`, `orders`, `order_items`, `failed_agent_replies`, `seller_integrations`) **must** filter by `seller_id` (e.g., `repo.findBySellerIdAndId(sellerId, id)`).
- Queries on the `sellers` table itself must use `id` as the sole identifier.
- `product_embeddings` upserts (`ON CONFLICT`) must target the composite constraint `(seller_id, product_id)`, never `(product_id)` alone.

### 2. Flyway Migrations (`api-gateway/src/main/resources/db/migration/`)
- Name new migrations `V{N}__description_in_snake_case.sql` (sequential integer `{N}`). Never modify an existing migration.
- Any migration using `CREATE INDEX CONCURRENTLY` or non-transactional PostgreSQL DDL must have a matching sidecar `V{N}__description.sql.conf` containing `executeInTransaction=false`.
- Every new seller-scoped table must include `seller_id UUID NOT NULL REFERENCES sellers(id)` with a B-tree index.
- The HNSW index (`idx_product_embeddings_hnsw`) is also maintained at container startup by `scripts/db/ensure_vector_index.sh` (`vector-index` service).

### 3. Phone Number Normalization
- Always normalize phone numbers to international digits without `+` or `00` (e.g., `212658957078`, never `0658957078`) before DB persistence or Evolution API calls.
- Use `PhoneNormalizer.normalizeMoroccan(rawPhone)` in Java and `normalize_phone(raw)` in Python.

### 4. Redis Streams, Debouncing & Spring Transactions
- **After-commit publishing (`api-gateway`)**: When inside `@Transactional`, never publish to Redis Streams or Pub/Sub before commit. Register an `afterCommit` callback via `TransactionSynchronizationManager.registerSynchronization(...)`. Trim streams (`~1000`) after writes and wrap Pub/Sub `convertAndSend` in its own try/catch.
- **Message deduplication & debouncing (`ai-service`)**:
  - Preserve the provider's original `messageId` (never generate a random UUID for incoming customer messages).
  - `XACK` on `chat:events` must happen immediately after the atomic buffer append Lua script (`RPUSH` + `chat:processed:{messageId}` dedup key), not after Gemini inference completes.
  - Never flush debounce buffers with raw `LRANGE` + `DEL`; always use the unified atomic flush Lua script.
  - Never run `SCAN` or `KEYS` against Redis in runtime loops; Guardian recovery iterates `SMEMBERS "smarttijara:active_buffers"`.
  - Pass `recordHistory=false` when upserting conversation previews for batched messages so ghost bubbles are not appended to message history.

### 5. Resilience, Async Executors & Auth Boundaries
- **Circuit breakers**: Route all `AiServiceClient` calls through `@CircuitBreaker` profiles (`aiChat`, `aiIngest`); do not bypass them with raw `RestClient` calls.
- **Explicit `@Async` qualifiers**: Never use bare `@Async` on hot paths in `api-gateway`. Always specify `@Async("webhookExecutor")`, `@Async("aiCallExecutor")`, `@Async("ingestionExecutor")`, or `@Async("escalationNotificationExecutor")`.
- **Auth & Webhook headers**:
  - Browser-style mutating requests to `api-gateway` require CSRF (`XSRF-TOKEN` cookie sent back as `X-XSRF-TOKEN`).
  - Internal `ai-service` -> `api-gateway` requests (`/api/internal/**`, `/api/webhook/notify-seller`) authenticate with `X-SmartTijara-Internal-Secret` (`SMARTTIJARA_INTERNAL_API_SECRET`).
  - Evolution webhooks (`/api/chat/webhook/{sellerId}`) authenticate via `X-Smarttijara-Webhook-Secret` header or `webhook_secret` query param (`EVOLUTION_WEBHOOK_SECRET`). WhatsApp instances use the naming convention `smarttijara-{sellerId}`.

### 6. Privacy-Safe Logging & Frontend Conventions
- Never log JWTs, secrets, or raw customer phone numbers/messages at `INFO`. In Java, sanitize external values via `LogSanitizer.sanitize(input)` and guard PII debug logs with `if (log.isDebugEnabled())`. In Python, active customer turn contexts suppress log records unless emitted with `extra={"safe_ai_trace": True}`.
- In `web-widget`, all user-visible copy must go through the i18n catalog (`ar`/`fr`) so `npm run check:localization` passes. Backend timestamps must be ISO-8601 UTC strings with `Z` suffix.

## CodeScene MCP Safeguard (CodeHealth MCP)
After changing code, run `codescene:code_health_review` and `codescene:code_health_score` on all modified or newly added files. Never degrade Code Health scores: if Code Health drops or new issues appear, refactor until resolved and re-verify. Before finalizing changes, run `codescene:pre_commit_code_health_safeguard` and only stop when quality gates pass.
