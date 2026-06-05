# Environment Management

<cite>
**Referenced Files in This Document**
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [application-test.yml](file://api-gateway/src/test/resources/application-test.yml)
- [docker-compose.yml](file://docker-compose.yml)
- [docker-compose.prod.yml](file://docker-compose.prod.yml)
- [Dockerfile](file://api-gateway/Dockerfile)
- [GatewaySecurityProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/GatewaySecurityProperties.java)
- [JwtBeanConfiguration.java](file://api-gateway/src/main/java/com/smarttijara/config/JwtBeanConfiguration.java)
- [SecurityConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java)
- [PasswordEncoderConfiguration.java](file://api-gateway/src/main/java/com/smarttijara/config/PasswordEncoderConfiguration.java)
- [ApplicationClockConfiguration.java](file://api-gateway/src/main/java/com/smarttijara/config/ApplicationClockConfiguration.java)
- [EvolutionApiProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/EvolutionApiProperties.java)
- [RedisStreamConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/RedisStreamConfig.java)
- [CloudinaryConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/CloudinaryConfig.java)
- [AsyncProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/AsyncProperties.java)
- [RateLimitProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/RateLimitProperties.java)
- [WebhookStreamProperties.java](file://api-gateway/src/main/java/com/smarttijara/webhook/stream/WebhookStreamProperties.java)
- [Pom.xml](file://api-gateway/pom.xml)
- [PgVectorPostgresContainer.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/PgVectorPostgresContainer.java)
- [RegistrationOnboardingTest.java](file://api-gateway/src/test/java/com/smarttijara/auth/RegistrationOnboardingTest.java)
- [init-extensions.sql](file://postgres-init/init-extensions.sql)
- [ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)
- [V1__init_schema.sql](file://api-gateway/src/main/resources/db/migration/V1__init_schema.sql)
- [V7__add_pgvector_and_product_embeddings.sql](file://api-gateway/src/main/resources/db/migration/V7__add_pgvector_and_product_embeddings.sql)
- [V9__add_product_embeddings_hnsw_index_concurrently.sql](file://api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql)
- [V9__add_product_embeddings_hnsw_index_concurrently.sql.conf](file://api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql.conf)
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
This document provides comprehensive guidance for Environment Management in the SmartTijara project, focusing on configuration management across development, staging, and production environments. It explains environment variable configuration, property file management, secrets handling strategies, and the application.yml configuration structure. It also covers environment-specific overrides, profile-based configuration, sensitive data management using Docker Compose environment files, and practical examples for configuration templates, validation, and drift detection. Additionally, it documents database initialization scripts, extension loading, environment bootstrapping, and testing/validation approaches for robust deployments.

## Project Structure
The environment management spans several layers:
- Spring Boot configuration via application.yml and test-specific overrides
- Docker Compose orchestration with environment files for secrets and runtime configuration
- Java-based configuration classes that bind to properties and enforce validation
- Database migration scripts and initialization utilities for Postgres extensions and vector indices
- CI/testing utilities that dynamically inject environment values during test runs

```mermaid
graph TB
subgraph "Spring Boot Config"
AYML["application.yml"]
ATST["application-test.yml"]
CFGSEC["GatewaySecurityProperties.java"]
CFGJWT["JwtBeanConfiguration.java"]
CFGSEC2["SecurityConfig.java"]
ASYNCP["AsyncProperties.java"]
RATELP["RateLimitProperties.java"]
RSPROP["RedisStreamConfig.java"]
CLOUDCFG["CloudinaryConfig.java"]
end
subgraph "Docker Compose"
DCDEV["docker-compose.yml"]
DCPROD["docker-compose.prod.yml"]
ENVFILE[".env"]
end
subgraph "Database Init"
INITEXT["postgres-init/init-extensions.sql"]
MIG1["db/migration/V1__init_schema.sql"]
MIG7["db/migration/V7__add_pgvector_and_product_embeddings.sql"]
MIG9["db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql"]
MIG9CONF["db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql.conf"]
IDXSH["scripts/db/ensure_vector_index.sh"]
end
AYML --> CFGSEC
AYML --> CFGJWT
AYML --> CFGSEC2
AYML --> ASYNCP
AYML --> RATELP
AYML --> RSPROP
AYML --> CLOUDCFG
DCDEV --> ENVFILE
DCPROD --> ENVFILE
DCDEV --> INITEXT
DCDEV --> MIG1
DCDEV --> MIG7
DCDEV --> MIG9
DCDEV --> MIG9CONF
DCDEV --> IDXSH
```

**Diagram sources**
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [application-test.yml](file://api-gateway/src/test/resources/application-test.yml)
- [GatewaySecurityProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/GatewaySecurityProperties.java)
- [JwtBeanConfiguration.java](file://api-gateway/src/main/java/com/smarttijara/config/JwtBeanConfiguration.java)
- [SecurityConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java)
- [AsyncProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/AsyncProperties.java)
- [RateLimitProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/RateLimitProperties.java)
- [RedisStreamConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/RedisStreamConfig.java)
- [CloudinaryConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/CloudinaryConfig.java)
- [docker-compose.yml](file://docker-compose.yml)
- [docker-compose.prod.yml](file://docker-compose.prod.yml)
- [init-extensions.sql](file://postgres-init/init-extensions.sql)
- [V1__init_schema.sql](file://api-gateway/src/main/resources/db/migration/V1__init_schema.sql)
- [V7__add_pgvector_and_product_embeddings.sql](file://api-gateway/src/main/resources/db/migration/V7__add_pgvector_and_product_embeddings.sql)
- [V9__add_product_embeddings_hnsw_index_concurrently.sql](file://api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql)
- [V9__add_product_embeddings_hnsw_index_concurrently.sql.conf](file://api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql.conf)
- [ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)

**Section sources**
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [docker-compose.yml](file://docker-compose.yml)
- [docker-compose.prod.yml](file://docker-compose.prod.yml)

## Core Components
- Spring Boot configuration files define application-wide settings, including database connectivity, Redis, security, rate limiting, async behavior, and cloud integrations.
- Java configuration classes bind to properties with validation and bean creation for security, CORS, JWT encoding/decoding, and other services.
- Docker Compose orchestrates services and loads environment variables from a shared .env file for secrets and environment-specific overrides.
- Database migrations initialize schema and vector capabilities; scripts ensure Postgres extensions and indices are present.

Key configuration areas:
- Database connections and Flyway migrations
- AI service integration and webhook streaming
- Security settings (JWT, CORS, CSRF)
- External service configurations (Redis, Cloudinary)
- Environment-specific overrides and test-time property injection

**Section sources**
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [application-test.yml](file://api-gateway/src/test/resources/application-test.yml)
- [GatewaySecurityProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/GatewaySecurityProperties.java)
- [JwtBeanConfiguration.java](file://api-gateway/src/main/java/com/smarttijara/config/JwtBeanConfiguration.java)
- [SecurityConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java)
- [RedisStreamConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/RedisStreamConfig.java)
- [CloudinaryConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/CloudinaryConfig.java)
- [AsyncProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/AsyncProperties.java)
- [RateLimitProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/RateLimitProperties.java)
- [docker-compose.yml](file://docker-compose.yml)

## Architecture Overview
The environment management architecture integrates Spring Boot property binding, Docker Compose orchestration, and database initialization scripts. Secrets and environment-specific values are supplied via .env and injected into containers, while application.yml defines defaults and profiles.

```mermaid
graph TB
subgraph "Runtime"
APP["API Gateway (Spring Boot)"]
DB["Postgres (pgvector)"]
REDIS["Redis"]
LANGFUSE["Langfuse Services"]
end
subgraph "Orchestration"
DC["Docker Compose"]
ENV[".env"]
end
subgraph "Config"
YML["application.yml"]
SEC["GatewaySecurityProperties<br/>JwtBeanConfiguration"]
DBMIG["Flyway Migrations"]
end
DC --> ENV
DC --> APP
DC --> DB
DC --> REDIS
DC --> LANGFUSE
APP --> YML
APP --> SEC
APP --> DBMIG
DB --> DBMIG
```

**Diagram sources**
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [GatewaySecurityProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/GatewaySecurityProperties.java)
- [JwtBeanConfiguration.java](file://api-gateway/src/main/java/com/smarttijara/config/JwtBeanConfiguration.java)
- [docker-compose.yml](file://docker-compose.yml)
- [docker-compose.prod.yml](file://docker-compose.prod.yml)

## Detailed Component Analysis

### Environment Variable Configuration and Property Binding
- Properties are bound using @ConfigurationProperties and validated at startup. Examples include security settings, CORS, JWT, and rate limiting.
- The JWT secret is validated to reject weak or example values and ensure minimum length.
- Security filters and CORS policies are configured programmatically using the bound properties.

```mermaid
classDiagram
class GatewaySecurityProperties {
+String[] publicRoutes
+String tenantHeaderName
+String sellerHeaderName
+String requestIdHeaderName
+JwtProperties jwt
+CorsProperties cors
}
class JwtProperties {
+String secret
+String issuer
+String sellerIdClaim
+String rolesClaim
}
class CorsProperties {
+long cacheMaxSize
+Duration cacheTtl
+boolean allowCredentials
+String[] allowedMethods
+String[] allowedHeaders
+String[] exposedHeaders
+Duration maxAge
+StaticOrigin[] staticOrigins
}
class JwtBeanConfiguration {
+JwtDecoder jwtDecoder()
+JwtEncoder jwtEncoder()
-jwtSecretKey()
}
GatewaySecurityProperties --> JwtProperties : "contains"
GatewaySecurityProperties --> CorsProperties : "contains"
JwtBeanConfiguration --> GatewaySecurityProperties : "depends on"
```

**Diagram sources**
- [GatewaySecurityProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/GatewaySecurityProperties.java)
- [JwtBeanConfiguration.java](file://api-gateway/src/main/java/com/smarttijara/config/JwtBeanConfiguration.java)

**Section sources**
- [GatewaySecurityProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/GatewaySecurityProperties.java)
- [JwtBeanConfiguration.java](file://api-gateway/src/main/java/com/smarttijara/config/JwtBeanConfiguration.java)
- [SecurityConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java)

### Property File Management and Profile-Based Configuration
- application.yml defines base configuration for databases, Redis, security, async, rate limiting, and cloud integrations.
- application-test.yml provides test-specific overrides for datasource and external service endpoints.
- Tests inject dynamic properties at runtime using DynamicPropertySource to align with containerized services.

```mermaid
flowchart TD
Start(["Load application.yml"]) --> Profiles{"Active Profiles?"}
Profiles --> |dev| DevOverrides["Apply dev overrides"]
Profiles --> |test| TestOverrides["Merge application-test.yml"]
Profiles --> |prod| ProdOverrides["Apply prod overrides"]
DevOverrides --> Beans["Bind @ConfigurationProperties"]
TestOverrides --> Beans
ProdOverrides --> Beans
Beans --> Validation{"Validation Passes?"}
Validation --> |Yes| Ready["Application Starts"]
Validation --> |No| Fail["Fail Fast at Startup"]
```

**Diagram sources**
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [application-test.yml](file://api-gateway/src/test/resources/application-test.yml)

**Section sources**
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [application-test.yml](file://api-gateway/src/test/resources/application-test.yml)
- [RegistrationOnboardingTest.java](file://api-gateway/src/test/java/com/smarttijara/auth/RegistrationOnboardingTest.java)

### Secrets Handling Strategies
- Secrets are loaded from .env and injected into services via env_file and environment blocks in Docker Compose.
- JWT secret validation rejects weak or default values and enforces minimum length.
- Redis requires a password enforced by the Redis command-line configuration.

```mermaid
sequenceDiagram
participant Compose as "Docker Compose"
participant Env as ".env"
participant Postgres as "Postgres Container"
participant Redis as "Redis Container"
Compose->>Env : Load environment variables
Compose->>Postgres : Inject POSTGRES_USER, POSTGRES_PASSWORD, POSTGRES_DB
Compose->>Redis : Inject REDIS_PASSWORD
Postgres-->>Compose : Health check success
Redis-->>Compose : Health check success
```

**Diagram sources**
- [docker-compose.yml](file://docker-compose.yml)

**Section sources**
- [docker-compose.yml](file://docker-compose.yml)
- [JwtBeanConfiguration.java](file://api-gateway/src/main/java/com/smarttijara/config/JwtBeanConfiguration.java)

### Database Initialization, Extensions, and Bootstrapping
- Postgres initialization script ensures required extensions are enabled.
- Flyway migrations initialize schema and add vector capabilities for embeddings.
- A shell script ensures vector indices exist after migrations.
- Tests use a Postgres container with pgvector image and dynamic property injection.

```mermaid
flowchart TD
Boot(["Container Start"]) --> Ext["Run init-extensions.sql"]
Ext --> Migrate["Flyway Migrations"]
Migrate --> Indices["Ensure Vector Indexes (ensure_vector_index.sh)"]
Indices --> Ready(["Services Start"])
```

**Diagram sources**
- [init-extensions.sql](file://postgres-init/init-extensions.sql)
- [V1__init_schema.sql](file://api-gateway/src/main/resources/db/migration/V1__init_schema.sql)
- [V7__add_pgvector_and_product_embeddings.sql](file://api-gateway/src/main/resources/db/migration/V7__add_pgvector_and_product_embeddings.sql)
- [V9__add_product_embeddings_hnsw_index_concurrently.sql](file://api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql)
- [ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)

**Section sources**
- [init-extensions.sql](file://postgres-init/init-extensions.sql)
- [V1__init_schema.sql](file://api-gateway/src/main/resources/db/migration/V1__init_schema.sql)
- [V7__add_pgvector_and_product_embeddings.sql](file://api-gateway/src/main/resources/db/migration/V7__add_pgvector_and_product_embeddings.sql)
- [V9__add_product_embeddings_hnsw_index_concurrently.sql](file://api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql)
- [V9__add_product_embeddings_hnsw_index_concurrently.sql.conf](file://api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql.conf)
- [ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)
- [PgVectorPostgresContainer.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/PgVectorPostgresContainer.java)

### Environment-Specific Overrides and Profiles
- docker-compose.yml demonstrates environment-specific overrides for services and secrets.
- docker-compose.prod.yml can override defaults for production-grade deployments.
- application.yml supports Spring profiles to tailor behavior per environment.

```mermaid
graph LR
Base["Base application.yml"] --> Dev["Dev Overrides"]
Base --> Test["Test Overrides"]
Base --> Prod["Prod Overrides"]
Dev --> RunDev["Run Dev"]
Test --> RunTest["Run Test"]
Prod --> RunProd["Run Prod"]
```

**Diagram sources**
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [docker-compose.yml](file://docker-compose.yml)
- [docker-compose.prod.yml](file://docker-compose.prod.yml)

**Section sources**
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [docker-compose.yml](file://docker-compose.yml)
- [docker-compose.prod.yml](file://docker-compose.prod.yml)

### Configuration Templates and Validation
- Use application.yml as a template for environment-specific files (e.g., application-dev.yml, application-prod.yml).
- Validate secrets and lengths at startup using @ConfigurationProperties and custom validators.
- For CI, mirror .env values in CI secrets and ensure Docker Compose uses the correct env_file.

[No sources needed since this section provides general guidance]

### Configuration Drift Detection
- Maintain a canonical application.yml and environment-specific overlays.
- Track changes to Docker Compose files and .env values in version control.
- Use automated checks to compare current runtime properties against expected configuration baselines.

[No sources needed since this section provides general guidance]

## Dependency Analysis
The configuration system exhibits strong cohesion around property binding and loose coupling via Docker Compose. Dependencies include:
- Spring Boot configuration classes depending on @ConfigurationProperties
- JWT beans depending on security properties
- Security configuration depending on security properties and filters
- Database initialization depending on Postgres extensions and Flyway

```mermaid
graph TB
A["application.yml"] --> B["GatewaySecurityProperties"]
A --> C["JwtBeanConfiguration"]
A --> D["SecurityConfig"]
A --> E["RedisStreamConfig"]
A --> F["CloudinaryConfig"]
A --> G["AsyncProperties"]
A --> H["RateLimitProperties"]
I["docker-compose.yml"] --> J[".env"]
I --> K["Postgres (pgvector)"]
I --> L["Redis"]
I --> M["Langfuse Services"]
N["Flyway Migrations"] --> K
```

**Diagram sources**
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [GatewaySecurityProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/GatewaySecurityProperties.java)
- [JwtBeanConfiguration.java](file://api-gateway/src/main/java/com/smarttijara/config/JwtBeanConfiguration.java)
- [SecurityConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java)
- [RedisStreamConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/RedisStreamConfig.java)
- [CloudinaryConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/CloudinaryConfig.java)
- [AsyncProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/AsyncProperties.java)
- [RateLimitProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/RateLimitProperties.java)
- [docker-compose.yml](file://docker-compose.yml)

**Section sources**
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [docker-compose.yml](file://docker-compose.yml)

## Performance Considerations
- Keep secrets out of logs and configuration dumps; validate and fail fast on invalid values.
- Use connection pooling and async processing where applicable to reduce latency.
- Ensure Postgres extensions and vector indices are initialized to avoid runtime overhead during first queries.

[No sources needed since this section provides general guidance]

## Troubleshooting Guide
Common issues and resolutions:
- JWT secret validation failures: Generate a secure 32+ byte secret and ensure it is not a placeholder value.
- Database connectivity errors: Verify .env values for Postgres credentials and confirm Postgres health checks pass.
- Redis authentication errors: Confirm REDIS_PASSWORD is set and matches the Redis requirepass configuration.
- Missing vector indices: Run ensure_vector_index.sh after migrations to create HNSW indexes.
- Test flakiness: Use dynamic property injection in tests to align with containerized services.

**Section sources**
- [JwtBeanConfiguration.java](file://api-gateway/src/main/java/com/smarttijara/config/JwtBeanConfiguration.java)
- [docker-compose.yml](file://docker-compose.yml)
- [ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)
- [RegistrationOnboardingTest.java](file://api-gateway/src/test/java/com/smarttijara/auth/RegistrationOnboardingTest.java)

## Conclusion
Effective environment management in SmartTijara relies on a combination of Spring Boot property binding, Docker Compose orchestration, and robust database initialization. By centralizing secrets in .env, validating critical properties at startup, and using migrations and scripts to bootstrap Postgres, teams can maintain reliable deployments across development, staging, and production. Adopting profile-based configuration and drift detection practices further strengthens operational reliability.

[No sources needed since this section summarizes without analyzing specific files]

## Appendices

### Appendix A: Environment Variables and Secrets Reference
- Postgres: POSTGRES_USER, POSTGRES_PASSWORD, POSTGRES_DB
- Redis: REDIS_PASSWORD
- Evolution API: smarttijara.evolution.base-url, smarttijara.evolution.api-key, smarttijara.evolution.webhook-secret
- JWT: smarttijara.security.jwt.secret, smarttijara.security.jwt.issuer
- Cloudinary: cloudinary.cloud-name, cloudinary.api-key, cloudinary.api-secret

**Section sources**
- [docker-compose.yml](file://docker-compose.yml)
- [RegistrationOnboardingTest.java](file://api-gateway/src/test/java/com/smarttijara/auth/RegistrationOnboardingTest.java)
- [GatewaySecurityProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/GatewaySecurityProperties.java)
- [CloudinaryConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/CloudinaryConfig.java)

### Appendix B: Configuration Testing and Validation
- Use application-test.yml for test overrides.
- Inject dynamic properties in tests to align with containerized services.
- Validate property binding and secrets at startup using @ConfigurationProperties and custom validators.

**Section sources**
- [application-test.yml](file://api-gateway/src/test/resources/application-test.yml)
- [RegistrationOnboardingTest.java](file://api-gateway/src/test/java/com/smarttijara/auth/RegistrationOnboardingTest.java)
- [GatewaySecurityProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/GatewaySecurityProperties.java)
- [JwtBeanConfiguration.java](file://api-gateway/src/main/java/com/smarttijara/config/JwtBeanConfiguration.java)