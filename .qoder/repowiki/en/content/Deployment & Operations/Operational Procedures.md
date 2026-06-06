# Operational Procedures

<cite>
**Referenced Files in This Document**
- [README.md](file://README.md)
- [SECURITY.md](file://SECURITY.md)
- [ci_full_test.sh](file://ci_full_test.sh)
- [run_fastapi_tests.sh](file://run_fastapi_tests.sh)
- [docker-compose.yml](file://docker-compose.yml)
- [docker-compose.prod.yml](file://docker-compose.prod.yml)
- [api-gateway/src/main/resources/application.yml](file://api-gateway/src/main/resources/application.yml)
- [api-gateway/src/main/resources/db/migration/V1__init_schema.sql](file://api-gateway/src/main/resources/db/migration/V1__init_schema.sql)
- [api-gateway/src/main/resources/db/migration/V7__add_pgvector_and_product_embeddings.sql](file://api-gateway/src/main/resources/db/migration/V7__add_pgvector_and_product_embeddings.sql)
- [api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql](file://api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql)
- [scripts/db/ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)
- [ai-service/scripts/backfill_embeddings.py](file://ai-service/scripts/backfill_embeddings.py)
- [ai-service/scripts/compare_chroma_vs_pgvector.py](file://ai-service/scripts/compare_chroma_vs_pgvector.py)
- [.github/workflows](file://.github/workflows)
- [api-gateway/src/main/java/com/smarttijara/ApiGatewayApplication.java](file://api-gateway/src/main/java/com/smarttijara/ApiGatewayApplication.java)
- [api-gateway/src/main/java/com/smarttijara/web/HealthController.java](file://api-gateway/src/main/java/com/smarttijara/web/HealthController.java)
- [api-gateway/src/main/java/com/smarttijara/conversation/ConversationController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationController.java)
- [api-gateway/src/main/java/com/smarttijara/product/ProductController.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java)
- [api-gateway/src/main/java/com/smarttijara/auth/AuthController.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java)
- [api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)
- [api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java)
- [api-gateway/src/main/java/com/smarttijara/config/GatewaySecurityProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/GatewaySecurityProperties.java)
- [api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java)
- [api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)
- [api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java)
- [api-gateway/src/main/java/com/smarttijara/notification/SmsNotificationService.java](file://api-gateway/src/main/java/com/smarttijara/notification/SmsNotificationService.java)
- [api-gateway/src/main/java/com/smarttijara/storage/CloudinaryStorageServiceImpl.java](file://api-gateway/src/main/java/com/smarttijara/storage/CloudinaryStorageServiceImpl.java)
- [api-gateway/src/main/java/com/smarttijara/common/LogSanitizer.java](file://api-gateway/src/main/java/com/smarttijara/common/LogSanitizer.java)
- [postgres-init/init-extensions.sql](file://postgres-init/init-extensions.sql)
- [web-widget/Dockerfile](file://web-widget/Dockerfile)
- [ai-service/Dockerfile](file://ai-service/Dockerfile)
- [api-gateway/Dockerfile](file://api-gateway/Dockerfile)
- [docs/post_mortem_bugs.md](file://docs/post_mortem_bugs.md)
- [docs/openapi.yaml](file://docs/openapi.yaml)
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
This document defines operational procedures for day-to-day operations, maintenance, and administration of the SmartTijara platform. It covers CI/CD pipeline mechanics, automated testing, deployment validation, rollback procedures, database maintenance (including vector index management), operational scripts, incident response, backup and recovery, disaster recovery, security and compliance, patch and upgrade management, and change management processes for microservices operations.

## Project Structure
The platform consists of:
- API Gateway (Spring Boot): central service exposing REST APIs, authentication, rate limiting, security filters, and integrations with AI and storage services.
- AI Service (FastAPI/Python): handles embeddings, hybrid search, and related AI ingestion tasks.
- Web Widget (Next.js): customer-facing widget for chat and onboarding.
- Supporting infrastructure: Docker Compose for local development and production orchestration, PostgreSQL with pgvector extensions, ChromaDB for embeddings, and Redis streams for webhook processing.

```mermaid
graph TB
subgraph "Services"
GW["API Gateway"]
AI["AI Service"]
WW["Web Widget"]
end
subgraph "Infrastructure"
DB["PostgreSQL<br/>pgvector enabled"]
CHROMA["ChromaDB"]
REDIS["Redis Streams"]
CLOUD["Cloudinary Storage"]
end
WW --> GW
GW --> AI
GW --> DB
AI --> CHROMA
GW --> REDIS
GW --> CLOUD
```

**Diagram sources**
- [docker-compose.yml](file://docker-compose.yml)
- [docker-compose.prod.yml](file://docker-compose.prod.yml)
- [api-gateway/src/main/resources/application.yml](file://api-gateway/src/main/resources/application.yml)
- [ai-service/Dockerfile](file://ai-service/Dockerfile)
- [web-widget/Dockerfile](file://web-widget/Dockerfile)

**Section sources**
- [docker-compose.yml](file://docker-compose.yml)
- [docker-compose.prod.yml](file://docker-compose.prod.yml)
- [api-gateway/src/main/resources/application.yml](file://api-gateway/src/main/resources/application.yml)

## Core Components
- API Gateway: Exposes endpoints for authentication, conversations, products, notifications, and webhook integrations. Implements JWT authentication, rate limiting, CORS, and tenant-aware security.
- AI Service: Provides embedding-related utilities and comparison scripts; integrates with ChromaDB and supports vector-backed search.
- Database: PostgreSQL with Flyway migrations; includes initial schema and vector index creation for product embeddings.
- Infrastructure: Dockerized services orchestrated via compose files; production compose file for container orchestration.

Operational responsibilities include:
- Running automated tests and validating deployments.
- Managing database migrations and vector indices.
- Monitoring health endpoints and service logs.
- Executing maintenance scripts for embeddings and indices.
- Handling incidents and rollbacks according to documented procedures.

**Section sources**
- [api-gateway/src/main/java/com/smarttijara/ApiGatewayApplication.java](file://api-gateway/src/main/java/com/smarttijara/ApiGatewayApplication.java)
- [api-gateway/src/main/java/com/smarttijara/web/HealthController.java](file://api-gateway/src/main/java/com/smarttijara/web/HealthController.java)
- [api-gateway/src/main/java/com/smarttijara/auth/AuthController.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java)
- [api-gateway/src/main/java/com/smarttijara/conversation/ConversationController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationController.java)
- [api-gateway/src/main/java/com/smarttijara/product/ProductController.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java)
- [api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)
- [api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java)
- [api-gateway/src/main/java/com/smarttijara/config/GatewaySecurityProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/GatewaySecurityProperties.java)
- [api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java)
- [api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)
- [api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java)
- [api-gateway/src/main/java/com/smarttijara/notification/SmsNotificationService.java](file://api-gateway/src/main/java/com/smarttijara/notification/SmsNotificationService.java)
- [api-gateway/src/main/java/com/smarttijara/storage/CloudinaryStorageServiceImpl.java](file://api-gateway/src/main/java/com/smarttijara/storage/CloudinaryStorageServiceImpl.java)
- [api-gateway/src/main/java/com/smarttijara/common/LogSanitizer.java](file://api-gateway/src/main/java/com/smarttijara/common/LogSanitizer.java)

## Architecture Overview
The system follows a microservices architecture with the API Gateway as the entry point, integrating with backend services and external systems.

```mermaid
graph TB
Client["Client Apps<br/>Web Widget"]
GW["API Gateway"]
AUTH["Auth Controller"]
CONV["Conversation Controller"]
PROD["Product Controller"]
WEBHOOK["Evolution Webhook Controller"]
AI["AI Service Client"]
DB["PostgreSQL<br/>pgvector"]
CHROMA["ChromaDB"]
REDIS["Redis Streams"]
SMS["SMS Notification Service"]
IMG["Cloudinary Storage"]
Client --> GW
GW --> AUTH
GW --> CONV
GW --> PROD
GW --> WEBHOOK
GW --> AI
GW --> DB
AI --> CHROMA
GW --> REDIS
GW --> SMS
GW --> IMG
```

**Diagram sources**
- [api-gateway/src/main/java/com/smarttijara/auth/AuthController.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java)
- [api-gateway/src/main/java/com/smarttijara/conversation/ConversationController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationController.java)
- [api-gateway/src/main/java/com/smarttijara/product/ProductController.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java)
- [api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)
- [api-gateway/src/main/java/com/smarttijara/notification/SmsNotificationService.java](file://api-gateway/src/main/java/com/smarttijara/notification/SmsNotificationService.java)
- [api-gateway/src/main/java/com/smarttijara/storage/CloudinaryStorageServiceImpl.java](file://api-gateway/src/main/java/com/smarttijara/storage/CloudinaryStorageServiceImpl.java)

## Detailed Component Analysis

### CI/CD Pipeline and Automated Testing
- Local automation scripts:
  - Full test suite runner for the entire platform.
  - FastAPI-specific test runner for AI service tests.
- GitHub Actions workflows define automated CI pipelines (test, build, and release stages).
- Production compose file orchestrates containerized deployment.

Operational steps:
- Run the full test suite prior to commits and pull requests.
- Validate service health endpoints after deployment.
- Use rollback procedures if deployment fails health checks.

```mermaid
sequenceDiagram
participant Dev as "Developer"
participant CI as "CI Runner"
participant Tests as "Test Suite"
participant Build as "Build Artifact"
participant Deploy as "Deployment"
Dev->>CI : Trigger workflow
CI->>Tests : Execute full test suite
Tests-->>CI : Results
CI->>Build : Package artifacts
Build-->>Deploy : Push images
Deploy-->>Dev : Notify outcome
```

**Diagram sources**
- [.github/workflows](file://.github/workflows)
- [ci_full_test.sh](file://ci_full_test.sh)
- [run_fastapi_tests.sh](file://run_fastapi_tests.sh)
- [docker-compose.prod.yml](file://docker-compose.prod.yml)

**Section sources**
- [ci_full_test.sh](file://ci_full_test.sh)
- [run_fastapi_tests.sh](file://run_fastapi_tests.sh)
- [.github/workflows](file://.github/workflows)
- [docker-compose.prod.yml](file://docker-compose.prod.yml)

### Deployment Validation and Rollback Procedures
- Post-deployment health verification using the gateway’s health endpoint.
- Rollback to previous image/tag if health checks fail.
- Use production compose file for controlled rollout and scaling.

```mermaid
flowchart TD
Start(["Start Deployment"]) --> Health["Call Health Endpoint"]
Health --> Healthy{"Healthy?"}
Healthy --> |Yes| Promote["Promote Release"]
Healthy --> |No| Rollback["Rollback to Previous Version"]
Promote --> End(["End"])
Rollback --> End
```

**Diagram sources**
- [api-gateway/src/main/java/com/smarttijara/web/HealthController.java](file://api-gateway/src/main/java/com/smarttijara/web/HealthController.java)
- [docker-compose.prod.yml](file://docker-compose.prod.yml)

**Section sources**
- [api-gateway/src/main/java/com/smarttijara/web/HealthController.java](file://api-gateway/src/main/java/com/smarttijara/web/HealthController.java)
- [docker-compose.prod.yml](file://docker-compose.prod.yml)

### Database Maintenance Operations
- Schema migrations managed by Flyway with SQL scripts under resources/db/migration.
- Vector index management for product embeddings using HNSW concurrently.
- Utility script ensures vector index presence and integrity.
- PostgreSQL extensions initialization script enables required capabilities.

Key operations:
- Apply migrations before deploying new versions.
- Recreate or rebuild vector indices after bulk ingestion or schema changes.
- Monitor and maintain index statistics and performance.

```mermaid
flowchart TD
MStart(["Migration Task"]) --> Detect["Detect Pending Migrations"]
Detect --> HasMig{"Pending?"}
HasMig --> |Yes| Apply["Apply Next Migration"]
HasMig --> |No| IndexCheck["Check Vector Indexes"]
Apply --> IndexCheck
IndexCheck --> Rebuild{"Index Integrity OK?"}
Rebuild --> |No| RebuildIdx["Rebuild HNSW Index Concurrently"]
Rebuild --> |Yes| Done(["Complete"])
RebuildIdx --> Done
```

**Diagram sources**
- [api-gateway/src/main/resources/db/migration/V1__init_schema.sql](file://api-gateway/src/main/resources/db/migration/V1__init_schema.sql)
- [api-gateway/src/main/resources/db/migration/V7__add_pgvector_and_product_embeddings.sql](file://api-gateway/src/main/resources/db/migration/V7__add_pgvector_and_product_embeddings.sql)
- [api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql](file://api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql)
- [scripts/db/ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)
- [postgres-init/init-extensions.sql](file://postgres-init/init-extensions.sql)

**Section sources**
- [api-gateway/src/main/resources/db/migration/V1__init_schema.sql](file://api-gateway/src/main/resources/db/migration/V1__init_schema.sql)
- [api-gateway/src/main/resources/db/migration/V7__add_pgvector_and_product_embeddings.sql](file://api-gateway/src/main/resources/db/migration/V7__add_pgvector_and_product_embeddings.sql)
- [api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql](file://api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql)
- [scripts/db/ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)
- [postgres-init/init-extensions.sql](file://postgres-init/init-extensions.sql)

### Operational Scripts for System Maintenance
- Embedding backfill script for reprocessing product embeddings.
- Comparison script to evaluate ChromaDB versus pgvector behavior.
- Vector index enforcement script to ensure HNSW index exists.

Maintenance tasks:
- Periodically backfill embeddings after model updates.
- Compare search quality and performance between ChromaDB and pgvector.
- Run index enforcement script during maintenance windows.

**Section sources**
- [ai-service/scripts/backfill_embeddings.py](file://ai-service/scripts/backfill_embeddings.py)
- [ai-service/scripts/compare_chroma_vs_pgvector.py](file://ai-service/scripts/compare_chroma_vs_pgvector.py)
- [scripts/db/ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)

### Incident Response Procedures
- Use post-mortem documentation to capture lessons learned after incidents.
- Monitor health endpoints and logs; escalate based on severity thresholds.
- Perform rollback if service degradation exceeds acceptable limits.

```mermaid
flowchart TD
Observe["Observe Incident"] --> Assess["Assess Impact"]
Assess --> Escalate{"Escalation Required?"}
Escalate --> |No| Mitigate["Mitigation Actions"]
Escalate --> |Yes| Notify["Notify Stakeholders"]
Mitigate --> Verify["Verify Recovery"]
Notify --> Verify
Verify --> Document["Document Post-Mortem"]
Document --> Close["Close Incident"]
```

**Diagram sources**
- [docs/post_mortem_bugs.md](file://docs/post_mortem_bugs.md)
- [api-gateway/src/main/java/com/smarttijara/web/HealthController.java](file://api-gateway/src/main/java/com/smarttijara/web/HealthController.java)

**Section sources**
- [docs/post_mortem_bugs.md](file://docs/post_mortem_bugs.md)
- [api-gateway/src/main/java/com/smarttijara/web/HealthController.java](file://api-gateway/src/main/java/com/smarttijara/web/HealthController.java)

### Backup and Recovery Processes
- Database backups should be performed using PostgreSQL native tools; schedule regular snapshots.
- Store backups offsite or in secure cloud storage; retain retention policy aligned with SLAs.
- Recovery drills should validate restore procedures and RTO/RPO targets.

[No sources needed since this section provides general guidance]

### Disaster Recovery Planning
- Define DR sites and replication strategies for PostgreSQL and Redis.
- Automate failover procedures and validate them quarterly.
- Maintain up-to-date runbooks for DR activation and recovery.

[No sources needed since this section provides general guidance]

### Security Procedures, Vulnerability Management, and Compliance
- Security policy and vulnerability reporting process are defined in the repository.
- Enforce JWT-based authentication, rate limiting, and tenant-aware CORS.
- Sanitize logs to avoid sensitive data exposure.
- Keep dependencies updated and scan for vulnerabilities regularly.

**Section sources**
- [SECURITY.md](file://SECURITY.md)
- [api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java)
- [api-gateway/src/main/java/com/smarttijara/config/GatewaySecurityProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/GatewaySecurityProperties.java)
- [api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java)
- [api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)
- [api-gateway/src/main/java/com/smarttijara/common/LogSanitizer.java](file://api-gateway/src/main/java/com/smarttijara/common/LogSanitizer.java)

### Patch Management and Version Upgrade Procedures
- Review breaking changes and deprecations before upgrades.
- Run full test suites against upgraded versions.
- Apply database migrations and rebuild vector indices as needed.
- Validate AI service compatibility after Python/dependency updates.

[No sources needed since this section provides general guidance]

### Change Management and Team Coordination
- Use pull requests with automated checks; require approvals for production changes.
- Coordinate releases across microservices; stagger deployments to minimize risk.
- Maintain OpenAPI documentation for service contracts.

**Section sources**
- [docs/openapi.yaml](file://docs/openapi.yaml)

## Dependency Analysis
The API Gateway depends on:
- Authentication and authorization filters.
- Controllers for conversations, products, and webhooks.
- AI service client for vector search and embeddings.
- Storage service for media uploads.
- Database for persistence and vector operations.
- Redis for streaming events.
- SMS service for notifications.

```mermaid
graph LR
GW["API Gateway"] --> AUTH["AuthController"]
GW --> CONV["ConversationController"]
GW --> PROD["ProductController"]
GW --> WEBHOOK["EvolutionWebhookController"]
GW --> AI["AiServiceClient"]
GW --> DB["PostgreSQL"]
GW --> REDIS["Redis Streams"]
GW --> SMS["SmsNotificationService"]
GW --> IMG["CloudinaryStorageServiceImpl"]
```

**Diagram sources**
- [api-gateway/src/main/java/com/smarttijara/auth/AuthController.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java)
- [api-gateway/src/main/java/com/smarttijara/conversation/ConversationController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationController.java)
- [api-gateway/src/main/java/com/smarttijara/product/ProductController.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java)
- [api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)
- [api-gateway/src/main/java/com/smarttijara/notification/SmsNotificationService.java](file://api-gateway/src/main/java/com/smarttijara/notification/SmsNotificationService.java)
- [api-gateway/src/main/java/com/smarttijara/storage/CloudinaryStorageServiceImpl.java](file://api-gateway/src/main/java/com/smarttijara/storage/CloudinaryStorageServiceImpl.java)

**Section sources**
- [api-gateway/src/main/java/com/smarttijara/auth/AuthController.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java)
- [api-gateway/src/main/java/com/smarttijara/conversation/ConversationController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationController.java)
- [api-gateway/src/main/java/com/smarttijara/product/ProductController.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java)
- [api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)
- [api-gateway/src/main/java/com/smarttijara/notification/SmsNotificationService.java](file://api-gateway/src/main/java/com/smarttijara/notification/SmsNotificationService.java)
- [api-gateway/src/main/java/com/smarttijara/storage/CloudinaryStorageServiceImpl.java](file://api-gateway/src/main/java/com/smarttijara/storage/CloudinaryStorageServiceImpl.java)

## Performance Considerations
- Maintain HNSW vector indexes for efficient similarity search.
- Monitor and tune PostgreSQL configuration for vector workloads.
- Use concurrent index creation to minimize downtime.
- Optimize AI ingestion batch sizes and scheduling.

[No sources needed since this section provides general guidance]

## Troubleshooting Guide
- Health checks: Use the gateway’s health endpoint to validate service readiness.
- Logs: Enable structured logging and sanitize sensitive fields.
- Webhooks: Validate webhook signatures and inspect message processing outcomes.
- Storage: Confirm Cloudinary credentials and permissions.
- Database: Verify migrations applied and vector indexes present.

**Section sources**
- [api-gateway/src/main/java/com/smarttijara/web/HealthController.java](file://api-gateway/src/main/java/com/smarttijara/web/HealthController.java)
- [api-gateway/src/main/java/com/smarttijara/common/LogSanitizer.java](file://api-gateway/src/main/java/com/smarttijara/common/LogSanitizer.java)
- [api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java)
- [api-gateway/src/main/java/com/smarttijara/storage/CloudinaryStorageServiceImpl.java](file://api-gateway/src/main/java/com/smarttijara/storage/CloudinaryStorageServiceImpl.java)

## Conclusion
This document consolidates operational procedures for SmartTijara, covering CI/CD, database maintenance, security, incident response, and change management. Adhering to these procedures ensures reliable, secure, and scalable operations across microservices.

## Appendices
- Reference configuration and compose files for local and production environments.
- OpenAPI specification for service contracts.

**Section sources**
- [api-gateway/src/main/resources/application.yml](file://api-gateway/src/main/resources/application.yml)
- [docker-compose.yml](file://docker-compose.yml)
- [docker-compose.prod.yml](file://docker-compose.prod.yml)
- [docs/openapi.yaml](file://docs/openapi.yaml)