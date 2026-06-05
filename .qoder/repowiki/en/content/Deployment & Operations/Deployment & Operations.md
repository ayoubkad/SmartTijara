# Deployment & Operations

<cite>
**Referenced Files in This Document**
- [Dockerfile](file://ai-service/Dockerfile)
- [Dockerfile](file://api-gateway/Dockerfile)
- [Dockerfile](file://web-widget/Dockerfile)
- [docker-compose.yml](file://docker-compose.yml)
- [docker-compose.prod.yml](file://docker-compose.prod.yml)
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [pom.xml](file://api-gateway/pom.xml)
- [requirements.txt](file://ai-service/requirements.txt)
- [HealthController.java](file://api-gateway/src/main/java/com/smarttijara/ApiGatewayApplication.java)
- [HealthController.java](file://api-gateway/src/main/java/com/smarttijara/web/HealthController.java)
- [EvolutionApiService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionApiService.java)
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)
- [AiModels.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiModels.java)
- [AiServiceProperties.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceProperties.java)
- [AiServiceRecoveryHandler.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceRecoveryHandler.java)
- [SecurityConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java)
- [RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)
- [AsyncConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/AsyncConfig.java)
- [AsyncExecutorHealthIndicator.java](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java)
- [RedisStreamConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/RedisStreamConfig.java)
- [CloudinaryConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/CloudinaryConfig.java)
- [ProductIngestionStatusService.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductIngestionStatusService.java)
- [ProductAiIngestionListener.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductAiIngestionListener.java)
- [RedisStreamProducer.java](file://api-gateway/src/main/java/com/smarttijara/product/RedisStreamProducer.java)
- [WhatsAppRedisStatePublisher.java](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java)
- [EvolutionWebhookGatewayProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/EvolutionWebhookGatewayProperties.java)
- [EvolutionWebhookCredentialValidator.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidator.java)
- [MessageProcessingService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java)
- [LiveChatDebouncer.java](file://api-gateway/src/main/java/com/smarttijara/webhook/LiveChatDebouncer.java)
- [ConversationSseBroker.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java)
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)
- [openapi.yaml](file://docs/openapi.yaml)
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
This document provides comprehensive guidance for deploying and operating the SmartTijara microservices platform in containerized environments. It covers containerization strategies using Docker, multi-stage builds, service orchestration via Docker Compose, environment configuration, and operational procedures including health checks, monitoring, logging, and performance tuning. It also documents deployment patterns across development, staging, and production, along with CI/CD integration, scaling, load balancing, backup, disaster recovery, troubleshooting, and maintenance procedures.

## Project Structure
The platform consists of three primary services:
- API Gateway: Spring Boot Java service exposing REST APIs, authentication, rate limiting, SSE streaming, and webhook integrations.
- AI Service: Python service implementing AI ingestion and search capabilities.
- Web Widget: Next.js frontend application for customer dashboard and widget.

Each service includes a dedicated Dockerfile for containerization, and orchestrated deployments are managed via Docker Compose for local and production environments.

```mermaid
graph TB
subgraph "Services"
AG["API Gateway<br/>Spring Boot"]
AIS["AI Service<br/>Python"]
WW["Web Widget<br/>Next.js"]
end
subgraph "Infrastructure"
PG["PostgreSQL"]
REDIS["Redis"]
CLOUD["Cloudinary"]
end
WW --> AG
AG --> PG
AG --> REDIS
AG --> CLOUD
AIS --> PG
AIS --> REDIS
```

**Diagram sources**
- [docker-compose.yml](file://docker-compose.yml)
- [docker-compose.prod.yml](file://docker-compose.prod.yml)
- [HealthController.java](file://api-gateway/src/main/java/com/smarttijara/web/HealthController.java)

**Section sources**
- [docker-compose.yml](file://docker-compose.yml)
- [docker-compose.prod.yml](file://docker-compose.prod.yml)

## Core Components
- API Gateway: Exposes REST endpoints, handles authentication, rate limiting, SSE for live conversations, and integrates with external systems via webhooks and AI service clients.
- AI Service: Provides product embedding ingestion and retrieval for hybrid search.
- Web Widget: Frontend dashboard for customer interactions and administration.

Operational highlights:
- Health checks are exposed via the API Gateway’s health endpoint.
- Configuration is centralized in application.yml with environment-specific overrides.
- Async processing and Redis-backed streaming support real-time features.

**Section sources**
- [HealthController.java](file://api-gateway/src/main/java/com/smarttijara/web/HealthController.java)
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [AsyncConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/AsyncConfig.java)
- [RedisStreamConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/RedisStreamConfig.java)

## Architecture Overview
The system follows a microservices architecture with clear separation of concerns:
- API Gateway acts as the single entry point, enforcing security, rate limiting, and routing.
- AI Service manages vector embeddings and search.
- Web Widget consumes the API Gateway for user-facing operations.
- Shared infrastructure includes PostgreSQL for persistence, Redis for streaming and caching, and Cloudinary for media storage.

```mermaid
graph TB
Client["Client Apps<br/>Browser/Widget"] --> GW["API Gateway"]
GW --> AUTH["Auth & Security"]
GW --> RL["Rate Limiting"]
GW --> CONV["Conversation SSE"]
GW --> WEBHOOK["Webhook Integrations"]
GW --> AI["AI Service Client"]
GW --> DB["PostgreSQL"]
GW --> RS["Redis Streams"]
GW --> CDN["Cloudinary"]
AI --> DB
AI --> RS
```

**Diagram sources**
- [HealthController.java](file://api-gateway/src/main/java/com/smarttijara/web/HealthController.java)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)

## Detailed Component Analysis

### Containerization Strategy
- Multi-stage builds are recommended to minimize image sizes and improve security. Each service’s Dockerfile should separate build-time dependencies from runtime images.
- Environment-specific configurations are injected via environment variables and mounted volumes for secrets and logs.
- Health checks and readiness probes are configured at the container level to enable safe rolling updates.

```mermaid
flowchart TD
Start(["Build Stage"]) --> BaseImg["Select Base Image"]
BaseImg --> InstallDeps["Install Build Dependencies"]
InstallDeps --> Compile["Compile/Package Artifacts"]
Compile --> RuntimeImg["Runtime Image"]
RuntimeImg --> CopyArtifacts["Copy Minimal Artifacts"]
CopyArtifacts --> ConfigureEnv["Apply Env Config"]
ConfigureEnv --> HealthProbe["Define Health/Readiness Probes"]
HealthProbe --> End(["Image Ready"])
```

**Diagram sources**
- [Dockerfile](file://api-gateway/Dockerfile)
- [Dockerfile](file://ai-service/Dockerfile)
- [Dockerfile](file://web-widget/Dockerfile)

**Section sources**
- [Dockerfile](file://api-gateway/Dockerfile)
- [Dockerfile](file://ai-service/Dockerfile)
- [Dockerfile](file://web-widget/Dockerfile)

### Service Orchestration with Docker Compose
- Local development uses a compose file defining services, networks, volumes, and environment variables.
- Production compose extends the base configuration with secrets, resource limits, and health checks.
- Services are linked to shared networks and volumes for persistent data and inter-service communication.

```mermaid
graph TB
subgraph "Compose Stack"
AG["api-gateway"]
AIS["ai-service"]
WW["web-widget"]
PG["postgres"]
REDIS["redis"]
VOL["shared-volumes"]
end
WW --> AG
AG --> PG
AG --> REDIS
AIS --> PG
AIS --> REDIS
AG --- VOL
AIS --- VOL
```

**Diagram sources**
- [docker-compose.yml](file://docker-compose.yml)
- [docker-compose.prod.yml](file://docker-compose.prod.yml)

**Section sources**
- [docker-compose.yml](file://docker-compose.yml)
- [docker-compose.prod.yml](file://docker-compose.prod.yml)

### Environment Configuration
- Centralized configuration is managed in application.yml with environment-specific overrides.
- Secrets and sensitive data are injected via environment variables and mounted secrets in compose.
- Feature flags and service endpoints are externalized for easy environment switching.

**Section sources**
- [application.yml](file://api-gateway/src/main/resources/application.yml)

### Operational Procedures

#### Health Checks
- The API Gateway exposes a health endpoint for readiness and liveness checks.
- Compose health checks integrate with container health status for automatic restarts and rolling updates.

```mermaid
sequenceDiagram
participant Probe as "Kubernetes/Compose Probe"
participant GW as "API Gateway"
participant DB as "PostgreSQL"
participant RS as "Redis"
Probe->>GW : GET /health
GW->>DB : Ping
DB-->>GW : OK
GW->>RS : Ping
RS-->>GW : OK
GW-->>Probe : Status OK
```

**Diagram sources**
- [HealthController.java](file://api-gateway/src/main/java/com/smarttijara/web/HealthController.java)

**Section sources**
- [HealthController.java](file://api-gateway/src/main/java/com/smarttijara/web/HealthController.java)

#### Monitoring Setup
- Enable metrics collection for JVM and application-level metrics.
- Integrate with Prometheus and Grafana dashboards for service monitoring.
- Track key metrics: response latency, error rates, queue depths, and resource utilization.

#### Logging Configuration
- Standardize log formats and levels across services.
- Forward logs to a centralized logging solution (e.g., ELK or Loki) for aggregation and alerting.
- Include correlation IDs in logs for distributed tracing.

#### Performance Tuning
- Optimize database queries and indexing for vector search and conversation history.
- Tune async executor pools and Redis stream consumers for throughput.
- Apply connection pooling and timeouts for outbound HTTP clients.

### Deployment Patterns

#### Development
- Use the base compose file to spin up all services locally.
- Mount source code directories for hot reloading where applicable.
- Keep development secrets minimal and avoid persisting data to host volumes.

#### Staging
- Mirror production configuration with scaled-down resources.
- Enable observability and limit public exposure.
- Validate CI-built images before promotion.

#### Production
- Use the production compose file with secrets, resource limits, and health checks.
- Implement rolling updates with zero-downtime deployments.
- Enforce network policies and secrets management.

### CI/CD Pipeline Integration
- Build Docker images for each service using multi-stage Dockerfiles.
- Run static analysis and tests prior to image push.
- Deploy using compose or Kubernetes manifests after successful validation.

### Scaling Considerations
- Horizontal scaling: deploy multiple replicas of stateless services behind a load balancer.
- Stateful services: scale PostgreSQL and Redis appropriately; ensure proper persistence and replication.
- Auto-scaling: configure CPU/memory-based triggers and queue-based triggers for async workers.

### Load Balancing
- Use a reverse proxy or ingress controller to distribute traffic across replicas.
- Implement sticky sessions only when necessary; otherwise rely on stateless design.

### Backup Procedures
- Schedule regular backups for PostgreSQL and Redis.
- Store backups in secure, offsite locations with encryption.
- Automate backup verification and restore drills.

### Disaster Recovery Planning
- Define RTO/RPO targets per service.
- Maintain secondary regions with replicated infrastructure.
- Automate failover and rollback procedures.

## Dependency Analysis
Inter-service dependencies and data flow are illustrated below.

```mermaid
graph TB
WW["Web Widget"] --> AG["API Gateway"]
AG --> PG["PostgreSQL"]
AG --> REDIS["Redis"]
AG --> CDN["Cloudinary"]
AG --> AIS["AI Service"]
AIS --> PG
AIS --> REDIS
```

**Diagram sources**
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)
- [EvolutionApiService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionApiService.java)
- [RedisStreamProducer.java](file://api-gateway/src/main/java/com/smarttijara/product/RedisStreamProducer.java)

**Section sources**
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)
- [EvolutionApiService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionApiService.java)
- [RedisStreamProducer.java](file://api-gateway/src/main/java/com/smarttijara/product/RedisStreamProducer.java)

## Performance Considerations
- Database: maintain vector indexes and optimize queries for hybrid search.
- Async: tune thread pools and consumer concurrency for Redis streams and webhook processing.
- Network: set appropriate timeouts and retries for external service calls.
- Memory: monitor heap usage and garbage collection for the API Gateway.

## Troubleshooting Guide
Common deployment issues and resolutions:
- Container fails health checks: verify database and Redis connectivity; check credentials and network policies.
- Slow response times: inspect async executor saturation and Redis stream lag; review database query plans.
- Authentication failures: confirm JWT configuration and CORS settings; validate tenant context enrichment.
- Webhook delivery errors: review webhook signatures, payload validation, and retry policies.

**Section sources**
- [SecurityConfig.java](file://api-gateway/src/main/java/com/smarttijara/security/SecurityConfig.java)
- [RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)
- [EvolutionWebhookCredentialValidator.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidator.java)
- [AsyncExecutorHealthIndicator.java](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java)

## Conclusion
The SmartTijara platform is designed for containerized deployment with clear separation of concerns and robust operational controls. By leveraging multi-stage Docker builds, Docker Compose orchestration, and strong configuration management, teams can reliably deploy, monitor, and operate the system across environments. Adopting the scaling, backup, and DR practices outlined here will further enhance resilience and performance.

## Appendices

### Appendix A: OpenAPI Specification
- The OpenAPI definition is available for API documentation and client generation.

**Section sources**
- [openapi.yaml](file://docs/openapi.yaml)

### Appendix B: Key Configuration References
- API Gateway configuration: application.yml
- Maven build configuration: pom.xml
- Python dependencies: requirements.txt

**Section sources**
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [pom.xml](file://api-gateway/pom.xml)
- [requirements.txt](file://ai-service/requirements.txt)