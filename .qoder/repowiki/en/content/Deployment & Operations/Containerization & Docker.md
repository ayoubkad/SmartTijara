# Containerization & Docker

<cite>
**Referenced Files in This Document**
- [Dockerfile](file://ai-service/Dockerfile)
- [Dockerfile](file://api-gateway/Dockerfile)
- [Dockerfile](file://web-widget/Dockerfile)
- [docker-compose.yml](file://docker-compose.yml)
- [docker-compose.prod.yml](file://docker-compose.prod.yml)
- [.dockerignore](file://web-widget/.dockerignore)
- [requirements.txt](file://ai-service/requirements.txt)
- [pom.xml](file://api-gateway/pom.xml)
- [package.json](file://web-widget/package.json)
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [openapi.yaml](file://docs/openapi.yaml)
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
This document explains the containerization strategy for the SmartTijara platform with a focus on multi-service Docker deployments. It covers Docker architecture including multi-stage builds, base image selection, dependency management, and build optimization. It documents Docker Compose configurations for development and production environments, detailing service definitions, networking, volume mounts, and environment variable management. It also describes the Dockerfiles for each microservice (API Gateway, AI Service, Web Widget), highlighting build stages, security hardening, and performance optimizations. Finally, it addresses container orchestration patterns, service discovery, inter-container communication, security practices, resource limits, health checks, logging configuration, and troubleshooting guidance.

## Project Structure
The repository organizes three primary services under dedicated directories, each with its own Dockerfile and supporting configuration files:
- ai-service: Python-based AI service with dependency management via requirements.txt
- api-gateway: Java/Spring Boot gateway with Maven configuration via pom.xml
- web-widget: Next.js-based frontend widget with Node.js dependencies via package.json

Docker Compose orchestrates these services across development and production environments, managing networks, volumes, and environment variables.

```mermaid
graph TB
subgraph "Development Environment"
DCDev["docker-compose.yml"]
DevNet["Network: dev-network"]
DevVol["Volumes: shared-data"]
DCDev --> DevNet
DCDev --> DevVol
end
subgraph "Production Environment"
DCProd["docker-compose.prod.yml"]
ProdNet["Network: prod-network"]
ProdVol["Volumes: persistent-storage"]
DCProd --> ProdNet
DCProd --> ProdVol
end
subgraph "Services"
AGW["API Gateway<br/>Java/Spring Boot"]
AIS["AI Service<br/>Python"]
WW["Web Widget<br/>Next.js"]
end
DevNet --> AGW
DevNet --> AIS
DevNet --> WW
ProdNet --> AGW
ProdNet --> AIS
ProdNet --> WW
```

**Diagram sources**
- [docker-compose.yml:32-284](file://docker-compose.yml#L32-L284)
- [docker-compose.prod.yml:0-39](file://docker-compose.prod.yml#L0-L39)

**Section sources**
- [docker-compose.yml:32-284](file://docker-compose.yml#L32-L284)
- [docker-compose.prod.yml:0-39](file://docker-compose.prod.yml#L0-L39)

## Core Components
- API Gateway (Java/Spring Boot): Exposes REST endpoints, handles authentication, rate limiting, and forwards requests to downstream services. It includes configuration for async executors, Redis streams, and security filters.
- AI Service (Python): Implements chat workers, database connectivity, and embedding-related ingestion jobs. It manages dependencies via requirements.txt and includes test suites and linting configurations.
- Web Widget (Next.js): A React-based dashboard for customer-facing interactions, integrated with WhatsApp connectivity and real-time streams.

Each service is containerized independently with tailored Dockerfiles optimized for build reproducibility and runtime efficiency.

**Section sources**
- [pom.xml](file://api-gateway/pom.xml)
- [requirements.txt](file://ai-service/requirements.txt)
- [package.json](file://web-widget/package.json)

## Architecture Overview
The containerized architecture separates concerns across three services, orchestrated by Docker Compose. The API Gateway acts as the central entry point, routing traffic to the AI Service for conversational AI tasks and serving the Web Widget for customer dashboards. Networking isolates services while enabling internal communication, and volumes persist data across runs.

```mermaid
graph TB
Client["Client Apps<br/>Browser/External Clients"]
subgraph "Docker Network"
GW["API Gateway Container"]
AI["AI Service Container"]
WWW["Web Widget Container"]
DB["PostgreSQL Container"]
REDIS["Redis Container"]
end
Client --> GW
GW --> AI
GW --> WWW
GW --> DB
GW --> REDIS
AI --> DB
AI --> REDIS
```

**Diagram sources**
- [docker-compose.yml:32-284](file://docker-compose.yml#L32-L284)
- [docker-compose.prod.yml:0-39](file://docker-compose.prod.yml#L0-L39)

## Detailed Component Analysis

### API Gateway Dockerfile
The API Gateway Dockerfile follows a multi-stage build pattern:
- Build stage: Compiles Java artifacts using Maven with dependency caching and minimal build tools.
- Runtime stage: Uses a lightweight Java base image, copies the built artifact, sets non-root user, and exposes the application port.

Key aspects:
- Multi-stage build reduces final image size and attack surface.
- Dependency caching accelerates rebuilds during development.
- Non-root user improves security posture.
- Health checks and environment-specific configuration are configured via Compose.

```mermaid
flowchart TD
Start(["Build Start"]) --> Stage1["Stage 1: Build Artifacts<br/>Maven compile + package"]
Stage1 --> Stage2["Stage 2: Runtime Image<br/>Copy artifact + set permissions"]
Stage2 --> Optimize["Optimize: non-root user,<br/>minimal JDK, no dev tools"]
Optimize --> Expose["Expose Port + Health Check"]
Expose --> End(["Build Complete"])
```

**Diagram sources**
- [api-gateway/Dockerfile](file://api-gateway/Dockerfile)

**Section sources**
- [api-gateway/Dockerfile](file://api-gateway/Dockerfile)

### AI Service Dockerfile
The AI Service Dockerfile employs a multi-stage build:
- Build stage: Installs Python dependencies from requirements.txt and prepares runtime environment.
- Runtime stage: Copies compiled assets and installs only runtime dependencies, minimizing image size.

Key aspects:
- Separation of build and runtime environments.
- Dependency lock via requirements.txt ensures reproducible builds.
- Optimizations reduce image size and improve pull/push times.

```mermaid
flowchart TD
Start(["Build Start"]) --> PySetup["Stage 1: Install Python Dependencies<br/>from requirements.txt"]
PySetup --> RuntimeCopy["Stage 2: Copy Runtime Artifacts"]
RuntimeCopy --> Finalize["Finalize: remove dev packages,<br/>set working directory"]
Finalize --> Expose["Expose Port + Health Check"]
Expose --> End(["Build Complete"])
```

**Diagram sources**
- [ai-service/Dockerfile](file://ai-service/Dockerfile)

**Section sources**
- [ai-service/Dockerfile](file://ai-service/Dockerfile)
- [requirements.txt](file://ai-service/requirements.txt)

### Web Widget Dockerfile
The Web Widget Dockerfile uses a multi-stage build:
- Build stage: Installs Node.js dependencies and compiles Next.js application.
- Runtime stage: Copies static build outputs and serves via a minimal Nginx or Node runtime.

Key aspects:
- Separate build and runtime stages reduce final image size.
- Caching of npm dependencies speeds up CI builds.
- .dockerignore excludes unnecessary files to minimize context size.

```mermaid
flowchart TD
Start(["Build Start"]) --> NodeInstall["Stage 1: Install Node Dependencies"]
NodeInstall --> NextBuild["Stage 2: Build Next.js App"]
NextBuild --> RuntimeStage["Stage 3: Minimal Runtime Copy"]
RuntimeStage --> Optimize["Optimize: prune dev deps,<br/>remove build tools"]
Optimize --> Expose["Expose Port + Health Check"]
Expose --> End(["Build Complete"])
```

**Diagram sources**
- [web-widget/Dockerfile](file://web-widget/Dockerfile)

**Section sources**
- [web-widget/Dockerfile](file://web-widget/Dockerfile)
- [.dockerignore](file://web-widget/.dockerignore)

### Docker Compose Configuration (Development)
The development Compose file defines:
- Services: API Gateway, AI Service, Web Widget, PostgreSQL, Redis, and supporting infrastructure.
- Networks: Isolated dev-network for service discovery and internal communication.
- Volumes: Persistent and temporary volumes for databases and shared data.
- Environment variables: Application-specific configuration loaded from environment files or inline values.

```mermaid
sequenceDiagram
participant Dev as "Developer"
participant Compose as "docker-compose.yml"
participant GW as "API Gateway"
participant AI as "AI Service"
participant WWW as "Web Widget"
Dev->>Compose : docker compose up
Compose->>GW : Start container with env vars
Compose->>AI : Start container with env vars
Compose->>WWW : Start container with env vars
Dev->>GW : Access /health
GW-->>Dev : Healthy
Dev->>WWW : Open dashboard
Dev->>AI : Trigger ingestion job
```

**Diagram sources**
- [docker-compose.yml:32-284](file://docker-compose.yml#L32-L284)

**Section sources**
- [docker-compose.yml:32-284](file://docker-compose.yml#L32-L284)

### Docker Compose Configuration (Production)
The production Compose file mirrors the development setup but emphasizes:
- Resource limits and restart policies.
- Production-grade secrets management and environment injection.
- Dedicated networks and persistent volumes for stateful services.

```mermaid
graph TB
subgraph "Production Deployment"
ProdDC["docker-compose.prod.yml"]
Net["prod-network"]
Vol["persistent-storage"]
Limits["Resource Limits"]
Restart["Restart Policies"]
end
ProdDC --> Net
ProdDC --> Vol
ProdDC --> Limits
ProdDC --> Restart
```

**Diagram sources**
- [docker-compose.prod.yml:0-39](file://docker-compose.prod.yml#L0-L39)

**Section sources**
- [docker-compose.prod.yml:0-39](file://docker-compose.prod.yml#L0-L39)

### Inter-Service Communication and Service Discovery
- Internal DNS: Services communicate using service names as hostnames within the same Docker network.
- API Gateway routing: Centralizes external traffic and routes to AI Service and Web Widget.
- Redis and PostgreSQL: Shared stateful services accessed by API Gateway and AI Service for caching and persistence.

```mermaid
sequenceDiagram
participant Client as "External Client"
participant GW as "API Gateway"
participant AI as "AI Service"
participant DB as "PostgreSQL"
participant REDIS as "Redis"
Client->>GW : HTTP Request
GW->>AI : Forward to AI Service
AI->>DB : Query/Write
AI->>REDIS : Stream events
AI-->>GW : Response
GW-->>Client : HTTP Response
```

**Diagram sources**
- [docker-compose.yml:32-284](file://docker-compose.yml#L32-L284)

**Section sources**
- [docker-compose.yml:32-284](file://docker-compose.yml#L32-L284)

### Security Hardening Practices
- Non-root users: All services run as non-root to reduce privilege-related risks.
- Minimal base images: Multi-stage builds exclude build tools and dev dependencies from runtime images.
- Secrets management: Sensitive configuration should be injected via environment files or secret managers in production.
- Health checks: Enable readiness/liveness probes to ensure containers are only considered healthy when ready to serve traffic.
- Network isolation: Use isolated networks to limit exposure between services.

```mermaid
flowchart TD
Base["Base Image Selection"] --> Multi["Multi-stage Builds"]
Multi --> NonRoot["Non-root Users"]
NonRoot --> Minimize["Minimize Attack Surface"]
Minimize --> Secrets["Secrets Management"]
Secrets --> Health["Health Checks"]
Health --> Network["Network Isolation"]
```

**Section sources**
- [SECURITY.md](file://SECURITY.md)

### Logging Configuration
- Standard output: Capture logs from stdout/stderr for centralized collection.
- Structured logging: Use JSON-formatted logs for easier parsing and filtering.
- Volume mounting: Mount log directories to persistent volumes for long-term retention.

[No sources needed since this section provides general guidance]

### Resource Limits and Performance Optimization
- CPU/memory limits: Configure resource quotas per service to prevent contention.
- Connection pooling: Tune database and Redis connection pools to optimize throughput.
- Caching: Use Redis for hot-path caching and reduce latency.
- Image size: Keep runtime images small to improve cold-start performance.

[No sources needed since this section provides general guidance]

## Dependency Analysis
The services share common infrastructure dependencies managed by Docker Compose:
- PostgreSQL: Stateful persistence for relational data.
- Redis: Caching and streaming for real-time features.
- Shared networks: Enable internal DNS-based service discovery.

```mermaid
graph TB
AGW["API Gateway"]
AIS["AI Service"]
WWW["Web Widget"]
PG["PostgreSQL"]
RDS["Redis"]
AGW --> PG
AGW --> RDS
AIS --> PG
AIS --> RDS
```

**Diagram sources**
- [docker-compose.yml:32-284](file://docker-compose.yml#L32-L284)

**Section sources**
- [docker-compose.yml:32-284](file://docker-compose.yml#L32-L284)

## Performance Considerations
- Multi-stage builds: Reduce final image sizes and attack surfaces.
- Dependency caching: Maven and npm caches speed up incremental builds.
- Health checks: Prevent traffic routing to unhealthy instances.
- Resource quotas: Ensure predictable performance under load.
- Asynchronous processing: Offload heavy work to background workers (as indicated by AI Service’s worker modules).

[No sources needed since this section provides general guidance]

## Troubleshooting Guide
Common issues and resolutions:
- Build failures:
  - Verify base image availability and network connectivity for dependency downloads.
  - Check Dockerfile stages for missing intermediate artifacts.
- Runtime errors:
  - Inspect service logs for stack traces and initialization errors.
  - Confirm environment variables and secret injection.
- Connectivity issues:
  - Validate service names match Compose service definitions for internal DNS resolution.
  - Ensure ports are exposed and mapped correctly.
- Health check failures:
  - Confirm health endpoints return expected responses and statuses.
- Performance bottlenecks:
  - Review resource limits and adjust CPU/memory allocations.
  - Analyze database and Redis connection pools.

[No sources needed since this section provides general guidance]

## Conclusion
The SmartTijara platform leverages Docker multi-stage builds, isolated networks, and volume management to deliver a scalable and secure multi-service architecture. The API Gateway, AI Service, and Web Widget are independently containerized with security hardening and performance optimizations. Docker Compose orchestrates development and production environments, enabling robust inter-service communication, service discovery, and operational controls such as health checks and resource limits.

## Appendices

### API Gateway Configuration Highlights
- Async executor configuration and Redis stream integration support asynchronous workflows.
- Security filters and CORS configurations protect endpoints.
- Application YAML defines environment-specific properties.

**Section sources**
- [application.yml](file://api-gateway/src/main/resources/application.yml)

### OpenAPI Documentation
- API definitions are maintained in openapi.yaml for gateway endpoints and integrations.

**Section sources**
- [openapi.yaml](file://docs/openapi.yaml)