# Security & Middleware

<cite>
**Referenced Files in This Document**
- [SecurityConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java)
- [GatewaySecurityProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/GatewaySecurityProperties.java)
- [RateLimitProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/RateLimitProperties.java)
- [JwtAuthFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java)
- [CsrfCookieFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/CsrfCookieFilter.java)
- [SpaCsrfTokenRequestHandler.java](file://api-gateway/src/main/java/com/smarttijara/security/SpaCsrfTokenRequestHandler.java)
- [RequestLoggingFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RequestLoggingFilter.java)
- [RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)
- [TenantContextEnrichmentFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantContextEnrichmentFilter.java)
- [TenantCorsConfigurationSource.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantCorsConfigurationSource.java)
- [PropertyBackedTenantCorsRepository.java](file://api-gateway/src/main/java/com/smarttijara/security/PropertyBackedTenantCorsRepository.java)
- [OriginNormalizer.java](file://api-gateway/src/main/java/com/smarttijara/security/OriginNormalizer.java)
- [PublicRouteMatcher.java](file://api-gateway/src/main/java/com/smarttijara/security/PublicRouteMatcher.java)
- [EvolutionWebhookSecurityFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java)
- [GatewayAuthenticationEntryPoint.java](file://api-gateway/src/main/java/com/smarttijara/security/GatewayAuthenticationEntryPoint.java)
- [GatewayAccessDeniedHandler.java](file://api-gateway/src/main/java/com/smarttijara/security/GatewayAccessDeniedHandler.java)
- [ApiProblemResponseWriter.java](file://api-gateway/src/main/java/com/smarttijara/security/ApiProblemResponseWriter.java)
- [AuthenticatedSellerResolver.java](file://api-gateway/src/main/java/com/smarttijara/security/AuthenticatedSellerResolver.java)
- [AuthenticatedSeller.java](file://api-gateway/src/main/java/com/smarttijara/security/AuthenticatedSeller.java)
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

## Introduction
This document describes the Security & Middleware system responsible for cross-cutting security concerns and request processing in the API Gateway. It covers the complete security architecture including CSRF protection, request logging, rate limiting, and tenant isolation. It documents the middleware filter chain, how security policies are applied across routes and tenants, and the CORS configuration for multi-tenant support with origin normalization. Implementation details for security filters, custom handlers, and property-based configurations are provided, along with examples of security policy enforcement, rate limiting strategies, and tenant context management. The document also outlines integration with authentication services, error handling mechanisms, and relationships with other service components, concluding with security best practices, performance considerations, and troubleshooting guidance.

## Project Structure
The security and middleware subsystem resides in the API Gateway module under the com.smarttijara.security package. Configuration is centralized in com.smarttijara.config, and Spring Security is configured via SecurityConfig. Key components include JWT authentication, CSRF protection, request logging, rate limiting, tenant isolation, CORS handling, and webhook security.

```mermaid
graph TB
subgraph "API Gateway Security Module"
SC["SecurityConfig.java"]
JAF["JwtAuthFilter.java"]
CSF["CsrfCookieFilter.java"]
RLF["RequestLoggingFilter.java"]
RLF2["RateLimitFilter.java"]
TCE["TenantContextEnrichmentFilter.java"]
TCCS["TenantCorsConfigurationSource.java"]
PBTCR["PropertyBackedTenantCorsRepository.java"]
ON["OriginNormalizer.java"]
PRM["PublicRouteMatcher.java"]
EWSF["EvolutionWebhookSecurityFilter.java"]
GAEP["GatewayAuthenticationEntryPoint.java"]
GADH["GatewayAccessDeniedHandler.java"]
APRW["ApiProblemResponseWriter.java"]
ASR["AuthenticatedSellerResolver.java"]
AS["AuthenticatedSeller.java"]
GSP["GatewaySecurityProperties.java"]
RLP["RateLimitProperties.java"]
end
```

**Diagram sources**
- [SecurityConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java)
- [JwtAuthFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java)
- [CsrfCookieFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/CsrfCookieFilter.java)
- [RequestLoggingFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RequestLoggingFilter.java)
- [RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)
- [TenantContextEnrichmentFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantContextEnrichmentFilter.java)
- [TenantCorsConfigurationSource.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantCorsConfigurationSource.java)
- [PropertyBackedTenantCorsRepository.java](file://api-gateway/src/main/java/com/smarttijara/security/PropertyBackedTenantCorsRepository.java)
- [OriginNormalizer.java](file://api-gateway/src/main/java/com/smarttijara/security/OriginNormalizer.java)
- [PublicRouteMatcher.java](file://api-gateway/src/main/java/com/smarttijara/security/PublicRouteMatcher.java)
- [EvolutionWebhookSecurityFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java)
- [GatewayAuthenticationEntryPoint.java](file://api-gateway/src/main/java/com/smarttijara/security/GatewayAuthenticationEntryPoint.java)
- [GatewayAccessDeniedHandler.java](file://api-gateway/src/main/java/com/smarttijara/security/GatewayAccessDeniedHandler.java)
- [ApiProblemResponseWriter.java](file://api-gateway/src/main/java/com/smarttijara/security/ApiProblemResponseWriter.java)
- [AuthenticatedSellerResolver.java](file://api-gateway/src/main/java/com/smarttijara/security/AuthenticatedSellerResolver.java)
- [AuthenticatedSeller.java](file://api-gateway/src/main/java/com/smarttijara/security/AuthenticatedSeller.java)
- [GatewaySecurityProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/GatewaySecurityProperties.java)
- [RateLimitProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/RateLimitProperties.java)

**Section sources**
- [SecurityConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java)
- [application.yml](file://api-gateway/src/main/resources/application.yml)

## Core Components
This section introduces the primary security and middleware components and their roles:
- Authentication and Authorization: JWT-based authentication filter and entry points for unauthenticated and access-denied scenarios.
- CSRF Protection: Cookie-based CSRF filter and SPA-specific token request handler.
- Request Logging: Structured request logging for audit and monitoring.
- Rate Limiting: Token-bucket or sliding-window rate limiter integrated with configurable limits per tenant.
- Tenant Isolation: Tenant-aware CORS configuration, origin normalization, and tenant context enrichment.
- Public Routes: Route matcher to exclude public endpoints from security filters.
- Webhook Security: Dedicated filter for Evolution webhook authentication.
- Error Handling: Custom response writer and access denied/authentication entry points.

**Section sources**
- [JwtAuthFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java)
- [CsrfCookieFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/CsrfCookieFilter.java)
- [SpaCsrfTokenRequestHandler.java](file://api-gateway/src/main/java/com/smarttijara/security/SpaCsrfTokenRequestHandler.java)
- [RequestLoggingFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RequestLoggingFilter.java)
- [RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)
- [TenantContextEnrichmentFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantContextEnrichmentFilter.java)
- [TenantCorsConfigurationSource.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantCorsConfigurationSource.java)
- [PropertyBackedTenantCorsRepository.java](file://api-gateway/src/main/java/com/smarttijara/security/PropertyBackedTenantCorsRepository.java)
- [OriginNormalizer.java](file://api-gateway/src/main/java/com/smarttijara/security/OriginNormalizer.java)
- [PublicRouteMatcher.java](file://api-gateway/src/main/java/com/smarttijara/security/PublicRouteMatcher.java)
- [EvolutionWebhookSecurityFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java)
- [GatewayAuthenticationEntryPoint.java](file://api-gateway/src/main/java/com/smarttijara/security/GatewayAuthenticationEntryPoint.java)
- [GatewayAccessDeniedHandler.java](file://api-gateway/src/main/java/com/smarttijara/security/GatewayAccessDeniedHandler.java)
- [ApiProblemResponseWriter.java](file://api-gateway/src/main/java/com/smarttijara/security/ApiProblemResponseWriter.java)

## Architecture Overview
The security architecture integrates Spring Security with custom filters and handlers to enforce authentication, CSRF protection, request logging, rate limiting, and tenant isolation. The filter chain applies security policies consistently across routes while allowing exceptions for public endpoints. Tenant-aware CORS and origin normalization ensure secure multi-tenant access. Webhook endpoints bypass standard authentication but remain protected by dedicated webhook security filters.

```mermaid
graph TB
Client["Client"]
SC["SecurityConfig<br/>Spring Security Chain"]
JAF["JwtAuthFilter"]
CSF["CsrfCookieFilter"]
SCHR["SpaCsrfTokenRequestHandler"]
RLF["RequestLoggingFilter"]
RLF2["RateLimitFilter"]
TCE["TenantContextEnrichmentFilter"]
TCCS["TenantCorsConfigurationSource"]
PBTCR["PropertyBackedTenantCorsRepository"]
ON["OriginNormalizer"]
PRM["PublicRouteMatcher"]
EWSF["EvolutionWebhookSecurityFilter"]
GAEP["GatewayAuthenticationEntryPoint"]
GADH["GatewayAccessDeniedHandler"]
APRW["ApiProblemResponseWriter"]
Client --> SC
SC --> PRM
PRM --> |public route| Client
PRM --> |protected route| JAF
JAF --> CSF
CSF --> SCHR
CSF --> RLF
RLF --> RLF2
RLF2 --> TCE
TCE --> TCCS
TCCS --> PBTCR
PBTCR --> ON
SC --> EWSF
SC --> GAEP
SC --> GADH
SC --> APRW
```

**Diagram sources**
- [SecurityConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java)
- [JwtAuthFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java)
- [CsrfCookieFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/CsrfCookieFilter.java)
- [SpaCsrfTokenRequestHandler.java](file://api-gateway/src/main/java/com/smarttijara/security/SpaCsrfTokenRequestHandler.java)
- [RequestLoggingFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RequestLoggingFilter.java)
- [RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)
- [TenantContextEnrichmentFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantContextEnrichmentFilter.java)
- [TenantCorsConfigurationSource.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantCorsConfigurationSource.java)
- [PropertyBackedTenantCorsRepository.java](file://api-gateway/src/main/java/com/smarttijara/security/PropertyBackedTenantCorsRepository.java)
- [OriginNormalizer.java](file://api-gateway/src/main/java/com/smarttijara/security/OriginNormalizer.java)
- [PublicRouteMatcher.java](file://api-gateway/src/main/java/com/smarttijara/security/PublicRouteMatcher.java)
- [EvolutionWebhookSecurityFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java)
- [GatewayAuthenticationEntryPoint.java](file://api-gateway/src/main/java/com/smarttijara/security/GatewayAuthenticationEntryPoint.java)
- [GatewayAccessDeniedHandler.java](file://api-gateway/src/main/java/com/smarttijara/security/GatewayAccessDeniedHandler.java)
- [ApiProblemResponseWriter.java](file://api-gateway/src/main/java/com/smarttijara/security/ApiProblemResponseWriter.java)

## Detailed Component Analysis

### Authentication and Authorization
- JwtAuthFilter: Extracts and validates JWT tokens from requests, establishing an authenticated principal for downstream processing.
- GatewayAuthenticationEntryPoint: Handles unauthorized access attempts by returning standardized problem responses.
- GatewayAccessDeniedHandler: Handles access-denied scenarios after authentication succeeds but authorization fails.
- ApiProblemResponseWriter: Writes structured error responses conforming to RFC 7807 problem details.

Implementation highlights:
- Token extraction and validation occur before other filters in the chain.
- Unauthorized and access-denied errors are normalized to consistent response formats.

**Section sources**
- [JwtAuthFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java)
- [GatewayAuthenticationEntryPoint.java](file://api-gateway/src/main/java/com/smarttijara/security/GatewayAuthenticationEntryPoint.java)
- [GatewayAccessDeniedHandler.java](file://api-gateway/src/main/java/com/smarttijara/security/GatewayAccessDeniedHandler.java)
- [ApiProblemResponseWriter.java](file://api-gateway/src/main/java/com/smarttijara/security/ApiProblemResponseWriter.java)

### CSRF Protection
- CsrfCookieFilter: Sets CSRF cookies and validates CSRF tokens on state-changing requests.
- SpaCsrfTokenRequestHandler: Provides SPA-friendly CSRF token handling for single-page applications.

Implementation highlights:
- CSRF protection is enforced for browser clients while accommodating SPA token consumption.
- Cookies are configured with appropriate security attributes.

**Section sources**
- [CsrfCookieFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/CsrfCookieFilter.java)
- [SpaCsrfTokenRequestHandler.java](file://api-gateway/src/main/java/com/smarttijara/security/SpaCsrfTokenRequestHandler.java)

### Request Logging
- RequestLoggingFilter: Logs incoming requests with sanitized headers and payload metadata for auditing and debugging.

Implementation highlights:
- Logs include method, URI, headers (sanitized), and timing information.
- Sanitization prevents sensitive data exposure in logs.

**Section sources**
- [RequestLoggingFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RequestLoggingFilter.java)

### Rate Limiting
- RateLimitFilter: Enforces rate limits per tenant and endpoint using configurable properties.
- RateLimitProperties: Externalized configuration for limits, window sizes, and tenant-specific overrides.

Implementation highlights:
- Rate limiting is tenant-aware to prevent one tenant from affecting others.
- Configurable per-route and global limits with sliding-window or token-bucket strategies.

**Section sources**
- [RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)
- [RateLimitProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/RateLimitProperties.java)

### Tenant Isolation and CORS
- TenantContextEnrichmentFilter: Establishes tenant context for each request to enable tenant-scoped policies.
- TenantCorsConfigurationSource: Provides tenant-aware CORS configuration derived from tenant-specific origins.
- PropertyBackedTenantCorsRepository: Stores and retrieves tenant CORS settings from properties.
- OriginNormalizer: Normalizes and validates allowed origins to prevent wildcard misuse and ensure HTTPS enforcement.

Implementation highlights:
- Tenant isolation ensures that rate limits, CORS policies, and other tenant-scoped settings are applied correctly.
- Origin normalization enforces strict origin validation and avoids insecure configurations.

**Section sources**
- [TenantContextEnrichmentFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantContextEnrichmentFilter.java)
- [TenantCorsConfigurationSource.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantCorsConfigurationSource.java)
- [PropertyBackedTenantCorsRepository.java](file://api-gateway/src/main/java/com/smarttijara/security/PropertyBackedTenantCorsRepository.java)
- [OriginNormalizer.java](file://api-gateway/src/main/java/com/smarttijara/security/OriginNormalizer.java)

### Public Routes and Exceptions
- PublicRouteMatcher: Identifies public routes that should bypass authentication and authorization checks.

Implementation highlights:
- Public routes are excluded from the security filter chain to avoid blocking legitimate anonymous access.

**Section sources**
- [PublicRouteMatcher.java](file://api-gateway/src/main/java/com/smarttijara/security/PublicRouteMatcher.java)

### Webhook Security
- EvolutionWebhookSecurityFilter: Validates Evolution webhook signatures to protect webhook endpoints.

Implementation highlights:
- Signature verification ensures webhook events originate from trusted sources.

**Section sources**
- [EvolutionWebhookSecurityFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java)

### Authentication Principal Resolution
- AuthenticatedSellerResolver and AuthenticatedSeller: Provide a typed principal representing the authenticated seller for controller and service layers.

Implementation highlights:
- Enables type-safe access to seller identity and plan information downstream.

**Section sources**
- [AuthenticatedSellerResolver.java](file://api-gateway/src/main/java/com/smarttijara/security/AuthenticatedSellerResolver.java)
- [AuthenticatedSeller.java](file://api-gateway/src/main/java/com/smarttijara/security/AuthenticatedSeller.java)

### Filter Chain and Policy Application
The filter chain applies security policies in a defined order:
1. PublicRouteMatcher determines if the route is public.
2. JwtAuthFilter authenticates requests using JWT.
3. CsrfCookieFilter enforces CSRF protections.
4. RequestLoggingFilter logs the request.
5. RateLimitFilter enforces rate limits.
6. TenantContextEnrichmentFilter sets tenant context.
7. TenantCorsConfigurationSource and PropertyBackedTenantCorsRepository handle CORS.
8. EvolutionWebhookSecurityFilter secures webhook endpoints.
9. GatewayAuthenticationEntryPoint and GatewayAccessDeniedHandler handle errors.

```mermaid
sequenceDiagram
participant C as "Client"
participant SEC as "SecurityConfig"
participant PUB as "PublicRouteMatcher"
participant J as "JwtAuthFilter"
participant CSRF as "CsrfCookieFilter"
participant LOG as "RequestLoggingFilter"
participant RL as "RateLimitFilter"
participant TEN as "TenantContextEnrichmentFilter"
participant CORS as "TenantCorsConfigurationSource"
participant WH as "EvolutionWebhookSecurityFilter"
participant EP as "GatewayAuthenticationEntryPoint"
participant AD as "GatewayAccessDeniedHandler"
C->>SEC : "HTTP Request"
SEC->>PUB : "Match route"
PUB-->>SEC : "Public or Protected"
alt "Public route"
SEC-->>C : "Allow"
else "Protected route"
SEC->>J : "Authenticate JWT"
J-->>SEC : "Principal or Error"
SEC->>CSRF : "Validate CSRF"
CSRF-->>SEC : "OK or Error"
SEC->>LOG : "Log request"
SEC->>RL : "Apply rate limit"
RL-->>SEC : "Allowed or Throttled"
SEC->>TEN : "Set tenant context"
SEC->>CORS : "Apply tenant CORS"
SEC->>WH : "Webhook signature check"
SEC-->>C : "Response or Error"
end
```

**Diagram sources**
- [SecurityConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java)
- [PublicRouteMatcher.java](file://api-gateway/src/main/java/com/smarttijara/security/PublicRouteMatcher.java)
- [JwtAuthFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java)
- [CsrfCookieFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/CsrfCookieFilter.java)
- [RequestLoggingFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RequestLoggingFilter.java)
- [RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)
- [TenantContextEnrichmentFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantContextEnrichmentFilter.java)
- [TenantCorsConfigurationSource.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantCorsConfigurationSource.java)
- [EvolutionWebhookSecurityFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java)
- [GatewayAuthenticationEntryPoint.java](file://api-gateway/src/main/java/com/smarttijara/security/GatewayAuthenticationEntryPoint.java)
- [GatewayAccessDeniedHandler.java](file://api-gateway/src/main/java/com/smarttijara/security/GatewayAccessDeniedHandler.java)

## Dependency Analysis
Security components depend on Spring Security configuration and externalized properties. The following diagram shows key dependencies among security components and configuration classes.

```mermaid
graph TB
SC["SecurityConfig"]
GSP["GatewaySecurityProperties"]
RLP["RateLimitProperties"]
JAF["JwtAuthFilter"]
CSF["CsrfCookieFilter"]
RLF["RequestLoggingFilter"]
RLF2["RateLimitFilter"]
TCE["TenantContextEnrichmentFilter"]
TCCS["TenantCorsConfigurationSource"]
PBTCR["PropertyBackedTenantCorsRepository"]
ON["OriginNormalizer"]
PRM["PublicRouteMatcher"]
EWSF["EvolutionWebhookSecurityFilter"]
GAEP["GatewayAuthenticationEntryPoint"]
GADH["GatewayAccessDeniedHandler"]
APRW["ApiProblemResponseWriter"]
SC --> JAF
SC --> CSF
SC --> RLF
SC --> RLF2
SC --> TCE
SC --> TCCS
SC --> PRM
SC --> EWSF
SC --> GAEP
SC --> GADH
SC --> APRW
JAF --> GSP
RLF2 --> RLP
TCCS --> PBTCR
PBTCR --> ON
```

**Diagram sources**
- [SecurityConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java)
- [GatewaySecurityProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/GatewaySecurityProperties.java)
- [RateLimitProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/RateLimitProperties.java)
- [JwtAuthFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java)
- [CsrfCookieFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/CsrfCookieFilter.java)
- [RequestLoggingFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RequestLoggingFilter.java)
- [RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)
- [TenantContextEnrichmentFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantContextEnrichmentFilter.java)
- [TenantCorsConfigurationSource.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantCorsConfigurationSource.java)
- [PropertyBackedTenantCorsRepository.java](file://api-gateway/src/main/java/com/smarttijara/security/PropertyBackedTenantCorsRepository.java)
- [OriginNormalizer.java](file://api-gateway/src/main/java/com/smarttijara/security/OriginNormalizer.java)
- [PublicRouteMatcher.java](file://api-gateway/src/main/java/com/smarttijara/security/PublicRouteMatcher.java)
- [EvolutionWebhookSecurityFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java)
- [GatewayAuthenticationEntryPoint.java](file://api-gateway/src/main/java/com/smarttijara/security/GatewayAuthenticationEntryPoint.java)
- [GatewayAccessDeniedHandler.java](file://api-gateway/src/main/java/com/smarttijara/security/GatewayAccessDeniedHandler.java)
- [ApiProblemResponseWriter.java](file://api-gateway/src/main/java/com/smarttijara/security/ApiProblemResponseWriter.java)

**Section sources**
- [SecurityConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java)
- [GatewaySecurityProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/GatewaySecurityProperties.java)
- [RateLimitProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/RateLimitProperties.java)

## Performance Considerations
- Filter ordering minimizes overhead by short-circuiting early for public routes and applying lightweight logging before heavier operations like rate limiting.
- Tenant context enrichment and CORS resolution are performed once per request and cached where applicable to reduce repeated computation.
- Rate limiting should be backed by efficient storage (e.g., Redis) to avoid blocking the main request thread.
- Logging sanitization reduces log volume and avoids sensitive data exposure.
- CSRF cookie and token handling are optimized for minimal CPU overhead.

[No sources needed since this section provides general guidance]

## Troubleshooting Guide
Common issues and resolutions:
- Unauthorized Access: Verify JWT token validity, expiration, and issuer. Check GatewayAuthenticationEntryPoint for standardized error responses.
- Access Denied: Confirm user permissions and seller plan. Review GatewayAccessDeniedHandler behavior.
- CSRF Failures: Ensure CSRF cookies are set and tokens are included for state-changing requests. Validate SpaCsrfTokenRequestHandler configuration.
- Rate Limit Exceeded: Inspect RateLimitFilter behavior and RateLimitProperties configuration. Confirm tenant-specific limits.
- CORS Errors: Validate TenantCorsConfigurationSource and PropertyBackedTenantCorsRepository settings. Confirm OriginNormalizer allows intended origins.
- Webhook Signature Validation Failures: Verify Evolution webhook credentials and signature calculation.

**Section sources**
- [GatewayAuthenticationEntryPoint.java](file://api-gateway/src/main/java/com/smarttijara/security/GatewayAuthenticationEntryPoint.java)
- [GatewayAccessDeniedHandler.java](file://api-gateway/src/main/java/com/smarttijara/security/GatewayAccessDeniedHandler.java)
- [CsrfCookieFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/CsrfCookieFilter.java)
- [RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)
- [TenantCorsConfigurationSource.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantCorsConfigurationSource.java)
- [PropertyBackedTenantCorsRepository.java](file://api-gateway/src/main/java/com/smarttijara/security/PropertyBackedTenantCorsRepository.java)
- [OriginNormalizer.java](file://api-gateway/src/main/java/com/smarttijara/security/OriginNormalizer.java)
- [EvolutionWebhookSecurityFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java)

## Conclusion
The Security & Middleware system provides a robust, tenant-aware, and extensible foundation for protecting API Gateway endpoints. By combining JWT authentication, CSRF protection, request logging, rate limiting, and tenant-isolated CORS with webhook-specific security, the system ensures strong security posture while maintaining performance and developer productivity. Proper configuration of properties and careful filter ordering are essential to achieving reliable and scalable security enforcement across routes and tenants.