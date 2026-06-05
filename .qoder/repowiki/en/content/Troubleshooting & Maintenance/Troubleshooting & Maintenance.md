# Troubleshooting & Maintenance

<cite>
**Referenced Files in This Document**
- [README.md](file://README.md)
- [SECURITY.md](file://SECURITY.md)
- [docker-compose.yml](file://docker-compose.yml)
- [docker-compose.prod.yml](file://docker-compose.prod.yml)
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [ApiErrorCode.java](file://api-gateway/src/main/java/com/smarttijara/exception/ApiErrorCode.java)
- [GlobalExceptionHandler.java](file://api-gateway/src/main/java/com/smarttijara/exception/GlobalExceptionHandler.java)
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [MessageProcessingService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)
- [AiServiceException.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceException.java)
- [AiServiceRecoveryHandler.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceRecoveryHandler.java)
- [ConversationController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationController.java)
- [ConversationService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java)
- [ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)
- [main.py](file://ai-service/app/main.py)
</cite>

## Table of Contents
1. [Introduction](#introduction)
2. [Project Structure](#project-structure)
3. [Core Components](#core-components)
4. [Architecture Overview](#architecture-overview)
5. [Detailed Component Analysis](#detailed-component-analysis)
6. [Dependency Analysis](#dependency-analysis)
7. [Performance Considerations](#performance-considerations)
8. [Troubleshooting Guide](#troubleshooting-guide)
9. [Conclusion](#conclusion)
10. [Appendices](#appendices)

## Introduction
This document provides comprehensive troubleshooting and maintenance guidance for SmartTijara. It focuses on diagnosing and resolving common operational issues across database connectivity, AI service integration, webhook and messaging pipeline reliability, and performance bottlenecks. It also covers maintenance procedures such as database optimization, vector index rebuilding, service restarts, configuration updates, security and vulnerability management, incident response, backup/recovery, system health monitoring, and capacity planning.

## Project Structure
SmartTijara is a multi-service system orchestrated via Docker Compose:
- API Gateway (Spring Boot): exposes REST APIs, handles authentication, routes to AI service, manages webhooks, and orchestrates conversations.
- AI Service (FastAPI): provides chat and ingestion endpoints, integrates with Gemini, manages retries and fallbacks, and coordinates with PostgreSQL/pgvector and Redis.
- Evolution API: external WhatsApp provider integrated via webhooks.
- Supporting services: PostgreSQL (with pgvector), Redis, Langfuse telemetry stack, and optional production LLM server.

```mermaid
graph TB
subgraph "External"
EV["Evolution API"]
end
subgraph "SmartTijara"
GW["API Gateway<br/>Spring Boot"]
AIS["AI Service<br/>FastAPI"]
PG["PostgreSQL<br/>pgvector"]
RD["Redis"]
LF["Langfuse Telemetry"]
end
EV --> GW
GW --> AIS
AIS --> PG
AIS --> RD
GW --> RD
AIS --> LF
```

**Diagram sources**
- [docker-compose.yml:35-232](file://docker-compose.yml#L35-L232)
- [docker-compose.prod.yml:1-43](file://docker-compose.prod.yml#L1-L43)
- [application.yml:4-57](file://api-gateway/src/main/resources/application.yml#L4-L57)

**Section sources**
- [docker-compose.yml:35-232](file://docker-compose.yml#L35-L232)
- [docker-compose.prod.yml:1-43](file://docker-compose.prod.yml#L1-L43)
- [application.yml:4-57](file://api-gateway/src/main/resources/application.yml#L4-L57)

## Core Components
- API Gateway: Authentication, rate limiting, webhook ingestion, conversation lifecycle, and resilience wiring to AI service.
- AI Service: Chat and ingestion endpoints, Gemini integration, backup LLM fallback, and telemetry.
- Webhook Pipeline: Secure webhook reception, validation, deduplication, and streaming to Redis.
- Conversation Engine: Persistence, history management, status transitions, and auto-release logic.
- Database and Vector Index: PostgreSQL with pgvector for embeddings and HNSW index for similarity search.
- Monitoring and Metrics: Actuator health, Prometheus exposure, and circuit breakers.

**Section sources**
- [EvolutionWebhookController.java:30-69](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L30-L69)
- [MessageProcessingService.java:68-251](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L68-L251)
- [AiServiceClient.java:22-315](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java#L22-L315)
- [ConversationService.java:48-729](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java#L48-L729)
- [main.py:116-115](file://ai-service/app/main.py#L116-L115)

## Architecture Overview
The system relies on asynchronous processing and resilient clients:
- Webhooks arrive at the API Gateway, validated and sanitized, then streamed to Redis for downstream processing.
- AI Service exposes ingestion and chat endpoints with retry/backoff and circuit breaker protection.
- PostgreSQL stores structured data and pgvector embeddings; Redis caches and streams events.
- Langfuse captures telemetry for observability.

```mermaid
sequenceDiagram
participant EV as "Evolution API"
participant GW as "API Gateway"
participant SVC as "MessageProcessingService"
participant REDIS as "Redis Streams"
participant AIS as "AI Service"
participant DB as "PostgreSQL"
EV->>GW : "POST /api/chat/webhook/{sellerId}"
GW->>GW : "Validate credentials"
GW->>SVC : "Dispatch async"
SVC->>REDIS : "Publish chat : events"
AIS->>DB : "Upsert embeddings"
AIS-->>REDIS : "Publish results"
GW-->>EV : "200 OK"
```

**Diagram sources**
- [EvolutionWebhookController.java:30-69](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L30-L69)
- [MessageProcessingService.java:143-247](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L143-L247)
- [main.py:1518-1564](file://ai-service/app/main.py#L1518-L1564)

## Detailed Component Analysis

### Webhook and Messaging Pipeline
- Validation: Credentials are validated via header/query checks and sanitized logs are emitted.
- Deduplication: Idempotence keys prevent reprocessing within a time window.
- Streaming: Events are pushed to Redis streams for consumption by downstream workers.
- WhatsApp QR handling: Stores QR images and triggers fallback alerts when needed.

```mermaid
flowchart TD
Start(["Receive webhook"]) --> Parse["Parse payload"]
Parse --> Validate["Validate credentials"]
Validate --> |Invalid| Reject["Return 401"]
Validate --> |Valid| Dedup["Acquire processing lock"]
Dedup --> |Locked| Process["Extract message/media"]
Dedup --> |Already processing| Skip["Skip"]
Process --> Classify["Classify conversation status"]
Classify --> Publish["Publish to Redis streams"]
Publish --> Done(["Acknowledge"])
```

**Diagram sources**
- [EvolutionWebhookController.java:30-69](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L30-L69)
- [MessageProcessingService.java:143-247](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L143-L247)

**Section sources**
- [EvolutionWebhookController.java:30-78](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L30-L78)
- [MessageProcessingService.java:68-251](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L68-L251)

### AI Service Integration
- Clients: REST clients with configurable timeouts and resilience.
- Circuit Breakers: Separate configurations for chat and ingestion.
- Fallbacks: Graceful fallback responses and recovery handlers.
- Gemini integration: Time-bounded retries, backoff strategies, and backup LLM fallback.

```mermaid
classDiagram
class AiServiceClient {
+ingestProduct(request)
+ingestProductBatch(request)
+deleteProduct(sellerId, productId)
+chat(request)
-recoverIngest(t, request)
-recoverChat(t, request)
}
class AiServiceRecoveryHandler {
+recoverIngest(t, request)
+recoverChat(t, request)
}
class AiServiceException {
+status()
}
AiServiceClient --> AiServiceRecoveryHandler : "uses"
AiServiceClient --> AiServiceException : "throws"
```

**Diagram sources**
- [AiServiceClient.java:22-315](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java#L22-L315)
- [AiServiceRecoveryHandler.java:11-49](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceRecoveryHandler.java#L11-L49)
- [AiServiceException.java:1-18](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceException.java#L1-L18)

**Section sources**
- [AiServiceClient.java:66-222](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java#L66-L222)
- [AiServiceRecoveryHandler.java:17-43](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceRecoveryHandler.java#L17-L43)
- [main.py:1278-1513](file://ai-service/app/main.py#L1278-L1513)

### Conversation Management
- Persistence: CRUD operations with transactional guarantees.
- History: Redis-backed lists with idempotent append and trimming.
- Auto-release: Scheduled job to release stuck human-assigned conversations.
- Status transitions: Classification-driven state management.

```mermaid
flowchart TD
Enter(["Conversation operation"]) --> Find["Find or create conversation"]
Find --> Append["Append history (idempotent)"]
Append --> Persist["Persist to DB"]
Persist --> Publish["Publish to inbox stream"]
Publish --> Classify["Classify status"]
Classify --> Release["Auto-release if stuck"]
Release --> Exit(["Done"])
```

**Diagram sources**
- [ConversationService.java:124-285](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java#L124-L285)
- [ConversationService.java:402-426](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java#L402-L426)

**Section sources**
- [ConversationService.java:48-729](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java#L48-L729)
- [ConversationController.java:20-86](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationController.java#L20-L86)

### Vector Index Rebuilding
- Script ensures index validity, drops invalid indices, rebuilds concurrently, and analyzes table statistics.
- Designed to handle race conditions and CI/CD failures.

```mermaid
flowchart TD
Start(["Start index repair"]) --> Ready["Wait for DB ready"]
Ready --> Check["Check index validity"]
Check --> |Invalid| Drop["Drop index concurrently"]
Drop --> Wait["Wait until truly dropped"]
Wait --> Build["Create HNSW index concurrently"]
Check --> |Valid| Analyze["Run ANALYZE"]
Build --> Analyze
Analyze --> End(["Final status"])
```

**Diagram sources**
- [ensure_vector_index.sh:21-79](file://scripts/db/ensure_vector_index.sh#L21-L79)

**Section sources**
- [ensure_vector_index.sh:1-80](file://scripts/db/ensure_vector_index.sh#L1-L80)

## Dependency Analysis
- API Gateway depends on PostgreSQL, Redis, and the AI Service.
- AI Service depends on PostgreSQL, Redis, and external providers (Gemini/backup LLM).
- Evolution API integration is configured via environment variables and webhook endpoints.
- Production deployment adds a vLLM server and GPU resources.

```mermaid
graph LR
EV["Evolution API"] --> GW["API Gateway"]
GW --> AIS["AI Service"]
AIS --> PG["PostgreSQL"]
AIS --> RD["Redis"]
GW --> RD
AIS --> LF["Langfuse"]
AIS --> VLLM["vLLM Server (prod)"]
```

**Diagram sources**
- [docker-compose.yml:35-232](file://docker-compose.yml#L35-L232)
- [docker-compose.prod.yml:26-39](file://docker-compose.prod.yml#L26-L39)

**Section sources**
- [docker-compose.yml:35-232](file://docker-compose.yml#L35-L232)
- [docker-compose.prod.yml:1-43](file://docker-compose.prod.yml#L1-L43)

## Performance Considerations
- Connection pools and timeouts: Tune HikariCP, Redis, and AI service timeouts per workload.
- Circuit breakers: Adjust thresholds for chat vs ingestion to balance throughput and safety.
- Vector index: Maintain HNSW index health and periodically rebuild if degraded.
- Async processing: Ensure adequate executor sizes for webhook and chat workers.
- Observability: Use Prometheus metrics and health probes to detect saturation early.

[No sources needed since this section provides general guidance]

## Troubleshooting Guide

### 1) Database Connection Problems
Symptoms:
- API Gateway readiness probe fails.
- Database pool exhaustion or timeouts.
- Migration errors or schema mismatches.

Diagnostic steps:
- Verify service health checks for PostgreSQL and Redis.
- Inspect readiness and startup logs for api-gateway and ai-service.
- Review application.yml for datasource and Redis configuration.
- Confirm environment variables for POSTGRES_* and REDIS_*.

Resolution:
- Scale database and Redis resources if needed.
- Adjust HikariCP pool sizes and timeouts.
- Run migrations and ensure Flyway is enabled.
- Rebuild vector index if queries fail.

**Section sources**
- [docker-compose.yml:51-55](file://docker-compose.yml#L51-L55)
- [docker-compose.yml:75-79](file://docker-compose.yml#L75-L79)
- [application.yml:4-34](file://api-gateway/src/main/resources/application.yml#L4-L34)
- [ensure_vector_index.sh:21-79](file://scripts/db/ensure_vector_index.sh#L21-L79)

### 2) AI Service Integration Failures
Symptoms:
- Chat requests fail with timeouts or circuit breaker open.
- Ingestion endpoints return errors.
- Gemini quota exceeded or service unavailable.

Diagnostic steps:
- Check circuit breaker state and recent failures.
- Inspect AI service logs for Gemini errors and backup LLM fallback.
- Validate timeouts and retry policies in AiServiceClient.
- Confirm Gemini API key and backup LLM configuration.

Resolution:
- Reduce concurrent load or increase timeouts.
- Switch to backup LLM when quotas are exceeded.
- Adjust circuit breaker thresholds.
- Restart ai-service if stuck.

**Section sources**
- [AiServiceClient.java:66-222](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java#L66-L222)
- [main.py:1278-1513](file://ai-service/app/main.py#L1278-L1513)
- [docker-compose.prod.yml:26-39](file://docker-compose.prod.yml#L26-L39)

### 3) WebSocket/WhatsApp Connection Issues
Symptoms:
- Webhooks not received or unauthorized.
- QR code not stored or not triggering alerts.
- WhatsApp disconnects frequently.

Diagnostic steps:
- Verify webhook URL and secret configuration.
- Check Evolution webhook payload and headers.
- Inspect Redis keys for QR and connection state.
- Review logs for connection update events.

Resolution:
- Align webhook secret in Evolution with gateway configuration.
- Prefer header-based secret over query param.
- Trigger QR refresh and confirm Redis state updates.
- Investigate Evolution API errors and retry logic.

**Section sources**
- [README.md:6-68](file://README.md#L6-L68)
- [EvolutionWebhookController.java:30-69](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L30-L69)
- [MessageProcessingService.java:393-432](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L393-L432)

### 4) Performance Bottlenecks
Symptoms:
- Slow chat responses, ingestion delays, or high latency.
- Redis stream backlog or consumer lag.
- Database query slowness.

Diagnostic steps:
- Monitor Prometheus metrics and actuator health.
- Inspect Redis stream lengths and consumer groups.
- Profile database queries and index usage.
- Review thread pool sizes and executor queues.

Resolution:
- Increase executor pool sizes for webhooks and chat.
- Optimize vector index and ANALYZE tables.
- Scale Redis and PostgreSQL resources.
- Implement batching for ingestion.

**Section sources**
- [application.yml:58-87](file://api-gateway/src/main/resources/application.yml#L58-L87)
- [docker-compose.yml:116-125](file://docker-compose.yml#L116-L125)
- [ensure_vector_index.sh:58-76](file://scripts/db/ensure_vector_index.sh#L58-L76)

### 5) Error Codes and Logging Reference
Common error categories:
- Authentication and authorization errors.
- Validation and rate limit errors.
- Internal server errors and circuit breaker states.

Logging tips:
- Use request IDs to correlate logs across services.
- Sanitize sensitive data in logs.
- Inspect global exception handler mappings.

**Section sources**
- [ApiErrorCode.java:3-18](file://api-gateway/src/main/java/com/smarttijara/exception/ApiErrorCode.java#L3-L18)
- [GlobalExceptionHandler.java:29-126](file://api-gateway/src/main/java/com/smarttijara/exception/GlobalExceptionHandler.java#L29-L126)

### 6) Maintenance Procedures
- Database optimization:
  - Periodically run ANALYZE on tables.
  - Rebuild HNSW vector index if degraded.
- Vector index rebuilding:
  - Use ensure_vector_index.sh to drop invalid indices and rebuild.
- Service restarts:
  - Graceful shutdown enabled; restart containers after config changes.
- Configuration updates:
  - Update environment variables and redeploy services.
- Capacity planning:
  - Monitor CPU/memory/disk usage and scale accordingly.

**Section sources**
- [ensure_vector_index.sh:1-80](file://scripts/db/ensure_vector_index.sh#L1-L80)
- [docker-compose.yml:156-161](file://docker-compose.yml#L156-L161)
- [docker-compose.yml:68-682](file://docker-compose.yml#L68-L682)

### 7) Security and Incident Response
- Supported versions and vulnerability reporting policy.
- Prefer header-based webhook secrets over query params.
- Escalation to internal gateway for human intervention.

**Section sources**
- [SECURITY.md:1-22](file://SECURITY.md#L1-L22)
- [README.md:38-68](file://README.md#L38-L68)
- [main.py:1024-1065](file://ai-service/app/main.py#L1024-L1065)

### 8) Backup and Recovery
- PostgreSQL backups: Use pg_dump/pg_restore for logical backups.
- Redis persistence: Ensure AOF is enabled and snapshots are retained.
- Vector index recovery: Rebuild using ensure_vector_index.sh after restore.
- Rollback strategy: Keep previous container images and configuration snapshots.

[No sources needed since this section provides general guidance]

### 9) System Health Monitoring
- Health endpoints: Use /actuator/health for readiness/liveness.
- Metrics exposure: Prometheus endpoint enabled.
- Circuit breaker state: Monitor via actuator and logs.

**Section sources**
- [application.yml:44-57](file://api-gateway/src/main/resources/application.yml#L44-L57)
- [docker-compose.yml:156-161](file://docker-compose.yml#L156-L161)

## Conclusion
This guide consolidates practical diagnostics and maintenance practices for SmartTijara. By leveraging health checks, metrics, resilient clients, and targeted maintenance procedures, operators can maintain system reliability, optimize performance, and respond effectively to incidents.

## Appendices

### A) Step-by-Step Resolution Guides
- Database connectivity:
  - Confirm service health checks and environment variables.
  - Adjust pool sizes and timeouts; rebuild vector index if needed.
- AI service failures:
  - Inspect circuit breaker and Gemini errors.
  - Switch to backup LLM and tune timeouts.
- Webhook issues:
  - Validate webhook secret and headers.
  - Refresh QR and monitor Redis state.
- Performance bottlenecks:
  - Scale executors and optimize indexes.
  - Monitor streams and adjust queues.

[No sources needed since this section provides general guidance]