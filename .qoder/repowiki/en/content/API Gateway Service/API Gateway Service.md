# API Gateway Service

<cite>
**Referenced Files in This Document**
- [ApiGatewayApplication.java](file://api-gateway/src/main/java/com/smarttijara/ApiGatewayApplication.java)
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [SecurityConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java)
- [GatewaySecurityProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/GatewaySecurityProperties.java)
- [JwtAuthFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java)
- [RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)
- [RateLimitProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/RateLimitProperties.java)
- [AuthController.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java)
- [ConversationController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationController.java)
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)
- [ConversationService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java)
- [ProductController.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java)
- [ProductService.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductService.java)
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)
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
The API Gateway Service is the central Spring Boot microservice that acts as the primary entry point for all client requests. It orchestrates authentication, routing, and cross-cutting concerns such as rate limiting, CORS, and logging. It coordinates between internal services and external systems, including the AI Service for product ingestion and chat, the Evolution WhatsApp API for messaging, and the web widget for real-time customer conversations.

Key responsibilities:
- Centralized authentication and authorization using JWT
- Real-time conversation streaming via Server-Sent Events (SSE)
- Product catalog operations with media upload support
- Secure webhook handling for WhatsApp events
- Resilient communication with the AI Service using circuit breakers and retries
- Tenant-aware routing and enforcement of tenant headers against JWT claims

## Project Structure
The service is organized by feature domains with layered components:
- config: Security, CORS, rate limiting, and async configurations
- security: Filters, JWT utilities, CSRF, tenant enrichment, and rate limiting
- auth: Authentication and onboarding endpoints
- conversation: Conversation lifecycle, SSE streaming, and Redis-backed history
- product: Product CRUD, bulk import, and AI ingestion triggers
- webhook: Evolution webhook processing and internal chat notifications
- ai: AI Service client with resilience and recovery
- exception: Global exception handling and problem details
- storage: Cloudinary integration for image uploads
- web: Health endpoint
- common: Utilities for sanitization and phone normalization

```mermaid
graph TB
subgraph "API Gateway"
CFG["SecurityConfig<br/>RateLimitFilter<br/>JwtAuthFilter"]
AUTH["AuthController"]
CONV["ConversationController<br/>ConversationSseController<br/>ConversationService"]
PROD["ProductController<br/>ProductService"]
WEBHOOK["EvolutionWebhookController"]
AI["AiServiceClient"]
end
subgraph "External Systems"
EVOL["Evolution API"]
AIS["AI Service"]
REDIS["Redis Streams"]
PG[(PostgreSQL)]
CLOUD["Cloudinary"]
end
AUTH --> PG
CONV --> REDIS
CONV --> EVOL
PROD --> CLOUD
PROD --> REDIS
WEBHOOK --> EVOL
WEBHOOK --> CONV
AI --> AIS
CFG --> AUTH
CFG --> CONV
CFG --> PROD
CFG --> WEBHOOK
```

