# Technology Stack

<cite>
**Referenced Files in This Document**
- [README.md](file://README.md)
- [docker-compose.yml](file://docker-compose.yml)
- [api-gateway/pom.xml](file://api-gateway/pom.xml)
- [api-gateway/src/main/resources/application.yml](file://api-gateway/src/main/resources/application.yml)
- [api-gateway/Dockerfile](file://api-gateway/Dockerfile)
- [ai-service/requirements.txt](file://ai-service/requirements.txt)
- [ai-service/Dockerfile](file://ai-service/Dockerfile)
- [web-widget/Dockerfile](file://web-widget/Dockerfile)
- [postgres-init/init-extensions.sql](file://postgres-init/init-extensions.sql)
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

## Introduction
This document describes the complete technology stack powering SmartTijara, an omnichannel customer engagement platform supporting WhatsApp and web channels. It covers backend microservices (Spring Boot), AI service (Python/FastAPI), vector database (PostgreSQL with pgvector), streaming (Redis), frontend (Next.js/React/TypeScript), containerization (Docker), orchestration (docker-compose), and cloud-ready configurations. It also explains architectural decisions and integration points that enable scalable, resilient, and AI-driven customer experiences.

## Project Structure
SmartTijara is organized into modular services:
- api-gateway: Spring Boot microservice implementing tenant-aware routing, security, rate limiting, and integrations with Evolution API, AI service, and Redis/PostgreSQL.
- ai-service: Python/FastAPI service integrating Google Gemini, pgvector embeddings, Redis caching, and Langfuse telemetry.
- web-widget: Next.js/React/TypeScript frontend for agent dashboards and customer interactions.
- Infrastructure: docker-compose orchestrates PostgreSQL (pgvector), Redis, Evolution API, Langfuse, and auxiliary services.

```mermaid
graph TB
subgraph "Orchestration"
DC["docker-compose.yml"]
end
subgraph "Backend Services"
GW["api-gateway<br/>Spring Boot 3.2.5<br/>Java 21"]
AIS["ai-service<br/>FastAPI 0.115.0<br/>Python 3.11"]
end
subgraph "Infrastructure"
PG["PostgreSQL 15<br/>pgvector extension"]
RD["Redis 7.2.5"]
EV["Evolution API v2.3.7"]
LF["Langfuse 3<br/>Postgres + ClickHouse + MinIO"]
end
subgraph "Frontend"
WW["web-widget<br/>Next.js + React + TypeScript"]
end
DC --> GW
DC --> AIS
DC --> PG
DC --> RD
DC --> EV
DC --> LF
DC --> WW
GW --> AIS
GW --> EV
GW --> PG
GW --> RD
AIS --> PG
AIS --> RD
AIS --> LF
WW --> GW
```

**Diagram sources**
- [docker-compose.yml](file://docker-compose.yml)
- [api-gateway/pom.xml](file://api-gateway/pom.xml)
- [api-gateway/src/main/resources/application.yml](file://api-gateway/src/main/resources/application.yml)
- [ai-service/requirements.txt](file://ai-service/requirements.txt)
- [web-widget/Dockerfile](file://web-widget/Dockerfile)

**Section sources**
- [README.md](file://README.md)
- [docker-compose.yml](file://docker-compose.yml)

## Core Components
- Backend API Gateway (Spring Boot):
  - Framework: Spring Boot 3.2.5, Java 21
  - Persistence: PostgreSQL via JDBC/Hibernate, Flyway migrations
  - Caching/Streaming: Redis for rate limiting, session-like caches, and optional Redis Streams
  - Resilience: Resilience4j Circuit Breakers
  - Security: JWT-based authentication, CORS, CSRF, tenant headers
  - Integrations: Evolution API webhooks, AI service REST calls
  - Actuator/Monitoring: Prometheus metrics, health probes
- AI Service (FastAPI):
  - Framework: FastAPI 0.115.0, Uvicorn, Python 3.11
  - Embeddings: sentence-transformers, pgvector-backed similarity search
  - LLM: google-genai Gemini
  - Streaming/Telemetry: Langfuse tracing and telemetry
  - Vector ops: asyncpg, pgvector
- PostgreSQL with pgvector:
  - Extensions: vector (hnsw/ivfflat), pgcrypto
  - Migrations: Flyway-managed schema evolution
- Redis:
  - Caching and rate limiting
  - Optional Redis Streams for outbox/event streaming
- Frontend (web-widget):
  - Next.js, React, TypeScript
  - Tailwind CSS, Playwright MCP for browser automation
- Orchestration:
  - docker-compose defines services, networks, volumes, and environment variables

**Section sources**
- [api-gateway/pom.xml](file://api-gateway/pom.xml)
- [api-gateway/src/main/resources/application.yml](file://api-gateway/src/main/resources/application.yml)
- [ai-service/requirements.txt](file://ai-service/requirements.txt)
- [postgres-init/init-extensions.sql](file://postgres-init/init-extensions.sql)
- [docker-compose.yml](file://docker-compose.yml)

## Architecture Overview
SmartTijara’s architecture emphasizes separation of concerns and resilience:
- api-gateway handles tenant routing, security, rate limiting, and acts as the integration hub for Evolution webhooks and AI service calls.
- ai-service encapsulates AI logic, embeddings, and telemetry, communicating with PostgreSQL/pgvector and Redis.
- web-widget provides a real-time dashboard and customer interaction surface, consuming api-gateway endpoints.
- docker-compose orchestrates all components with explicit health checks and resource limits.

```mermaid
graph TB
Client["Client Apps<br/>WhatsApp / Web"] --> GW["api-gateway"]
EV["Evolution API"] --> GW
GW --> AIS["ai-service"]
GW --> PG["PostgreSQL + pgvector"]
AIS --> PG
GW --> RD["Redis"]
AIS --> RD
AIS --> LF["Langfuse"]
WW["web-widget"] --> GW
```

**Diagram sources**
- [docker-compose.yml](file://docker-compose.yml)
- [api-gateway/src/main/resources/application.yml](file://api-gateway/src/main/resources/application.yml)
- [ai-service/requirements.txt](file://ai-service/requirements.txt)

## Detailed Component Analysis

### Backend API Gateway (Spring Boot)
- Technology stack:
  - Spring Boot 3.2.5, Java 21
  - PostgreSQL (JDBC/Hibernate), Flyway migrations
  - Redis (Spring Data Redis), Resilience4j Circuit Breakers
  - Micrometer/Prometheus, Actuator
  - JWT security, CORS, rate limiters, tenant headers
- Key runtime behaviors:
  - Tenant-aware routing and headers
  - Webhook processing from Evolution API with configurable executor pools
  - AI service client with timeouts and circuit breaker configuration
  - Redis Streams outbox for asynchronous ingestion events
- Containerization:
  - Multi-stage Maven build with Eclipse Temurin 21 JRE
  - JAR packaging, healthcheck via curl to actuator health endpoint

```mermaid
classDiagram
class ApiGatewayApplication {
+main(args)
}
class SecurityConfig
class JwtAuthFilter
class ConversationController
class EvolutionApiService
class AiServiceClient
class RedisStreamConfig
ApiGatewayApplication --> SecurityConfig : "loads"
SecurityConfig --> JwtAuthFilter : "registers"
ApiGatewayApplication --> ConversationController : "exposes"
ConversationController --> AiServiceClient : "calls"
ConversationController --> EvolutionApiService : "integrates"
ApiGatewayApplication --> RedisStreamConfig : "configures"
```

**Diagram sources**
- [api-gateway/src/main/resources/application.yml](file://api-gateway/src/main/resources/application.yml)
- [api-gateway/pom.xml](file://api-gateway/pom.xml)

**Section sources**
- [api-gateway/pom.xml](file://api-gateway/pom.xml)
- [api-gateway/src/main/resources/application.yml](file://api-gateway/src/main/resources/application.yml)
- [api-gateway/Dockerfile](file://api-gateway/Dockerfile)

### AI Service (FastAPI + Gemini + pgvector)
- Technology stack:
  - FastAPI 0.115.0, Uvicorn, Python 3.11
  - google-genai 1.0.0, sentence-transformers 3.0.1, pgvector 0.3.6, asyncpg 0.29.0
  - Redis 5.0.8, Langfuse 4.6.1
- Key runtime behaviors:
  - Embedding generation and hybrid search using pgvector
  - Gemini integration for conversational AI
  - Telemetry via Langfuse with Postgres/ClickHouse/MinIO backends
  - Healthcheck via local HTTP probe
- Containerization:
  - Multi-stage build: preinstall dependencies and model cache in builder stage
  - Non-root user runtime, healthcheck probing /health

```mermaid
sequenceDiagram
participant GW as "api-gateway"
participant AIS as "ai-service"
participant PG as "PostgreSQL/pgvector"
participant LF as "Langfuse"
GW->>AIS : "POST /chat"
AIS->>PG : "Embed query + similarity search"
PG-->>AIS : "Top-k results"
AIS->>AIS : "Generate response (Gemini)"
AIS->>LF : "Trace and capture"
AIS-->>GW : "Response payload"
```

**Diagram sources**
- [ai-service/requirements.txt](file://ai-service/requirements.txt)
- [docker-compose.yml](file://docker-compose.yml)

**Section sources**
- [ai-service/requirements.txt](file://ai-service/requirements.txt)
- [ai-service/Dockerfile](file://ai-service/Dockerfile)
- [docker-compose.yml](file://docker-compose.yml)

### PostgreSQL with pgvector
- Extensions:
  - vector (hnsw/ivfflat indexes), pgcrypto for UUIDs
- Migrations:
  - Flyway-managed schema evolution under api-gateway resources
- Indexing:
  - Vector index initialization orchestrated by a dedicated service in docker-compose

```mermaid
flowchart TD
Start(["Postgres Init"]) --> EnableVector["Enable vector extension"]
EnableVector --> EnableCrypto["Enable pgcrypto extension"]
EnableCrypto --> Migrate["Run Flyway migrations"]
Migrate --> IndexEnsure["Ensure vector index exists"]
IndexEnsure --> Done(["Ready"])
```

**Diagram sources**
- [postgres-init/init-extensions.sql](file://postgres-init/init-extensions.sql)
- [docker-compose.yml](file://docker-compose.yml)

**Section sources**
- [postgres-init/init-extensions.sql](file://postgres-init/init-extensions.sql)
- [docker-compose.yml](file://docker-compose.yml)

### Redis for Streaming and Caching
- Roles:
  - Caching and rate limiting
  - Optional Redis Streams for webhook ingestion outbox pattern
- Configuration:
  - Host/port/password from environment variables
  - Health checks via redis-cli ping

**Section sources**
- [api-gateway/src/main/resources/application.yml](file://api-gateway/src/main/resources/application.yml)
- [docker-compose.yml](file://docker-compose.yml)

### Frontend (web-widget)
- Technology stack:
  - Next.js, React, TypeScript
  - Tailwind CSS, Playwright MCP, Chrome DevTools MCP
- Containerization:
  - Node.js 20 Alpine image, dev mode via npm run dev

**Section sources**
- [web-widget/Dockerfile](file://web-widget/Dockerfile)
- [README.md](file://README.md)

### Evolution API Integration
- Integration points:
  - Webhook registration and validation
  - Media retrieval and message processing
  - Auto-registration capability controlled by environment flags
- Security:
  - Header-based webhook secret verification preferred over query params

**Section sources**
- [README.md](file://README.md)
- [docker-compose.yml](file://docker-compose.yml)

## Dependency Analysis
- Backend to AI service:
  - api-gateway invokes ai-service endpoints for chat and ingestion with configured timeouts and circuit breaker policies.
- AI service to infrastructure:
  - Uses PostgreSQL/pgvector for embeddings and similarity search; Redis for caching; Langfuse for observability.
- Frontend to backend:
  - web-widget communicates with api-gateway endpoints for dashboard and customer interactions.
- Orchestration:
  - docker-compose coordinates service startup order, health checks, and inter-service networking.

```mermaid
graph LR
GW["api-gateway"] --> AIS["ai-service"]
GW --> EV["Evolution API"]
GW --> PG["PostgreSQL"]
GW --> RD["Redis"]
AIS --> PG
AIS --> RD
AIS --> LF["Langfuse"]
WW["web-widget"] --> GW
```

**Diagram sources**
- [docker-compose.yml](file://docker-compose.yml)
- [api-gateway/src/main/resources/application.yml](file://api-gateway/src/main/resources/application.yml)
- [ai-service/requirements.txt](file://ai-service/requirements.txt)

**Section sources**
- [docker-compose.yml](file://docker-compose.yml)
- [api-gateway/src/main/resources/application.yml](file://api-gateway/src/main/resources/application.yml)

## Performance Considerations
- Asynchronous processing:
  - api-gateway uses thread pools and virtual threads for webhook and AI call executors to avoid blocking and control concurrency.
- Circuit breakers:
  - Resilience4j protects downstream services (AI service) from cascading failures.
- Resource limits:
  - docker-compose sets CPU/memory caps for services to prevent resource contention.
- Vector search:
  - pgvector HNSW/IVFFLAT indexes improve similarity search latency; ensure proper maintenance and indexing strategy.
- Caching:
  - Redis reduces load on PostgreSQL and accelerates frequent reads.

[No sources needed since this section provides general guidance]

## Troubleshooting Guide
- Health checks:
  - api-gateway readiness probe checks actuator health; verify service responds on port 8080.
  - ai-service healthcheck probes /health endpoint; ensure Uvicorn workers are healthy.
  - Redis and PostgreSQL healthchecks rely on CLI commands; confirm passwords and connectivity.
- Environment variables:
  - Verify all required keys (AI_SERVICE_URL, EVOLUTION_API_URL/API_KEY, EVOLUTION_WEBHOOK_SECRET, JWT secret, etc.) are present in .env and passed to containers.
- Webhook configuration:
  - Prefer header-based webhook secret verification; ensure Evolution webhook URL matches gateway base URL and secret alignment.
- Vector index:
  - If embeddings queries fail, confirm pgvector extension is enabled and vector index exists after migrations.

**Section sources**
- [docker-compose.yml](file://docker-compose.yml)
- [api-gateway/src/main/resources/application.yml](file://api-gateway/src/main/resources/application.yml)
- [README.md](file://README.md)

## Conclusion
SmartTijara’s stack balances scalability, resilience, and AI-driven capabilities:
- Spring Boot microservices with strong security and observability
- Python/FastAPI AI service with Gemini and pgvector for embeddings
- PostgreSQL with pgvector for vector search and Flyway for schema evolution
- Redis for caching and optional streaming
- Next.js/React/TypeScript frontend for modern UX
- Docker and docker-compose for reproducible, cloud-ready deployment

These choices support omnichannel customer engagement with real-time messaging, intelligent product search, and robust operational monitoring.