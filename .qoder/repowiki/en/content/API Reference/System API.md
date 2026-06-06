# System API

<cite>
**Referenced Files in This Document**
- [HealthController.java](file://api-gateway/src/main/java/com/smarttijara/web/HealthController.java)
- [ApiErrorCode.java](file://api-gateway/src/main/java/com/smarttijara/exception/ApiErrorCode.java)
- [ApiProblemFactory.java](file://api-gateway/src/main/java/com/smarttijara/exception/ApiProblemFactory.java)
- [ApiProblemResponseWriter.java](file://api-gateway/src/main/java/com/smarttijara/security/ApiProblemResponseWriter.java)
- [GlobalExceptionHandler.java](file://api-gateway/src/main/java/com/smarttijara/exception/GlobalExceptionHandler.java)
- [RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)
- [RateLimitProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/RateLimitProperties.java)
- [AsyncExecutorHealthIndicator.java](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java)
- [SmsNotificationService.java](file://api-gateway/src/main/java/com/smarttijara/notification/SmsNotificationService.java)
- [InternalConversationController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/InternalConversationController.java)
- [SecurityConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java)
- [TenantCorsConfigurationSource.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantCorsConfigurationSource.java)
- [PropertyBackedTenantCorsRepository.java](file://api-gateway/src/main/java/com/smarttijara/security/PropertyBackedTenantCorsRepository.java)
- [application.yml](file://api-gateway/src/main/resources/application.yml)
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
This document provides API documentation for system-level endpoints and utilities in the SmartTijara API Gateway. It focuses on:
- Health check endpoint for service monitoring and diagnostics
- Standardized error handling via ApiErrorCode and ApiProblemFactory
- Notification endpoints for SMS services and system alerting
- Rate limiting enforcement and configuration
- Administrative and internal endpoints for escalation and monitoring
- Client integration patterns for health monitoring, error handling, and system workflows

## Project Structure
The API Gateway module exposes system-level endpoints and utilities under the Java package com.smarttijara. Key areas include:
- Health and diagnostics: HealthController
- Error handling: ApiErrorCode, ApiProblemFactory, ApiProblemResponseWriter, GlobalExceptionHandler
- Rate limiting: RateLimitFilter, RateLimitProperties
- Notifications: SmsNotificationService, escalation notifications in InternalConversationController
- Security and CORS: SecurityConfig, TenantCorsConfigurationSource, PropertyBackedTenantCorsRepository
- Configuration: application.yml

```mermaid
graph TB
subgraph "System API"
HC["HealthController"]
RL["RateLimitFilter"]
EH["GlobalExceptionHandler"]
APF["ApiProblemFactory"]
APRW["ApiProblemResponseWriter"]
SMS["SmsNotificationService"]
IC["InternalConversationController"]
ASI["AsyncExecutorHealthIndicator"]
end
subgraph "Security & Config"
SC["SecurityConfig"]
TCCS["TenantCorsConfigurationSource"]
PBTCR["PropertyBackedTenantCorsRepository"]
RLP["RateLimitProperties"]
AYML["application.yml"]
end
HC --> ASI
RL --> RLP
EH --> APF
APF --> APRW
IC --> SMS
SC --> TCCS
SC --> PBTCR
SC --> RL
AYML --> RLP
```

**Diagram sources**
- [HealthController.java](file://api-gateway/src/main/java/com/smarttijara/web/HealthController.java)
- [RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)
- [GlobalExceptionHandler.java](file://api-gateway/src/main/java/com/smarttijara/exception/GlobalExceptionHandler.java)
- [ApiProblemFactory.java](file://api-gateway/src/main/java/com/smarttijara/exception/ApiProblemFactory.java)
- [ApiProblemResponseWriter.java](file://api-gateway/src/main/java/com/smarttijara/security/ApiProblemResponseWriter.java)
- [SmsNotificationService.java](file://api-gateway/src/main/java/com/smarttijara/notification/SmsNotificationService.java)
- [InternalConversationController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/InternalConversationController.java)
- [AsyncExecutorHealthIndicator.java](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java)
- [SecurityConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java)
- [TenantCorsConfigurationSource.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantCorsConfigurationSource.java)
- [PropertyBackedTenantCorsRepository.java](file://api-gateway/src/main/java/com/smarttijara/security/PropertyBackedTenantCorsRepository.java)
- [RateLimitProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/RateLimitProperties.java)
- [application.yml](file://api-gateway/src/main/resources/application.yml)

**Section sources**
- [HealthController.java](file://api-gateway/src/main/java/com/smarttijara/web/HealthController.java)
- [RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)
- [GlobalExceptionHandler.java](file://api-gateway/src/main/java/com/smarttijara/exception/GlobalExceptionHandler.java)
- [ApiProblemFactory.java](file://api-gateway/src/main/java/com/smarttijara/exception/ApiProblemFactory.java)
- [ApiProblemResponseWriter.java](file://api-gateway/src/main/java/com/smarttijara/security/ApiProblemResponseWriter.java)
- [SmsNotificationService.java](file://api-gateway/src/main/java/com/smarttijara/notification/SmsNotificationService.java)
- [InternalConversationController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/InternalConversationController.java)
- [AsyncExecutorHealthIndicator.java](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java)
- [SecurityConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java)
- [TenantCorsConfigurationSource.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantCorsConfigurationSource.java)
- [PropertyBackedTenantCorsRepository.java](file://api-gateway/src/main/java/com/smarttijara/security/PropertyBackedTenantCorsRepository.java)
- [RateLimitProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/RateLimitProperties.java)
- [application.yml](file://api-gateway/src/main/resources/application.yml)

## Core Components
- HealthController: Provides system health status and metrics for monitoring and diagnostics.
- ApiErrorCode: Enumerates standardized error codes for consistent error responses.
- ApiProblemFactory and ApiProblemResponseWriter: Build and emit RFC 7807-style Problem Details responses.
- GlobalExceptionHandler: Maps exceptions to standardized error responses with appropriate HTTP status and codes.
- RateLimitFilter and RateLimitProperties: Enforce per-seller hourly rate limits with Redis-backed counters and expose X-RateLimit headers.
- SmsNotificationService and InternalConversationController: Handle fallback SMS notifications and escalation alerts.
- AsyncExecutorHealthIndicator: Reports health of async executors used for webhook processing and escalation notifications.
- SecurityConfig, TenantCorsConfigurationSource, PropertyBackedTenantCorsRepository: Define security posture, CSRF exemptions, and CORS policies.

**Section sources**
- [HealthController.java](file://api-gateway/src/main/java/com/smarttijara/web/HealthController.java)
- [ApiErrorCode.java](file://api-gateway/src/main/java/com/smarttijara/exception/ApiErrorCode.java)
- [ApiProblemFactory.java](file://api-gateway/src/main/java/com/smarttijara/exception/ApiProblemFactory.java)
- [ApiProblemResponseWriter.java](file://api-gateway/src/main/java/com/smarttijara/security/ApiProblemResponseWriter.java)
- [GlobalExceptionHandler.java](file://api-gateway/src/main/java/com/smarttijara/exception/GlobalExceptionHandler.java)
- [RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)
- [RateLimitProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/RateLimitProperties.java)
- [SmsNotificationService.java](file://api-gateway/src/main/java/com/smarttijara/notification/SmsNotificationService.java)
- [InternalConversationController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/InternalConversationController.java)
- [AsyncExecutorHealthIndicator.java](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java)
- [SecurityConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java)
- [TenantCorsConfigurationSource.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantCorsConfigurationSource.java)
- [PropertyBackedTenantCorsRepository.java](file://api-gateway/src/main/java/com/smarttijara/security/PropertyBackedTenantCorsRepository.java)

## Architecture Overview
The system integrates health monitoring, standardized error responses, rate limiting, and notification pathways. Security is enforced via Spring Security configuration with CSRF exemptions for webhook routes and strict header-based tenant identification.

```mermaid
sequenceDiagram
participant Client as "Client"
participant Sec as "SecurityConfig"
participant RL as "RateLimitFilter"
participant Ctrl as "Controllers"
participant Ex as "GlobalExceptionHandler"
participant Resp as "ApiProblemResponseWriter"
Client->>Sec : "HTTP request"
Sec->>RL : "Apply rate limit filter"
RL-->>Sec : "Add X-RateLimit-* headers or reject"
Sec->>Ctrl : "Dispatch request"
Ctrl-->>Client : "Success response"
Ctrl-->>Ex : "Exception thrown"
Ex->>Resp : "Build Problem Details"
Resp-->>Client : "RFC 7807 error response"
```

**Diagram sources**
- [SecurityConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java)
- [RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)
- [GlobalExceptionHandler.java](file://api-gateway/src/main/java/com/smarttijara/exception/GlobalExceptionHandler.java)
- [ApiProblemResponseWriter.java](file://api-gateway/src/main/java/com/smarttijara/security/ApiProblemResponseWriter.java)

## Detailed Component Analysis

### Health Endpoint
- Path: /health
- Method: GET
- Purpose: Provide health status and async executor metrics for monitoring and diagnostics.
- Response: JSON object containing overall status and executor details (queue usage, capacity, and health state).
- Example response keys:
  - status: Overall health status (e.g., UP, DEGRADED, DOWN)
  - details: Executor-specific details (e.g., webhookExecutor, aiCallExecutor, escalationNotificationExecutor)
- Notes:
  - Health status is derived from executor queue utilization thresholds.
  - Useful for Prometheus scraping and Kubernetes readiness/liveness probes.

```mermaid
sequenceDiagram
participant Client as "Monitoring Tool"
participant HC as "HealthController"
participant ASI as "AsyncExecutorHealthIndicator"
Client->>HC : "GET /health"
HC->>ASI : "Collect executor health"
ASI-->>HC : "Aggregate health details"
HC-->>Client : "{status, details}"
```

**Diagram sources**
- [HealthController.java](file://api-gateway/src/main/java/com/smarttijara/web/HealthController.java)
- [AsyncExecutorHealthIndicator.java](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java)

**Section sources**
- [HealthController.java](file://api-gateway/src/main/java/com/smarttijara/web/HealthController.java)
- [AsyncExecutorHealthIndicator.java](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java)

### Error Handling Standards
- ApiErrorCode: Enumerates standardized error codes (e.g., ACCESS_DENIED, AUTH_BAD_CREDENTIALS, INTERNAL_ERROR, RATE_LIMIT_EXCEEDED).
- ApiProblemFactory: Builds Problem Details with fields:
  - title: HTTP reason phrase
  - status: HTTP status code
  - detail: Human-readable message
  - code: ApiErrorCode value
  - timestamp: ISO instant
  - path: Request URI
  - requestId: Correlation ID
  - violations: Validation errors (for validation failures)
- ApiProblemResponseWriter: Writes RFC 7807 responses with proper headers and UTF-8 encoding.
- GlobalExceptionHandler: Maps exceptions to standardized responses with appropriate HTTP status and codes.

```mermaid
flowchart TD
Start(["Exception Thrown"]) --> Type{"Exception Type"}
Type --> |Validation| Valid["Create validation Problem Details<br/>with violations"]
Type --> |Auth/Registration| AuthErr["Map to AUTH_* or REGISTRATION_FAILED"]
Type --> |Illegal Argument| ValErr["Map to VALIDATION_ERROR"]
Type --> |Evolution API| EvoErr["Map to INTERNAL_ERROR or status code"]
Type --> |Other| IntErr["Map to INTERNAL_ERROR"]
Valid --> Write["ApiProblemResponseWriter writes response"]
AuthErr --> Write
ValErr --> Write
EvoErr --> Write
IntErr --> Write
Write --> End(["Response Sent"])
```

**Diagram sources**
- [GlobalExceptionHandler.java](file://api-gateway/src/main/java/com/smarttijara/exception/GlobalExceptionHandler.java)
- [ApiProblemFactory.java](file://api-gateway/src/main/java/com/smarttijara/exception/ApiProblemFactory.java)
- [ApiProblemResponseWriter.java](file://api-gateway/src/main/java/com/smarttijara/security/ApiProblemResponseWriter.java)

**Section sources**
- [ApiErrorCode.java](file://api-gateway/src/main/java/com/smarttijara/exception/ApiErrorCode.java)
- [ApiProblemFactory.java](file://api-gateway/src/main/java/com/smarttijara/exception/ApiProblemFactory.java)
- [ApiProblemResponseWriter.java](file://api-gateway/src/main/java/com/smarttijara/security/ApiProblemResponseWriter.java)
- [GlobalExceptionHandler.java](file://api-gateway/src/main/java/com/smarttijara/exception/GlobalExceptionHandler.java)

### Rate Limiting
- Enforced by RateLimitFilter for authenticated sellers.
- Per-hour counters stored in Redis with TTL aligned to hourly buckets.
- Headers returned:
  - X-RateLimit-Plan: Current plan (e.g., PRO)
  - X-RateLimit-Limit: Maximum requests per hour for the plan
  - X-RateLimit-Remaining: Requests remaining in the current bucket
  - X-RateLimit-Reset: Seconds until next bucket reset
- Backend availability:
  - If plan resolution fails or Redis operations fail, responds with SERVICE_UNAVAILABLE and code RATE_LIMIT_BACKEND_UNAVAILABLE.

```mermaid
sequenceDiagram
participant Client as "Client"
participant RL as "RateLimitFilter"
participant SRP as "SellerPlanResolver"
participant Redis as "Redis"
participant Resp as "ApiProblemResponseWriter"
Client->>RL : "Authenticated request"
RL->>SRP : "Resolve seller plan"
alt Plan resolution fails
RL->>Resp : "Write SERVICE_UNAVAILABLE"
Resp-->>Client : "Problem Details"
else Plan resolved
RL->>Redis : "INCR counter with EXPIRE"
alt Redis operation fails
RL->>Resp : "Write SERVICE_UNAVAILABLE"
Resp-->>Client : "Problem Details"
else OK
RL-->>Client : "Set X-RateLimit-* headers"
end
end
```

**Diagram sources**
- [RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)
- [ApiProblemResponseWriter.java](file://api-gateway/src/main/java/com/smarttijara/security/ApiProblemResponseWriter.java)

**Section sources**
- [RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)
- [RateLimitProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/RateLimitProperties.java)

### Notifications and Alerting
- SMS Fallback:
  - SmsNotificationService dispatches fallback SMS asynchronously on a shared executor.
  - Validates presence of phone and message; logs warnings for missing payloads.
- Escalation Alerts:
  - InternalConversationController sends urgent WhatsApp alerts to sellers on a dedicated executor.
  - Sanitizes template values to avoid Markdown formatting issues.
  - Logs successes and failures for observability.

```mermaid
sequenceDiagram
participant IC as "InternalConversationController"
participant Exec as "escalationNotificationExecutor"
participant Ev as "EvolutionApiService"
participant Log as "Logger"
IC->>Exec : "runAsync(doNotifySellerBestEffort)"
Exec-->>IC : "Completes or exceptionally"
IC->>Ev : "sendTextMessage(phone, alert)"
Ev-->>IC : "Result"
IC->>Log : "Info on success / Error on failure"
```

**Diagram sources**
- [InternalConversationController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/InternalConversationController.java)
- [SmsNotificationService.java](file://api-gateway/src/main/java/com/smarttijara/notification/SmsNotificationService.java)

**Section sources**
- [SmsNotificationService.java](file://api-gateway/src/main/java/com/smarttijara/notification/SmsNotificationService.java)
- [InternalConversationController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/InternalConversationController.java)

### Security and CORS
- CSRF exemptions:
  - Routes /api/chat/webhook/** and /api/internal/** are exempt from CSRF protection.
- CORS:
  - Tenant-specific origins configured via property-backed repository.
  - TenantCorsConfigurationSource caches and applies per-origin configuration.
  - Misconfiguration detection logs warnings or errors depending on allowCredentials setting.

```mermaid
flowchart TD
Req["Incoming Request"] --> Match["Match against public routes / exemptions"]
Match --> |Exempt| Allow["Proceed without CSRF"]
Match --> |Not Exempt| CSRF["CSRF validation"]
CSRF --> ApplyCORS["Apply TenantCorsConfigurationSource"]
ApplyCORS --> Done["Proceed to controllers"]
```

**Diagram sources**
- [SecurityConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java)
- [TenantCorsConfigurationSource.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantCorsConfigurationSource.java)
- [PropertyBackedTenantCorsRepository.java](file://api-gateway/src/main/java/com/smarttijara/security/PropertyBackedTenantCorsRepository.java)

**Section sources**
- [SecurityConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java)
- [TenantCorsConfigurationSource.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantCorsConfigurationSource.java)
- [PropertyBackedTenantCorsRepository.java](file://api-gateway/src/main/java/com/smarttijara/security/PropertyBackedTenantCorsRepository.java)

## Dependency Analysis
- HealthController depends on AsyncExecutorHealthIndicator for executor metrics.
- RateLimitFilter depends on Redis, SellerPlanResolver, and ApiProblemResponseWriter.
- GlobalExceptionHandler depends on ApiProblemFactory and ApiProblemResponseWriter.
- SmsNotificationService and InternalConversationController depend on async executors and external services.
- SecurityConfig integrates RateLimitFilter, CSRF exemptions, and CORS configuration.

```mermaid
graph LR
HC["HealthController"] --> ASI["AsyncExecutorHealthIndicator"]
RL["RateLimitFilter"] --> RLP["RateLimitProperties"]
RL --> APRW["ApiProblemResponseWriter"]
EH["GlobalExceptionHandler"] --> APF["ApiProblemFactory"]
APF --> APRW
IC["InternalConversationController"] --> SMS["SmsNotificationService"]
SC["SecurityConfig"] --> RL
SC --> TCCS["TenantCorsConfigurationSource"]
PBTCR["PropertyBackedTenantCorsRepository"] --> TCCS
```

**Diagram sources**
- [HealthController.java](file://api-gateway/src/main/java/com/smarttijara/web/HealthController.java)
- [AsyncExecutorHealthIndicator.java](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java)
- [RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)
- [RateLimitProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/RateLimitProperties.java)
- [ApiProblemFactory.java](file://api-gateway/src/main/java/com/smarttijara/exception/ApiProblemFactory.java)
- [ApiProblemResponseWriter.java](file://api-gateway/src/main/java/com/smarttijara/security/ApiProblemResponseWriter.java)
- [GlobalExceptionHandler.java](file://api-gateway/src/main/java/com/smarttijara/exception/GlobalExceptionHandler.java)
- [InternalConversationController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/InternalConversationController.java)
- [SmsNotificationService.java](file://api-gateway/src/main/java/com/smarttijara/notification/SmsNotificationService.java)
- [SecurityConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java)
- [TenantCorsConfigurationSource.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantCorsConfigurationSource.java)
- [PropertyBackedTenantCorsRepository.java](file://api-gateway/src/main/java/com/smarttijara/security/PropertyBackedTenantCorsRepository.java)

**Section sources**
- [HealthController.java](file://api-gateway/src/main/java/com/smarttijara/web/HealthController.java)
- [AsyncExecutorHealthIndicator.java](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java)
- [RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)
- [RateLimitProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/RateLimitProperties.java)
- [ApiProblemFactory.java](file://api-gateway/src/main/java/com/smarttijara/exception/ApiProblemFactory.java)
- [ApiProblemResponseWriter.java](file://api-gateway/src/main/java/com/smarttijara/security/ApiProblemResponseWriter.java)
- [GlobalExceptionHandler.java](file://api-gateway/src/main/java/com/smarttijara/exception/GlobalExceptionHandler.java)
- [InternalConversationController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/InternalConversationController.java)
- [SmsNotificationService.java](file://api-gateway/src/main/java/com/smarttijara/notification/SmsNotificationService.java)
- [SecurityConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java)
- [TenantCorsConfigurationSource.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantCorsConfigurationSource.java)
- [PropertyBackedTenantCorsRepository.java](file://api-gateway/src/main/java/com/smarttijara/security/PropertyBackedTenantCorsRepository.java)

## Performance Considerations
- Async executors:
  - Dedicated escalationNotificationExecutor isolates alerting from webhook/AI processing to prevent head-of-line blocking.
  - Metrics registered via ExecutorServiceMetrics for observability.
- Rate limiting:
  - Hourly buckets and TTL reduce memory pressure; Redis scripting ensures atomic increments with expiry.
- Database connection pool:
  - HikariCP settings tuned for throughput and responsiveness in application.yml.

**Section sources**
- [AsyncExecutorHealthIndicator.java](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java)
- [RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)
- [application.yml](file://api-gateway/src/main/resources/application.yml)

## Troubleshooting Guide
- Health endpoint shows DOWN or DEGRADED:
  - Inspect executor queue utilization thresholds and capacity.
  - Verify async executors are initialized and not shut down.
- Rate limit exceeded:
  - Check X-RateLimit-* headers; confirm Redis connectivity and plan resolution.
  - Investigate SERVICE_UNAVAILABLE responses indicating backend unavailability.
- Error responses:
  - Validate ApiErrorCode and Problem Details fields; ensure ApiProblemResponseWriter is invoked by GlobalExceptionHandler.
- CORS issues:
  - Confirm static origins are configured and allowCredentials alignment; review logs for misconfiguration warnings.

**Section sources**
- [AsyncExecutorHealthIndicator.java](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java)
- [RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)
- [GlobalExceptionHandler.java](file://api-gateway/src/main/java/com/smarttijara/exception/GlobalExceptionHandler.java)
- [ApiProblemFactory.java](file://api-gateway/src/main/java/com/smarttijara/exception/ApiProblemFactory.java)
- [ApiProblemResponseWriter.java](file://api-gateway/src/main/java/com/smarttijara/security/ApiProblemResponseWriter.java)
- [PropertyBackedTenantCorsRepository.java](file://api-gateway/src/main/java/com/smarttijara/security/PropertyBackedTenantCorsRepository.java)

## Conclusion
The SmartTijara API Gateway provides robust system-level capabilities:
- Health monitoring with executor insights
- Consistent error handling via standardized Problem Details
- Flexible rate limiting with clear headers and fallbacks
- Notification pathways for SMS and escalation alerts
- Secure routing with configurable CORS and CSRF exemptions

These components enable reliable integration, observability, and maintainability across client applications and monitoring systems.

## Appendices

### API Endpoints Summary
- GET /health
  - Purpose: Health status and executor metrics
  - Response: JSON with status and details
- POST /api/internal/notify-seller (internal)
  - Purpose: Send escalation alert to seller
  - Response: Asynchronous completion; logs success/failure

**Section sources**
- [HealthController.java](file://api-gateway/src/main/java/com/smarttijara/web/HealthController.java)
- [InternalConversationController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/InternalConversationController.java)

### Example Responses
- Health status:
  - status: "UP" | "DEGRADED" | "DOWN"
  - details: Executor-specific metrics
- Problem Details (error):
  - title, status, detail, code, timestamp, path, requestId, violations (optional)
- Rate limit headers:
  - X-RateLimit-Plan, X-RateLimit-Limit, X-RateLimit-Remaining, X-RateLimit-Reset

**Section sources**
- [ApiProblemFactory.java](file://api-gateway/src/main/java/com/smarttijara/exception/ApiProblemFactory.java)
- [ApiProblemResponseWriter.java](file://api-gateway/src/main/java/com/smarttijara/security/ApiProblemResponseWriter.java)
- [RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)

### Client Implementation Examples
- Health monitoring:
  - Poll /health periodically; parse status and executor details for alerting.
- Error handling:
  - Parse Problem Details; use code and status to route to appropriate handlers.
- Rate limiting:
  - Respect X-RateLimit-* headers; implement backoff on exceeding remaining.
- Notifications:
  - For SMS fallback, ensure phone and message are present before invoking service.

**Section sources**
- [HealthController.java](file://api-gateway/src/main/java/com/smarttijara/web/HealthController.java)
- [ApiProblemFactory.java](file://api-gateway/src/main/java/com/smarttijara/exception/ApiProblemFactory.java)
- [RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)
- [SmsNotificationService.java](file://api-gateway/src/main/java/com/smarttijara/notification/SmsNotificationService.java)