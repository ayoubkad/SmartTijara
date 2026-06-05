# Redis Stream Integration

<cite>
**Referenced Files in This Document**
- [RedisStreamConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/RedisStreamConfig.java)
- [RedisStreamProducer.java](file://api-gateway/src/main/java/com/smarttijara/product/RedisStreamProducer.java)
- [WebhookStreamProperties.java](file://api-gateway/src/main/java/com/smarttijara/webhook/stream/WebhookStreamProperties.java)
- [ConversationStreamConstants.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationStreamConstants.java)
- [MessageProcessingService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java)
- [ci_full_test.sh](file://ci_full_test.sh)
- [worker.py](file://ai-service/app/worker.py)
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
This document explains the Redis stream integration used for event-driven architecture and message queuing across the system. It covers stream configuration patterns, consumer group management, message publishing strategies, and the integration between Redis streams and server-sent events (SSE) broadcasting. It also documents stream key naming conventions, message serialization, event replay functionality, webhook stream properties, stream offsets, acknowledgment patterns, consumer group rebalancing, message deduplication, batch operations, error recovery, performance considerations, cleanup policies, and monitoring approaches.

## Project Structure
The Redis stream integration spans several modules:
- Configuration: Defines the listener container for stream consumers.
- Producers: Publishes domain events to Redis streams.
- Webhook pipeline: Configures stream-backed webhook processing with consumer groups.
- SSE integration: Uses stream keys and channel prefixes for real-time broadcasting.
- Tests: Validates stream creation, consumer group setup, and end-to-end processing.

```mermaid
graph TB
subgraph "API Gateway"
RSC["RedisStreamConfig.java"]
RSP["RedisStreamProducer.java"]
WSP["WebhookStreamProperties.java"]
MSC["MessageProcessingService.java"]
CSC["ConversationStreamConstants.java"]
end
subgraph "AI Service"
WORKER["worker.py"]
end
subgraph "Redis"
STREAM["chat:events"]
GROUP["chat-group"]
DLQ["webhook:dlq"]
end
RSP --> STREAM
MSC --> STREAM
RSC --> STREAM
WORKER --> STREAM
WORKER --> DLQ
CSC --> STREAM
```

**Diagram sources**
- [RedisStreamConfig.java:1-19](file://api-gateway/src/main/java/com/smarttijara/config/RedisStreamConfig.java#L1-L19)
- [RedisStreamProducer.java:1-45](file://api-gateway/src/main/java/com/smarttijara/product/RedisStreamProducer.java#L1-L45)
- [WebhookStreamProperties.java:1-39](file://api-gateway/src/main/java/com/smarttijara/webhook/stream/WebhookStreamProperties.java#L1-L39)
- [MessageProcessingService.java:195-211](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L195-L211)
- [ConversationStreamConstants.java:1-10](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationStreamConstants.java#L1-L10)
- [worker.py:255-278](file://ai-service/app/worker.py#L255-L278)

**Section sources**
- [RedisStreamConfig.java:1-19](file://api-gateway/src/main/java/com/smarttijara/config/RedisStreamConfig.java#L1-L19)
- [RedisStreamProducer.java:1-45](file://api-gateway/src/main/java/com/smarttijara/product/RedisStreamProducer.java#L1-L45)
- [WebhookStreamProperties.java:1-39](file://api-gateway/src/main/java/com/smarttijara/webhook/stream/WebhookStreamProperties.java#L1-L39)
- [ConversationStreamConstants.java:1-10](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationStreamConstants.java#L1-L10)
- [MessageProcessingService.java:195-211](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L195-L211)
- [ci_full_test.sh:230-253](file://ci_full_test.sh#L230-L253)
- [worker.py:255-278](file://ai-service/app/worker.py#L255-L278)

## Core Components
- RedisStreamConfig: Provides a listener container configured with a virtual-thread executor for stream consumption.
- RedisStreamProducer: Publishes product ingestion events to a Redis stream with non-blocking semantics.
- WebhookStreamProperties: Declares stream-backed webhook configuration including stream key, consumer group, concurrency, batch size, polling timeout, idle claim threshold, max deliveries, and dead-letter stream key.
- ConversationStreamConstants: Defines stream key and channel prefixes for inbox-related SSE broadcasting.
- MessageProcessingService: Serializes webhook messages into stream entries and publishes them to the chat events stream.
- worker.py (AI service): Implements stream consumption, batching, acknowledgment, retries, and dead-letter handling.

**Section sources**
- [RedisStreamConfig.java:1-19](file://api-gateway/src/main/java/com/smarttijara/config/RedisStreamConfig.java#L1-L19)
- [RedisStreamProducer.java:1-45](file://api-gateway/src/main/java/com/smarttijara/product/RedisStreamProducer.java#L1-L45)
- [WebhookStreamProperties.java:1-39](file://api-gateway/src/main/java/com/smarttijara/webhook/stream/WebhookStreamProperties.java#L1-L39)
- [ConversationStreamConstants.java:1-10](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationStreamConstants.java#L1-L10)
- [MessageProcessingService.java:195-211](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L195-L211)
- [worker.py:255-278](file://ai-service/app/worker.py#L255-L278)

## Architecture Overview
The system uses Redis streams as a durable, back-pressured, horizontally scalable messaging backbone:
- Producers publish events to streams.
- Consumer groups enable horizontal scaling and fault tolerance.
- Consumers process batches, acknowledge messages, and move to dead-letter queues on failure after max deliveries.
- SSE channels broadcast live updates derived from stream keys.

```mermaid
sequenceDiagram
participant Prod as "RedisStreamProducer"
participant GW as "MessageProcessingService"
participant Redis as "Redis Streams"
participant CGroup as "Consumer Group (chat-group)"
participant Worker as "AI Service Worker"
participant DLQ as "Dead Letter Stream"
Prod->>Redis : "Publish ingestion event"
GW->>Redis : "Publish webhook event"
Worker->>Redis : "XREADGROUP with consumer name"
Worker->>Worker : "Process batch, transform, persist"
alt Success
Worker->>Redis : "XACK message ids"
else Failure within max deliveries
Worker->>DLQ : "XADD to dead letter stream"
Worker->>Redis : "XACK original message"
else Exceeded max deliveries
Worker->>DLQ : "XADD with final error"
Worker->>Redis : "XACK original message"
end
```

**Diagram sources**
- [RedisStreamProducer.java:25-44](file://api-gateway/src/main/java/com/smarttijara/product/RedisStreamProducer.java#L25-L44)
- [MessageProcessingService.java:195-211](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L195-L211)
- [worker.py:255-278](file://ai-service/app/worker.py#L255-L278)

## Detailed Component Analysis

### Stream Configuration Patterns
- Listener container: A dedicated container is configured with a virtual-thread executor to minimize latency and overhead during stream reads.
- Virtual threads: Enable efficient handling of many concurrent consumers without blocking OS threads.

```mermaid
classDiagram
class RedisStreamConfig {
+redisMessageListenerContainer(connectionFactory) RedisMessageListenerContainer
}
```

**Diagram sources**
- [RedisStreamConfig.java:10-19](file://api-gateway/src/main/java/com/smarttijara/config/RedisStreamConfig.java#L10-L19)

**Section sources**
- [RedisStreamConfig.java:10-19](file://api-gateway/src/main/java/com/smarttijara/config/RedisStreamConfig.java#L10-L19)

### Producer: Product Ingestion Events
- Non-blocking publish: The producer adds entries to a stream and logs warnings on failures without affecting the main transaction.
- Payload composition: Includes identifiers, content, and serialized metadata.

```mermaid
flowchart TD
Start(["publishProductEvent"]) --> Build["Build payload map"]
Build --> Add["opsForStream().add(streamKey, payload)"]
Add --> Try{"Exception?"}
Try --> |No| LogOk["Log info and return"]
Try --> |Yes| LogWarn["Log warning and continue"]
LogOk --> End(["Done"])
LogWarn --> End
```

**Diagram sources**
- [RedisStreamProducer.java:25-44](file://api-gateway/src/main/java/com/smarttijara/product/RedisStreamProducer.java#L25-L44)

**Section sources**
- [RedisStreamProducer.java:19-44](file://api-gateway/src/main/java/com/smarttijara/product/RedisStreamProducer.java#L19-L44)

### Webhook Stream Properties and Consumer Groups
- Properties define stream key, consumer group name, consumer name prefix, concurrency, batch size, poll timeout, idle claim threshold, max deliveries, and dead-letter stream key.
- Consumer group creation and trimming are validated in CI to ensure deterministic test runs.

```mermaid
classDiagram
class WebhookStreamProperties {
+boolean enabled
+String streamKey
+String groupName
+String consumerNamePrefix
+int concurrency
+int batchSize
+Duration pollTimeout
+Duration claimMinIdle
+int maxDeliveries
+String deadLetterStreamKey
}
```

**Diagram sources**
- [WebhookStreamProperties.java:27-38](file://api-gateway/src/main/java/com/smarttijara/webhook/stream/WebhookStreamProperties.java#L27-L38)

**Section sources**
- [WebhookStreamProperties.java:27-38](file://api-gateway/src/main/java/com/smarttijara/webhook/stream/WebhookStreamProperties.java#L27-L38)
- [ci_full_test.sh:235-237](file://ci_full_test.sh#L235-L237)

### Stream Key Naming Conventions
- Webhook stream: chat:events
- Dead letter: webhook:dlq
- SSE channels and stream keys: stream:inbox:*, inbox:pub:*

```mermaid
graph LR
K1["chat:events"] --> G["chat-group"]
K2["webhook:dlq"] --> G2["Dead Letter Queue"]
S1["stream:inbox:*"] --> CH["inbox:pub:*"]
```

**Diagram sources**
- [ci_full_test.sh:235-237](file://ci_full_test.sh#L235-L237)
- [ConversationStreamConstants.java:5-6](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationStreamConstants.java#L5-L6)

**Section sources**
- [ci_full_test.sh:235-237](file://ci_full_test.sh#L235-L237)
- [ConversationStreamConstants.java:5-6](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationStreamConstants.java#L5-L6)

### Message Serialization and Publishing Strategy
- Webhook payloads are transformed into stream entries with structured fields (e.g., message type, media key, mimetype, last message).
- Publishing occurs after extracting message content and media metadata.

```mermaid
sequenceDiagram
participant MS as "MessageProcessingService"
participant RS as "Redis Streams"
MS->>MS : "Extract message text/media"
MS->>RS : "XADD chat : events with fields"
MS-->>MS : "Log safe debug info"
```

**Diagram sources**
- [MessageProcessingService.java:195-211](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L195-L211)

**Section sources**
- [MessageProcessingService.java:195-211](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L195-L211)

### Event Replay Functionality
- Pending entries remain visible to other consumers in the group until acknowledged.
- CI validates that after processing, pending count and stream length reach zero.

```mermaid
flowchart TD
A["XGROUP CREATE ... MKSTREAM"] --> B["XADD initial messages"]
B --> C["Consumers XREADGROUP/PENDING"]
C --> D{"All processed?"}
D --> |No| E["Wait and poll XPENDING"]
D --> |Yes| F["XLEN == 0 and XPENDING == 0"]
```

**Diagram sources**
- [ci_full_test.sh:235-253](file://ci_full_test.sh#L235-L253)

**Section sources**
- [ci_full_test.sh:235-253](file://ci_full_test.sh#L235-L253)

### Consumer Group Management and Offsets
- Consumer groups are created with MKSTREAM to ensure the stream exists.
- Offsets are managed via XACK after successful processing.
- Idle claim thresholds prevent livelock by reclaiming unacked messages.

```mermaid
sequenceDiagram
participant Admin as "CI/Test"
participant Redis as "Redis"
Admin->>Redis : "XTRIM chat : events MAXLEN 0"
Admin->>Redis : "XGROUP DESTROY chat : events chat-group"
Admin->>Redis : "XGROUP CREATE chat : events chat-group 0 MKSTREAM"
Note over Admin,Redis : "Ensure clean state for tests"
```

**Diagram sources**
- [ci_full_test.sh:235-237](file://ci_full_test.sh#L235-L237)

**Section sources**
- [ci_full_test.sh:235-237](file://ci_full_test.sh#L235-L237)

### Acknowledgment and Dead-Letter Handling
- On reaching max deliveries, messages are moved to a dead-letter stream with original id, final error, and timestamp.
- Original messages are acknowledged to remove them from the processing pipeline.

```mermaid
flowchart TD
S["Receive message"] --> R{"Retry attempts < max?"}
R --> |Yes| Inc["Increment retries and requeue"]
R --> |No| DLQ["XADD to DLQ with metadata"]
DLQ --> Ack["XACK original message"]
Inc --> Wait["Backoff and retry"]
Wait --> S
```

**Diagram sources**
- [worker.py:255-278](file://ai-service/app/worker.py#L255-L278)

**Section sources**
- [worker.py:255-278](file://ai-service/app/worker.py#L255-L278)

### SSE Broadcasting Integration
- SSE channels use a prefix pattern to broadcast live updates derived from stream keys.
- Stream key and channel naming conventions support decoupled real-time notifications.

```mermaid
graph LR
SK["stream:inbox:*"] --> CH["inbox:pub:*"]
CH --> Clients["Connected SSE Clients"]
```

**Diagram sources**
- [ConversationStreamConstants.java:5-6](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationStreamConstants.java#L5-L6)

**Section sources**
- [ConversationStreamConstants.java:5-6](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationStreamConstants.java#L5-L6)

### Batch Operations and Consumer Group Rebalancing
- Batch size and concurrency are configurable to balance throughput and resource usage.
- Consumer group rebalancing occurs automatically when new consumers join the group.

```mermaid
classDiagram
class WebhookStreamProperties {
+int batchSize
+int concurrency
+String groupName
}
```

**Diagram sources**
- [WebhookStreamProperties.java:32-33](file://api-gateway/src/main/java/com/smarttijara/webhook/stream/WebhookStreamProperties.java#L32-L33)

**Section sources**
- [WebhookStreamProperties.java:32-33](file://api-gateway/src/main/java/com/smarttijara/webhook/stream/WebhookStreamProperties.java#L32-L33)

### Message Deduplication
- Deduplication is not explicitly implemented in the analyzed code. To avoid duplicates, consider:
  - Using unique message IDs in the payload and indexing them in Redis.
  - Employing idempotent processing with stored operation IDs.

[No sources needed since this section provides general guidance]

## Dependency Analysis
- Producers depend on StringRedisTemplate to write to streams.
- Consumers depend on the listener container and stream properties.
- SSE depends on stream key/channel naming constants.
- Dead-letter handling depends on a separate stream key.

```mermaid
graph TB
RSP["RedisStreamProducer"] --> STR["StringRedisTemplate"]
MSC["MessageProcessingService"] --> STR
RSC["RedisStreamConfig"] --> LST["RedisMessageListenerContainer"]
WSP["WebhookStreamProperties"] --> CON["Consumer Group Logic"]
CSC["ConversationStreamConstants"] --> SSE["SSE Channels"]
WORKER["AI Service Worker"] --> DLQ["Dead Letter Stream"]
```

**Diagram sources**
- [RedisStreamProducer.java:17-17](file://api-gateway/src/main/java/com/smarttijara/product/RedisStreamProducer.java#L17-L17)
- [MessageProcessingService.java:195-211](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L195-L211)
- [RedisStreamConfig.java:13-17](file://api-gateway/src/main/java/com/smarttijara/config/RedisStreamConfig.java#L13-L17)
- [WebhookStreamProperties.java:27-38](file://api-gateway/src/main/java/com/smarttijara/webhook/stream/WebhookStreamProperties.java#L27-L38)
- [ConversationStreamConstants.java:5-6](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationStreamConstants.java#L5-L6)
- [worker.py:255-278](file://ai-service/app/worker.py#L255-L278)

**Section sources**
- [RedisStreamProducer.java:17-17](file://api-gateway/src/main/java/com/smarttijara/product/RedisStreamProducer.java#L17-L17)
- [MessageProcessingService.java:195-211](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L195-L211)
- [RedisStreamConfig.java:13-17](file://api-gateway/src/main/java/com/smarttijara/config/RedisStreamConfig.java#L13-L17)
- [WebhookStreamProperties.java:27-38](file://api-gateway/src/main/java/com/smarttijara/webhook/stream/WebhookStreamProperties.java#L27-L38)
- [ConversationStreamConstants.java:5-6](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationStreamConstants.java#L5-L6)
- [worker.py:255-278](file://ai-service/app/worker.py#L255-L278)

## Performance Considerations
- Back-pressure: Streams queue bursts instead of overwhelming thread pools.
- Durability: Unacked messages are recoverable after JVM restarts.
- Horizontal scaling: Additional pods sharing the same consumer group split workloads.
- Virtual threads: Reduce overhead for many concurrent consumers.
- Batch sizing: Tune batchSize and concurrency per workload characteristics.
- Cleanup: Use XTRIM to cap stream length and reduce memory footprint.
- Monitoring: Track XPENDING counts and stream length to detect stuck consumers.

[No sources needed since this section provides general guidance]

## Troubleshooting Guide
- Consumer group not receiving messages:
  - Verify XGROUP CREATE with MKSTREAM and correct group name.
  - Confirm consumers are using the same group and stream key.
- Messages not acknowledged:
  - Ensure XACK is called after successful processing.
  - Check for exceptions that bypass ack logic.
- Dead-letter accumulation:
  - Inspect DLQ stream and adjust max deliveries or error handling.
- Stuck consumers:
  - Use XPENDING to inspect unacked entries and claim idle messages.
- Cleanup:
  - Use XTRIM to reset stream length during tests or maintenance.

**Section sources**
- [ci_full_test.sh:235-253](file://ci_full_test.sh#L235-L253)
- [worker.py:255-278](file://ai-service/app/worker.py#L255-L278)

## Conclusion
The Redis stream integration delivers a robust, event-driven architecture with back-pressure, durability, and horizontal scalability. Producers publish to streams, consumer groups distribute work, and dead-letter handling ensures resilience. SSE channels leverage stream-derived keys for real-time updates. Proper tuning of batch sizes, concurrency, and cleanup policies enables high performance and maintainability.

[No sources needed since this section summarizes without analyzing specific files]

## Appendices

### Appendix A: Stream Operations Reference
- XADD: Publish to stream.
- XREADGROUP: Consume from a consumer group.
- XACK: Acknowledge processed messages.
- XPENDING: Inspect pending entries.
- XGROUP CREATE: Create consumer group with MKSTREAM.
- XGROUP DESTROY: Remove consumer group.
- XTRIM: Trim stream length.

**Section sources**
- [ci_full_test.sh:235-253](file://ci_full_test.sh#L235-L253)