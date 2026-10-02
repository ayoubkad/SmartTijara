# Project Overview

<cite>
**Referenced Files in This Document**
- [README.md](file://README.md)
- [ApiGatewayApplication.java](file://api-gateway/src/main/java/com/smarttijara/ApiGatewayApplication.java)
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [EvolutionWebhookCredentialValidator.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidator.java)
- [EvolutionApiProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/EvolutionApiProperties.java)
- [EvolutionWebhookGatewayProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/EvolutionWebhookGatewayProperties.java)
- [EvolutionInstanceWebhookConfigurer.java](file://api-gateway/src/main/java/com/smarttijara/auth/EvolutionInstanceWebhookConfigurer.java)
- [EvolutionApiService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionApiService.java)
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)
- [ConversationSseBroker.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java)
- [RedisStreamProducer.java](file://api-gateway/src/main/java/com/smarttijara/product/RedisStreamProducer.java)
- [ProductIngestionStatusService.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductIngestionStatusService.java)
- [main.py](file://ai-service/app/main.py)
- [chat_worker.py](file://ai-service/app/chat_worker.py)
- [worker.py](file://ai-service/app/worker.py)
- [db.py](file://ai-service/app/db.py)
- [api.ts](file://web-widget/lib/api.ts)
- [useConversationStream.ts](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts)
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
SmartTijara is an omnichannel AI sales agent platform designed to power e-commerce customer engagement through seamless integration of WhatsApp and web chat. It provides automated customer support, real-time communication, and AI-driven recommendations powered by Gemini models. The platform targets e-commerce businesses seeking scalable, multi-channel customer service with intelligent automation.

Key value propositions:
- Automated customer support with AI agents that understand local dialects and intent
- Multi-channel engagement via WhatsApp and web chat
- Real-time dashboards and live conversation streams
- Intelligent product discovery and order intake workflows
- Secure, audited integrations with Evolution API and robust webhook authentication

## Project Structure
SmartTijara is organized into three primary runtime components:
- API Gateway (Java/Spring Boot): Exposes REST APIs, manages authentication, routes webhooks, and orchestrates real-time updates via SSE and Redis Streams.
- AI Service (Python/FastAPI): Implements advanced RAG orchestration, Gemini integration, streaming chat workers, and background ingestion workers.
- Web Widget (Next.js): Provides the merchant dashboard and real-time chat interface with SSE-based live updates.

```mermaid
graph TB
subgraph "API Gateway (Java)"
GW["ApiGatewayApplication<br/>REST + SSE + Webhooks"]
WH["EvolutionWebhookController<br/>/api/chat/webhook/{sellerId}"]
SSE["ConversationSseController<br/>/api/conversations/stream"]
CFG["EvolutionApiProperties<br/>EvolutionWebhookGatewayProperties"]
end
subgraph "AI Service (Python)"
AIS["FastAPI App<br/>Gemini + RAG + Workers"]
CW["chat_worker.py<br/>Streaming Chat"]
IW["worker.py<br/>Ingestion Worker"]
DB["db.py<br/>Postgres + Redis"]
end
subgraph "Web Widget (Next.js)"
WAPI["api.ts<br/>Axios Client + Types"]
SSEUI["useConversationStream.ts<br/>SSE Consumer"]
end
Ev["Evolution API"]
Ev --> WH
WH --> AIS
AIS --> DB
SSE --> SSEUI
WAPI --> SSE
CFG --> WH
```

**Diagram sources**
- [ApiGatewayApplication.java:11-22](file://api-gateway/src/main/java/com/smarttijara/ApiGatewayApplication.java#L11-L22)
- [EvolutionWebhookController.java:30-62](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L30-L62)
- [ConversationSseController.java:24-33](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java#L24-L33)
- [EvolutionApiProperties.java:11-18](file://api-gateway/src/main/java/com/smarttijara/config/EvolutionApiProperties.java#L11-L18)
- [EvolutionWebhookGatewayProperties.java:9-12](file://api-gateway/src/main/java/com/smarttijara/config/EvolutionWebhookGatewayProperties.java#L9-L12)
- [main.py:116-116](file://ai-service/app/main.py#L116-L116)
- [chat_worker.py](file://ai-service/app/chat_worker.py)
- [worker.py](file://ai-service/app/worker.py)
- [db.py](file://ai-service/app/db.py)
- [api.ts:214-225](file://web-widget/lib/api.ts#L214-L225)
- [useConversationStream.ts:24-24](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts#L24-L24)

**Section sources**
- [ApiGatewayApplication.java:11-22](file://api-gateway/src/main/java/com/smarttijara/ApiGatewayApplication.java#L11-L22)
- [README.md:4-62](file://README.md#L4-L62)

## Core Components
- Evolution API integration: The gateway receives inbound WhatsApp events via secure webhooks and forwards them to the AI service for processing. It also provisions Evolution webhook URLs and sends outbound messages.
- AI Service: Implements a Gemini-powered agent with structured function calling, RAG retrieval, and streaming responses. Background workers handle product ingestion and chat message processing.
- Real-time dashboards: SSE endpoints stream conversation and message updates to the web widget, enabling live agent monitoring and customer engagement.
- Product ingestion pipeline: Redis Streams decouple product content ingestion from HTTP transactions, ensuring resilience and scalability.

**Section sources**
- [EvolutionWebhookController.java:30-62](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L30-L62)
- [EvolutionWebhookCredentialValidator.java:64-75](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidator.java#L64-L75)
- [main.py:142-252](file://ai-service/app/main.py#L142-L252)
- [ConversationSseController.java:24-33](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java#L24-L33)
- [RedisStreamProducer.java:25-36](file://api-gateway/src/main/java/com/smarttijara/product/RedisStreamProducer.java#L25-L36)

## Architecture Overview
SmartTijara follows a microservices-style architecture with clear separation of concerns:
- API Gateway: Authentication, webhook validation, SSE broadcasting, and Evolution API coordination.
- AI Service: AI orchestration, RAG, and background workers for ingestion and chat.
- Web Widget: Merchant UI with real-time SSE updates.

```mermaid
sequenceDiagram
participant Ev as "Evolution API"
participant GW as "API Gateway"
participant AIS as "AI Service"
participant DB as "Postgres/Redis"
Ev->>GW : "Webhook MESSAGES_UPSERT<br/>/api/chat/webhook/{sellerId}<br/>with X-Smarttijara-Webhook-Secret"
GW->>GW : "Validate credentials (apikey, header, query, JWT)"
GW->>AIS : "Forward processed message"
AIS->>DB : "RAG lookup + history"
AIS-->>GW : "Structured response (function calls, replies)"
GW-->>Ev : "Send reply via Evolution API"
AIS-->>GW : "Publish conversation/message events"
GW-->>DB : "Store conversation state"
GW-->>Client : "SSE live updates"
```

**Diagram sources**
- [README.md:14-62](file://README.md#L14-L62)
- [EvolutionWebhookController.java:30-62](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L30-L62)
- [EvolutionWebhookCredentialValidator.java:64-75](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidator.java#L64-L75)
- [EvolutionApiService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionApiService.java)
- [main.py:142-252](file://ai-service/app/main.py#L142-L252)
- [ConversationSseController.java:24-33](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java#L24-L33)

## Detailed Component Analysis

### Evolution API Integration
The gateway exposes a dedicated webhook endpoint protected by multiple authentication mechanisms:
- apikey header or payload field
- X-Smarttijara-Webhook-Secret header
- webhook_secret query parameter
- Bearer JWT signed with the webhook secret

It also supports auto-provisioning of Evolution webhook URLs with custom headers and nested webhook bodies.

```mermaid
flowchart TD
Start(["Receive Evolution Webhook"]) --> Parse["Parse JSON payload"]
Parse --> Validate{"Validate credentials"}
Validate --> |Invalid| Reject["Return 401 Unauthorized"]
Validate --> |Valid| Forward["Forward to AI Service"]
Forward --> Ack["Acknowledge and continue processing"]
Reject --> End(["Done"])
Ack --> End
```

**Diagram sources**
- [EvolutionWebhookController.java:30-62](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L30-L62)
- [EvolutionWebhookCredentialValidator.java:64-75](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidator.java#L64-L75)

**Section sources**
- [README.md:4-62](file://README.md#L4-L62)
- [EvolutionWebhookController.java:30-62](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L30-L62)
- [EvolutionWebhookCredentialValidator.java:64-75](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidator.java#L64-L75)
- [EvolutionApiProperties.java:11-18](file://api-gateway/src/main/java/com/smarttijara/config/EvolutionApiProperties.java#L11-L18)
- [EvolutionWebhookGatewayProperties.java:9-12](file://api-gateway/src/main/java/com/smarttijara/config/EvolutionWebhookGatewayProperties.java#L9-L12)
- [EvolutionInstanceWebhookConfigurer.java:64-98](file://api-gateway/src/main/java/com/smarttijara/auth/EvolutionInstanceWebhookConfigurer.java#L64-L98)

### AI Service: Gemini Integration and RAG
The AI Service integrates Gemini models with:
- Structured function calling for product search and order submission
- Hybrid search and caching for RAG retrieval
- Streaming responses and robust retry/backoff logic
- Langfuse tracing and observability

```mermaid
classDiagram
class FastAPIApp {
+lifespan()
+exception_handlers()
+routes()
}
class ChatWorker {
+setup()
+start()
+process_messages()
}
class IngestionWorker {
+setup()
+start()
+process_stream()
}
class DB {
+postgres_db
+redis_store
+vector_db
}
FastAPIApp --> ChatWorker : "streams"
FastAPIApp --> IngestionWorker : "streams"
ChatWorker --> DB : "reads/writes"
IngestionWorker --> DB : "reads/writes"
```

**Diagram sources**
- [main.py:88-114](file://ai-service/app/main.py#L88-L114)
- [chat_worker.py](file://ai-service/app/chat_worker.py)
- [worker.py](file://ai-service/app/worker.py)
- [db.py](file://ai-service/app/db.py)

**Section sources**
- [main.py:142-252](file://ai-service/app/main.py#L142-L252)
- [main.py:1334-1374](file://ai-service/app/main.py#L1334-L1374)

### Real-Time Communication: SSE and Redis Streams
The platform uses Server-Sent Events (SSE) for live updates and Redis Streams for asynchronous processing:
- SSE endpoint streams conversation summaries and messages to the web widget
- Redis Streams decouple product ingestion from HTTP transactions
- Background workers process ingestion and chat workloads asynchronously

```mermaid
sequenceDiagram
participant UI as "Web Widget"
participant SSE as "SSE Controller"
participant Broker as "SSE Broker"
participant Redis as "Redis Streams"
UI->>SSE : "GET /api/conversations/stream (credentialed cookie)"
SSE->>Broker : "Register emitter"
Broker-->>UI : "connected event"
Redis-->>Broker : "conversation/message events"
Broker-->>UI : "conversation/message events"
```

**Diagram sources**
- [api.ts:351-358](file://web-widget/lib/api.ts#L351-L358)
- [useConversationStream.ts:24-51](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts#L24-L51)
- [ConversationSseController.java:24-33](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java#L24-L33)
- [ConversationSseBroker.java:47-65](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L47-L65)

**Section sources**
- [ConversationSseController.java:24-33](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java#L24-L33)
- [ConversationSseBroker.java:47-65](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L47-L65)
- [RedisStreamProducer.java:25-36](file://api-gateway/src/main/java/com/smarttijara/product/RedisStreamProducer.java#L25-L36)
- [ProductIngestionStatusService.java:38-60](file://api-gateway/src/main/java/com/smarttijara/product/ProductIngestionStatusService.java#L38-L60)

### Practical Examples
- Omnichannel engagement: A customer sends a product inquiry via WhatsApp; the gateway authenticates the webhook, forwards the message to the AI Service, which retrieves product details and responds automatically. The merchant dashboard updates in real-time via SSE.
- AI-driven automation: The AI agent recognizes purchase intent and triggers a structured order intake workflow, collecting delivery details and invoking the submit_order function.
- Secure provisioning: The gateway auto-registers the Evolution webhook with custom headers and validates credentials using multiple mechanisms, including a Bearer JWT signed with the webhook secret.

**Section sources**
- [README.md:14-62](file://README.md#L14-L62)
- [main.py:142-252](file://ai-service/app/main.py#L142-L252)
- [EvolutionWebhookCredentialValidator.java:64-75](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidator.java#L64-L75)

## Dependency Analysis
The system exhibits low coupling and high cohesion:
- API Gateway depends on Spring Boot, Redis, and Evolution API configurations
- AI Service depends on Google Generative AI, Redis, and Postgres
- Web Widget depends on Axios and SSE utilities

```mermaid
graph LR
GW["API Gateway"] --> Ev["Evolution API"]
GW --> AIS["AI Service"]
AIS --> DB["Postgres/Redis"]
UI["Web Widget"] --> GW
UI --> AIS
```

**Diagram sources**
- [ApiGatewayApplication.java:11-22](file://api-gateway/src/main/java/com/smarttijara/ApiGatewayApplication.java#L11-L22)
- [main.py:116-116](file://ai-service/app/main.py#L116-L116)
- [api.ts:214-225](file://web-widget/lib/api.ts#L214-L225)

**Section sources**
- [ApiGatewayApplication.java:11-22](file://api-gateway/src/main/java/com/smarttijara/ApiGatewayApplication.java#L11-L22)
- [main.py:116-116](file://ai-service/app/main.py#L116-L116)
- [api.ts:214-225](file://web-widget/lib/api.ts#L214-L225)

## Performance Considerations
- Asynchronous processing: Redis Streams and background workers prevent blocking of HTTP transactions.
- Streaming responses: SSE reduces polling overhead and improves responsiveness.
- Retry/backoff: AI Service implements exponential backoff and timeout handling for Gemini calls.
- Caching: Hybrid search caching minimizes latency for repeated queries.

## Troubleshooting Guide
Common issues and resolutions:
- Webhook authentication failures: Verify X-Smarttijara-Webhook-Secret header, webhook_secret query parameter, or Bearer JWT. Ensure Evolution webhook URL matches the gateway’s public base URL.
- SSE connection drops: Confirm access token and Last-Event-ID handling; check browser console for SSE errors.
- Product ingestion delays: Inspect Redis Streams backlog and ingestion worker logs; reconciliation jobs will handle pending items.

**Section sources**
- [EvolutionWebhookCredentialValidator.java:64-75](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidator.java#L64-L75)
- [useConversationStream.ts:24-51](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts#L24-L51)
- [worker.py](file://ai-service/app/worker.py)

## Conclusion
SmartTijara delivers a robust, scalable omnichannel AI sales platform that unifies WhatsApp and web chat with intelligent automation. Its microservices architecture, secure webhook integration, and real-time communication systems enable e-commerce businesses to provide responsive, localized customer experiences while maintaining operational efficiency and observability.