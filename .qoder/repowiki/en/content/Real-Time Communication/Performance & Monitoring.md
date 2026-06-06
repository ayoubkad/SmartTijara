# Performance & Monitoring

<cite>
**Referenced Files in This Document**
- [ConversationSseBroker.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java)
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)
- [useConversationStream.ts](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts)
- [AsyncConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/AsyncConfig.java)
- [AsyncExecutorHealthIndicator.java](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java)
- [AsyncProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/AsyncProperties.java)
- [RedisStreamConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/RedisStreamConfig.java)
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [EvolutionApiServiceTest.java](file://api-gateway/src/test/java/com/smarttijara/webhook/EvolutionApiServiceTest.java)
- [chat_worker.py](file://ai-service/app/chat_worker.py)
- [diff.patch](file://diff.patch)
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
This document focuses on real-time communication performance optimization and monitoring in the SmartTijara platform. It explains connection scaling strategies, memory usage optimization, and resource management for high-concurrency scenarios. It also documents monitoring approaches (connection metrics, event throughput, latency), performance tuning parameters (heartbeat intervals, timeouts, buffer management), load balancing and connection pooling patterns, graceful degradation, benchmarking and capacity planning, and logging/alerting strategies for system health.

## Project Structure
The real-time communication stack spans:
- API Gateway (Java/Spring): SSE broker/controller, async executors, Redis-backed event streams, health indicators, and configuration.
- AI Service (Python/ASGI): Chat worker with Redis-based buffering, atomic flushes, and guardian loops.
- Web Widget (TypeScript/React): Client-side EventSource integration for SSE consumption.

```mermaid
graph TB
subgraph "Web Widget"
WUI["React UI<br/>useConversationStream.ts"]
end
subgraph "API Gateway"
CTRL["ConversationSseController.java"]
BROKER["ConversationSseBroker.java"]
CFG_ASYNC["AsyncConfig.java"]
HEALTH["AsyncExecutorHealthIndicator.java"]
REDIS_CFG["RedisStreamConfig.java"]
APP_YML["application.yml"]
end
subgraph "AI Service"
CHAT["chat_worker.py"]
end
WUI --> CTRL
CTRL --> BROKER
BROKER --> REDIS_CFG
BROKER --> CHAT
CHAT --> REDIS_CFG
CFG_ASYNC --> HEALTH
APP_YML --> CFG_ASYNC
```

**Diagram sources**
- [ConversationSseController.java:22-41](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java#L22-L41)
- [ConversationSseBroker.java:34-75](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L34-L75)
- [AsyncConfig.java:27-59](file://api-gateway/src/main/java/com/smarttijara/config/AsyncConfig.java#L27-L59)
- [AsyncExecutorHealthIndicator.java:38-95](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java#L38-L95)
- [RedisStreamConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/RedisStreamConfig.java)
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [chat_worker.py:82-407](file://ai-service/app/chat_worker.py#L82-L407)

**Section sources**
- [ConversationSseController.java:22-41](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java#L22-L41)
- [ConversationSseBroker.java:34-75](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L34-L75)
- [AsyncConfig.java:27-59](file://api-gateway/src/main/java/com/smarttijara/config/AsyncConfig.java#L27-L59)
- [AsyncExecutorHealthIndicator.java:38-95](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java#L38-L95)
- [RedisStreamConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/RedisStreamConfig.java)
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [chat_worker.py:82-407](file://ai-service/app/chat_worker.py#L82-L407)

## Core Components
- SSE Broker and Controller: Manage per-seller SSE emitters, heartbeat, reconnection, and Pub/Sub fan-out.
- Async Executors and Health: Dedicated thread pools for webhook processing with observability and health checks.
- Redis Streams and Pub/Sub: Event persistence and distribution for high-throughput, decoupled messaging.
- AI Chat Worker: Buffered aggregation with atomic flush, lock-based coordination, and guardian loop cleanup.
- Client-Side SSE: React hook consuming server events with reconnect and error handling.

**Section sources**
- [ConversationSseBroker.java:34-75](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L34-L75)
- [ConversationSseController.java:22-41](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java#L22-L41)
- [AsyncConfig.java:27-59](file://api-gateway/src/main/java/com/smarttijara/config/AsyncConfig.java#L27-L59)
- [AsyncExecutorHealthIndicator.java:38-95](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java#L38-L95)
- [chat_worker.py:82-407](file://ai-service/app/chat_worker.py#L82-L407)
- [useConversationStream.ts:14-59](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts#L14-L59)

## Architecture Overview
The system uses Redis Streams and Pub/Sub to decouple producers (AI service) from consumers (API Gateway SSE), enabling horizontal scaling and resilience. The AI service buffers partial events and flushes atomically under locks, while the API Gateway fans out to connected clients with heartbeats and reconnection support.

```mermaid
sequenceDiagram
participant Producer as "AI Service chat_worker.py"
participant Redis as "Redis Streams/Pub/Sub"
participant Broker as "ConversationSseBroker.java"
participant Controller as "ConversationSseController.java"
participant Client as "useConversationStream.ts"
Producer->>Redis : "Publish events to stream/channel"
Controller->>Broker : "register(sellerId, lastEventId)"
Broker->>Redis : "Subscribe to channel/topic"
Redis-->>Broker : "Push messages"
Broker-->>Controller : "Emit events to SseEmitter"
Controller-->>Client : "SSE stream"
Client->>Client : "Heartbeat and reconnect handling"
```

**Diagram sources**
- [chat_worker.py:82-407](file://ai-service/app/chat_worker.py#L82-L407)
- [ConversationSseBroker.java:34-75](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L34-L75)
- [ConversationSseController.java:22-41](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java#L22-L41)
- [useConversationStream.ts:14-59](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts#L14-L59)

## Detailed Component Analysis

### SSE Broker and Heartbeat
- Emitters are created per seller with a fixed timeout and periodic heartbeat emission.
- Reconnection timing and Last-Event-ID replay support missed events.
- Graceful removal on completion/timeout/error ensures resource cleanup.

```mermaid
flowchart TD
Start(["Register seller"]) --> CreateEmitter["Create SseEmitter with timeout"]
CreateEmitter --> OnCompletion["onCompletion/onTimeout/onError"]
OnCompletion --> Cleanup["Remove emitter and unsubscribe if empty"]
CreateEmitter --> SendConnected["Send 'connected' event"]
SendConnected --> Heartbeat["Periodic 'heartbeat' events"]
Heartbeat --> Loop["Repeat until closed"]
```

**Diagram sources**
- [ConversationSseBroker.java:34-75](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L34-L75)
- [ConversationSseController.java:22-41](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java#L22-L41)

**Section sources**
- [ConversationSseBroker.java:34-75](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L34-L75)
- [ConversationSseController.java:22-41](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java#L22-L41)

### Async Executors and Health Monitoring
- Dedicated webhook executor with configurable core/max pool sizes and queue capacity.
- Uses CallerRunsPolicy to prevent saturation during spikes.
- Health indicator evaluates queue usage thresholds and exposes active threads/pool size.

```mermaid
classDiagram
class AsyncConfig {
+webhookExecutor()
+getAsyncExecutor()
}
class AsyncExecutorHealthIndicator {
+health()
-checkExecutor(name, executor)
}
AsyncConfig --> AsyncExecutorHealthIndicator : "exposes metrics"
```

**Diagram sources**
- [AsyncConfig.java:27-59](file://api-gateway/src/main/java/com/smarttijara/config/AsyncConfig.java#L27-L59)
- [AsyncExecutorHealthIndicator.java:38-95](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java#L38-L95)

**Section sources**
- [AsyncConfig.java:27-59](file://api-gateway/src/main/java/com/smarttijara/config/AsyncConfig.java#L27-L59)
- [AsyncExecutorHealthIndicator.java:38-95](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java#L38-L95)

### AI Chat Worker Buffering and Flush
- Buffers messages in Redis lists keyed by seller/user with a timer key.
- Atomic flush via Lua script under a distributed lock to avoid race conditions.
- Guardian loop cleans up orphaned buffers and replays pending terminal-state syncs.

```mermaid
flowchart TD
A["Receive message"] --> B["LPUSH into buffer:<br/>buffer:{seller}:{user}"]
B --> C["SET timer:<br/>timer:{seller}:{user}"]
C --> D{"Flush window elapsed?"}
D --> |Yes| E["Acquire lock"]
E --> F["Lua atomic flush:<br/>LRANGE + DEL + SREM"]
F --> G["Execute batch processing"]
D --> |No| H["Wait or extend timer"]
G --> I["Cleanup and exit"]
H --> J["Continue buffering"]
```

**Diagram sources**
- [chat_worker.py:82-407](file://ai-service/app/chat_worker.py#L82-L407)

**Section sources**
- [chat_worker.py:82-407](file://ai-service/app/chat_worker.py#L82-L407)

### Client-Side SSE Consumption
- React hook connects via EventSource, listens for “connected” and “heartbeat”, parses structured events, and handles errors by transitioning to offline state.

**Section sources**
- [useConversationStream.ts:14-59](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts#L14-L59)
- [api.ts](file://web-widget/lib/api.ts)

## Dependency Analysis
- API Gateway depends on Redis for Pub/Sub and Streams; SSE broker subscribes to channels and fans out to emitters.
- Async executors isolate webhook processing to avoid saturating the main request threads.
- AI service depends on Redis for buffering and flushing; uses Lua and locks for atomicity.

```mermaid
graph LR
AI["AI Service chat_worker.py"] --> |Redis Streams/Pub/Sub| GW["API Gateway"]
GW --> |SSE| Client["Web Widget useConversationStream.ts"]
GW --> |Executors| Health["AsyncExecutorHealthIndicator.java"]
```

**Diagram sources**
- [chat_worker.py:82-407](file://ai-service/app/chat_worker.py#L82-L407)
- [ConversationSseBroker.java:34-75](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L34-L75)
- [AsyncExecutorHealthIndicator.java:38-95](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java#L38-L95)
- [useConversationStream.ts:14-59](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts#L14-L59)

**Section sources**
- [ConversationSseBroker.java:34-75](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L34-L75)
- [AsyncExecutorHealthIndicator.java:38-95](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java#L38-L95)
- [chat_worker.py:82-407](file://ai-service/app/chat_worker.py#L82-L407)
- [useConversationStream.ts:14-59](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts#L14-L59)

## Performance Considerations

### Connection Scaling Strategies
- Horizontal scaling: Distribute sellers across instances; each instance maintains per-seller emitters and subscriptions.
- Load balancing: Place API Gateway behind a reverse proxy/load balancer; ensure sticky sessions are not required for SSE.
- Back-pressure: Use CallerRunsPolicy for webhook executor to shed load gracefully when saturated.

**Section sources**
- [AsyncConfig.java:30-43](file://api-gateway/src/main/java/com/smarttijara/config/AsyncConfig.java#L30-L43)
- [AsyncExecutorHealthIndicator.java:38-95](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java#L38-L95)

### Memory Usage Optimization
- SSE emitters are per-seller; ensure timely removal on completion/timeout to free memory.
- Redis buffering avoids in-memory queues in API Gateway; tune list lengths and TTLs to cap memory.
- AI service uses small per-event payloads and atomic flushes to reduce peak memory.

**Section sources**
- [ConversationSseBroker.java:166-179](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L166-L179)
- [chat_worker.py:82-407](file://ai-service/app/chat_worker.py#L82-L407)

### Resource Management for High Concurrency
- Dedicated executors: Separate webhook executor prevents contention with default async tasks.
- Queue sizing: Configure queue capacity to absorb bursts without OOM; monitor usage via health indicator.
- Heartbeat and timeouts: Tune SSE timeout and reconnect time to balance liveness detection and resource usage.

**Section sources**
- [AsyncConfig.java:27-59](file://api-gateway/src/main/java/com/smarttijara/config/AsyncConfig.java#L27-L59)
- [AsyncExecutorHealthIndicator.java:38-95](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java#L38-L95)
- [ConversationSseBroker.java:34-75](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L34-L75)

### Monitoring Approaches
- Executor metrics: Monitor queue usage, active threads, and pool size; alert on degraded/up status.
- Event throughput: Track emitted events per second and consumer lag via Redis stream metrics.
- Latency: Measure end-to-end latency from producer publish to client reception; track SSE send latencies.

**Section sources**
- [AsyncExecutorHealthIndicator.java:38-95](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java#L38-L95)
- [AsyncConfig.java:46-50](file://api-gateway/src/main/java/com/smarttijara/config/AsyncConfig.java#L46-L50)

### Performance Tuning Parameters
- Heartbeat interval: Controlled by scheduled heartbeat emission; adjust to balance liveness vs overhead.
- Timeout configurations: SSE timeout and reconnect time influence connection stability and resource retention.
- Buffer management: AI service buffer keys, timer windows, and guardian loop intervals govern batching and cleanup cadence.

**Section sources**
- [ConversationSseBroker.java:70-75](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L70-L75)
- [chat_worker.py:367-407](file://ai-service/app/chat_worker.py#L367-L407)

### Load Balancing and Connection Pooling
- Load balancing: Distribute sellers across gateway nodes; ensure consistent session affinity is not required for SSE.
- Connection pooling: Use dedicated executors and Redis client pools; avoid blocking operations on hot paths.

**Section sources**
- [AsyncConfig.java:27-59](file://api-gateway/src/main/java/com/smarttijara/config/AsyncConfig.java#L27-L59)
- [RedisStreamConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/RedisStreamConfig.java)

### Graceful Degradation Patterns
- Executor rejection policy: CallerRunsPolicy allows partial processing under overload; AbortPolicy for default async avoids starving Tomcat threads.
- Health checks: Down/DEGRADED thresholds on queue usage guide autoscaling and traffic shaping.

**Section sources**
- [AsyncConfig.java:30-43](file://api-gateway/src/main/java/com/smarttijara/config/AsyncConfig.java#L30-L43)
- [AsyncExecutorHealthIndicator.java:55-73](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java#L55-L73)

### Examples: Benchmarking, Bottleneck Identification, Capacity Planning
- Benchmarking: Simulate concurrent sellers with varying message rates; measure SSE delivery latency and executor queue depth.
- Bottleneck identification: Correlate high queue usage with slow downstream steps; inspect AI service flush durations and Redis round-trips.
- Capacity planning: Determine max concurrent emitters per node; size webhook executor queue and pool to sustain burst traffic plus headroom for maintenance.

[No sources needed since this section provides general guidance]

## Troubleshooting Guide

### Common Issues and Remedies
- Excessive queue usage: Reduce burst rate or increase webhook executor capacity; monitor via health indicator.
- Stalled SSE connections: Verify heartbeat emissions and client-side reconnect handling; check timeout/reconnect settings.
- Lost events: Validate Last-Event-ID replay logic and Redis stream offsets; confirm channel subscription correctness.

**Section sources**
- [AsyncExecutorHealthIndicator.java:38-95](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java#L38-L95)
- [ConversationSseBroker.java:34-75](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java#L34-L75)
- [useConversationStream.ts:14-59](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts#L14-L59)

### Logging and Alerting
- Executor exceptions: Capture uncaught async exceptions with method and parameters for quick triage.
- AI service errors: Guard against orphaned buffers and log guardian actions; surface failures for replay attempts.
- Timeouts and retries: Increase timeouts cautiously; instrument retries and failure counters for alerts.

**Section sources**
- [AsyncConfig.java:172-182](file://api-gateway/src/main/java/com/smarttijara/config/AsyncConfig.java#L172-L182)
- [chat_worker.py:367-407](file://ai-service/app/chat_worker.py#L367-L407)
- [EvolutionApiServiceTest.java:33-83](file://api-gateway/src/test/java/com/smarttijara/webhook/EvolutionApiServiceTest.java#L33-L83)
- [diff.patch:349-381](file://diff.patch#L349-L381)

## Conclusion
The SmartTijara real-time stack leverages Redis Streams/Pub/Sub, SSE, and dedicated executors to achieve scalable, observable, and resilient communication. By tuning heartbeat intervals, timeouts, and buffer management, and by monitoring executor queue usage and event throughput, the system can maintain performance under high concurrency. Graceful degradation and robust logging/alerting further improve operational reliability.

## Appendices

### Configuration References
- Async executor properties and health thresholds are defined in configuration classes and YAML.
- Application-wide settings for Redis and webhook behavior are loaded from the Spring configuration.

**Section sources**
- [AsyncProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/AsyncProperties.java)
- [application.yml](file://api-gateway/src/main/resources/application.yml)