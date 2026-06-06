# Worker Services

<cite>
**Referenced Files in This Document**
- [chat_worker.py](file://ai-service/app/chat_worker.py)
- [worker.py](file://ai-service/app/worker.py)
- [db.py](file://ai-service/app/db.py)
- [langfuse_tracing.py](file://ai-service/app/langfuse_tracing.py)
- [main.py](file://ai-service/app/main.py)
- [test_chat_worker.py](file://ai-service/test_chat_worker.py)
- [RedisStreamConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/RedisStreamConfig.java)
- [RedisStreamProducer.java](file://api-gateway/src/main/java/com/smarttijara/product/RedisStreamProducer.java)
- [ProductAiIngestionListener.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductAiIngestionListener.java)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)
- [AiServiceProperties.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceProperties.java)
- [AiServiceRecoveryHandler.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceRecoveryHandler.java)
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
This document explains the Worker Services responsible for background task processing and real-time chat handling. It covers:
- Ingestion worker for batch product processing
- Chat worker for real-time conversation handling
- Redis stream integration for asynchronous task processing
- Worker lifecycle management, task queuing, error handling and retries
- Performance optimization, monitoring, and scaling
- Relationship with the main AI service and practical configuration guidance

## Project Structure
The worker services span two modules:
- ai-service: Python-based workers and supporting utilities
- api-gateway: Java-based producers and consumers of Redis streams, plus AI client integration

```mermaid
graph TB
subgraph "AI Service (Python)"
A["worker.py"]
B["chat_worker.py"]
C["db.py"]
D["langfuse_tracing.py"]
E["main.py"]
end
subgraph "API Gateway (Java)"
F["RedisStreamConfig.java"]
G["RedisStreamProducer.java"]
H["ProductAiIngestionListener.java"]
I["AiServiceClient.java"]
J["AiServiceProperties.java"]
K["AiServiceRecoveryHandler.java"]
end
G --> F
H --> F
A --> C
B --> C
B --> D
I --> J
I --> K
```

**Diagram sources**
- [worker.py](file://ai-service/app/worker.py)
- [chat_worker.py](file://ai-service/app/chat_worker.py)
- [db.py](file://ai-service/app/db.py)
- [langfuse_tracing.py](file://ai-service/app/langfuse_tracing.py)
- [main.py](file://ai-service/app/main.py)
- [RedisStreamConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/RedisStreamConfig.java)
- [RedisStreamProducer.java](file://api-gateway/src/main/java/com/smarttijara/product/RedisStreamProducer.java)
- [ProductAiIngestionListener.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductAiIngestionListener.java)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)
- [AiServiceProperties.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceProperties.java)
- [AiServiceRecoveryHandler.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceRecoveryHandler.java)

**Section sources**
- [worker.py](file://ai-service/app/worker.py)
- [chat_worker.py](file://ai-service/app/chat_worker.py)
- [db.py](file://ai-service/app/db.py)
- [langfuse_tracing.py](file://ai-service/app/langfuse_tracing.py)
- [main.py](file://ai-service/app/main.py)
- [RedisStreamConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/RedisStreamConfig.java)
- [RedisStreamProducer.java](file://api-gateway/src/main/java/com/smarttijara/product/RedisStreamProducer.java)
- [ProductAiIngestionListener.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductAiIngestionListener.java)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)
- [AiServiceProperties.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceProperties.java)
- [AiServiceRecoveryHandler.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceRecoveryHandler.java)

## Core Components
- Ingestion Worker (batch product processing): Implemented in the Python worker module, consumes tasks asynchronously and coordinates with the database and AI service.
- Chat Worker (real-time conversations): Handles live chat events, manages conversation states, and integrates with tracing and the AI inference pipeline.
- Redis Stream Integration: Java producers publish ingestion and webhook events to Redis streams; workers consume these streams for asynchronous processing.
- AI Service Client: Provides typed configuration and recovery handling for AI inference requests.

Key responsibilities:
- Asynchronous task processing via Redis streams
- Background ingestion of product metadata and embeddings
- Real-time chat orchestration and state persistence
- Observability via tracing and structured logging
- Resilience through retry/backoff and recovery handlers

**Section sources**
- [worker.py](file://ai-service/app/worker.py)
- [chat_worker.py](file://ai-service/app/chat_worker.py)
- [db.py](file://ai-service/app/db.py)
- [langfuse_tracing.py](file://ai-service/app/langfuse_tracing.py)
- [RedisStreamProducer.java](file://api-gateway/src/main/java/com/smarttijara/product/RedisStreamProducer.java)
- [ProductAiIngestionListener.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductAiIngestionListener.java)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)
- [AiServiceProperties.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceProperties.java)
- [AiServiceRecoveryHandler.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceRecoveryHandler.java)

## Architecture Overview
The system uses Redis streams as the backbone for asynchronous messaging. Producers in the API Gateway enqueue tasks (product ingestion, webhook events). Workers in the AI Service consume these streams and process tasks. The AI Service also exposes a main entrypoint for lifecycle management and health.

```mermaid
sequenceDiagram
participant Producer as "RedisStreamProducer.java"
participant Redis as "Redis Streams"
participant Consumer as "worker.py / chat_worker.py"
participant DB as "db.py"
participant AI as "AiServiceClient.java"
Producer->>Redis : "XADD ingestion : * {...}"
Producer->>Redis : "XADD webhook : * {...}"
Consumer->>Redis : "XREAD blocked consumer"
Redis-->>Consumer : "Stream entries"
Consumer->>DB : "Persist/update state"
Consumer->>AI : "Invoke inference"
AI-->>Consumer : "Result"
Consumer-->>DB : "Finalize state"
```

**Diagram sources**
- [RedisStreamProducer.java](file://api-gateway/src/main/java/com/smarttijara/product/RedisStreamProducer.java)
- [worker.py](file://ai-service/app/worker.py)
- [chat_worker.py](file://ai-service/app/chat_worker.py)
- [db.py](file://ai-service/app/db.py)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)

## Detailed Component Analysis

### Ingestion Worker (Batch Product Processing)
Responsibilities:
- Consume Redis stream entries for product ingestion
- Validate payloads and transform into ingestion tasks
- Persist product metadata and embeddings
- Coordinate with the AI service for enrichment
- Handle errors and retries with backoff

Implementation highlights:
- Stream consumption loop with blocking reads
- Task routing based on event type
- Database transaction boundaries
- Retry policy and dead-letter handling

```mermaid
flowchart TD
Start(["Worker Start"]) --> Read["XREAD from Redis Streams"]
Read --> HasEntry{"Any entries?"}
HasEntry --> |No| Sleep["Sleep/Block until new entries"]
HasEntry --> |Yes| Parse["Parse payload and validate"]
Parse --> Valid{"Valid?"}
Valid --> |No| DeadLetter["Send to dead-letter stream"]
Valid --> |Yes| Process["Process ingestion task"]
Process --> Persist["Persist to DB"]
Persist --> Enrich["Call AI service for enrichment"]
Enrich --> Done["Mark stream entry as processed"]
DeadLetter --> Done
Done --> Read
```

**Diagram sources**
- [worker.py](file://ai-service/app/worker.py)
- [db.py](file://ai-service/app/db.py)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)

**Section sources**
- [worker.py](file://ai-service/app/worker.py)
- [db.py](file://ai-service/app/db.py)
- [RedisStreamProducer.java](file://api-gateway/src/main/java/com/smarttijara/product/RedisStreamProducer.java)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)

### Chat Worker (Real-Time Conversation Handling)
Responsibilities:
- Consume Redis stream entries for live chat events
- Manage conversation state transitions and persistence
- Integrate with tracing for observability
- Coordinate with the AI inference engine for agent replies
- Handle debounced or batched chat updates

Implementation highlights:
- Event-driven processing with stateful conversation handling
- Tracing integration for end-to-end visibility
- Backpressure-aware consumption and batching
- Recovery on transient failures

```mermaid
sequenceDiagram
participant GW as "ProductAiIngestionListener.java"
participant RS as "Redis Streams"
participant CW as "chat_worker.py"
participant TR as "langfuse_tracing.py"
participant DB as "db.py"
participant AI as "AiServiceClient.java"
GW->>RS : "Publish chat/webhook event"
CW->>RS : "XREAD blocked consumer"
RS-->>CW : "Event entry"
CW->>TR : "Start trace span"
CW->>DB : "Load/Update conversation state"
CW->>AI : "Generate agent reply"
AI-->>CW : "Reply content"
CW->>DB : "Persist message and state"
CW-->>TR : "End trace span"
CW-->>RS : "ACK/XACK processed entry"
```

**Diagram sources**
- [ProductAiIngestionListener.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductAiIngestionListener.java)
- [chat_worker.py](file://ai-service/app/chat_worker.py)
- [langfuse_tracing.py](file://ai-service/app/langfuse_tracing.py)
- [db.py](file://ai-service/app/db.py)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)

**Section sources**
- [chat_worker.py](file://ai-service/app/chat_worker.py)
- [langfuse_tracing.py](file://ai-service/app/langfuse_tracing.py)
- [db.py](file://ai-service/app/db.py)
- [ProductAiIngestionListener.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductAiIngestionListener.java)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)

### Redis Stream Integration
- Producer: Java producer publishes ingestion and webhook events to Redis streams with structured payloads.
- Consumer: Python workers use XREAD with blocking to consume entries and acknowledge completion.
- Configuration: Redis stream settings are centralized in the gateway configuration.

```mermaid
graph LR
P["RedisStreamProducer.java"] --> S["Redis Streams"]
S --> W1["worker.py"]
S --> W2["chat_worker.py"]
CFG["RedisStreamConfig.java"] --> P
CFG --> W1
CFG --> W2
```

**Diagram sources**
- [RedisStreamProducer.java](file://api-gateway/src/main/java/com/smarttijara/product/RedisStreamProducer.java)
- [RedisStreamConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/RedisStreamConfig.java)
- [worker.py](file://ai-service/app/worker.py)
- [chat_worker.py](file://ai-service/app/chat_worker.py)

**Section sources**
- [RedisStreamProducer.java](file://api-gateway/src/main/java/com/smarttijara/product/RedisStreamProducer.java)
- [RedisStreamConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/RedisStreamConfig.java)
- [worker.py](file://ai-service/app/worker.py)
- [chat_worker.py](file://ai-service/app/chat_worker.py)

### Worker Lifecycle Management
- Startup: Initialize Redis connection, configure tracing, and start consumer loops.
- Shutdown: Drain in-flight tasks, flush acknowledgments, and close connections gracefully.
- Health: Expose readiness/liveness checks and monitor stream lag.

```mermaid
stateDiagram-v2
[*] --> Initializing
Initializing --> Running : "streams ready"
Running --> Processing : "XREAD entries"
Processing --> Running : "ack processed"
Running --> ShuttingDown : "signal received"
ShuttingDown --> [*] : "cleanup complete"
```

**Diagram sources**
- [worker.py](file://ai-service/app/worker.py)
- [chat_worker.py](file://ai-service/app/chat_worker.py)
- [main.py](file://ai-service/app/main.py)

**Section sources**
- [worker.py](file://ai-service/app/worker.py)
- [chat_worker.py](file://ai-service/app/chat_worker.py)
- [main.py](file://ai-service/app/main.py)

### Task Queuing Mechanisms and Prioritization
- Streams provide FIFO ordering per stream key.
- Separate stream keys can be used to prioritize critical ingestion vs. chat events.
- Backpressure is managed via XREAD blocking and controlled batch sizes.

**Section sources**
- [RedisStreamProducer.java](file://api-gateway/src/main/java/com/smarttijara/product/RedisStreamProducer.java)
- [worker.py](file://ai-service/app/worker.py)
- [chat_worker.py](file://ai-service/app/chat_worker.py)

### Error Handling and Retry Strategies
- Validation failures: Send to dead-letter stream for manual inspection.
- Transient failures: Retry with exponential backoff; circuit breaker for prolonged errors.
- Recovery handler: Centralized recovery logic for AI service calls.

```mermaid
flowchart TD
A["Process Task"] --> B{"Success?"}
B --> |Yes| C["ACK stream entry"]
B --> |No| D{"Transient error?"}
D --> |Yes| E["Exponential backoff retry"]
D --> |No| F["Dead letter to error stream"]
E --> B
```

**Diagram sources**
- [worker.py](file://ai-service/app/worker.py)
- [chat_worker.py](file://ai-service/app/chat_worker.py)
- [AiServiceRecoveryHandler.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceRecoveryHandler.java)

**Section sources**
- [worker.py](file://ai-service/app/worker.py)
- [chat_worker.py](file://ai-service/app/chat_worker.py)
- [AiServiceRecoveryHandler.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceRecoveryHandler.java)

### Monitoring Worker Health
- Tracing spans around ingestion and chat processing for latency and error rates.
- Health endpoints expose worker status and stream lag metrics.
- Logging includes structured context for correlation IDs.

**Section sources**
- [langfuse_tracing.py](file://ai-service/app/langfuse_tracing.py)
- [main.py](file://ai-service/app/main.py)

## Dependency Analysis
The AI Service workers depend on:
- Database layer for persistence
- Redis streams for asynchronous messaging
- AI service client for inference
- Tracing utilities for observability

```mermaid
graph TB
W["worker.py"] --> DB["db.py"]
CW["chat_worker.py"] --> DB
CW --> TR["langfuse_tracing.py"]
W --> RS["Redis Streams"]
CW --> RS
W --> AI["AiServiceClient.java"]
CW --> AI
```

**Diagram sources**
- [worker.py](file://ai-service/app/worker.py)
- [chat_worker.py](file://ai-service/app/chat_worker.py)
- [db.py](file://ai-service/app/db.py)
- [langfuse_tracing.py](file://ai-service/app/langfuse_tracing.py)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)

**Section sources**
- [worker.py](file://ai-service/app/worker.py)
- [chat_worker.py](file://ai-service/app/chat_worker.py)
- [db.py](file://ai-service/app/db.py)
- [langfuse_tracing.py](file://ai-service/app/langfuse_tracing.py)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)

## Performance Considerations
- Batch processing: Increase batch sizes for ingestion to reduce overhead.
- Backpressure: Tune XREAD block duration and consumer count to match throughput.
- Parallelism: Run multiple worker instances behind the same consumer group for horizontal scaling.
- Memory: Limit in-memory buffers and use streaming ACK patterns.
- AI inference: Use connection pooling and timeouts; apply rate limiting to avoid saturation.

[No sources needed since this section provides general guidance]

## Troubleshooting Guide
Common issues and resolutions:
- Stream lag: Inspect consumer group pending counts and increase worker replicas.
- Duplicate processing: Verify consumer group acknowledgment and idempotency in handlers.
- Dead-letter accumulation: Review validation failures and malformed payloads.
- AI service outages: Enable recovery handler and circuit breaker; monitor retry queues.
- Database contention: Use transaction batching and index tuning for frequent writes.

**Section sources**
- [worker.py](file://ai-service/app/worker.py)
- [chat_worker.py](file://ai-service/app/chat_worker.py)
- [AiServiceRecoveryHandler.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceRecoveryHandler.java)
- [test_chat_worker.py](file://ai-service/test_chat_worker.py)

## Conclusion
The Worker Services provide robust, scalable background processing for product ingestion and real-time chat. Redis streams decouple producers and consumers, while the AI Service handles inference and state management. Proper configuration, monitoring, and resilience patterns ensure reliable operation under load.

[No sources needed since this section summarizes without analyzing specific files]

## Appendices

### Usage Examples for Worker Configuration
- Redis stream keys and consumer groups: Configure in the gateway configuration and align with worker consumers.
- Worker startup: Initialize tracing, connect to Redis, and start XREAD loops.
- AI client settings: Set timeouts, retries, and recovery policies via the AI service properties.

**Section sources**
- [RedisStreamConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/RedisStreamConfig.java)
- [AiServiceProperties.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceProperties.java)
- [main.py](file://ai-service/app/main.py)

### Scaling Considerations
- Horizontal scaling: Run multiple worker processes behind a single consumer group for shared work distribution.
- Vertical scaling: Increase CPU/memory for workers handling heavy AI inference.
- Isolation: Separate consumer groups for ingestion and chat to tune scaling independently.

**Section sources**
- [worker.py](file://ai-service/app/worker.py)
- [chat_worker.py](file://ai-service/app/chat_worker.py)