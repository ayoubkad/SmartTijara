# Deployment Overview

<cite>
**Referenced Files in This Document**
- [docker-compose.yml](file://docker-compose.yml)
- [docker-compose.prod.yml](file://docker-compose.prod.yml)
- [ai-service/Dockerfile](file://ai-service/Dockerfile)
- [api-gateway/Dockerfile](file://api-gateway/Dockerfile)
- [web-widget/Dockerfile](file://web-widget/Dockerfile)
- [api-gateway/src/main/resources/application.yml](file://api-gateway/src/main/resources/application.yml)
- [api-gateway/src/main/java/com/smarttijara/webhook/EvolutionApiService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionApiService.java)
- [api-gateway/src/main/java/com/smarttijara/conversation/ConversationController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationController.java)
- [api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java)
- [api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java)
- [api-gateway/src/main/java/com/smarttijara/web/HealthController.java](file://api-gateway/src/main/java/com/smarttijara/web/HealthController.java)
- [postgres-init/init-extensions.sql](file://postgres-init/init-extensions.sql)
- [scripts/db/ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)
- [SECURITY.md](file://SECURITY.md)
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
This document provides a comprehensive deployment overview for SmartTijara with a focus on containerized deployment strategies and production considerations. It covers local development and testing via docker-compose, production deployment configurations, scaling, performance optimization, monitoring and logging, security, backup and disaster recovery, and maintenance procedures.

## Project Structure
SmartTijara is organized into three primary services:
- API Gateway: Spring Boot Java service handling authentication, routing, security, and business APIs.
- AI Service: FastAPI Python service providing AI-powered features.
- Web Widget: Next.js frontend service for customer-facing interactions.

Local development and testing are orchestrated using docker-compose, while a separate production compose file defines production-grade runtime configuration.

```mermaid
graph TB
subgraph "Local Development"
DC["docker-compose.yml"]
AGW["API Gateway"]
AIS["AI Service"]
WW["Web Widget"]
PG["PostgreSQL"]
REDIS["Redis"]
DC --> AGW
DC --> AIS
DC --> WW
DC --> PG
DC --> REDIS
end
subgraph "Production"
DCP["docker-compose.prod.yml"]
DCP --> AGW
DCP --> AIS
DCP --> WW
DCP --> PG
DCP --> REDIS
end
```

**Diagram sources**
- [docker-compose.yml](file://docker-compose.yml)
- [docker-compose.prod.yml](file://docker-compose.prod.yml)

**Section sources**
- [docker-compose.yml](file://docker-compose.yml)
- [docker-compose.prod.yml](file://docker-compose.prod.yml)

## Core Components
- API Gateway: Exposes REST endpoints, manages authentication, rate limiting, CORS, and integrates with external systems via webhook handlers.
- AI Service: Provides AI model inference and embedding capabilities behind a Uvicorn server.
- Web Widget: Serves the customer-facing dashboard and chat interface.

Key deployment artifacts:
- Container images built from Dockerfiles in each service module.
- Environment-specific compose files orchestrating services, networks, volumes, and secrets.

**Section sources**
- [api-gateway/Dockerfile](file://api-gateway/Dockerfile)
- [ai-service/Dockerfile](file://ai-service/Dockerfile)
- [web-widget/Dockerfile](file://web-widget/Dockerfile)

## Architecture Overview
The system uses a microservices architecture with clear separation of concerns:
- API Gateway handles authentication, tenant isolation, and routes requests to downstream services.
- AI Service performs AI-related tasks and exposes health checks.
- Web Widget provides the customer-facing UI and interacts with the gateway.

```mermaid
graph TB
Client["Client Browser/App"]
GW["API Gateway"]
AI["AI Service"]
WW["Web Widget"]
DB["PostgreSQL"]
CACHE["Redis"]
Client --> GW
Client --> WW
GW --> DB
GW --> CACHE
GW --> AI
WW --> GW
```

**Diagram sources**
- [docker-compose.yml](file://docker-compose.yml)
- [api-gateway/src/main/java/com/smarttijara/webhook/EvolutionApiService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionApiService.java)
- [api-gateway/src/main/java/com/smarttijara/conversation/ConversationController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationController.java)

## Detailed Component Analysis

### API Gateway Deployment
- Containerization: Built from a multi-stage Maven build followed by a minimal JRE runtime image.
- Ports: Exposed internally for inter-service communication; reverse proxy handles external exposure in production.
- Dependencies: Depends on PostgreSQL and Redis for persistence and streaming.
- Security: JWT-based authentication filter and Spring Security configuration manage access control and CORS.
- Health: Exposes a health endpoint for readiness/liveness probes.

```mermaid
classDiagram
class JwtAuthFilter {
+doFilter(request, response, chain)
}
class SecurityConfig {
+configure(http)
}
class HealthController {
+health()
}
JwtAuthFilter --> SecurityConfig : "configured by"
HealthController --> SecurityConfig : "secured by"
```

**Diagram sources**
- [api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java)
- [api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java)
- [api-gateway/src/main/java/com/smarttijara/web/HealthController.java](file://api-gateway/src/main/java/com/smarttijara/web/HealthController.java)

**Section sources**
- [api-gateway/Dockerfile](file://api-gateway/Dockerfile)
- [api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java)
- [api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java)
- [api-gateway/src/main/java/com/smarttijara/web/HealthController.java](file://api-gateway/src/main/java/com/smarttijara/web/HealthController.java)

### AI Service Deployment
- Containerization: Multi-stage Python build with optimized base image and pre-warmed model assets.
- Ports: Exposed internally; health check configured via startup probe.
- Workers: Single-worker Uvicorn process suitable for small-scale deployments.

```mermaid
flowchart TD
Start(["Container Start"]) --> InstallDeps["Install Python Dependencies"]
InstallDeps --> WarmModel["Pre-warm Model Assets"]
WarmModel --> RunUvicorn["Start Uvicorn Worker"]
RunUvicorn --> HealthProbe["Expose Health Endpoint"]
HealthProbe --> Ready(["Service Ready"])
```

**Diagram sources**
- [ai-service/Dockerfile](file://ai-service/Dockerfile)

**Section sources**
- [ai-service/Dockerfile](file://ai-service/Dockerfile)

### Web Widget Deployment
- Containerization: Next.js application built into a production-ready static site served by a lightweight runtime.
- Ports: Exposed internally; reverse proxy handles TLS termination and external traffic.

**Section sources**
- [web-widget/Dockerfile](file://web-widget/Dockerfile)

### Local Development Orchestration (docker-compose.yml)
- Services: API Gateway, AI Service, Web Widget, PostgreSQL, Redis.
- Networking: Shared network for service discovery.
- Volumes: Persistent volumes for database and cache data.
- Environment: Development defaults for ports, credentials, and feature flags.
- Health Checks: Probes configured per service for readiness and liveness.

```mermaid
sequenceDiagram
participant Dev as "Developer"
participant Compose as "docker-compose.yml"
participant AGW as "API Gateway"
participant AIS as "AI Service"
participant WW as "Web Widget"
Dev->>Compose : up -d
Compose->>AGW : start service
Compose->>AIS : start service
Compose->>WW : start service
Dev->>AGW : access /health
AGW-->>Dev : OK
Dev->>WW : access /
WW-->>Dev : Dashboard loaded
```

**Diagram sources**
- [docker-compose.yml](file://docker-compose.yml)

**Section sources**
- [docker-compose.yml](file://docker-compose.yml)

### Production Orchestration (docker-compose.prod.yml)
- Services: Same as development with production-grade overrides.
- Environment Variables: Secrets and configuration injected via environment variables.
- Volume Mounts: Persistent volumes for PostgreSQL and Redis data.
- Service Dependencies: Explicit dependencies to ensure startup order.
- Reverse Proxy: External load balancer or ingress terminates TLS and forwards to API Gateway.

```mermaid
graph TB
LB["Load Balancer/Ingress"]
AGW["API Gateway"]
AIS["AI Service"]
WW["Web Widget"]
PG["PostgreSQL"]
RDS["Redis"]
LB --> AGW
AGW --> PG
AGW --> RDS
AGW --> AIS
WW --> AGW
```

**Diagram sources**
- [docker-compose.prod.yml](file://docker-compose.prod.yml)

**Section sources**
- [docker-compose.prod.yml](file://docker-compose.prod.yml)

## Dependency Analysis
Inter-service dependencies and runtime requirements:
- API Gateway depends on PostgreSQL for relational data and Redis for streaming and caching.
- AI Service is independent but integrated via API Gateway.
- Web Widget communicates exclusively with API Gateway.

```mermaid
graph LR
AGW["API Gateway"] --> PG["PostgreSQL"]
AGW --> RDS["Redis"]
AGW --> AIS["AI Service"]
WW["Web Widget"] --> AGW
```

**Diagram sources**
- [docker-compose.yml](file://docker-compose.yml)
- [docker-compose.prod.yml](file://docker-compose.prod.yml)

**Section sources**
- [docker-compose.yml](file://docker-compose.yml)
- [docker-compose.prod.yml](file://docker-compose.prod.yml)

## Performance Considerations
- Scaling Strategies:
  - API Gateway: Scale horizontally behind a load balancer; ensure stateless design and shared Redis for session/streaming.
  - AI Service: Scale horizontally with multiple workers per container; monitor memory usage due to model assets.
  - Web Widget: Stateless static site; scale via CDN and reverse proxy.
- Resource Requirements:
  - PostgreSQL: Provision sufficient CPU, memory, and IOPS; enable extensions and vector indexing.
  - Redis: Prefer dedicated instance(s) for pub/sub and caching.
  - AI Service: Allocate headroom for model memory; consider GPU acceleration if available.
- Caching and Streaming:
  - Use Redis streams for asynchronous message processing.
  - Enable connection pooling and keep-alive for database and external API calls.
- Database Optimization:
  - Ensure vector extension is enabled and HNSW index exists for similarity search.
  - Run initialization scripts to set up required extensions and indexes.

**Section sources**
- [postgres-init/init-extensions.sql](file://postgres-init/init-extensions.sql)
- [scripts/db/ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)

## Troubleshooting Guide
- Health Checks:
  - API Gateway exposes a health endpoint for readiness/liveness.
  - AI Service includes a startup health probe during container initialization.
- Logs:
  - Enable structured logging in Spring Boot and FastAPI; centralize logs using a log aggregator.
  - Ensure sensitive data is sanitized before logging.
- Connectivity:
  - Verify service discovery and port mappings in docker-compose.
  - Confirm environment variables for database and Redis connectivity.
- Database Initialization:
  - Ensure PostgreSQL extensions and vector index are applied during bootstrap.

```mermaid
sequenceDiagram
participant Probe as "Health Probe"
participant HC as "HealthController"
participant DB as "PostgreSQL"
participant Cache as "Redis"
Probe->>HC : GET /health
HC->>DB : ping
DB-->>HC : OK
HC->>Cache : ping
Cache-->>HC : OK
HC-->>Probe : OK
```

**Diagram sources**
- [api-gateway/src/main/java/com/smarttijara/web/HealthController.java](file://api-gateway/src/main/java/com/smarttijara/web/HealthController.java)

**Section sources**
- [api-gateway/src/main/java/com/smarttijara/web/HealthController.java](file://api-gateway/src/main/java/com/smarttijara/web/HealthController.java)
- [ai-service/Dockerfile](file://ai-service/Dockerfile)

## Conclusion
SmartTijara’s deployment model leverages containerized microservices with clear separation of concerns. The docker-compose files define both local development and production-grade orchestration. Production deployments require careful attention to environment variables, persistent volumes, service dependencies, scaling, performance, monitoring, logging, and security. The included health endpoints and initialization scripts support reliable operations.

## Appendices

### Environment Variables and Configuration
- API Gateway:
  - Database and Redis URLs, credentials, and timeouts.
  - JWT configuration and CORS settings.
  - Rate limiting and tenant isolation parameters.
- AI Service:
  - Model asset paths and inference parameters.
  - Logging level and worker count.
- Web Widget:
  - Backend API base URL and feature flags.
  - CDN and analytics configuration.

**Section sources**
- [api-gateway/src/main/resources/application.yml](file://api-gateway/src/main/resources/application.yml)
- [docker-compose.prod.yml](file://docker-compose.prod.yml)

### Security Considerations
- Network Configuration:
  - Restrict inbound ports; expose only necessary ports externally.
  - Use internal networks for service-to-service communication.
- SSL/TLS Termination:
  - Terminate TLS at the load balancer or ingress; configure appropriate ciphers and certificates.
- Access Controls:
  - Enforce JWT-based authentication and authorization.
  - Apply rate limiting and origin validation.
- Secrets Management:
  - Store secrets in environment variables or secret managers; avoid committing secrets to repositories.

**Section sources**
- [SECURITY.md](file://SECURITY.md)
- [api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java)
- [api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java)

### Monitoring and Logging
- Metrics:
  - Expose Prometheus-compatible metrics from API Gateway and AI Service.
  - Track request latency, error rates, and queue sizes for Redis streams.
- Logs:
  - Structured JSON logs; sanitize sensitive fields.
  - Centralized collection via log aggregation platform.
- Alerts:
  - Configure alerts for health check failures, high error rates, and resource exhaustion.

[No sources needed since this section provides general guidance]

### Backup and Disaster Recovery
- Database Backups:
  - Schedule regular logical backups of PostgreSQL; retain multiple retention cycles.
  - Validate restore procedures periodically.
- Volume Backups:
  - Snapshot persistent volumes for PostgreSQL and Redis data.
- Recovery Drills:
  - Conduct periodic DR tests to validate failover and restore timelines.

[No sources needed since this section provides general guidance]

### Maintenance Procedures
- Rolling Updates:
  - Use zero-downtime deployments with rolling restarts and readiness probes.
- Dependency Updates:
  - Regularly update base images and dependencies; scan for vulnerabilities.
- Database Maintenance:
  - Vacuum/analyze and reindex as needed; monitor vector index performance.

[No sources needed since this section provides general guidance]