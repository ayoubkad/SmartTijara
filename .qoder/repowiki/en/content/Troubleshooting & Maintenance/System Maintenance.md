# System Maintenance

<cite>
**Referenced Files in This Document**
- [ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)
- [AsyncExecutorHealthIndicator.java](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java)
- [init-extensions.sql](file://postgres-init/init-extensions.sql)
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [V7__add_pgvector_and_product_embeddings.sql](file://api-gateway/src/main/resources/db/migration/V7__add_pgvector_and_product_embeddings.sql)
- [V9__add_product_embeddings_hnsw_index_concurrently.sql](file://api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql)
- [docker-compose.yml](file://docker-compose.yml)
- [docker-compose.prod.yml](file://docker-compose.prod.yml)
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
This document provides comprehensive system maintenance procedures and optimization strategies for SmartTijara. It covers database maintenance (vector index rebuilding, table optimization, and migrations), async executor health monitoring, PostgreSQL extension management, pgvector index maintenance, performance tuning, maintenance schedules, backup and recovery, service restarts, configuration updates, zero-downtime deployments, capacity planning, monitoring, preventive maintenance, and automated maintenance scripts.

## Project Structure
SmartTijara consists of:
- API Gateway (Java/Spring Boot) with async executor health monitoring and database migrations
- AI service (Python) with embedding generation and comparison utilities
- Web Widget (Next.js) dashboard
- PostgreSQL with pgvector extension and initialization scripts
- Docker Compose configurations for local and production environments
- Automated maintenance scripts for vector index management

```mermaid
graph TB
subgraph "API Gateway"
AGW["Spring Boot App<br/>AsyncExecutorHealthIndicator.java"]
CFG["application.yml"]
MIG["Flyway Migrations<br/>V7, V9"]
end
subgraph "AI Service"
AIS["Embedding Scripts<br/>backfill_embeddings.py<br/>compare_chroma_vs_pgvector.py"]
SCR["ensure_vector_index.sh"]
end
subgraph "PostgreSQL"
EXT["init-extensions.sql"]
DB[("PostgreSQL<br/>pgvector enabled")]
end
subgraph "Runtime"
DC["docker-compose.yml"]
DCP["docker-compose.prod.yml"]
end
AGW --> CFG
AGW --> MIG
AIS --> SCR
SCR --> DB
EXT --> DB
DC --> AGW
DC --> AIS
DCP --> AGW
DCP --> AIS
```

**Diagram sources**
- [AsyncExecutorHealthIndicator.java](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java)
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [V7__add_pgvector_and_product_embeddings.sql](file://api-gateway/src/main/resources/db/migration/V7__add_pgvector_and_product_embeddings.sql)
- [V9__add_product_embeddings_hnsw_index_concurrently.sql](file://api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql)
- [ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)
- [init-extensions.sql](file://postgres-init/init-extensions.sql)
- [docker-compose.yml](file://docker-compose.yml)
- [docker-compose.prod.yml](file://docker-compose.prod.yml)

**Section sources**
- [docker-compose.yml](file://docker-compose.yml)
- [docker-compose.prod.yml](file://docker-compose.prod.yml)

## Core Components
- Vector Index Management Script: Automated maintenance for pgvector embeddings and HNSW index creation/rebuilding.
- Async Executor Health Monitoring: Spring Boot health indicator for async thread pools.
- PostgreSQL Extension Initialization: Ensures pgvector is installed and configured.
- Database Migrations: Flyway migrations adding pgvector support and HNSW index creation.
- Runtime Configurations: Application settings for async executor tuning and environment-specific overrides.

**Section sources**
- [ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)
- [AsyncExecutorHealthIndicator.java](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java)
- [init-extensions.sql](file://postgres-init/init-extensions.sql)
- [V7__add_pgvector_and_product_embeddings.sql](file://api-gateway/src/main/resources/db/migration/V7__add_pgvector_and_product_embeddings.sql)
- [V9__add_product_embeddings_hnsw_index_concurrently.sql](file://api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql)
- [application.yml](file://api-gateway/src/main/resources/application.yml)

## Architecture Overview
Maintenance-related components interact as follows:
- The async executor health indicator monitors thread pool saturation and queue depth.
- The vector index script ensures embeddings exist and rebuilds HNSW indexes.
- Migrations initialize pgvector and create optimized indexes.
- Compose files orchestrate services and volumes for local and production environments.

```mermaid
sequenceDiagram
participant Ops as "Operator"
participant Script as "ensure_vector_index.sh"
participant DB as "PostgreSQL"
participant Mig as "Flyway Migrations"
Ops->>Script : Trigger maintenance
Script->>DB : Verify pgvector extension
Script->>DB : Check embeddings presence
Script->>DB : Rebuild HNSW index (if needed)
Mig-->>DB : Apply V7 (pgvector) and V9 (HNSW concurrently)
Script-->>Ops : Report completion
```

**Diagram sources**
- [ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)
- [V7__add_pgvector_and_product_embeddings.sql](file://api-gateway/src/main/resources/db/migration/V7__add_pgvector_and_product_embeddings.sql)
- [V9__add_product_embeddings_hnsw_index_concurrently.sql](file://api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql)

## Detailed Component Analysis

### Vector Index Maintenance Script
Purpose:
- Ensure pgvector extension is installed.
- Verify product embeddings exist.
- Rebuild HNSW index concurrently to optimize similarity search performance.

Operational flow:
- Validate database connectivity and extension availability.
- Check for existing embeddings in the product table.
- Drop and recreate HNSW index concurrently to minimize downtime impact.
- Log outcomes and exit with appropriate status.

```mermaid
flowchart TD
Start(["Start"]) --> CheckExt["Check pgvector extension"]
CheckExt --> ExtOK{"Extension OK?"}
ExtOK --> |No| InstallExt["Install/Enable pgvector"]
ExtOK --> |Yes| CheckEmbeds["Check product embeddings"]
InstallExt --> CheckEmbeds
CheckEmbeds --> EmbedsOK{"Embeddings present?"}
EmbedsOK --> |No| Backfill["Backfill embeddings (via AI service)"]
EmbedsOK --> |Yes| DropIndex["Drop existing HNSW index"]
Backfill --> RebuildIdx["Rebuild HNSW index concurrently"]
DropIndex --> RebuildIdx
RebuildIdx --> Done(["Done"])
```

**Diagram sources**
- [ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)

**Section sources**
- [ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)

### Async Executor Health Monitoring
Purpose:
- Monitor async thread pool health via Spring Boot actuator health indicators.
- Detect saturated pools and excessive queue depths indicating overload.

Key responsibilities:
- Integrate with Spring’s health endpoint to surface async executor metrics.
- Provide actionable signals for capacity planning and scaling decisions.

```mermaid
classDiagram
class AsyncExecutorHealthIndicator {
+health() Health
-getPoolSize()
-getActiveCount()
-getQueueSize()
-isPoolHealthy()
}
```

**Diagram sources**
- [AsyncExecutorHealthIndicator.java](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java)

**Section sources**
- [AsyncExecutorHealthIndicator.java](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java)

### PostgreSQL Extension Management
Purpose:
- Initialize and enable pgvector extension during database bootstrap.

Activities:
- Run initialization SQL to install and configure pgvector.
- Ensure subsequent migrations can leverage vector operations.

**Section sources**
- [init-extensions.sql](file://postgres-init/init-extensions.sql)

### Database Migrations (pgvector and HNSW)
Purpose:
- Add pgvector support and create HNSW indexes for efficient similarity search.

Highlights:
- Migration V7 adds vector column(s) and installs pgvector.
- Migration V9 creates HNSW index concurrently to avoid blocking writes.

**Section sources**
- [V7__add_pgvector_and_product_embeddings.sql](file://api-gateway/src/main/resources/db/migration/V7__add_pgvector_and_product_embeddings.sql)
- [V9__add_product_embeddings_hnsw_index_concurrently.sql](file://api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql)

### Runtime Configurations and Environment Profiles
Purpose:
- Tune async executor behavior and override defaults per environment.
- Control logging, health checks, and operational parameters.

Focus areas:
- Thread pool sizes, queue capacities, and timeouts.
- Environment-specific overrides via application profiles.

**Section sources**
- [application.yml](file://api-gateway/src/main/resources/application.yml)

## Dependency Analysis
- Vector maintenance depends on:
  - pgvector extension availability (init script)
  - Product embeddings presence (migrations and AI service)
  - Concurrent index rebuild capability (migration V9)
- Async executor health depends on:
  - Spring Boot actuator exposure
  - Custom health indicator registration
  - Application configuration for async executor properties

```mermaid
graph LR
EXT["init-extensions.sql"] --> DB[("PostgreSQL")]
V7["V7 migration"] --> DB
V9["V9 migration"] --> DB
SCR["ensure_vector_index.sh"] --> DB
SCR --> AIS["AI Service (embeddings)"]
AGW["AsyncExecutorHealthIndicator.java"] --> CFG["application.yml"]
```

**Diagram sources**
- [init-extensions.sql](file://postgres-init/init-extensions.sql)
- [V7__add_pgvector_and_product_embeddings.sql](file://api-gateway/src/main/resources/db/migration/V7__add_pgvector_and_product_embeddings.sql)
- [V9__add_product_embeddings_hnsw_index_concurrently.sql](file://api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql)
- [ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)
- [AsyncExecutorHealthIndicator.java](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java)
- [application.yml](file://api-gateway/src/main/resources/application.yml)

**Section sources**
- [AsyncExecutorHealthIndicator.java](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java)
- [application.yml](file://api-gateway/src/main/resources/application.yml)

## Performance Considerations
- Vector Search Tuning:
  - Prefer HNSW index for approximate nearest neighbor search.
  - Use concurrent index creation to reduce maintenance windows.
  - Periodically rebuild indexes after large embedding updates.
- Async Executor Optimization:
  - Adjust core pool size, max pool size, and queue capacity based on workload.
  - Monitor saturation and queue depth via health indicator.
  - Scale vertically or horizontally based on observed metrics.
- Database Performance:
  - Keep pgvector extension updated and enabled.
  - Monitor index bloat and rebuild as needed.
  - Use environment-specific tuning parameters in application.yml.

[No sources needed since this section provides general guidance]

## Troubleshooting Guide
Common scenarios and resolutions:
- pgvector not installed:
  - Run initialization script to enable extension.
  - Verify extension presence before proceeding with migrations.
- Missing embeddings:
  - Trigger embedding backfill via AI service scripts.
  - Confirm vector dimension alignment with model output.
- HNSW index errors:
  - Re-run vector index maintenance script.
  - Ensure sufficient disk space and memory for concurrent rebuild.
- Async executor overload:
  - Review health indicator metrics.
  - Increase pool sizes or offload tasks to external queues.
- Migration failures:
  - Inspect Flyway logs and retry failed migrations.
  - Validate database connectivity and permissions.

**Section sources**
- [ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)
- [init-extensions.sql](file://postgres-init/init-extensions.sql)
- [V7__add_pgvector_and_product_embeddings.sql](file://api-gateway/src/main/resources/db/migration/V7__add_pgvector_and_product_embeddings.sql)
- [V9__add_product_embeddings_hnsw_index_concurrently.sql](file://api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql)
- [AsyncExecutorHealthIndicator.java](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java)

## Conclusion
SmartTijara’s maintenance strategy centers on automated vector index management, robust async executor monitoring, and database migrations that enable efficient pgvector-based similarity search. By following the procedures outlined here—covering schedules, backups, recovery, restarts, configuration updates, zero-downtime deployments, capacity planning, monitoring, and preventive maintenance—you can maintain a reliable and performant system across environments.

[No sources needed since this section summarizes without analyzing specific files]

## Appendices

### Maintenance Schedules by Environment
- Development:
  - Weekly vector index rebuild and async executor review.
  - Daily health checks via actuator endpoints.
- Staging:
  - Bi-weekly full maintenance including index rebuilds.
  - Continuous health monitoring and alerting.
- Production:
  - Monthly maintenance windows for major operations.
  - Daily incremental maintenance (index checks, pool reviews).
  - Emergency procedures documented below.

[No sources needed since this section provides general guidance]

### Backup and Recovery Procedures
- Backups:
  - Schedule regular logical backups of PostgreSQL with pg_dump.
  - Include pgvector extension metadata and vector data.
- Recovery:
  - Restore to target environment and re-run migrations.
  - Recreate HNSW indexes if necessary using the maintenance script.
  - Validate async executor configuration and health.

[No sources needed since this section provides general guidance]

### Service Restart and Zero-Downtime Deployment
- Rolling restarts:
  - Gradually restart services behind load balancers.
  - Validate health endpoints before switching traffic.
- Blue-green deployments:
  - Maintain two identical environments; switch traffic after validation.
- Configuration updates:
  - Use environment variables and mounted config files.
  - Apply changes via CI/CD with pre-deployment health checks.

**Section sources**
- [docker-compose.yml](file://docker-compose.yml)
- [docker-compose.prod.yml](file://docker-compose.prod.yml)

### Capacity Planning and Resource Monitoring
- Metrics to track:
  - Async executor saturation, queue depth, and rejection rates.
  - Database index size, bloat, and query performance.
  - Vector search latency and recall.
- Monitoring tools:
  - Spring Boot actuator and custom health indicators.
  - Database performance dashboards and alerts.
- Actions:
  - Scale thread pools and containers based on utilization.
  - Rebuild indexes and tune GUC parameters proactively.

[No sources needed since this section provides general guidance]

### Preventive Maintenance Activities
- Monthly:
  - Rebuild HNSW indexes and validate embeddings.
  - Review async executor configuration and logs.
- Quarterly:
  - Audit database extensions and migration status.
  - Update pgvector and PostgreSQL versions per policy.
- Annually:
  - Full disaster recovery drills and capacity stress tests.

[No sources needed since this section provides general guidance]

### Maintenance Checklists
- Pre-maintenance:
  - Verify backups and readiness.
  - Notify stakeholders of planned maintenance windows.
- During maintenance:
  - Execute vector index rebuild and migration checks.
  - Validate async executor health and adjust capacity.
- Post-maintenance:
  - Confirm service health and performance targets.
  - Document outcomes and next steps.

[No sources needed since this section provides general guidance]

### Automated Maintenance Scripts
- Vector Index Maintenance:
  - ensure_vector_index.sh: Installs extension, verifies embeddings, rebuilds HNSW concurrently.
- AI Service Utilities:
  - backfill_embeddings.py: Generates embeddings for products.
  - compare_chroma_vs_pgvector.py: Validates vector accuracy and performance.

**Section sources**
- [ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)
- [V7__add_pgvector_and_product_embeddings.sql](file://api-gateway/src/main/resources/db/migration/V7__add_pgvector_and_product_embeddings.sql)
- [V9__add_product_embeddings_hnsw_index_concurrently.sql](file://api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql)