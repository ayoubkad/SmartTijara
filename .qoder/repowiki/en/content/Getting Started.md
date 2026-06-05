# Getting Started

<cite>
**Referenced Files in This Document**
- [README.md](file://README.md)
- [docker-compose.yml](file://docker-compose.yml)
- [docker-compose.prod.yml](file://docker-compose.prod.yml)
- [postgres-init/init-extensions.sql](file://postgres-init/init-extensions.sql)
- [scripts/db/ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)
- [api-gateway/src/main/resources/application.yml](file://api-gateway/src/main/resources/application.yml)
- [api-gateway/src/main/java/com/smarttijara/ApiGatewayApplication.java](file://api-gateway/src/main/java/com/smarttijara/ApiGatewayApplication.java)
- [web-widget/Dockerfile](file://web-widget/Dockerfile)
- [web-widget/package.json](file://web-widget/package.json)
- [web-widget/next.config.ts](file://web-widget/next.config.ts)
- [web-widget/lib/api.ts](file://web-widget/lib/api.ts)
- [web-widget/components/WhatsAppConnexionCard.tsx](file://web-widget/components/WhatsAppConnexionCard.tsx)
- [ai-service/Dockerfile](file://ai-service/Dockerfile)
- [ai-service/requirements.txt](file://ai-service/requirements.txt)
- [ai-service/app/main.py](file://ai-service/app/main.py)
</cite>

## Table of Contents
1. [Introduction](#introduction)
2. [Prerequisites](#prerequisites)
3. [Quick Setup with Docker Compose](#quick-setup-with-docker-compose)
4. [Environment Variables and Configuration](#environment-variables-and-configuration)
5. [Database Initialization](#database-initialization)
6. [Service Startup Procedures](#service-startup-procedures)
7. [Basic Usage Scenarios](#basic-usage-scenarios)
8. [Verification Steps](#verification-steps)
9. [Troubleshooting Guide](#troubleshooting-guide)
10. [Conclusion](#conclusion)

## Introduction
SmartTijara is a platform that integrates a gateway API, an AI service, and a Next.js web widget to support business onboarding, customer conversations via WhatsApp, and product management. It uses Docker Compose to orchestrate services locally for rapid development and testing.

This guide focuses on getting you up and running quickly, covering prerequisites, environment setup, configuration, database initialization, service startup, basic usage, verification, and troubleshooting.

## Prerequisites
Ensure your local machine meets the following requirements before proceeding:
- Docker Engine and Docker Compose installed and running
- Java 17+ (required for the Java-based API gateway)
- Python 3.10+ (required for the AI service)
- Node.js 18+ (required for the Next.js web widget)

These requirements align with the technologies used by the gateway, AI service, and web widget modules.

**Section sources**
- [api-gateway/src/main/java/com/smarttijara/ApiGatewayApplication.java:1-50](file://api-gateway/src/main/java/com/smarttijara/ApiGatewayApplication.java#L1-L50)
- [ai-service/Dockerfile:1-50](file://ai-service/Dockerfile#L1-L50)
- [web-widget/Dockerfile:1-50](file://web-widget/Dockerfile#L1-L50)

## Quick Setup with Docker Compose
Follow these steps to set up the development environment using Docker Compose:

1. Clone or prepare the repository locally.
2. From the repository root, start all services defined in the compose file:
   - Use the default compose file for development:
     - Command: docker compose up -d
   - Alternatively, use the production compose file for a production-like setup:
     - Command: docker compose -f docker-compose.prod.yml up -d
3. Wait for all containers to initialize. You can monitor logs with:
   - docker compose logs -f

Notes:
- The default compose file orchestrates the gateway, AI service, web widget, database, and related infrastructure.
- The production compose file defines a separate set of services and configurations.

**Section sources**
- [docker-compose.yml:1-200](file://docker-compose.yml#L1-L200)
- [docker-compose.prod.yml:1-200](file://docker-compose.prod.yml#L1-L200)

## Environment Variables and Configuration
Configure the platform by setting environment variables and reviewing service-specific configuration files.

- API Gateway configuration
  - Review and customize application properties for the gateway module:
    - Path: api-gateway/src/main/resources/application.yml
  - Key areas to review:
    - Database connection settings
    - Security and JWT configuration
    - Evolution API and webhook settings
    - CORS and rate limit policies
- Web Widget configuration
  - Review the Next.js configuration and environment settings:
    - Path: web-widget/next.config.ts
    - Path: web-widget/package.json (scripts and dependencies)
  - The widget communicates with the gateway via API endpoints defined in:
    - Path: web-widget/lib/api.ts
- AI Service configuration
  - Review the AI service Dockerfile and requirements:
    - Path: ai-service/Dockerfile
    - Path: ai-service/requirements.txt
  - The AI service entrypoint is defined in:
    - Path: ai-service/app/main.py

Tip: Set environment variables in your host shell or in a .env file consumed by Docker Compose to pass secrets and service URLs to containers.

**Section sources**
- [api-gateway/src/main/resources/application.yml:1-200](file://api-gateway/src/main/resources/application.yml#L1-L200)
- [web-widget/next.config.ts:1-120](file://web-widget/next.config.ts#L1-L120)
- [web-widget/package.json:1-120](file://web-widget/package.json#L1-L120)
- [web-widget/lib/api.ts:1-120](file://web-widget/lib/api.ts#L1-L120)
- [ai-service/Dockerfile:1-120](file://ai-service/Dockerfile#L1-L120)
- [ai-service/requirements.txt:1-120](file://ai-service/requirements.txt#L1-L120)
- [ai-service/app/main.py:1-120](file://ai-service/app/main.py#L1-L120)

## Database Initialization
SmartTijara provisions a PostgreSQL database and initializes extensions and vector indexes during startup.

- Extensions initialization
  - The database bootstrap script enables required PostgreSQL extensions:
    - Path: postgres-init/init-extensions.sql
- Vector index creation
  - A helper script ensures vector indexes are present:
    - Path: scripts/db/ensure_vector_index.sh
- Schema migrations
  - Flyway migrations are applied automatically by the gateway service:
    - Migration scripts are located under:
      - Path: api-gateway/src/main/resources/db/migration/

Recommended steps:
- Verify the database container starts successfully.
- Confirm that extensions and indexes are initialized after the first migration runs.
- If needed, re-run the index script manually against the database container.

**Section sources**
- [postgres-init/init-extensions.sql:1-120](file://postgres-init/init-extensions.sql#L1-L120)
- [scripts/db/ensure_vector_index.sh:1-120](file://scripts/db/ensure_vector_index.sh#L1-L120)
- [api-gateway/src/main/resources/db/migration/V1__init_schema.sql:1-120](file://api-gateway/src/main/resources/db/migration/V1__init_schema.sql#L1-L120)

## Service Startup Procedures
After starting the stack, the following services become available:

- API Gateway (Java/Spring Boot)
  - Exposed port and health endpoint are configured in:
    - Path: api-gateway/src/main/resources/application.yml
  - Entry point class:
    - Path: api-gateway/src/main/java/com/smarttijara/ApiGatewayApplication.java
- AI Service (Python/FastAPI)
  - Exposed port and readiness checks are defined in:
    - Path: ai-service/Dockerfile
    - Path: ai-service/app/main.py
- Web Widget (Next.js)
  - Build and runtime configuration:
    - Path: web-widget/Dockerfile
    - Path: web-widget/next.config.ts
  - API client for gateway communication:
    - Path: web-widget/lib/api.ts

Startup flow overview:
- Docker Compose brings up the gateway, AI service, database, and web widget.
- The gateway applies migrations and exposes APIs.
- The AI service becomes ready after Python dependencies are installed.
- The web widget builds and serves the frontend.

**Section sources**
- [api-gateway/src/main/resources/application.yml:1-200](file://api-gateway/src/main/resources/application.yml#L1-L200)
- [api-gateway/src/main/java/com/smarttijara/ApiGatewayApplication.java:1-120](file://api-gateway/src/main/java/com/smarttijara/ApiGatewayApplication.java#L1-L120)
- [ai-service/Dockerfile:1-120](file://ai-service/Dockerfile#L1-L120)
- [ai-service/app/main.py:1-120](file://ai-service/app/main.py#L1-L120)
- [web-widget/Dockerfile:1-120](file://web-widget/Dockerfile#L1-L120)
- [web-widget/next.config.ts:1-120](file://web-widget/next.config.ts#L1-L120)
- [web-widget/lib/api.ts:1-120](file://web-widget/lib/api.ts#L1-L120)

## Basic Usage Scenarios
This section demonstrates common tasks to validate your setup.

- Business registration
  - Use the gateway’s authentication and seller onboarding endpoints to register a new business account.
  - Reference: Authentication and seller-related controllers and services in the gateway module.
- WhatsApp instance setup
  - Provision a WhatsApp instance via the gateway’s provisioning service.
  - The web widget includes a component for connecting to WhatsApp:
    - Path: web-widget/components/WhatsAppConnexionCard.tsx
- Web widget integration
  - Access the Next.js dashboard and integrate the widget into your site.
  - The widget communicates with the gateway using:
    - Path: web-widget/lib/api.ts

Note: For detailed endpoint definitions and payloads, refer to the OpenAPI specification:
- Path: docs/openapi.yaml

**Section sources**
- [web-widget/components/WhatsAppConnexionCard.tsx:1-120](file://web-widget/components/WhatsAppConnexionCard.tsx#L1-L120)
- [web-widget/lib/api.ts:1-120](file://web-widget/lib/api.ts#L1-L120)
- [docs/openapi.yaml:1-200](file://docs/openapi.yaml#L1-L200)

## Verification Steps
Confirm successful installation and basic functionality:

- Health checks
  - Verify the gateway health endpoint responds:
    - Endpoint: GET /api/health
    - Reference: Health controller in the gateway module
- Database connectivity
  - Ensure migrations ran and tables exist:
    - Review migration scripts under:
      - Path: api-gateway/src/main/resources/db/migration/
- AI service readiness
  - Confirm the AI service container is healthy and reachable:
    - Path: ai-service/Dockerfile
- Web widget accessibility
  - Visit the Next.js frontend and log in to the dashboard:
    - Path: web-widget/next.config.ts
- WhatsApp connection
  - Use the widget’s connection card to initiate a session:
    - Path: web-widget/components/WhatsAppConnexionCard.tsx

**Section sources**
- [api-gateway/src/main/java/com/smarttijara/web/HealthController.java:1-120](file://api-gateway/src/main/java/com/smarttijara/web/HealthController.java#L1-L120)
- [api-gateway/src/main/resources/db/migration/V1__init_schema.sql:1-120](file://api-gateway/src/main/resources/db/migration/V1__init_schema.sql#L1-L120)
- [ai-service/Dockerfile:1-120](file://ai-service/Dockerfile#L1-L120)
- [web-widget/next.config.ts:1-120](file://web-widget/next.config.ts#L1-L120)
- [web-widget/components/WhatsAppConnexionCard.tsx:1-120](file://web-widget/components/WhatsAppConnexionCard.tsx#L1-L120)

## Troubleshooting Guide
Common setup issues and resolutions:

- Docker build failures
  - Symptom: Build errors for gateway, AI service, or web widget images.
  - Actions:
    - Verify Dockerfile syntax and base image availability.
    - Ensure network access for package managers (Maven, pip, npm).
    - Paths to review:
      - api-gateway/Dockerfile
      - ai-service/Dockerfile
      - web-widget/Dockerfile
- Port conflicts
  - Symptom: Containers fail to start due to port binding conflicts.
  - Actions:
    - Adjust exposed ports in the compose file or free conflicting ports.
    - Paths to review:
      - docker-compose.yml
      - docker-compose.prod.yml
- Database initialization errors
  - Symptom: Migrations fail or extensions missing.
  - Actions:
    - Re-run the extensions script and vector index script against the database container.
    - Paths to review:
      - postgres-init/init-extensions.sql
      - scripts/db/ensure_vector_index.sh
- AI service dependency issues
  - Symptom: Python packages not installing or service not starting.
  - Actions:
    - Confirm Python version compatibility and virtual environment setup.
    - Paths to review:
      - ai-service/requirements.txt
      - ai-service/Dockerfile
- Web widget build errors
  - Symptom: Next.js build fails or missing dependencies.
  - Actions:
    - Install dependencies and rebuild the project.
    - Paths to review:
      - web-widget/package.json
      - web-widget/next.config.ts

**Section sources**
- [docker-compose.yml:1-200](file://docker-compose.yml#L1-L200)
- [docker-compose.prod.yml:1-200](file://docker-compose.prod.yml#L1-L200)
- [postgres-init/init-extensions.sql:1-120](file://postgres-init/init-extensions.sql#L1-L120)
- [scripts/db/ensure_vector_index.sh:1-120](file://scripts/db/ensure_vector_index.sh#L1-L120)
- [ai-service/requirements.txt:1-120](file://ai-service/requirements.txt#L1-L120)
- [web-widget/package.json:1-120](file://web-widget/package.json#L1-L120)
- [web-widget/next.config.ts:1-120](file://web-widget/next.config.ts#L1-L120)

## Conclusion
You now have the essentials to install, configure, and validate SmartTijara locally. Use the gateway for business onboarding and customer conversations, the AI service for intelligent features, and the web widget for seamless integration. Refer to the troubleshooting guide for quick fixes and consult the OpenAPI spec for endpoint details.