# Vector Database Operations

<cite>
**Referenced Files in This Document**
- [db.py](file://ai-service/app/db.py)
- [main.py](file://ai-service/app/main.py)
- [worker.py](file://ai-service/app/worker.py)
- [V7__add_pgvector_and_product_embeddings.sql](file://api-gateway/src/main/resources/db/migration/V7__add_pgvector_and_product_embeddings.sql)
- [V8__add_product_fts.sql](file://api-gateway/src/main/resources/db/migration/V8__add_product_fts.sql)
- [V9__add_product_embeddings_hnsw_index_concurrently.sql](file://api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql)
- [ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)
- [compare_chroma_vs_pgvector.py](file://ai-service/scripts/compare_chroma_vs_pgvector.py)
- [ci_full_test.sh](file://ci_full_test.sh)
- [test_hybrid_search_cache.py](file://ai-service/test_hybrid_search_cache.py)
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
This document explains SmartTijara's vector database operations with pgvector integration and AI-powered search. It covers the embedding pipeline, HNSW index creation and maintenance, similarity search, hybrid search combining vector and text-based filtering, and operational procedures for scaling and monitoring. It also documents the product embeddings table structure, Full Text Search (FTS) configuration, and index tuning strategies.

## Project Structure
Vector-related functionality spans three areas:
- Database migrations define the product_embeddings table, pgvector extension, and HNSW index creation.
- The AI service implements embedding generation, batch ingestion, similarity search, and hybrid search.
- Operational scripts maintain the HNSW index and validate its health.

```mermaid
graph TB
subgraph "Database Migrations"
V7["V7: pgvector + product_embeddings"]
V8["V8: FTS configuration"]
V9["V9: HNSW index (concurrent)"]
end
subgraph "AI Service"
DB["PgVectorStore (db.py)"]
MAIN["Search orchestration (main.py)"]
WORKER["Batch ingestion (worker.py)"]
end
subgraph "Operations"
SH["ensure_vector_index.sh"]
CI["ci_full_test.sh"]
end
V7 --> DB
V8 --> DB
V9 --> DB
DB --> MAIN
WORKER --> DB
SH --> V9
CI --> SH
```

**Diagram sources**
- [V7__add_pgvector_and_product_embeddings.sql:1-200](file://api-gateway/src/main/resources/db/migration/V7__add_pgvector_and_product_embeddings.sql#L1-L200)
- [V8__add_product_fts.sql:1-200](file://api-gateway/src/main/resources/db/migration/V8__add_product_fts.sql#L1-L200)
- [V9__add_product_embeddings_hnsw_index_concurrently.sql:1-48](file://api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql#L1-L48)
- [db.py:1-420](file://ai-service/app/db.py#L1-L420)
- [main.py:1620-1695](file://ai-service/app/main.py#L1620-L1695)
- [worker.py:151-180](file://ai-service/app/worker.py#L151-L180)
- [ensure_vector_index.sh:1-79](file://scripts/db/ensure_vector_index.sh#L1-L79)
- [ci_full_test.sh:100-124](file://ci_full_test.sh#L100-L124)

**Section sources**
- [V7__add_pgvector_and_product_embeddings.sql:1-200](file://api-gateway/src/main/resources/db/migration/V7__add_pgvector_and_product_embeddings.sql#L1-L200)
- [V8__add_product_fts.sql:1-200](file://api-gateway/src/main/resources/db/migration/V8__add_product_fts.sql#L1-L200)
- [V9__add_product_embeddings_hnsw_index_concurrently.sql:1-48](file://api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql#L1-L48)
- [db.py:1-420](file://ai-service/app/db.py#L1-L420)
- [main.py:1620-1695](file://ai-service/app/main.py#L1620-L1695)
- [worker.py:151-180](file://ai-service/app/worker.py#L151-L180)
- [ensure_vector_index.sh:1-79](file://scripts/db/ensure_vector_index.sh#L1-L79)
- [ci_full_test.sh:100-124](file://ci_full_test.sh#L100-L124)

## Core Components
- Embedding model and executor: A SentenceTransformer model is loaded with multilingual support and executed on CPU or MPS when available. A thread pool controls concurrency for embedding tasks.
- PgVectorStore: Provides upsert, batch upsert, deletion, semantic search, and hybrid search operations against the product_embeddings table.
- Hybrid search cache: Redis-backed caching for hybrid search results with graceful degradation on Redis failures.
- Batch ingestion worker: Streams product ingestion events, computes embeddings in batches, and persists via upsert.
- Index lifecycle: Flyway migrations create the HNSW index when safe; a dedicated script repairs or rebuilds the index concurrently; CI validates index health.

**Section sources**
- [db.py:1-420](file://ai-service/app/db.py#L1-L420)
- [main.py:1620-1695](file://ai-service/app/main.py#L1620-L1695)
- [worker.py:151-180](file://ai-service/app/worker.py#L151-L180)
- [V7__add_pgvector_and_product_embeddings.sql:1-200](file://api-gateway/src/main/resources/db/migration/V7__add_pgvector_and_product_embeddings.sql#L1-L200)
- [V9__add_product_embeddings_hnsw_index_concurrently.sql:1-48](file://api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql#L1-L48)
- [ensure_vector_index.sh:1-79](file://scripts/db/ensure_vector_index.sh#L1-L79)

## Architecture Overview
The vector search architecture integrates embedding generation, persistence, indexing, and retrieval with optional FTS and caching.

```mermaid
sequenceDiagram
participant Client as "Client"
participant API as "API (main.py)"
participant Cache as "Redis Cache"
participant Vector as "PgVectorStore (db.py)"
participant DB as "PostgreSQL + pgvector"
Client->>API : "hybrid_search(query, seller_id, top_k)"
API->>Cache : "get(cache_key)"
alt "Cache hit"
Cache-->>API : "cached product_ids"
API-->>Client : "product_ids"
else "Cache miss"
API->>Vector : "hybrid_search(query, seller_id, top_k)"
Vector->>DB : "vector similarity + FTS"
DB-->>Vector : "ranked results"
Vector-->>API : "product_ids"
API->>Cache : "set(cache_key, product_ids)"
API-->>Client : "product_ids"
end
```

**Diagram sources**
- [main.py:1620-1695](file://ai-service/app/main.py#L1620-L1695)
- [db.py:365-375](file://ai-service/app/db.py#L365-L375)

## Detailed Component Analysis

### Product Embeddings Table and Schema
The product_embeddings table stores product identifiers, seller scoping, vector embeddings, content hash, raw content, and model version. The schema enables multi-tenancy via a composite unique constraint on (seller_id, product_id) and supports efficient updates and triggers for timestamps.

- Columns and constraints:
  - product_id: primary identifier
  - seller_id: tenant discriminator
  - embedding: vector column registered by pgvector
  - content_hash: content fingerprint for change detection
  - content: raw searchable text
  - model_version: embedding model identifier
  - Unique constraint: (seller_id, product_id)
  - Triggers: updated_at timestamp maintenance

- Migration highlights:
  - Creates the pgvector extension and registers vector support.
  - Defines the product_embeddings table with embedding and content fields.
  - Adds a unique index on (seller_id, product_id) to prevent cross-tenant writes.
  - Includes triggers and updated_at handling.

**Section sources**
- [V7__add_pgvector_and_product_embeddings.sql:1-200](file://api-gateway/src/main/resources/db/migration/V7__add_pgvector_and_product_embeddings.sql#L1-L200)

### Embedding Generation Pipeline
Embeddings are generated using a SentenceTransformer model configured for multilingual scenarios. The pipeline:
- Normalizes device selection (CPU or MPS on local environments).
- Uses a thread pool to offload embedding computations.
- Computes content hashes to detect unchanged content and skip redundant upserts.
- Supports single and batch embedding generation with fallback logic.

Key behaviors:
- Single-item upsert checks content_hash and computes embedding only when needed.
- Batch upsert precomputes hashes, filters unchanged items, and computes missing embeddings in bulk.
- Worker streams ingestion events, computes embeddings in batches, and persists results.

```mermaid
flowchart TD
Start(["Start"]) --> LoadModel["Load SentenceTransformer model"]
LoadModel --> DeviceSel["Select device (CPU/MPS)"]
DeviceSel --> Hash["Compute content_hash"]
Hash --> CheckUnchanged{"Hash changed?"}
CheckUnchanged --> |No| Skip["Skip embedding"]
CheckUnchanged --> |Yes| Encode["Generate embedding(s)"]
Encode --> Persist["Upsert to product_embeddings"]
Skip --> Persist
Persist --> End(["End"])
```

**Diagram sources**
- [db.py:236-304](file://ai-service/app/db.py#L236-L304)
- [worker.py:151-180](file://ai-service/app/worker.py#L151-L180)

**Section sources**
- [db.py:1-420](file://ai-service/app/db.py#L1-L420)
- [worker.py:151-180](file://ai-service/app/worker.py#L151-L180)

### HNSW Index Creation and Maintenance
The HNSW index accelerates vector similarity search using cosine distance. Index creation is handled differently depending on database state:
- Empty or new databases: Flyway creates the index directly.
- Populated databases: Flyway skips creation; a post-deployment script builds the index concurrently to avoid downtime.

Maintenance and validation:
- A dedicated script checks index validity, drops invalid indexes, rebuilds them concurrently, and runs ANALYZE.
- CI validates index health and triggers repair if needed.

Index parameters observed in the codebase:
- Distance operator: vector_cosine_ops
- m (connections per element): 16
- ef_construction (construction size): 64

```mermaid
flowchart TD
A["Start"] --> B["Check index validity"]
B --> |Valid| C["ANALYZE table"]
B --> |Invalid| D["Drop index (concurrently)"]
D --> E["Wait for cleanup"]
E --> F["Create HNSW index concurrently"]
F --> G["ANALYZE table"]
C --> H["Done"]
G --> H["Done"]
```

**Diagram sources**
- [ensure_vector_index.sh:27-79](file://scripts/db/ensure_vector_index.sh#L27-L79)
- [V9__add_product_embeddings_hnsw_index_concurrently.sql:12-48](file://api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql#L12-L48)
- [ci_full_test.sh:100-124](file://ci_full_test.sh#L100-L124)

**Section sources**
- [V9__add_product_embeddings_hnsw_index_concurrently.sql:1-48](file://api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql#L1-L48)
- [ensure_vector_index.sh:1-79](file://scripts/db/ensure_vector_index.sh#L1-L79)
- [ci_full_test.sh:100-124](file://ci_full_test.sh#L100-L124)

### Similarity Search Implementation
Two similarity search modes are supported:
- Semantic search: cosine distance ordering by embedding.
- Hybrid search: combines vector similarity and FTS using Reciprocal Rank Fusion (RRF).

Vector similarity:
- Query embedding is computed and compared against stored embeddings using the cosine distance operator.
- Results are filtered by seller_id and limited to top_k.

FTS configuration:
- Full-text search is enabled via a separate migration that sets up appropriate indexes and configurations for text-based filtering.

Hybrid search:
- Computes vector scores and FTS scores independently, then merges them using RRF to produce a unified ranking.

```mermaid
sequenceDiagram
participant API as "API"
participant Vector as "PgVectorStore"
participant DB as "PostgreSQL"
API->>Vector : "semantic_search(query, seller_id)"
Vector->>DB : "ORDER BY embedding <=> query_embedding"
DB-->>Vector : "top-k product_ids"
Vector-->>API : "product_ids"
```

**Diagram sources**
- [db.py:345-363](file://ai-service/app/db.py#L345-L363)

**Section sources**
- [db.py:345-375](file://ai-service/app/db.py#L345-L375)
- [V8__add_product_fts.sql:1-200](file://api-gateway/src/main/resources/db/migration/V8__add_product_fts.sql#L1-L200)

### Batch Processing Workflows
Batch ingestion optimizes throughput by:
- Streaming product ingestion events.
- Precomputing content hashes to filter unchanged items.
- Computing embeddings in batches using the thread pool.
- Persisting via a single upsert operation that handles conflicts safely.

```mermaid
flowchart TD
S["Start"] --> Stream["Read ingestion stream"]
Stream --> Filter["Filter unchanged items by content_hash"]
Filter --> Batch["Group into batches"]
Batch --> Embed["Compute embeddings (batch)"]
Embed --> Upsert["Upsert to product_embeddings"]
Upsert --> Ack["Acknowledge stream messages"]
Ack --> E["End"]
```

**Diagram sources**
- [worker.py:151-180](file://ai-service/app/worker.py#L151-L180)
- [db.py:276-304](file://ai-service/app/db.py#L276-L304)

**Section sources**
- [worker.py:151-180](file://ai-service/app/worker.py#L151-L180)
- [db.py:276-304](file://ai-service/app/db.py#L276-L304)

### Hybrid Search with FTS and Caching
Hybrid search combines vector and text-based signals:
- Vector score: cosine distance similarity.
- FTS score: full-text relevance ranking.
- Fusion: Reciprocal Rank Fusion (RRF) merges scores into a single ranking.

Caching:
- Redis-backed cache normalizes queries and stores results for a TTL.
- Cache hits bypass vector and FTS computation; misses populate the cache.
- Graceful degradation occurs when Redis is unavailable.

```mermaid
sequenceDiagram
participant Client as "Client"
participant API as "cached_hybrid_search (main.py)"
participant Cache as "Redis"
participant Vector as "PgVectorStore"
participant DB as "PostgreSQL"
Client->>API : "hybrid_search(query, seller_id, top_k)"
API->>Cache : "get(normalized_query)"
alt "Cache hit"
Cache-->>API : "cached product_ids"
API-->>Client : "product_ids"
else "Cache miss"
API->>Vector : "hybrid_search(query, seller_id, top_k)"
Vector->>DB : "vector similarity + FTS"
DB-->>Vector : "ranked results"
Vector-->>API : "product_ids"
API->>Cache : "set(product_ids)"
API-->>Client : "product_ids"
end
```

**Diagram sources**
- [main.py:1640-1687](file://ai-service/app/main.py#L1640-L1687)
- [db.py:365-375](file://ai-service/app/db.py#L365-L375)

**Section sources**
- [main.py:1620-1695](file://ai-service/app/main.py#L1620-L1695)
- [test_hybrid_search_cache.py:1-70](file://ai-service/test_hybrid_search_cache.py#L1-L70)

### Index Tuning Strategies
Observed parameters and tuning levers:
- Distance operator: vector_cosine_ops
- m (connections per element): 16
- ef_construction (construction size): 64

Recommendations derived from implementation:
- Keep m balanced for recall/performance trade-offs; adjust based on dataset scale and latency targets.
- Increase ef_construction for higher recall during index build; tune for acceptable build time.
- Regular ANALYZE after large batch loads to keep planner statistics fresh.

**Section sources**
- [ensure_vector_index.sh:64-68](file://scripts/db/ensure_vector_index.sh#L64-L68)
- [V9__add_product_embeddings_hnsw_index_concurrently.sql:38-41](file://api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql#L38-L41)

### Scaling Considerations
- Multi-tenancy: Composite unique constraint on (seller_id, product_id) prevents cross-tenant collisions.
- Concurrency: Thread pool for embeddings; async Postgres connections for I/O-bound operations.
- Batch processing: Minimizes round-trips and reduces load on the database.
- Index maintenance: Concurrent index creation avoids downtime; CI validation ensures reliability.

**Section sources**
- [V7__add_pgvector_and_product_embeddings.sql:1-200](file://api-gateway/src/main/resources/db/migration/V7__add_pgvector_and_product_embeddings.sql#L1-L200)
- [db.py:276-304](file://ai-service/app/db.py#L276-L304)
- [ensure_vector_index.sh:62-76](file://scripts/db/ensure_vector_index.sh#L62-L76)

### Monitoring and Validation
- CI validation checks index validity and repairs/rebuilds as needed.
- Offline parity testing compares pgvector results with a reference backend to ensure correctness before switching reads.
- Cache hit ratio and latency can be monitored via application logs and Redis metrics.

**Section sources**
- [ci_full_test.sh:100-124](file://ci_full_test.sh#L100-L124)
- [compare_chroma_vs_pgvector.py:1-80](file://ai-service/scripts/compare_chroma_vs_pgvector.py#L1-L80)

## Dependency Analysis
The vector database stack exhibits clear separation of concerns:
- Migrations define schema and index policies.
- PgVectorStore encapsulates vector operations.
- Main orchestrates hybrid search and caching.
- Worker handles ingestion and embedding computation.
- Scripts manage index lifecycle and CI validation.

```mermaid
graph LR
MIG["Migrations (V7/V8/V9)"] --> DB["PostgreSQL + pgvector"]
DB --> STORE["PgVectorStore (db.py)"]
STORE --> MAIN["API (main.py)"]
WORKER["Worker (worker.py)"] --> STORE
SCRIPTS["ensure_vector_index.sh"] --> MIG
CI["ci_full_test.sh"] --> SCRIPTS
```

**Diagram sources**
- [V7__add_pgvector_and_product_embeddings.sql:1-200](file://api-gateway/src/main/resources/db/migration/V7__add_pgvector_and_product_embeddings.sql#L1-L200)
- [V8__add_product_fts.sql:1-200](file://api-gateway/src/main/resources/db/migration/V8__add_product_fts.sql#L1-L200)
- [V9__add_product_embeddings_hnsw_index_concurrently.sql:1-48](file://api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql#L1-L48)
- [db.py:1-420](file://ai-service/app/db.py#L1-L420)
- [main.py:1620-1695](file://ai-service/app/main.py#L1620-L1695)
- [worker.py:151-180](file://ai-service/app/worker.py#L151-L180)
- [ensure_vector_index.sh:1-79](file://scripts/db/ensure_vector_index.sh#L1-L79)
- [ci_full_test.sh:100-124](file://ci_full_test.sh#L100-L124)

**Section sources**
- [db.py:1-420](file://ai-service/app/db.py#L1-L420)
- [main.py:1620-1695](file://ai-service/app/main.py#L1620-L1695)
- [worker.py:151-180](file://ai-service/app/worker.py#L151-L180)
- [ensure_vector_index.sh:1-79](file://scripts/db/ensure_vector_index.sh#L1-L79)
- [ci_full_test.sh:100-124](file://ci_full_test.sh#L100-L124)

## Performance Considerations
- Use batch embedding and upsert to reduce I/O overhead.
- Tune HNSW parameters (m, ef_construction) for recall and latency balance.
- Maintain statistics with ANALYZE after large batch operations.
- Leverage hybrid search with RRF to improve precision by combining vector and text signals.
- Cache hybrid search results to reduce repeated computation.

[No sources needed since this section provides general guidance]

## Troubleshooting Guide
Common issues and resolutions:
- Invalid HNSW index:
  - Symptom: Slow or failing similarity queries.
  - Action: Run the index repair script; it drops invalid indexes, rebuilds concurrently, and analyzes the table.
- CI failures on index creation:
  - Symptom: Migration blocked or index not ready.
  - Action: Ensure the post-deployment script runs; CI validates and repairs automatically.
- Cache failures:
  - Symptom: Elevated latency due to repeated recomputation.
  - Action: Verify Redis connectivity; the system degrades gracefully to live search on errors.
- Offline parity checks:
  - Use the comparison script to validate pgvector parity against a reference backend before switching reads.

**Section sources**
- [ensure_vector_index.sh:27-79](file://scripts/db/ensure_vector_index.sh#L27-L79)
- [ci_full_test.sh:100-124](file://ci_full_test.sh#L100-L124)
- [test_hybrid_search_cache.py:1-70](file://ai-service/test_hybrid_search_cache.py#L1-L70)
- [compare_chroma_vs_pgvector.py:1-80](file://ai-service/scripts/compare_chroma_vs_pgvector.py#L1-L80)

## Conclusion
SmartTijara’s vector database leverages pgvector with robust embedding pipelines, HNSW indexing, and hybrid search capabilities. The system is designed for multi-tenancy, scalability, and operational resilience, with automated index maintenance and caching to optimize performance and reliability.

[No sources needed since this section summarizes without analyzing specific files]

## Appendices

### Example Queries and Scoring
- Vector similarity query: Orders by cosine distance between query and stored embeddings, filtered by seller_id, returning top-k product identifiers.
- Hybrid search: Combines vector similarity and FTS using RRF to produce a fused ranking.
- FTS configuration: Full-text indexes and configurations are established by the FTS migration.

**Section sources**
- [db.py:345-375](file://ai-service/app/db.py#L345-L375)
- [V8__add_product_fts.sql:1-200](file://api-gateway/src/main/resources/db/migration/V8__add_product_fts.sql#L1-L200)

### Embedding Refresh Procedures
- Single item: If content_hash differs, recompute embedding and upsert.
- Batch item: Precompute hashes, filter unchanged items, compute embeddings for changed items, and persist in a single upsert.
- Worker: Streams ingestion events, computes embeddings in batches, and persists results.

**Section sources**
- [db.py:236-304](file://ai-service/app/db.py#L236-L304)
- [worker.py:151-180](file://ai-service/app/worker.py#L151-L180)

### Index Rebuilding and Monitoring
- Rebuild: Concurrent HNSW index creation with controlled parameters; ANALYZE afterward.
- Monitor: CI validation checks index validity and repairs as needed; scripts report final status.

**Section sources**
- [ensure_vector_index.sh:62-79](file://scripts/db/ensure_vector_index.sh#L62-L79)
- [ci_full_test.sh:100-124](file://ci_full_test.sh#L100-L124)