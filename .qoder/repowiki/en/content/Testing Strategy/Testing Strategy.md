# Testing Strategy

<cite>
**Referenced Files in This Document**
- [ci_full_test.sh](file://ci_full_test.sh)
- [pom.xml](file://api-gateway/pom.xml)
- [application-test.yml](file://api-gateway/src/test/resources/application-test.yml)
- [RegistrationOnboardingTest.java](file://api-gateway/src/test/java/com/smarttijara/auth/RegistrationOnboardingTest.java)
- [PgVectorPostgresContainer.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/PgVectorPostgresContainer.java)
- [TestFlywayPostgresConfiguration.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/TestFlywayPostgresConfiguration.java)
- [EvolutionWebhookControllerTest.java](file://api-gateway/src/test/java/com/smarttijara/webhook/EvolutionWebhookControllerTest.java)
- [MessageProcessingServiceTest.java](file://api-gateway/src/test/java/com/smarttijara/webhook/MessageProcessingServiceTest.java)
- [pytest.ini](file://ai-service/pytest.ini)
- [conftest.py](file://ai-service/conftest.py)
- [test_ai.py](file://ai-service/test_ai.py)
- [test_chat_worker.py](file://ai-service/test_chat_worker.py)
- [test_dashboard.py](file://ai-service/test_dashboard.py)
- [test_hybrid_search_cache.py](file://ai-service/test_hybrid_search_cache.py)
- [test_whatsapp_refresh.py](file://ai-service/test_whatsapp_refresh.py)
- [tsconfig.json](file://web-widget/tsconfig.json)
- [page.tsx](file://web-widget/app/auth/login/page.tsx)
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
This document defines a comprehensive multi-layered testing strategy for the SmartTijara microservices architecture. It covers unit testing with JUnit/TestNG, integration testing with TestContainers, and end-to-end strategies. It documents testing patterns per service (Spring Boot, Python FastAPI, and Next.js), outlines test utilities and database testing with PostgreSQL containers, and provides guidance for authentication testing, conversation flow validation, AI service validation, and webhook processing verification. It also includes best practices for CI, test data management, debugging, and maintaining test suites across the system.

## Project Structure
The testing strategy spans three primary services:
- API Gateway (Java/Spring Boot): unit and integration tests with TestContainers, Flyway migrations, and REST-assured.
- AI Service (Python/FastAPI): pytest-based unit tests with async fixtures and containerized dependencies.
- Web Widget (Next.js): component and integration testing via Playwright and React Testing Library patterns.

```mermaid
graph TB
subgraph "CI"
CI["ci_full_test.sh"]
end
subgraph "API Gateway (Java)"
AG_JUnit["JUnit Tests<br/>Spring Boot Test"]
AG_IntTest["Integration Tests<br/>TestContainers + WireMock"]
AG_DB["PostgreSQL Container<br/>pgvector image"]
AG_Mig["Flyway Migrations"]
end
subgraph "AI Service (Python)"
AI_Pytest["pytest Tests<br/>Async fixtures"]
AI_DB["PostgreSQL Container<br/>pgvector image"]
end
subgraph "Web Widget (Next.js)"
WW_Playwright["Playwright E2E"]
WW_RTL["React Testing Library"]
end
CI --> AG_JUnit
CI --> AG_IntTest
AG_IntTest --> AG_DB
AG_IntTest --> AG_Mig
AG_IntTest --> AI_DB
AI_Pytest --> AI_DB
```

**Diagram sources**
- [ci_full_test.sh](file://ci_full_test.sh)
- [pom.xml](file://api-gateway/pom.xml)
- [RegistrationOnboardingTest.java](file://api-gateway/src/test/java/com/smarttijara/auth/RegistrationOnboardingTest.java)
- [PgVectorPostgresContainer.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/PgVectorPostgresContainer.java)
- [pytest.ini](file://ai-service/pytest.ini)

**Section sources**
- [ci_full_test.sh](file://ci_full_test.sh)
- [pom.xml](file://api-gateway/pom.xml)

## Core Components
- API Gateway testing relies on Spring Boot test profiles, TestContainers for external systems (PostgreSQL, Redis, WireMock), and REST-assured for HTTP assertions.
- AI Service testing uses pytest with asyncio mode, async fixtures, and containerized Postgres with pgvector for vector operations.
- Web Widget testing integrates Playwright for E2E scenarios and React Testing Library for component isolation.

Key testing capabilities:
- Authentication testing with JWT and onboarding flows.
- Conversation flow testing across internal and customer endpoints.
- AI service validation for chat worker, dashboard metrics, hybrid search cache, and WhatsApp refresh flows.
- Webhook processing verification for Evolution API integrations.

**Section sources**
- [RegistrationOnboardingTest.java](file://api-gateway/src/test/java/com/smarttijara/auth/RegistrationOnboardingTest.java)
- [EvolutionWebhookControllerTest.java](file://api-gateway/src/test/java/com/smarttijara/webhook/EvolutionWebhookControllerTest.java)
- [MessageProcessingServiceTest.java](file://api-gateway/src/test/java/com/smarttijara/webhook/MessageProcessingServiceTest.java)
- [pytest.ini](file://ai-service/pytest.ini)
- [test_ai.py](file://ai-service/test_ai.py)
- [test_chat_worker.py](file://ai-service/test_chat_worker.py)
- [test_dashboard.py](file://ai-service/test_dashboard.py)
- [test_hybrid_search_cache.py](file://ai-service/test_hybrid_search_cache.py)
- [test_whatsapp_refresh.py](file://ai-service/test_whatsapp_refresh.py)
- [page.tsx](file://web-widget/app/auth/login/page.tsx)

## Architecture Overview
The testing architecture enforces layered coverage:
- Unit tests validate pure logic and isolated components.
- Integration tests validate service interactions with real or containerized dependencies.
- End-to-end tests validate complete user journeys across services.

```mermaid
sequenceDiagram
participant CI as "CI Runner"
participant AG as "API Gateway Tests"
participant TC as "TestContainers"
participant PG as "PostgreSQL (pgvector)"
participant WM as "WireMock"
participant AI as "AI Service Tests"
participant WW as "Web Widget Tests"
CI->>AG : Run Spring Boot tests
AG->>TC : Start PostgreSQL + Redis + WireMock
TC-->>AG : Expose JDBC/Redis/Webhook URLs
AG->>PG : Apply Flyway migrations
AG->>WM : Configure Evolution API mocks
AG-->>CI : Report results
CI->>AI : Run pytest suite
AI->>TC : Start PostgreSQL (pgvector)
AI-->>CI : Report results
CI->>WW : Run Playwright + RTL tests
WW-->>CI : Report results
```

**Diagram sources**
- [ci_full_test.sh](file://ci_full_test.sh)
- [RegistrationOnboardingTest.java](file://api-gateway/src/test/java/com/smarttijara/auth/RegistrationOnboardingTest.java)
- [PgVectorPostgresContainer.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/PgVectorPostgresContainer.java)
- [pytest.ini](file://ai-service/pytest.ini)

## Detailed Component Analysis

### API Gateway Testing Patterns
- Spring Boot test configuration:
  - Profile activation for test dependencies and dynamic property injection for containerized services.
  - Test-specific application configuration for database, Redis, and external service endpoints.
- TestContainers orchestration:
  - PostgreSQL container with pgvector image, Redis, and WireMock for external API mocking.
  - DynamicPropertySource injects container endpoints into the Spring context.
- Database testing:
  - Flyway migrations executed against the containerized database.
  - Specialized Flyway configuration disables transactional locks for pgvector compatibility.
- Authentication and onboarding tests:
  - Validates registration, JWT generation, and onboarding state transitions.
- Webhook processing tests:
  - Verifies Evolution webhook controller, credential validation, and message processing service.

```mermaid
classDiagram
class RegistrationOnboardingTest {
+dynamicProperties()
+testRegistration()
+testOnboarding()
}
class PgVectorPostgresContainer {
+create()
}
class TestFlywayPostgresConfiguration {
+pgVectorTestFlywayCustomizer()
}
RegistrationOnboardingTest --> PgVectorPostgresContainer : "uses"
RegistrationOnboardingTest --> TestFlywayPostgresConfiguration : "configured by"
```

**Diagram sources**
- [RegistrationOnboardingTest.java](file://api-gateway/src/test/java/com/smarttijara/auth/RegistrationOnboardingTest.java)
- [PgVectorPostgresContainer.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/PgVectorPostgresContainer.java)
- [TestFlywayPostgresConfiguration.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/TestFlywayPostgresConfiguration.java)

**Section sources**
- [pom.xml](file://api-gateway/pom.xml)
- [application-test.yml](file://api-gateway/src/test/resources/application-test.yml)
- [RegistrationOnboardingTest.java](file://api-gateway/src/test/java/com/smarttijara/auth/RegistrationOnboardingTest.java)
- [PgVectorPostgresContainer.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/PgVectorPostgresContainer.java)
- [TestFlywayPostgresConfiguration.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/TestFlywayPostgresConfiguration.java)

### AI Service Testing Patterns
- Pytest configuration:
  - Async mode enabled for async fixtures and coroutines.
  - Test discovery configured via pytest.ini.
- Conftest and fixtures:
  - Shared fixtures for database setup, cleanup, and async client initialization.
- Test coverage:
  - AI service validation, chat worker behavior, dashboard metrics, hybrid search cache, and WhatsApp refresh flows.

```mermaid
flowchart TD
Start(["Pytest Entry"]) --> LoadConf["Load pytest.ini<br/>Enable asyncio mode"]
LoadConf --> Fixtures["Initialize conftest fixtures<br/>DB + Async clients"]
Fixtures --> RunTests["Execute test modules"]
RunTests --> Cleanup["Teardown fixtures<br/>Close DB connections"]
Cleanup --> End(["Exit"])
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

### Web Widget Testing Patterns
- Next.js configuration:
  - Strict TypeScript configuration supports component testing and E2E scenarios.
- Component testing:
  - React Testing Library patterns for isolated component behavior.
- End-to-end testing:
  - Playwright for browser automation and cross-service integration validation.
- Example scenario:
  - Login page form validation and submission flow.

```mermaid
sequenceDiagram
participant User as "User"
participant Page as "Login Page (Next.js)"
participant RTL as "React Testing Library"
participant PW as "Playwright"
User->>Page : Fill credentials
Page->>Page : Validate form
Page->>RTL : Trigger submit (unit)
Page->>PW : Navigate and submit (E2E)
Page-->>User : Redirect or show errors
```

**Diagram sources**
- [tsconfig.json](file://web-widget/tsconfig.json)
- [page.tsx](file://web-widget/app/auth/login/page.tsx)

**Section sources**
- [tsconfig.json](file://web-widget/tsconfig.json)
- [page.tsx](file://web-widget/app/auth/login/page.tsx)

## Dependency Analysis
- API Gateway test dependencies profile:
  - Spring Boot Starter Test, Spring Security Test, TestContainers JUnit Jupiter, PostgreSQL TestContainers, WireMock standalone, REST-assured, Awaitility.
- Test orchestration:
  - CI script checks readiness of PostgreSQL, Redis, API Gateway, and AI Service before running tests.
- Database dependencies:
  - PostgreSQL with pgvector image for vector operations; specialized Flyway configuration for test environments.

```mermaid
graph LR
POM["api-gateway/pom.xml<br/>test-dependencies profile"] --> SB["Spring Boot Test"]
POM --> SST["Spring Security Test"]
POM --> TC["TestContainers JUnit Jupiter"]
POM --> TCPP["TestContainers PostgreSQL"]
POM --> WM["WireMock Standalone"]
POM --> RA["REST-assured"]
POM --> AW["Awaitility"]
CI["ci_full_test.sh"] --> POM
CI --> AG["API Gateway Tests"]
CI --> AI["AI Service Tests"]
```

**Diagram sources**
- [pom.xml](file://api-gateway/pom.xml)
- [ci_full_test.sh](file://ci_full_test.sh)

**Section sources**
- [pom.xml](file://api-gateway/pom.xml)
- [ci_full_test.sh](file://ci_full_test.sh)

## Performance Considerations
- Container reuse and parallelism:
  - Reuse TestContainers across tests where safe; avoid unnecessary restarts.
  - Run independent test suites in parallel to reduce total CI time.
- Database performance:
  - Use lightweight migrations and truncate tables between tests.
  - Prefer in-memory or minimal datasets for unit tests; rely on containers for integration tests.
- Async testing:
  - Use Awaitility or pytest-asyncio timeouts to prevent flaky waits.
- Caching and fixtures:
  - Cache expensive setup (e.g., embedding indices) when feasible; reset state between tests.

## Troubleshooting Guide
Common issues and resolutions:
- Container readiness:
  - Ensure PostgreSQL, Redis, and external services are healthy before test execution; adjust wait strategies and timeouts.
- Database migrations:
  - Verify pgvector extension availability and Flyway transactional lock configuration for test environments.
- External API mocking:
  - Confirm WireMock mappings align with expected payloads and headers; validate webhook secret and base URL.
- Async test flakiness:
  - Increase timeouts and use deterministic fixtures; avoid global mutable state.
- CI pipeline failures:
  - Capture logs for failing stages; validate service health endpoints and container ports.

**Section sources**
- [RegistrationOnboardingTest.java](file://api-gateway/src/test/java/com/smarttijara/auth/RegistrationOnboardingTest.java)
- [TestFlywayPostgresConfiguration.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/TestFlywayPostgresConfiguration.java)
- [ci_full_test.sh](file://ci_full_test.sh)

## Conclusion
The testing strategy leverages layered approaches tailored to each service’s technology stack. Spring Boot tests with TestContainers provide robust integration coverage, pytest enables efficient Python service validation, and Next.js testing integrates React Testing Library and Playwright for component and E2E assurance. By combining containerized databases, dynamic property injection, and CI readiness checks, the suite remains reliable, maintainable, and scalable across the microservices architecture.

## Appendices

### CI Pipeline and Readiness Checks
- The CI script validates service readiness and runs Java tests sequentially, enabling easy failure localization and reproducibility.

**Section sources**
- [ci_full_test.sh](file://ci_full_test.sh)

### Test Data Management
- Use dedicated test databases and migrations applied via Flyway.
- Initialize only required seed data per test module; clean up after each test to avoid cross-test interference.

### Best Practices
- Keep tests deterministic: use deterministic timestamps, mocked clocks, and controlled randomness.
- Prefer small, focused tests with clear assertions.
- Maintain clear separation between unit, integration, and E2E suites.
- Document test assumptions and environment prerequisites.