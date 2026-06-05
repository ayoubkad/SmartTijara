# Database & Vector Store Integration

<cite>
**Referenced Files in This Document**
- [db.py](file://ai-service/app/db.py)
- [main.py](file://ai-service/app/main.py)
- [backfill_embeddings.py](file://ai-service/scripts/backfill_embeddings.py)
- [compare_chroma_vs_pgvector.py](file://ai-service/scripts/compare_chroma_vs_pgvector.py)
- [test_hybrid_search_cache.py](file://ai-service/test_hybrid_search_cache.py)
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [V7__add_pgvector_and_product_embeddings.sql](file://api-gateway/src/main/resources/db/migration/V7__add_pgvector_and_product_embeddings.sql)
- [V8__add_product_fts.sql](file://api-gateway/src/main/resources/db/migration/V8__add_product_fts.sql)
- [V9__add_product_embeddings_hnsw_index_concurrently.sql](file://api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql)
- [init-extensions.sql](file://postgres-init/init-extensions.sql)
- [ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)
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
This document explains the Database & Vector Store Integration built around PostgreSQL with pgvector extensions. It covers connection pooling, vector store configuration, embedding generation and storage, similarity search, hybrid search combining vector and full-text search, migration strategies, backfill scripts, comparison utilities, and search caching. It also documents the relationship with AI inference and provides guidance for configuration, indexing, and troubleshooting.

## Project Structure
The vector integration spans two primary areas:
- AI Service (Python): Implements embedding generation, pgvector-backed vector store, hybrid search, and search caching.
- API Gateway (Java/Spring Boot): Provides database migrations and runtime configuration for PostgreSQL/pgvector.

```mermaid
graph TB
subgraph "AI Service (Python)"
A["app/db.py<br/>Embedding model, PostgresDB, PgVectorStore"]
B["app/main.py<br/>Hybrid search orchestration, Redis cache"]
C["scripts/backfill_embeddings.py<br/>Embedding backfill"]
D["scripts/compare_chroma_vs_pgvector.py<br/>Parity checks"]
E["test_hybrid_search_cache.py<br/>Cache behavior tests"]
end
subgraph "API Gateway (Java)"
F["application.yml<br/>Runtime config"]
G["db/migration/<br/>PostgreSQL migrations"]
end
A --> B
C --> A
D --> A
E --> B
F --> A
G --> A
```

**Diagram sources**
- [db.py:1-420](file://ai-service/app/db.py#L1-L420)
- [main.py:1821-1848](file://ai-service/app/main.py#L1821-L1848)
- [backfill_embeddings.py](file://ai-service/scripts/backfill_embeddings.py)
- [compare_chroma_vs_pgvector.py:1-80](file://ai-service/scripts/compare_chroma_vs_pgvector.py#L1-L80)
- [test_hybrid_search_cache.py:1-70](file://ai-service/test_hybrid_search_cache.py#L1-L70)
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [V7__add_pgvector_and_product_embeddings.sql](file://api-gateway/src/main/resources/db/migration/V7__add_pgvector_and_product_embeddings.sql)
- [V8__add_product_fts.sql](file://api-gateway/src/main/resources/db/migration/V8__add_product_fts.sql)
- [V9__add_product_embeddings_hnsw_index_concurrently.sql](file://api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql)

**Section sources**
- [db.py:1-420](file://ai-service/app/db.py#L1-L420)
- [main.py:1821-1848](file://ai-service/app/main.py#L1821-L1848)
- [application.yml](file://api-gateway/src/main/resources/application.yml)

## Core Components
- Embedding Model and Executors: SentenceTransformer model with CPU/MPS device selection and thread-pool batching for embedding generation.
- PostgresDB: Asynchronous connection pooling via asyncpg with pgvector codec registration.
- PgVectorStore: Vector store abstraction backed by PostgreSQL/pgvector, supporting upsert, deletion, semantic search, and hybrid search.
- Hybrid Search: Combines vector similarity and full-text search using Reciprocal Rank Fusion (RRF).
- Search Cache: Redis-backed ephemeral cache for hybrid search results with TTL and graceful degradation on Redis failure.
- Backfill Scripts: Batch embedding generation and persistence for existing product catalogs.
- Migration Suite: Adds pgvector extension, product_embeddings table, FTS columns, and HNSW index creation.

**Section sources**
- [db.py:1-420](file://ai-service/app/db.py#L1-L420)
- [main.py:1821-1848](file://ai-service/app/main.py#L1821-L1848)
- [backfill_embeddings.py](file://ai-service/scripts/backfill_embeddings.py)
- [compare_chroma_vs_pgvector.py:1-80](file://ai-service/scripts/compare_chroma_vs_pgvector.py#L1-L80)
- [test_hybrid_search_cache.py:1-70](file://ai-service/test_hybrid_search_cache.py#L1-L70)
- [V7__add_pgvector_and_product_embeddings.sql](file://api-gateway/src/main/resources/db/migration/V7__add_pgvector_and_product_embeddings.sql)
- [V8__add_product_fts.sql](file://api-gateway/src/main/resources/db/migration/V8__add_product_fts.sql)
- [V9__add_product_embeddings_hnsw_index_concurrently.sql](file://api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql)

## Architecture Overview
The system integrates AI inference (embedding generation) with a relational database (PostgreSQL) enhanced by pgvector for vector similarity and full-text search. Hybrid search leverages both modalities and caches results for performance.

```mermaid
sequenceDiagram
participant Client as "Client"
participant Main as "app/main.py"
participant Cache as "Redis Cache"
participant Vector as "PgVectorStore"
participant Postgres as "PostgresDB"
participant DB as "PostgreSQL"
Client->>Main : "search_store(search_query)"
Main->>Cache : "get(cache_key)"
alt "Cache hit"
Cache-->>Main : "cached product_ids"
else "Cache miss"
Main->>Vector : "hybrid_search(query, seller_id)"
Vector->>Postgres : "ensure_pool()"
Postgres-->>Vector : "pool ready"
Vector->>Vector : "encode_query()"
Vector->>DB : "vector similarity (LIMIT 20)"
Vector->>DB : "full-text search (LIMIT 20)"
DB-->>Vector : "results"
Vector-->>Main : "RRF fused product_ids"
Main->>Cache : "set(cache_key, product_ids, TTL)"
end
Main-->>Client : "product_ids"
```

**Diagram sources**
- [main.py:1821-1848](file://ai-service/app/main.py#L1821-L1848)
- [db.py:365-414](file://ai-service/app/db.py#L365-L414)

## Detailed Component Analysis

### Database Connection Pooling (PostgresDB)
- Uses asyncpg to create a connection pool with configurable min/max sizes.
- Registers pgvector vector type codec during pool initialization.
- Provides safe acquisition and error handling for downstream operations.
- Includes a method to fetch product details by IDs from the relational products table.

```mermaid
classDiagram
class PostgresDB {
+pool
+ensure_pool()
+get_products_by_ids(product_ids) List[Dict]
+close()
-_ensure_pool()
-_register_codecs(conn)
}
```

**Diagram sources**
- [db.py:148-213](file://ai-service/app/db.py#L148-L213)

**Section sources**
- [db.py:148-213](file://ai-service/app/db.py#L148-L213)

### Vector Store Configuration (PgVectorStore)
- Wraps PostgresDB to provide vector operations.
- Upsert supports single and batch operations with content hash deduplication to avoid redundant embeddings.
- Deletion removes embeddings for a given product.
- Semantic search computes query embeddings and retrieves top-K similar items using vector distance.
- Hybrid search combines vector similarity and full-text search using RRF with TOP-N sampling from each modality.

```mermaid
classDiagram
class PgVectorStore {
-_postgres : PostgresDB
+upsert_product(seller_id, product_id, content, metadata, embedding)
+upsert_products_batch(items, embeddings)
+delete_product(seller_id, product_id)
+semantic_search(query, seller_id) List[str]
+hybrid_search(query, seller_id, top_k) List[str]
}
PgVectorStore --> PostgresDB : "uses"
```

**Diagram sources**
- [db.py:219-414](file://ai-service/app/db.py#L219-L414)

**Section sources**
- [db.py:219-414](file://ai-service/app/db.py#L219-L414)

### Embedding Generation and Storage
- Embedding model: multilingual E5-based model with passage/query prefixes and normalization.
- Thread-pool executor controls concurrency and batch size for efficient embedding computation.
- Content hashing ensures only changed content is re-embedded.
- Upsert persists embeddings into product_embeddings table with seller/product identifiers and content hash.

```mermaid
flowchart TD
Start(["Upsert Entry"]) --> Hash["Compute content hash"]
Hash --> Exists{"Existing hash matches?"}
Exists --> |Yes| Skip["Skip embedding generation"]
Exists --> |No| Batch["Prepare texts for embedding"]
Batch --> Encode["Encode passages (batch)"]
Encode --> Persist["Insert/update product_embeddings"]
Skip --> Done(["Done"])
Persist --> Done
```

**Diagram sources**
- [db.py:79-80](file://ai-service/app/db.py#L79-L80)
- [db.py:276-304](file://ai-service/app/db.py#L276-L304)
- [db.py:300-333](file://ai-service/app/db.py#L300-L333)

**Section sources**
- [db.py:29-76](file://ai-service/app/db.py#L29-L76)
- [db.py:79-80](file://ai-service/app/db.py#L79-L80)
- [db.py:276-333](file://ai-service/app/db.py#L276-L333)

### Similarity Search Operations
- Query embedding is generated and used with the PostgreSQL vector operator to order by distance.
- Results are constrained by seller scope and capped by a small limit suitable for downstream retrieval.

```mermaid
sequenceDiagram
participant VS as "PgVectorStore"
participant PG as "PostgresDB"
participant DB as "PostgreSQL"
VS->>PG : "ensure_pool()"
PG-->>VS : "pool ready"
VS->>VS : "encode_query()"
VS->>DB : "SELECT ... ORDER BY embedding <=> ? LIMIT ?"
DB-->>VS : "product_id rows"
VS-->>VS : "return product_ids"
```

**Diagram sources**
- [db.py:345-363](file://ai-service/app/db.py#L345-L363)

**Section sources**
- [db.py:345-363](file://ai-service/app/db.py#L345-L363)

### Hybrid Search (Vector + Full-Text)
- Computes query embedding for vector search and uses PostgreSQL full-text search with websearch.
- Applies RRF fusion to combine ranked lists from both modalities.
- Limits each branch to a generous top-N to maximize overlap for fusion.

```mermaid
flowchart TD
Q["Query"] --> E["Encode query embedding"]
E --> V["Top-20 Vector Similarity"]
Q --> F["Full-Text Search (websearch)"]
F --> FT["Top-20 FTS Matches"]
V --> RRF["Reciprocal Rank Fusion"]
FT --> RRF
RRF --> K["Top-K Final Ranking"]
```

**Diagram sources**
- [db.py:365-414](file://ai-service/app/db.py#L365-L414)

**Section sources**
- [db.py:365-414](file://ai-service/app/db.py#L365-L414)

### Search Cache Management
- Redis cache stores hybrid search results keyed by normalized query and seller.
- TTL governs freshness; cache misses trigger live computation and write-back.
- Graceful degradation occurs when Redis is unavailable (fallback to live search).

```mermaid
sequenceDiagram
participant Main as "app/main.py"
participant Cache as "Redis"
participant Vector as "PgVectorStore"
Main->>Cache : "get(normalized_key)"
alt "hit"
Cache-->>Main : "cached_ids"
else "miss"
Main->>Vector : "hybrid_search()"
Vector-->>Main : "live_ids"
Main->>Cache : "set(key, live_ids, TTL)"
end
```

**Diagram sources**
- [main.py:1821-1848](file://ai-service/app/main.py#L1821-L1848)
- [test_hybrid_search_cache.py:21-55](file://ai-service/test_hybrid_search_cache.py#L21-L55)

**Section sources**
- [main.py:1821-1848](file://ai-service/app/main.py#L1821-L1848)
- [test_hybrid_search_cache.py:1-70](file://ai-service/test_hybrid_search_cache.py#L1-L70)

### Database Schema for Products with Embeddings
- product_embeddings table stores seller_id, product_id, content_hash, and embedding vectors.
- products table includes FTS columns and indexes to support hybrid search.
- HNSW index on embeddings enables efficient approximate nearest neighbor search.

```mermaid
erDiagram
PRODUCTS {
uuid id PK
uuid seller_id FK
string name
numeric price
integer stock_quantity
text description
string category
tsvector fts
}
PRODUCT_EMBEDDINGS {
uuid product_id PK
uuid seller_id
varchar content_hash
vector embedding
}
PRODUCTS ||--o{ PRODUCT_EMBEDDINGS : "has embeddings"
```

**Diagram sources**
- [V7__add_pgvector_and_product_embeddings.sql](file://api-gateway/src/main/resources/db/migration/V7__add_pgvector_and_product_embeddings.sql)
- [V8__add_product_fts.sql](file://api-gateway/src/main/resources/db/migration/V8__add_product_fts.sql)
- [V9__add_product_embeddings_hnsw_index_concurrently.sql](file://api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql)

**Section sources**
- [V7__add_pgvector_and_product_embeddings.sql](file://api-gateway/src/main/resources/db/migration/V7__add_pgvector_and_product_embeddings.sql)
- [V8__add_product_fts.sql](file://api-gateway/src/main/resources/db/migration/V8__add_product_fts.sql)
- [V9__add_product_embeddings_hnsw_index_concurrently.sql](file://api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql)

### Vector Index Management
- HNSW index creation is performed concurrently to minimize downtime.
- Utility script ensures index presence and health.
- Extension initialization script loads pgvector and trigram support.

```mermaid
flowchart TD
Init["Load Extensions (init-extensions.sql)"] --> Create["Create product_embeddings + FTS"]
Create --> Index["Create HNSW Index Concurrently"]
Index --> Verify["ensure_vector_index.sh validates index"]
```

**Diagram sources**
- [init-extensions.sql](file://postgres-init/init-extensions.sql)
- [V9__add_product_embeddings_hnsw_index_concurrently.sql](file://api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql)
- [ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)

**Section sources**
- [init-extensions.sql](file://postgres-init/init-extensions.sql)
- [ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)
- [V9__add_product_embeddings_hnsw_index_concurrently.sql](file://api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql)

### Embedding Backfill Scripts
- Batch computes embeddings for existing products and writes them to product_embeddings.
- Integrates with PostgresDB to persist vectors efficiently.

**Section sources**
- [backfill_embeddings.py](file://ai-service/scripts/backfill_embeddings.py)

### Vector Comparison Utilities
- Compares results between ChromaDB and pgvector for parity checks.
- Samples sellers and queries to compute overlap statistics before switching reads to pgvector.

**Section sources**
- [compare_chroma_vs_pgvector.py:1-80](file://ai-service/scripts/compare_chroma_vs_pgvector.py#L1-L80)

### Database Migration Strategies
- Migrations add pgvector extension, product_embeddings table, FTS columns, and HNSW index.
- Concurrent index creation minimizes lock contention.
- Versioned migrations ensure reproducible schema evolution.

**Section sources**
- [V7__add_pgvector_and_product_embeddings.sql](file://api-gateway/src/main/resources/db/migration/V7__add_pgvector_and_product_embeddings.sql)
- [V8__add_product_fts.sql](file://api-gateway/src/main/resources/db/migration/V8__add_product_fts.sql)
- [V9__add_product_embeddings_hnsw_index_concurrently.sql](file://api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql)

### Implementation Details for Product Retrieval, Updates, and Search
- Product retrieval uses PostgresDB to fetch product details by IDs for display after search.
- Embedding updates leverage content hash comparisons to avoid redundant work.
- Hybrid search orchestrator coordinates cache, vector store, and Redis fallback.

**Section sources**
- [db.py:181-205](file://ai-service/app/db.py#L181-L205)
- [db.py:276-333](file://ai-service/app/db.py#L276-L333)
- [main.py:1821-1848](file://ai-service/app/main.py#L1821-L1848)

## Dependency Analysis
- AI Service depends on asyncpg, pgvector, SentenceTransformer, and Redis.
- API Gateway manages database schema and runtime configuration.
- Vector operations depend on pgvector extension and HNSW index.

```mermaid
graph LR
ST["SentenceTransformer"] --> DB["app/db.py"]
APG["asyncpg + pgvector"] --> DB
REDIS["Redis"] --> MAIN["app/main.py"]
DB --> PG["PostgreSQL"]
MAIN --> PG
MIG["Migrations"] --> PG
```

**Diagram sources**
- [db.py:1-420](file://ai-service/app/db.py#L1-L420)
- [main.py:1821-1848](file://ai-service/app/main.py#L1821-L1848)
- [application.yml](file://api-gateway/src/main/resources/application.yml)

**Section sources**
- [db.py:1-420](file://ai-service/app/db.py#L1-L420)
- [main.py:1821-1848](file://ai-service/app/main.py#L1821-L1848)
- [application.yml](file://api-gateway/src/main/resources/application.yml)

## Performance Considerations
- Connection pooling: Tune min/max pool sizes according to workload and instance capacity.
- Embedding batching: Adjust batch size and worker count for throughput vs latency balance.
- Index tuning: HNSW parameters (ef_construction, m) impact recall and build time; monitor query latency and accuracy.
- Hybrid search limits: Sampling top-20 from each modality balances cost and quality.
- Cache TTL: Align with query volatility and freshness requirements; ensure Redis availability for optimal performance.

## Troubleshooting Guide
- pgvector codec registration failures: Verify extension installation and permissions; check logs for codec registration warnings.
- Missing HNSW index: Run ensure_vector_index.sh and confirm migration completion.
- Redis unavailability: Expect graceful degradation to live search; monitor cache miss rates.
- Slow hybrid search: Review index statistics, adjust sampling limits, and validate embedding model performance.
- Embedding backfill stalls: Confirm Postgres connectivity, pool size, and disk space for temporary operations.

**Section sources**
- [db.py:174-179](file://ai-service/app/db.py#L174-L179)
- [ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)
- [test_hybrid_search_cache.py:58-70](file://ai-service/test_hybrid_search_cache.py#L58-L70)

## Conclusion
The integration leverages PostgreSQL with pgvector to deliver scalable vector similarity and hybrid search. Robust embedding pipelines, careful indexing, and intelligent caching yield responsive search experiences while maintaining reliability through graceful fallbacks and thorough testing.

## Appendices

### Usage Examples for Vector Search Operations
- Semantic search: Compute query embedding and order by vector distance within a seller scope.
- Hybrid search: Combine vector similarity and full-text search using RRF with top-N sampling.
- Cache-first hybrid search: Retrieve cached results keyed by normalized query and seller; refresh on miss.

**Section sources**
- [db.py:345-363](file://ai-service/app/db.py#L345-L363)
- [db.py:365-414](file://ai-service/app/db.py#L365-L414)
- [main.py:1821-1848](file://ai-service/app/main.py#L1821-L1848)
- [test_hybrid_search_cache.py:21-55](file://ai-service/test_hybrid_search_cache.py#L21-L55)

### Relationship with AI Inference
- Embedding model runs locally with CPU/MPS acceleration; batching and threading optimize throughput.
- Backfill scripts integrate embedding generation with persistent storage for historical data.

**Section sources**
- [db.py:29-76](file://ai-service/app/db.py#L29-L76)
- [backfill_embeddings.py](file://ai-service/scripts/backfill_embeddings.py)

### Database Configuration and Environment Variables
- Postgres connection and pool sizing are controlled via environment variables.
- Ensure pgvector extension is loaded and HNSW index exists.

**Section sources**
- [db.py:158-167](file://ai-service/app/db.py#L158-L167)
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [init-extensions.sql](file://postgres-init/init-extensions.sql)