# Key Features & Capabilities

<cite>
**Referenced Files in This Document**
- [ApiGatewayApplication.java](file://api-gateway/src/main/java/com/smarttijara/ApiGatewayApplication.java)
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [EvolutionWebhookPayload.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookPayload.java)
- [MessageProcessingService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java)
- [WhatsAppRedisStatePublisher.java](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java)
- [ConversationSseBroker.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java)
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)
- [ConversationStreamConstants.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationStreamConstants.java)
- [useConversationStream.ts](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts)
- [main.py](file://ai-service/app/main.py)
- [chat_worker.py](file://ai-service/app/chat_worker.py)
- [db.py](file://ai-service/app/db.py)
- [ProductService.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductService.java)
- [ProductController.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)
- [AiModels.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiModels.java)
- [AuthController.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java)
- [SellerService.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerService.java)
- [EvolutionInstanceWebhookConfigurer.java](file://api-gateway/src/main/java/com/smarttijara/auth/EvolutionInstanceWebhookConfigurer.java)
- [EvolutionApiService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionApiService.java)
- [README.md](file://README.md)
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
SmartTijara is an omnichannel customer engagement platform designed to streamline customer interactions across WhatsApp Business API and web-based chat widgets. It integrates real-time conversation management, AI-powered intelligent responses powered by Gemini models, product recommendation engines, and automated customer service workflows. The platform also provides an admin dashboard for customer management, analytics, and actionable business insights. This document focuses on the platform’s core capabilities and business value, with practical examples for improved customer engagement and sales automation.

## Project Structure
SmartTijara is organized into three primary subsystems:
- api-gateway: Central backend service handling authentication, webhook ingestion, conversation orchestration, product management, and AI service integration.
- ai-service: FastAPI-based AI agent responsible for intelligent chat responses, product recommendations, and workflow automation.
- web-widget: Next.js frontend dashboard enabling customer management, real-time conversation streaming, and analytics.

```mermaid
graph TB
subgraph "api-gateway"
GW["ApiGatewayApplication"]
WH["EvolutionWebhookController"]
MPS["MessageProcessingService"]
CON["ConversationSseBroker"]
SSE["ConversationSseController"]
PRD["ProductController"]
AUTH["AuthController"]
end
subgraph "ai-service"
AIS["FastAPI main.py"]
CHAT["chat_worker.py"]
DB["db.py"]
end
subgraph "web-widget"
DASH["Admin Dashboard"]
STREAM["useConversationStream.ts"]
end
WH --> MPS
MPS --> AIS
AIS --> CHAT
AIS --> DB
CON --> SSE
SSE --> STREAM
PRD --> AIS
AUTH --> AIS
DASH --> SSE
```

**Diagram sources**
- [ApiGatewayApplication.java:1-50](file://api-gateway/src/main/java/com/smarttijara/ApiGatewayApplication.java#L1-L50)
- [EvolutionWebhookController.java:1-120](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L1-L120)
- [MessageProcessingService.java:1-250](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L1-L250)
- [ConversationSseBroker.java:1-120](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L1-L120)
- [ConversationSseController.java:1-120](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java#L1-L120)
- [main.py:1-2416](file://ai-service/app/main.py#L1-L2416)
- [chat_worker.py:1-200](file://ai-service/app/chat_worker.py#L1-L200)
- [db.py:1-200](file://ai-service/app/db.py#L1-L200)
- [useConversationStream.ts:1-120](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts#L1-L120)

**Section sources**
- [README.md:1-200](file://README.md#L1-L200)

## Core Components
- Omnichannel Engagement
  - WhatsApp Business API integration with Evolution API for inbound/outbound messaging, QR-based authentication, and webhook-driven message processing.
  - Web widget chat with real-time conversation streaming via Server-Sent Events (SSE).
- AI-Powered Features
  - Intelligent chat responses using Gemini models via the AI service.
  - Product recommendation engine integrated with product ingestion and retrieval.
  - Automated customer service workflows with human-agent handoff and status resolution.
- Admin Dashboard
  - Real-time customer management, conversation monitoring, and analytics dashboards.
  - Personalization and settings pages for sellers.

**Section sources**
- [EvolutionWebhookController.java:1-120](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L1-L120)
- [MessageProcessingService.java:1-250](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L1-L250)
- [ConversationSseBroker.java:1-120](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L1-L120)
- [ConversationSseController.java:1-120](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java#L1-L120)
- [main.py:1-2416](file://ai-service/app/main.py#L1-L2416)
- [ProductController.java:1-200](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java#L1-L200)
- [AuthController.java:1-200](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L1-L200)

## Architecture Overview
SmartTijara’s architecture connects external channels (WhatsApp) with internal AI agents and a real-time web dashboard. The api-gateway ingests webhooks, normalizes messages, routes them to the AI service, and publishes conversation updates to Redis streams consumed by the web dashboard.

```mermaid
sequenceDiagram
participant User as "Customer"
participant Ev as "Evolution API"
participant GW as "EvolutionWebhookController"
participant MPS as "MessageProcessingService"
participant AIS as "AI Service (FastAPI)"
participant DB as "AI DB Layer"
participant CON as "ConversationSseBroker"
participant SSE as "ConversationSseController"
participant UI as "Web Widget"
User->>Ev : "Send message"
Ev->>GW : "POST webhook (messages.upsert)"
GW->>MPS : "processIncomingMessage(sellerId, payload)"
MPS->>AIS : "POST chat request"
AIS->>DB : "Query embeddings / product info"
DB-->>AIS : "Retrieved data"
AIS-->>MPS : "AI reply"
MPS->>Ev : "Send reply via Evolution API"
MPS->>CON : "Publish conversation event"
CON->>SSE : "Push to Redis stream"
SSE-->>UI : "SSE stream (conversation/message)"
```

**Diagram sources**
- [EvolutionWebhookController.java:1-120](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L1-L120)
- [MessageProcessingService.java:1-250](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L1-L250)
- [main.py:1-2416](file://ai-service/app/main.py#L1-L2416)
- [db.py:1-200](file://ai-service/app/db.py#L1-L200)
- [ConversationSseBroker.java:1-120](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L1-L120)
- [ConversationSseController.java:1-120](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java#L1-L120)

## Detailed Component Analysis

### WhatsApp Business API Integration
- Webhook Ingestion
  - EvolutionWebhookController receives incoming webhooks and delegates processing to MessageProcessingService.
  - MessageProcessingService validates event types, filters out delivery receipts and self-sent messages, extracts sender phone, and triggers AI reply.
- Media Handling
  - MessageProcessingService supports image and audio media extraction and converts them into standardized text placeholders for downstream processing.
- Business API Connectivity
  - EvolutionApiService manages Evolution API calls for sending replies and status updates.
  - EvolutionInstanceWebhookConfigurer registers and synchronizes webhooks per seller instance.
- Provisioning and Status
  - WhatsAppProvisioningService coordinates QR-based authentication, lock-based provisioning, and Redis state publishing for readiness and refresh events.
  - WhatsAppRedisStatePublisher maintains connection lifecycle states (PENDING, PROVISIONING, READY, DISCONNECTED, AWAITING_SCAN, FAILED).

```mermaid
flowchart TD
Start(["Webhook Received"]) --> Validate["Validate event type<br/>and filter status/fromMe"]
Validate --> Extract["Extract sender phone<br/>and message content"]
Extract --> MediaCheck{"Media present?"}
MediaCheck --> |Yes| NormalizeMedia["Normalize media to text placeholder"]
MediaCheck --> |No| TextMsg["Use text content"]
NormalizeMedia --> RouteAI["Call AI Service"]
TextMsg --> RouteAI
RouteAI --> SendReply["Send reply via Evolution API"]
SendReply --> Publish["Publish conversation event to Redis stream"]
Publish --> End(["Done"])
```

**Diagram sources**
- [EvolutionWebhookController.java:1-120](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L1-L120)
- [MessageProcessingService.java:1-250](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L1-L250)
- [EvolutionApiService.java:1-200](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionApiService.java#L1-L200)
- [EvolutionInstanceWebhookConfigurer.java:1-200](file://api-gateway/src/main/java/com/smarttijara/auth/EvolutionInstanceWebhookConfigurer.java#L1-L200)
- [WhatsAppProvisioningService.java:1-200](file://api-gateway/src/main/java/com/smarttijara/auth/WhatsAppProvisioningService.java#L1-L200)
- [WhatsAppRedisStatePublisher.java:1-120](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java#L1-L120)

**Section sources**
- [EvolutionWebhookController.java:1-120](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L1-L120)
- [MessageProcessingService.java:1-250](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L1-L250)
- [EvolutionApiService.java:1-200](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionApiService.java#L1-L200)
- [EvolutionInstanceWebhookConfigurer.java:1-200](file://api-gateway/src/main/java/com/smarttijara/auth/EvolutionInstanceWebhookConfigurer.java#L1-L200)
- [WhatsAppProvisioningService.java:1-200](file://api-gateway/src/main/java/com/smarttijara/auth/WhatsAppProvisioningService.java#L1-L200)
- [WhatsAppRedisStatePublisher.java:1-120](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java#L1-L120)

### Web Widget Chat and Real-Time Conversation Management
- SSE-Based Streaming
  - ConversationSseBroker publishes conversation events to Redis streams keyed by seller ID.
  - ConversationSseController exposes an SSE endpoint for clients to subscribe to live updates.
  - useConversationStream.ts consumes the SSE endpoint, normalizes events, and updates the UI in real time.
- Conversation Streams
  - ConversationStreamConstants defines stream keys and channel prefixes for publisher/subscriber semantics.

```mermaid
sequenceDiagram
participant MPS as "MessageProcessingService"
participant CON as "ConversationSseBroker"
participant REDIS as "Redis Streams"
participant SSE as "ConversationSseController"
participant UI as "useConversationStream.ts"
MPS->>CON : "Publish conversation/message event"
CON->>REDIS : "Add stream entry"
SSE-->>UI : "SSE event (conversation/message)"
UI->>UI : "Normalize and render"
```

**Diagram sources**
- [ConversationSseBroker.java:1-120](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L1-L120)
- [ConversationSseController.java:1-120](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java#L1-L120)
- [ConversationStreamConstants.java:1-20](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationStreamConstants.java#L1-L20)
- [useConversationStream.ts:1-120](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts#L1-L120)

**Section sources**
- [ConversationSseBroker.java:1-120](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L1-L120)
- [ConversationSseController.java:1-120](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java#L1-L120)
- [ConversationStreamConstants.java:1-20](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationStreamConstants.java#L1-L20)
- [useConversationStream.ts:1-120](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts#L1-L120)

### AI-Powered Intelligent Responses and Recommendations
- Intelligent Chat Responses
  - AiServiceClient integrates with the AI service to send chat requests and receive AI-generated replies.
  - AiModels enumerates supported model configurations for chat workflows.
- Product Recommendation Engine
  - ProductService and ProductController manage product data ingestion, embedding reconciliation, and retrieval for recommendations.
  - AI service queries product embeddings and full-text search indices to suggest relevant items during conversations.
- Workflow Automation
  - chat_worker.py orchestrates AI chat workflows, including fallbacks and human-agent handoff decisions.
  - db.py encapsulates AI-related persistence and retrieval logic.

```mermaid
classDiagram
class AiServiceClient {
+sendChatRequest(request)
+receiveReply()
}
class AiModels {
+GEMINI_CHAT
+GEMINI_RECOMMEND
}
class ProductService {
+ingestProducts()
+reconcileEmbeddings()
+searchProducts(query)
}
class ProductController {
+createProduct()
+updateProduct()
+deleteProduct()
}
class chat_worker {
+processChatWorkflow()
+decideHandoff()
}
class db {
+retrieveEmbeddings()
+storeRecommendations()
}
AiServiceClient --> AiModels : "uses"
ProductService --> ProductController : "manages"
chat_worker --> AiServiceClient : "calls"
chat_worker --> db : "persists/retrieves"
ProductService --> db : "embeddings/search"
```

**Diagram sources**
- [AiServiceClient.java:1-200](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java#L1-L200)
- [AiModels.java:1-200](file://api-gateway/src/main/java/com/smarttijara/ai/AiModels.java#L1-L200)
- [ProductService.java:1-200](file://api-gateway/src/main/java/com/smarttijara/product/ProductService.java#L1-L200)
- [ProductController.java:1-200](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java#L1-L200)
- [chat_worker.py:1-200](file://ai-service/app/chat_worker.py#L1-L200)
- [db.py:1-200](file://ai-service/app/db.py#L1-L200)

**Section sources**
- [AiServiceClient.java:1-200](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java#L1-L200)
- [AiModels.java:1-200](file://api-gateway/src/main/java/com/smarttijara/ai/AiModels.java#L1-L200)
- [ProductService.java:1-200](file://api-gateway/src/main/java/com/smarttijara/product/ProductService.java#L1-L200)
- [ProductController.java:1-200](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java#L1-L200)
- [chat_worker.py:1-200](file://ai-service/app/chat_worker.py#L1-L200)
- [db.py:1-200](file://ai-service/app/db.py#L1-L200)

### Admin Dashboard and Analytics
- Authentication and Seller Management
  - AuthController handles login, registration, and onboarding flows.
  - SellerService manages seller profiles, plans, and onboarding states.
- Real-Time Dashboards
  - useConversationStream.ts powers real-time customer conversations and stats.
  - Personalization and settings pages support seller customization.
- Business Insights
  - Analytics dashboards surface customer engagement metrics and conversation trends.

```mermaid
flowchart TD
Auth["AuthController"] --> Seller["SellerService"]
Seller --> Dash["Admin Dashboard Pages"]
Dash --> Stream["useConversationStream.ts"]
Stream --> Insights["Analytics & Stats"]
```

**Diagram sources**
- [AuthController.java:1-200](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L1-L200)
- [SellerService.java:1-200](file://api-gateway/src/main/java/com/smarttijara/auth/SellerService.java#L1-L200)
- [useConversationStream.ts:1-120](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts#L1-L120)

**Section sources**
- [AuthController.java:1-200](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L1-L200)
- [SellerService.java:1-200](file://api-gateway/src/main/java/com/smarttijara/auth/SellerService.java#L1-L200)
- [useConversationStream.ts:1-120](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts#L1-L120)

## Dependency Analysis
The platform exhibits layered dependencies:
- api-gateway depends on Redis for streaming and state, PostgreSQL for persistence, and the ai-service for AI workflows.
- ai-service depends on vector databases and embedding models for product recommendations.
- web-widget consumes SSE endpoints exposed by api-gateway.

```mermaid
graph LR
API["api-gateway"] --> REDIS["Redis"]
API --> PG["PostgreSQL"]
API --> AIS["ai-service"]
AIS --> VDB["Vector DB / Embeddings"]
WIDGET["web-widget"] --> API
```

**Diagram sources**
- [ApiGatewayApplication.java:1-120](file://api-gateway/src/main/java/com/smarttijara/ApiGatewayApplication.java#L1-L120)
- [main.py:1-2416](file://ai-service/app/main.py#L1-L2416)
- [useConversationStream.ts:1-120](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts#L1-L120)

**Section sources**
- [ApiGatewayApplication.java:1-120](file://api-gateway/src/main/java/com/smarttijara/ApiGatewayApplication.java#L1-L120)
- [main.py:1-2416](file://ai-service/app/main.py#L1-L2416)
- [useConversationStream.ts:1-120](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts#L1-L120)

## Performance Considerations
- Webhook Idempotence and Caching
  - MessageProcessingService uses Redis keys to prevent duplicate processing of webhooks, reducing redundant AI calls and API churn.
- Streaming Efficiency
  - Redis streams minimize database load by batching conversation events and enabling efficient fan-out to multiple subscribers.
- Media Normalization
  - Converting media to text placeholders reduces payload sizes and simplifies downstream processing.
- AI Retrieval Optimization
  - Embedding reconciliation jobs and hybrid search caching improve latency for product recommendations.

[No sources needed since this section provides general guidance]

## Troubleshooting Guide
- Webhook Not Triggering AI Replies
  - Verify EvolutionWebhookController receives messages and MessageProcessingService filters are not rejecting the payload.
  - Ensure the webhook payload structure matches expectations and that messages.upsert events are processed.
- Infinite Loops or Duplicate Messages
  - Check filtering for fromMe and status fields to avoid processing delivery receipts or self-sent messages.
- WhatsApp QR and Status Issues
  - Confirm provisioning locks and Redis state transitions are progressing through PENDING → PROVISIONING → READY.
  - Monitor QR expiration and refresh events published to the WhatsApp events channel.
- SSE Stream Not Updating
  - Validate ConversationSseBroker writes to the correct stream key and ConversationSseController serves the SSE endpoint.
  - Ensure useConversationStream.ts subscribes to the correct URL and handles heartbeat/connection events.

**Section sources**
- [EvolutionWebhookController.java:1-120](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L1-L120)
- [MessageProcessingService.java:1-250](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L1-L250)
- [WhatsAppRedisStatePublisher.java:1-120](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java#L1-L120)
- [ConversationSseBroker.java:1-120](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L1-L120)
- [ConversationSseController.java:1-120](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java#L1-L120)
- [useConversationStream.ts:1-120](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts#L1-L120)

## Conclusion
SmartTijara delivers a robust omnichannel engagement platform with seamless WhatsApp integration, real-time web chat, and AI-driven automation. Its modular architecture enables scalable customer service workflows, intelligent product recommendations, and insightful analytics—helping businesses enhance customer satisfaction and drive sales automation.

[No sources needed since this section summarizes without analyzing specific files]

## Appendices
- Practical Examples
  - WhatsApp Order Tracking: Receive order updates via webhook, route to AI service for contextual replies, and publish to SSE for immediate UI updates.
  - Web Chat Lead Qualification: Capture customer intents via web widget, classify hot leads, and auto-assign to human agents when thresholds are met.
  - Product Recommendations: During chat, query product embeddings to suggest related items and persist recommendations in the AI DB layer.

[No sources needed since this section provides general guidance]