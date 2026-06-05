# WhatsApp Integration

<cite>
**Referenced Files in This Document**
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [EvolutionWebhookCredentialValidator.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidator.java)
- [EvolutionWebhookPayload.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookPayload.java)
- [MessageProcessingService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java)
- [EvolutionApiService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionApiService.java)
- [WhatsAppRedisStatePublisher.java](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java)
- [EvolutionWebhookSecurityFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java)
- [EvolutionWebhookGatewayProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/EvolutionWebhookGatewayProperties.java)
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
10. [Appendices](#appendices)

## Introduction
This document explains the WhatsApp Integration built on top of the Evolution API webhook processing system. It covers the end-to-end flow from webhook reception and security validation, to payload parsing, message classification, media handling, and state management. It also documents configuration for webhook URLs, authentication via secrets and JWT, auto-registration capabilities, and operational guidance for performance, rate limiting, and monitoring.

## Project Structure
The integration centers around a Spring Boot gateway module that receives Evolution API webhooks, validates credentials, parses payloads, processes messages, and updates state in Redis. Supporting services integrate with the Evolution API for outbound messaging and media retrieval.

```mermaid
graph TB
subgraph "Gateway"
C["EvolutionWebhookController"]
F["EvolutionWebhookSecurityFilter"]
V["EvolutionWebhookCredentialValidator"]
P["MessageProcessingService"]
R["WhatsAppRedisStatePublisher"]
E["EvolutionApiService"]
end
subgraph "External"
A["Evolution API"]
D["Redis"]
end
F --> C
C --> V
C --> P
P --> R
P --> E
E --> A
R --> D
P --> D
```

**Diagram sources**
- [EvolutionWebhookController.java:30-69](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L30-L69)
- [EvolutionWebhookSecurityFilter.java:37-83](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java#L37-L83)
- [EvolutionWebhookCredentialValidator.java:64-75](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidator.java#L64-L75)
- [MessageProcessingService.java:68-251](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L68-L251)
- [EvolutionApiService.java:63-131](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionApiService.java#L63-L131)
- [WhatsAppRedisStatePublisher.java:121-241](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java#L121-L241)

**Section sources**
- [EvolutionWebhookController.java:30-69](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L30-L69)
- [EvolutionWebhookSecurityFilter.java:37-83](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java#L37-L83)
- [EvolutionWebhookCredentialValidator.java:64-75](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidator.java#L64-L75)
- [MessageProcessingService.java:68-251](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L68-L251)
- [EvolutionApiService.java:63-131](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionApiService.java#L63-L131)
- [WhatsAppRedisStatePublisher.java:121-241](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java#L121-L241)

## Core Components
- EvolutionWebhookController: Receives POST webhooks, sanitizes and parses payloads, validates credentials, and delegates to the processing service.
- EvolutionWebhookCredentialValidator: Validates credentials via apikey, webhook secret headers/query, or Bearer JWT signed with the webhook secret.
- MessageProcessingService: Processes incoming messages, handles connection/qrcode events, classifies messages, publishes streams, manages idempotency and locks, and updates state.
- EvolutionApiService: Integrates with the Evolution API for outbound text messages and media retrieval, with retry and error handling.
- WhatsAppRedisStatePublisher: Centralized state writer for WhatsApp status, QR codes, revisions, and pub/sub notifications.
- EvolutionWebhookSecurityFilter: Pre-filters requests to ensure the path is valid and the seller instance is provisioned.

**Section sources**
- [EvolutionWebhookController.java:30-69](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L30-L69)
- [EvolutionWebhookCredentialValidator.java:64-75](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidator.java#L64-L75)
- [MessageProcessingService.java:68-251](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L68-L251)
- [EvolutionApiService.java:63-131](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionApiService.java#L63-L131)
- [WhatsAppRedisStatePublisher.java:121-241](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java#L121-L241)
- [EvolutionWebhookSecurityFilter.java:37-83](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java#L37-L83)

## Architecture Overview
The system is event-driven:
- Incoming webhooks are validated and routed to the processing pipeline.
- Messages are classified and published to a Redis stream for downstream consumers.
- State transitions (provisioning, awaiting scan, ready, disconnected) are atomically managed in Redis.
- Outbound actions (send text, fetch media) call the Evolution API with retries and robust error handling.

```mermaid
sequenceDiagram
participant Ev as "Evolution API"
participant GW as "EvolutionWebhookController"
participant Sec as "EvolutionWebhookSecurityFilter"
participant Val as "EvolutionWebhookCredentialValidator"
participant Proc as "MessageProcessingService"
participant State as "WhatsAppRedisStatePublisher"
participant EvAPI as "EvolutionApiService"
Ev->>GW : "POST /api/chat/webhook/{sellerId}"
Sec-->>GW : "Path and sellerId validated"
GW->>Val : "validate(request, payload)"
Val-->>GW : "OK or UNAUTHORIZED"
alt "Valid"
GW->>Proc : "processIncomingMessage(sellerId, payload, rawNode)"
Proc->>State : "markConnected/markDisconnected/storeQrCodeUnlessReady"
Proc->>EvAPI : "Optional outbound actions"
EvAPI-->>Proc : "Response or error"
Proc-->>GW : "Processed"
GW-->>Ev : "200 OK"
else "Invalid"
GW-->>Ev : "401 Unauthorized"
end
```

**Diagram sources**
- [EvolutionWebhookController.java:30-69](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L30-L69)
- [EvolutionWebhookSecurityFilter.java:37-83](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java#L37-L83)
- [EvolutionWebhookCredentialValidator.java:64-75](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidator.java#L64-L75)
- [MessageProcessingService.java:68-251](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L68-L251)
- [EvolutionApiService.java:63-131](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionApiService.java#L63-L131)
- [WhatsAppRedisStatePublisher.java:207-236](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java#L207-L236)

## Detailed Component Analysis

### Webhook Reception and Validation
- Endpoint: POST /api/chat/webhook/{sellerId}
- Payload parsing: Robust JSON parsing with malformed payload handling.
- Credential validation supports:
  - apikey in payload or apikey/x-api-key headers
  - X-Smarttijara-Webhook-Secret header
  - webhook_secret query parameter
  - Bearer JWT signed with the webhook secret or plain secret fallback

```mermaid
flowchart TD
Start(["Receive POST"]) --> Parse["Parse JSON payload"]
Parse --> ValidJSON{"Parsed OK?"}
ValidJSON --> |No| Warn["Log warning<br/>Return 200 OK"]
ValidJSON --> |Yes| Validate["Validate credentials"]
Validate --> Ok{"Valid?"}
Ok --> |No| Unauthorized["Return 401 Unauthorized"]
Ok --> |Yes| Delegate["Delegate to MessageProcessingService"]
Delegate --> Done(["Return 200 OK"])
```

**Diagram sources**
- [EvolutionWebhookController.java:30-75](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L30-L75)
- [EvolutionWebhookCredentialValidator.java:64-75](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidator.java#L64-L75)

**Section sources**
- [EvolutionWebhookController.java:30-75](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L30-L75)
- [EvolutionWebhookCredentialValidator.java:64-75](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidator.java#L64-L75)

### Message Processing Workflow
- Filters out group messages and messages without IDs.
- Enforces idempotence and per-message processing locks using Redis.
- Handles three primary events:
  - qrcode.updated: Extracts QR code, stores if not already connected, triggers fallback alerts.
  - connection.update: Marks connected/disconnected based on payload semantics.
  - messages.upsert: Extracts text or media, classifies conversation status, publishes to chat:events stream.
- Outgoing merchant replies are recorded and caches invalidated.

```mermaid
flowchart TD
Enter(["processIncomingMessage"]) --> CheckEvent{"Event type"}
CheckEvent --> |qrcode.updated| HandleQR["handleQrCodeUpdated"]
CheckEvent --> |connection.update| HandleConn["handleConnectionUpdate"]
CheckEvent --> |messages.upsert| ForEachMsg["Iterate messages"]
CheckEvent --> Other["Ignore"]
ForEachMsg --> SkipGroup{"Group or no remoteJid?"}
SkipGroup --> |Yes| NextMsg["Continue"]
SkipGroup --> |No| Lock["Acquire processing lock"]
Lock --> AlreadyDone{"Already processed?"}
AlreadyDone --> |Yes| NextMsg
AlreadyDone --> |No| FromMe{"fromMe?"}
FromMe --> |Yes| RecordReply["Record merchant reply<br/>Invalidate cache"]
FromMe --> |No| MediaCheck{"Media present?"}
MediaCheck --> |Yes| BuildMedia["Build media stream data<br/>Publish to chat:events"]
MediaCheck --> |No| BuildText["Extract text<br/>Publish to chat:events"]
BuildMedia --> Done2(["Release lock"])
BuildText --> Done2
RecordReply --> Done2
NextMsg --> Done2
```

**Diagram sources**
- [MessageProcessingService.java:68-251](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L68-L251)

**Section sources**
- [MessageProcessingService.java:68-251](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L68-L251)

### State Management and Provisioning
- Centralized state transitions occur via Lua scripts to ensure atomicity.
- Status lifecycle: PENDING_ONBOARDING → PROVISIONING → AWAITING_SCAN → READY or FAILED/DISCONNECTED.
- QR code storage and alerting on first occurrence.
- Revision counters and pub/sub channels notify clients of changes.

```mermaid
stateDiagram-v2
[*] --> PENDING
PENDING --> PROVISIONING : "beginProvisioningUnlessReady"
PROVISIONING --> AWAITING_SCAN : "storeQrCodeUnlessReady"
AWAITING_SCAN --> READY : "markConnected"
PROVISIONING --> FAILED : "markFailedUnlessReady"
AWAITING_SCAN --> DISCONNECTED : "markDisconnected"
READY --> DISCONNECTED : "markDisconnected"
DISCONNECTED --> AWAITING_SCAN : "storeQrCodeUnlessReady"
```

**Diagram sources**
- [WhatsAppRedisStatePublisher.java:121-241](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java#L121-L241)

**Section sources**
- [WhatsAppRedisStatePublisher.java:121-241](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java#L121-L241)

### Outbound Messaging and Media Retrieval
- Text messages sent via Evolution API with retry and recover logic.
- Media retrieval via Evolution API with robust status handling.
- Rate limiting detected and surfaced as a dedicated detail string.

```mermaid
sequenceDiagram
participant Proc as "MessageProcessingService"
participant API as "EvolutionApiService"
participant EA as "Evolution API"
Proc->>API : "sendTextMessage(sellerId, userId, text)"
API->>EA : "POST /message/sendText/{instanceName}"
EA-->>API : "Response or error"
alt "Too Many Requests"
API-->>Proc : "Rate limited"
else "Success"
API-->>Proc : "OK"
else "Other error"
API-->>Proc : "EvolutionApiException"
end
```

**Diagram sources**
- [EvolutionApiService.java:63-131](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionApiService.java#L63-L131)

**Section sources**
- [EvolutionApiService.java:63-131](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionApiService.java#L63-L131)

### Webhook Setup and Authentication
- URL configuration: Use the template path /api/chat/webhook/{sellerId}.
- Authentication methods:
  - apikey in payload or apikey/x-api-key headers
  - X-Smarttijara-Webhook-Secret header
  - webhook_secret query parameter
  - Bearer JWT signed with the webhook secret or plain secret fallback
- Auto-registration: Controlled by configuration property enabling automatic registration when provisioning instances.

Practical configuration steps:
- Set the public base URL and enable auto-registration in the gateway properties.
- Configure the Evolution API webhook URL to point to the gateway endpoint with the appropriate secret method.
- Ensure the gateway can reach the Evolution API base URL and credentials are synchronized.

**Section sources**
- [EvolutionWebhookController.java:30-69](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L30-L69)
- [EvolutionWebhookCredentialValidator.java:64-75](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidator.java#L64-L75)
- [EvolutionWebhookGatewayProperties.java:9-12](file://api-gateway/src/main/java/com/smarttijara/config/EvolutionWebhookGatewayProperties.java#L9-L12)
- [application.yml](file://api-gateway/src/main/resources/application.yml)

## Dependency Analysis
- Controllers depend on validators and processing services.
- Processing service depends on Redis for idempotency, state publishing, and outbound API calls.
- Security filter ensures only provisioned sellers can receive webhooks.
- Evolution API service encapsulates HTTP client configuration and retry policies.

```mermaid
classDiagram
class EvolutionWebhookController
class EvolutionWebhookSecurityFilter
class EvolutionWebhookCredentialValidator
class MessageProcessingService
class EvolutionApiService
class WhatsAppRedisStatePublisher
EvolutionWebhookController --> EvolutionWebhookCredentialValidator : "validates"
EvolutionWebhookController --> MessageProcessingService : "delegates"
MessageProcessingService --> WhatsAppRedisStatePublisher : "updates state"
MessageProcessingService --> EvolutionApiService : "outbound actions"
EvolutionWebhookSecurityFilter --> EvolutionWebhookController : "pre-filter"
```

**Diagram sources**
- [EvolutionWebhookController.java:26-28](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L26-L28)
- [EvolutionWebhookSecurityFilter.java:34-35](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java#L34-L35)
- [EvolutionWebhookCredentialValidator.java:35-38](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidator.java#L35-L38)
- [MessageProcessingService.java:60-66](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L60-L66)
- [EvolutionApiService.java:41-44](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionApiService.java#L41-L44)
- [WhatsAppRedisStatePublisher.java:111-112](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java#L111-L112)

**Section sources**
- [EvolutionWebhookController.java:26-28](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L26-L28)
- [EvolutionWebhookSecurityFilter.java:34-35](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java#L34-L35)
- [EvolutionWebhookCredentialValidator.java:35-38](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidator.java#L35-L38)
- [MessageProcessingService.java:60-66](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L60-L66)
- [EvolutionApiService.java:41-44](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionApiService.java#L41-L44)
- [WhatsAppRedisStatePublisher.java:111-112](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java#L111-L112)

## Performance Considerations
- Idempotence and processing locks prevent duplicate work and race conditions.
- Asynchronous processing decouples webhook reception from heavy operations.
- Redis TTLs balance memory usage and reliability for state and processing keys.
- Retry with backoff reduces transient failures for outbound API calls.
- Rate limiting detection allows graceful degradation and user messaging.

[No sources needed since this section provides general guidance]

## Troubleshooting Guide
Common issues and resolutions:
- 401 Unauthorized: Verify apikey, webhook secret header/query, or Bearer JWT alignment with configured secret.
- Malformed payload: The controller tolerates malformed payloads and logs warnings; check upstream payload format.
- No webhook delivered: Ensure the path is correct and the seller instance exists in Redis; pre-filter rejects unknown sellers.
- Rate limits: The outbound service detects rate limiting and surfaces a dedicated detail; backoff and recovery apply.
- QR code not updating: Confirm qrcode.updated payload contains a valid base64 image or raw payload; script renders QR if needed.
- State not changing: Validate Redis connectivity and that state transitions are executed via the centralized publisher.

**Section sources**
- [EvolutionWebhookController.java:40-43](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L40-L43)
- [EvolutionWebhookSecurityFilter.java:70-77](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java#L70-L77)
- [EvolutionApiService.java:179-181](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionApiService.java#L179-L181)
- [MessageProcessingService.java:393-432](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L393-L432)
- [WhatsAppRedisStatePublisher.java:121-241](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java#L121-L241)

## Conclusion
The integration provides a robust, secure, and scalable webhook pipeline for WhatsApp conversations via the Evolution API. It emphasizes correctness with idempotency and atomic state transitions, resilience through retries and recovery, and operability with clear provisioning and monitoring hooks.

[No sources needed since this section summarizes without analyzing specific files]

## Appendices

### Practical Examples

- Webhook URL configuration
  - Template: https://your-domain.com/api/chat/webhook/{sellerId}
  - Include secret via header or query parameter as supported by the validator.
  - Example: Add X-Smarttijara-Webhook-Secret header or append webhook_secret query param.

- Message flow pattern
  - Incoming text: messages.upsert with text content → classify → publish to chat:events → downstream agents reply via Evolution API.
  - Incoming media: messages.upsert with media → extract mediaKey/mimetype → publish to chat:events → optional media retrieval via Evolution API.

- Monitoring and state
  - Subscribe to state change events via Redis pub/sub channels for each seller.
  - Observe chat:events stream consumption to track message throughput and latency.

**Section sources**
- [EvolutionWebhookController.java:30-69](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L30-L69)
- [EvolutionWebhookCredentialValidator.java:64-75](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidator.java#L64-L75)
- [MessageProcessingService.java:236-237](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L236-L237)
- [WhatsAppRedisStatePublisher.java:238-241](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java#L238-L241)