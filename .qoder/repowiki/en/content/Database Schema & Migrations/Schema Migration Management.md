# Schema Migration Management

<cite>
**Referenced Files in This Document**
- [V1__init_schema.sql](file://api-gateway/src/main/resources/db/migration/V1__init_schema.sql)
- [V2__add_sellers_table.sql](file://api-gateway/src/main/resources/db/migration/V2__add_sellers_table.sql)
- [V3__add_seller_plan.sql](file://api-gateway/src/main/resources/db/migration/V3__add_seller_plan.sql)
- [V4__add_product_ai_status.sql](file://api-gateway/src/main/resources/db/migration/V4__add_product_ai_status.sql)
- [V5__add_product_cover_image_url.sql](file://api-gateway/src/main/resources/db/migration/V5__add_product_cover_image_url.sql)
- [V6__add_seller_personal_phone.sql](file://api-gateway/src/main/resources/db/migration/V6__add_seller_personal_phone.sql)
- [V7__add_pgvector_and_product_embeddings.sql](file://api-gateway/src/main/resources/db/migration/V7__add_pgvector_and_product_embeddings.sql)
- [V8__add_product_fts.sql](file://api-gateway/src/main/resources/db/migration/V8__add_product_fts.sql)
- [V9__add_product_embeddings_hnsw_index_concurrently.sql](file://api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql)
- [V10__add_seller_custom_prompt.sql](file://api-gateway/src/main/resources/db/migration/V10__add_seller_custom_prompt.sql)
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [docker-compose.yml](file://docker-compose.yml)
- [docker-compose.prod.yml](file://docker-compose.prod.yml)
- [init-extensions.sql](file://postgres-init/init-extensions.sql)
- [ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)
- [FlywayV3MigrationTest.java](file://api-gateway/src/test/java/com/smarttijara/migration/FlywayV3MigrationTest.java)
- [PgVectorPostgresContainer.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/PgVectorPostgresContainer.java)
- [TestFlywayPostgresConfiguration.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/TestFlywayPostgresConfiguration.java)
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
This document explains SmartTijara’s database migration management system built on Flyway for PostgreSQL schema evolution. It covers migration file structure, naming conventions, execution order, and the lifecycle of schema changes from initial setup to advanced features such as vector embeddings and full-text search. It also documents the relationship between SQL migration files and database initialization scripts, rollback strategies, conflict resolution, production deployment procedures, Docker initialization integration, and testing/validation practices.

## Project Structure
Flyway migrations are stored under the API gateway module’s resource directory and executed automatically by the Flyway engine during application startup. Supporting infrastructure includes Docker Compose configurations, a Postgres extensions initialization script, and a post-deployment vector index script. Tests validate migration behavior against a containerized Postgres with pgvector support.

```mermaid
graph TB
subgraph "Application Resources"
A["db/migration<br/>Flyway SQL migrations"]
B["application.yml<br/>Flyway configuration"]
end
subgraph "Docker Infrastructure"
C["docker-compose.yml<br/>Dev stack"]
D["docker-compose.prod.yml<br/>Prod stack"]
E["postgres-init/init-extensions.sql<br/>Preload extensions"]
F["scripts/db/ensure_vector_index.sh<br/>Post-deploy vector index"]
end
subgraph "Runtime Behavior"
G["PostgreSQL Container"]
H["Flyway Engine"]
end
A --> H
B --> H
C --> G
D --> G
E --> G
F --> G
H --> G
```

**Diagram sources**
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [docker-compose.yml](file://docker-compose.yml)
- [docker-compose.prod.yml](file://docker-compose.prod.yml)
- [init-extensions.sql](file://postgres-init/init-extensions.sql)
- [ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)

**Section sources**
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [docker-compose.yml](file://docker-compose.yml)
- [docker-compose.prod.yml](file://docker-compose.prod.yml)
- [init-extensions.sql](file://postgres-init/init-extensions.sql)
- [ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)

## Core Components
- Flyway SQL migrations: Versioned SQL scripts placed under the Flyway migration directory, each adding or modifying schema objects.
- Flyway configuration: Application configuration that enables and configures Flyway behavior.
- Docker initialization: Dev and prod stacks that provision PostgreSQL with required extensions and run migrations.
- Post-deployment scripts: Vector index creation for production-grade concurrency and safety.
- Tests: Validation of migration behavior against a containerized Postgres with pgvector.

Key migration files and their roles:
- V1: Initial schema with products table and basic indexes.
- V2: Sellers table and unique index on email.
- V3: Adds plan column and index to sellers.
- V4: Adds AI ingestion metadata columns and partial index to products.
- V5: Adds cover image URL to products.
- V6: Adds personal phone to sellers.
- V7: Introduces pgvector extension and product_embeddings table with triggers and tenant integrity constraints.
- V8: Adds full-text search (FTS) tsvector column, GIN index, and trigger to populate it.
- V9: Creates HNSW index on product_embeddings using concurrent index creation for production safety.
- V10: Adds custom prompt column to sellers.

**Section sources**
- [V1__init_schema.sql](file://api-gateway/src/main/resources/db/migration/V1__init_schema.sql)
- [V2__add_sellers_table.sql](file://api-gateway/src/main/resources/db/migration/V2__add_sellers_table.sql)
- [V3__add_seller_plan.sql](file://api-gateway/src/main/resources/db/migration/V3__add_seller_plan.sql)
- [V4__add_product_ai_status.sql](file://api-gateway/src/main/resources/db/migration/V4__add_product_ai_status.sql)
- [V5__add_product_cover_image_url.sql](file://api-gateway/src/main/resources/db/migration/V5__add_product_cover_image_url.sql)
- [V6__add_seller_personal_phone.sql](file://api-gateway/src/main/resources/db/migration/V6__add_seller_personal_phone.sql)
- [V7__add_pgvector_and_product_embeddings.sql](file://api-gateway/src/main/resources/db/migration/V7__add_pgvector_and_product_embeddings.sql)
- [V8__add_product_fts.sql](file://api-gateway/src/main/resources/db/migration/V8__add_product_fts.sql)
- [V9__add_product_embeddings_hnsw_index_concurrently.sql](file://api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql)
- [V10__add_seller_custom_prompt.sql](file://api-gateway/src/main/resources/db/migration/V10__add_seller_custom_prompt.sql)

## Architecture Overview
The migration pipeline integrates Flyway with Dockerized PostgreSQL, ensuring schema evolution aligns with application startup. Extensions are preloaded in development and production, while vector index creation is deferred to a post-deployment step for zero-downtime guarantees.

```mermaid
sequenceDiagram
participant Dev as "Developer"
participant App as "API Gateway (Spring Boot)"
participant FW as "Flyway Engine"
participant DB as "PostgreSQL"
Dev->>App : Start application
App->>FW : Initialize Flyway with configuration
FW->>DB : Connect to database
FW->>DB : Check schema history
FW->>DB : Apply pending migrations in version order
DB-->>FW : Report applied migrations
FW-->>App : Migration complete
App-->>Dev : Application ready
```

**Diagram sources**
- [application.yml](file://api-gateway/src/main/resources/application.yml)

## Detailed Component Analysis

### Migration Naming Conventions and Execution Order
- Naming pattern: V{version}__{description}.sql
- Execution order: Migrations are sorted numerically by version. Each script is idempotent where applicable and designed to be safe for repeated runs.
- Example sequence:
  - V1 → V2 → V3 → V4 → V5 → V6 → V7 → V8 → V9 → V10

**Section sources**
- [V1__init_schema.sql](file://api-gateway/src/main/resources/db/migration/V1__init_schema.sql)
- [V2__add_sellers_table.sql](file://api-gateway/src/main/resources/db/migration/V2__add_sellers_table.sql)
- [V3__add_seller_plan.sql](file://api-gateway/src/main/resources/db/migration/V3__add_seller_plan.sql)
- [V4__add_product_ai_status.sql](file://api-gateway/src/main/resources/db/migration/V4__add_product_ai_status.sql)
- [V5__add_product_cover_image_url.sql](file://api-gateway/src/main/resources/db/migration/V5__add_product_cover_image_url.sql)
- [V6__add_seller_personal_phone.sql](file://api-gateway/src/main/resources/db/migration/V6__add_seller_personal_phone.sql)
- [V7__add_pgvector_and_product_embeddings.sql](file://api-gateway/src/main/resources/db/migration/V7__add_pgvector_and_product_embeddings.sql)
- [V8__add_product_fts.sql](file://api-gateway/src/main/resources/db/migration/V8__add_product_fts.sql)
- [V9__add_product_embeddings_hnsw_index_concurrently.sql](file://api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql)
- [V10__add_seller_custom_prompt.sql](file://api-gateway/src/main/resources/db/migration/V10__add_seller_custom_prompt.sql)

### Initial Schema Setup (V1)
- Purpose: Establish the foundational products table with primary keys, foreign keys, and indexes.
- Impact: Provides the base schema for product catalog management.

**Section sources**
- [V1__init_schema.sql](file://api-gateway/src/main/resources/db/migration/V1__init_schema.sql)

### Table Additions and Index Creation (V2–V6)
- V2: Adds sellers table and enforces unique email.
- V3: Adds plan column to sellers and creates an index for filtering.
- V4: Adds AI ingestion metadata columns to products and a partial index for reconciliation efficiency.
- V5: Adds optional cover image URL to products.
- V6: Adds personal phone to sellers.

**Section sources**
- [V2__add_sellers_table.sql](file://api-gateway/src/main/resources/db/migration/V2__add_sellers_table.sql)
- [V3__add_seller_plan.sql](file://api-gateway/src/main/resources/db/migration/V3__add_seller_plan.sql)
- [V4__add_product_ai_status.sql](file://api-gateway/src/main/resources/db/migration/V4__add_product_ai_status.sql)
- [V5__add_product_cover_image_url.sql](file://api-gateway/src/main/resources/db/migration/V5__add_product_cover_image_url.sql)
- [V6__add_seller_personal_phone.sql](file://api-gateway/src/main/resources/db/migration/V6__add_seller_personal_phone.sql)

### Feature Enhancements: Vector Embeddings and Full-Text Search (V7–V8)
- V7: Ensures pgvector extension, creates product_embeddings table, and adds triggers and tenant integrity constraints. Includes guidance for model evolution.
- V8: Adds FTS tsvector column, GIN index, and a trigger to maintain FTS on insert/update. Backfills existing data.

```mermaid
flowchart TD
Start(["Migration V8 Entry"]) --> CheckColumn["Check if 'fts' column exists"]
CheckColumn --> Exists{"Column exists?"}
Exists --> |No| AddColumn["Add 'fts' tsvector column"]
Exists --> |Yes| SkipAdd["Skip add column"]
AddColumn --> CreateGIN["Create GIN index on 'fts'"]
SkipAdd --> CreateGIN
CreateGIN --> CreateTrigger["Create trigger function to update 'fts'"]
CreateTrigger --> AttachTrigger["Attach trigger on products INSERT/UPDATE"]
AttachTrigger --> Backfill["Backfill existing data by touching 'updated_at'"]
Backfill --> End(["Migration V8 Exit"])
```

**Diagram sources**
- [V8__add_product_fts.sql](file://api-gateway/src/main/resources/db/migration/V8__add_product_fts.sql)

**Section sources**
- [V7__add_pgvector_and_product_embeddings.sql](file://api-gateway/src/main/resources/db/migration/V7__add_pgvector_and_product_embeddings.sql)
- [V8__add_product_fts.sql](file://api-gateway/src/main/resources/db/migration/V8__add_product_fts.sql)

### Production-Grade Vector Index Creation (V9)
- Purpose: Create HNSW index on product_embeddings using concurrent index creation to avoid downtime.
- Safety checks: Drops invalid indexes, skips creation on non-empty tables, and defers heavy work to a post-deployment script for populated environments.

```mermaid
flowchart TD
Start(["Migration V9 Entry"]) --> DropInvalid["Drop invalid HNSW index if exists"]
DropInvalid --> CheckEmpty{"Is product_embeddings empty?"}
CheckEmpty --> |Yes| CreateIndex["Create HNSW index (non-concurrent)"]
CheckEmpty --> |No| SkipCreate["Skip creation in Flyway"]
CreateIndex --> Analyze["ANALYZE table"]
Analyze --> Notice1["Raise notice about index creation"]
SkipCreate --> Notice2["Raise notice about skipping creation"]
Notice1 --> End(["Migration V9 Exit"])
Notice2 --> End
```

**Diagram sources**
- [V9__add_product_embeddings_hnsw_index_concurrently.sql](file://api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql)

**Section sources**
- [V9__add_product_embeddings_hnsw_index_concurrently.sql](file://api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql)

### Additional Columns and Features (V10+)
- V10: Adds custom prompt column to sellers for personalized AI behavior.

**Section sources**
- [V10__add_seller_custom_prompt.sql](file://api-gateway/src/main/resources/db/migration/V10__add_seller_custom_prompt.sql)

### Relationship Between SQL Migration Files and Initialization Scripts
- Preloading extensions: The Postgres initialization script ensures required extensions are available before Flyway runs.
- Post-deployment vector index: A dedicated shell script performs concurrent index creation in production to minimize downtime.

```mermaid
graph LR
Init["init-extensions.sql"] --> PG["PostgreSQL"]
PG --> Flyway["Flyway Migrations"]
Flyway --> Migs["SQL Migrations (V1..V10)"]
PG --> PostIdx["ensure_vector_index.sh"]
PostIdx --> Migs
```

**Diagram sources**
- [init-extensions.sql](file://postgres-init/init-extensions.sql)
- [ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)

**Section sources**
- [init-extensions.sql](file://postgres-init/init-extensions.sql)
- [ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)

### Rollback Strategies and Conflict Resolution
- Rollback strategy: Flyway supports rollback for selected migrations. For irreversible steps (e.g., concurrent index creation), prefer downgrading to a prior version and reapplying incremental changes.
- Conflict resolution:
  - Idempotency: Many steps use conditional DDL (e.g., “CREATE EXTENSION IF NOT EXISTS”, “CREATE INDEX IF NOT EXISTS”) to tolerate retries.
  - Triggers and indexes: Dropping and recreating triggers/indexes prevents conflicts across repeated runs.
  - Tenant integrity: Unique constraints on (seller_id, product_id) prevent cross-tenant data overwrite.

**Section sources**
- [V7__add_pgvector_and_product_embeddings.sql](file://api-gateway/src/main/resources/db/migration/V7__add_pgvector_and_product_embeddings.sql)
- [V8__add_product_fts.sql](file://api-gateway/src/main/resources/db/migration/V8__add_product_fts.sql)
- [V9__add_product_embeddings_hnsw_index_concurrently.sql](file://api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql)

### Production Deployment Procedures
- Pre-deployment:
  - Ensure required extensions are loaded via the initialization script.
  - Verify Flyway configuration and migration readiness.
- Deployment:
  - Run application with Flyway enabled; migrations apply automatically.
  - For populated environments, defer heavy index creation to the post-deployment script.
- Post-deployment:
  - Execute the vector index script to create HNSW index concurrently.

**Section sources**
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [docker-compose.yml](file://docker-compose.yml)
- [docker-compose.prod.yml](file://docker-compose.prod.yml)
- [ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)

### Integration Between Flyway Migrations and Docker Initialization
- Development: docker-compose provisions PostgreSQL, initializes extensions, and starts the API gateway, which applies migrations.
- Production: docker-compose.prod.yml orchestrates the same flow for production environments.

**Section sources**
- [docker-compose.yml](file://docker-compose.yml)
- [docker-compose.prod.yml](file://docker-compose.prod.yml)
- [init-extensions.sql](file://postgres-init/init-extensions.sql)

### Migration Testing and Validation
- Test container: A Postgres container with pgvector support is used for migration tests.
- Test configuration: Flyway is configured for tests to validate migration behavior.
- Example test: Validates behavior introduced in a specific migration version.

```mermaid
sequenceDiagram
participant Test as "Test Suite"
participant Container as "Postgres Container (pgvector)"
participant FW as "Flyway (Test Config)"
participant DB as "Test DB"
Test->>Container : Start container
Test->>FW : Configure Flyway for tests
FW->>DB : Connect and apply migrations
DB-->>FW : Applied migrations
FW-->>Test : Validation results
Test-->>Test : Assertions pass/fail
```

**Diagram sources**
- [FlywayV3MigrationTest.java](file://api-gateway/src/test/java/com/smarttijara/migration/FlywayV3MigrationTest.java)
- [PgVectorPostgresContainer.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/PgVectorPostgresContainer.java)
- [TestFlywayPostgresConfiguration.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/TestFlywayPostgresConfiguration.java)

**Section sources**
- [FlywayV3MigrationTest.java](file://api-gateway/src/test/java/com/smarttijara/migration/FlywayV3MigrationTest.java)
- [PgVectorPostgresContainer.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/PgVectorPostgresContainer.java)
- [TestFlywayPostgresConfiguration.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/TestFlywayPostgresConfiguration.java)

## Dependency Analysis
- Flyway depends on:
  - Database connectivity (configured in application.yml).
  - Presence of required extensions (preloaded by init-extensions.sql).
- Runtime dependencies:
  - Post-deployment vector index script complements Flyway for production safety.
- Test dependencies:
  - Containerized Postgres with pgvector for deterministic migration validation.

```mermaid
graph TB
FW["Flyway Engine"] --> CFG["application.yml"]
FW --> DB["PostgreSQL"]
INIT["init-extensions.sql"] --> DB
POST["ensure_vector_index.sh"] --> DB
TEST["Test Suite"] --> CONT["Postgres Container (pgvector)"]
CONT --> DB
```

**Diagram sources**
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [init-extensions.sql](file://postgres-init/init-extensions.sql)
- [ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)
- [PgVectorPostgresContainer.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/PgVectorPostgresContainer.java)

**Section sources**
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [init-extensions.sql](file://postgres-init/init-extensions.sql)
- [ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)
- [PgVectorPostgresContainer.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/PgVectorPostgresContainer.java)

## Performance Considerations
- Concurrent index creation: Migration V9 uses concurrent index creation for populated tables to avoid blocking writes.
- Partial indexes: V4 uses a partial index on AI ingestion status to keep index size small and query efficient.
- GIN index for FTS: V8 creates a GIN index on the tsvector column for high-performance text search.
- Trigger-based updates: V7 and V8 use triggers to maintain computed columns, ensuring consistency with minimal application overhead.

**Section sources**
- [V4__add_product_ai_status.sql](file://api-gateway/src/main/resources/db/migration/V4__add_product_ai_status.sql)
- [V8__add_product_fts.sql](file://api-gateway/src/main/resources/db/migration/V8__add_product_fts.sql)
- [V9__add_product_embeddings_hnsw_index_concurrently.sql](file://api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql)
- [V7__add_pgvector_and_product_embeddings.sql](file://api-gateway/src/main/resources/db/migration/V7__add_pgvector_and_product_embeddings.sql)

## Troubleshooting Guide
- Migration fails due to missing extension:
  - Ensure the initialization script is executed before Flyway runs.
- Concurrent index creation errors:
  - Verify the post-deployment script is executed in production.
- Conflicts with existing indexes/triggers:
  - Migrations drop and recreate indexes/triggers to ensure idempotency.
- Test failures:
  - Confirm the test container includes pgvector and Flyway is configured for tests.

**Section sources**
- [init-extensions.sql](file://postgres-init/init-extensions.sql)
- [ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)
- [V8__add_product_fts.sql](file://api-gateway/src/main/resources/db/migration/V8__add_product_fts.sql)
- [V9__add_product_embeddings_hnsw_index_concurrently.sql](file://api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql)
- [FlywayV3MigrationTest.java](file://api-gateway/src/test/java/com/smarttijara/migration/FlywayV3MigrationTest.java)

## Conclusion
SmartTijara’s migration system leverages Flyway for reliable, versioned schema evolution. Migrations are structured for idempotency and safety, with production-grade safeguards such as concurrent index creation and post-deployment scripts. Docker orchestration ensures consistent environment setup, while tests validate behavior against a containerized Postgres with pgvector. This approach balances simplicity, reliability, and scalability for ongoing feature development.

## Appendices
- Migration execution order summary:
  - V1 → V2 → V3 → V4 → V5 → V6 → V7 → V8 → V9 → V10
- Key configuration locations:
  - Flyway configuration: [application.yml](file://api-gateway/src/main/resources/application.yml)
  - Dev stack: [docker-compose.yml](file://docker-compose.yml)
  - Prod stack: [docker-compose.prod.yml](file://docker-compose.prod.yml)
  - Extension preload: [init-extensions.sql](file://postgres-init/init-extensions.sql)
  - Post-deploy vector index: [ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)
- Test references:
  - [FlywayV3MigrationTest.java](file://api-gateway/src/test/java/com/smarttijara/migration/FlywayV3MigrationTest.java)
  - [PgVectorPostgresContainer.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/PgVectorPostgresContainer.java)
  - [TestFlywayPostgresConfiguration.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/TestFlywayPostgresConfiguration.java)