# Integration Testing

<cite>
**Referenced Files in This Document**
- [PgVectorPostgresContainer.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/PgVectorPostgresContainer.java)
- [TestFlywayPostgresConfiguration.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/TestFlywayPostgresConfiguration.java)
- [AiIngestionResilienceTest.java](file://api-gateway/src/test/java/com/smarttijara/product/AiIngestionResilienceTest.java)
- [FrontendIntegrationTest.java](file://api-gateway/src/test/java/com/smarttijara/web/FrontendIntegrationTest.java)
- [EvolutionWebhookControllerTest.java](file://api-gateway/src/test/java/com/smarttijara/webhook/EvolutionWebhookControllerTest.java)
- [MessageProcessingServiceTest.java](file://api-gateway/src/test/java/com/smarttijara/webhook/MessageProcessingServiceTest.java)
- [MessageProcessingServiceTest2.py](file://api-gateway/src/test/java/com/smarttijara/webhook/MessageProcessingServiceTest2.py)
- [ConversationInternalControllerTest.java](file://api-gateway/src/test/java/com/smarttijara/conversation/ConversationInternalControllerTest.java)
- [application-test.yml](file://api-gateway/src/test/resources/application-test.yml)
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [Dockerfile](file://api-gateway/Dockerfile)
- [docker-compose.yml](file://docker-compose.yml)
- [docker-compose.prod.yml](file://docker-compose.prod.yml)
- [init-extensions.sql](file://postgres-init/init-extensions.sql)
- [ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)
- [V7__add_pgvector_and_product_embeddings.sql](file://api-gateway/src/main/resources/db/migration/V7__add_pgvector_and_product_embeddings.sql)
- [V9__add_product_embeddings_hnsw_index_concurrently.sql](file://api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql)
- [V12__add_conversations_table.sql](file://api-gateway/src/main/resources/db/migration/V12__add_conversations_table.sql)
- [V18__add_seller_whatsapp_onboarding.sql](file://api-gateway/src/main/resources/db/migration/V18__add_seller_whatsapp_onboarding.sql)
- [ProductAiIngestionListener.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductAiIngestionListener.java)
- [RedisStreamProducer.java](file://api-gateway/src/main/java/com/smarttijara/product/RedisStreamProducer.java)
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)
- [ConversationSseBroker.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java)
- [WebSocketConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/WebSocketConfig.java)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)
- [AiServiceRecoveryHandler.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceRecoveryHandler.java)
- [EvolutionWebhookGatewayProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/EvolutionWebhookGatewayProperties.java)
- [EvolutionWebhookSecurityFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java)
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [MessageProcessingService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java)
- [ConversationController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationController.java)
- [ConversationService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java)
- [ConversationRepository.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationRepository.java)
- [SellerService.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerService.java)
- [SellerPersistenceService.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerPersistenceService.java)
- [SellerRepository.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerRepository.java)
- [AuthController.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java)
- [AuthDTOs.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthDTOs.java)
- [AuthService.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java)
- [WebSocketSessionManager.java](file://api-gateway/src/main/java/com/smarttijara/conversation/WebSocketSessionManager.java)
- [RedisStreamConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/RedisStreamConfig.java)
- [RedisConnectionFactory.java](file://api-gateway/src/main/java/com/smarttijara/config/RedisConnectionFactory.java)
- [SecurityConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java)
- [AsyncConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/AsyncConfig.java)
- [RateLimitProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/RateLimitProperties.java)
- [JwtBeanConfiguration.java](file://api-gateway/src/main/java/com/smarttijara/config/JwtBeanConfiguration.java)
- [CloudinaryConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/CloudinaryConfig.java)
- [MdcTaskDecorator.java](file://api-gateway/src/main/java/com/smarttijara/config/MdcTaskDecorator.java)
- [EvolutionApiProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/EvolutionApiProperties.java)
- [GatewaySecurityProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/GatewaySecurityProperties.java)
- [EvolutionInstanceWebhookConfigurer.java](file://api-gateway/src/main/java/com/smarttijara/auth/EvolutionInstanceWebhookConfigurer.java)
- [EvolutionOnboardingClient.java](file://api-gateway/src/main/java/com/smarttijara/auth/EvolutionOnboardingClient.java)
- [WhatsAppOnboardingController.java](file://api-gateway/src/main/java/com/smarttijara/auth/WhatsAppOnboardingController.java)
- [WhatsAppProvisioningService.java](file://api-gateway/src/main/java/com/smarttijara/auth/WhatsAppProvisioningService.java)
- [WhatsAppRedisStatePublisher.java](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java)
- [LiveChatDebouncer.java](file://api-gateway/src/main/java/com/smarttijara/webhook/LiveChatDebouncer.java)
- [ConversationStreamConstants.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationStreamConstants.java)
- [ConversationHistoryService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationHistoryService.java)
- [ConversationInternalController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationInternalController.java)
- [CustomerController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/CustomerController.java)
- [InternalConversationController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/InternalConversationController.java)
- [FailedAgentReplyService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/FailedAgentReplyService.java)
- [FailedAgentReplyRepository.java](file://api-gateway/src/main/java/com/smarttijara/conversation/FailedAgentReplyRepository.java)
- [MessageClassifier.java](file://api-gateway/src/main/java/com/smarttijara/conversation/MessageClassifier.java)
- [ProductIngestionStatusService.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductIngestionStatusService.java)
- [ProductIngestionReconciliationJob.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductIngestionReconciliationJob.java)
- [ProductBulkIngestRequestedEvent.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductBulkIngestRequestedEvent.java)
- [ProductCreatedEvent.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductCreatedEvent.java)
- [ProductDeletedEvent.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductDeletedEvent.java)
- [ProductController.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java)
- [ProductService.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductService.java)
- [ProductRepository.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductRepository.java)
- [ProductDTOs.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductDTOs.java)
- [Product.java](file://api-gateway/src/main/java/com/smarttijara/product/Product.java)
- [Conversation.java](file://api-gateway/src/main/java/com/smarttijara/conversation/Conversation.java)
- [Seller.java](file://api-gateway/src/main/java/com/smarttijara/auth/Seller.java)
- [EvolutionApiService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionApiService.java)
- [EvolutionWebhookPayload.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookPayload.java)
- [EvolutionWebhookCredentialValidator.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidator.java)
- [InternalChatController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/InternalChatController.java)
- [NotificationController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/NotificationController.java)
- [SmsNotificationService.java](file://api-gateway/src/main/java/com/smarttijara/notification/SmsNotificationService.java)
- [ImageStorageService.java](file://api-gateway/src/main/java/com/smarttijara/storage/ImageStorageService.java)
- [CloudinaryStorageServiceImpl.java](file://api-gateway/src/main/java/com/smarttijara/storage/CloudinaryStorageServiceImpl.java)
- [HealthController.java](file://api-gateway/src/main/java/com/smarttijara/web/HealthController.java)
- [GlobalExceptionHandler.java](file://api-gateway/src/main/java/com/smarttijara/exception/GlobalExceptionHandler.java)
- [ApiErrorCode.java](file://api-gateway/src/main/java/com/smarttijara/exception/ApiErrorCode.java)
- [ApiProblemFactory.java](file://api-gateway/src/main/java/com/smarttijara/exception/ApiProblemFactory.java)
- [EvolutionInstanceAlreadyConnectedException.java](file://api-gateway/src/main/java/com/smarttijara/auth/EvolutionInstanceAlreadyConnectedException.java)
- [InvalidLoginPasswordException.java](file://api-gateway/src/main/java/com/smarttijara/auth/InvalidLoginPasswordException.java)
- [UnknownLoginAccountException.java](file://api-gateway/src/main/java/com/smarttijara/auth/UnknownLoginAccountException.java)
- [SellerAlreadyExistsException.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerAlreadyExistsException.java)
- [EvolutionInstanceNotFoundException.java](file://api-gateway/src/main/java/com/smarttijara/exception/EvolutionInstanceNotFoundException.java)
- [EvolutionApiException.java](file://api-gateway/src/main/java/com/smarttijara/exception/EvolutionApiException.java)
- [OrphanedInstanceEvent.java](file://api-gateway/src/main/java/com/smarttijara/event/OrphanedInstanceEvent.java)
- [PhoneNormalizer.java](file://api-gateway/src/main/java/com/smarttijara/common/PhoneNormalizer.java)
- [LogSanitizer.java](file://api-gateway/src/main/java/com/smarttijara/common/LogSanitizer.java)
- [AiModels.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiModels.java)
- [AiServiceProperties.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceProperties.java)
- [AiServiceException.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceException.java)
- [WebhookStreamProperties.java](file://api-gateway/src/main/java/com/smarttijara/webhook/stream/WebhookStreamProperties.java)
- [MediaKeyDeserializer.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MediaKeyDeserializer.java)
- [ApiGatewayApplication.java](file://api-gateway/src/main/java/com/smarttijara/ApiGatewayApplication.java)
- [test_ai.py](file://ai-service/test_ai.py)
- [test_chat_worker.py](file://ai-service/test_chat_worker.py)
- [test_dashboard.py](file://ai-service/test_dashboard.py)
- [test_hybrid_search_cache.py](file://ai-service/test_hybrid_search_cache.py)
- [test_whatsapp_refresh.py](file://ai-service/test_whatsapp_refresh.py)
- [chat_worker.py](file://ai-service/app/chat_worker.py)
- [db.py](file://ai-service/app/db.py)
- [main.py](file://ai-service/app/main.py)
- [worker.py](file://ai-service/app/worker.py)
- [langfuse_tracing.py](file://ai-service/app/langfuse_tracing.py)
- [requirements.txt](file://ai-service/requirements.txt)
- [Dockerfile](file://ai-service/Dockerfile)
- [conftest.py](file://ai-service/conftest.py)
- [pytest.ini](file://ai-service/pytest.ini)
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
This document provides comprehensive integration testing guidance for the SmartTijara platform, focusing on service-to-service and component-to-database testing. It covers TestContainers integration for PostgreSQL with pgvector extensions, API gateway integration tests for frontend, webhooks, and AI ingestion resilience, real-time communication testing via Redis streams, WebSocket connections, and Server-Sent Events (SSE), and cross-service validation. It also documents test environment setup, database migration testing with Flyway, and strategies for managing test data and environment isolation in a microservices architecture.

## Project Structure
The integration testing landscape spans two primary modules:
- API Gateway (Spring Boot): Contains extensive integration tests for authentication, conversations, product ingestion, webhooks, migrations, and frontend integration.
- AI Service (Python/PostgreSQL): Contains Python-based integration tests for AI ingestion, chat worker, and related components.

Key integration testing assets:
- Test support infrastructure for PostgreSQL with pgvector and Flyway migrations.
- Real-time communication components (Redis streams, WebSocket, SSE) integrated into the API Gateway.
- Webhook processing pipeline for WhatsApp events and internal chat flows.
- AI ingestion listener and reconciliation jobs validating cross-service behavior.

```mermaid
graph TB
subgraph "API Gateway (Java)"
AGW["ApiGatewayApplication"]
AUTH["Auth Controllers<br/>SellerService, AuthService"]
CONV["Conversation Controllers<br/>SSE, WS, Streams"]
WEBHOOK["Webhook Controllers<br/>Evolution, MessageProcessing"]
PRODUCT["Product Controllers<br/>AI Ingestion Listener"]
TESTS["Integration Tests<br/>Auth, Conversation, Product, Webhook, Migration"]
DBMIG["Flyway Migrations"]
end
subgraph "AI Service (Python)"
AISVC["AI Service App"]
AITESTS["AI Integration Tests"]
end
subgraph "Infrastructure"
PG["PostgreSQL with pgvector"]
REDIS["Redis Streams"]
COMPOSE["Docker Compose"]
end
TESTS --> AGW
TESTS --> AISVC
AGW --> PG
AGW --> REDIS
AISVC --> PG
COMPOSE --> PG
COMPOSE --> REDIS
DBMIG --> PG
```

**Diagram sources**
- [ApiGatewayApplication.java](file://api-gateway/src/main/java/com/smarttijara/ApiGatewayApplication.java)
- [PgVectorPostgresContainer.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/PgVectorPostgresContainer.java)
- [TestFlywayPostgresConfiguration.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/TestFlywayPostgresConfiguration.java)
- [docker-compose.yml](file://docker-compose.yml)

**Section sources**
- [docker-compose.yml](file://docker-compose.yml)
- [docker-compose.prod.yml](file://docker-compose.prod.yml)

## Core Components
This section outlines the core integration testing components and their roles:

- TestContainers PostgreSQL with pgvector:
  - Provides isolated, reproducible database instances for integration tests.
  - Initializes extensions and schema required for vector similarity and product ingestion.
  - Supports container lifecycle management and database initialization routines.

- Flyway-based migration testing:
  - Validates that migrations apply cleanly and produce expected schema states.
  - Ensures backward compatibility and idempotence of schema changes.

- API Gateway integration tests:
  - Authentication integration tests validate seller onboarding, registration, and JWT-based access.
  - Conversation integration tests validate SSE broadcasting, WebSocket sessions, and Redis streams.
  - Product ingestion resilience tests validate AI ingestion listeners and reconciliation jobs.
  - Webhook integration tests validate Evolution webhook processing, security filters, and payload handling.
  - Frontend integration tests validate SPA routing and API responses.

- AI Service integration tests:
  - Validate AI ingestion flows, chat worker behavior, and hybrid search cache.
  - Ensure proper embedding generation and retrieval against the vector-enabled database.

**Section sources**
- [PgVectorPostgresContainer.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/PgVectorPostgresContainer.java)
- [TestFlywayPostgresConfiguration.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/TestFlywayPostgresConfiguration.java)
- [AiIngestionResilienceTest.java](file://api-gateway/src/test/java/com/smarttijara/product/AiIngestionResilienceTest.java)
- [FrontendIntegrationTest.java](file://api-gateway/src/test/java/com/smarttijara/web/FrontendIntegrationTest.java)
- [EvolutionWebhookControllerTest.java](file://api-gateway/src/test/java/com/smarttijara/webhook/EvolutionWebhookControllerTest.java)
- [MessageProcessingServiceTest.java](file://api-gateway/src/test/java/com/smarttijara/webhook/MessageProcessingServiceTest.java)
- [MessageProcessingServiceTest2.py](file://api-gateway/src/test/java/com/smarttijara/webhook/MessageProcessingServiceTest2.py)
- [ConversationInternalControllerTest.java](file://api-gateway/src/test/java/com/smarttijara/conversation/ConversationInternalControllerTest.java)
- [test_ai.py](file://ai-service/test_ai.py)
- [test_chat_worker.py](file://ai-service/test_chat_worker.py)
- [test_dashboard.py](file://ai-service/test_dashboard.py)
- [test_hybrid_search_cache.py](file://ai-service/test_hybrid_search_cache.py)
- [test_whatsapp_refresh.py](file://ai-service/test_whatsapp_refresh.py)

## Architecture Overview
The integration testing architecture leverages TestContainers for database bootstrapping, Flyway for schema validation, and a suite of Spring Boot and Python tests to validate end-to-end flows across services.

```mermaid
sequenceDiagram
participant Test as "Integration Test"
participant Container as "PostgreSQL Container"
participant Flyway as "Flyway Migration"
participant App as "API Gateway"
participant Redis as "Redis Streams"
participant AISvc as "AI Service"
Test->>Container : "Start container with pgvector"
Container-->>Test : "Ready with extensions"
Test->>Flyway : "Apply migrations"
Flyway-->>Test : "Schema ready"
Test->>App : "HTTP requests / SSE / WS"
App->>Redis : "Publish/subscribe events"
App->>AISvc : "AI ingestion requests"
AISvc-->>App : "Embedding results"
App-->>Test : "Responses validated"
```

**Diagram sources**
- [PgVectorPostgresContainer.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/PgVectorPostgresContainer.java)
- [TestFlywayPostgresConfiguration.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/TestFlywayPostgresConfiguration.java)
- [RedisStreamConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/RedisStreamConfig.java)
- [RedisConnectionFactory.java](file://api-gateway/src/main/java/com/smarttijara/config/RedisConnectionFactory.java)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)

## Detailed Component Analysis

### TestContainers PostgreSQL with pgvector
- Lifecycle management:
  - Container starts with pre-provisioned extensions and schema initialization scripts.
  - Database initialization ensures pgvector extension availability and index creation readiness.
- Database initialization:
  - Extension script initializes pgvector and related configurations.
  - Index creation script ensures HNSW indexes are available for similarity search.
- Test isolation:
  - Each test suite runs against a fresh container instance to avoid cross-test contamination.

```mermaid
flowchart TD
Start(["Test Suite Start"]) --> InitContainer["Initialize PostgreSQL Container<br/>with pgvector extensions"]
InitContainer --> ApplyMigrations["Apply Flyway Migrations"]
ApplyMigrations --> RunTests["Execute Integration Tests"]
RunTests --> Cleanup["Stop and Remove Container"]
Cleanup --> End(["Suite Complete"])
```

**Diagram sources**
- [PgVectorPostgresContainer.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/PgVectorPostgresContainer.java)
- [init-extensions.sql](file://postgres-init/init-extensions.sql)
- [ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)

**Section sources**
- [PgVectorPostgresContainer.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/PgVectorPostgresContainer.java)
- [init-extensions.sql](file://postgres-init/init-extensions.sql)
- [ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)

### Flyway Migration Testing
- Purpose:
  - Validate that schema migrations apply in order and produce expected database state.
  - Ensure idempotence and backward compatibility across migration versions.
- Coverage:
  - Tests target specific migration versions relevant to conversations, embeddings, and onboarding.
- Execution:
  - Migrations are applied during test setup using the configured Flyway test configuration.

```mermaid
flowchart TD
Setup(["Test Setup"]) --> ConfigureFlyway["Configure Flyway Test DB"]
ConfigureFlyway --> Migrate["Run Migrations"]
Migrate --> VerifySchema["Verify Schema Objects"]
VerifySchema --> Teardown(["Test Teardown"])
```

**Diagram sources**
- [TestFlywayPostgresConfiguration.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/TestFlywayPostgresConfiguration.java)
- [V7__add_pgvector_and_product_embeddings.sql](file://api-gateway/src/main/resources/db/migration/V7__add_pgvector_and_product_embeddings.sql)
- [V9__add_product_embeddings_hnsw_index_concurrently.sql](file://api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql)
- [V12__add_conversations_table.sql](file://api-gateway/src/main/resources/db/migration/V12__add_conversations_table.sql)
- [V18__add_seller_whatsapp_onboarding.sql](file://api-gateway/src/main/resources/db/migration/V18__add_seller_whatsapp_onboarding.sql)

**Section sources**
- [TestFlywayPostgresConfiguration.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/TestFlywayPostgresConfiguration.java)
- [V7__add_pgvector_and_product_embeddings.sql](file://api-gateway/src/main/resources/db/migration/V7__add_pgvector_and_product_embeddings.sql)
- [V9__add_product_embeddings_hnsw_index_concurrently.sql](file://api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql)
- [V12__add_conversations_table.sql](file://api-gateway/src/main/resources/db/migration/V12__add_conversations_table.sql)
- [V18__add_seller_whatsapp_onboarding.sql](file://api-gateway/src/main/resources/db/migration/V18__add_seller_whatsapp_onboarding.sql)

### API Gateway Integration Tests

#### Authentication Integration
- Scope:
  - Seller onboarding state validation, registration flows, and JWT-based authentication.
- Validation:
  - Endpoints secured via JWT filters, CSRF protection, and tenant-aware CORS.
  - Exceptions mapped to structured API problems.

```mermaid
sequenceDiagram
participant Client as "Test Client"
participant AuthCtrl as "AuthController"
participant AuthService as "AuthService"
participant SellerSvc as "SellerService"
participant Repo as "SellerRepository"
Client->>AuthCtrl : "POST /api/auth/register"
AuthCtrl->>AuthService : "validateAndRegister()"
AuthService->>SellerSvc : "createSeller()"
SellerSvc->>Repo : "save(seller)"
Repo-->>SellerSvc : "saved"
SellerSvc-->>AuthService : "seller created"
AuthService-->>AuthCtrl : "JWT token"
AuthCtrl-->>Client : "201 Created with token"
```

**Diagram sources**
- [AuthController.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java)
- [AuthService.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java)
- [SellerService.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerService.java)
- [SellerPersistenceService.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerPersistenceService.java)
- [SellerRepository.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerRepository.java)
- [SecurityConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java)
- [JwtBeanConfiguration.java](file://api-gateway/src/main/java/com/smarttijara/config/JwtBeanConfiguration.java)
- [EvolutionWebhookGatewayProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/EvolutionWebhookGatewayProperties.java)

**Section sources**
- [AuthServiceOnboardingStateTest.java](file://api-gateway/src/test/java/com/smarttijara/auth/AuthServiceOnboardingStateTest.java)
- [RegistrationOnboardingTest.java](file://api-gateway/src/test/java/com/smarttijara/auth/RegistrationOnboardingTest.java)
- [SellerServiceTest.java](file://api-gateway/src/test/java/com/smarttijara/auth/SellerServiceTest.java)

#### Conversation Flows (SSE, WebSocket, Redis Streams)
- SSE Broadcasting:
  - Conversation SSE controller publishes updates to connected clients.
  - Broker manages session lifecycle and message routing.
- WebSocket Sessions:
  - WebSocket configuration enables bidirectional real-time messaging.
  - Session manager tracks active connections and handles lifecycle events.
- Redis Streams:
  - Stream producer emits conversation events to Redis for downstream consumers.
  - Stream constants define channel/topic names for reliable delivery.

```mermaid
sequenceDiagram
participant Client as "Client Browser"
participant SSE as "ConversationSseController"
participant Broker as "ConversationSseBroker"
participant WS as "WebSocketSessionManager"
participant Redis as "Redis Streams"
participant Producer as "RedisStreamProducer"
Client->>SSE : "GET /conversation/events"
SSE->>Broker : "register(client)"
Broker-->>Client : "SSE stream established"
Client->>WS : "WebSocket connect"
WS-->>Client : "Session established"
Producer->>Redis : "XADD conversation : updates"
Redis-->>Broker : "stream event"
Broker-->>Client : "push SSE update"
```

**Diagram sources**
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)
- [ConversationSseBroker.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java)
- [WebSocketConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/WebSocketConfig.java)
- [WebSocketSessionManager.java](file://api-gateway/src/main/java/com/smarttijara/conversation/WebSocketSessionManager.java)
- [RedisStreamConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/RedisStreamConfig.java)
- [RedisConnectionFactory.java](file://api-gateway/src/main/java/com/smarttijara/config/RedisConnectionFactory.java)
- [RedisStreamProducer.java](file://api-gateway/src/main/java/com/smarttijara/product/RedisStreamProducer.java)
- [ConversationStreamConstants.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationStreamConstants.java)

**Section sources**
- [ConversationInternalControllerTest.java](file://api-gateway/src/test/java/com/smarttijara/conversation/ConversationInternalControllerTest.java)
- [ConversationController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationController.java)
- [ConversationService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java)
- [ConversationRepository.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationRepository.java)
- [ConversationHistoryService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationHistoryService.java)
- [ConversationInternalController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationInternalController.java)
- [CustomerController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/CustomerController.java)
- [InternalConversationController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/InternalConversationController.java)
- [FailedAgentReplyService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/FailedAgentReplyService.java)
- [FailedAgentReplyRepository.java](file://api-gateway/src/main/java/com/smarttijara/conversation/FailedAgentReplyRepository.java)
- [MessageClassifier.java](file://api-gateway/src/main/java/com/smarttijara/conversation/MessageClassifier.java)

#### Product Ingestion Resilience (AI Pipeline)
- AI ingestion listener reacts to product events and triggers embedding generation.
- Reconciliation job ensures eventual consistency of ingestion status.
- Resilience tests validate retry behavior and failure handling.

```mermaid
sequenceDiagram
participant ProdCtrl as "ProductController"
participant Producer as "RedisStreamProducer"
participant Listener as "ProductAiIngestionListener"
participant AISvc as "AiServiceClient"
participant DB as "ProductRepository"
ProdCtrl->>Producer : "Publish ProductCreatedEvent"
Producer-->>Listener : "Event delivered"
Listener->>AISvc : "Generate embeddings"
AISvc-->>Listener : "Embeddings stored"
Listener->>DB : "Update ingestion status"
DB-->>Listener : "OK"
```

**Diagram sources**
- [ProductAiIngestionListener.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductAiIngestionListener.java)
- [ProductBulkIngestRequestedEvent.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductBulkIngestRequestedEvent.java)
- [ProductCreatedEvent.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductCreatedEvent.java)
- [ProductDeletedEvent.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductDeletedEvent.java)
- [ProductController.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java)
- [ProductService.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductService.java)
- [ProductRepository.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductRepository.java)
- [ProductDTOs.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductDTOs.java)
- [Product.java](file://api-gateway/src/main/java/com/smarttijara/product/Product.java)
- [ProductIngestionStatusService.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductIngestionStatusService.java)
- [ProductIngestionReconciliationJob.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductIngestionReconciliationJob.java)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)

**Section sources**
- [AiIngestionResilienceTest.java](file://api-gateway/src/test/java/com/smarttijara/product/AiIngestionResilienceTest.java)

#### Webhook Processing (WhatsApp)
- Evolution webhook controller validates credentials and processes incoming messages.
- Message processing service handles de-duplication, classification, and dispatch.
- Live chat debouncer prevents event storms.
- Redis state publisher coordinates WhatsApp provisioning state.

```mermaid
sequenceDiagram
participant EvAPI as "Evolution API"
participant WHCtrl as "EvolutionWebhookController"
participant SecFilter as "EvolutionWebhookSecurityFilter"
participant Validator as "EvolutionWebhookCredentialValidator"
participant MsgProc as "MessageProcessingService"
participant Debouncer as "LiveChatDebouncer"
participant WPSPub as "WhatsAppRedisStatePublisher"
EvAPI->>WHCtrl : "POST /webhook/evolution"
WHCtrl->>SecFilter : "Validate signature"
SecFilter-->>WHCtrl : "Authorized"
WHCtrl->>Validator : "Verify credentials"
Validator-->>WHCtrl : "Valid"
WHCtrl->>MsgProc : "Dispatch payload"
MsgProc->>Debouncer : "Debounce events"
Debouncer-->>MsgProc : "Stabilized batch"
MsgProc->>WPSPub : "Publish state updates"
WPSPub-->>MsgProc : "OK"
```

**Diagram sources**
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [EvolutionWebhookSecurityFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java)
- [EvolutionWebhookCredentialValidator.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidator.java)
- [MessageProcessingService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java)
- [LiveChatDebouncer.java](file://api-gateway/src/main/java/com/smarttijara/webhook/LiveChatDebouncer.java)
- [WhatsAppRedisStatePublisher.java](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java)
- [EvolutionApiService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionApiService.java)
- [EvolutionWebhookPayload.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookPayload.java)
- [InternalChatController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/InternalChatController.java)
- [NotificationController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/NotificationController.java)

**Section sources**
- [EvolutionWebhookControllerTest.java](file://api-gateway/src/test/java/com/smarttijara/webhook/EvolutionWebhookControllerTest.java)
- [MessageProcessingServiceTest.java](file://api-gateway/src/test/java/com/smarttijara/webhook/MessageProcessingServiceTest.java)
- [MessageProcessingServiceTest2.py](file://api-gateway/src/test/java/com/smarttijara/webhook/MessageProcessingServiceTest2.py)

#### Frontend Integration
- Validates SPA routing and API responses from the gateway.
- Ensures static assets and server-side rendering work correctly under integration conditions.

**Section sources**
- [FrontendIntegrationTest.java](file://api-gateway/src/test/java/com/smarttijara/web/FrontendIntegrationTest.java)

### AI Service Integration Tests
- AI ingestion tests validate embedding generation and retrieval.
- Chat worker tests validate background processing and queue behavior.
- Dashboard and hybrid search cache tests validate performance and correctness.

**Section sources**
- [test_ai.py](file://ai-service/test_ai.py)
- [test_chat_worker.py](file://ai-service/test_chat_worker.py)
- [test_dashboard.py](file://ai-service/test_dashboard.py)
- [test_hybrid_search_cache.py](file://ai-service/test_hybrid_search_cache.py)
- [test_whatsapp_refresh.py](file://ai-service/test_whatsapp_refresh.py)

## Dependency Analysis
This section maps key dependencies among integration test components and their runtime counterparts.

```mermaid
graph TB
TAuth["Auth Integration Tests"] --> AuthCtrl["AuthController"]
TConv["Conversation Tests"] --> ConvCtrl["ConversationController"]
TConv --> SSE["ConversationSseController"]
TConv --> WS["WebSocketSessionManager"]
TConv --> RedisCfg["RedisStreamConfig"]
TProd["Product Ingestion Tests"] --> ProdCtrl["ProductController"]
TProd --> Listener["ProductAiIngestionListener"]
TWeb["Webhook Tests"] --> WHCtrl["EvolutionWebhookController"]
TWeb --> MsgProc["MessageProcessingService"]
TWeb --> Debouncer["LiveChatDebouncer"]
TWeb --> WPSPub["WhatsAppRedisStatePublisher"]
TFront["Frontend Tests"] --> Health["HealthController"]
TFlyway["Flyway Tests"] --> Mig["DB Migrations"]
TPG["PostgreSQL Tests"] --> Container["PgVectorPostgresContainer"]
```

**Diagram sources**
- [AuthController.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java)
- [ConversationController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationController.java)
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)
- [WebSocketSessionManager.java](file://api-gateway/src/main/java/com/smarttijara/conversation/WebSocketSessionManager.java)
- [RedisStreamConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/RedisStreamConfig.java)
- [ProductController.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java)
- [ProductAiIngestionListener.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductAiIngestionListener.java)
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [MessageProcessingService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java)
- [LiveChatDebouncer.java](file://api-gateway/src/main/java/com/smarttijara/webhook/LiveChatDebouncer.java)
- [WhatsAppRedisStatePublisher.java](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java)
- [HealthController.java](file://api-gateway/src/main/java/com/smarttijara/web/HealthController.java)
- [TestFlywayPostgresConfiguration.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/TestFlywayPostgresConfiguration.java)
- [PgVectorPostgresContainer.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/PgVectorPostgresContainer.java)

**Section sources**
- [AuthService.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java)
- [SellerService.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerService.java)
- [ConversationService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java)
- [ProductService.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductService.java)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)

## Performance Considerations
- Container startup and teardown overhead:
  - Use shared containers or parallel test execution to minimize cold starts.
- Database indexing:
  - Ensure HNSW indexes are built efficiently; consider pre-warming indices in test containers.
- Event streaming:
  - Tune Redis stream consumer groups and batching to handle bursty traffic.
- AI ingestion:
  - Batch embedding requests and leverage async processing to reduce latency.
- Concurrency:
  - Configure async executors and rate limiting to prevent resource exhaustion during load spikes.

## Troubleshooting Guide
Common integration testing issues and resolutions:
- PostgreSQL container fails to start:
  - Verify pgvector extension installation and schema initialization scripts.
  - Check container logs and ensure required ports are free.
- Flyway migration failures:
  - Validate migration checksums and ordering; ensure test database is clean between runs.
- Webhook security filter rejects requests:
  - Confirm webhook credentials and signature verification logic.
  - Validate request headers and payload structure.
- SSE/WebSocket disconnections:
  - Inspect broker/session manager for connection leaks.
  - Verify client reconnection policies and heartbeat mechanisms.
- AI ingestion timeouts:
  - Increase timeout thresholds and monitor AI service health.
  - Validate embedding model availability and response times.

**Section sources**
- [GlobalExceptionHandler.java](file://api-gateway/src/main/java/com/smarttijara/exception/GlobalExceptionHandler.java)
- [ApiErrorCode.java](file://api-gateway/src/main/java/com/smarttijara/exception/ApiErrorCode.java)
- [ApiProblemFactory.java](file://api-gateway/src/main/java/com/smarttijara/exception/ApiProblemFactory.java)
- [EvolutionApiException.java](file://api-gateway/src/main/java/com/smarttijara/exception/EvolutionApiException.java)
- [EvolutionInstanceNotFoundException.java](file://api-gateway/src/main/java/com/smarttijara/exception/EvolutionInstanceNotFoundException.java)
- [EvolutionInstanceAlreadyConnectedException.java](file://api-gateway/src/main/java/com/smarttijara/auth/EvolutionInstanceAlreadyConnectedException.java)
- [InvalidLoginPasswordException.java](file://api-gateway/src/main/java/com/smarttijara/auth/InvalidLoginPasswordException.java)
- [UnknownLoginAccountException.java](file://api-gateway/src/main/java/com/smarttijara/auth/UnknownLoginAccountException.java)
- [SellerAlreadyExistsException.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerAlreadyExistsException.java)

## Conclusion
The SmartTijara integration testing framework combines robust database bootstrapping with pgvector, rigorous migration validation, and comprehensive service-to-service tests. By leveraging TestContainers, Flyway, and targeted integration tests, teams can validate authentication flows, real-time communication channels, AI ingestion pipelines, and webhook processing with confidence. Adopting the recommended practices for environment isolation, test data management, and performance tuning will further strengthen the reliability of integration tests in a microservices ecosystem.

## Appendices

### Test Environment Setup
- Local development:
  - Use Docker Compose to provision PostgreSQL with pgvector and Redis.
  - Configure application-test.yml for test-specific properties.
- CI/CD:
  - Spin up ephemeral containers per job; apply migrations via Flyway.
  - Run Java and Python test suites in parallel stages.

**Section sources**
- [docker-compose.yml](file://docker-compose.yml)
- [docker-compose.prod.yml](file://docker-compose.prod.yml)
- [application-test.yml](file://api-gateway/src/test/resources/application-test.yml)
- [application.yml](file://api-gateway/src/main/resources/application.yml)

### Cross-Service Communication Validation
- API Gateway to AI Service:
  - Validate request/response contracts and error propagation.
  - Monitor retries and fallbacks using recovery handlers.
- Real-time Channels:
  - Confirm event delivery across SSE, WebSocket, and Redis streams.
  - Measure latency and throughput under load.

**Section sources**
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)
- [AiServiceRecoveryHandler.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceRecoveryHandler.java)
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)
- [WebSocketConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/WebSocketConfig.java)
- [RedisStreamConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/RedisStreamConfig.java)

### Test Data Management and Environment Isolation
- Use TestContainers to create isolated databases per test suite.
- Seed minimal datasets for authentication, conversations, and product ingestion.
- Clean up Redis streams and database tables after each test run.

**Section sources**
- [PgVectorPostgresContainer.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/PgVectorPostgresContainer.java)
- [RedisStreamProducer.java](file://api-gateway/src/main/java/com/smarttijara/product/RedisStreamProducer.java)
- [ConversationRepository.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationRepository.java)
- [ProductRepository.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductRepository.java)