# Test Utilities & Support

<cite>
**Referenced Files in This Document**
- [PgVectorPostgresContainer.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/PgVectorPostgresContainer.java)
- [CsrfTestSupport.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/CsrfTestSupport.java)
- [TestFlywayPostgresConfiguration.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/TestFlywayPostgresConfiguration.java)
- [FrontendIntegrationTest.java](file://api-gateway/src/test/java/com/smarttijara/web/FrontendIntegrationTest.java)
- [SpaCsrfTokenRequestHandler.java](file://api-gateway/src/main/java/com/smarttijara/security/SpaCsrfTokenRequestHandler.java)
- [CsrfCookieFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/CsrfCookieFilter.java)
- [db.py](file://ai-service/app/db.py)
- [docker-compose.yml](file://docker-compose.yml)
- [init-extensions.sql](file://postgres-init/init-extensions.sql)
- [ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)
- [conftest.py](file://ai-service/conftest.py)
- [pytest.ini](file://ai-service/pytest.ini)
- [test_ai.py](file://ai-service/test_ai.py)
- [test_chat_worker.py](file://ai-service/test_chat_worker.py)
- [test_dashboard.py](file://ai-service/test_dashboard.py)
- [test_hybrid_search_cache.py](file://ai-service/test_hybrid_search_cache.py)
- [test_whatsapp_refresh.py](file://ai-service/test_whatsapp_refresh.py)
- [application-test.yml](file://api-gateway/src/test/resources/application-test.yml)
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
This document describes the test utilities and support infrastructure used across the project’s backend and AI service testing. It focuses on:
- TestContainers setup for PostgreSQL with pgvector extensions, including custom container configuration and initialization scripts
- Pytest configuration and conftest setup for AI service testing, fixtures, and environment configuration
- Spring Boot test support classes for CSRF testing, tenant context testing, and authentication helpers
- Examples of test data builders, mocks, and helper utilities
- Test configuration management, environment variable handling, and cleanup strategies
- Best practices for reusability and maintenance of testing infrastructure

## Project Structure
The testing infrastructure spans two primary areas:
- Backend API Gateway tests with Spring Boot and TestContainers
- AI service tests with Pytest and TestContainers for vector database capabilities

```mermaid
graph TB
subgraph "AI Service Tests"
AIPy["Pytest Suite<br/>conftest.py, pytest.ini"]
AIFiles["AI Test Modules<br/>test_ai.py, test_chat_worker.py,<br/>test_dashboard.py, test_hybrid_search_cache.py,<br/>test_whatsapp_refresh.py"]
end
subgraph "API Gateway Tests"
SpringTests["Spring Boot Tests<br/>FrontendIntegrationTest.java"]
TestSupport["Test Support Classes<br/>PgVectorPostgresContainer.java,<br/>CsrfTestSupport.java,<br/>TestFlywayPostgresConfiguration.java"]
end
subgraph "Shared Infrastructure"
DBInit["PostgreSQL Init Scripts<br/>init-extensions.sql"]
VectorIdx["Vector Index Orchestrator<br/>ensure_vector_index.sh"]
Compose["Docker Compose Services<br/>postgres, vector-index"]
end
AIPy --> AIFiles
SpringTests --> TestSupport
TestSupport --> Compose
Compose --> DBInit
Compose --> VectorIdx
```

**Diagram sources**
- [conftest.py](file://ai-service/conftest.py)
- [pytest.ini](file://ai-service/pytest.ini)
- [test_ai.py](file://ai-service/test_ai.py)
- [test_chat_worker.py](file://ai-service/test_chat_worker.py)
- [test_dashboard.py](file://ai-service/test_dashboard.py)
- [test_hybrid_search_cache.py](file://ai-service/test_hybrid_search_cache.py)
- [test_whatsapp_refresh.py](file://ai-service/test_whatsapp_refresh.py)
- [FrontendIntegrationTest.java](file://api-gateway/src/test/java/com/smarttijara/web/FrontendIntegrationTest.java)
- [PgVectorPostgresContainer.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/PgVectorPostgresContainer.java)
- [CsrfTestSupport.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/CsrfTestSupport.java)
- [TestFlywayPostgresConfiguration.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/TestFlywayPostgresConfiguration.java)
- [docker-compose.yml](file://docker-compose.yml)
- [init-extensions.sql](file://postgres-init/init-extensions.sql)
- [ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)

**Section sources**
- [conftest.py](file://ai-service/conftest.py)
- [pytest.ini](file://ai-service/pytest.ini)
- [test_ai.py](file://ai-service/test_ai.py)
- [test_chat_worker.py](file://ai-service/test_chat_worker.py)
- [test_dashboard.py](file://ai-service/test_dashboard.py)
- [test_hybrid_search_cache.py](file://ai-service/test_hybrid_search_cache.py)
- [test_whatsapp_refresh.py](file://ai-service/test_whatsapp_refresh.py)
- [FrontendIntegrationTest.java](file://api-gateway/src/test/java/com/smarttijara/web/FrontendIntegrationTest.java)
- [PgVectorPostgresContainer.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/PgVectorPostgresContainer.java)
- [CsrfTestSupport.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/CsrfTestSupport.java)
- [TestFlywayPostgresConfiguration.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/TestFlywayPostgresConfiguration.java)
- [docker-compose.yml](file://docker-compose.yml)
- [init-extensions.sql](file://postgres-init/init-extensions.sql)
- [ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)

## Core Components
- TestContainers PostgreSQL with pgvector extension for AI/vector-enabled tests
- Pytest configuration and fixtures for AI service tests
- Spring Boot CSRF test utilities and tenant context helpers
- Database initialization scripts and orchestration for vector index creation
- Environment-driven container image selection and cleanup strategies

**Section sources**
- [PgVectorPostgresContainer.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/PgVectorPostgresContainer.java)
- [conftest.py](file://ai-service/conftest.py)
- [pytest.ini](file://ai-service/pytest.ini)
- [CsrfTestSupport.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/CsrfTestSupport.java)
- [docker-compose.yml](file://docker-compose.yml)
- [init-extensions.sql](file://postgres-init/init-extensions.sql)
- [ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)

## Architecture Overview
The testing architecture integrates:
- AI service tests using Pytest and TestContainers to provision a PostgreSQL instance with pgvector
- Spring Boot integration tests using TestContainers and custom CSRF helpers to validate frontend-originated requests
- Shared initialization scripts and Docker Compose orchestration to enable vector extensions and indexes

```mermaid
graph TB
Pytest["Pytest Runner<br/>pytest.ini, conftest.py"]
AIContainer["PostgreSQL Container<br/>pgvector image"]
InitSQL["Init Scripts<br/>init-extensions.sql"]
VectorCmd["Index Setup Script<br/>ensure_vector_index.sh"]
SpringBoot["Spring Boot Test Suite<br/>FrontendIntegrationTest.java"]
CSRFSupport["CSRF Test Helpers<br/>CsrfTestSupport.java"]
PgContainer["PostgreSQL Container<br/>PgVectorPostgresContainer.java"]
Pytest --> AIContainer
AIContainer --> InitSQL
AIContainer --> VectorCmd
SpringBoot --> CSRFSupport
SpringBoot --> PgContainer
```

**Diagram sources**
- [pytest.ini](file://ai-service/pytest.ini)
- [conftest.py](file://ai-service/conftest.py)
- [PgVectorPostgresContainer.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/PgVectorPostgresContainer.java)
- [CsrfTestSupport.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/CsrfTestSupport.java)
- [docker-compose.yml](file://docker-compose.yml)
- [init-extensions.sql](file://postgres-init/init-extensions.sql)
- [ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)

## Detailed Component Analysis

### TestContainers: PostgreSQL with pgvector
- Purpose: Provide a reproducible, isolated PostgreSQL instance with pgvector extension enabled for AI/vector-enabled tests
- Configuration:
  - Container image selection via system property or environment variable fallback to a default pgvector image
  - Database credentials and database name set for test isolation
- Initialization:
  - Extensions initialized via SQL script mounted into the container
  - Vector index creation orchestrated by a shell script executed after container startup

```mermaid
classDiagram
class PgVectorPostgresContainer {
+DEFAULT_IMAGE : String
+create() PostgreSQLContainer
-imageName() String
}
```

**Diagram sources**
- [PgVectorPostgresContainer.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/PgVectorPostgresContainer.java)

**Section sources**
- [PgVectorPostgresContainer.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/PgVectorPostgresContainer.java)
- [docker-compose.yml](file://docker-compose.yml)
- [init-extensions.sql](file://postgres-init/init-extensions.sql)
- [ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)

### Pytest Configuration and Conftest for AI Service Testing
- Pytest configuration:
  - Project-level configuration and plugin setup managed via pytest.ini
  - Test discovery and markers configured for targeted runs
- Conftest fixtures:
  - Centralized fixture definitions for database connections, containers, and shared resources
  - Lifecycle hooks to manage container startup/shutdown and database initialization/cleanup
- Test modules:
  - Dedicated test files for AI features, chat worker, dashboard, hybrid search cache, and WhatsApp refresh scenarios

```mermaid
flowchart TD
Start(["Pytest Run"]) --> LoadCfg["Load pytest.ini"]
LoadCfg --> LoadFixtures["Load conftest.py Fixtures"]
LoadFixtures --> DiscoverTests["Discover AI Test Modules"]
DiscoverTests --> SetupContainer["Setup PostgreSQL + pgvector Container"]
SetupContainer --> InitDB["Run init-extensions.sql"]
InitDB --> ExecuteTests["Execute AI Service Tests"]
ExecuteTests --> Teardown["Teardown Container and Resources"]
Teardown --> End(["Done"])
```

**Diagram sources**
- [pytest.ini](file://ai-service/pytest.ini)
- [conftest.py](file://ai-service/conftest.py)
- [test_ai.py](file://ai-service/test_ai.py)
- [test_chat_worker.py](file://ai-service/test_chat_worker.py)
- [test_dashboard.py](file://ai-service/test_dashboard.py)
- [test_hybrid_search_cache.py](file://ai-service/test_hybrid_search_cache.py)
- [test_whatsapp_refresh.py](file://ai-service/test_whatsapp_refresh.py)

**Section sources**
- [pytest.ini](file://ai-service/pytest.ini)
- [conftest.py](file://ai-service/conftest.py)
- [test_ai.py](file://ai-service/test_ai.py)
- [test_chat_worker.py](file://ai-service/test_chat_worker.py)
- [test_dashboard.py](file://ai-service/test_dashboard.py)
- [test_hybrid_search_cache.py](file://ai-service/test_hybrid_search_cache.py)
- [test_whatsapp_refresh.py](file://ai-service/test_whatsapp_refresh.py)

### Spring Boot CSRF Test Utilities and Authentication Helpers
- CSRF test support:
  - Utility to prepare RestAssured requests with CSRF cookie and header for state-changing requests
  - Ensures frontend-originated requests pass CSRF validation during integration tests
- CSRF enforcement in runtime:
  - Filters and handlers that integrate with Spring Security’s CSRF subsystem
  - Specialized handler for SPA-style token resolution and attribute handling
- Integration test coverage:
  - Validates rejection of state-changing requests without CSRF tokens
  - Confirms successful processing when CSRF tokens are present

```mermaid
sequenceDiagram
participant Test as "FrontendIntegrationTest"
participant Helper as "CsrfTestSupport"
participant RA as "RestAssured"
participant Sec as "CsrfCookieFilter"
participant Handler as "SpaCsrfTokenRequestHandler"
Test->>Helper : "givenWithCsrf(port)"
Helper->>RA : "GET /health to fetch CSRF cookie"
RA-->>Helper : "Response with XSRF-TOKEN cookie"
Helper->>RA : "Attach cookie and X-XSRF-TOKEN header"
RA->>Sec : "POST /api/auth/login"
Sec->>Handler : "Resolve token value"
Handler-->>Sec : "Resolved token"
Sec-->>RA : "Proceed to controller"
RA-->>Test : "Response (not 403)"
```

**Diagram sources**
- [CsrfTestSupport.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/CsrfTestSupport.java)
- [FrontendIntegrationTest.java](file://api-gateway/src/test/java/com/smarttijara/web/FrontendIntegrationTest.java)
- [CsrfCookieFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/CsrfCookieFilter.java)
- [SpaCsrfTokenRequestHandler.java](file://api-gateway/src/main/java/com/smarttijara/security/SpaCsrfTokenRequestHandler.java)

**Section sources**
- [CsrfTestSupport.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/CsrfTestSupport.java)
- [FrontendIntegrationTest.java](file://api-gateway/src/test/java/com/smarttijara/web/FrontendIntegrationTest.java)
- [CsrfCookieFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/CsrfCookieFilter.java)
- [SpaCsrfTokenRequestHandler.java](file://api-gateway/src/main/java/com/smarttijara/security/SpaCsrfTokenRequestHandler.java)

### Database Initialization and Vector Index Management
- Extension initialization:
  - SQL script enabling pgvector and related extensions inside the container
- Index creation orchestration:
  - Shell script executed post-startup to ensure vector indexes exist
- Docker Compose integration:
  - Dedicated service to run the index setup script against the PostgreSQL container

```mermaid
flowchart TD
Start(["Container Started"]) --> MountSQL["Mount init-extensions.sql"]
MountSQL --> EnableExt["Enable pgvector and extensions"]
EnableExt --> RunScript["Run ensure_vector_index.sh"]
RunScript --> VerifyIdx{"Vector Index Exists?"}
VerifyIdx --> |Yes| Ready["Ready for AI Tests"]
VerifyIdx --> |No| Retry["Retry or Fail Fast"]
```

**Diagram sources**
- [docker-compose.yml](file://docker-compose.yml)
- [init-extensions.sql](file://postgres-init/init-extensions.sql)
- [ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)

**Section sources**
- [docker-compose.yml](file://docker-compose.yml)
- [init-extensions.sql](file://postgres-init/init-extensions.sql)
- [ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)

### AI Service Database Layer and Vector Store
- Database client:
  - Asynchronous PostgreSQL client with connection pooling and lifecycle management
  - Codec registration for vector types to ensure compatibility with pgvector
- Vector store binding:
  - Exposed vector store backed by the PostgreSQL client for AI search and similarity operations

```mermaid
classDiagram
class PostgresDB {
+ensure_pool()
+get_products_by_ids(ids)
+close()
-_register_codecs(conn)
}
class PgVectorStore {
+vector_db : PostgresDB
}
PgVectorStore --> PostgresDB : "uses"
```

**Diagram sources**
- [db.py](file://ai-service/app/db.py)

**Section sources**
- [db.py](file://ai-service/app/db.py)

### Test Data Builders, Mocks, and Helper Utilities
- Test data builders:
  - Use Pytest fixtures to construct domain-specific test data for AI ingestion, conversations, and products
- Mock implementations:
  - Replace external dependencies (e.g., AI service clients, storage) with lightweight mocks during unit/integration tests
- Helper utilities:
  - Reusable assertion helpers and request builders for consistent test behavior across modules

[No sources needed since this section provides general guidance]

### Test Configuration Management and Environment Variables
- Environment-driven container image selection:
  - System property and environment variable fallback to customize the PostgreSQL image used in tests
- Test configuration files:
  - Spring Boot test configuration YAML for test-specific properties and overrides
- Cleanup strategies:
  - Fixture teardown and container shutdown hooks to ensure resources are reclaimed after tests

**Section sources**
- [PgVectorPostgresContainer.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/PgVectorPostgresContainer.java)
- [application-test.yml](file://api-gateway/src/test/resources/application-test.yml)

## Dependency Analysis
- AI service tests depend on:
  - Pytest and TestContainers for database provisioning
  - PostgreSQL init scripts and vector index setup orchestrated by Docker Compose
- Spring Boot tests depend on:
  - CSRF test support utilities and TestContainers for tenant-aware and CSRF-compliant requests
  - Runtime CSRF filters and handlers for realistic security behavior

```mermaid
graph LR
AI["AI Service Tests"] --> Pytest["Pytest + conftest"]
Pytest --> TC["TestContainers"]
TC --> PG["PostgreSQL + pgvector"]
PG --> Init["init-extensions.sql"]
PG --> IDX["ensure_vector_index.sh"]
Spring["Spring Boot Tests"] --> CSRF["CsrfTestSupport"]
CSRF --> RA["RestAssured"]
Spring --> Sec["CsrfCookieFilter + SpaCsrfTokenRequestHandler"]
```

**Diagram sources**
- [conftest.py](file://ai-service/conftest.py)
- [pytest.ini](file://ai-service/pytest.ini)
- [PgVectorPostgresContainer.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/PgVectorPostgresContainer.java)
- [CsrfTestSupport.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/CsrfTestSupport.java)
- [CsrfCookieFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/CsrfCookieFilter.java)
- [SpaCsrfTokenRequestHandler.java](file://api-gateway/src/main/java/com/smarttijara/security/SpaCsrfTokenRequestHandler.java)
- [docker-compose.yml](file://docker-compose.yml)
- [init-extensions.sql](file://postgres-init/init-extensions.sql)
- [ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)

**Section sources**
- [conftest.py](file://ai-service/conftest.py)
- [pytest.ini](file://ai-service/pytest.ini)
- [PgVectorPostgresContainer.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/PgVectorPostgresContainer.java)
- [CsrfTestSupport.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/CsrfTestSupport.java)
- [CsrfCookieFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/CsrfCookieFilter.java)
- [SpaCsrfTokenRequestHandler.java](file://api-gateway/src/main/java/com/smarttijara/security/SpaCsrfTokenRequestHandler.java)
- [docker-compose.yml](file://docker-compose.yml)
- [init-extensions.sql](file://postgres-init/init-extensions.sql)
- [ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)

## Performance Considerations
- Prefer lightweight, ephemeral containers per test session to avoid cross-test contamination
- Use connection pooling and fixture-scoped containers to minimize cold starts
- Keep vector index creation idempotent and fast; leverage existing indexes where possible
- Limit test data volume to reduce initialization overhead while maintaining coverage

[No sources needed since this section provides general guidance]

## Troubleshooting Guide
- PostgreSQL container fails to start:
  - Verify pgvector image availability and network connectivity
  - Check environment variables for image override and ensure they are correctly passed to the container
- pgvector extension not enabled:
  - Confirm init script execution and SQL commands are applied during container boot
  - Validate that the vector index setup script runs successfully after container health checks
- CSRF-related failures in integration tests:
  - Ensure CSRF cookie/header are attached to state-changing requests
  - Confirm runtime CSRF filters and handlers are active and correctly resolving tokens
- Resource cleanup issues:
  - Ensure teardown hooks remove containers and release ports
  - Validate that test databases are dropped or truncated between runs

**Section sources**
- [PgVectorPostgresContainer.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/PgVectorPostgresContainer.java)
- [docker-compose.yml](file://docker-compose.yml)
- [init-extensions.sql](file://postgres-init/init-extensions.sql)
- [ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)
- [CsrfTestSupport.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/CsrfTestSupport.java)
- [CsrfCookieFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/CsrfCookieFilter.java)
- [SpaCsrfTokenRequestHandler.java](file://api-gateway/src/main/java/com/smarttijara/security/SpaCsrfTokenRequestHandler.java)

## Conclusion
The testing infrastructure combines Pytest-based AI service tests with Spring Boot integration tests to deliver robust, maintainable, and reusable test utilities. By leveraging TestContainers, environment-driven configuration, and dedicated CSRF and database helpers, the suite ensures reliable validation of AI features, tenant-aware behavior, and secure request handling. Adhering to the best practices outlined here will help sustain and evolve the testing framework over time.

[No sources needed since this section summarizes without analyzing specific files]

## Appendices
- Example test module references:
  - AI service tests: [test_ai.py](file://ai-service/test_ai.py), [test_chat_worker.py](file://ai-service/test_chat_worker.py), [test_dashboard.py](file://ai-service/test_dashboard.py), [test_hybrid_search_cache.py](file://ai-service/test_hybrid_search_cache.py), [test_whatsapp_refresh.py](file://ai-service/test_whatsapp_refresh.py)
  - Spring Boot integration tests: [FrontendIntegrationTest.java](file://api-gateway/src/test/java/com/smarttijara/web/FrontendIntegrationTest.java)
- Supporting utilities:
  - [PgVectorPostgresContainer.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/PgVectorPostgresContainer.java)
  - [CsrfTestSupport.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/CsrfTestSupport.java)
  - [TestFlywayPostgresConfiguration.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/TestFlywayPostgresConfiguration.java)
  - [db.py](file://ai-service/app/db.py)
  - [application-test.yml](file://api-gateway/src/test/resources/application-test.yml)

[No sources needed since this section lists references without analysis]