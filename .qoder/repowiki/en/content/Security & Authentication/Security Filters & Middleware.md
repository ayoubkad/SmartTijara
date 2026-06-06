# Security Filters & Middleware

<cite>
**Referenced Files in This Document**
- [JwtAuthFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java)
- [CsrfCookieFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/CsrfCookieFilter.java)
- [RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)
- [RequestLoggingFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RequestLoggingFilter.java)
- [TenantContextEnrichmentFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantContextEnrichmentFilter.java)
- [SecurityConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java)
- [GatewaySecurityProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/GatewaySecurityProperties.java)
- [PublicRouteMatcher.java](file://api-gateway/src/main/java/com/smarttijara/security/PublicRouteMatcher.java)
- [ApiProblemResponseWriter.java](file://api-gateway/src/main/java/com/smarttijara/security/ApiProblemResponseWriter.java)
- [JwtUtils.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtUtils.java)
- [AuthenticatedSeller.java](file://api-gateway/src/main/java/com/smarttijara/security/AuthenticatedSeller.java)
- [SpaCsrfTokenRequestHandler.java](file://api-gateway/src/main/java/com/smarttijara/security/SpaCsrfTokenRequestHandler.java)
- [OriginNormalizer.java](file://api-gateway/src/main/java/com/smarttijara/security/OriginNormalizer.java)
- [PropertyBackedTenantCorsRepository.java](file://api-gateway/src/main/java/com/smarttijara/security/PropertyBackedTenantCorsRepository.java)
- [TenantCorsConfigurationSource.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantCorsConfigurationSource.java)
- [TenantCorsRepository.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantCorsRepository.java)
- [EvolutionWebhookSecurityFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java)
- [OnboardingStatusFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/OnboardingStatusFilter.java)
- [GatewayAuthenticationEntryPoint.java](file://api-gateway/src/main/java/com/smarttijara/security/GatewayAuthenticationEntryPoint.java)
- [GatewayAccessDeniedHandler.java](file://api-gateway/src/main/java/com/smarttijara/security/GatewayAccessDeniedHandler.java)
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
This document explains the security filters and middleware that protect the API Gateway. It focuses on JWT authentication, CSRF protection, rate limiting, request logging, and tenant context enrichment. It also covers filter ordering, execution flow, Spring Security integration, configuration patterns, error handling, and security countermeasures. The goal is to help developers understand how these filters work together to enforce authentication, authorization, and tenant isolation, while remaining efficient and debuggable.

## Project Structure
Security-related components live under the api-gateway module in the security package. They integrate with Spring Security’s filter chain and rely on shared utilities and configuration classes.

```mermaid
graph TB
subgraph "API Gateway Security Package"
JAF["JwtAuthFilter"]
CSF["CsrfCookieFilter"]
RLF["RateLimitFilter"]
RLFY["RequestLoggingFilter"]
TCEF["TenantContextEnrichmentFilter"]
PUB["PublicRouteMatcher"]
APW["ApiProblemResponseWriter"]
JWTU["JwtUtils"]
ASP["AuthenticatedSeller"]
CSP["SpaCsrfTokenRequestHandler"]
ORI["OriginNormalizer"]
PBTCR["PropertyBackedTenantCorsRepository"]
TCCS["TenantCorsConfigurationSource"]
TCR["TenantCorsRepository"]
EWSF["EvolutionWebhookSecurityFilter"]
OSF["OnboardingStatusFilter"]
GAEP["GatewayAuthenticationEntryPoint"]
GADH["GatewayAccessDeniedHandler"]
end
```

**Diagram sources**
- [JwtAuthFilter.java:28-180](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L28-L180)
- [CsrfCookieFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/CsrfCookieFilter.java)
- [RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)
- [RequestLoggingFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RequestLoggingFilter.java)
- [TenantContextEnrichmentFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantContextEnrichmentFilter.java)
- [PublicRouteMatcher.java](file://api-gateway/src/main/java/com/smarttijara/security/PublicRouteMatcher.java)
- [ApiProblemResponseWriter.java](file://api-gateway/src/main/java/com/smarttijara/security/ApiProblemResponseWriter.java)
- [JwtUtils.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtUtils.java)
- [AuthenticatedSeller.java](file://api-gateway/src/main/java/com/smarttijara/security/AuthenticatedSeller.java)
- [SpaCsrfTokenRequestHandler.java](file://api-gateway/src/main/java/com/smarttijara/security/SpaCsrfTokenRequestHandler.java)
- [OriginNormalizer.java](file://api-gateway/src/main/java/com/smarttijara/security/OriginNormalizer.java)
- [PropertyBackedTenantCorsRepository.java](file://api-gateway/src/main/java/com/smarttijara/security/PropertyBackedTenantCorsRepository.java)
- [TenantCorsConfigurationSource.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantCorsConfigurationSource.java)
- [TenantCorsRepository.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantCorsRepository.java)
- [EvolutionWebhookSecurityFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java)
- [OnboardingStatusFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/OnboardingStatusFilter.java)
- [GatewayAuthenticationEntryPoint.java](file://api-gateway/src/main/java/com/smarttijara/security/GatewayAuthenticationEntryPoint.java)
- [GatewayAccessDeniedHandler.java](file://api-gateway/src/main/java/com/smarttijara/security/GatewayAccessDeniedHandler.java)

**Section sources**
- [JwtAuthFilter.java:28-180](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L28-L180)
- [SecurityConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java)

## Core Components
- JwtAuthFilter: Extracts and validates Bearer tokens, enforces tenant header alignment, and populates the Spring Security context.
- CsrfCookieFilter: Ensures CSRF cookies are set for state-changing requests and validates tokens for SPA scenarios.
- RateLimitFilter: Applies per-client rate limits to mitigate abuse.
- RequestLoggingFilter: Logs request metadata for observability and auditability.
- TenantContextEnrichmentFilter: Enriches tenant context from validated headers for downstream services.
- Supporting utilities: PublicRouteMatcher, ApiProblemResponseWriter, JwtUtils, AuthenticatedSeller, and CORS/CSRF helpers.

**Section sources**
- [JwtAuthFilter.java:28-180](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L28-L180)
- [CsrfCookieFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/CsrfCookieFilter.java)
- [RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)
- [RequestLoggingFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RequestLoggingFilter.java)
- [TenantContextEnrichmentFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantContextEnrichmentFilter.java)
- [PublicRouteMatcher.java](file://api-gateway/src/main/java/com/smarttijara/security/PublicRouteMatcher.java)
- [ApiProblemResponseWriter.java](file://api-gateway/src/main/java/com/smarttijara/security/ApiProblemResponseWriter.java)
- [JwtUtils.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtUtils.java)
- [AuthenticatedSeller.java](file://api-gateway/src/main/java/com/smarttijara/security/AuthenticatedSeller.java)

## Architecture Overview
The security middleware sits in front of application endpoints and integrates with Spring Security. Filters handle cross-cutting concerns like authentication, CSRF, rate limiting, logging, and tenant context enrichment. They coordinate with configuration and utilities to maintain consistent behavior across routes.

```mermaid
graph TB
Client["Client"]
SEC["Spring Security Filter Chain"]
JAF["JwtAuthFilter"]
CSF["CsrfCookieFilter"]
RLF["RateLimitFilter"]
RLFY["RequestLoggingFilter"]
TCEF["TenantContextEnrichmentFilter"]
APP["Application Controllers"]
Client --> SEC
SEC --> JAF
JAF --> CSF
CSF --> RLF
RLF --> RLFY
RLFY --> TCEF
TCEF --> APP
```

**Diagram sources**
- [JwtAuthFilter.java:28-180](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L28-L180)
- [CsrfCookieFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/CsrfCookieFilter.java)
- [RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)
- [RequestLoggingFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RequestLoggingFilter.java)
- [TenantContextEnrichmentFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantContextEnrichmentFilter.java)
- [SecurityConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java)

## Detailed Component Analysis

### JwtAuthFilter
Responsibilities:
- Extracts Authorization header or fallback token parameter for a specific SSE endpoint.
- Validates Bearer scheme and token presence.
- Decodes JWT via JwtUtils to obtain AuthenticatedSeller.
- Verifies tenant headers against the decoded seller identity.
- Populates Spring Security context with authorities derived from roles.
- Writes structured errors via ApiProblemResponseWriter on failure.

Execution flow:
1. Skip filtering for async/error dispatchers, special webhook paths, and public routes.
2. Extract token from header or query parameter.
3. Validate scheme and non-empty token.
4. Decode JWT and check tenant header alignment.
5. Build authentication token and set SecurityContext.
6. Continue filter chain or return error.

```mermaid
sequenceDiagram
participant C as "Client"
participant F as "JwtAuthFilter"
participant U as "JwtUtils"
participant W as "ApiProblemResponseWriter"
C->>F : "HTTP Request"
F->>F : "shouldNotFilter()"
alt "Skip"
F-->>C : "Continue filter chain"
else "Process"
F->>F : "Extract token from header or parameter"
F->>F : "Validate Bearer scheme and presence"
F->>U : "decode(token)"
U-->>F : "AuthenticatedSeller"
F->>F : "Check tenant header mismatch"
alt "Mismatch"
F->>W : "Write UNAUTHORIZED/FORBIDDEN"
F-->>C : "Error response"
else "Match"
F->>F : "Build AuthenticationToken and set SecurityContext"
F-->>C : "Continue filter chain"
end
end
```

**Diagram sources**
- [JwtAuthFilter.java:59-143](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L59-L143)
- [JwtUtils.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtUtils.java)
- [ApiProblemResponseWriter.java](file://api-gateway/src/main/java/com/smarttijara/security/ApiProblemResponseWriter.java)
- [AuthenticatedSeller.java](file://api-gateway/src/main/java/com/smarttijara/security/AuthenticatedSeller.java)

Key implementation notes:
- Token extraction supports both Authorization header and a dedicated query parameter for a specific streaming endpoint.
- Tenant verification compares configured tenant and seller header names against the decoded seller identity.
- Authorities are normalized to ROLE_* format before being attached to the authentication object.
- Metrics counters track invalid tokens and tenant mismatches.

**Section sources**
- [JwtAuthFilter.java:28-180](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L28-L180)
- [JwtUtils.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtUtils.java)
- [AuthenticatedSeller.java](file://api-gateway/src/main/java/com/smarttijara/security/AuthenticatedSeller.java)
- [ApiProblemResponseWriter.java](file://api-gateway/src/main/java/com/smarttijara/security/ApiProblemResponseWriter.java)
- [PublicRouteMatcher.java](file://api-gateway/src/main/java/com/smarttijara/security/PublicRouteMatcher.java)

### CsrfCookieFilter
Responsibilities:
- Ensures CSRF cookie is present for state-changing requests.
- Integrates with SpaCsrfTokenRequestHandler to serve CSRF tokens compatible with SPA clients.
- Normalizes origin for cross-origin safety checks.

```mermaid
flowchart TD
Start(["Request Received"]) --> Method["Is State-Changing Method?"]
Method --> |No| Continue["Continue Filter Chain"]
Method --> |Yes| CookiePresent["CSRF Cookie Present?"]
CookiePresent --> |Yes| Continue
CookiePresent --> |No| SetCookie["Set CSRF Cookie"]
SetCookie --> Continue
```

**Diagram sources**
- [CsrfCookieFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/CsrfCookieFilter.java)
- [SpaCsrfTokenRequestHandler.java](file://api-gateway/src/main/java/com/smarttijara/security/SpaCsrfTokenRequestHandler.java)
- [OriginNormalizer.java](file://api-gateway/src/main/java/com/smarttijara/security/OriginNormalizer.java)

**Section sources**
- [CsrfCookieFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/CsrfCookieFilter.java)
- [SpaCsrfTokenRequestHandler.java](file://api-gateway/src/main/java/com/smarttijara/security/SpaCsrfTokenRequestHandler.java)
- [OriginNormalizer.java](file://api-gateway/src/main/java/com/smarttijara/security/OriginNormalizer.java)

### RateLimitFilter
Responsibilities:
- Enforces per-client rate limits to prevent abuse.
- Integrates with configuration properties for limit thresholds and time windows.

```mermaid
flowchart TD
Start(["Request Received"]) --> Check["Check Rate Limit"]
Check --> Allowed{"Within Limits?"}
Allowed --> |Yes| Continue["Continue Filter Chain"]
Allowed --> |No| Reject["Return Too Many Requests"]
Reject --> End(["End"])
Continue --> End
```

**Diagram sources**
- [RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)
- [GatewaySecurityProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/GatewaySecurityProperties.java)

**Section sources**
- [RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)
- [GatewaySecurityProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/GatewaySecurityProperties.java)

### RequestLoggingFilter
Responsibilities:
- Logs request metadata for observability and incident investigation.
- Supports sanitization of sensitive fields in logs.

```mermaid
flowchart TD
Start(["Request Received"]) --> Log["Log Request Metadata"]
Log --> Continue["Continue Filter Chain"]
```

**Diagram sources**
- [RequestLoggingFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RequestLoggingFilter.java)
- [ApiProblemResponseWriter.java](file://api-gateway/src/main/java/com/smarttijara/security/ApiProblemResponseWriter.java)

**Section sources**
- [RequestLoggingFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RequestLoggingFilter.java)
- [ApiProblemResponseWriter.java](file://api-gateway/src/main/java/com/smarttijara/security/ApiProblemResponseWriter.java)

### TenantContextEnrichmentFilter
Responsibilities:
- Reads validated tenant identifiers from headers and enriches downstream services’ context.
- Works in tandem with JwtAuthFilter’s tenant verification to ensure isolation.

```mermaid
flowchart TD
Start(["Request Received"]) --> Read["Read Tenant Headers"]
Read --> Enrich["Enrich Tenant Context"]
Enrich --> Continue["Continue Filter Chain"]
```

**Diagram sources**
- [TenantContextEnrichmentFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantContextEnrichmentFilter.java)
- [GatewaySecurityProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/GatewaySecurityProperties.java)

**Section sources**
- [TenantContextEnrichmentFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantContextEnrichmentFilter.java)
- [GatewaySecurityProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/GatewaySecurityProperties.java)

### Supporting Utilities and CORS/CSRF Helpers
- PublicRouteMatcher: Determines whether a route should bypass authentication.
- ApiProblemResponseWriter: Produces standardized error responses.
- JwtUtils: Decodes JWTs and extracts claims.
- AuthenticatedSeller: Represents the authenticated principal.
- SpaCsrfTokenRequestHandler: Supplies CSRF tokens for SPA.
- OriginNormalizer: Normalizes origins for cross-origin checks.
- PropertyBackedTenantCorsRepository, TenantCorsConfigurationSource, TenantCorsRepository: Manage tenant-aware CORS policies.

**Section sources**
- [PublicRouteMatcher.java](file://api-gateway/src/main/java/com/smarttijara/security/PublicRouteMatcher.java)
- [ApiProblemResponseWriter.java](file://api-gateway/src/main/java/com/smarttijara/security/ApiProblemResponseWriter.java)
- [JwtUtils.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtUtils.java)
- [AuthenticatedSeller.java](file://api-gateway/src/main/java/com/smarttijara/security/AuthenticatedSeller.java)
- [SpaCsrfTokenRequestHandler.java](file://api-gateway/src/main/java/com/smarttijara/security/SpaCsrfTokenRequestHandler.java)
- [OriginNormalizer.java](file://api-gateway/src/main/java/com/smarttijara/security/OriginNormalizer.java)
- [PropertyBackedTenantCorsRepository.java](file://api-gateway/src/main/java/com/smarttijara/security/PropertyBackedTenantCorsRepository.java)
- [TenantCorsConfigurationSource.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantCorsConfigurationSource.java)
- [TenantCorsRepository.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantCorsRepository.java)

## Dependency Analysis
The filters depend on configuration, utilities, and Spring Security infrastructure. JwtAuthFilter depends on JwtUtils, PublicRouteMatcher, ApiProblemResponseWriter, and GatewaySecurityProperties. CsrfCookieFilter integrates with SpaCsrfTokenRequestHandler and OriginNormalizer. TenantContextEnrichmentFilter relies on GatewaySecurityProperties for header names. CORS and CSRF helpers support tenant-aware policies.

```mermaid
graph TB
JAF["JwtAuthFilter"] --> JWTU["JwtUtils"]
JAF --> PUB["PublicRouteMatcher"]
JAF --> APW["ApiProblemResponseWriter"]
JAF --> ASP["AuthenticatedSeller"]
JAF --> ASPC["GatewaySecurityProperties"]
CSF["CsrfCookieFilter"] --> CSP["SpaCsrfTokenRequestHandler"]
CSF --> ORI["OriginNormalizer"]
TCEF["TenantContextEnrichmentFilter"] --> ASPC
PBTCR["PropertyBackedTenantCorsRepository"] --> TCCS["TenantCorsConfigurationSource"]
PBTCR --> TCR["TenantCorsRepository"]
```

**Diagram sources**
- [JwtAuthFilter.java:42-57](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L42-L57)
- [CsrfCookieFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/CsrfCookieFilter.java)
- [TenantContextEnrichmentFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantContextEnrichmentFilter.java)
- [SpaCsrfTokenRequestHandler.java](file://api-gateway/src/main/java/com/smarttijara/security/SpaCsrfTokenRequestHandler.java)
- [OriginNormalizer.java](file://api-gateway/src/main/java/com/smarttijara/security/OriginNormalizer.java)
- [PropertyBackedTenantCorsRepository.java](file://api-gateway/src/main/java/com/smarttijara/security/PropertyBackedTenantCorsRepository.java)
- [TenantCorsConfigurationSource.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantCorsConfigurationSource.java)
- [TenantCorsRepository.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantCorsRepository.java)

**Section sources**
- [JwtAuthFilter.java:42-57](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L42-L57)
- [CsrfCookieFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/CsrfCookieFilter.java)
- [TenantContextEnrichmentFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantContextEnrichmentFilter.java)
- [SpaCsrfTokenRequestHandler.java](file://api-gateway/src/main/java/com/smarttijara/security/SpaCsrfTokenRequestHandler.java)
- [OriginNormalizer.java](file://api-gateway/src/main/java/com/smarttijara/security/OriginNormalizer.java)
- [PropertyBackedTenantCorsRepository.java](file://api-gateway/src/main/java/com/smarttijara/security/PropertyBackedTenantCorsRepository.java)
- [TenantCorsConfigurationSource.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantCorsConfigurationSource.java)
- [TenantCorsRepository.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantCorsRepository.java)

## Performance Considerations
- Minimize allocations: JwtAuthFilter avoids streams for header checks and uses simple comparisons to reduce overhead.
- Short-circuit evaluation: PublicRouteMatcher and early returns in JwtAuthFilter skip unnecessary work.
- Lightweight metrics: Counters for invalid tokens and tenant mismatches are lightweight and scoped to failures.
- Avoid redundant decoding: JwtAuthFilter skips filtering for async/error dispatchers and known public routes.
- Logging cost: RequestLoggingFilter should sanitize sensitive fields to avoid expensive log processing.

[No sources needed since this section provides general guidance]

## Troubleshooting Guide
Common issues and remedies:
- Authentication failures:
  - Verify Authorization header uses Bearer scheme and is not empty.
  - Ensure tenant headers match the JWT-specified seller identity.
  - Check that JwtUtils decoding succeeds and roles are properly formatted.
- CSRF errors:
  - Confirm CSRF cookie is present for state-changing requests.
  - Validate origin normalization and SPA token handler compatibility.
- Rate limiting:
  - Review GatewaySecurityProperties thresholds and time windows.
  - Monitor rate limit violations via logs and metrics.
- Logging:
  - Enable request logging and sanitize sensitive fields.
  - Use structured logs to correlate requests with security events.
- Tenant context:
  - Confirm tenant headers are set consistently across requests.
  - Validate TenantContextEnrichmentFilter reads the correct header names.

**Section sources**
- [JwtAuthFilter.java:89-142](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L89-L142)
- [ApiProblemResponseWriter.java](file://api-gateway/src/main/java/com/smarttijara/security/ApiProblemResponseWriter.java)
- [CsrfCookieFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/CsrfCookieFilter.java)
- [SpaCsrfTokenRequestHandler.java](file://api-gateway/src/main/java/com/smarttijara/security/SpaCsrfTokenRequestHandler.java)
- [RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)
- [RequestLoggingFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RequestLoggingFilter.java)
- [TenantContextEnrichmentFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantContextEnrichmentFilter.java)

## Conclusion
The security filters form a layered defense around the API Gateway. JwtAuthFilter ensures strong authentication and tenant alignment, CsrfCookieFilter protects against CSRF attacks, RateLimitFilter mitigates abuse, RequestLoggingFilter enhances observability, and TenantContextEnrichmentFilter maintains tenant isolation. Together with CORS and CSRF helpers, they create a robust security posture integrated into Spring Security’s filter chain.

[No sources needed since this section summarizes without analyzing specific files]

## Appendices

### Filter Ordering and Execution Flow
Typical order in the filter chain:
1. JwtAuthFilter: Authenticate and populate SecurityContext.
2. CsrfCookieFilter: Ensure CSRF protections for state-changing requests.
3. RateLimitFilter: Apply rate limits.
4. RequestLoggingFilter: Log request metadata.
5. TenantContextEnrichmentFilter: Enrich tenant context for downstream services.

```mermaid
sequenceDiagram
participant C as "Client"
participant J as "JwtAuthFilter"
participant S as "CsrfCookieFilter"
participant R as "RateLimitFilter"
participant L as "RequestLoggingFilter"
participant T as "TenantContextEnrichmentFilter"
participant A as "Application"
C->>J : "Request"
J->>S : "Continue"
S->>R : "Continue"
R->>L : "Continue"
L->>T : "Continue"
T->>A : "Continue"
```

**Diagram sources**
- [JwtAuthFilter.java:59-143](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L59-L143)
- [CsrfCookieFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/CsrfCookieFilter.java)
- [RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)
- [RequestLoggingFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RequestLoggingFilter.java)
- [TenantContextEnrichmentFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantContextEnrichmentFilter.java)

### Integration with Spring Security
- JwtAuthFilter extends OncePerRequestFilter and participates in the Spring Security filter chain.
- AuthenticationEntryPoint and AccessDeniedHandler define how unauthenticated and unauthorized requests are handled.
- PublicRouteMatcher allows certain routes to bypass authentication.

**Section sources**
- [JwtAuthFilter.java:28-180](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L28-L180)
- [GatewayAuthenticationEntryPoint.java](file://api-gateway/src/main/java/com/smarttijara/security/GatewayAuthenticationEntryPoint.java)
- [GatewayAccessDeniedHandler.java](file://api-gateway/src/main/java/com/smarttijara/security/GatewayAccessDeniedHandler.java)
- [PublicRouteMatcher.java](file://api-gateway/src/main/java/com/smarttijara/security/PublicRouteMatcher.java)

### Configuration Examples and Patterns
- Configure tenant and seller header names via GatewaySecurityProperties.
- Define rate limit thresholds and time windows in GatewaySecurityProperties.
- Customize CSRF token handling with SpaCsrfTokenRequestHandler.
- Align CORS policies with PropertyBackedTenantCorsRepository and TenantCorsConfigurationSource.

**Section sources**
- [GatewaySecurityProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/GatewaySecurityProperties.java)
- [SpaCsrfTokenRequestHandler.java](file://api-gateway/src/main/java/com/smarttijara/security/SpaCsrfTokenRequestHandler.java)
- [PropertyBackedTenantCorsRepository.java](file://api-gateway/src/main/java/com/smarttijara/security/PropertyBackedTenantCorsRepository.java)
- [TenantCorsConfigurationSource.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantCorsConfigurationSource.java)

### Additional Security Filters
- EvolutionWebhookSecurityFilter: Handles secure webhook endpoints.
- OnboardingStatusFilter: Enforces onboarding gating for certain flows.

**Section sources**
- [EvolutionWebhookSecurityFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java)
- [OnboardingStatusFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/OnboardingStatusFilter.java)