# AI Service

<cite>
**Referenced Files in This Document**
- [main.py](file://ai-service/app/main.py)
- [db.py](file://ai-service/app/db.py)
- [langfuse_tracing.py](file://ai-service/app/langfuse_tracing.py)
- [chat_worker.py](file://ai-service/app/chat_worker.py)
- [worker.py](file://ai-service/app/worker.py)
- [test_ai.py](file://ai-service/test_ai.py)
- [test_chat_worker.py](file://ai-service/test_chat_worker.py)
- [requirements.txt](file://ai-service/requirements.txt)
- [Dockerfile](file://ai-service/Dockerfile)
- [backfill_embeddings.py](file://ai-service/scripts/backfill_embeddings.py)
- [compare_chroma_vs_pgvector.py](file://ai-service/scripts/compare_chroma_vs_pgvector.py)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)
- [AiModels.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiModels.java)
- [AiServiceProperties.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceProperties.java)
- [AiServiceRecoveryHandler.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceRecoveryHandler.java)
- [AiServiceException.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceException.java)
- [application.yml](file://api-gateway/src/resources/application.yml)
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
The AI Service is the core artificial intelligence engine built with Python and FastAPI. It powers intelligent chat responses, product recommendations, and vector search operations for the SmartTijara platform. The service integrates with PostgreSQL and pgvector for vector storage, Langfuse for observability, and supports background workers for asynchronous tasks. It exposes AI-powered endpoints consumed by the API Gateway and web widget.

## Project Structure
The AI Service is organized around a FastAPI application with modular components for database connectivity, tracing, workers, and testing. Supporting scripts facilitate vector store operations and comparisons.

```mermaid
graph TB
subgraph "AI Service"
MAIN["app/main.py"]
DB["app/db.py"]
TRACE["app/langfuse_tracing.py"]
CW["app/chat_worker.py"]
W["app/worker.py"]
TEST_AI["test_ai.py"]
TEST_CHAT["test_chat_worker.py"]
SCRIPT1["scripts/backfill_embeddings.py"]
SCRIPT2["scripts/compare_chroma_vs_pgvector.py"]
end
MAIN --> DB
MAIN --> TRACE
MAIN --> CW
MAIN --> W
TEST_AI --> MAIN
TEST_CHAT --> CW
SCRIPT1 --> DB
SCRIPT2 --> DB
```

**Diagram sources**
- [main.py](file://ai-service/app/main.py)
- [db.py](file://ai-service/app/db.py)
- [langfuse_tracing.py](file://ai-service/app/langfuse_tracing.py)
- [chat_worker.py](file://ai-service/app/chat_worker.py)
- [worker.py](file://ai-service/app/worker.py)
- [test_ai.py](file://ai-service/test_ai.py)
- [test_chat_worker.py](file://ai-service/test_chat_worker.py)
- [backfill_embeddings.py](file://ai-service/scripts/backfill_embeddings.py)
- [compare_chroma_vs_pgvector.py](file://ai-service/scripts/compare_chroma_vs_pgvector.py)

**Section sources**
- [main.py](file://ai-service/app/main.py)
- [db.py](file://ai-service/app/db.py)
- [langfuse_tracing.py](file://ai-service/app/langfuse_tracing.py)
- [chat_worker.py](file://ai-service/app/chat_worker.py)
- [worker.py](file://ai-service/app/worker.py)
- [test_ai.py](file://ai-service/test_ai.py)
- [test_chat_worker.py](file://ai-service/test_chat_worker.py)
- [backfill_embeddings.py](file://ai-service/scripts/backfill_embeddings.py)
- [compare_chroma_vs_pgvector.py](file://ai-service/scripts/compare_chroma_vs_pgvector.py)

## Core Components
- FastAPI Application: Defines routes for AI features, integrates database sessions, and initializes Langfuse tracing.
- Database Layer: Manages connection pooling, vector operations, and product ingestion events.
- Observability: Integrates Langfuse for tracing and monitoring AI workflows.
- Workers: Background processing for chat and general tasks.
- Testing Suite: Validates AI endpoints and worker behavior.
- Scripts: Vector store backfill and comparison utilities.

**Section sources**
- [main.py](file://ai-service/app/main.py)
- [db.py](file://ai-service/app/db.py)
- [langfuse_tracing.py](file://ai-service/app/langfuse_tracing.py)
- [chat_worker.py](file://ai-service/app/chat_worker.py)
- [worker.py](file://ai-service/app/worker.py)
- [test_ai.py](file://ai-service/test_ai.py)
- [test_chat_worker.py](file://ai-service/test_chat_worker.py)

## Architecture Overview
The AI Service runs as a FastAPI application with PostgreSQL/pgvector for vector storage. Langfuse provides distributed tracing. Background workers handle long-running tasks. The API Gateway consumes AI endpoints via a dedicated client.

```mermaid
graph TB
subgraph "API Gateway"
AG_CLIENT["AiServiceClient.java"]
AG_MODELS["AiModels.java"]
AG_PROPS["AiServiceProperties.java"]
AG_RECOVERY["AiServiceRecoveryHandler.java"]
AG_EX["AiServiceException.java"]
end
subgraph "AI Service"
FASTAPI["FastAPI App<br/>app/main.py"]
DB["PostgreSQL + pgvector<br/>app/db.py"]
TRACE["Langfuse Tracing<br/>app/langfuse_tracing.py"]
WORKERS["Workers<br/>app/chat_worker.py, app/worker.py"]
end
AG_CLIENT --> FASTAPI
AG_MODELS --> AG_CLIENT
AG_PROPS --> AG_CLIENT
AG_RECOVERY --> AG_CLIENT
AG_EX --> AG_CLIENT
FASTAPI --> DB
FASTAPI --> TRACE
FASTAPI --> WORKERS
```

**Diagram sources**
- [main.py](file://ai-service/app/main.py)
- [db.py](file://ai-service/app/db.py)
- [langfuse_tracing.py](file://ai-service/app/langfuse_tracing.py)
- [chat_worker.py](file://ai-service/app/chat_worker.py)
- [worker.py](file://ai-service/app/worker.py)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)
- [AiModels.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiModels.java)
- [AiServiceProperties.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceProperties.java)
- [AiServiceRecoveryHandler.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceRecoveryHandler.java)
- [AiServiceException.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceException.java)

## Detailed Component Analysis

### FastAPI Application Setup
The application initializes FastAPI, registers routers, configures CORS, and sets up dependency injection for database sessions. It also integrates Langfuse tracing middleware for observability.

Implementation highlights:
- Route registration for AI features.
- Dependency provider for database session management.
- Middleware for tracing and logging.
- Health check endpoint.

Usage examples:
- GET /health to verify service availability.
- POST /ai/chat for real-time chat processing.
- POST /ai/search for vector similarity search.
- POST /ai/embeddings for generating embeddings.

**Section sources**
- [main.py](file://ai-service/app/main.py)

### Database Integration (PostgreSQL + pgvector)
The database module manages:
- Connection pooling and session lifecycle.
- Vector store operations for product embeddings.
- Index creation and maintenance for efficient similarity search.
- Event-driven ingestion for new or updated products.

Key operations:
- Create HNSW index on embeddings for approximate nearest neighbor search.
- Insert/update product vectors with metadata.
- Perform similarity search with distance metrics.

```mermaid
flowchart TD
Start(["Search Request"]) --> Validate["Validate Query and Filters"]
Validate --> BuildEmbedding["Generate Embedding Vector"]
BuildEmbedding --> SearchVectors["pgvector KNN Search"]
SearchVectors --> ApplyFilters["Apply Metadata Filters"]
ApplyFilters --> RankResults["Rank by Similarity Score"]
RankResults --> ReturnResults["Return Top-N Results"]
Validate --> |Invalid| ErrorResponse["Return Error"]
```

**Diagram sources**
- [db.py](file://ai-service/app/db.py)

**Section sources**
- [db.py](file://ai-service/app/db.py)

### Langfuse Observability Integration
Langfuse tracing captures:
- End-to-end traces for chat and search requests.
- Model invocations and latency metrics.
- Error propagation and recovery signals.

Implementation details:
- Initialize Langfuse tracer with API keys and settings.
- Wrap AI workflows with trace spans.
- Export traces to Langfuse dashboard for monitoring.

**Section sources**
- [langfuse_tracing.py](file://ai-service/app/langfuse_tracing.py)

### Worker Processes for Background Tasks
Background workers handle:
- Asynchronous chat processing.
- Batch embedding generation and updates.
- Scheduled maintenance tasks.

Worker types:
- Chat worker: processes chat-related tasks.
- General worker: handles generic async jobs.

```mermaid
sequenceDiagram
participant Client as "API Gateway"
participant FastAPI as "AI Service"
participant Worker as "Background Worker"
participant DB as "PostgreSQL + pgvector"
Client->>FastAPI : "POST /ai/chat (async)"
FastAPI->>Worker : "Queue job"
Worker->>DB : "Fetch related products"
DB-->>Worker : "Retrieved vectors"
Worker->>Worker : "Generate response"
Worker-->>FastAPI : "Job result"
FastAPI-->>Client : "Async job accepted"
```

**Diagram sources**
- [chat_worker.py](file://ai-service/app/chat_worker.py)
- [worker.py](file://ai-service/app/worker.py)
- [db.py](file://ai-service/app/db.py)

**Section sources**
- [chat_worker.py](file://ai-service/app/chat_worker.py)
- [worker.py](file://ai-service/app/worker.py)

### AI Features and Endpoints
- Real-time chat processing: Accepts user messages, retrieves relevant product context, and streams responses.
- Product recommendations: Uses vector similarity to suggest relevant products.
- Embedding generation: Converts product descriptions into dense vectors for semantic search.
- Hybrid search: Combines vector similarity with text search and filters.

Endpoint examples:
- POST /ai/chat: Stream chat responses with context retrieval.
- POST /ai/search: Perform similarity search with filters and ranking.
- POST /ai/embeddings: Generate and persist embeddings for products.

**Section sources**
- [main.py](file://ai-service/app/main.py)

### AI Service Client Integration (API Gateway)
The API Gateway consumes AI endpoints through a dedicated client:
- AiServiceClient: Invokes AI endpoints with retries and timeouts.
- AiModels: Defines request/response DTOs for AI operations.
- AiServiceProperties: Configures base URL, credentials, and timeouts.
- AiServiceRecoveryHandler: Implements fallback and retry policies.
- AiServiceException: Standardized exception type for AI errors.

```mermaid
classDiagram
class AiServiceClient {
+invokeChat(request) ChatResponse
+invokeSearch(request) SearchResponse
+invokeEmbeddings(request) EmbeddingResponse
}
class AiModels {
+ChatRequest
+SearchRequest
+EmbeddingRequest
+ChatResponse
+SearchResponse
+EmbeddingResponse
}
class AiServiceProperties {
+baseUrl
+timeoutMs
+apiKey
}
class AiServiceRecoveryHandler {
+handleRetry(ex)
+handleFallback(ex)
}
class AiServiceException {
+code
+message
}
AiServiceClient --> AiModels : "uses"
AiServiceClient --> AiServiceProperties : "configured by"
AiServiceClient --> AiServiceRecoveryHandler : "uses"
AiServiceClient --> AiServiceException : "throws"
```

**Diagram sources**
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)
- [AiModels.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiModels.java)
- [AiServiceProperties.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceProperties.java)
- [AiServiceRecoveryHandler.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceRecoveryHandler.java)
- [AiServiceException.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceException.java)

**Section sources**
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)
- [AiModels.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiModels.java)
- [AiServiceProperties.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceProperties.java)
- [AiServiceRecoveryHandler.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceRecoveryHandler.java)
- [AiServiceException.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceException.java)

### Vector Store Operations and Backfill Scripts
Vector store operations include:
- Creating HNSW indexes for efficient similarity search.
- Generating embeddings for existing products.
- Comparing performance between Chroma and pgvector.

Scripts:
- backfill_embeddings.py: Generates and inserts embeddings for all products.
- compare_chroma_vs_pgvector.py: Benchmarks vector stores for similarity search.

**Section sources**
- [backfill_embeddings.py](file://ai-service/scripts/backfill_embeddings.py)
- [compare_chroma_vs_pgvector.py](file://ai-service/scripts/compare_chroma_vs_pgvector.py)

### Testing Strategies
The testing suite validates:
- AI endpoint behavior under normal and error conditions.
- Worker job processing and completion.
- Hybrid search caching and performance.

Test coverage:
- test_ai.py: AI feature tests.
- test_chat_worker.py: Chat worker tests.
- Additional hybrid search cache and dashboard tests.

**Section sources**
- [test_ai.py](file://ai-service/test_ai.py)
- [test_chat_worker.py](file://ai-service/test_chat_worker.py)

## Dependency Analysis
External dependencies include FastAPI, SQLAlchemy, pgvector, Langfuse, and optional Redis for streaming. The service is containerized for deployment.

```mermaid
graph TB
REQ["requirements.txt"]
F["FastAPI"]
SQL["SQLAlchemy"]
PG["PostgreSQL + pgvector"]
LF["Langfuse"]
REDIS["Redis (optional)"]
REQ --> F
REQ --> SQL
REQ --> PG
REQ --> LF
REQ --> REDIS
```

**Diagram sources**
- [requirements.txt](file://ai-service/requirements.txt)

**Section sources**
- [requirements.txt](file://ai-service/requirements.txt)

## Performance Considerations
- Vector indexing: Maintain HNSW indexes for fast similarity search.
- Connection pooling: Configure pool size and timeouts for database connections.
- Async workers: Offload heavy tasks to background workers to keep API responsive.
- Caching: Use hybrid search caching to reduce repeated computations.
- Monitoring: Leverage Langfuse traces to identify bottlenecks and latency spikes.

[No sources needed since this section provides general guidance]

## Troubleshooting Guide
Common issues and resolutions:
- Database connectivity failures: Verify connection strings and network access.
- Missing pgvector extension: Ensure the extension is enabled in PostgreSQL.
- Slow similarity search: Recreate HNSW indexes and optimize filter queries.
- Worker job failures: Inspect worker logs and queue configurations.
- API Gateway timeouts: Adjust timeout settings in AiServiceProperties.

**Section sources**
- [AiServiceProperties.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceProperties.java)
- [AiServiceRecoveryHandler.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceRecoveryHandler.java)
- [AiServiceException.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceException.java)

## Conclusion
The AI Service provides a robust foundation for intelligent chat, recommendations, and vector search. Its modular architecture, backed by PostgreSQL/pgvector and Langfuse, enables scalable and observable AI features. Integration with the API Gateway through a typed client ensures reliable consumption of AI capabilities across the platform.

[No sources needed since this section summarizes without analyzing specific files]

## Appendices

### Configuration Options
- Base URL and timeouts for AI service client.
- Langfuse tracing configuration.
- Database connection parameters.
- Worker queue settings.

**Section sources**
- [AiServiceProperties.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceProperties.java)
- [application.yml](file://api-gateway/src/resources/application.yml)

### Deployment and Containerization
- Dockerfile defines the runtime environment for the AI Service.
- Container image includes Python dependencies and application code.

**Section sources**
- [Dockerfile](file://ai-service/Dockerfile)