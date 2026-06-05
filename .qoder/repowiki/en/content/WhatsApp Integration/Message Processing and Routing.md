# Message Processing and Routing

<cite>
**Referenced Files in This Document**
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [MessageProcessingService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java)
- [LiveChatDebouncer.java](file://api-gateway/src/main/java/com/smarttijara/webhook/LiveChatDebouncer.java)
- [MediaKeyDeserializer.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MediaKeyDeserializer.java)
- [EvolutionWebhookPayload.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookPayload.java)
- [MessageClassifier.java](file://api-gateway/src/main/java/com/smarttijara/conversation/MessageClassifier.java)
- [ConversationService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java)
- [WhatsAppRedisStatePublisher.java](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java)
- [MessageProcessingServiceTest.java](file://api-gateway/src/test/java/com/smarttijara/webhook/MessageProcessingServiceTest.java)
- [EvolutionWebhookCredentialValidatorTest.java](file://api-gateway/src/test/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidatorTest.java)
- [chat_worker.py](file://ai-service/app/chat_worker.py)
- [ci_full_test.sh](file://ci_full_test.sh)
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
This document explains the end-to-end message processing and routing pipeline for WhatsApp webhooks. It covers how incoming webhook events are validated, parsed, transformed, and routed to downstream systems for conversation management and real-time delivery. It also documents media handling, debouncing for rapid message bursts, and the mechanisms that ensure idempotent processing and robust error handling.

## Project Structure
The message processing flow spans two primary modules:
- api-gateway: Receives and validates webhooks, parses payloads, enriches metadata, classifies intent, and publishes to Redis streams.
- ai-service: Consumes the stream, buffers and debounces messages, performs AI inference, and records replies into conversations.

```mermaid
graph TB
subgraph "api-gateway"
C["EvolutionWebhookController"]
S["MessageProcessingService"]
D["LiveChatDebouncer"]
K["MediaKeyDeserializer"]
P["EvolutionWebhookPayload"]
CL["MessageClassifier"]
CS["ConversationService"]
W["WhatsAppRedisStatePublisher"]
end
subgraph "ai-service"
WKR["Chat Worker (chat_worker.py)"]
end
C --> S
S --> CL
S --> CS
S --> W
S --> |"chat:events"| WKR
D -.->|"internal live chat buffering"| WKR
```

**Diagram sources**
- [EvolutionWebhookController.java:30-69](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L30-L69)
- [MessageProcessingService.java:68-251](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L68-L251)
- [LiveChatDebouncer.java:94-176](file://api-gateway/src/main/java/com/smarttijara/webhook/LiveChatDebouncer.java#L94-L176)
- [MediaKeyDeserializer.java:18-41](file://api-gateway/src/main/java/com/smarttijara/webhook/MediaKeyDeserializer.java#L18-L41)
- [EvolutionWebhookPayload.java:14-108](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookPayload.java#L14-L108)
- [MessageClassifier.java:36-69](file://api-gateway/src/main/java/com/smarttijara/conversation/MessageClassifier.java#L36-L69)
- [ConversationService.java:228-251](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java#L228-L251)
- [WhatsAppRedisStatePublisher.java:223-241](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java#L223-L241)
- [chat_worker.py:193-274](file://ai-service/app/chat_worker.py#L193-L274)

**Section sources**
- [EvolutionWebhookController.java:30-69](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L30-L69)
- [MessageProcessingService.java:68-251](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L68-L251)
- [LiveChatDebouncer.java:94-176](file://api-gateway/src/main/java/com/smarttijara/webhook/LiveChatDebouncer.java#L94-L176)
- [chat_worker.py:193-274](file://ai-service/app/chat_worker.py#L193-L274)

## Core Components
- EvolutionWebhookController: Exposes the webhook endpoint, sanitizes payloads, validates credentials, and delegates to MessageProcessingService.
- MessageProcessingService: Orchestrates parsing, filtering, classification, metadata enrichment, and stream publishing. Also handles WhatsApp connection and QR code events.
- MessageClassifier: Classifies incoming messages into conversation statuses (e.g., requires attention, hot lead, AI handling).
- MediaKeyDeserializer: Normalizes media keys from various Evolution webhook shapes into a canonical string representation.
- LiveChatDebouncer: Sliding-window debouncing for internal chat messages to batch and optimize AI inference.
- ConversationService: Records merchant replies and human agent replies, updates conversation state and priority.
- WhatsAppRedisStatePublisher: Publishes connection and QR state changes to Redis channels and caches.

**Section sources**
- [EvolutionWebhookController.java:30-69](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L30-L69)
- [MessageProcessingService.java:68-251](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L68-L251)
- [MessageClassifier.java:36-69](file://api-gateway/src/main/java/com/smarttijara/conversation/MessageClassifier.java#L36-L69)
- [MediaKeyDeserializer.java:18-41](file://api-gateway/src/main/java/com/smarttijara/webhook/MediaKeyDeserializer.java#L18-L41)
- [LiveChatDebouncer.java:94-176](file://api-gateway/src/main/java/com/smarttijara/webhook/LiveChatDebouncer.java#L94-L176)
- [ConversationService.java:228-251](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java#L228-L251)
- [WhatsAppRedisStatePublisher.java:223-241](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java#L223-L241)

## Architecture Overview
The system uses asynchronous streaming via Redis Streams. The api-gateway transforms and enriches messages, then publishes them to the chat:events stream. The ai-service consumes the stream, buffers and debounces messages, runs AI inference, and records replies.

```mermaid
sequenceDiagram
participant Ev as "Evolution Instance"
participant GW as "EvolutionWebhookController"
participant MPS as "MessageProcessingService"
participant CL as "MessageClassifier"
participant CS as "ConversationService"
participant RS as "Redis Streams"
participant AS as "ai-service Chat Worker"
Ev->>GW : "POST /api/chat/webhook/{sellerId}"
GW->>MPS : "processIncomingMessage(sellerId, payload, rawNode)"
MPS->>MPS : "Parse, filter, extract media/text"
MPS->>CL : "classify(messageTextForClassification)"
CL-->>MPS : "status"
MPS->>RS : "XADD chat : events {fields}"
RS-->>AS : "XREADGROUP chat : events chat-group"
AS->>CS : "recordAiReply(...) or recordMerchantReply(...)"
CS-->>AS : "Conversation updated"
```

**Diagram sources**
- [EvolutionWebhookController.java:30-69](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L30-L69)
- [MessageProcessingService.java:160-242](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L160-L242)
- [MessageClassifier.java:36-69](file://api-gateway/src/main/java/com/smarttijara/conversation/MessageClassifier.java#L36-L69)
- [ConversationService.java:228-251](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java#L228-L251)
- [chat_worker.py:193-274](file://ai-service/app/chat_worker.py#L193-L274)

## Detailed Component Analysis

### Webhook Reception and Validation
- Endpoint: POST /api/chat/webhook/{sellerId}
- Payload sanitization removes problematic undefined values.
- Credentials are validated against configured headers, query parameters, or JWT claims.
- On successful validation, the raw JSON and parsed payload are passed to the processing service.

```mermaid
sequenceDiagram
participant Client as "Evolution Instance"
participant Ctrl as "EvolutionWebhookController"
participant Val as "Credential Validator"
participant Proc as "MessageProcessingService"
Client->>Ctrl : "POST /api/chat/webhook/{sellerId}"
Ctrl->>Ctrl : "Sanitize raw body"
Ctrl->>Ctrl : "Parse JSON to EvolutionWebhookPayload"
Ctrl->>Val : "validate(request, payload)"
alt "Valid"
Ctrl->>Proc : "processIncomingMessage(sellerId, payload, rawNode)"
Proc-->>Ctrl : "200 OK"
else "Invalid"
Ctrl-->>Client : "401 Unauthorized"
end
```

**Diagram sources**
- [EvolutionWebhookController.java:30-69](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L30-L69)
- [EvolutionWebhookCredentialValidatorTest.java:97-119](file://api-gateway/src/test/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidatorTest.java#L97-L119)

**Section sources**
- [EvolutionWebhookController.java:30-69](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L30-L69)
- [EvolutionWebhookCredentialValidatorTest.java:97-119](file://api-gateway/src/test/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidatorTest.java#L97-L119)

### Message Parsing, Classification, and Metadata Enrichment
- Filters out group messages and messages without IDs.
- Extracts sender phone number from remoteJid and normalizes it.
- Detects outgoing (fromMe=true) vs incoming messages:
  - Outgoing messages are recorded as merchant replies without publishing to the stream.
  - Incoming messages are enriched with:
    - message type: text, image, or audio
    - lastMessage: text or synthesized label for media
    - mediaKey and mimetype when present
    - seconds for audio
    - conversationStatus and priorityDelta computed by MessageClassifier
- Publishes to Redis stream "chat:events" with structured fields.

```mermaid
flowchart TD
Start(["Receive Webhook"]) --> CheckEvent["Check event type"]
CheckEvent --> |Not "messages.upsert"| EndSkip["Ignore and return"]
CheckEvent --> ParseMsgs["Parse messages list"]
ParseMsgs --> ForEachMsg["For each message"]
ForEachMsg --> ValidateKey["Validate key.remoteJid and key.id"]
ValidateKey --> |Invalid| NextMsg["Next message"]
ValidateKey --> ExtractPhone["Extract and normalize phone"]
ExtractPhone --> CheckProcessed["Check idempotency key"]
CheckProcessed --> |Processed| NextMsg
CheckProcessed --> AcquireLock["Acquire processing lock"]
AcquireLock --> FromMe{"fromMe?"}
FromMe --> |Yes| MerchantReply["Extract text or media label<br/>recordMerchantReply()"]
MerchantReply --> MarkProcessed["Set processed key TTL"]
MarkProcessed --> NextMsg
FromMe --> |No| ExtractMedia["extractMediaMessage()"]
ExtractMedia --> HasMedia{"Has media?"}
HasMedia --> |Yes| EnrichMedia["Set messageType, lastMessage,<br/>mediaKey, mimetype, seconds"]
HasMedia --> |No| ExtractText["extractMessageText()"]
ExtractText --> TextEmpty{"Text empty?"}
TextEmpty --> |Yes| NextMsg
TextEmpty --> |No| EnrichText["Set messageType=text,<br/>messageText, lastMessage"]
EnrichMedia --> Classify["MessageClassifier.classify()"]
EnrichText --> Classify
Classify --> Publish["XADD chat:events"]
Publish --> InvalidateCache["Invalidate dashboard cache"]
InvalidateCache --> MarkProcessed
MarkProcessed --> ReleaseLock["Delete processing lock"]
ReleaseLock --> NextMsg
NextMsg --> End(["Done"])
```

**Diagram sources**
- [MessageProcessingService.java:117-242](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L117-L242)
- [MessageClassifier.java:36-69](file://api-gateway/src/main/java/com/smarttijara/conversation/MessageClassifier.java#L36-L69)

**Section sources**
- [MessageProcessingService.java:117-242](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L117-L242)
- [MessageClassifier.java:36-69](file://api-gateway/src/main/java/com/smarttijara/conversation/MessageClassifier.java#L36-L69)

### Media Handling and Media Key Deserialization
- Media extraction supports direct and wrapped message containers (ephemeral/view-once variants).
- MediaKeyDeserializer normalizes three shapes:
  - Plain string
  - Object wrapper { "mediaKey": "..." }
  - Byte array serialized as { "0": 107, "1": 98, ... } encoded as base64
- Detected media is published with mediaKey, mimetype, and seconds for audio.

```mermaid
flowchart TD
A["MessageContent"] --> B{"Has audioMessage?"}
B --> |Yes| K1["extractMediaKey(parsed)"]
B --> |No| C{"Has imageMessage?"}
C --> |Yes| K2["extractMediaKey(parsed)"]
C --> |No| Fallback["No media"]
K1 --> M1["mimetype(seconds)"]
K2 --> M2["mimetype"]
M1 --> Pub["Publish to stream"]
M2 --> Pub
Fallback --> Next["Continue"]
```

**Diagram sources**
- [MessageProcessingService.java:644-747](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L644-L747)
- [MediaKeyDeserializer.java:18-41](file://api-gateway/src/main/java/com/smarttijara/webhook/MediaKeyDeserializer.java#L18-L41)

**Section sources**
- [MessageProcessingService.java:644-747](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L644-L747)
- [MediaKeyDeserializer.java:18-41](file://api-gateway/src/main/java/com/smarttijara/webhook/MediaKeyDeserializer.java#L18-L41)

### Conversation Routing Logic
- Outgoing messages (fromMe=true) are recorded as merchant replies via ConversationService and not published to the stream.
- Incoming messages are classified and published to chat:events for downstream consumption.
- The ai-service reads the stream, buffers messages per seller and phone, and triggers AI inference when appropriate.

```mermaid
sequenceDiagram
participant MPS as "MessageProcessingService"
participant CS as "ConversationService"
participant RS as "Redis chat : events"
participant AS as "ai-service Chat Worker"
MPS->>CS : "recordMerchantReply(...) for outgoing"
MPS->>RS : "XADD chat : events {fields}"
RS-->>AS : "XREADGROUP chat : events chat-group"
AS->>CS : "recordAiReply(...) after debounced batch"
```

**Diagram sources**
- [MessageProcessingService.java:164-182](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L164-L182)
- [ConversationService.java:228-251](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java#L228-L251)
- [chat_worker.py:193-274](file://ai-service/app/chat_worker.py#L193-L274)

**Section sources**
- [MessageProcessingService.java:164-182](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L164-L182)
- [ConversationService.java:228-251](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java#L228-L251)
- [chat_worker.py:193-274](file://ai-service/app/chat_worker.py#L193-L274)

### Debouncing Mechanisms
- LiveChatDebouncer applies a sliding window with a Lua script to buffer messages and a timer key to enforce flush timing.
- It uses a lock key to prevent concurrent flushes and retries with exponential backoff-like delays.
- After flush, it combines content and submits AI inference asynchronously.

```mermaid
flowchart TD
In(["LogMessageRequest"]) --> Push["RPUSH buffer + PEXPIRE"]
Push --> Touch["SET timer with deadline"]
Touch --> Schedule["Schedule delayed flush"]
Schedule --> Drain["Lua drainDueMessages"]
Drain --> |Retry| Schedule
Drain --> |Flush| Deserialize["Deserialize buffered messages"]
Deserialize --> Combine["Combine content"]
Combine --> Submit["Submit AI inference"]
Submit --> Record["recordAiReply(...)"]
```

**Diagram sources**
- [LiveChatDebouncer.java:94-176](file://api-gateway/src/main/java/com/smarttijara/webhook/LiveChatDebouncer.java#L94-L176)

**Section sources**
- [LiveChatDebouncer.java:94-176](file://api-gateway/src/main/java/com/smarttijara/webhook/LiveChatDebouncer.java#L94-L176)

### Practical Examples
- Text message transformation: A text message is extracted, classified, and published with fields including messageText, messageType=text, conversationStatus, and priorityDelta.
- Media attachment processing: An audio message with seconds and mimetype is detected, mediaKey is normalized, and seconds are included in the stream payload.
- Conversation association: Outgoing merchant replies are associated with the customer phone and conversation, updating status and priority.

**Section sources**
- [MessageProcessingServiceTest.java:136-195](file://api-gateway/src/test/java/com/smarttijara/webhook/MessageProcessingServiceTest.java#L136-L195)
- [MessageProcessingServiceTest.java:197-259](file://api-gateway/src/test/java/com/smarttijara/webhook/MessageProcessingServiceTest.java#L197-L259)
- [MessageProcessingServiceTest.java:261-317](file://api-gateway/src/test/java/com/smarttijara/webhook/MessageProcessingServiceTest.java#L261-L317)
- [MessageProcessingServiceTest.java:319-386](file://api-gateway/src/test/java/com/smarttijara/webhook/MessageProcessingServiceTest.java#L319-L386)
- [MessageProcessingServiceTest.java:388-470](file://api-gateway/src/test/java/com/smarttijara/webhook/MessageProcessingServiceTest.java#L388-L470)

## Dependency Analysis
- api-gateway depends on:
  - Jackson for JSON parsing and MediaKeyDeserializer customization
  - Spring Redis for idempotency keys, stream publishing, and value operations
  - ConversationService for conversation state updates
  - MessageClassifier for intent classification
  - WhatsAppRedisStatePublisher for connection and QR state
- ai-service depends on:
  - Redis Streams for consuming chat:events
  - AiServiceClient for inference
  - ConversationService for recording replies

```mermaid
graph LR
P["EvolutionWebhookPayload"] --> MPS["MessageProcessingService"]
K["MediaKeyDeserializer"] --> P
MPS --> CL["MessageClassifier"]
MPS --> CS["ConversationService"]
MPS --> W["WhatsAppRedisStatePublisher"]
MPS --> RS["Redis chat:events"]
RS --> WKR["ai-service Chat Worker"]
WKR --> CS
```

**Diagram sources**
- [EvolutionWebhookPayload.java:14-108](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookPayload.java#L14-L108)
- [MediaKeyDeserializer.java:18-41](file://api-gateway/src/main/java/com/smarttijara/webhook/MediaKeyDeserializer.java#L18-L41)
- [MessageProcessingService.java:68-251](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L68-L251)
- [MessageClassifier.java:36-69](file://api-gateway/src/main/java/com/smarttijara/conversation/MessageClassifier.java#L36-L69)
- [ConversationService.java:228-251](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java#L228-L251)
- [WhatsAppRedisStatePublisher.java:223-241](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java#L223-L241)
- [chat_worker.py:193-274](file://ai-service/app/chat_worker.py#L193-L274)

**Section sources**
- [EvolutionWebhookPayload.java:14-108](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookPayload.java#L14-L108)
- [MessageProcessingService.java:68-251](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L68-L251)
- [chat_worker.py:193-274](file://ai-service/app/chat_worker.py#L193-L274)

## Performance Considerations
- Idempotency: A Redis key with TTL prevents reprocessing the same message ID.
- Processing lock: A short-lived lock avoids concurrent processing of the same message.
- Stream publishing: Using Redis Streams enables decoupled, asynchronous processing and horizontal scaling.
- Debouncing: LiveChatDebouncer reduces redundant AI calls by batching and flushing after a sliding window.
- Media normalization: MediaKeyDeserializer avoids downstream conversion overhead by normalizing early.
- Logging: Masked logging and selective debug logs reduce overhead and protect sensitive data.

[No sources needed since this section provides general guidance]

## Troubleshooting Guide
- Malformed payloads: The controller catches parsing errors and returns success to avoid retry storms; inspect logs for the sanitized error message.
- Credential rejection: If Authorization or API key headers are missing or invalid, the controller returns 401; verify webhook secret and JWT claims.
- Empty or invalid messages: Messages without IDs or text are skipped; ensure Evolution sends complete payloads.
- Stream publish failures: Processing continues and releases locks; verify Redis connectivity and stream configuration.
- WhatsApp QR code handling: If QR code is already ready, it is ignored; otherwise, it is stored and an alert may be sent.
- Throughput monitoring: Use Redis pending counts and stream length to track backlog; see CI test harness for stream lifecycle verification.

**Section sources**
- [EvolutionWebhookController.java:71-76](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L71-L76)
- [MessageProcessingService.java:243-246](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L243-L246)
- [MessageProcessingServiceTest.java:171-195](file://api-gateway/src/test/java/com/smarttijara/webhook/MessageProcessingServiceTest.java#L171-L195)
- [ci_full_test.sh:230-253](file://ci_full_test.sh#L230-L253)

## Conclusion
The message processing pipeline integrates webhook ingestion, robust parsing, media normalization, intelligent classification, and asynchronous routing to downstream consumers. Idempotency, processing locks, and debouncing ensure reliability under load, while stream-based architecture enables scalable, observable processing.

[No sources needed since this section summarizes without analyzing specific files]

## Appendices

### API Definitions
- Endpoint: POST /api/chat/webhook/{sellerId}
- Headers: Accepts API key via header or query, and/or Bearer JWT signed with webhook secret.
- Request body: Evolution webhook payload JSON; sanitized to remove undefined values.
- Response: 200 OK on accepted and processed webhook; 401 Unauthorized on invalid credentials.

**Section sources**
- [EvolutionWebhookController.java:30-69](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L30-L69)
- [EvolutionWebhookCredentialValidatorTest.java:97-119](file://api-gateway/src/test/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidatorTest.java#L97-L119)

### Stream Fields Published to chat:events
- messageId: Unique identifier from webhook key.id
- sellerId: UUID of the seller
- senderPhone: Normalized customer phone
- remoteJid: Evolution remoteJid
- customerName: Push name if present
- messageType: text, image, or audio
- messageText: Present for text messages
- lastMessage: Text or media label for classification
- mediaKey: Present for media messages
- mimetype: Detected or defaulted MIME type
- seconds: Present for audio messages
- messageJson: Raw message JSON matched by messageId
- conversationStatus: Classified status
- priorityDelta: Priority delta derived from status

**Section sources**
- [MessageProcessingService.java:186-236](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L186-L236)