# Copilot Instructions

## Build, test, lint

**API Gateway (api-gateway/)**
- Build: `./mvnw clean package`
- Run: `./mvnw spring-boot:run`
- Test: `./mvnw test`
- Single test: `./mvnw -Dtest=MyTest#testMethod test`

**AI Service (ai-service/)**
- Install: `pip install -r requirements.txt`
- Run: `uvicorn app.main:app --port 8001`
- Test: `pytest` (or `./run_fastapi_tests.sh` from repo root)
- Single test: `pytest tests/path/to/test_file.py::test_name`

**Web Widget (web-widget/)**
- Install: `npm install`
- Build: `npm run build`
- Lint: `npm run lint`
- Typecheck: `npm run typecheck`

**Full stack (repo root)**
- Start all services: `docker-compose up -d`

## Stack overview (production context)
- **api-gateway**: Spring Boot 3.2 / Java 21 / JPA / Flyway / Redis / JWT
- **ai-service**: FastAPI / Python 3.11 (slim production runtime) / asyncio / aioredis / asyncpg / Gemini
- **web-widget**: Next.js 15 / React 18+ / TypeScript / Tailwind
- **Infra**: PostgreSQL + pgvector, Redis 7, Evolution API v2 (WhatsApp)

## High-level architecture
- Docker Compose orchestrates the microservices and shared infrastructure.
- **api-gateway** (Java/Spring Boot): central entry point for web clients and Evolution API webhooks; handles JWT auth, sellers, product inventory, and conversation state; publishes/consumes events via Redis Streams. Database migrations live in `api-gateway/src/main/resources/db/migration`.
- **ai-service** (Python/FastAPI): orchestrates the AI agent using Google Gemini; implements RAG with pgvector on PostgreSQL; uses Redis workers for async ingestion and chat tasks. The system prompt lives in `ai-service/app/main.py`.
- **web-widget** (Next.js/TypeScript): seller dashboard and chat UI built with TailwindCSS and Framer Motion.
- **Infrastructure**: PostgreSQL with pgvector (plus HNSW indexes via the `vector-index` container), Redis for cache/streams, and Evolution API for WhatsApp connectivity.

## Key conventions and critical rules
- Evolution webhooks are authenticated against `EVOLUTION_WEBHOOK_SECRET`; the gateway accepts either the `webhook_secret` query param or the `X-Smarttijara-Webhook-Secret` header.
- API gateway code is organized by domain (auth, product, conversation, etc.) rather than by technical layer.
- AI service RAG flow is: query -> Gemini embedding -> pgvector search in Postgres -> context -> Gemini response.

### 1. Multi-tenant data isolation (critical)
- **Tenant-owned tables:** Every query on tenant-owned resources (`products`, `conversations`, `product_embeddings`) must filter by `seller_id` to prevent cross-tenant data leaks.
- **Core account tables:** Queries on the `sellers` table must use the primary key `id` as the sole identifier. Do not generate redundant or missing `seller_id` clauses on the vendor entity itself.

```java
// Correct tenant filtering on resources
repo.findBySellerIdAndId(sellerId, resourceId)

// Incorrect: missing tenant check or redundant seller_id clause
repo.findById(resourceId)
sellerRepo.findBySellerIdAndId(sellerId, sellerId)
```

```python
# Always scope vector search strictly
WHERE seller_id = $1::uuid AND ...
```

- **CRITICAL for pgvector:** `ON CONFLICT` must target the composite unique constraint `(seller_id, product_id)`, never `(product_id)` alone.

### 2. Idempotency and message tracking
- Never generate random UUIDs for incoming customer messages. Always extract and forward the original WhatsApp `messageId`.
- The deduplication key `chat:processed:{messageId}` must be set inside the append Lua script atomically with the `RPUSH` / `SADD` operation.
- Never bypass the atomic buffer flush Lua script by calling raw `LRANGE` and `DEL` separately. Force-flush, Phase 1, Phase 2, and the Guardian loop must execute via the unified flush script.

### 3. Distributed debouncing and batching (ai-service)
- `XACK` on the Redis Stream must happen immediately after a successful `RPUSH` to the buffer, not after AI inference processing.
- For batched message conversation updates, always pass `recordHistory=false` on the gateway upsert path to update the sidebar preview text without committing ghost bubbles into the live chat log.
- When executing multi-message batch history insertions, use `asyncio.gather(*tasks, return_exceptions=True)` to avoid blocking the main inference event loop.
- Never call `SCAN` or `KEYS` on the full Redis keyspace. The Guardian loop recovery iteration uses `SMEMBERS "smarttijara:active_buffers"` exclusively.

