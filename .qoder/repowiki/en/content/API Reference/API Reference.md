# API Reference

<cite>
**Referenced Files in This Document**
- [AuthController.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java)
- [AuthDTOs.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthDTOs.java)
- [SellerService.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerService.java)
- [SellerRepository.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerRepository.java)
- [SellerPersistenceService.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerPersistenceService.java)
- [EvolutionInstanceAlreadyConnectedException.java](file://api-gateway/src/main/java/com/smarttijara/auth/EvolutionInstanceAlreadyConnectedException.java)
- [InvalidLoginPasswordException.java](file://api-gateway/src/main/java/com/smarttijara/auth/InvalidLoginPasswordException.java)
- [UnknownLoginAccountException.java](file://api-gateway/src/main/java/com/smarttijara/auth/UnknownLoginAccountException.java)
- [RegistrationFailedException.java](file://api-gateway/src/main/java/com/smarttijara/auth/RegistrationFailedException.java)
- [SellerAlreadyExistsException.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerAlreadyExistsException.java)
- [WhatsAppOnboardingController.java](file://api-gateway/src/main/java/com/smarttijara/auth/WhatsAppOnboardingController.java)
- [ConversationController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationController.java)
- [ConversationInternalController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationInternalController.java)
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)
- [CustomerController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/CustomerController.java)
- [ConversationDTOs.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationDTOs.java)
- [ConversationService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java)
- [ProductController.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java)
- [ProductDTOs.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductDTOs.java)
- [ProductService.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductService.java)
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [MessageProcessingService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java)
- [InternalChatController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/InternalChatController.java)
- [NotificationController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/NotificationController.java)
- [HealthController.java](file://api-gateway/src/main/java/com/smarttijara/web/HealthController.java)
- [RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)
- [RateLimitProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/RateLimitProperties.java)
- [SecurityConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java)
- [JwtAuthFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java)
- [ApiProblemFactory.java](file://api-gateway/src/main/java/com/smarttijara/exception/ApiProblemFactory.java)
- [ApiErrorCode.java](file://api-gateway/src/main/java/com/smarttijara/exception/ApiErrorCode.java)
- [GlobalExceptionHandler.java](file://api-gateway/src/main/java/com/smarttijara/exception/GlobalExceptionHandler.java)
- [EvolutionApiException.java](file://api-gateway/src/main/java/com/smarttijara/exception/EvolutionApiException.java)
- [EvolutionInstanceNotFoundException.java](file://api-gateway/src/main/java/com/smarttijara/exception/EvolutionInstanceNotFoundException.java)
- [EvolutionWebhookSecurityFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java)
- [EvolutionWebhookCredentialValidator.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidator.java)
- [EvolutionWebhookPayload.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookPayload.java)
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
This API Reference documents the REST endpoints and web services powering SmartTijara’s backend gateway. It covers:
- Authentication endpoints for business owner registration and login
- Conversation management endpoints for chat operations
- Product management endpoints for catalog operations
- Webhook endpoints for WhatsApp integration
- Error response formats, status codes, and common error scenarios
- Authentication, rate limiting, pagination, filtering, and search capabilities
- API versioning, deprecation notices, and migration guidance

Where applicable, endpoint details are derived from controller mappings and DTOs. For precise request/response schemas, refer to the OpenAPI specification included in the repository.

## Project Structure
SmartTijara organizes endpoints by domain under the API gateway module:
- Authentication: business owner onboarding, login, profile, prompt customization, and WhatsApp onboarding
- Conversation: customer conversations, counts, takeover/release, message sending, SSE streaming
- Product: CRUD operations on product catalog
- Webhook: Evolution API inbound webhook and internal chat/notification handlers
- Security: JWT authentication, CSRF protection, rate limiting, CORS, and global exception handling
- Health: basic health check endpoint

```mermaid
graph TB
subgraph "API Gateway"
AUTH["Auth Controllers<br/>AuthController, WhatsAppOnboardingController"]
CONV["Conversation Controllers<br/>ConversationController, ConversationSseController,<br/>ConversationInternalController, CustomerController"]
PRODUCT["Product Controller<br/>ProductController"]
WEBHOOK["Webhook Controllers<br/>EvolutionWebhookController, InternalChatController,<br/>NotificationController"]
HEALTH["Health Controller<br/>HealthController"]
SEC["Security & Filters<br/>JwtAuthFilter, RateLimitFilter, SecurityConfig"]
EXC["Exceptions & Handlers<br/>ApiProblemFactory, GlobalExceptionHandler"]
end
AUTH --> SEC
CONV --> SEC
PRODUCT --> SEC
WEBHOOK --> SEC
HEALTH --> SEC
AUTH --> EXC
CONV --> EXC
PRODUCT --> EXC
WEBHOOK --> EXC
```

**Diagram sources**
- [AuthController.java:19-95](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L19-L95)
- [WhatsAppOnboardingController.java:14-29](file://api-gateway/src/main/java/com/smarttijara/auth/WhatsAppOnboardingController.java#L14-L29)
- [ConversationController.java:19-70](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationController.java#L19-L70)
- [ConversationSseController.java:16-200](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java#L16-L200)
- [ConversationInternalController.java:1-200](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationInternalController.java#L1-L200)
- [CustomerController.java:1-200](file://api-gateway/src/main/java/com/smarttijara/conversation/CustomerController.java#L1-L200)
- [ProductController.java:1-200](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java#L1-L200)
- [EvolutionWebhookController.java:1-200](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L1-L200)
- [InternalChatController.java:1-200](file://api-gateway/src/main/java/com/smarttijara/webhook/InternalChatController.java#L1-L200)
- [NotificationController.java:1-200](file://api-gateway/src/main/java/com/smarttijara/webhook/NotificationController.java#L1-L200)
- [HealthController.java:1-200](file://api-gateway/src/main/java/com/smarttijara/web/HealthController.java#L1-L200)
- [SecurityConfig.java:1-200](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java#L1-L200)
- [JwtAuthFilter.java:1-200](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L1-L200)
- [RateLimitFilter.java:1-200](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java#L1-L200)
- [ApiProblemFactory.java:1-200](file://api-gateway/src/main/java/com/smarttijara/exception/ApiProblemFactory.java#L1-L200)
- [GlobalExceptionHandler.java:1-200](file://api-gateway/src/main/java/com/smarttijara/exception/GlobalExceptionHandler.java#L1-L200)

**Section sources**
- [AuthController.java:19-95](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L19-L95)
- [ConversationController.java:19-70](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationController.java#L19-L70)
- [ProductController.java:1-200](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java#L1-L200)
- [EvolutionWebhookController.java:1-200](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L1-L200)
- [HealthController.java:1-200](file://api-gateway/src/main/java/com/smarttijara/web/HealthController.java#L1-L200)

## Core Components
- Authentication: Handles seller registration, login, profile updates, prompt customization, and WhatsApp onboarding.
- Conversation: Manages conversation lifecycle, counts, retrieval, takeover/release, message sending, and server-sent events streaming.
- Product: Provides CRUD operations for product catalog entries with optional image upload.
- Webhook: Processes incoming Evolution API messages and internal chat notifications.
- Security: Enforces JWT authentication, CSRF protection, tenant-aware CORS, and rate limiting.
- Exceptions: Centralized error response generation and HTTP mapping.

**Section sources**
- [AuthController.java:19-95](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L19-L95)
- [ConversationController.java:19-70](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationController.java#L19-L70)
- [ProductController.java:1-200](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java#L1-L200)
- [EvolutionWebhookController.java:1-200](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L1-L200)
- [SecurityConfig.java:1-200](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java#L1-L200)
- [ApiProblemFactory.java:1-200](file://api-gateway/src/main/java/com/smarttijara/exception/ApiProblemFactory.java#L1-L200)

## Architecture Overview
The gateway exposes REST endpoints secured via JWT and CSRF. Controllers delegate to services, which may interact with repositories, external APIs, or internal streams. Webhooks integrate with the Evolution platform for WhatsApp messaging.

```mermaid
graph TB
Client["Client Apps<br/>Mobile/Web/Dashboard"]
GW["API Gateway"]
AuthCtrl["AuthController"]
ConvCtrl["ConversationController"]
ProdCtrl["ProductController"]
WHCtrl["EvolutionWebhookController"]
Sec["Security Filters<br/>JWT, CSRF, Rate Limit"]
Svc["Services<br/>SellerService, ConversationService, ProductService,<br/>MessageProcessingService"]
Repo["Repositories<br/>SellerRepository"]
Ext["External Services<br/>Evolution API"]
Client --> GW
GW --> AuthCtrl
GW --> ConvCtrl
GW --> ProdCtrl
GW --> WHCtrl
GW --> Sec
AuthCtrl --> Svc
ConvCtrl --> Svc
ProdCtrl --> Svc
WHCtrl --> Svc
Svc --> Repo
Svc --> Ext
```

**Diagram sources**
- [AuthController.java:19-95](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L19-L95)
- [ConversationController.java:19-70](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationController.java#L19-L70)
- [ProductController.java:1-200](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java#L1-L200)
- [EvolutionWebhookController.java:1-200](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L1-L200)
- [JwtAuthFilter.java:1-200](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L1-L200)
- [RateLimitFilter.java:1-200](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java#L1-L200)
- [SellerService.java:1-200](file://api-gateway/src/main/java/com/smarttijara/auth/SellerService.java#L1-L200)
- [ConversationService.java:1-200](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java#L1-L200)
- [ProductService.java:1-200](file://api-gateway/src/main/java/com/smarttijara/product/ProductService.java#L1-L200)
- [MessageProcessingService.java:1-200](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L1-L200)
- [SellerRepository.java:1-200](file://api-gateway/src/main/java/com/smarttijara/auth/SellerRepository.java#L1-L200)

## Detailed Component Analysis

### Authentication Endpoints
- Base Path: /api/auth
- Authentication: Not required for registration and login; JWT required for protected routes like profile and prompt.

Endpoints:
- GET /api/auth/profile
  - Description: Retrieve current seller profile.
  - Authentication: JWT required.
  - Response: Profile DTO.
  - Errors: 401 Unauthorized, 404 Not Found.

- PUT /api/auth/profile
  - Description: Update seller profile.
  - Authentication: JWT required.
  - Request Body: Profile update DTO.
  - Response: Updated profile DTO.
  - Errors: 400 Bad Request, 401 Unauthorized, 404 Not Found.

- GET /api/auth/prompt
  - Description: Retrieve AI prompt customization.
  - Authentication: JWT required.
  - Response: Prompt DTO.
  - Errors: 401 Unauthorized.

- PUT /api/auth/prompt
  - Description: Update AI prompt customization.
  - Authentication: JWT required.
  - Request Body: Prompt update DTO.
  - Response: Updated prompt DTO.
  - Errors: 400 Bad Request, 401 Unauthorized.

- POST /api/auth/register
  - Description: Register a new seller.
  - Authentication: Not required.
  - Request Body: Registration DTO.
  - Response: Registration result DTO.
  - Errors: 400 Bad Request, 409 Conflict (already exists), 500 Internal Server Error.

- POST /api/auth/login
  - Description: Authenticate seller and issue tokens.
  - Authentication: Not required.
  - Request Body: Login DTO.
  - Response: Token DTO.
  - Errors: 400 Bad Request, 401 Unauthorized (invalid credentials).

- GET /api/auth/whatsapp/onboarding
  - Description: Retrieve WhatsApp onboarding status.
  - Authentication: JWT required.
  - Response: Onboarding status DTO.
  - Errors: 401 Unauthorized, 404 Not Found.

- POST /api/auth/whatsapp/onboarding/retry
  - Description: Retry WhatsApp onboarding.
  - Authentication: JWT required.
  - Response: Operation result DTO.
  - Errors: 400 Bad Request, 401 Unauthorized, 409 Conflict (already connected).

- Base Path: /api/whatsapp
- GET /api/whatsapp/onboarding/{sellerId}
  - Description: Retrieve onboarding info for a seller.
  - Authentication: JWT required.
  - Path Variables: sellerId (UUID).
  - Response: Onboarding info DTO.
  - Errors: 401 Unauthorized, 404 Not Found.

- POST /api/whatsapp/onboarding/{sellerId}/retry
  - Description: Retry onboarding for a seller.
  - Authentication: JWT required.
  - Path Variables: sellerId (UUID).
  - Response: Operation result DTO.
  - Errors: 400 Bad Request, 401 Unauthorized, 409 Conflict.

Validation and Error Scenarios:
- Registration failures: thrown exceptions include duplicate seller and registration failure conditions.
- Login failures: invalid credentials mapped to unauthorized responses.
- Onboarding conflicts: instance already connected mapped to conflict.

Example Requests/Responses:
- Registration request body: see registration DTO.
- Login request body: see login DTO.
- Profile update request body: see profile update DTO.
- Prompt update request body: see prompt update DTO.

**Section sources**
- [AuthController.java:19-95](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L19-L95)
- [WhatsAppOnboardingController.java:14-29](file://api-gateway/src/main/java/com/smarttijara/auth/WhatsAppOnboardingController.java#L14-L29)
- [AuthDTOs.java:1-200](file://api-gateway/src/main/java/com/smarttijara/auth/AuthDTOs.java#L1-L200)
- [SellerService.java:1-200](file://api-gateway/src/main/java/com/smarttijara/auth/SellerService.java#L1-L200)
- [SellerPersistenceService.java:1-200](file://api-gateway/src/main/java/com/smarttijara/auth/SellerPersistenceService.java#L1-L200)
- [SellerRepository.java:1-200](file://api-gateway/src/main/java/com/smarttijara/auth/SellerRepository.java#L1-L200)
- [RegistrationFailedException.java:1-200](file://api-gateway/src/main/java/com/smarttijara/auth/RegistrationFailedException.java#L1-L200)
- [SellerAlreadyExistsException.java:1-200](file://api-gateway/src/main/java/com/smarttijara/auth/SellerAlreadyExistsException.java#L1-L200)
- [InvalidLoginPasswordException.java:1-200](file://api-gateway/src/main/java/com/smarttijara/auth/InvalidLoginPasswordException.java#L1-L200)
- [UnknownLoginAccountException.java:1-200](file://api-gateway/src/main/java/com/smarttijara/auth/UnknownLoginAccountException.java#L1-L200)
- [EvolutionInstanceAlreadyConnectedException.java:1-200](file://api-gateway/src/main/java/com/smarttijara/auth/EvolutionInstanceAlreadyConnectedException.java#L1-L200)

### Conversation Management Endpoints
- Base Path: /api/conversations

Endpoints:
- GET /api/conversations
  - Description: List conversations with optional filters and pagination.
  - Authentication: JWT required.
  - Query Parameters: see filters and pagination in DTOs.
  - Response: Paginated list of conversation summaries.
  - Errors: 400 Bad Request, 401 Unauthorized.

- GET /api/conversations/counts
  - Description: Get conversation counts by status.
  - Authentication: JWT required.
  - Response: Counts DTO.
  - Errors: 401 Unauthorized.

- GET /api/conversations/{conversationId}
  - Description: Retrieve a specific conversation.
  - Authentication: JWT required.
  - Path Variables: conversationId (UUID).
  - Response: Conversation DTO.
  - Errors: 401 Unauthorized, 404 Not Found.

- POST /api/conversations/{conversationId}/takeover
  - Description: Take over a conversation.
  - Authentication: JWT required.
  - Path Variables: conversationId (UUID).
  - Response: Conversation DTO.
  - Errors: 400 Bad Request, 401 Unauthorized, 404 Not Found.

- POST /api/conversations/{conversationId}/send
  - Description: Send a message in a conversation.
  - Authentication: JWT required.
  - Path Variables: conversationId (UUID).
  - Request Body: Message send DTO.
  - Response: Conversation DTO.
  - Errors: 400 Bad Request, 401 Unauthorized, 404 Not Found.

- POST /api/conversations/{conversationId}/release
  - Description: Release a conversation.
  - Authentication: JWT required.
  - Path Variables: conversationId (UUID).
  - Response: Conversation DTO.
  - Errors: 400 Bad Request, 401 Unauthorized, 404 Not Found.

Server-Sent Events:
- Streaming endpoint for real-time conversation updates is exposed via the SSE controller.

Internal Operations:
- Upsert conversation endpoint supports internal system operations.

Customer Operations:
- Additional customer-centric endpoints are available under the customer controller.

Example Requests/Responses:
- Conversation list filters and pagination: see conversation DTOs.
- Message send payload: see message send DTO.
- Conversation counts payload: see counts DTO.

**Section sources**
- [ConversationController.java:19-70](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationController.java#L19-L70)
- [ConversationSseController.java:16-200](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java#L16-L200)
- [ConversationInternalController.java:1-200](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationInternalController.java#L1-L200)
- [CustomerController.java:1-200](file://api-gateway/src/main/java/com/smarttijara/conversation/CustomerController.java#L1-L200)
- [ConversationDTOs.java:1-200](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationDTOs.java#L1-L200)
- [ConversationService.java:1-200](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java#L1-L200)

### Product Management Endpoints
- Base Path: /api/products

Endpoints:
- GET /api/products
  - Description: List products with optional filters and pagination.
  - Authentication: JWT required.
  - Query Parameters: see filters and pagination in DTOs.
  - Response: Paginated list of product summaries.
  - Errors: 400 Bad Request, 401 Unauthorized.

- GET /api/products/{productId}
  - Description: Retrieve a specific product.
  - Authentication: JWT required.
  - Path Variables: productId (UUID).
  - Response: Product DTO.
  - Errors: 401 Unauthorized, 404 Not Found.

- POST /api/products
  - Description: Create a new product.
  - Authentication: JWT required.
  - Request Parts: product (multipart/form-data), image (optional).
  - Response: Product DTO.
  - Errors: 400 Bad Request, 401 Unauthorized.

- PUT /api/products/{productId}
  - Description: Update a product.
  - Authentication: JWT required.
  - Path Variables: productId (UUID).
  - Request Parts: product (multipart/form-data), image (optional).
  - Response: Product DTO.
  - Errors: 400 Bad Request, 401 Unauthorized, 404 Not Found.

- DELETE /api/products/{productId}
  - Description: Delete a product.
  - Authentication: JWT required.
  - Path Variables: productId (UUID).
  - Response: No Content.
  - Errors: 401 Unauthorized, 404 Not Found.

Validation and Error Scenarios:
- Multipart form validation for product creation/update.
- Image upload handled via storage service.

Example Requests/Responses:
- Product creation/update multipart payload: see product DTOs.
- Product list filters and pagination: see product DTOs.

**Section sources**
- [ProductController.java:1-200](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java#L1-L200)
- [ProductDTOs.java:1-200](file://api-gateway/src/main/java/com/smarttijara/product/ProductDTOs.java#L1-L200)
- [ProductService.java:1-200](file://api-gateway/src/main/java/com/smarttijara/product/ProductService.java#L1-L200)

### Webhook Endpoints
- Base Path: /webhooks/evolution

Endpoints:
- POST /webhooks/evolution
  - Description: Inbound webhook from Evolution API containing message events.
  - Authentication: Secured by webhook credential validator and security filter.
  - Request Body: Webhook payload DTO.
  - Response: Acknowledgement or error.
  - Errors: 400 Bad Request, 401 Unauthorized, 403 Forbidden.

Internal Chat:
- Internal chat controller handles internal chat events and dispatches notifications.

Notifications:
- Notification controller exposes endpoints for internal notification operations.

Processing:
- Message processing service validates, normalizes, and forwards messages to conversation services.

Example Requests/Responses:
- Webhook payload structure: see webhook payload DTO.
- Credential validation: see webhook credential validator.

**Section sources**
- [EvolutionWebhookController.java:1-200](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L1-L200)
- [EvolutionWebhookCredentialValidator.java:1-200](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidator.java#L1-L200)
- [EvolutionWebhookPayload.java:1-200](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookPayload.java#L1-L200)
- [MessageProcessingService.java:1-200](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L1-L200)
- [InternalChatController.java:1-200](file://api-gateway/src/main/java/com/smarttijara/webhook/InternalChatController.java#L1-L200)
- [NotificationController.java:1-200](file://api-gateway/src/main/java/com/smarttijara/webhook/NotificationController.java#L1-L200)

### Health Endpoint
- Base Path: /health
- GET /health
  - Description: Basic health check.
  - Authentication: Not required.
  - Response: Health status DTO.
  - Errors: None (always returns 200 OK).

**Section sources**
- [HealthController.java:1-200](file://api-gateway/src/main/java/com/smarttijara/web/HealthController.java#L1-L200)

## Dependency Analysis
Security and exception handling are centralized:
- JWT filter enforces authentication.
- CSRF protection via cookie/header.
- Rate limit filter controls request rates.
- Global exception handler maps exceptions to standardized problem responses.

```mermaid
graph LR
Req["HTTP Request"]
JWT["JwtAuthFilter"]
CSRF["CSRF Cookie Filter"]
RL["RateLimitFilter"]
CTRL["Controller"]
SVC["Service"]
REPO["Repository"]
EXC["GlobalExceptionHandler"]
RESP["ApiProblemFactory"]
Req --> JWT --> CSRF --> RL --> CTRL --> SVC --> REPO
SVC --> EXC --> RESP
```

**Diagram sources**
- [JwtAuthFilter.java:1-200](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L1-L200)
- [RateLimitFilter.java:1-200](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java#L1-L200)
- [SecurityConfig.java:1-200](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java#L1-L200)
- [GlobalExceptionHandler.java:1-200](file://api-gateway/src/main/java/com/smarttijara/exception/GlobalExceptionHandler.java#L1-L200)
- [ApiProblemFactory.java:1-200](file://api-gateway/src/main/java/com/smarttijara/exception/ApiProblemFactory.java#L1-L200)

**Section sources**
- [SecurityConfig.java:1-200](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java#L1-L200)
- [JwtAuthFilter.java:1-200](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L1-L200)
- [RateLimitFilter.java:1-200](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java#L1-L200)
- [GlobalExceptionHandler.java:1-200](file://api-gateway/src/main/java/com/smarttijara/exception/GlobalExceptionHandler.java#L1-L200)
- [ApiProblemFactory.java:1-200](file://api-gateway/src/main/java/com/smarttijara/exception/ApiProblemFactory.java#L1-L200)

## Performance Considerations
- Pagination: Use query parameters for page and size to avoid large payloads.
- Filtering: Apply filters at the controller level to reduce database load.
- Streaming: Use SSE endpoints for real-time updates to minimize polling overhead.
- Rate Limiting: Configure limits per tenant and route to prevent abuse.
- Image Upload: Optimize multipart uploads and consider CDN integration for product images.

[No sources needed since this section provides general guidance]

## Troubleshooting Guide
Common Errors and Remedies:
- 400 Bad Request: Validate request bodies against DTOs; check multipart boundaries and content types.
- 401 Unauthorized: Ensure JWT is present and unexpired; verify CSRF token if required.
- 403 Forbidden: Verify webhook credentials and signatures.
- 404 Not Found: Confirm resource IDs and existence.
- 409 Conflict: Resolve conflicting states (e.g., already onboarded).
- 5xx Internal Server Error: Inspect global exception handler logs and stack traces.

Error Response Format:
- Standardized problem JSON with fields such as title, status, detail, instance, and type.

**Section sources**
- [ApiProblemFactory.java:1-200](file://api-gateway/src/main/java/com/smarttijara/exception/ApiProblemFactory.java#L1-L200)
- [ApiErrorCode.java:1-200](file://api-gateway/src/main/java/com/smarttijara/exception/ApiErrorCode.java#L1-L200)
- [GlobalExceptionHandler.java:1-200](file://api-gateway/src/main/java/com/smarttijara/exception/GlobalExceptionHandler.java#L1-L200)
- [EvolutionApiException.java:1-200](file://api-gateway/src/main/java/com/smarttijara/exception/EvolutionApiException.java#L1-L200)
- [EvolutionInstanceNotFoundException.java:1-200](file://api-gateway/src/main/java/com/smarttijara/exception/EvolutionInstanceNotFoundException.java#L1-L200)

## Conclusion
This API Reference consolidates SmartTijara’s REST endpoints and web services, emphasizing authentication, conversation management, product catalog operations, and WhatsApp webhook integration. Use the provided schemas and error formats to build robust clients. For precise request/response shapes, consult the OpenAPI specification.

[No sources needed since this section summarizes without analyzing specific files]

## Appendices

### Authentication Requirements
- JWT Bearer tokens are required for most protected endpoints.
- CSRF protection requires cookies and headers for state-changing operations.

**Section sources**
- [SecurityConfig.java:1-200](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java#L1-L200)
- [JwtAuthFilter.java:1-200](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L1-L200)

### Rate Limiting
- Rate limits are enforced per tenant and route.
- Configure limits via properties and apply via the rate limit filter.

**Section sources**
- [RateLimitFilter.java:1-200](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java#L1-L200)
- [RateLimitProperties.java:1-200](file://api-gateway/src/main/java/com/smarttijara/config/RateLimitProperties.java#L1-L200)

### Pagination, Filtering, and Search
- Use query parameters for page, size, and filters.
- Search endpoints support text queries and category filters.

**Section sources**
- [ConversationController.java:19-70](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationController.java#L19-L70)
- [ProductController.java:1-200](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java#L1-L200)

### API Versioning and Deprecation
- Versioning strategy and deprecation notices are documented in the OpenAPI specification.

**Section sources**
- [openapi.yaml:1-200](file://docs/openapi.yaml#L1-L200)

### Example Client Implementations
- Java: Use Spring WebClient or RestTemplate with JWT and CSRF handling.
- JavaScript/TypeScript: Use fetch or axios with Authorization header and CSRF token.
- Python: Use requests with session cookies and headers.

[No sources needed since this section provides general guidance]

### Migration Guides
- Review changelogs and OpenAPI diffs for endpoint changes.
- Update clients to align with new schemas and authentication flows.

[No sources needed since this section provides general guidance]