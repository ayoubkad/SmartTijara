# Common Issues & Solutions

<cite>
**Referenced Files in This Document**
- [ApiErrorCode.java](file://api-gateway/src/main/java/com/smarttijara/exception/ApiErrorCode.java)
- [GlobalExceptionHandler.java](file://api-gateway/src/main/java/com/smarttijara/exception/GlobalExceptionHandler.java)
- [EvolutionApiException.java](file://api-gateway/src/main/java/com/smarttijara/exception/EvolutionApiException.java)
- [AiServiceException.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceException.java)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)
- [AiServiceRecoveryHandler.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceRecoveryHandler.java)
- [JwtAuthFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java)
- [JwtBeanConfiguration.java](file://api-gateway/src/main/java/com/smarttijara/config/JwtBeanConfiguration.java)
- [ApiProblemResponseWriter.java](file://api-gateway/src/main/java/com/smarttijara/security/ApiProblemResponseWriter.java)
- [RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)
- [EvolutionWebhookSecurityFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java)
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [MessageProcessingService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java)
- [db.py](file://ai-service/app/db.py)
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

## Introduction
This document provides a practical guide to diagnosing and resolving common issues in SmartTijara. It focuses on:
- Database connection failures in the AI service
- AI service integration errors and circuit breaker behavior
- Authentication failures and token validation
- Rate limit violations
- Webhook processing failures and security filters
- Diagnostic commands, log analysis techniques, and configuration fixes

It explains error codes and exception types using the ApiErrorCode enumeration and the exception hierarchy, and offers step-by-step resolution workflows.

## Project Structure
SmartTijara comprises:
- API Gateway (Spring Boot): authentication, rate limiting, webhook security, global exception handling, and AI service client integration
- AI Service (FastAPI/Python): PostgreSQL and Redis connectivity, product retrieval, and embedding-related operations
- Web Widget (Next.js): client-side chat widget integrating with the gateway

```mermaid
graph TB
subgraph "API Gateway"
GW["Gateway Application"]
SEC["Security Filters<br/>JwtAuthFilter, RateLimitFilter,<br/>EvolutionWebhookSecurityFilter"]
EX["GlobalExceptionHandler"]
AI["AiServiceClient"]
end
subgraph "AI Service"
DB["PostgresDB"]
REDIS["RedisStore"]
end
subgraph "External"
EVOL["Evolution API"]
JWT["JWT Issuer"]
end
GW --> SEC
GW --> EX
GW --> AI
AI --> DB
AI --> REDIS
SEC --> JWT
SEC --> EVOL
```

[No sources needed since this diagram shows conceptual workflow, not actual code structure]

## Core Components
- ApiErrorCode: central enumeration of standardized error codes surfaced to clients
- GlobalExceptionHandler: maps runtime exceptions to structured API problem responses
- AiServiceClient: integrates with the AI service, including circuit breaker fallback behavior
- JwtAuthFilter and JwtBeanConfiguration: JWT decoding/validation and secret validation
- RateLimitFilter: enforces backend rate limits and maps violations to ApiErrorCode
- EvolutionWebhookSecurityFilter and EvolutionWebhookController: secure inbound webhook processing
- MessageProcessingService: processes incoming messages and interacts with AI service
- PostgresDB: manages async PostgreSQL connections and logs connection failures

**Section sources**
- [ApiErrorCode.java:1-18](file://api-gateway/src/main/java/com/smarttijara/exception/ApiErrorCode.java#L1-L18)
- [GlobalExceptionHandler.java:105-134](file://api-gateway/src/main/java/com/smarttijara/exception/GlobalExceptionHandler.java#L105-L134)
- [AiServiceClient.java:198-226](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java#L198-L226)
- [JwtAuthFilter.java:28-179](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L28-L179)
- [JwtBeanConfiguration.java:1-70](file://api-gateway/src/main/java/com/smarttijara/config/JwtBeanConfiguration.java#L1-L70)
- [RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)
- [EvolutionWebhookSecurityFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java)
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [MessageProcessingService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java)
- [db.py:138-213](file://ai-service/app/db.py#L138-L213)

## Architecture Overview
The gateway centralizes authentication, rate limiting, and webhook security. It delegates AI chat requests to the AI service via a resilient client with circuit breaker fallback. Database connectivity is handled by the AI service’s async PostgreSQL client.

```mermaid
sequenceDiagram
participant C as "Client"
participant F as "JwtAuthFilter"
participant RL as "RateLimitFilter"
participant WC as "EvolutionWebhookController"
participant MPS as "MessageProcessingService"
participant ASC as "AiServiceClient"
participant DB as "PostgresDB"
C->>F : "Request with Authorization"
F-->>C : "401/ApiErrorCode.AUTH_INVALID_TOKEN if invalid"
C->>RL : "Authorized request"
RL-->>C : "429/ApiErrorCode.RATE_LIMIT_EXCEEDED if exceeded"
C->>WC : "Webhook payload"
WC->>MPS : "Dispatch message"
MPS->>ASC : "chat()"
ASC->>DB : "Fetch products/embeddings"
DB-->>ASC : "Results or empty list"
ASC-->>MPS : "ChatResponse or fallback"
MPS-->>WC : "Processed reply"
WC-->>C : "200 OK"
```

**Diagram sources**
- [JwtAuthFilter.java:28-179](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L28-L179)
- [RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [MessageProcessingService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java)
- [AiServiceClient.java:198-226](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java#L198-L226)
- [db.py:138-213](file://ai-service/app/db.py#L138-L213)

## Detailed Component Analysis

### Database Connection Failures (AI Service)
Symptoms:
- Empty product lists returned
- Errors logged during pool creation or codec registration
- Application warnings about pgvector codec registration failure

Root causes:
- Incorrect or missing database credentials
- Network connectivity issues
- Missing extensions or codec registration failures

Resolution steps:
1. Verify environment variables for host, port, user, password, and database name.
2. Ensure the database is reachable from the AI service container/network.
3. Confirm pgvector extension is enabled and migrations executed.
4. Check pool initialization logs and retry logic.
5. Validate codec registration and fallback behavior.

Diagnostic commands:
- Inspect pool creation logs and codec registration warnings.
- Run a connectivity test to the database endpoint.
- Verify pgvector extension availability.

Configuration fixes:
- Set appropriate pool min/max sizes.
- Ensure environment variables are present and correct.

**Section sources**
- [db.py:138-213](file://ai-service/app/db.py#L138-L213)

### AI Service Integration Errors
Symptoms:
- Circuit breaker opens
- Fallback chat response returned
- Client receives non-internal error for 4xx validation

Behavior:
- The client wraps upstream HTTP errors into AiServiceException.
- Circuit breaker fallback returns a graceful message for non-4xx errors.
- 4xx client errors are rethrown to caller for proper handling.

Resolution steps:
1. Inspect upstream HTTP status and error details.
2. If 4xx, handle validation errors at the caller level.
3. If 5xx or circuit breaker OPEN, retry after cooldown or degrade gracefully.
4. Monitor fallback invocations and adjust breaker thresholds.

```mermaid
flowchart TD
Start(["Call AiServiceClient.chat"]) --> Call["Invoke AI service"]
Call --> Resp{"HTTP Status"}
Resp --> |4xx| Throw["Throw AiServiceException to caller"]
Resp --> |5xx or breaker OPEN| Fallback["Circuit fallback returns graceful message"]
Throw --> End(["Handled by caller"])
Fallback --> End
```

**Diagram sources**
- [AiServiceClient.java:198-226](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java#L198-L226)
- [AiServiceException.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceException.java)

**Section sources**
- [AiServiceClient.java:198-226](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java#L198-L226)
- [AiServiceException.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceException.java)

### Authentication Failures
Symptoms:
- Requests rejected with 401
- ApiErrorCode.AUTH_INVALID_TOKEN or AUTH_REQUIRED
- Tenant header mismatch detected

Root causes:
- Missing or malformed Authorization header
- Expired or invalid JWT token
- Tenant/seller header mismatch
- Misconfigured JWT secret or issuer

Resolution steps:
1. Ensure Authorization header uses Bearer scheme.
2. Validate token issuer and signature using configured secret.
3. Confirm tenant/seller headers match the token’s claims.
4. Regenerate secrets if default/example values are detected.

```mermaid
sequenceDiagram
participant C as "Client"
participant F as "JwtAuthFilter"
participant W as "ApiProblemResponseWriter"
C->>F : "Request"
alt "Invalid/expired token"
F->>W : "Write 401 with ApiErrorCode.AUTH_INVALID_TOKEN"
W-->>C : "Problem JSON"
else "Tenant mismatch"
F->>W : "Write 401 with ApiErrorCode.TENANT_HEADER_MISMATCH"
W-->>C : "Problem JSON"
else "Missing token"
F->>W : "Write 401 with ApiErrorCode.AUTH_REQUIRED"
W-->>C : "Problem JSON"
end
```

**Diagram sources**
- [JwtAuthFilter.java:28-179](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L28-L179)
- [ApiProblemResponseWriter.java](file://api-gateway/src/main/java/com/smarttijara/security/ApiProblemResponseWriter.java)

**Section sources**
- [JwtAuthFilter.java:28-179](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L28-L179)
- [JwtBeanConfiguration.java:1-70](file://api-gateway/src/main/java/com/smarttijara/config/JwtBeanConfiguration.java#L1-L70)
- [ApiProblemResponseWriter.java](file://api-gateway/src/main/java/com/smarttijara/security/ApiProblemResponseWriter.java)

### Rate Limit Violations
Symptoms:
- Requests rejected with 429
- ApiErrorCode.RATE_LIMIT_EXCEEDED or RATE_LIMIT_BACKEND_UNAVAILABLE

Resolution steps:
1. Reduce request frequency or batch requests.
2. Implement exponential backoff on the client.
3. Adjust backend rate limit configuration if appropriate.

**Section sources**
- [RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)

### Webhook Processing Failures
Symptoms:
- Webhooks ignored or fail to trigger chat responses
- Security filter rejects inbound requests

Resolution steps:
1. Validate webhook signatures and credentials.
2. Ensure webhook URL and secret are correctly configured.
3. Check inbound traffic routing and firewall rules.
4. Review webhook controller and message processing logs.

**Section sources**
- [EvolutionWebhookSecurityFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java)
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [MessageProcessingService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java)

## Dependency Analysis
Key relationships:
- JwtAuthFilter depends on JwtBeanConfiguration for decoder/encoder and validates tenant headers
- GlobalExceptionHandler maps exceptions to ApiErrorCode and HTTP status
- AiServiceClient encapsulates upstream errors and circuit breaker fallback
- MessageProcessingService orchestrates webhook events and calls AiServiceClient
- PostgresDB handles async pool lifecycle and logs failures

```mermaid
classDiagram
class JwtAuthFilter
class JwtBeanConfiguration
class GlobalExceptionHandler
class AiServiceClient
class AiServiceException
class PostgresDB
class ApiProblemResponseWriter
class RateLimitFilter
class EvolutionWebhookSecurityFilter
class EvolutionWebhookController
class MessageProcessingService
JwtAuthFilter --> JwtBeanConfiguration : "uses"
JwtAuthFilter --> ApiProblemResponseWriter : "writes"
GlobalExceptionHandler --> AiServiceException : "maps"
AiServiceClient --> PostgresDB : "calls"
MessageProcessingService --> AiServiceClient : "invokes"
EvolutionWebhookController --> MessageProcessingService : "dispatches"
EvolutionWebhookSecurityFilter --> EvolutionWebhookController : "secures"
RateLimitFilter --> ApiProblemResponseWriter : "writes"
```

**Diagram sources**
- [JwtAuthFilter.java:28-179](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L28-L179)
- [JwtBeanConfiguration.java:1-70](file://api-gateway/src/main/java/com/smarttijara/config/JwtBeanConfiguration.java#L1-L70)
- [GlobalExceptionHandler.java:105-134](file://api-gateway/src/main/java/com/smarttijara/exception/GlobalExceptionHandler.java#L105-L134)
- [AiServiceClient.java:198-226](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java#L198-L226)
- [AiServiceException.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceException.java)
- [db.py:138-213](file://ai-service/app/db.py#L138-L213)
- [ApiProblemResponseWriter.java](file://api-gateway/src/main/java/com/smarttijara/security/ApiProblemResponseWriter.java)
- [RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)
- [EvolutionWebhookSecurityFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java)
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [MessageProcessingService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java)

**Section sources**
- [ApiErrorCode.java:1-18](file://api-gateway/src/main/java/com/smarttijara/exception/ApiErrorCode.java#L1-L18)
- [GlobalExceptionHandler.java:105-134](file://api-gateway/src/main/java/com/smarttijara/exception/GlobalExceptionHandler.java#L105-L134)
- [EvolutionApiException.java](file://api-gateway/src/main/java/com/smarttijara/exception/EvolutionApiException.java)

## Performance Considerations
- Circuit breaker tuning: balance fallback frequency against upstream reliability
- Pool sizing: adjust PostgreSQL pool min/max to match workload
- Rate limiting: configure per-endpoint quotas and burst windows
- Logging: reduce noisy logs in production; enable structured logging for diagnostics

[No sources needed since this section provides general guidance]

## Troubleshooting Guide

### Database Connectivity Problems (AI Service)
- Symptoms: empty results, pool creation errors, codec warnings
- Steps:
  - Verify environment variables and network reachability
  - Check pgvector extension and migrations
  - Inspect pool initialization logs and retry behavior
- Commands:
  - Test database connectivity externally
  - Validate extension presence and permissions

**Section sources**
- [db.py:138-213](file://ai-service/app/db.py#L138-L213)

### AI Service Timeouts and Circuit Breaker
- Symptoms: fallback responses, 5xx upstream errors
- Steps:
  - Inspect upstream HTTP status and error messages
  - For 4xx, handle validation errors; for 5xx, wait and retry
  - Monitor fallback invocation metrics
- Commands:
  - Observe circuit breaker state and metrics
  - Review AI service health and latency

**Section sources**
- [AiServiceClient.java:198-226](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java#L198-L226)

### Authentication Failures
- Symptoms: 401 responses, AUTH_INVALID_TOKEN, AUTH_REQUIRED, TENANT_HEADER_MISMATCH
- Steps:
  - Ensure Bearer token is present and valid
  - Confirm JWT issuer and secret configuration
  - Align tenant/seller headers with token claims
- Commands:
  - Decode JWT and inspect claims
  - Check counters for invalid tokens and tenant mismatches

**Section sources**
- [JwtAuthFilter.java:28-179](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L28-L179)
- [JwtBeanConfiguration.java:1-70](file://api-gateway/src/main/java/com/smarttijara/config/JwtBeanConfiguration.java#L1-L70)

### Rate Limit Violations
- Symptoms: 429 responses, RATE_LIMIT_EXCEEDED or RATE_LIMIT_BACKEND_UNAVAILABLE
- Steps:
  - Reduce request rate or implement backoff
  - Adjust backend rate limit configuration if needed
- Commands:
  - Monitor rate limit counters and quotas

**Section sources**
- [RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)

### Webhook Processing Failures
- Symptoms: webhook ignored, security filter rejection
- Steps:
  - Validate webhook signature and credentials
  - Confirm URL and secret configuration
  - Check inbound routing and firewall rules
- Commands:
  - Inspect webhook controller and message processing logs
  - Verify Evolution API connectivity

**Section sources**
- [EvolutionWebhookSecurityFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java)
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [MessageProcessingService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java)

### Client-Side Issues
- Invalid requests: ensure request body conforms to API schema
- Missing authentication tokens: include Authorization: Bearer <token>
- Rate limit violations: implement client-side backoff and retries

**Section sources**
- [ApiErrorCode.java:1-18](file://api-gateway/src/main/java/com/smarttijara/exception/ApiErrorCode.java#L1-L18)

### Escalation Procedures
- For unhandled exceptions: consult GlobalExceptionHandler mapping and ApiErrorCode semantics
- For Evolution API integration issues: review EvolutionApiException and upstream status
- For persistent circuit breaker OPEN states: increase timeouts, scale AI service, or adjust breaker thresholds

**Section sources**
- [GlobalExceptionHandler.java:105-134](file://api-gateway/src/main/java/com/smarttijara/exception/GlobalExceptionHandler.java#L105-L134)
- [EvolutionApiException.java](file://api-gateway/src/main/java/com/smarttijara/exception/EvolutionApiException.java)

## Conclusion
By aligning error handling, authentication, rate limiting, and webhook security with the ApiErrorCode enumeration and exception hierarchy, SmartTijara provides a robust framework for diagnosing and resolving common issues. Use the provided workflows, diagnostic commands, and configuration fixes to quickly restore service stability and improve resilience.