### 4. Spring Boot transactions and SSE publication
- `ConversationService.doPublish()` must be invoked inside a transaction synchronization hook via `TransactionSynchronizationManager.registerSynchronization(afterCommit)` when inside a `@Transactional` scope. Never publish to Redis Stream or Pub/Sub before the DB transaction finishes committing.
- Stream writing must succeed before executing Pub/Sub notification. Wrap `convertAndSend()` in a separate try/catch block. If stream write returns a null `RecordId`, log a warning but do not throw.
- Apply `redisTemplate.opsForStream().trim(key, 1_000L, true)` (approximate trimming) after each stream write.

### 5. Resilience and async configurations
- Never bypass resilience barriers. All `AiServiceClient` invocations must go through the `@CircuitBreaker` annotation path. Do not implement raw `RestClient` wrappers to skip `aiIngest` or `aiChat` protection profiles.
- Match the `@Async` thread pool qualifier to the specific task timeout and criticality:
  - `@Async("webhookExecutor")` -> Real-time WhatsApp webhook parsing (under 30s)
  - `@Async("aiCallExecutor")` -> External AI service HTTP calls (up to 60s)
  - `@Async("ingestionExecutor")` -> Background bulk operations / post-commit product embedding fan-out
- Never use `@Async` without an explicit executor qualifier on hot execution paths.

### 6. Database migrations (Flyway)
- New migration files must follow `V{N}__description_in_snake_case.sql` where `{N}` is a sequential integer.
- Never modify an existing migration that has already been executed in any environment. Always add a new migration.
- All new tables holding seller-scoped data must include a `seller_id UUID NOT NULL` reference linked via foreign key to `sellers(id)` with an explicit B-tree index.

### 7. Phone number normalization
- Phone numbers stored in the DB or sent to Evolution must be in international format without the `+` prefix (e.g., `212658957078`).
- Never persist local formats (e.g., `0658957078`) inside `sellers.personal_phone` or `conversations.customer_phone`.

```java
// Normalize before persistence or API orchestration
PhoneNormalizer.normalizeMoroccan(rawPhone)
```

```python
import re

def normalize_phone(raw: str) -> str:
    digits = re.sub(r"\D", "", raw)
    if digits.startswith("0") and len(digits) >= 9:
        return "212" + digits[1:]
    return digits
```

### 8. Security: logging and error boundaries
- Never log raw JWT tokens, `Authorization` headers, Redis passwords, or third-party API keys at any level.
- Never log customer phone numbers or raw message text at `INFO` level. Use `DEBUG` behind a guard:

```java
if (log.isDebugEnabled()) {
    log.debug("Processing secure communication parameters for phone={}", phone);
}
```

- Always use parameterized SLF4J placeholders (`{}`) instead of string concatenation (`+`).
- Sanitize external inputs before logging. Use `LogSanitizer.sanitize(input)` in Java to strip control characters, and rely on the Python `LogInjectionFilter` on the root logger.
- Never expose raw exception messages, engine errors, or internal paths to HTTP clients. Log internally and return structured generic messages.

### 9. Frontend React: virtualized lists, keys, and timestamps
- Use a single stable unique identifier as the React key (for example `msg.id`). Do not append loop indices.

```tsx
messages.map((msg) => <Bubble key={msg.id} ... />)
```

- For optimistic client-side tracking, assign a stable `crypto.randomUUID()` at instantiation and keep it consistent.
- All timestamps from backend APIs must be ISO-8601 UTC strings with the `Z` suffix (for example `2026-05-24T15:05:58.307Z`).
- For Virtuoso lists, do not map volatile `msg.id` directly to `computeItemKey` during optimistic transitions. Track both identity and origin signature (for example `opt-123` vs `srv-123`).

### 10. Evolution API / WhatsApp orchestration
- WhatsApp instance profiles created dynamically must follow `smarttijara-{sellerId}`.
- Webhook route authentication verifies the explicit `apikey` header payload. Do not attempt HMAC validation for Evolution API v2.3.7+ instances.
- Handle Evolution API `404 Not Found` and `409 Conflict` gracefully inside fallback routines (instance missing or disconnected). Do not add costly pre-flight status checks before messaging API calls.
