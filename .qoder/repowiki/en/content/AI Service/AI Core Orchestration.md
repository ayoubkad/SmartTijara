# AI Core Orchestration

<cite>
**Referenced Files in This Document**
- [main.py](file://ai-service/app/main.py)
- [worker.py](file://ai-service/app/worker.py)
- [chat_worker.py](file://ai-service/app/chat_worker.py)
- [langfuse_tracing.py](file://ai-service/app/langfuse_tracing.py)
- [db.py](file://ai-service/app/db.py)
- [Dockerfile](file://ai-service/Dockerfile)
- [requirements.txt](file://ai-service/requirements.txt)
- [test_ai.py](file://ai-service/test_ai.py)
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
This document explains the AI Core Orchestration module built with FastAPI, focusing on the application lifecycle, Gemini AI integration, system prompts and tool definitions for function calling, error handling strategies, and the AI service architecture including lifespan management, worker initialization, CORS configuration, and exception handling. It also covers the AI inference engine, quota management, server availability handling, fallback responses, usage examples for AI-powered chat endpoints, the relationship with Langfuse observability, and configuration options for AI models and timeouts.

## Project Structure
The AI service is organized around a FastAPI application that coordinates AI inference, ingestion, and streaming workers. Key modules include:
- Application entrypoint and orchestration: main.py
- Background workers for ingestion and chat: worker.py, chat_worker.py
- Observability integration: langfuse_tracing.py
- Data stores and vector search: db.py
- Containerization and runtime: Dockerfile
- Dependencies: requirements.txt
- Tests: test_ai.py

```mermaid
graph TB
subgraph "FastAPI Application"
MAIN["app/main.py"]
LANGFUSE["app/langfuse_tracing.py"]
DB["app/db.py"]
WORKER["app/worker.py"]
CHAT_WORKER["app/chat_worker.py"]
end
subgraph "External Services"
GENAI["Google GenAI Client"]
REDIS["Redis"]
POSTGRES["Postgres + pgvector"]
GATEWAY["API Gateway (Spring Boot)"]
end
MAIN --> GENAI
MAIN --> REDIS
MAIN --> POSTGRES
MAIN --> GATEWAY
MAIN --> LANGFUSE
WORKER --> REDIS
WORKER --> POSTGRES
CHAT_WORKER --> REDIS
CHAT_WORKER --> GATEWAY
CHAT_WORKER --> MAIN
```

**Diagram sources**
- [main.py:116-125](file://ai-service/app/main.py#L116-L125)
- [langfuse_tracing.py:131-156](file://ai-service/app/langfuse_tracing.py#L131-L156)
- [db.py:86-142](file://ai-service/app/db.py#L86-L142)
- [worker.py:29-64](file://ai-service/app/worker.py#L29-L64)
- [chat_worker.py:131-179](file://ai-service/app/chat_worker.py#L131-L179)

**Section sources**
- [main.py:116-125](file://ai-service/app/main.py#L116-L125)
- [Dockerfile:48-53](file://ai-service/Dockerfile#L48-L53)

## Core Components
- FastAPI application with lifespan management, CORS, and exception handlers
- Gemini AI integration with Google GenAI client configuration and retry/backoff logic
- System prompts and tool definitions for function calling (search_store, submit_order)
- AI inference engine with quota management and fallback responses
- Streaming workers for ingestion and chat orchestration
- Langfuse observability integration for tracing and masking
- Database and vector search utilities for hybrid retrieval

**Section sources**
- [main.py:88-114](file://ai-service/app/main.py#L88-L114)
- [main.py:142-252](file://ai-service/app/main.py#L142-L252)
- [main.py:1301-1535](file://ai-service/app/main.py#L1301-L1535)
- [worker.py:29-290](file://ai-service/app/worker.py#L29-L290)
- [chat_worker.py:131-1171](file://ai-service/app/chat_worker.py#L131-L1171)
- [langfuse_tracing.py:131-172](file://ai-service/app/langfuse_tracing.py#L131-L172)
- [db.py:86-421](file://ai-service/app/db.py#L86-L421)

## Architecture Overview
The AI Core Orchestration integrates FastAPI with Google GenAI for conversational AI, PostgreSQL/pgvector for product data and embeddings, Redis for caching and session memory, and a Spring Boot API Gateway for WhatsApp delivery and conversation state synchronization. Workers handle ingestion and chat batching with debouncing and distributed locking.

```mermaid
sequenceDiagram
participant Client as "Client"
participant FastAPI as "FastAPI App (main.py)"
participant Gemini as "GenAI Client"
participant Redis as "Redis"
participant PG as "Postgres + pgvector"
participant Gateway as "API Gateway"
Client->>FastAPI : POST /chat
FastAPI->>Redis : Load session history
FastAPI->>Gemini : generate_content(system, tools, contents)
Gemini-->>FastAPI : Candidate with function_call or text
alt Function Call Detected
FastAPI->>PG : Hybrid search (vector + FTS)
PG-->>FastAPI : Product IDs
FastAPI->>PG : Fetch product details
PG-->>FastAPI : Product details
FastAPI->>Gemini : Final reply with tool response
Gemini-->>FastAPI : Final text reply
else No Function Call
FastAPI->>Gemini : Force tool call if intent detected
Gemini-->>FastAPI : Candidate with function_call
FastAPI->>PG : Hybrid search and details
FastAPI->>Gemini : Final reply with tool response
Gemini-->>FastAPI : Final text reply
end
FastAPI-->>Client : agent_reply
FastAPI->>Gateway : Optional escalate or state sync
```

**Diagram sources**
- [main.py:1720-1998](file://ai-service/app/main.py#L1720-L1998)
- [main.py:1301-1535](file://ai-service/app/main.py#L1301-L1535)
- [db.py:365-414](file://ai-service/app/db.py#L365-L414)

**Section sources**
- [main.py:1720-1998](file://ai-service/app/main.py#L1720-L1998)
- [db.py:365-414](file://ai-service/app/db.py#L365-L414)

## Detailed Component Analysis

### FastAPI Application Lifecycle and Configuration
- Lifespan management initializes Langfuse, ensures Postgres pool, starts ingestion and chat workers, and shuts them down cleanly.
- CORS middleware allows cross-origin requests from the frontend.
- Exception handlers manage AI inference errors with structured JSON responses.

```mermaid
flowchart TD
Start(["Startup"]) --> InitLangfuse["Init Langfuse"]
InitLangfuse --> EnsureDB["Ensure Postgres Pool"]
EnsureDB --> StartWorkers["Start Ingestion & Chat Workers"]
StartWorkers --> ServeRequests["Serve Requests"]
ServeRequests --> Shutdown["Shutdown"]
Shutdown --> StopWorkers["Stop Workers"]
StopWorkers --> CloseDB["Close DB & Redis"]
CloseDB --> ShutdownLangfuse["Shutdown Langfuse"]
ShutdownLangfuse --> End(["End"])
```

**Diagram sources**
- [main.py:88-114](file://ai-service/app/main.py#L88-L114)

**Section sources**
- [main.py:88-114](file://ai-service/app/main.py#L88-L114)
- [main.py:119-136](file://ai-service/app/main.py#L119-L136)

### Gemini AI Integration and Retry Logic
- Client configuration includes API key, model selection, and timeouts.
- Resilient wrapper handles rate limits, server errors, and timeouts with backoff and fallback to a backup LLM.
- Time budgeting prevents exceeding transaction deadlines.

```mermaid
flowchart TD
StartRetry(["call_gemini_with_retry"]) --> CheckBudget["Check deadline"]
CheckBudget --> WithinBudget{"Within budget?"}
WithinBudget --> |No| Fallback["Fallback to backup LLM or raise timeout"]
WithinBudget --> |Yes| CallGenAI["Generate content with timeout"]
CallGenAI --> TimeoutErr{"Timeout?"}
TimeoutErr --> |Yes| FinalAttempt{"Final attempt?"}
FinalAttempt --> |Yes| Fallback
FinalAttempt --> |No| Backoff["Sleep backoff"] --> CallGenAI
TimeoutErr --> |No| ClientErr{"ClientError 429?"}
ClientErr --> |Yes| Fallback
ClientErr --> |No| ServerErr{"ServerError 503/5xx?"}
ServerErr --> |Yes| FallbackOrBackoff["Fallback or backoff"]
ServerErr --> |No| Success["Return response"]
```

**Diagram sources**
- [main.py:1301-1535](file://ai-service/app/main.py#L1301-L1535)

**Section sources**
- [main.py:81-86](file://ai-service/app/main.py#L81-L86)
- [main.py:1301-1535](file://ai-service/app/main.py#L1301-L1535)

### System Prompts and Tool Definitions
- System prompt defines a Finite State Machine (FSM) for product discovery, order intake, and support interactions, with strict grounding rules to prevent hallucinations.
- Tool definitions include:
  - search_store: queries product catalog with multilingual translation and grounding rules.
  - submit_order: records orders with customer details and product name, ensuring memory correction against last presented product.

```mermaid
flowchart TD
FSMStart["FSM Start"] --> ProductIntent{"Product Intent?"}
ProductIntent --> |Yes| ProductDiscovery["PRODUCT_DISCOVERY"]
ProductIntent --> |No| Support["SUPPORT"]
ProductDiscovery --> DetectOrderInfo{"Order Info Detected?"}
DetectOrderInfo --> |Yes| OrderIntake["ORDER_INTAKE"]
DetectOrderInfo --> |No| Grounding["Strict Grounding<br/>Call search_store"]
OrderIntake --> CollectInfo["Collect delivery info"]
CollectInfo --> Submit["submit_order"]
Submit --> Confirm["Confirm success"]
Support --> End(["End"])
Confirm --> End
```

**Diagram sources**
- [main.py:142-252](file://ai-service/app/main.py#L142-L252)
- [main.py:1855-1962](file://ai-service/app/main.py#L1855-L1962)

**Section sources**
- [main.py:142-252](file://ai-service/app/main.py#L142-L252)
- [main.py:1855-1962](file://ai-service/app/main.py#L1855-L1962)

### AI Inference Engine and Hybrid Search
- Inference engine builds multimodal content from user messages, optionally including images/audio.
- Hybrid search combines vector similarity and full-text search with reciprocal rank fusion.
- Redis-backed ephemeral cache reduces latency for repeated queries.

```mermaid
sequenceDiagram
participant App as "FastAPI App"
participant Redis as "Redis Cache"
participant PG as "Postgres + pgvector"
App->>Redis : Get cached product IDs
alt Cache Miss
App->>PG : Hybrid search (vector + FTS)
PG-->>App : Product IDs
App->>Redis : Set cache TTL
else Cache Hit
Redis-->>App : Product IDs
end
App->>PG : Fetch product details
PG-->>App : Details
```

**Diagram sources**
- [main.py:1640-1687](file://ai-service/app/main.py#L1640-L1687)
- [db.py:365-414](file://ai-service/app/db.py#L365-L414)

**Section sources**
- [main.py:1640-1687](file://ai-service/app/main.py#L1640-L1687)
- [db.py:365-414](file://ai-service/app/db.py#L365-L414)

### Error Handling Strategies and Fallback Responses
- Dedicated exceptions for quota exhaustion and server unavailability.
- Fallback responses for rate limits, server congestion, timeouts, and internal failures.
- Human escalation via API Gateway when inference fails.

```mermaid
flowchart TD
StartEH(["AI Inference Failure"]) --> Quota{"Quota Exhausted?"}
Quota --> |Yes| FallbackQuota["Graceful fallback reply"]
Quota --> |No| ServerUnavail{"Server Unavailable?"}
ServerUnavail --> |Yes| FallbackServer["Graceful fallback reply"]
ServerUnavail --> |No| Timeout{"Timeout?"}
Timeout --> |Yes| TimeoutResp["504 fallback"]
Timeout --> |No| Internal["500 with correlation ID"]
Internal --> Escalate["Escalate via Gateway"]
Escalate --> End(["End"])
```

**Diagram sources**
- [main.py:44-56](file://ai-service/app/main.py#L44-L56)
- [main.py:130-136](file://ai-service/app/main.py#L130-L136)
- [main.py:1376-1388](file://ai-service/app/main.py#L1376-L1388)
- [main.py:1424-1466](file://ai-service/app/main.py#L1424-L1466)
- [main.py:1988-1994](file://ai-service/app/main.py#L1988-L1994)

**Section sources**
- [main.py:44-56](file://ai-service/app/main.py#L44-L56)
- [main.py:130-136](file://ai-service/app/main.py#L130-L136)
- [main.py:1376-1388](file://ai-service/app/main.py#L1376-L1388)
- [main.py:1424-1466](file://ai-service/app/main.py#L1424-L1466)
- [main.py:1988-1994](file://ai-service/app/main.py#L1988-L1994)

### Streaming Workers: Ingestion and Chat
- Ingestion worker processes Redis streams, computes embeddings in batches, and persists to vector DB with circuit breaker and dead-letter handling.
- Chat worker debounces bursts, enforces distributed locks, executes AI inference, and synchronizes state with the API Gateway.

```mermaid
classDiagram
class IngestionWorker {
+setup()
+start()
+stop()
-_loop()
-_process_batch(messages)
-_handle_failure(msg_id, data, error_msg)
}
class ChatWorker {
+setup()
+start()
+stop()
-_loop()
-_process_messages(messages)
-_run_locked_pipeline(seller_id, user_id, expected_ts, force_msgs)
-_execute_batch(raw_messages, deadline)
-_handle_failure(msg_id, data, error_msg)
}
IngestionWorker --> "uses" Redis
IngestionWorker --> "calls" vector_db
ChatWorker --> "uses" Redis
ChatWorker --> "calls" FastAPI chat endpoints
ChatWorker --> "calls" Gateway API
```

**Diagram sources**
- [worker.py:29-290](file://ai-service/app/worker.py#L29-L290)
- [chat_worker.py:131-1171](file://ai-service/app/chat_worker.py#L131-L1171)

**Section sources**
- [worker.py:29-290](file://ai-service/app/worker.py#L29-L290)
- [chat_worker.py:131-1171](file://ai-service/app/chat_worker.py#L131-L1171)

### Langfuse Observability Integration
- Singleton client initialization with masking and redaction.
- Span creation for ingestion, chat, and LLM calls with metadata propagation.
- Graceful degradation when observability is not configured.

```mermaid
sequenceDiagram
participant App as "FastAPI App"
participant Langfuse as "Langfuse Client"
App->>Langfuse : init_langfuse()
App->>Langfuse : start_span(name, metadata)
App->>Langfuse : update_span(output)
App->>Langfuse : end_span()
```

**Diagram sources**
- [langfuse_tracing.py:131-172](file://ai-service/app/langfuse_tracing.py#L131-L172)
- [main.py:1313-1325](file://ai-service/app/main.py#L1313-L1325)
- [main.py:1346-1355](file://ai-service/app/main.py#L1346-L1355)

**Section sources**
- [langfuse_tracing.py:131-172](file://ai-service/app/langfuse_tracing.py#L131-L172)
- [main.py:1313-1325](file://ai-service/app/main.py#L1313-L1325)

### Usage Examples for AI-Powered Chat Endpoints
- Ingestion endpoints for single and batch product ingestion.
- Chat endpoint for single and batch multimodal messages with function calling.
- Health check endpoint for readiness.

```mermaid
sequenceDiagram
participant Client as "Client"
participant FastAPI as "FastAPI App"
participant PG as "Postgres + pgvector"
participant Redis as "Redis"
Client->>FastAPI : POST /ingest
FastAPI->>PG : Upsert product
FastAPI-->>Client : Success
Client->>FastAPI : POST /chat
FastAPI->>Redis : Load history
FastAPI->>PG : Hybrid search
FastAPI-->>Client : agent_reply
```

**Diagram sources**
- [main.py:1541-1556](file://ai-service/app/main.py#L1541-L1556)
- [main.py:1558-1576](file://ai-service/app/main.py#L1558-L1576)
- [main.py:1720-1998](file://ai-service/app/main.py#L1720-L1998)

**Section sources**
- [main.py:1541-1556](file://ai-service/app/main.py#L1541-L1556)
- [main.py:1558-1576](file://ai-service/app/main.py#L1558-L1576)
- [main.py:1720-1998](file://ai-service/app/main.py#L1720-L1998)
- [test_ai.py:32-67](file://ai-service/test_ai.py#L32-L67)

## Dependency Analysis
- FastAPI depends on Google GenAI for LLM calls, Redis for caching/session memory, Postgres with pgvector for product data and embeddings, and Langfuse for observability.
- Workers depend on Redis for stream processing and on the API Gateway for state synchronization and media downloads.

```mermaid
graph TB
FastAPI["app/main.py"] --> GenAI["google-genai"]
FastAPI --> Redis["redis"]
FastAPI --> Postgres["asyncpg + pgvector"]
FastAPI --> Langfuse["langfuse"]
Worker["app/worker.py"] --> Redis
Worker --> Postgres
ChatWorker["app/chat_worker.py"] --> Redis
ChatWorker --> FastAPI
ChatWorker --> Gateway["API Gateway"]
```

**Diagram sources**
- [requirements.txt:1-14](file://ai-service/requirements.txt#L1-L14)
- [main.py:20-35](file://ai-service/app/main.py#L20-L35)
- [worker.py:9-16](file://ai-service/app/worker.py#L9-L16)
- [chat_worker.py:14-16](file://ai-service/app/chat_worker.py#L14-L16)

**Section sources**
- [requirements.txt:1-14](file://ai-service/requirements.txt#L1-L14)
- [main.py:20-35](file://ai-service/app/main.py#L20-L35)

## Performance Considerations
- Embedding computation is performed in a thread pool with configurable workers and batch size.
- Redis ephemeral cache for hybrid search reduces latency and database load.
- Circuit breakers and backoff strategies protect upstream services and maintain throughput.
- Distributed locks and debouncing ensure ordered, serialized processing per user while handling bursts efficiently.

[No sources needed since this section provides general guidance]

## Troubleshooting Guide
Common issues and remedies:
- Rate limit 429: The resilient wrapper instantly falls back to a backup LLM if configured; otherwise, it sleeps for a calculated backoff and retries within the time budget.
- Server 503/5xx errors: Similar fallback behavior with exponential backoff; if the remaining time budget is insufficient, a server unavailable error is raised.
- Timeouts: If the deadline is exceeded, a timeout error is raised; on the final attempt, a backup LLM may be used if configured.
- Inference failures: A structured error is returned with a correlation ID and optional escalation to the API Gateway for human intervention.
- Redis errors: The ingestion worker falls back to single-item processing and dead-letter queues poison messages after retries.
- Chat worker failures: Terminal failures are logged to a dead-letter stream and state is synchronized to require attention.

**Section sources**
- [main.py:1390-1422](file://ai-service/app/main.py#L1390-L1422)
- [main.py:1424-1477](file://ai-service/app/main.py#L1424-L1477)
- [main.py:1988-1994](file://ai-service/app/main.py#L1988-L1994)
- [worker.py:246-287](file://ai-service/app/worker.py#L246-L287)
- [chat_worker.py:851-877](file://ai-service/app/chat_worker.py#L851-L877)
- [chat_worker.py:810-828](file://ai-service/app/chat_worker.py#L810-L828)

## Conclusion
The AI Core Orchestration module provides a robust, observable, and resilient FastAPI service that integrates Google GenAI with PostgreSQL/pgvector and Redis. It implements strict grounding rules, function calling, and comprehensive error handling with fallbacks and human escalation. Streaming workers ensure scalable ingestion and chat processing with distributed locking and debouncing.

[No sources needed since this section summarizes without analyzing specific files]

## Appendices

### Configuration Options
- Environment variables for AI models and timeouts:
  - GEMINI_API_KEY, GEMINI_MODEL, GEMINI_DEFAULT_DEADLINE_SECONDS, GEMINI_SINGLE_CALL_TIMEOUT_SECONDS
  - BACKUP_LLM_URL, BACKUP_LLM_API_KEY, BACKUP_LLM_MODEL
- Worker and streaming configurations:
  - INGESTION_STREAM_KEY, INGESTION_GROUP, INGESTION_CONSUMER, INGESTION_BATCH_SIZE, INGESTION_DEAD_KEY
  - CHAT_STREAM_KEY, CHAT_GROUP, CHAT_CONSUMER, CHAT_BATCH_SIZE, CHAT_DEAD_KEY, MESSAGE_DEBOUNCE_SECONDS, MESSAGE_BUFFER_MAX_SIZE
- Database and embedding:
  - POSTGRES_HOST, POSTGRES_PORT, POSTGRES_USER, POSTGRES_PASSWORD, POSTGRES_DB, PG_POOL_MIN, PG_POOL_MAX
  - EMBED_WORKERS, EMBED_BATCH_SIZE
- Langfuse:
  - LANGFUSE_PUBLIC_KEY, LANGFUSE_SECRET_KEY, LANGFUSE_HOST, LANGFUSE_FLUSH_AT, LANGFUSE_FLUSH_INTERVAL, LANGFUSE_CAPTURE_CONTENT

**Section sources**
- [main.py:81-86](file://ai-service/app/main.py#L81-L86)
- [main.py:1153-1259](file://ai-service/app/main.py#L1153-L1259)
- [worker.py:20-26](file://ai-service/app/worker.py#L20-L26)
- [chat_worker.py:18-36](file://ai-service/app/chat_worker.py#L18-L36)
- [db.py:29-43](file://ai-service/app/db.py#L29-L43)
- [langfuse_tracing.py:137-156](file://ai-service/app/langfuse_tracing.py#L137-L156)