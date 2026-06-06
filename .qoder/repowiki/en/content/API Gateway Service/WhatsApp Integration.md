# WhatsApp Integration

<cite>
**Referenced Files in This Document**
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [EvolutionApiService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionApiService.java)
- [MessageProcessingService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java)
- [WhatsAppRedisStatePublisher.java](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java)
- [EvolutionWebhookCredentialValidator.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidator.java)
- [EvolutionWebhookPayload.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookPayload.java)
- [MediaKeyDeserializer.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MediaKeyDeserializer.java)
- [LiveChatDebouncer.java](file://api-gateway/src/main/java/com/smarttijara/webhook/LiveChatDebouncer.java)
- [InternalChatController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/InternalChatController.java)
- [NotificationController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/NotificationController.java)
- [EvolutionWebhookSecurityFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java)
- [RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)
- [RedisStreamConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/RedisStreamConfig.java)
- [EvolutionApiProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/EvolutionApiProperties.java)
- [EvolutionWebhookGatewayProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/EvolutionWebhookGatewayProperties.java)
- [ConversationController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationController.java)
- [ConversationService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java)
- [ConversationStreamConstants.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationStreamConstants.java)
- [ConversationSseBroker.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java)
- [RedisStreamProducer.java](file://api-gateway/src/main/java/com/smarttijara/product/RedisStreamProducer.java)
- [application.yml](file://api-gateway/src/main/resources/application.yml)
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
This document explains the WhatsApp Integration system built on top of the Evolution API within the SmartTijara platform. It covers the complete workflow from webhook reception to message processing and delivery confirmation, including credential validation, payload deserialization, state management via Redis streams, and integration with conversation management for a unified customer experience. It also documents security measures such as signature verification, rate limiting, and robust error handling.

## Project Structure
The WhatsApp integration resides in the API Gateway module under the webhook package and integrates with security filters, configuration, and conversation management.

```mermaid
graph TB
subgraph "API Gateway"
WHC["EvolutionWebhookController"]
EWS["EvolutionApiService"]
MPS["MessageProcessingService"]
WRS["WhatsAppRedisStatePublisher"]
CRED["EvolutionWebhookCredentialValidator"]
PAYLOAD["EvolutionWebhookPayload"]
MEDIA["MediaKeyDeserializer"]
LIV["LiveChatDebouncer"]
ICHAT["InternalChatController"]
NOTIF["NotificationController"]
SEC["EvolutionWebhookSecurityFilter"]
RATE["RateLimitFilter"]
CFG["EvolutionApiProperties"]
GWCFG["EvolutionWebhookGatewayProperties"]
RSCFG["RedisStreamConfig"]
end
subgraph "Conversation Management"
CONTC["ConversationController"]
CONTS["ConversationService"]
SSE["ConversationSseBroker"]
CST["ConversationStreamConstants"]
RSP["RedisStreamProducer"]
end
WHC --> EWS
WHC --> CRED
WHC --> PAYLOAD
WHC --> SEC
WHC --> RATE
EWS --> MPS
MPS --> WRS
MPS --> LIV
MPS --> NOTIF
WRS --> RSCFG
WRS --> RSP
MPS --> CONTS
CONTS --> SSE
SSE --> CST
```

**Diagram sources**
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [EvolutionApiService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionApiService.java)
- [MessageProcessingService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java)
- [WhatsAppRedisStatePublisher.java](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java)
- [EvolutionWebhookCredentialValidator.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidator.java)
- [EvolutionWebhookPayload.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookPayload.java)
- [MediaKeyDeserializer.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MediaKeyDeserializer.java)
- [LiveChatDebouncer.java](file://api-gateway/src/main/java/com/smarttijara/webhook/LiveChatDebouncer.java)
- [InternalChatController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/InternalChatController.java)
- [NotificationController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/NotificationController.java)
- [EvolutionWebhookSecurityFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java)
- [RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)
- [EvolutionApiProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/EvolutionApiProperties.java)
- [EvolutionWebhookGatewayProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/EvolutionWebhookGatewayProperties.java)
- [RedisStreamConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/RedisStreamConfig.java)
- [ConversationController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationController.java)
- [ConversationService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java)
- [ConversationSseBroker.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java)
- [ConversationStreamConstants.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationStreamConstants.java)
- [RedisStreamProducer.java](file://api-gateway/src/main/java/com/smarttijara/product/RedisStreamProducer.java)

**Section sources**
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [application.yml](file://api-gateway/src/main/resources/application.yml)

## Core Components
- EvolutionWebhookController: Receives incoming Evolution API webhooks, validates credentials, and delegates to the service layer.
- EvolutionApiService: Orchestrates Evolution API interactions, including payload parsing and dispatch to processing logic.
- MessageProcessingService: Handles message routing, media processing, interactive content, and state publishing.
- WhatsAppRedisStatePublisher: Publishes real-time state updates to Redis streams for live UI and downstream consumers.
- EvolutionWebhookCredentialValidator: Validates webhook signatures and shared secrets.
- EvolutionWebhookPayload: Describes the structure of incoming webhook events.
- MediaKeyDeserializer: Deserializes media keys and metadata for media handling.
- LiveChatDebouncer: Prevents rapid successive chat events from overwhelming the system.
- InternalChatController and NotificationController: Provide internal APIs for chat and notifications.
- Security Filters: EvolutionWebhookSecurityFilter and RateLimitFilter enforce security and rate limits.
- Configuration: EvolutionApiProperties, EvolutionWebhookGatewayProperties, and RedisStreamConfig define runtime behavior.

**Section sources**
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [EvolutionApiService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionApiService.java)
- [MessageProcessingService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java)
- [WhatsAppRedisStatePublisher.java](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java)
- [EvolutionWebhookCredentialValidator.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidator.java)
- [EvolutionWebhookPayload.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookPayload.java)
- [MediaKeyDeserializer.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MediaKeyDeserializer.java)
- [LiveChatDebouncer.java](file://api-gateway/src/main/java/com/smarttijara/webhook/LiveChatDebouncer.java)
- [InternalChatController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/InternalChatController.java)
- [NotificationController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/NotificationController.java)
- [EvolutionWebhookSecurityFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java)
- [RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)
- [EvolutionApiProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/EvolutionApiProperties.java)
- [EvolutionWebhookGatewayProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/EvolutionWebhookGatewayProperties.java)
- [RedisStreamConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/RedisStreamConfig.java)

## Architecture Overview
The system follows a webhook-first ingestion model:
- Incoming webhooks are validated and rate-limited.
- Payloads are parsed and routed to the message processing pipeline.
- Messages are enriched with conversation context and delivered to Redis streams for real-time updates.
- Notifications are triggered for agent actions.
- Live debouncing ensures stable chat experiences.

```mermaid
sequenceDiagram
participant Ev as "Evolution API"
participant Sec as "EvolutionWebhookSecurityFilter"
participant Ctrl as "EvolutionWebhookController"
participant Val as "EvolutionWebhookCredentialValidator"
participant Svc as "EvolutionApiService"
participant Proc as "MessageProcessingService"
participant Pub as "WhatsAppRedisStatePublisher"
participant Conv as "ConversationService"
participant SSE as "ConversationSseBroker"
Ev->>Sec : "HTTP POST webhook"
Sec->>Ctrl : "Pass if valid"
Ctrl->>Val : "Verify signature/shared secret"
Val-->>Ctrl : "Validation result"
Ctrl->>Svc : "Parse and dispatch payload"
Svc->>Proc : "Process message/event"
Proc->>Conv : "Resolve/update conversation"
Proc->>Pub : "Publish state to Redis stream"
Pub->>SSE : "Notify subscribers"
SSE-->>Ev : "Real-time updates"
```

**Diagram sources**
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [EvolutionWebhookCredentialValidator.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidator.java)
- [EvolutionApiService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionApiService.java)
- [MessageProcessingService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java)
- [WhatsAppRedisStatePublisher.java](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java)
- [ConversationService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java)
- [ConversationSseBroker.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java)

## Detailed Component Analysis

### EvolutionWebhookController
Responsibilities:
- Exposes webhook endpoint(s) for Evolution API.
- Applies security filter chain and rate limit enforcement.
- Delegates payload validation to the credential validator.
- Invokes EvolutionApiService for processing.

Key behaviors:
- Signature verification and shared secret checks.
- Rate limiting to prevent abuse.
- Delegation to service layer for robust processing.

**Section sources**
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [EvolutionWebhookSecurityFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java)
- [RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)

### EvolutionWebhookCredentialValidator
Responsibilities:
- Validates webhook authenticity using signatures and shared secrets.
- Ensures payload integrity before further processing.

Implementation pattern:
- Signature verification against configured shared secret.
- Rejects tampered or unsigned requests.

**Section sources**
- [EvolutionWebhookCredentialValidator.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidator.java)

### EvolutionApiService
Responsibilities:
- Parses incoming webhook payloads.
- Normalizes and routes events to the appropriate handler.
- Coordinates with MessageProcessingService for downstream actions.

Processing logic:
- Payload deserialization using dedicated models.
- Event routing based on type and content.

**Section sources**
- [EvolutionApiService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionApiService.java)
- [EvolutionWebhookPayload.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookPayload.java)

### MessageProcessingService
Responsibilities:
- Processes text, media, and interactive content.
- Resolves conversation context and updates state.
- Publishes real-time state updates to Redis streams.
- Triggers notifications for agent actions.
- Debounces rapid chat events.

Message pipeline highlights:
- Text messages: Extract content, classify, route to conversation.
- Media messages: Deserialize media keys, handle download/upload, attach metadata.
- Interactive content: Parse and render interactive buttons/cards.
- State publishing: Emit structured events to Redis streams for UI and integrations.

**Section sources**
- [MessageProcessingService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java)
- [MediaKeyDeserializer.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MediaKeyDeserializer.java)
- [LiveChatDebouncer.java](file://api-gateway/src/main/java/com/smarttijara/webhook/LiveChatDebouncer.java)
- [NotificationController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/NotificationController.java)

### WhatsAppRedisStatePublisher
Responsibilities:
- Publishes normalized state updates to Redis streams.
- Integrates with RedisStreamConfig for stream names and retention policies.
- Enables real-time UI updates and downstream consumers.

Integration points:
- Stream constants and producer utilities.
- Conversation stream naming conventions.

**Section sources**
- [WhatsAppRedisStatePublisher.java](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java)
- [RedisStreamConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/RedisStreamConfig.java)
- [ConversationStreamConstants.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationStreamConstants.java)
- [RedisStreamProducer.java](file://api-gateway/src/main/java/com/smarttijara/product/RedisStreamProducer.java)

### Conversation Management Integration
Responsibilities:
- Maintains conversation state and history.
- Provides SSE broker for real-time updates.
- Streams events to clients and internal systems.

Relationship with WhatsApp integration:
- MessageProcessingService updates conversations.
- ConversationSseBroker publishes events to subscribed clients.
- Unified customer experience across web and mobile.

**Section sources**
- [ConversationService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java)
- [ConversationController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationController.java)
- [ConversationSseBroker.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java)

### Internal Chat and Notifications
- InternalChatController exposes internal endpoints for chat operations.
- NotificationController triggers outbound notifications for agent replies and status changes.

**Section sources**
- [InternalChatController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/InternalChatController.java)
- [NotificationController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/NotificationController.java)

### Security and Rate Limiting
- EvolutionWebhookSecurityFilter: Enforces signature verification and origin checks.
- RateLimitFilter: Applies per-IP or per-instance rate limits to protect backend resources.

**Section sources**
- [EvolutionWebhookSecurityFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java)
- [RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)

### Configuration
- EvolutionApiProperties: Defines Evolution API base URLs, credentials, and timeouts.
- EvolutionWebhookGatewayProperties: Configures webhook endpoints, shared secrets, and validation settings.
- RedisStreamConfig: Defines stream names, retention, and producer settings.

**Section sources**
- [EvolutionApiProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/EvolutionApiProperties.java)
- [EvolutionWebhookGatewayProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/EvolutionWebhookGatewayProperties.java)
- [RedisStreamConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/RedisStreamConfig.java)
- [application.yml](file://api-gateway/src/main/resources/application.yml)

## Dependency Analysis
The following diagram shows key dependencies among components involved in the WhatsApp integration:

```mermaid
graph LR
WHC["EvolutionWebhookController"] --> CRED["EvolutionWebhookCredentialValidator"]
WHC --> SEC["EvolutionWebhookSecurityFilter"]
WHC --> RATE["RateLimitFilter"]
WHC --> EWS["EvolutionApiService"]
EWS --> MPS["MessageProcessingService"]
MPS --> WRS["WhatsAppRedisStatePublisher"]
MPS --> LIV["LiveChatDebouncer"]
MPS --> NOTIF["NotificationController"]
MPS --> CONTS["ConversationService"]
WRS --> RSCFG["RedisStreamConfig"]
WRS --> RSP["RedisStreamProducer"]
CONTS --> SSE["ConversationSseBroker"]
SSE --> CST["ConversationStreamConstants"]
```

**Diagram sources**
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [EvolutionWebhookCredentialValidator.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidator.java)
- [EvolutionWebhookSecurityFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java)
- [RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)
- [EvolutionApiService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionApiService.java)
- [MessageProcessingService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java)
- [WhatsAppRedisStatePublisher.java](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java)
- [LiveChatDebouncer.java](file://api-gateway/src/main/java/com/smarttijara/webhook/LiveChatDebouncer.java)
- [NotificationController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/NotificationController.java)
- [ConversationService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java)
- [ConversationSseBroker.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java)
- [ConversationStreamConstants.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationStreamConstants.java)
- [RedisStreamConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/RedisStreamConfig.java)
- [RedisStreamProducer.java](file://api-gateway/src/main/java/com/smarttijara/product/RedisStreamProducer.java)

**Section sources**
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [EvolutionApiService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionApiService.java)
- [MessageProcessingService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java)
- [WhatsAppRedisStatePublisher.java](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java)
- [ConversationService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java)

## Performance Considerations
- Asynchronous processing: Offload heavy tasks to background workers to keep webhook endpoints responsive.
- Redis stream batching: Group state updates to reduce stream pressure and improve throughput.
- Debouncing: Use LiveChatDebouncer to avoid flooding downstream systems with rapid successive events.
- Payload caching: Cache frequently accessed metadata (e.g., media keys) to minimize repeated deserialization.
- Circuit breakers: Integrate resilience patterns around external Evolution API calls to prevent cascading failures.

## Troubleshooting Guide
Common issues and resolutions:
- Authentication failures: Verify shared secret configuration and signature computation in the credential validator.
- Rate limit exceeded: Review RateLimitFilter configuration and adjust limits per tenant or IP.
- Media handling errors: Inspect MediaKeyDeserializer and ensure media URLs are accessible and properly formatted.
- State not updating: Check Redis stream configuration and publisher settings; confirm stream names and retention policies.
- Conversation state inconsistencies: Validate conversation resolution logic and ensure proper SSE subscription handling.

Operational checks:
- Enable request logging to capture raw webhook payloads and response codes.
- Monitor Redis streams for lag or backlog.
- Validate SSE subscriptions for real-time UI updates.

**Section sources**
- [EvolutionWebhookCredentialValidator.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidator.java)
- [RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)
- [MediaKeyDeserializer.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MediaKeyDeserializer.java)
- [RedisStreamConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/RedisStreamConfig.java)
- [ConversationSseBroker.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java)

## Conclusion
The WhatsApp Integration leverages a secure, scalable webhook ingestion pipeline powered by Evolution API. By combining robust validation, efficient message processing, real-time state publishing via Redis streams, and seamless conversation management, it delivers a unified customer experience. Proper configuration of security filters, rate limits, and Redis settings ensures reliability and performance at scale.