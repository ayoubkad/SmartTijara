# Unit Testing

<cite>
**Referenced Files in This Document**
- [AuthServiceOnboardingStateTest.java](file://api-gateway/src/test/java/com/smarttijara/auth/AuthServiceOnboardingStateTest.java)
- [RegistrationOnboardingTest.java](file://api-gateway/src/test/java/com/smarttijara/auth/RegistrationOnboardingTest.java)
- [SellerServiceTest.java](file://api-gateway/src/test/java/com/smarttijara/auth/SellerServiceTest.java)
- [ConversationServiceCustomerTest.java](file://api-gateway/src/test/java/com/smarttijara/conversation/ConversationServiceCustomerTest.java)
- [AiIngestionResilienceTest.java](file://api-gateway/src/test/java/com/smarttijara/product/AiIngestionResilienceTest.java)
- [EvolutionWebhookControllerTest.java](file://api-gateway/src/test/java/com/smarttijara/webhook/EvolutionWebhookControllerTest.java)
- [EvolutionWebhookCredentialValidatorTest.java](file://api-gateway/src/test/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidatorTest.java)
- [MessageProcessingServiceTest.java](file://api-gateway/src/test/java/com/smarttijara/webhook/MessageProcessingServiceTest.java)
- [test_chat_worker.py](file://ai-service/test_chat_worker.py)
- [test_dashboard.py](file://ai-service/test_dashboard.py)
- [test_ai.py](file://ai-service/test_ai.py)
- [conftest.py](file://ai-service/conftest.py)
- [pytest.ini](file://ai-service/pytest.ini)
- [requirements.txt](file://ai-service/requirements.txt)
- [chat_worker.py](file://ai-service/app/chat_worker.py)
- [worker.py](file://ai-service/app/worker.py)
- [db.py](file://ai-service/app/db.py)
- [langfuse_tracing.py](file://ai-service/app/langfuse_tracing.py)
- [main.py](file://ai-service/app/main.py)
- [test_whatsapp_refresh.py](file://ai-service/test_whatsapp_refresh.py)
- [test_hybrid_search_cache.py](file://ai-service/test_hybrid_search_cache.py)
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
This document provides comprehensive unit testing guidance for the SmartTijara codebase, covering:
- JUnit-based unit tests for Spring Boot services (authentication, conversation, product management, and webhook processing).
- Python pytest patterns for AI service components (chat worker, dashboard, and related utilities).
It focuses on test isolation, mock usage, dependency injection, naming conventions, assertion patterns, and best practices for microservices to keep tests fast and reliable.

## Project Structure
The repository includes two primary testing ecosystems:
- Java/JUnit tests under the Spring Boot API Gateway module.
- Python/pytest tests under the AI Service module.

```mermaid
graph TB
subgraph "Spring Boot API Gateway Tests"
A1["auth tests"]
A2["conversation tests"]
A3["product tests"]
A4["webhook tests"]
end
subgraph "AI Service Tests"
B1["test_chat_worker.py"]
B2["test_dashboard.py"]
B3["test_ai.py"]
B4["test_whatsapp_refresh.py"]
B5["test_hybrid_search_cache.py"]
end
A1 --> |"JUnit"| A2
A2 --> |"JUnit"| A3
A3 --> |"JUnit"| A4
B1 --> |"pytest"| B2
B2 --> |"pytest"| B3
B3 --> |"pytest"| B4
B4 --> |"pytest"| B5
```

[No sources needed since this diagram shows conceptual workflow, not actual code structure]

## Core Components
This section outlines the unit testing approach for each major component area.

- Authentication tests (Spring Boot)
  - Focus areas: onboarding state transitions, registration flows, seller persistence and service logic.
  - Typical patterns: @MockBean for repositories/services, @InjectMocks/@RunWith for SUT wiring, assertions on DTOs and exceptions.

- Conversation service tests (Spring Boot)
  - Focus areas: customer interactions, release status handling, internal controller behaviors.
  - Typical patterns: Mock domain services, assert HTTP responses and internal method invocations.

- Product management tests (Spring Boot)
  - Focus areas: AI ingestion resilience and reconciliation jobs.
  - Typical patterns: Mock async producers and ingestion services, validate events and retries.

- Webhook tests (Spring Boot)
  - Focus areas: Evolution webhook controller, credential validation, message processing.
  - Typical patterns: Mock external clients and state publishers, assert security filters and payload handling.

- AI service tests (Python pytest)
  - Focus areas: chat worker logic, dashboard metrics, hybrid search cache, and refresh flows.
  - Typical patterns: pytest fixtures, monkeypatch for environment, patch external integrations, assert side effects and return values.

**Section sources**
- [AuthServiceOnboardingStateTest.java:1-200](file://api-gateway/src/test/java/com/smarttijara/auth/AuthServiceOnboardingStateTest.java#L1-L200)
- [ConversationServiceCustomerTest.java:1-200](file://api-gateway/src/test/java/com/smarttijara/conversation/ConversationServiceCustomerTest.java#L1-L200)
- [AiIngestionResilienceTest.java:1-200](file://api-gateway/src/test/java/com/smarttijara/product/AiIngestionResilienceTest.java#L1-L200)
- [EvolutionWebhookControllerTest.java:1-200](file://api-gateway/src/test/java/com/smarttijara/webhook/EvolutionWebhookControllerTest.java#L1-L200)
- [test_chat_worker.py:1-200](file://ai-service/test_chat_worker.py#L1-L200)
- [test_dashboard.py:1-200](file://ai-service/test_dashboard.py#L1-L200)
- [test_ai.py:1-200](file://ai-service/test_ai.py#L1-L200)

## Architecture Overview
The testing architecture separates concerns by service boundaries:
- Spring Boot tests isolate controllers, services, and repositories behind mocks.
- Python tests isolate external integrations via patching and fixtures.

```mermaid
graph TB
subgraph "Spring Boot Unit Test Layer"
ST1["AuthController"]
ST2["ConversationController"]
ST3["ProductController"]
ST4["EvolutionWebhookController"]
end
subgraph "Mocked Dependencies"
SD1["SellerRepository (mock)"]
SD2["ConversationService (mock)"]
SD3["ProductService (mock)"]
SD4["EvolutionApiService (mock)"]
end
ST1 --> SD1
ST2 --> SD2
ST3 --> SD3
ST4 --> SD4
```

[No sources needed since this diagram shows conceptual workflow, not actual code structure]

## Detailed Component Analysis

### Spring Boot Authentication Tests
- Objective: Validate onboarding state transitions, registration flows, and seller service logic.
- Techniques:
  - Use @MockBean to replace repositories/services.
  - Use @InjectMocks on the service under test.
  - Assert DTO transformations, exceptions, and security-related outcomes.
- Naming convention: Feature + Behavior + Outcome (e.g., onboardingStateTransitionsWhenInvalidInputThenThrows).
- Assertion patterns: Verify method invocations, response status, and thrown exceptions.

```mermaid
sequenceDiagram
participant T as "Test Case"
participant C as "AuthController"
participant S as "AuthService (mock)"
participant R as "SellerRepository (mock)"
T->>C : "POST /auth/register"
C->>S : "register(sellerDto)"
S->>R : "save(seller)"
S-->>C : "Seller entity"
C-->>T : "201 Created / error"
```

**Diagram sources**
- [AuthServiceOnboardingStateTest.java:1-200](file://api-gateway/src/test/java/com/smarttijara/auth/AuthServiceOnboardingStateTest.java#L1-L200)
- [SellerServiceTest.java:1-200](file://api-gateway/src/test/java/com/smarttijara/auth/SellerServiceTest.java#L1-L200)

**Section sources**
- [AuthServiceOnboardingStateTest.java:1-200](file://api-gateway/src/test/java/com/smarttijara/auth/AuthServiceOnboardingStateTest.java#L1-L200)
- [RegistrationOnboardingTest.java:1-200](file://api-gateway/src/test/java/com/smarttijara/auth/RegistrationOnboardingTest.java#L1-L200)
- [SellerServiceTest.java:1-200](file://api-gateway/src/test/java/com/smarttijara/auth/SellerServiceTest.java#L1-L200)

### Spring Boot Conversation Service Tests
- Objective: Validate customer interactions, conversation release status handling, and internal controller behaviors.
- Techniques:
  - Mock ConversationService and repositories.
  - Assert HTTP responses and internal method calls.
- Naming convention: Feature + Context + Outcome.
- Assertion patterns: Verify status codes, JSON bodies, and SSE/async behavior.

```mermaid
sequenceDiagram
participant T as "Test Case"
participant IC as "InternalConversationController"
participant CS as "ConversationService (mock)"
participant CR as "ConversationRepository (mock)"
T->>IC : "GET /internal/conversations/customer/{id}"
IC->>CS : "findByCustomerId(id)"
CS->>CR : "findAllByCustomerId(id)"
CS-->>IC : "List<Conversation>"
IC-->>T : "200 OK with conversations"
```

**Diagram sources**
- [ConversationServiceCustomerTest.java:1-200](file://api-gateway/src/test/java/com/smarttijara/conversation/ConversationServiceCustomerTest.java#L1-L200)

**Section sources**
- [ConversationServiceCustomerTest.java:1-200](file://api-gateway/src/test/java/com/smarttijara/conversation/ConversationServiceCustomerTest.java#L1-L200)

### Spring Boot Product Management Tests
- Objective: Validate AI ingestion resilience and reconciliation jobs.
- Techniques:
  - Mock Redis stream producer and ingestion services.
  - Assert emitted events and retry mechanisms.
- Naming convention: Feature + Scenario + Outcome.
- Assertion patterns: Verify emitted events, job scheduling, and error handling.

```mermaid
flowchart TD
Start(["Start Test"]) --> Emit["Emit ProductBulkIngestRequestedEvent"]
Emit --> Mock["Mock Redis Stream Producer"]
Mock --> Validate["Assert Event Emission"]
Validate --> End(["End"])
```

**Diagram sources**
- [AiIngestionResilienceTest.java:1-200](file://api-gateway/src/test/java/com/smarttijara/product/AiIngestionResilienceTest.java#L1-L200)

**Section sources**
- [AiIngestionResilienceTest.java:1-200](file://api-gateway/src/test/java/com/smarttijara/product/AiIngestionResilienceTest.java#L1-L200)

### Spring Boot Webhook Tests
- Objective: Validate Evolution webhook controller, credential validation, and message processing.
- Techniques:
  - Mock external API client and state publisher.
  - Assert security filter behavior and payload handling.
- Naming convention: Feature + Action + Outcome.
- Assertion patterns: Verify signatures, payloads, and internal processing steps.

```mermaid
sequenceDiagram
participant T as "Test Case"
participant W as "EvolutionWebhookController"
participant V as "EvolutionWebhookCredentialValidator (mock)"
participant P as "MessageProcessingService (mock)"
T->>W : "POST /webhook/evolution"
W->>V : "validateSignature(payload, signature)"
V-->>W : "valid"
W->>P : "processMessage(payload)"
P-->>W : "processed"
W-->>T : "200 OK"
```

**Diagram sources**
- [EvolutionWebhookControllerTest.java:1-200](file://api-gateway/src/test/java/com/smarttijara/webhook/EvolutionWebhookControllerTest.java#L1-L200)
- [EvolutionWebhookCredentialValidatorTest.java:1-200](file://api-gateway/src/test/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidatorTest.java#L1-L200)
- [MessageProcessingServiceTest.java:1-200](file://api-gateway/src/test/java/com/smarttijara/webhook/MessageProcessingServiceTest.java#L1-L200)

**Section sources**
- [EvolutionWebhookControllerTest.java:1-200](file://api-gateway/src/test/java/com/smarttijara/webhook/EvolutionWebhookControllerTest.java#L1-L200)
- [EvolutionWebhookCredentialValidatorTest.java:1-200](file://api-gateway/src/test/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidatorTest.java#L1-L200)
- [MessageProcessingServiceTest.java:1-200](file://api-gateway/src/test/java/com/smarttijara/webhook/MessageProcessingServiceTest.java#L1-L200)

### Python AI Service Tests
- Objective: Validate chat worker, dashboard metrics, hybrid search cache, and refresh flows.
- Techniques:
  - Use pytest fixtures for shared setup.
  - Patch external integrations (LLM, database, tracing) with monkeypatch.
  - Assert side effects and return values.
- Naming convention: test_feature_behavior_expected_result.
- Assertion patterns: assert_called_with, assert_called_once, assert_in, assert_equal.

```mermaid
classDiagram
class ChatWorkerTest {
+setup()
+test_process_user_message()
+test_handle_system_prompt()
+teardown()
}
class DashboardTest {
+setup()
+test_get_overview_metrics()
+teardown()
}
class HybridSearchCacheTest {
+setup()
+test_cache_hit_miss()
+teardown()
}
ChatWorkerTest --> ChatWorker : "patches"
DashboardTest --> Dashboard : "patches"
HybridSearchCacheTest --> HybridSearchCache : "patches"
```

**Diagram sources**
- [test_chat_worker.py:1-200](file://ai-service/test_chat_worker.py#L1-L200)
- [test_dashboard.py:1-200](file://ai-service/test_dashboard.py#L1-L200)
- [test_hybrid_search_cache.py:1-200](file://ai-service/test_hybrid_search_cache.py#L1-L200)

**Section sources**
- [test_chat_worker.py:1-200](file://ai-service/test_chat_worker.py#L1-L200)
- [test_dashboard.py:1-200](file://ai-service/test_dashboard.py#L1-L200)
- [test_hybrid_search_cache.py:1-200](file://ai-service/test_hybrid_search_cache.py#L1-L200)

## Dependency Analysis
- Spring Boot tests rely on:
  - @MockBean for repository/service mocking.
  - @WebMvcTest or @Import for controller/service wiring.
  - Assertions via org.junit.jupiter.api.Assertions and Spring’s MockMvc.
- Python tests rely on:
  - pytest fixtures and monkeypatch for DI overrides.
  - unittest.mock.patch for external integrations.
  - conftest.py for shared fixtures and global setup.

```mermaid
graph LR
PyTest["pytest.ini"] --> PyFixtures["conftest.py"]
PyFixtures --> PyTests["AI Service Tests"]
PyTests --> PyModules["app/*"]
JUnit["Spring Boot Tests"] --> Mocks["@MockBean/@InjectMocks"]
Mocks --> Controllers["Controllers/Services"]
```

**Diagram sources**
- [pytest.ini:1-200](file://ai-service/pytest.ini#L1-L200)
- [conftest.py:1-200](file://ai-service/conftest.py#L1-L200)

**Section sources**
- [pytest.ini:1-200](file://ai-service/pytest.ini#L1-L200)
- [conftest.py:1-200](file://ai-service/conftest.py#L1-L200)

## Performance Considerations
- Keep tests fast by:
  - Using in-memory databases or test containers only when necessary.
  - Mocking external systems (HTTP clients, queues, caches).
  - Avoiding real network calls and disk I/O.
- Favor unit tests over integration tests for hot-path logic.
- Use lightweight assertions and minimal setup per test.

[No sources needed since this section provides general guidance]

## Troubleshooting Guide
- Common issues and resolutions:
  - Missing @MockBean leads to NullPointerException; ensure all collaborators are mocked.
  - Incorrect @WebMvcTest imports cause test wiring failures; align imports with tested controller.
  - Python patch targets incorrect module path; verify patch target matches import path.
  - Fixture not applied; confirm conftest.py is in the same directory or parent directories.
- Debugging tips:
  - Add logging to test setup and teardown.
  - Print or log intermediate states for complex flows.
  - Use smaller test scopes to isolate failing assertions.

**Section sources**
- [test_chat_worker.py:1-200](file://ai-service/test_chat_worker.py#L1-L200)
- [test_dashboard.py:1-200](file://ai-service/test_dashboard.py#L1-L200)
- [test_ai.py:1-200](file://ai-service/test_ai.py#L1-L200)

## Conclusion
This guide consolidates unit testing practices across Spring Boot and Python components in SmartTijara. By applying strict isolation, targeted mocking, and consistent naming/assertion patterns, teams can maintain fast, reliable, and readable unit tests that scale with the microservices architecture.

[No sources needed since this section summarizes without analyzing specific files]

## Appendices

### Best Practices Checklist
- Isolation
  - Mock all external dependencies.
  - Avoid real databases/network calls unless integration tests.
- Naming
  - Use descriptive names that reflect feature, action, and outcome.
- Assertions
  - Prefer explicit assertions over implicit checks.
  - Assert both return values and side effects.
- DI and Fixtures
  - Use @MockBean/@InjectMocks in Spring Boot.
  - Use pytest fixtures and monkeypatch in Python.
- Execution
  - Keep tests small and focused.
  - Parallelize independent tests where possible.

[No sources needed since this section provides general guidance]