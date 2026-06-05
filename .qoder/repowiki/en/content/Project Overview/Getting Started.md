# Getting Started

<cite>
**Referenced Files in This Document**
- [README.md](file://README.md)
- [docker-compose.yml](file://docker-compose.yml)
- [docker-compose.prod.yml](file://docker-compose.prod.yml)
- [api-gateway/src/main/resources/application.yml](file://api-gateway/src/main/resources/application.yml)
- [api-gateway/Dockerfile](file://api-gateway/Dockerfile)
- [ai-service/Dockerfile](file://ai-service/Dockerfile)
- [web-widget/Dockerfile](file://web-widget/Dockerfile)
- [web-widget/next.config.ts](file://web-widget/next.config.ts)
- [web-widget/package.json](file://web-widget/package.json)
- [postgres-init/init-extensions.sql](file://postgres-init/init-extensions.sql)
- [scripts/db/ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)
</cite>

## Table of Contents
1. [Introduction](#introduction)
2. [Prerequisites](#prerequisites)
3. [Quick Setup](#quick-setup)
4. [Environment Variables](#environment-variables)
5. [Initial Service Startup](#initial-service-startup)
6. [Verification Checklist](#verification-checklist)
7. [Basic Usage Examples](#basic-usage-examples)
8. [Architecture Overview](#architecture-overview)
9. [Troubleshooting Guide](#troubleshooting-guide)
10. [Conclusion](#conclusion)

## Introduction
SmartTijara is an omnichannel AI sales agent for e-commerce that integrates WhatsApp Business and a web widget. It provides a complete solution for customer engagement with AI-powered assistance, automated onboarding, and scalable infrastructure using Docker Compose.

This guide focuses on quick onboarding for first-time users, covering prerequisites, environment setup, service startup, and initial verification steps. It also includes practical usage examples and troubleshooting tips to help both technical and non-technical users get up and running efficiently.

## Prerequisites
Before installing SmartTijara, ensure your system meets the following requirements:

- Docker Engine and Docker Compose installed and running
- Java 17+ (required for building Spring Boot services)
- Python 3.9+ (required for AI service and related scripts)
- PostgreSQL 15+ (automatically provisioned via Docker Compose)
- Git (optional, for cloning the repository)

These prerequisites enable you to build and run all components locally using the provided Docker configurations.

**Section sources**
- [docker-compose.yml:35-63](file://docker-compose.yml#L35-L63)
- [docker-compose.yml:82-125](file://docker-compose.yml#L82-L125)
- [docker-compose.yml:187-199](file://docker-compose.yml#L187-L199)

## Quick Setup
Follow these steps to install and start SmartTijara:

1. Clone the repository (if not already present)
2. Prepare environment variables as described in Environment Variables
3. Start services using Docker Compose
4. Verify services are healthy
5. Complete initial configuration and onboarding

```mermaid
flowchart TD
Start(["Start"]) --> PrepareEnv["Prepare environment variables<br/>and secrets"]
PrepareEnv --> BuildCompose["Build and start services<br/>with Docker Compose"]
BuildCompose --> HealthChecks["Run health checks<br/>for all services"]
HealthChecks --> Configure["Configure initial settings<br/>and onboarding"]
Configure --> Verify["Verify services and integrations"]
Verify --> Done(["Ready to use"])
```

**Section sources**
- [docker-compose.yml:126-167](file://docker-compose.yml#L126-L167)
- [docker-compose.yml:187-232](file://docker-compose.yml#L187-L232)

## Environment Variables
Create a `.env` file at the repository root with the following variables. These values are referenced by Docker Compose and application configurations.

Required variables:
- POSTGRES_USER: PostgreSQL username
- POSTGRES_PASSWORD: PostgreSQL password
- POSTGRES_DB: PostgreSQL database name
- REDIS_PASSWORD: Redis password
- EVOLUTION_API_KEY: Evolution API key for authentication
- EVOLUTION_WEBHOOK_SECRET: Secret used to secure webhook endpoints
- SMARTTIJARA_SECURITY_JWT_SECRET: JWT secret for API authentication
- SMARTTIJARA_EVOLUTION_AUTO_WEBHOOK: Enable auto-webhook registration (default true)
- SMARTTIJARA_GATEWAY_WEBHOOK_URL: Public base URL for gateway webhook

Optional variables (for advanced setups):
- FIRECRAWL_API_KEY: API key for Firecrawl integration
- SMARTTIJARA_AI_READ_TIMEOUT: AI service read timeout
- SMARTTIJARA_AI_INGEST_READ_TIMEOUT: AI ingestion read timeout

Notes:
- Ensure EVOLUTION_WEBHOOK_SECRET matches the value used in Evolution webhook configuration
- Use strong random values for secrets (POSTGRES_PASSWORD, REDIS_PASSWORD, JWT_SECRET)
- For production deployments, review and adjust timeouts and resource limits

**Section sources**
- [docker-compose.yml:39-46](file://docker-compose.yml#L39-L46)
- [docker-compose.yml:132-149](file://docker-compose.yml#L132-L149)
- [api-gateway/src/main/resources/application.yml:161-169](file://api-gateway/src/main/resources/application.yml#L161-L169)

## Initial Service Startup
Start all services using Docker Compose:

```bash
# Start all services in detached mode
docker compose up -d

# Monitor service startup
docker compose ps

# View logs for troubleshooting
docker compose logs -f
```

Expected startup order:
1. PostgreSQL (with pgvector extension)
2. Redis
3. Vector index initialization
4. API Gateway (Spring Boot)
5. AI Service (FastAPI)
6. Evolution API
7. Web Widget (Next.js)
8. Optional: Firecrawl stack and Langfuse telemetry

Key ports:
- API Gateway: localhost:8080
- Web Widget: localhost:3000
- Evolution API: localhost:8082
- PostgreSQL: localhost:5432
- Redis: localhost:6379

**Section sources**
- [docker-compose.yml:152-161](file://docker-compose.yml#L152-L161)
- [docker-compose.yml:194-197](file://docker-compose.yml#L194-L197)
- [docker-compose.yml:204-205](file://docker-compose.yml#L204-L205)

## Verification Checklist
After starting services, verify each component:

1. Database health
   - PostgreSQL: healthcheck configured with readiness probe
   - Vector extensions: pgvector initialized during startup

2. Core services
   - API Gateway: readiness probe at /actuator/health/readiness
   - AI Service: FastAPI service reachable on port 8001
   - Web Widget: Next.js app running on port 3000

3. External integrations
   - Evolution API: reachable at localhost:8082
   - Redis: ping successful with configured password

4. Network connectivity
   - All containers on the same Docker network
   - Internal DNS resolution between services

Common verification commands:
```bash
# Check service health
curl http://localhost:8080/actuator/health/readiness

# Access web widget
open http://localhost:3000

# Verify Evolution API
curl http://localhost:8082

# Check PostgreSQL extensions
docker compose exec postgres psql -U ${POSTGRES_USER} -d ${POSTGRES_DB} -c "SELECT * FROM pg_extension;"
```

**Section sources**
- [docker-compose.yml:51-55](file://docker-compose.yml#L51-L55)
- [docker-compose.yml:75-79](file://docker-compose.yml#L75-L79)
- [docker-compose.yml:156-161](file://docker-compose.yml#L156-L161)
- [docker-compose.yml:290-294](file://docker-compose.yml#L290-L294)

## Basic Usage Examples
Complete these essential tasks to validate your SmartTijara setup:

### Register as a seller
1. Navigate to the web dashboard at http://localhost:3000
2. Click "Register" and fill in seller details
3. Complete the onboarding process
4. Obtain your seller ID for subsequent steps

Expected outcome:
- Access to the seller dashboard
- Ability to configure AI prompts and manage products
- JWT token for authenticated API access

### Connect WhatsApp Business API
1. In the seller dashboard, go to the "WhatsApp" section
2. Enter your WhatsApp Business account credentials
3. Configure webhook settings using the gateway URL
4. Verify webhook authentication with EVOLUTION_WEBHOOK_SECRET

Two webhook approaches are supported:
- Query parameter method: `?webhook_secret=<value>`
- Header method: `X-Smarttijara-Webhook-Secret: <value>`

Expected outcome:
- Active WhatsApp instance in Evolution
- Messages flowing from WhatsApp to SmartTijara
- Real-time chat interface in the web dashboard

### Test web widget integration
1. Add the widget script to your e-commerce website
2. Configure the widget with your seller ID
3. Open your website and test the chat interface
4. Send test messages and verify responses

Expected outcome:
- Chat widget appears on your site
- Messages are routed through the API Gateway
- AI-powered responses are delivered to customers

**Section sources**
- [README.md:14-30](file://README.md#L14-L30)
- [README.md:38-58](file://README.md#L38-L58)
- [web-widget/next.config.ts:17-23](file://web-widget/next.config.ts#L17-L23)

## Architecture Overview
SmartTijara uses a microservices architecture with Docker Compose for orchestration. The system consists of several interconnected services:

```mermaid
graph TB
subgraph "External Systems"
Customer["Customer Browser"]
WhatsApp["WhatsApp Business"]
Evolution["Evolution API"]
end
subgraph "SmartTijara Platform"
subgraph "Core Services"
APIGW["API Gateway<br/>(Spring Boot)"]
AIService["AI Service<br/>(FastAPI)"]
WebWidget["Web Widget<br/>(Next.js)"]
end
subgraph "Data Layer"
Postgres["PostgreSQL<br/>(pgvector)"]
Redis["Redis"]
end
subgraph "External Integrations"
Firecrawl["Firecrawl Stack"]
Langfuse["Langfuse Telemetry"]
end
end
Customer --> WebWidget
WebWidget --> APIGW
WhatsApp --> Evolution
Evolution --> APIGW
APIGW --> AIService
APIGW --> Postgres
APIGW --> Redis
AIService --> Postgres
AIService --> Redis
Firecrawl --> AIService
Langfuse --> AIService
```

**Diagram sources**
- [docker-compose.yml:35-63](file://docker-compose.yml#L35-L63)
- [docker-compose.yml:126-167](file://docker-compose.yml#L126-L167)
- [docker-compose.yml:187-232](file://docker-compose.yml#L187-L232)

Key architectural patterns:
- API Gateway pattern for centralized routing and authentication
- Microservices architecture with clear separation of concerns
- Event-driven communication using Redis streams
- Vector embeddings for AI-powered product search
- Multi-tenant support with tenant isolation

**Section sources**
- [docker-compose.yml:33-40](file://docker-compose.yml#L33-L40)
- [docker-compose.yml:126-167](file://docker-compose.yml#L126-L167)
- [docker-compose.yml:187-232](file://docker-compose.yml#L187-L232)

## Troubleshooting Guide
Common setup issues and solutions:

### Database Initialization Problems
**Issue**: PostgreSQL fails to start or extensions not loaded
**Solution**:
- Check init script execution: `docker compose logs postgres`
- Verify volume mounts for init scripts
- Ensure POSTGRES_USER and POSTGRES_PASSWORD are set correctly

### Service Dependencies Not Starting
**Issue**: Services fail to start due to missing dependencies
**Solution**:
- Review depends_on conditions in docker-compose.yml
- Check healthchecks for dependent services
- Restart services in proper order

### Authentication Failures
**Issue**: Webhook authentication errors between Evolution and API Gateway
**Solution**:
- Verify EVOLUTION_WEBHOOK_SECRET matches in both services
- Check header-based authentication method if using X-Smarttijara-Webhook-Secret
- Validate webhook URL format and seller UUID

### Port Conflicts
**Issue**: Ports already in use on host machine
**Solution**:
- Modify docker-compose.yml to use alternative ports
- Stop conflicting applications
- Use Docker's automatic port mapping

### Memory and Resource Constraints
**Issue**: Services crashing due to insufficient memory
**Solution**:
- Adjust resource limits in docker-compose.yml
- Reduce concurrent workers for AI service
- Scale down vector embedding operations

### Production Deployment Considerations
For production environments, review the production compose file:
- GPU acceleration for AI inference using vLLM
- Separate model storage volumes
- Enhanced security configurations

**Section sources**
- [docker-compose.yml:51-55](file://docker-compose.yml#L51-L55)
- [docker-compose.yml:156-161](file://docker-compose.yml#L156-L161)
- [docker-compose.yml:204-205](file://docker-compose.yml#L204-L205)
- [docker-compose.prod.yml:1-43](file://docker-compose.prod.yml#L1-L43)

## Conclusion
You now have a complete understanding of SmartTijara's architecture, prerequisites, and initial setup process. By following this guide, you should have all core services running, verified their health, and completed essential integrations with WhatsApp Business and the web widget.

For ongoing operations, monitor service health through the API Gateway's actuator endpoints, maintain secure environment variables, and scale resources according to your traffic needs. The modular architecture allows for easy expansion with additional channels and AI capabilities as your business grows.