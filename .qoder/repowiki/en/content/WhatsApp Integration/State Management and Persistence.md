# State Management and Persistence

<cite>
**Referenced Files in This Document**
- [WhatsAppRedisStatePublisher.java](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java)
- [WebhookStreamProperties.java](file://api-gateway/src/main/java/com/smarttijara/webhook/stream/WebhookStreamProperties.java)
- [RedisStreamConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/RedisStreamConfig.java)
- [ConversationStreamConstants.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationStreamConstants.java)
- [Conversation.java](file://api-gateway/src/main/java/com/smarttijara/conversation/Conversation.java)
- [ConversationRepository.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationRepository.java)
- [ConversationService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java)
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [MessageProcessingService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java)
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
This document explains the state management and persistence subsystem for WhatsApp instances and conversations. It covers:
- Redis-backed state publishing for WhatsApp connectivity, including status transitions, QR caching, and event broadcasting
- Conversation persistence and streaming for real-time UI updates
- Webhook stream configuration, consumer groups, and message queuing strategies
- Practical workflows for state synchronization, conversation persistence, and stream processing
- Consistency mechanisms, failure recovery, and monitoring approaches

## Project Structure
The state and persistence system spans two primary domains:
- WhatsApp instance state management: Redis keyspace and Lua scripts for atomic state transitions and event publication
- Conversation lifecycle and streaming: JPA entities persisted to PostgreSQL, with Redis Streams and Pub/Sub for real-time delivery

```mermaid
graph TB
subgraph "Webhook Ingress"
Ctl["EvolutionWebhookController"]
Proc["MessageProcessingService"]
end
subgraph "WhatsApp State"
WSP["WhatsAppRedisStatePublisher"]
RT["StringRedisTemplate"]
end
subgraph "Conversation Domain"
ConvSvc["ConversationService"]
Repo["ConversationRepository"]
Entity["Conversation (JPA)"]
RDS["Redis Streams/PubSub"]
end
Ctl --> Proc
Proc --> WSP
Proc --> ConvSvc
ConvSvc --> Repo
Repo --> Entity
ConvSvc --> RDS
WSP --> RT
```

**Diagram sources**
- [EvolutionWebhookController.java:30-69](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L30-L69)
- [MessageProcessingService.java:101-104](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L101-L104)
- [WhatsAppRedisStatePublisher.java:113-142](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java#L113-L142)
- [ConversationService.java:675-735](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java#L675-L735)
- [ConversationRepository.java:13-44](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationRepository.java#L13-L44)
- [Conversation.java:18-181](file://api-gateway/src/main/java/com/smarttijara/conversation/Conversation.java#L18-L181)

**Section sources**
- [EvolutionWebhookController.java:30-69](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L30-L69)
- [MessageProcessingService.java:101-104](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L101-L104)
- [WhatsAppRedisStatePublisher.java:113-142](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java#L113-L142)
- [ConversationService.java:675-735](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java#L675-L735)
- [ConversationRepository.java:13-44](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationRepository.java#L13-L44)
- [Conversation.java:18-181](file://api-gateway/src/main/java/com/smarttijara/conversation/Conversation.java#L18-L181)

## Core Components
- WhatsAppRedisStatePublisher: Atomic state transitions for WhatsApp connectivity (provisioning, awaiting scan, ready, disconnected, failed), QR caching with TTL, and event broadcasting via Redis Pub/Sub channels.
- MessageProcessingService: Receives webhooks, validates credentials, extracts QR codes and connection updates, and coordinates state changes and conversation updates.
- ConversationService: Manages conversation lifecycle, persists to PostgreSQL, maintains message history in Redis lists, publishes updates to Redis Streams and Pub/Sub channels.
- RedisStreamConfig: Configures a listener container with virtual threads for Redis Pub/Sub consumption.
- WebhookStreamProperties: Defines Redis Streams pipeline configuration for webhook ingestion (consumer groups, batching, timeouts, dead-lettering).
- ConversationStreamConstants: Prefixes for Redis Streams and Pub/Sub channels used by the conversation domain.

**Section sources**
- [WhatsAppRedisStatePublisher.java:113-277](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java#L113-L277)
- [MessageProcessingService.java:314-380](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L314-L380)
- [ConversationService.java:496-735](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java#L496-L735)
- [RedisStreamConfig.java:10-19](file://api-gateway/src/main/java/com/smarttijara/config/RedisStreamConfig.java#L10-L19)
- [WebhookStreamProperties.java:25-39](file://api-gateway/src/main/java/com/smarttijara/webhook/stream/WebhookStreamProperties.java#L25-L39)
- [ConversationStreamConstants.java:3-10](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationStreamConstants.java#L3-L10)

## Architecture Overview
The system integrates webhook events with state and conversation domains:
- Webhook ingress validates and parses payloads, then delegates to processing service
- Processing service updates WhatsApp state and triggers conversation updates
- ConversationService persists to PostgreSQL and publishes to Redis Streams and Pub/Sub
- Clients subscribe to Pub/Sub channels or consume Redis Streams for real-time updates

```mermaid
sequenceDiagram
participant Ev as "EvolutionWebhookController"
participant Proc as "MessageProcessingService"
participant WSP as "WhatsAppRedisStatePublisher"
participant Conv as "ConversationService"
participant DB as "PostgreSQL (Conversation)"
participant RS as "Redis Streams/Pub/Sub"
Ev->>Proc : "POST /api/chat/webhook/{sellerId}"
Proc->>Proc : "Validate credentials"
Proc->>WSP : "QR or connection update"
Proc->>Conv : "Upsert conversation + history"
Conv->>DB : "Persist entity"
DB-->>Conv : "Saved entity"
Conv->>RS : "Publish to stream and channel"
WSP-->>RS : "Publish state change events"
```

**Diagram sources**
- [EvolutionWebhookController.java:30-69](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L30-L69)
- [MessageProcessingService.java:314-380](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L314-L380)
- [WhatsAppRedisStatePublisher.java:274-277](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java#L274-L277)
- [ConversationService.java:675-735](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java#L675-L735)

## Detailed Component Analysis

### WhatsApp Instance State Management
WhatsAppRedisStatePublisher encapsulates:
- Status keys and transitions: PENDING_ONBOARDING, PROVISIONING, READY, DISCONNECTED, AWAITING_SCAN, FAILED
- Atomic state updates using Lua scripts to ensure single-writer semantics and avoid races
- QR code caching with TTL and “updated at” timestamps
- Error and legacy QR cleanup
- Revision counters and event channel publication for real-time subscribers

Key behaviors:
- Conditional state transitions: set unless currently READY
- QR storage with TTL and cleanup of artifacts
- Disconnection and failure marking
- Event broadcasting via Redis Pub/Sub channels

```mermaid
classDiagram
class WhatsAppRedisStatePublisher {
+getStatus(sellerId) String
+getQrCode(sellerId) String
+isReady(sellerId) boolean
+beginProvisioningUnlessReady(sellerId) boolean
+resetForRetryUnlessReady(sellerId) boolean
+storeQrCodeUnlessReady(sellerId, qr, ttl) boolean
+markFailedUnlessReady(sellerId, detail) boolean
+clearOnboardingArtifacts(sellerId) void
+evictStatusCache(sellerId) void
+markConnected(sellerId) void
+markDisconnected(sellerId) void
+publishStateChange(sellerId, eventType) void
+recordQrUpdated(sellerId) void
}
```

**Diagram sources**
- [WhatsAppRedisStatePublisher.java:113-282](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java#L113-L282)

**Section sources**
- [WhatsAppRedisStatePublisher.java:113-282](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java#L113-L282)

### Webhook Stream Configuration and Consumer Groups
Webhook ingestion is configured via WebhookStreamProperties:
- Enables/disables the pipeline
- Stream key, consumer group name, consumer name prefix
- Concurrency, batch size, polling timeout, claim min idle
- Maximum deliveries and dead letter stream key

RedisStreamConfig sets up a listener container with virtual threads for Pub/Sub consumption.

```mermaid
flowchart TD
Start(["Enable webhook streams"]) --> DefineProps["Define stream key, group name,<br/>consumer prefix, concurrency, batch size"]
DefineProps --> ConfigurePoll["Configure poll timeout and claim min idle"]
DefineProps --> DLQ["Configure max deliveries and dead letter stream"]
DLQ --> ScaleOut["Scale out pods with same group name<br/>to share load"]
ScaleOut --> Backpressure["Bursts queue in Redis; no thread pool exhaustion"]
ScaleOut --> Durability["Crashes leave entries pending; another worker resumes"]
```

**Diagram sources**
- [WebhookStreamProperties.java:10-39](file://api-gateway/src/main/java/com/smarttijara/webhook/stream/WebhookStreamProperties.java#L10-L39)
- [RedisStreamConfig.java:10-19](file://api-gateway/src/main/java/com/smarttijara/config/RedisStreamConfig.java#L10-L19)

**Section sources**
- [WebhookStreamProperties.java:25-39](file://api-gateway/src/main/java/com/smarttijara/webhook/stream/WebhookStreamProperties.java#L25-L39)
- [RedisStreamConfig.java:10-19](file://api-gateway/src/main/java/com/smarttijara/config/RedisStreamConfig.java#L10-L19)

### Conversation Persistence and Streaming
ConversationService manages:
- Upserts, escalations, releases, and manual replies
- Message history appended to Redis lists with idempotence and TTL
- After-commit publishing to Redis Streams and Pub/Sub channels
- Dashboard overview cache invalidation
- Auto-release of stuck human-taken conversations

```mermaid
sequenceDiagram
participant Proc as "MessageProcessingService"
participant Conv as "ConversationService"
participant DB as "PostgreSQL"
participant RS as "Redis Streams/Pub/Sub"
Proc->>Conv : "Upsert conversation + append history"
Conv->>DB : "Save entity"
DB-->>Conv : "Saved"
Conv->>RS : "Publish conversation.updated"
Conv->>RS : "Publish message event"
Conv-->>Proc : "Done"
```

**Diagram sources**
- [MessageProcessingService.java:157-291](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L157-L291)
- [ConversationService.java:338-406](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java#L338-L406)
- [ConversationService.java:675-735](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java#L675-L735)

**Section sources**
- [ConversationService.java:496-735](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java#L496-L735)
- [ConversationRepository.java:13-44](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationRepository.java#L13-L44)
- [Conversation.java:18-181](file://api-gateway/src/main/java/com/smarttijara/conversation/Conversation.java#L18-L181)

### State Synchronization Workflows
Common scenarios:
- Provisioning initiation: beginProvisioningUnlessReady transitions status and publishes an event
- QR code propagation: storeQrCodeUnlessReady caches base64 with TTL and publishes updates
- Connection established: clearOnboardingArtifacts and evictStatusCache after PostgreSQL READY commit
- Disconnection detected: markDisconnected and publish state change

```mermaid
flowchart TD
A["Receive qrcode.updated"] --> B{"Ready?"}
B -- Yes --> C["Ignore (already connected)"]
B -- No --> D["Store QR unless READY"]
D --> E["Publish qrcode.updated event"]
E --> F["UI refreshes QR"]
G["Connection update"] --> H{"Connected?"}
H -- Yes --> I["Activate seller onboarding"]
I --> J["Evict status cache"]
J --> K["Clear onboarding artifacts"]
K --> L["Publish connection.connected event"]
H -- No --> M["Mark disconnected if close/logout"]
```

**Diagram sources**
- [MessageProcessingService.java:537-587](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L537-L587)
- [MessageProcessingService.java:314-380](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L314-L380)
- [WhatsAppRedisStatePublisher.java:165-192](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java#L165-L192)
- [WhatsAppRedisStatePublisher.java:221-231](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java#L221-L231)
- [WhatsAppRedisStatePublisher.java:259-272](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java#L259-L272)

**Section sources**
- [MessageProcessingService.java:537-587](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L537-L587)
- [MessageProcessingService.java:314-380](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L314-L380)
- [WhatsAppRedisStatePublisher.java:165-192](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java#L165-L192)
- [WhatsAppRedisStatePublisher.java:221-231](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java#L221-L231)
- [WhatsAppRedisStatePublisher.java:259-272](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java#L259-L272)

### Conversation Persistence Patterns
Patterns include:
- Idempotent history append using Redis SET NX with millisecond TTLs
- After-commit publishing to ensure database-first consistency
- Message classification and priority delta application
- Auto-release of stuck human-taken conversations

```mermaid
flowchart TD
Start(["Incoming message"]) --> Normalize["Normalize phone and classify"]
Normalize --> Append["Append to history list (idempotent)"]
Append --> Persist["Persist conversation to DB"]
Persist --> Publish["Publish to stream and channel"]
Publish --> Done(["UI updates"])
```

**Diagram sources**
- [ConversationService.java:496-559](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java#L496-L559)
- [ConversationService.java:675-735](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java#L675-L735)

**Section sources**
- [ConversationService.java:496-559](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java#L496-L559)
- [ConversationService.java:675-735](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java#L675-L735)

## Dependency Analysis
- MessageProcessingService depends on:
  - WhatsAppRedisStatePublisher for state transitions
  - ConversationService for conversation updates
  - Redis for idempotency and dashboards cache invalidation
- ConversationService depends on:
  - ConversationRepository and JPA for persistence
  - Redis for streams, pub/sub, and history lists
- EvolutionWebhookController depends on:
  - MessageProcessingService for webhook processing

```mermaid
graph LR
Controller["EvolutionWebhookController"] --> Processor["MessageProcessingService"]
Processor --> WSP["WhatsAppRedisStatePublisher"]
Processor --> CS["ConversationService"]
CS --> Repo["ConversationRepository"]
CS --> Entity["Conversation (JPA)"]
CS --> Redis["Redis Streams/Pub/Sub"]
WSP --> Redis
```

**Diagram sources**
- [EvolutionWebhookController.java:30-69](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L30-L69)
- [MessageProcessingService.java:101-104](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L101-L104)
- [ConversationService.java:675-735](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java#L675-L735)
- [ConversationRepository.java:13-44](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationRepository.java#L13-L44)
- [Conversation.java:18-181](file://api-gateway/src/main/java/com/smarttijara/conversation/Conversation.java#L18-L181)

**Section sources**
- [EvolutionWebhookController.java:30-69](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L30-L69)
- [MessageProcessingService.java:101-104](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L101-L104)
- [ConversationService.java:675-735](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java#L675-L735)
- [ConversationRepository.java:13-44](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationRepository.java#L13-L44)
- [Conversation.java:18-181](file://api-gateway/src/main/java/com/smarttijara/conversation/Conversation.java#L18-L181)

## Performance Considerations
- Redis Lua scripts ensure atomic state transitions and reduce round-trips
- Virtual threads in RedisStreamConfig minimize overhead for Pub/Sub consumption
- Streams and Pub/Sub decouple producers from consumers, enabling horizontal scaling
- Idempotent history appends and TTLs prevent memory bloat
- After-commit publishing avoids race conditions between DB writes and event publication

[No sources needed since this section provides general guidance]

## Troubleshooting Guide
Common issues and remedies:
- Stale status cache after READY commit: call evictStatusCache to force DB-read on next lookup
- Duplicate message processing: idempotency keys with TTL prevent reprocessing
- Missing QR updates: verify qrcode.updated event handling and TTLs; ensure legacy and new QR keys are cleaned
- Disconnection detection: confirm connection.update parsing and disconnect criteria
- Stream trimming failures: inspect Redis errors and adjust stream limits
- Auto-release anomalies: review scheduled job thresholds and previous status resolution

**Section sources**
- [WhatsAppRedisStatePublisher.java:237-239](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java#L237-L239)
- [MessageProcessingService.java:183-221](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L183-L221)
- [MessageProcessingService.java:537-587](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L537-L587)
- [MessageProcessingService.java:463-472](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L463-L472)
- [ConversationService.java:707-712](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java#L707-L712)
- [ConversationService.java:788-796](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java#L788-L796)

## Conclusion
The system combines Redis-based state publishing and conversation streaming to deliver real-time, resilient, and scalable WhatsApp integration. Atomic Lua scripts, idempotent operations, and after-commit publishing ensure consistency. Webhook streams with consumer groups enable horizontal scaling and durability. Together, these patterns support reliable state synchronization, conversation persistence, and responsive UI updates.