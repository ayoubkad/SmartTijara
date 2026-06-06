# System Architecture

<cite>
**Referenced Files in This Document**
- [README.md](file://README.md)
- [docker-compose.yml](file://docker-compose.yml)
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [ApiGatewayApplication.java](file://api-gateway/src/main/java/com/smarttijara/ApiGatewayApplication.java)
- [RedisStreamConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/RedisStreamConfig.java)
- [RedisStreamProducer.java](file://api-gateway/src/main/java/com/smarttijara/product/RedisStreamProducer.java)
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)
- [main.py](file://ai-service/app/main.py)
- [Dockerfile (ai-service)](file://ai-service/Dockerfile)
- [Dockerfile (web-widget)](file://web-widget/Dockerfile)
- [package.json (web-widget)](file://web-widget/package.json)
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
This document describes the system architecture of SmartTijara, an omnichannel AI sales assistant for e-commerce integrating WhatsApp and web channels. The platform is built as a microservices system with:
- API Gateway service (Spring Boot) handling authentication, rate limiting, webhook ingestion, SSE streaming, and coordination with downstream services.
- AI processing service (FastAPI) orchestrating AI chat, embeddings, and real-time status updates.
- Web widget frontend (Next.js) providing a dashboard for sellers to manage conversations and integrations.

The system uses event-driven patterns with Redis Streams for asynchronous ingestion, PostgreSQL with pgvector for AI-powered search, and real-time communication via Server-Sent Events (SSE) and WebSocket/SSE integrations. It supports hybrid REST and real-time channels, with resilience and observability built-in.

## Project Structure
SmartTijara is organized into three primary services plus supporting infrastructure:
- api-gateway: Spring Boot microservice exposing REST endpoints, SSE, rate limiting, and Redis Stream producers/consumers.
- ai-service: FastAPI service implementing AI orchestration, embeddings, and Redis Stream workers.
- web-widget: Next.js frontend for seller dashboards and real-time event consumption.
- Supporting services: Redis, PostgreSQL with pgvector, Evolution API, and optional telemetry stack.

```mermaid
graph TB
subgraph "Infrastructure"
REDIS["Redis"]
PG["PostgreSQL<br/>pgvector"]
EV["Evolution API"]
end
subgraph "API Gateway"
GW_APP["Spring Boot App"]
GW_CFG["RedisStreamConfig"]
GW_PROD["RedisStreamProducer"]
GW_WC["EvolutionWebhookController"]
GW_SSE["ConversationSseController"]
end
subgraph "AI Service"
AI_MAIN["FastAPI main.py"]
AI_LANGFUSE["Langfuse Telemetry"]
end
subgraph "Web Widget"
WEB_DASH["Next.js Dashboard"]
end
WEB_DASH --> GW_APP
EV --> GW_WC
GW_APP --> REDIS
GW_APP --> PG
GW_APP --> AI_MAIN
AI_MAIN --> REDIS
AI_MAIN --> PG
AI_MAIN --> EV
AI_MAIN --> AI_LANGFUSE
```

**Diagram sources**
- [docker-compose.yml](file://docker-compose.yml)
- [ApiGatewayApplication.java](file://api-gateway/src/main/java/com/smarttijara/ApiGatewayApplication.java)
- [RedisStreamConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/RedisStreamConfig.java)
- [RedisStreamProducer.java](file://api-gateway/src/main/java/com/smarttijara/product/RedisStreamProducer.java)
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)
- [main.py](file://ai-service/app/main.py)

**Section sources**
- [docker-compose.yml](file://docker-compose.yml)
- [README.md](file://README.md)

## Core Components
- API Gateway (Spring Boot)
  - Authentication and authorization, JWT-based, tenant-aware.
  - Rate limiting and resilience (Resilience4j).
  - Webhook ingestion from Evolution API with credential validation.
  - SSE endpoints for real-time conversation updates.
  - Redis Stream producer for decoupled ingestion events.
  - Configuration via application.yml and RedisStreamConfig.

- AI Service (FastAPI)
  - AI orchestration, embeddings, and RAG.
  - Redis Stream workers for ingestion and chat.
  - Langfuse telemetry integration.
  - Health checks and streaming endpoints.

- Web Widget (Next.js)
  - Seller dashboard with real-time event streams.
  - React Query for data fetching and caching.
  - TypeScript-based development.

**Section sources**
- [ApiGatewayApplication.java](file://api-gateway/src/main/java/com/smarttijara/ApiGatewayApplication.java)
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [RedisStreamConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/RedisStreamConfig.java)
- [RedisStreamProducer.java](file://api-gateway/src/main/java/com/smarttijara/product/RedisStreamProducer.java)
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)
- [main.py](file://ai-service/app/main.py)
- [Dockerfile (ai-service)](file://ai-service/Dockerfile)
- [Dockerfile (web-widget)](file://web-widget/Dockerfile)
- [package.json (web-widget)](file://web-widget/package.json)

## Architecture Overview
SmartTijara follows a microservices architecture with clear service boundaries:
- API Gateway: Central entry point for external clients and internal integrations.
- AI Service: Specialized for AI orchestration, embeddings, and telemetry.
- Web Widget: Frontend dashboard for sellers.

Communication patterns:
- REST APIs for synchronous operations.
- Redis Streams for asynchronous, decoupled ingestion and chat processing.
- PostgreSQL with pgvector for vector search and structured data.
- SSE for real-time updates to the web dashboard.
- Evolution API webhook for WhatsApp message ingestion.

```mermaid
graph TB
CUSTOMER["Customer (WhatsApp/Web)"]
SELLER["Seller (Dashboard)"]
GW["API Gateway"]
AI["AI Service"]
REDIS["Redis Streams"]
PG["PostgreSQL + pgvector"]
EV["Evolution API"]
CUSTOMER --> EV
EV --> GW
GW --> REDIS
REDIS --> AI
AI --> PG
SELLER --> GW
GW --> PG
GW --> SELLER
```

**Diagram sources**
- [README.md](file://README.md)
- [docker-compose.yml](file://docker-compose.yml)
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [main.py](file://ai-service/app/main.py)

## Detailed Component Analysis

### API Gateway Service
Responsibilities:
- Authentication and tenant isolation.
- Webhook reception and validation from Evolution API.
- SSE endpoint for real-time conversation streams.
- Redis Stream producer for product ingestion events.
- Resilience and rate limiting.

Key configuration and components:
- Application properties define datasource, Redis, resilience4j circuit breakers, rate limit keys, AI service base URL, and webhook/streaming settings.
- RedisStreamConfig sets up a listener container with virtual threads.
- RedisStreamProducer publishes ingestion events to a Redis Stream key.
- EvolutionWebhookController validates credentials and delegates message processing.
- ConversationSseController exposes SSE endpoints for sellers.

```mermaid
classDiagram
class ApiGatewayApplication {
+main(args)
}
class RedisStreamConfig {
+redisMessageListenerContainer(factory)
}
class RedisStreamProducer {
+publishProductEvent(sellerId, productId, content, metadata)
}
class EvolutionWebhookController {
+receiveWebhook(sellerId, rawBody, request)
}
class ConversationSseController {
+stream(authenticatedSeller, lastEventIdHeader, lastEventIdParam)
}
ApiGatewayApplication --> RedisStreamConfig : "uses"
ApiGatewayApplication --> RedisStreamProducer : "uses"
ApiGatewayApplication --> EvolutionWebhookController : "exposes"
ApiGatewayApplication --> ConversationSseController : "exposes"
```

**Diagram sources**
- [ApiGatewayApplication.java](file://api-gateway/src/main/java/com/smarttijara/ApiGatewayApplication.java)
- [RedisStreamConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/RedisStreamConfig.java)
- [RedisStreamProducer.java](file://api-gateway/src/main/java/com/smarttijara/product/RedisStreamProducer.java)
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)

**Section sources**
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [RedisStreamConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/RedisStreamConfig.java)
- [RedisStreamProducer.java](file://api-gateway/src/main/java/com/smarttijara/product/RedisStreamProducer.java)
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)

### AI Processing Service
Responsibilities:
- AI orchestration, embeddings, and RAG.
- Redis Stream workers for ingestion and chat.
- Langfuse telemetry integration.
- Health checks and streaming endpoints.

Key implementation highlights:
- Lifespan manager starts ingestion and chat workers on startup and stops them on shutdown.
- Gemini client configured with timeouts and model settings.
- Hybrid search cache and dashboard metrics caching with Redis locks.
- WhatsApp status and QR handling via Redis keys and channels.

```mermaid
flowchart TD
Start(["AI Service Startup"]) --> InitLangfuse["Initialize Langfuse"]
InitLangfuse --> EnsureDB["Ensure Postgres Pool"]
EnsureDB --> StartWorkers["Start Redis Stream Workers"]
StartWorkers --> RunLoop["Run Lifespan Loop"]
RunLoop --> HandleIngest["Handle Ingestion Events"]
RunLoop --> HandleChat["Handle Chat Events"]
HandleIngest --> End(["Idle"])
HandleChat --> End
```

**Diagram sources**
- [main.py](file://ai-service/app/main.py)

**Section sources**
- [main.py](file://ai-service/app/main.py)
- [Dockerfile (ai-service)](file://ai-service/Dockerfile)

### Web Widget Frontend
Responsibilities:
- Seller dashboard for managing conversations and integrations.
- Real-time event consumption via SSE and WebSocket.
- React Query for data fetching and caching.

Key implementation highlights:
- Next.js application with TypeScript.
- React Query for optimistic updates and caching.
- Dockerfile for containerized development.

```mermaid
sequenceDiagram
participant Browser as "Web Widget"
participant Gateway as "API Gateway"
participant SSE as "SSE Broker"
Browser->>Gateway : "GET /api/conversations/stream"
Gateway->>SSE : "Register seller stream"
SSE-->>Browser : "SSE events (conversation updates)"
Browser->>Browser : "React Query cache updates"
```

**Diagram sources**
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)
- [package.json (web-widget)](file://web-widget/package.json)
- [Dockerfile (web-widget)](file://web-widget/Dockerfile)

**Section sources**
- [package.json (web-widget)](file://web-widget/package.json)
- [Dockerfile (web-widget)](file://web-widget/Dockerfile)

### Event-Driven Architecture with Redis Streams
Pattern:
- Producers publish ingestion events to a Redis Stream key.
- Consumers (AI Service workers) process events asynchronously.
- Dead letter handling and retry policies supported by stream features.

```mermaid
sequenceDiagram
participant Producer as "RedisStreamProducer"
participant Redis as "Redis Streams"
participant Consumer as "AI Ingestion Worker"
participant DB as "PostgreSQL + pgvector"
Producer->>Redis : "XADD ingestion : events {fields}"
Redis-->>Consumer : "XREAD blocking for new entries"
Consumer->>DB : "Upsert embeddings and metadata"
Consumer-->>Producer : "Acknowledge processed event"
```

**Diagram sources**
- [RedisStreamProducer.java](file://api-gateway/src/main/java/com/smarttijara/product/RedisStreamProducer.java)
- [main.py](file://ai-service/app/main.py)

**Section sources**
- [RedisStreamProducer.java](file://api-gateway/src/main/java/com/smarttijara/product/RedisStreamProducer.java)
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [main.py](file://ai-service/app/main.py)

### Real-Time Communication Channels
- SSE: Gateway exposes an SSE endpoint for sellers to receive conversation updates.
- WebSocket: The system integrates with Evolution API for real-time messaging; webhooks are delivered to the gateway and then broadcast to connected clients.

```mermaid
sequenceDiagram
participant EV as "Evolution API"
participant GW as "API Gateway"
participant SSE as "SSE Broker"
participant Client as "Web Widget"
EV->>GW : "Webhook (MESSAGES_UPSERT)"
GW->>SSE : "Publish event to channel"
Client->>SSE : "Subscribe to stream"
SSE-->>Client : "Push conversation updates"
```

**Diagram sources**
- [README.md](file://README.md)
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)

**Section sources**
- [README.md](file://README.md)
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)

### System Context Diagrams
- Sellers and Customers interacting with AI services:
  - Sellers use the web dashboard to monitor conversations and manage integrations.
  - Customers interact via WhatsApp and web chat; messages are ingested via Evolution API webhooks and streamed to the dashboard.

```mermaid
graph TB
subgraph "External Actors"
SELLER["Seller"]
CUSTOMER["Customer"]
end
subgraph "SmartTijara Platform"
GW["API Gateway"]
AI["AI Service"]
WIDGET["Web Widget"]
REDIS["Redis"]
PG["PostgreSQL + pgvector"]
EV["Evolution API"]
end
CUSTOMER --> EV
EV --> GW
GW --> REDIS
GW --> PG
GW --> AI
AI --> PG
SELLER --> WIDGET
WIDGET --> GW
```

**Diagram sources**
- [README.md](file://README.md)
- [docker-compose.yml](file://docker-compose.yml)
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [main.py](file://ai-service/app/main.py)

## Dependency Analysis
- API Gateway depends on:
  - Redis for streams and caching.
  - PostgreSQL for persistence.
  - AI Service for chat and ingestion orchestration.
  - Evolution API for WhatsApp webhooks.
- AI Service depends on:
  - Redis for streams and dashboard caching.
  - PostgreSQL with pgvector for embeddings and structured data.
  - Langfuse for telemetry.
- Web Widget depends on:
  - API Gateway for REST and SSE endpoints.

```mermaid
graph LR
WIDGET["Web Widget"] --> GW["API Gateway"]
EV["Evolution API"] --> GW
GW --> REDIS["Redis"]
GW --> PG["PostgreSQL + pgvector"]
GW --> AI["AI Service"]
AI --> REDIS
AI --> PG
AI --> EV
```

**Diagram sources**
- [docker-compose.yml](file://docker-compose.yml)
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [main.py](file://ai-service/app/main.py)

**Section sources**
- [docker-compose.yml](file://docker-compose.yml)
- [application.yml](file://api-gateway/src/main/resources/application.yml)

## Performance Considerations
- Asynchronous ingestion via Redis Streams reduces latency for synchronous transactions and allows backpressure handling.
- PostgreSQL with pgvector enables efficient similarity search for product discovery.
- SSE provides low-latency updates to the dashboard with minimal overhead.
- Virtual threads in Redis listeners improve throughput under load.
- Circuit breakers and rate limiting protect downstream services from overload.
- Container resource limits and health checks ensure predictable scaling.

[No sources needed since this section provides general guidance]

## Troubleshooting Guide
Common areas to investigate:
- Webhook authentication failures: Verify Evolution webhook secret and header configuration in the gateway.
- SSE connection issues: Ensure Last-Event-ID handling and proper CORS configuration.
- Redis Streams delivery problems: Check stream key configuration and consumer group settings.
- AI ingestion delays: Review ingestion worker logs and Redis stream backlog.
- Database connectivity: Validate Postgres credentials and pgvector extension initialization.

**Section sources**
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)
- [RedisStreamProducer.java](file://api-gateway/src/main/java/com/smarttijara/product/RedisStreamProducer.java)
- [main.py](file://ai-service/app/main.py)

## Conclusion
SmartTijara’s architecture combines a Spring Boot API Gateway, a specialized FastAPI AI service, and a Next.js web widget to deliver an omnichannel AI sales assistant. The system leverages Redis Streams for asynchronous processing, PostgreSQL with pgvector for AI-powered search, and SSE for real-time updates. The hybrid REST and real-time design ensures responsiveness and scalability while maintaining clear service boundaries and robust integration patterns.

[No sources needed since this section summarizes without analyzing specific files]

## Appendices
- Deployment topology:
  - Services are orchestrated via Docker Compose with dedicated networks and volumes.
  - Health checks and readiness probes support container lifecycle management.
- Environment variables and secrets:
  - Configure via .env and service-specific environment blocks in compose.

**Section sources**
- [docker-compose.yml](file://docker-compose.yml)
- [README.md](file://README.md)