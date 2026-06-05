# Real-Time Communication

<cite>
**Referenced Files in This Document**
- [ConversationSseBroker.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java)
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)
- [ConversationStreamConstants.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationStreamConstants.java)
- [LiveChatDebouncer.java](file://api-gateway/src/main/java/com/smarttijara/webhook/LiveChatDebouncer.java)
- [useConversationStream.ts](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts)
- [chat_worker.py](file://ai-service/app/chat_worker.py)
- [worker.py](file://ai-service/app/worker.py)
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
This document explains the real-time communication system built around Server-Sent Events (SSE) and Redis streams. It covers the SSE broker implementation, WebSocket/SSE endpoint handling, Redis stream-based message queuing, and the streaming patterns for real-time chat updates, customer status changes, and WhatsApp event notifications. It also documents live chat debouncing, message broadcasting, connection management, stream configuration, consumer groups, message serialization, error recovery, client-side integration, and performance/scalability considerations.

## Project Structure
The real-time stack spans three layers:
- Backend API gateway exposes an SSE endpoint and manages SSE connections and Redis Pub/Sub bridging.
- AI service consumes Redis streams asynchronously, applies debouncing/batching, and publishes normalized events back to Redis.
- Frontend widget subscribes via SSE to receive live updates.

```mermaid
graph TB
subgraph "Frontend Widget"
FE["React Hook<br/>useConversationStream.ts"]
end
subgraph "API Gateway"
SSECtrl["SSE Controller<br/>ConversationSseController.java"]
SSEBroker["SSE Broker<br/>ConversationSseBroker.java"]
Cst["Stream Constants<br/>ConversationStreamConstants.java"]
end
subgraph "AI Service"
CW["Chat Worker<br/>chat_worker.py"]
W["Generic Worker<br/>worker.py"]
end
subgraph "Redis"
RS["Streams<br/>chat:events, seller-specific streams"]
PS["Pub/Sub Channels<br/>per seller"]
end
FE --> |"SSE Subscribe"| SSECtrl
SSECtrl --> SSEBroker
SSEBroker --> |"Publish to"| PS
PS --> |"Subscribe"| SSEBroker
SSEBroker --> |"Send SSE"| FE
CW --> |"XREAD/XACK"| RS
CW --> |"Publish to"| PS
W --> |"DLQ/requeue"| RS
```

**Diagram sources**
- [ConversationSseController.java:24-33](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java#L24-L33)
- [ConversationSseBroker.java:43-63](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L43-L63)
- [ConversationStreamConstants.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationStreamConstants.java)
- [useConversationStream.ts:24-55](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts#L24-L55)
- [chat_worker.py:273-303](file://ai-service/app/chat_worker.py#L273-L303)
- [worker.py:255-289](file://ai-service/app/worker.py#L255-L289)

**Section sources**
- [ConversationSseController.java:24-33](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java#L24-L33)
- [ConversationSseBroker.java:43-63](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L43-L63)
- [useConversationStream.ts:24-55](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts#L24-L55)
- [chat_worker.py:273-303](file://ai-service/app/chat_worker.py#L273-L303)
- [worker.py:255-289](file://ai-service/app/worker.py#L255-L289)

## Core Components
- SSE Controller: Exposes the SSE endpoint, authenticates sellers, and delegates registration to the broker.
- SSE Broker: Manages SseEmitter instances per seller, handles connection lifecycle, replays missed events, and bridges Redis Pub/Sub to SSE.
- Stream Constants: Defines Redis stream keys and channel prefixes per seller.
- Live Chat Debouncer: Applies windowed batching/debouncing for incoming messages before aggregation.
- Frontend Hook: Subscribes to SSE, tracks connection state, parses events, and invokes handlers.

**Section sources**
- [ConversationSseController.java:24-33](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java#L24-L33)
- [ConversationSseBroker.java:43-63](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L43-L63)
- [ConversationStreamConstants.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationStreamConstants.java)
- [LiveChatDebouncer.java](file://api-gateway/src/main/java/com/smarttijara/webhook/LiveChatDebouncer.java)
- [useConversationStream.ts:24-55](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts#L24-L55)

## Architecture Overview
The system uses Redis Streams for asynchronous ingestion and Pub/Sub for real-time fan-out to connected clients. The AI service reads from streams, applies debouncing/batching, and publishes normalized events. The API gateway’s SSE broker forwards these events to subscribed clients.

```mermaid
sequenceDiagram
participant FE as "Frontend Widget"
participant Ctrl as "SSE Controller"
participant Broker as "SSE Broker"
participant Redis as "Redis Streams/Pub/Sub"
FE->>Ctrl : "GET /api/conversations/stream"
Ctrl->>Broker : "register(sellerId, lastEventId)"
Broker->>FE : "connected event"
Note over FE,Broker : "Connection established"
Redis-->>Broker : "Pub/Sub message for seller"
Broker->>FE : "conversation/message event"
FE-->>Ctrl : "Heartbeat/missed replay handled by Last-Event-ID"
```

**Diagram sources**
- [ConversationSseController.java:24-33](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java#L24-L33)
- [ConversationSseBroker.java:43-63](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L43-L63)
- [useConversationStream.ts:24-55](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts#L24-L55)

## Detailed Component Analysis

### SSE Broker Implementation
The broker maintains per-seller SseEmitter lists and registers/unregisters listeners dynamically. It supports:
- Connection lifecycle: onCompletion/onTimeout/onError triggers cleanup.
- Replay: Uses Last-Event-ID to replay missed events.
- Fan-out: Bridges Redis Pub/Sub channels to SSE emitters.
- Payload normalization: Extracts payload from either payload or data fields.

```mermaid
classDiagram
class ConversationSseBroker {
+register(sellerId)
+register(sellerId, lastEventId)
-addEmitter(sellerId, emitter)
-remove(sellerId, emitter)
-replayMissed(sellerId, lastEventId, emitter)
-pubSubChannel(sellerId)
-streamKey(sellerId)
}
class ConversationSseController {
+stream(authenticatedSeller, lastEventIdHeader, lastEventIdParam)
}
ConversationSseController --> ConversationSseBroker : "delegates registration"
```

**Diagram sources**
- [ConversationSseBroker.java:43-63](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L43-L63)
- [ConversationSseController.java:24-33](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java#L24-L33)

**Section sources**
- [ConversationSseBroker.java:43-63](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L43-L63)
- [ConversationSseBroker.java:166-179](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L166-L179)
- [ConversationSseBroker.java:181-202](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L181-L202)
- [ConversationSseBroker.java:204-211](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L204-L211)

### SSE Endpoint Handling
The controller validates seller identity and delegates to the broker. It accepts Last-Event-ID via header or query param to support replay.

```mermaid
sequenceDiagram
participant FE as "Frontend Widget"
participant Ctrl as "ConversationSseController"
participant Broker as "ConversationSseBroker"
FE->>Ctrl : "GET /api/conversations/stream<br/>Last-Event-ID : ..."
Ctrl->>Ctrl : "requireSellerId()"
Ctrl->>Broker : "register(sellerId, lastEventId)"
Broker-->>Ctrl : "SseEmitter"
Ctrl-->>FE : "SseEmitter"
```

**Diagram sources**
- [ConversationSseController.java:24-33](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java#L24-L33)
- [ConversationSseController.java:35-40](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java#L35-L40)

**Section sources**
- [ConversationSseController.java:24-33](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java#L24-L33)
- [ConversationSseController.java:35-40](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java#L35-L40)

### Redis Stream-Based Message Queuing
The AI service consumes from Redis streams, applies debouncing/batching, and publishes normalized events back to Redis for SSE fan-out. It includes robust error recovery with dead-letter queues and exponential backoff.

```mermaid
flowchart TD
Start(["Message arrives at Redis Stream"]) --> Dedup["Lua buffer add<br/>with dedup and TTL"]
Dedup --> IsDuplicate{"Duplicate?"}
IsDuplicate --> |Yes| XACK["XACK immediately"] --> End
IsDuplicate --> |No| Buffer["Add to buffer"]
Buffer --> BatchReady{"Batch ready?"}
BatchReady --> |No| Wait["Wait for debounce window"]
BatchReady --> |Yes| Process["Run locked pipeline"]
Process --> Publish["Publish normalized event to Pub/Sub"]
Publish --> XACK["XACK processed entries"]
XACK --> End(["Done"])
%% Error handling
Dedup --> |Redis error| Fallback["Fallback to single message<br/>and locked pipeline"]
Fallback --> XACK
```

**Diagram sources**
- [chat_worker.py:273-303](file://ai-service/app/chat_worker.py#L273-L303)
- [worker.py:255-289](file://ai-service/app/worker.py#L255-L289)

**Section sources**
- [chat_worker.py:273-303](file://ai-service/app/chat_worker.py#L273-L303)
- [worker.py:255-289](file://ai-service/app/worker.py#L255-L289)

### Live Chat Debouncing and Batching
The debouncer aggregates recent messages within a configurable window to reduce SSE churn. The AI service uses Lua scripts to atomically buffer messages, deduplicate, and enforce TTLs. On Redis errors, it falls back to single-message processing while preserving ordering via a locked pipeline.

```mermaid
flowchart TD
A["Incoming message"] --> B["Compute buffer key and timer key"]
B --> C["LUA_BUFFER_ADD:<br/>push to buffer,<br/>set dedup guard,<br/>return length or -1"]
C --> D{"Length == -1?"}
D --> |Yes| E["Duplicate detected<br/>XACK and return"]
D --> |No| F["Continue buffering"]
F --> G{"Window elapsed?"}
G --> |No| H["Wait for next tick"]
G --> |Yes| I["Flush batch to pipeline"]
I --> J["Publish aggregated event"]
J --> K["XACK processed entries"]
```

**Diagram sources**
- [chat_worker.py:273-303](file://ai-service/app/chat_worker.py#L273-L303)

**Section sources**
- [chat_worker.py:273-303](file://ai-service/app/chat_worker.py#L273-L303)

### Message Broadcasting and Connection Management
The SSE broker maintains a map of emitters per seller and removes listeners when emitters disconnect. It sends a connected event upon registration and supports replay via Last-Event-ID. The frontend hook listens for heartbeat and conversation/message events, normalizes data, and updates UI state.

```mermaid
sequenceDiagram
participant FE as "Frontend Hook"
participant Broker as "SSE Broker"
participant Redis as "Redis Pub/Sub"
FE->>Broker : "new EventSource(url)"
Broker-->>FE : "connected event"
FE->>FE : "track state : connecting/live/offline"
Redis-->>Broker : "conversation/message"
Broker-->>FE : "conversation/message event"
FE->>FE : "parse JSON, normalize, invoke handlers"
FE-->>FE : "onerror -> offline"
```

**Diagram sources**
- [useConversationStream.ts:24-55](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts#L24-L55)
- [ConversationSseBroker.java:43-63](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L43-L63)

**Section sources**
- [useConversationStream.ts:24-55](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts#L24-L55)
- [ConversationSseBroker.java:43-63](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L43-L63)

### Stream Configuration and Consumer Groups
The system relies on Redis Streams and consumer groups for reliable delivery. Tests demonstrate stream creation, group creation, and pending message checks to validate end-to-end processing.

```mermaid
flowchart TD
Init["Initialize Redis"] --> CreateStream["XADD chat:events with fields"]
CreateStream --> CreateGroup["XGROUP CREATE chat:events chat-group 0 MKSTREAM"]
CreateGroup --> Pending["XPENDING chat:events chat-group"]
Pending --> Ack["XACK chat:events chat-group msg_id"]
```

**Diagram sources**
- [ci_full_test.sh:235-253](file://ci_full_test.sh#L235-L253)

**Section sources**
- [ci_full_test.sh:235-253](file://ci_full_test.sh#L235-L253)

### Serialization and Payload Handling
The broker extracts payloads from either payload or data fields and serializes them as JSON for SSE. The frontend hook expects structured JSON and normalizes conversation summaries.

```mermaid
flowchart TD
In["Raw event map/object"] --> Pick["Pick payload/data field"]
Pick --> Text["Convert to string"]
Text --> Send["Emit SSE event with JSON data"]
```

**Diagram sources**
- [ConversationSseBroker.java:181-202](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L181-L202)

**Section sources**
- [ConversationSseBroker.java:181-202](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L181-L202)
- [useConversationStream.ts:31-38](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts#L31-L38)

## Dependency Analysis
- Controller depends on the broker for SSE registration.
- Broker depends on Redis template and listener container for Pub/Sub bridging.
- AI service depends on Redis streams for ingestion and Pub/Sub for fan-out.
- Frontend depends on SSE endpoint and JSON parsing utilities.

```mermaid
graph LR
FE["useConversationStream.ts"] --> CTRL["ConversationSseController.java"]
CTRL --> BROKER["ConversationSseBroker.java"]
BROKER --> REDIS["Redis Streams/Pub/Sub"]
AI["chat_worker.py"] --> REDIS
AI --> BROKER
```

**Diagram sources**
- [ConversationSseController.java:24-33](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java#L24-L33)
- [ConversationSseBroker.java:43-63](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L43-L63)
- [useConversationStream.ts:24-55](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts#L24-L55)
- [chat_worker.py:273-303](file://ai-service/app/chat_worker.py#L273-L303)

**Section sources**
- [ConversationSseController.java:24-33](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java#L24-L33)
- [ConversationSseBroker.java:43-63](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L43-L63)
- [useConversationStream.ts:24-55](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts#L24-L55)
- [chat_worker.py:273-303](file://ai-service/app/chat_worker.py#L273-L303)

## Performance Considerations
- Debounce window tuning: Adjust the window to balance latency vs. throughput. Longer windows reduce SSE events but increase perceived latency.
- Batch sizing: Increase batch size cautiously to avoid oversized payloads; ensure downstream processing remains responsive.
- Connection lifecycle: Use appropriate timeouts and reconnect intervals to minimize stale connections.
- Redis resource limits: Configure stream max-len and approximate trimming to cap memory usage.
- Backpressure: Use consumer groups and XACK semantics to prevent unbounded backlog.
- Serialization overhead: Keep payloads minimal; avoid redundant fields.
- Frontend throttling: Debounce UI updates to reduce render pressure.

[No sources needed since this section provides general guidance]

## Troubleshooting Guide
- SSE connection drops: Verify Last-Event-ID handling and broker cleanup logic. Check frontend error handling and reconnection state transitions.
- No events received: Confirm Redis Pub/Sub subscription and broker channel mapping. Validate stream key naming and constants.
- Duplicate messages: Inspect dedup guard TTL and Lua buffer logic. Ensure XACK is called after processing.
- Stream backlog: Check XPENDING counts and consumer lag. Verify group creation and XACK behavior.
- Dead-letter queue: Investigate DLQ insertion and requeue delays. Confirm exponential backoff and retry caps.

**Section sources**
- [ConversationSseBroker.java:166-179](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L166-L179)
- [chat_worker.py:273-303](file://ai-service/app/chat_worker.py#L273-L303)
- [worker.py:255-289](file://ai-service/app/worker.py#L255-L289)
- [ci_full_test.sh:235-253](file://ci_full_test.sh#L235-L253)

## Conclusion
The system combines SSE for scalable, long-lived client connections with Redis Streams and Pub/Sub for asynchronous, reliable message processing. The AI service’s debouncing and batching reduce SSE load while ensuring timely delivery. Robust error handling, replay capabilities, and consumer groups provide resilience and observability. Proper configuration and monitoring enable horizontal scaling and predictable performance.

[No sources needed since this section summarizes without analyzing specific files]

## Appendices

### Real-Time Data Flows
- Real-time chat updates: Messages ingested into Redis streams, debounced/batched, published to Pub/Sub, and emitted to SSE clients.
- Customer status changes: Status updates written to streams, normalized, and broadcast to subscribers.
- WhatsApp event notifications: Webhooks published to streams, processed by workers, and forwarded to SSE subscribers.

**Section sources**
- [chat_worker.py:273-303](file://ai-service/app/chat_worker.py#L273-L303)
- [useConversationStream.ts:24-55](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts#L24-L55)

### Client-Side Integration Patterns
- Use the provided hook to subscribe to the SSE stream, track connection state, and handle conversation/message events.
- Normalize and validate incoming payloads before updating UI state.
- Implement retry/backoff strategies on the client for transient failures.

**Section sources**
- [useConversationStream.ts:24-55](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts#L24-L55)

### Scalability and Monitoring
- Horizontal scaling: Run multiple AI service workers and API gateway instances behind a load balancer.
- Connection limits: Tune SSE timeout and reconnect intervals; monitor active emitter counts per seller.
- Monitoring: Track Redis stream length, pending counts, DLQ growth, and SSE connection metrics.

[No sources needed since this section provides general guidance]