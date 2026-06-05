# Server-Sent Events (SSE) Architecture

<cite>
**Referenced Files in This Document**
- [ConversationSseBroker.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java)
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)
- [ConversationStreamConstants.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationStreamConstants.java)
- [ConversationService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java)
- [useConversationStream.ts](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts)
- [api.ts](file://web-widget/lib/api.ts)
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
This document explains the Server-Sent Events (SSE) architecture used to deliver real-time conversation updates to clients. It covers the SSE broker design pattern, SseEmitter lifecycle management, connection pooling via Redis Streams and Pub/Sub, event broadcasting, heartbeat and timeout handling, Last-Event-ID replay, authentication integration, and client-side consumption patterns. It also includes performance and scalability guidance for high-concurrency scenarios.

## Project Structure
The SSE implementation spans backend and frontend modules:
- Backend Java module (Spring MVC/SSE + Redis):
  - Controller exposes the SSE endpoint
  - Broker manages SseEmitters, Redis Pub/Sub listeners, heartbeat, and replay
  - Service publishes conversation and message events to Redis streams and channels
- Frontend React module (EventSource client):
  - Consumes SSE stream, handles connection states, and parses events

```mermaid
graph TB
subgraph "Backend"
C["ConversationSseController<br/>GET /api/conversations/stream"]
B["ConversationSseBroker<br/>SSE broker + Redis"]
S["ConversationService<br/>publish to Redis"]
RDS["Redis Streams/Pub/Sub"]
end
subgraph "Frontend"
ES["EventSource Client<br/>useConversationStream.ts"]
UI["React Dashboard UI"]
end
ES --> |HTTP GET| C
C --> |register| B
S --> |XADD + PUBLISH| RDS
RDS --> |Pub/Sub| B
B --> |SseEmitter.send| ES
ES --> UI
```

**Diagram sources**
- [ConversationSseController.java:24-33](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java#L24-L33)
- [ConversationSseBroker.java:47-68](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L47-L68)
- [ConversationService.java:690-714](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java#L690-L714)

**Section sources**
- [ConversationSseController.java:17-41](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java#L17-L41)
- [ConversationSseBroker.java:29-211](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L29-L211)
- [ConversationStreamConstants.java:3-10](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationStreamConstants.java#L3-L10)
- [ConversationService.java:690-714](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java#L690-L714)
- [useConversationStream.ts:14-59](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts#L14-L59)
- [api.ts:351-358](file://web-widget/lib/api.ts#L351-L358)

## Core Components
- SSE Controller: Validates authentication, extracts Last-Event-ID, and delegates registration to the broker.
- SSE Broker: Manages SseEmitter instances per seller, subscribes to Redis Pub/Sub, replays missed events from Redis Streams, sends heartbeat events, and cleans up on completion/timeout.
- Stream Constants: Defines Redis channel and stream key prefixes.
- Event Publisher (Service): Publishes conversation and message events to Redis streams and channels.

**Section sources**
- [ConversationSseController.java:24-40](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java#L24-L40)
- [ConversationSseBroker.java:43-179](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L43-L179)
- [ConversationStreamConstants.java:5-6](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationStreamConstants.java#L5-L6)
- [ConversationService.java:690-714](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java#L690-L714)

## Architecture Overview
The system uses Redis Streams for durable event storage and Pub/Sub for fan-out to connected clients. The broker maintains a list of SseEmitters per seller and forwards events to all registered emitters. Heartbeat pings keep connections alive, and Last-Event-ID enables event replay for disconnected clients.

```mermaid
sequenceDiagram
participant Client as "EventSource Client"
participant Controller as "ConversationSseController"
participant Broker as "ConversationSseBroker"
participant Redis as "Redis Streams/Pub/Sub"
participant Service as "ConversationService"
Client->>Controller : GET /api/conversations/stream<br/>with Last-Event-ID
Controller->>Broker : register(sellerId, lastEventId)
Broker->>Broker : create SseEmitter(timeout)
Broker->>Client : send "connected" event
alt lastEventId present
Broker->>Redis : read stream from lastEventId
Redis-->>Broker : recent records
Broker->>Client : replay events
end
Service->>Redis : XADD conversation/message events
Redis-->>Broker : Pub/Sub notifications
Broker->>Client : forward events (conversation/message)
Broker->>Client : periodic heartbeat
Client-->>Controller : onerror/close -> cleanup
Controller-->>Client : 401 if unauthenticated
```

**Diagram sources**
- [ConversationSseController.java:24-33](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java#L24-L33)
- [ConversationSseBroker.java:47-68](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L47-L68)
- [ConversationSseBroker.java:127-147](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L127-L147)
- [ConversationService.java:690-714](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java#L690-L714)

## Detailed Component Analysis

### SSE Controller Implementation
- Endpoint: GET /api/conversations/stream
- Authentication: Requires an authenticated seller principal; unauthorized requests are rejected.
- Last-Event-ID: Accepts either a header or query parameter; broker uses whichever is provided.
- Delegation: Creates and returns an SseEmitter via the broker.

```mermaid
flowchart TD
Start(["/api/conversations/stream"]) --> Auth["Extract AuthenticatedSeller"]
Auth --> HasAuth{"Has sellerId?"}
HasAuth --> |No| Unauthorized["401 Unauthorized"]
HasAuth --> |Yes| LID["Resolve Last-Event-ID<br/>header or param"]
LID --> Register["broker.register(sellerId, lastEventId)"]
Register --> Emit["Return SseEmitter"]
```

**Diagram sources**
- [ConversationSseController.java:24-40](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java#L24-L40)

**Section sources**
- [ConversationSseController.java:24-40](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java#L24-L40)

### SSE Broker Design Pattern
Responsibilities:
- SseEmitter lifecycle: creation, completion, timeout, error callbacks trigger cleanup.
- Connection pooling: one Redis Pub/Sub listener per seller; shared across all emitters for that seller.
- Event broadcasting: forwards events to all emitters for a given seller.
- Replay: reads recent stream entries after Last-Event-ID and sends them to the emitter.
- Heartbeat: periodically sends heartbeat events to keep connections alive.
- Serialization: expects JSON payloads under "payload" or "data" keys.

```mermaid
classDiagram
class ConversationSseBroker {
-StringRedisTemplate redisTemplate
-RedisMessageListenerContainer listenerContainer
-ObjectMapper objectMapper
-ConcurrentHashMap~UUID, CopyOnWriteArrayList~SseEmitter~~ emittersBySeller
-ConcurrentHashMap~UUID, MessageListener~ activeListeners
+register(sellerId)
+register(sellerId, lastEventId)
-addEmitter(sellerId, emitter)
-remove(sellerId, emitter)
-send(sellerId, eventName, payload, recordId)
-sendToEmitter(...)
-replayMissed(sellerId, lastEventId, emitter)
-handleMessage(sellerId, message)
+heartbeat()
}
```

**Diagram sources**
- [ConversationSseBroker.java:37-41](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L37-L41)
- [ConversationSseBroker.java:43-179](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L43-L179)

**Section sources**
- [ConversationSseBroker.java:34-35](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L34-L35)
- [ConversationSseBroker.java:47-68](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L47-L68)
- [ConversationSseBroker.java:70-75](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L70-L75)
- [ConversationSseBroker.java:81-90](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L81-L90)
- [ConversationSseBroker.java:92-102](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L92-L102)
- [ConversationSseBroker.java:127-147](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L127-L147)
- [ConversationSseBroker.java:150-164](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L150-L164)
- [ConversationSseBroker.java:166-179](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L166-L179)

### Event Publishing Pipeline
- Conversation updates: serialized summary is written to Redis stream and published to Pub/Sub channel.
- Message events: serialized message payload is written to Redis stream and published to Pub/Sub channel.
- Stream trimming: keeps stream length bounded.

```mermaid
sequenceDiagram
participant Service as "ConversationService"
participant Redis as "Redis"
participant Broker as "ConversationSseBroker"
participant Client as "EventSource Client"
Service->>Redis : XADD "stream : inbox : {sellerId}" {event, data, payload}
Service->>Redis : PUBLISH "inbox : pub : {sellerId}" {event, data, payload}
Redis-->>Broker : Pub/Sub message
Broker->>Client : SseEmitter.send(event)
```

**Diagram sources**
- [ConversationService.java:690-714](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java#L690-L714)
- [ConversationSseBroker.java:108-125](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L108-L125)

**Section sources**
- [ConversationService.java:690-714](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java#L690-L714)
- [ConversationStreamConstants.java:5-6](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationStreamConstants.java#L5-L6)

### Client-Side Consumption Patterns
- Uses EventSource to connect to the SSE endpoint.
- Handles "connected" and "heartbeat" events to mark live state.
- Parses "conversation" and "message" events and invokes provided handlers.
- Closes the connection on unmount and reflects offline state on errors.

```mermaid
flowchart TD
Init["Initialize EventSource"] --> Connected["on 'connected' -> live"]
Init --> Heartbeat["on 'heartbeat' -> live"]
Init --> Conversation["on 'conversation' -> parse JSON -> onConversation"]
Init --> Message["on 'message' -> parse JSON -> onMessage"]
Init --> Offline["onerror -> offline"]
Connected --> Running["Running"]
Heartbeat --> Running
Conversation --> Running
Message --> Running
Offline --> Cleanup["close() on unmount"]
```

**Diagram sources**
- [useConversationStream.ts:24-55](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts#L24-L55)

**Section sources**
- [useConversationStream.ts:14-59](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts#L14-L59)
- [api.ts:351-358](file://web-widget/lib/api.ts#L351-L358)

## Dependency Analysis
- Controller depends on the broker for SSE lifecycle management.
- Broker depends on Redis for durable storage and pub/sub fan-out.
- Service publishes to Redis streams and channels; broker consumes via Pub/Sub.
- Client depends on the controller endpoint and browser EventSource API.

```mermaid
graph LR
Controller["ConversationSseController"] --> Broker["ConversationSseBroker"]
Broker --> Redis["Redis Streams/Pub/Sub"]
Service["ConversationService"] --> Redis
Client["useConversationStream.ts"] --> Controller
```

**Diagram sources**
- [ConversationSseController.java:22-33](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java#L22-L33)
- [ConversationSseBroker.java:37-41](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L37-L41)
- [ConversationService.java:690-714](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java#L690-L714)
- [useConversationStream.ts:24](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts#L24)

**Section sources**
- [ConversationSseController.java:22-33](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java#L22-L33)
- [ConversationSseBroker.java:37-41](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L37-L41)
- [ConversationService.java:690-714](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java#L690-L714)
- [useConversationStream.ts:24](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts#L24)

## Performance Considerations
- Concurrency model:
  - One Redis Pub/Sub listener per seller; multiple SseEmitters share the listener.
  - CopyOnWriteArrayList ensures safe iteration during concurrent writes.
- Memory management:
  - Emitters stored per seller; cleanup removes listener and clears emitters when empty.
  - Stream trimming prevents unbounded growth.
- Timeouts and heartbeats:
  - SSE timeout configured at registration; reconnect time set per event.
  - Periodic heartbeat ensures liveness and detects stale connections.
- Backpressure and replay:
  - Replay reads a bounded count from Redis Stream; avoid replay storms by limiting counts and ensuring Last-Event-ID correctness.
- Serialization:
  - Expect JSON payloads under "payload" or "data"; ensure publishers emit compact JSON to reduce bandwidth.

[No sources needed since this section provides general guidance]

## Troubleshooting Guide
Common issues and resolutions:
- Unauthorized access:
  - Ensure the client includes a valid bearer token; the controller rejects missing seller IDs.
- Connection drops:
  - Verify heartbeat is received; check network stability and timeouts.
- Missing events after reconnect:
  - Ensure Last-Event-ID is preserved and passed as header or query parameter.
- Excessive memory usage:
  - Confirm cleanup occurs on completion/timeout; verify no lingering emitters.
- Stream backlog:
  - Monitor stream length and adjust trimming policy.

**Section sources**
- [ConversationSseController.java:35-40](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java#L35-L40)
- [ConversationSseBroker.java:51-53](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L51-L53)
- [ConversationSseBroker.java:127-147](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L127-L147)
- [ConversationService.java:702-706](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java#L702-L706)

## Conclusion
The SSE architecture leverages Redis Streams and Pub/Sub to provide scalable, durable, and low-latency real-time updates. The broker encapsulates lifecycle management, replay, and broadcasting, while the controller integrates authentication and Last-Event-ID handling. The client consumes events via EventSource with robust state handling. Proper configuration of timeouts, heartbeats, and stream trimming ensures reliability and performance at scale.

[No sources needed since this section summarizes without analyzing specific files]

## Appendices

### SSE Event Types and Payloads
- Event: conversation
  - Purpose: notifies conversation summary updates
  - Payload: JSON object representing a conversation summary
- Event: message
  - Purpose: notifies new or updated message within a conversation
  - Payload: JSON object containing conversationId and message details
- Internal events:
  - connected: handshake acknowledgment sent immediately upon registration
  - heartbeat: periodic ping to keep connection alive

**Section sources**
- [ConversationSseBroker.java:56-59](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L56-L59)
- [ConversationSseBroker.java:71-74](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L71-L74)
- [ConversationService.java:696-699](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java#L696-L699)
- [ConversationService.java:1296-1299](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java#L1296-L1299)

### Client-Side Best Practices
- Preserve Last-Event-ID across reloads to enable seamless replay.
- Implement exponential backoff for reconnection attempts on offline state.
- Validate and sanitize incoming JSON payloads before rendering.
- Close EventSource on component unmount to prevent leaks.

**Section sources**
- [useConversationStream.ts:24-55](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts#L24-L55)
- [api.ts:351-358](file://web-widget/lib/api.ts#L351-L358)