**Diagram sources**
- [SecurityConfig.java:48-105](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java#L48-L105)
- [JwtAuthFilter.java:28-180](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L28-L180)
- [RateLimitFilter.java:31-185](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java#L31-L185)
- [AuthController.java:20-110](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L20-L110)
- [ConversationController.java:20-86](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationController.java#L20-L86)
- [ConversationSseController.java:17-42](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java#L17-L42)
- [ConversationService.java:46-962](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java#L46-L962)
- [ProductController.java:24-99](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java#L24-L99)
- [ProductService.java:25-202](file://api-gateway/src/main/java/com/smarttijara/product/ProductService.java#L25-L202)
- [EvolutionWebhookController.java:21-78](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L21-L78)
- [AiServiceClient.java:22-315](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java#L22-L315)

**Section sources**
- [ApiGatewayApplication.java:11-22](file://api-gateway/src/main/java/com/smarttijara/ApiGatewayApplication.java#L11-L22)
- [application.yml:1-216](file://api-gateway/src/main/resources/application.yml#L1-L216)

## Core Components
- SecurityConfig: Defines the security filter chain, CSRF handling, CORS, and route authorization.
- JwtAuthFilter: Validates JWTs, enforces tenant header alignment, and populates SecurityContext.
- RateLimitFilter: Enforces per-hour request limits per seller plan using Redis with Lua scripting.
- AuthController: Handles registration, login, profile updates, prompt retrieval, and WhatsApp onboarding.
- ConversationController and ConversationSseController: Manage conversation lists, details, takeover/release, and real-time SSE streaming.
- ConversationService: Orchestrates conversation persistence, history append, Redis streams, and auto-release logic.
- ProductController and ProductService: Provide product CRUD, bulk import, and trigger AI ingestion via Redis stream.
- EvolutionWebhookController: Accepts and validates Evolution webhook payloads, delegates to processing service.
- AiServiceClient: Calls AI Service endpoints with circuit breakers, retries, and recovery fallbacks.

**Section sources**
- [SecurityConfig.java:48-105](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java#L48-L105)
- [JwtAuthFilter.java:28-180](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L28-L180)
- [RateLimitFilter.java:31-185](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java#L31-L185)
- [AuthController.java:20-110](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L20-L110)
- [ConversationController.java:20-86](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationController.java#L20-L86)
- [ConversationSseController.java:17-42](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java#L17-L42)
- [ConversationService.java:46-962](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java#L46-L962)
- [ProductController.java:24-99](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java#L24-L99)
- [ProductService.java:25-202](file://api-gateway/src/main/java/com/smarttijara/product/ProductService.java#L25-L202)
- [EvolutionWebhookController.java:21-78](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L21-L78)
- [AiServiceClient.java:22-315](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java#L22-L315)

## Architecture Overview
The gateway sits at the front of the system, enforcing security and rate limits, then delegating to domain controllers and services. Controllers translate HTTP requests into domain actions, services encapsulate business logic, and external integrations are handled via dedicated clients and webhook handlers.

```mermaid
sequenceDiagram
participant Client as "Client"
participant GW as "SecurityConfig/JwtAuthFilter"
participant CTRL as "Controller"
participant SVC as "Service"
participant EXT as "External Integrations"
Client->>GW : HTTP Request
GW->>GW : Validate JWT & Tenant Headers
GW->>CTRL : Authorized Request
CTRL->>SVC : Invoke Business Logic
SVC->>EXT : Call AI Service / Evolution API / Redis
EXT-->>SVC : Responses
SVC-->>CTRL : Domain Result
CTRL-->>Client : HTTP Response
```

**Diagram sources**
- [SecurityConfig.java:48-105](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java#L48-L105)
- [JwtAuthFilter.java:74-143](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L74-L143)
- [AuthController.java:28-87](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L28-L87)
- [ConversationController.java:27-77](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationController.java#L27-L77)
- [ProductController.java:32-90](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java#L32-L90)
- [EvolutionWebhookController.java:30-69](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L30-L69)
- [AiServiceClient.java:66-196](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java#L66-L196)

## Detailed Component Analysis

### Security Layer
- SecurityConfig sets up CSRF (cookie-based), stateless sessions, HSTS, CSP, and method-level security. It permits public routes and internal endpoints, applies filters in order, and integrates CORS via tenant-aware sources.
- JwtAuthFilter extracts Bearer tokens, validates them, checks tenant header alignment, and populates authorities. It supports SSE token via query parameter.
- RateLimitFilter enforces per-hour limits per plan using Redis with atomic Lua scripts and exposes quota headers. It handles backend unavailability gracefully.

```mermaid
flowchart TD
Start(["Request Received"]) --> CheckPublic["Is Public Route?"]
CheckPublic --> |Yes| AllowPublic["Allow Without Auth"]
CheckPublic --> |No| CheckAsyncError["Dispatcher Type Error/Async?"]
CheckAsyncError --> |Yes| ContinueChain["Continue Filter Chain"]
CheckAsyncError --> |No| ExtractToken["Extract Authorization Header"]
ExtractToken --> HasToken{"Has Bearer Token?"}
HasToken --> |No| Unauthorized["Write Problem Details 401"]
HasToken --> |Yes| ValidateJWT["Validate JWT Claims"]
ValidateJWT --> Valid{"Valid & Headers Match?"}
Valid --> |No| Forbidden["Write Problem Details 403"]
Valid --> |Yes| AddAuth["Set Authentication in SecurityContext"]
AddAuth --> RateLimit["Apply Rate Limit"]
RateLimit --> Proceed["Proceed to Controller"]
```

**Diagram sources**
- [SecurityConfig.java:48-105](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java#L48-L105)
- [JwtAuthFilter.java:59-143](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L59-L143)
- [RateLimitFilter.java:74-155](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java#L74-L155)

**Section sources**
- [SecurityConfig.java:48-105](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java#L48-L105)
- [GatewaySecurityProperties.java:15-52](file://api-gateway/src/main/java/com/smarttijara/config/GatewaySecurityProperties.java#L15-L52)
- [JwtAuthFilter.java:28-180](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L28-L180)
- [RateLimitFilter.java:31-185](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java#L31-L185)
- [RateLimitProperties.java:11-33](file://api-gateway/src/main/java/com/smarttijara/config/RateLimitProperties.java#L11-L33)

### Authentication and Onboarding
- AuthController exposes:
  - Profile read/update
  - Prompt retrieval and update
  - Registration and login (cookies set with JWT)
  - WhatsApp onboarding status and retry
- Authentication is mandatory for protected endpoints; controllers rely on @AuthenticationPrincipal to obtain the authenticated seller ID.

Usage examples:
- POST /api/auth/register with JSON body containing registration fields; server responds with a cookie named jwt.
- POST /api/auth/login with credentials; server responds with a cookie named jwt.
- GET /api/auth/profile to fetch authenticated seller’s profile.
- GET /api/auth/prompt and PUT /api/auth/prompt to manage custom prompt.
- GET /api/auth/whatsapp/onboarding and POST /api/auth/whatsapp/onboarding/retry for onboarding status.

**Section sources**
- [AuthController.java:20-110](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L20-L110)

### Conversation Management with Real-Time Streaming
- ConversationController:
  - GET /api/conversations with pagination and status filtering
  - GET /api/conversations/counts for dashboard metrics
  - GET /api/conversations/{conversationId} with optional before cursor and limit
  - POST /api/conversations/{conversationId}/takeover, /send, /release
- ConversationSseController:
  - GET /api/conversations/stream with Last-Event-ID support for SSE
- ConversationService:
  - Manages conversation state transitions, persists to PostgreSQL, maintains Redis-backed history, publishes to Redis streams and channels, and auto-releases stuck conversations.

Real-time streaming flow:
```mermaid
sequenceDiagram
participant Client as "Client Browser"
participant SSE as "ConversationSseController"
participant Broker as "ConversationSseBroker"
participant Redis as "Redis Streams/Channels"
Client->>SSE : GET /api/conversations/stream?lastEventId=...
SSE->>Broker : Register sellerId with optional lastEventId
Broker->>Redis : Subscribe to seller-specific stream/channel
Redis-->>Broker : Stream events (conversation/message)
Broker-->>Client : SSE events (text/event-stream)
```

Operational highlights:
- Redis-based history with idempotent append using Lua script
- After-commit publishing to streams/channels to decouple producers from consumers
- Auto-release scheduled job to reset stuck human-taken conversations

**Diagram sources**
- [ConversationSseController.java:24-33](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java#L24-L33)
- [ConversationService.java:49-962](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java#L49-L962)

**Section sources**
- [ConversationController.java:20-86](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationController.java#L20-L86)
- [ConversationSseController.java:17-42](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java#L17-L42)
- [ConversationService.java:46-962](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java#L46-L962)

### Product Catalog Operations
- ProductController:
  - POST /api/products with multipart form (product JSON + optional image)
  - GET /api/products with pagination
  - PUT /api/products/{productId} with multipart form
  - DELETE /api/products/{productId}
  - POST /api/products/bulk-import with CSV file
- ProductService:
  - Persists products to PostgreSQL
  - Uploads images to Cloudinary and stores URLs
  - Publishes product events to Redis stream and raises domain events after commit

Usage examples:
- POST /api/products with multipart payload to create a product and optionally upload an image.
- PUT /api/products/{productId} to update product metadata and/or replace image.
- POST /api/products/bulk-import with CSV to import multiple products atomically.

**Section sources**
- [ProductController.java:24-99](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java#L24-L99)
- [ProductService.java:25-202](file://api-gateway/src/main/java/com/smarttijara/product/ProductService.java#L25-L202)

### WhatsApp Webhook Integration
- EvolutionWebhookController:
  - POST /api/chat/webhook/{sellerId} accepts raw payloads, validates credentials, logs sanitized events, and delegates to MessageProcessingService
- Security:
  - Public route for webhooks; credentials validated via EvolutionWebhookCredentialValidator
  - Malformed payloads are tolerated with minimal logging

```mermaid
sequenceDiagram
participant Evol as "Evolution API"
participant GW as "EvolutionWebhookController"
participant Validator as "CredentialValidator"
participant Proc as "MessageProcessingService"
Evol->>GW : POST /api/chat/webhook/{sellerId} raw payload
GW->>Validator : Validate credentials (headers/query/keys)
Validator-->>GW : Valid/Invalid
alt Valid
GW->>Proc : processIncomingMessage(sellerId, payload, rawNode)
Proc-->>GW : Acknowledged
GW-->>Evol : 200 OK
else Invalid
GW-->>Evol : 401 UNAUTHORIZED
end
```

**Diagram sources**
- [EvolutionWebhookController.java:30-69](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L30-L69)

**Section sources**
- [EvolutionWebhookController.java:21-78](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L21-L78)

### AI Service Coordination
- AiServiceClient:
  - Chat endpoint with circuit breaker aiChat and retry
  - Ingest and batch ingest with circuit breaker aiIngest and retry
  - Delete product endpoint
  - Fallback methods return graceful responses for chat and structured failures for ingest
  - Recovery handlers delegate to AiServiceRecoveryHandler

```mermaid
classDiagram
class AiServiceClient {
+ingestProduct(request) IngestResponse
+ingestProductBatch(request) BatchIngestResponse
+deleteProduct(sellerId, productId) void
+chat(request) ChatResponse
-recoverIngest(ex, request) IngestResponse
-recoverChat(ex, request) ChatResponse
-chatCircuitFallback(request, throwable) ChatResponse
-ingestCircuitFallback(request, throwable) IngestResponse
-batchIngestCircuitFallback(request, throwable) BatchIngestResponse
}
```

**Diagram sources**
- [AiServiceClient.java:22-315](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java#L22-L315)

**Section sources**
- [AiServiceClient.java:22-315](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java#L22-L315)

## Dependency Analysis
- Controllers depend on Services for business logic and on SecurityContext for authenticated seller identity.
- Services depend on repositories for persistence, Redis for streaming/history, and external clients for AI/Evolution.
- Security filters are ordered to ensure logging, tenant enrichment, rate limiting, and JWT validation occur before controller execution.
- Configuration properties drive security, rate limiting, AI service timeouts, and Evolution webhook gateway behavior.

```mermaid
graph LR
SEC["SecurityConfig"] --> JF["JwtAuthFilter"]
SEC --> RL["RateLimitFilter"]
AUTH["AuthController"] --> AS["AuthService"]
CONV["ConversationController"] --> CS["ConversationService"]
CONVSSE["ConversationSseController"] --> CS
PROD["ProductController"] --> PS["ProductService"]
WEB["EvolutionWebhookController"] --> MPS["MessageProcessingService"]
CS --> EVOL["EvolutionApiService"]
PS --> IMG["ImageStorageService"]
PS --> RSP["RedisStreamProducer"]
CS --> REDIS["Redis Streams/Keys"]
PS --> PG[(PostgreSQL)]
CS --> PG
```

**Diagram sources**
- [SecurityConfig.java:48-105](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java#L48-L105)
- [JwtAuthFilter.java:28-180](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L28-L180)
- [RateLimitFilter.java:31-185](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java#L31-L185)
- [AuthController.java:20-110](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L20-L110)
- [ConversationController.java:20-86](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationController.java#L20-L86)
- [ConversationSseController.java:17-42](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java#L17-L42)
- [ProductController.java:24-99](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java#L24-L99)
- [EvolutionWebhookController.java:21-78](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L21-L78)

**Section sources**
- [application.yml:88-216](file://api-gateway/src/main/resources/application.yml#L88-L216)

## Performance Considerations
- Redis-backed history and streaming minimize database load and enable scalable real-time updates.
- Circuit breakers and retries protect downstream AI Service from cascading failures.
- Rate limiting prevents abuse and ensures fair usage per plan tier.
- Virtual threads and configurable executor pools support asynchronous tasks for webhooks and AI calls.
- Read timeouts are tuned to avoid blocking worker threads during slow AI operations.

[No sources needed since this section provides general guidance]

## Troubleshooting Guide
Common issues and diagnostics:
- Authentication failures:
  - Verify Authorization header uses Bearer scheme and token is present.
  - Ensure tenant headers (X-Tenant-ID, X-Seller-ID) match JWT claims.
  - Check invalid token counters and tenant mismatch metrics.
- Rate limit exceeded:
  - Inspect X-RateLimit-* headers and Retry-After.
  - Review Redis availability and rate limit backend counters.
- Webhook validation errors:
  - Confirm Evolution webhook secret and API keys are configured and match incoming headers/query.
  - Check sanitized logs for malformed payloads.
- SSE streaming gaps:
  - Provide Last-Event-ID header or lastEventId query param to resume.
  - Validate Redis connectivity and stream trimming behavior.
- AI Service errors:
  - Circuit breaker OPEN triggers fallback responses; inspect logs for breaker state and recovery handler outcomes.

**Section sources**
- [JwtAuthFilter.java:139-142](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L139-L142)
- [RateLimitFilter.java:141-152](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java#L141-L152)
- [EvolutionWebhookController.java:46-62](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L46-L62)
- [AiServiceClient.java:171-222](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java#L171-L222)

## Conclusion
The API Gateway Service centralizes security, routing, and operational controls while enabling real-time conversations, robust product management, and resilient AI-driven workflows. Its layered design, strong tenant enforcement, and Redis-first streaming model provide scalability and reliability for the broader ecosystem.

[No sources needed since this section summarizes without analyzing specific files]

## Appendices

### Configuration Options
Key configuration groups and notable properties:
- spring.datasource, jpa, flyway: Database connectivity and schema migrations
- management: Actuator endpoints and Prometheus exposure
- resilience4j: Circuit breaker defaults and AI-specific instances
- smarttijara.security: Public routes, tenant headers, JWT claims, CORS policy
- smarttijara.ratelimit: Redis key prefixes, per-plan limits, TTLs, caches
- smarttijara.ai-service: Base URL, connect/read timeouts for chat vs ingest
- smarttijara.evolution: Base URL, API key, webhook secret, gateway auto-registration, async executors
- smarttijara.webhook.streams: Redis Streams configuration for webhook consumption
- smarttijara.conversation: Auto-release timing
- cloudinary: Media storage credentials

**Section sources**
- [application.yml:1-216](file://api-gateway/src/main/resources/application.yml#L1-L216)

### Usage Examples by Endpoint Group
- Authentication
  - POST /api/auth/register with registration fields → receives cookie jwt
  - POST /api/auth/login with credentials → receives cookie jwt
  - GET /api/auth/profile → returns profile
  - GET /api/auth/prompt → returns custom prompt
  - PUT /api/auth/prompt → updates custom prompt
  - GET /api/auth/whatsapp/onboarding → onboarding status
  - POST /api/auth/whatsapp/onboarding/retry → retry provisioning
- Conversations
  - GET /api/conversations?page=0&size=20 → paginated list
  - GET /api/conversations/counts → status counts
  - GET /api/conversations/{conversationId}?limit=20 → conversation detail
  - POST /api/conversations/{conversationId}/takeover → take over
  - POST /api/conversations/{conversationId}/send with message → send reply
  - POST /api/conversations/{conversationId}/release → release
  - GET /api/conversations/stream → SSE stream
- Products
  - POST /api/products with multipart (product JSON + optional image)
  - GET /api/products?page=0&size=20 → paginated list
  - PUT /api/products/{productId} with multipart → update
  - DELETE /api/products/{productId} → delete
  - POST /api/products/bulk-import with CSV → bulk import
- Webhooks
  - POST /api/chat/webhook/{sellerId} → Evolution webhook (public route)

**Section sources**
- [AuthController.java:28-101](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L28-L101)
- [ConversationController.java:27-77](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationController.java#L27-L77)
- [ConversationSseController.java:24-33](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java#L24-L33)
- [ProductController.java:32-90](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java#L32-L90)
- [EvolutionWebhookController.java:30-69](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L30-L69)