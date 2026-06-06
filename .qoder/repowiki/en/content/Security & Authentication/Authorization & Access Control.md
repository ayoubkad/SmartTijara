# Authorization & Access Control

<cite>
**Referenced Files in This Document**
- [AuthenticatedSeller.java](file://api-gateway/src/main/java/com/smarttijara/security/AuthenticatedSeller.java)
- [AuthenticatedSellerResolver.java](file://api-gateway/src/main/java/com/smarttijara/security/AuthenticatedSellerResolver.java)
- [JwtAuthFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java)
- [GatewayAccessDeniedHandler.java](file://api-gateway/src/main/java/com/smarttijara/security/GatewayAccessDeniedHandler.java)
- [OnboardingGateResponse.java](file://api-gateway/src/main/java/com/smarttijara/security/OnboardingGateResponse.java)
- [OnboardingStatusFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/OnboardingStatusFilter.java)
- [TenantContextEnrichmentFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantContextEnrichmentFilter.java)
- [TenantCorsConfigurationSource.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantCorsConfigurationSource.java)
- [PropertyBackedTenantCorsRepository.java](file://api-gateway/src/main/java/com/smarttijara/security/PropertyBackedTenantCorsRepository.java)
- [TenantCorsRepository.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantCorsRepository.java)
- [RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)
- [SellerPlanResolver.java](file://api-gateway/src/main/java/com/smarttijara/security/SellerPlanResolver.java)
- [RateLimitProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/RateLimitProperties.java)
- [SecurityConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java)
- [GatewaySecurityProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/GatewaySecurityProperties.java)
- [AuthController.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java)
- [GlobalExceptionHandler.java](file://api-gateway/src/main/java/com/smarttijara/exception/GlobalExceptionHandler.java)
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
This document explains the authorization and access control mechanisms in the SmartTijara API Gateway. It covers role-based access control (RBAC), tenant isolation, seller-based authorization, multi-tenant security models, and dynamic permission resolution. It also documents the AuthenticatedSeller principal, role mapping, authority extraction, and enforcement via Spring Security. Practical patterns such as onboarding gating, rate limiting aligned to plans, and tenant-aware CORS are included, along with troubleshooting guidance and best practices.

## Project Structure
Authorization and access control are implemented primarily in the api-gateway module under the security and config packages. Key areas:
- Authentication and RBAC: JWT parsing, authorities mapping, and enforcement
- Tenant isolation: tenant context enrichment, tenant-aware CORS, and header validation
- Plan-based restrictions: plan resolution and rate limiting
- Onboarding gating: precluding access until onboarding completion
- Resource-level enforcement: controller-level annotations and filters

```mermaid
graph TB
subgraph "Security Layer"
JF["JwtAuthFilter"]
TCE["TenantContextEnrichmentFilter"]
ORF["OnboardingStatusFilter"]
RLF["RateLimitFilter"]
GC["GatewayAccessDeniedHandler"]
end
subgraph "Principals & Utilities"
AS["AuthenticatedSeller"]
ASR["AuthenticatedSellerResolver"]
SPR["SellerPlanResolver"]
end
subgraph "CORS & Tenancy"
TCCS["TenantCorsConfigurationSource"]
PBTCR["PropertyBackedTenantCorsRepository"]
TCR["TenantCorsRepository"]
end
subgraph "Controllers"
AC["AuthController"]
end
JF --> AS
JF --> ASR
JF --> GC
TCE --> AS
ORF --> GC
RLF --> SPR
TCCS --> PBTCR
TCCS --> TCR
AC --> AS
```

**Diagram sources**
- [JwtAuthFilter.java:73-179](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L73-L179)
- [TenantContextEnrichmentFilter.java:1-30](file://api-gateway/src/main/java/com/smarttijara/security/TenantContextEnrichmentFilter.java#L1-L30)
- [OnboardingStatusFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/OnboardingStatusFilter.java)
- [RateLimitFilter.java:33-115](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java#L33-L115)
- [AuthenticatedSeller.java:1-7](file://api-gateway/src/main/java/com/smarttijara/security/AuthenticatedSeller.java#L1-L7)
- [AuthenticatedSellerResolver.java:1-27](file://api-gateway/src/main/java/com/smarttijara/security/AuthenticatedSellerResolver.java#L1-L27)
- [SellerPlanResolver.java:1-104](file://api-gateway/src/main/java/com/smarttijara/security/SellerPlanResolver.java#L1-L104)
- [TenantCorsConfigurationSource.java:1-33](file://api-gateway/src/main/java/com/smarttijara/security/TenantCorsConfigurationSource.java#L1-L33)
- [PropertyBackedTenantCorsRepository.java:1-33](file://api-gateway/src/main/java/com/smarttijara/security/PropertyBackedTenantCorsRepository.java#L1-L33)
- [TenantCorsRepository.java:1-15](file://api-gateway/src/main/java/com/smarttijara/security/TenantCorsRepository.java#L1-L15)
- [AuthController.java:1-33](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L1-L33)

**Section sources**
- [JwtAuthFilter.java:73-179](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L73-L179)
- [AuthenticatedSeller.java:1-7](file://api-gateway/src/main/java/com/smarttijara/security/AuthenticatedSeller.java#L1-L7)
- [AuthenticatedSellerResolver.java:1-27](file://api-gateway/src/main/java/com/smarttijara/security/AuthenticatedSellerResolver.java#L1-L27)
- [TenantContextEnrichmentFilter.java:1-30](file://api-gateway/src/main/java/com/smarttijara/security/TenantContextEnrichmentFilter.java#L1-L30)
- [OnboardingStatusFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/OnboardingStatusFilter.java)
- [RateLimitFilter.java:33-115](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java#L33-L115)
- [SellerPlanResolver.java:1-104](file://api-gateway/src/main/java/com/smarttijara/security/SellerPlanResolver.java#L1-L104)
- [TenantCorsConfigurationSource.java:1-33](file://api-gateway/src/main/java/com/smarttijara/security/TenantCorsConfigurationSource.java#L1-L33)
- [PropertyBackedTenantCorsRepository.java:1-33](file://api-gateway/src/main/java/com/smarttijara/security/PropertyBackedTenantCorsRepository.java#L1-L33)
- [TenantCorsRepository.java:1-15](file://api-gateway/src/main/java/com/smarttijara/security/TenantCorsRepository.java#L1-L15)
- [AuthController.java:1-33](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L1-L33)

## Core Components
- AuthenticatedSeller: Principal representing an authenticated seller with sellerId, subject, and roles. Used across filters and controllers to enforce access.
- AuthenticatedSellerResolver: Utility to extract the current AuthenticatedSeller from Spring Security context.
- JwtAuthFilter: Extracts JWT from Authorization header, validates presence and mismatch against tenant/seller headers, builds GrantedAuthority collection, and populates SecurityContext.
- TenantContextEnrichmentFilter: Enriches request attributes with authenticated seller context for downstream components.
- OnboardingStatusFilter: Gatekeeping mechanism to block access to protected resources until onboarding is complete; returns structured onboarding gate response.
- RateLimitFilter: Enforces per-hour request limits per seller, with plan-aware limits via SellerPlanResolver.
- SellerPlanResolver: Resolves seller billing plan from Redis with a local cache; exposes plan-specific limits.
- TenantCorsConfigurationSource and PropertyBackedTenantCorsRepository: Tenant-aware CORS configuration with caching and property-backed origin mapping.
- GatewayAccessDeniedHandler: Centralized handling of access-denied scenarios with structured API problem responses.
- SecurityConfig and GatewaySecurityProperties: Security configuration and tenant/cors/headers properties.

**Section sources**
- [AuthenticatedSeller.java:1-7](file://api-gateway/src/main/java/com/smarttijara/security/AuthenticatedSeller.java#L1-L7)
- [AuthenticatedSellerResolver.java:1-27](file://api-gateway/src/main/java/com/smarttijara/security/AuthenticatedSellerResolver.java#L1-L27)
- [JwtAuthFilter.java:73-179](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L73-L179)
- [TenantContextEnrichmentFilter.java:1-30](file://api-gateway/src/main/java/com/smarttijara/security/TenantContextEnrichmentFilter.java#L1-L30)
- [OnboardingGateResponse.java:1-15](file://api-gateway/src/main/java/com/smarttijara/security/OnboardingGateResponse.java#L1-L15)
- [OnboardingStatusFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/OnboardingStatusFilter.java)
- [RateLimitFilter.java:33-115](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java#L33-L115)
- [SellerPlanResolver.java:1-104](file://api-gateway/src/main/java/com/smarttijara/security/SellerPlanResolver.java#L1-L104)
- [TenantCorsConfigurationSource.java:1-33](file://api-gateway/src/main/java/com/smarttijara/security/TenantCorsConfigurationSource.java#L1-L33)
- [PropertyBackedTenantCorsRepository.java:1-33](file://api-gateway/src/main/java/com/smarttijara/security/PropertyBackedTenantCorsRepository.java#L1-L33)
- [TenantCorsRepository.java:1-15](file://api-gateway/src/main/java/com/smarttijara/security/TenantCorsRepository.java#L1-L15)
- [GatewayAccessDeniedHandler.java:1-31](file://api-gateway/src/main/java/com/smarttijara/security/GatewayAccessDeniedHandler.java#L1-L31)
- [SecurityConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java)
- [GatewaySecurityProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/GatewaySecurityProperties.java)

## Architecture Overview
The authorization pipeline integrates authentication, tenant isolation, onboarding gating, plan-based rate limiting, and tenant-aware CORS. Controllers and services rely on the AuthenticatedSeller principal for resource-level checks.

```mermaid
sequenceDiagram
participant Client as "Client"
participant JF as "JwtAuthFilter"
participant AS as "AuthenticatedSeller"
participant ORF as "OnboardingStatusFilter"
participant RLF as "RateLimitFilter"
participant AC as "AuthController"
Client->>JF : "HTTP request with Authorization"
JF->>AS : "Build principal from JWT"
JF-->>Client : "Populate SecurityContext"
Client->>ORF : "Access protected resource"
ORF-->>Client : "Block if onboarding incomplete"
Client->>RLF : "Proceed if allowed"
RLF-->>Client : "Apply plan-based rate limit"
Client->>AC : "Call controller endpoint"
AC-->>Client : "Return profile/resource"
```

**Diagram sources**
- [JwtAuthFilter.java:73-179](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L73-L179)
- [OnboardingStatusFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/OnboardingStatusFilter.java)
- [RateLimitFilter.java:33-115](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java#L33-L115)
- [AuthController.java:1-33](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L1-L33)
- [AuthenticatedSeller.java:1-7](file://api-gateway/src/main/java/com/smarttijara/security/AuthenticatedSeller.java#L1-L7)

## Detailed Component Analysis

### Role-Based Access Control (RBAC)
- Role mapping: Roles from the AuthenticatedSeller are normalized to prefixed authorities (ROLE_<NAME>) and mapped to GrantedAuthority instances.
- Authority extraction: The filter converts seller roles into authorities and sets them on the Authentication object.
- Permission enforcement: AccessDenied exceptions are handled centrally to return structured API problems.

```mermaid
classDiagram
class AuthenticatedSeller {
+UUID sellerId
+String subject
+Set~String~ roles
}
class JwtAuthFilter {
+doFilterInternal(...)
-toAuthorities(seller)
-hasTenantHeaderMismatch(request,seller)
}
class AuthenticatedSellerResolver {
+currentSeller()
+from(authentication)
}
JwtAuthFilter --> AuthenticatedSeller : "builds principal"
JwtAuthFilter --> AuthenticatedSellerResolver : "utility usage"
```

**Diagram sources**
- [AuthenticatedSeller.java:1-7](file://api-gateway/src/main/java/com/smarttijara/security/AuthenticatedSeller.java#L1-L7)
- [JwtAuthFilter.java:145-179](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L145-L179)
- [AuthenticatedSellerResolver.java:1-27](file://api-gateway/src/main/java/com/smarttijara/security/AuthenticatedSellerResolver.java#L1-L27)

**Section sources**
- [JwtAuthFilter.java:145-179](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L145-L179)
- [AuthenticatedSeller.java:1-7](file://api-gateway/src/main/java/com/smarttijara/security/AuthenticatedSeller.java#L1-L7)
- [AuthenticatedSellerResolver.java:1-27](file://api-gateway/src/main/java/com/smarttijara/security/AuthenticatedSellerResolver.java#L1-L27)

### AuthenticatedSeller Principal and Method Security
- The AuthenticatedSeller is extracted from the SecurityContext and passed to controllers via @AuthenticationPrincipal.
- Controllers can use the principal for resource-level authorization decisions.
- Filters enforce tenant header alignment and deny access when mismatched.

```mermaid
sequenceDiagram
participant Client as "Client"
participant JF as "JwtAuthFilter"
participant AC as "AuthController"
participant AS as "AuthenticatedSeller"
Client->>JF : "Request with JWT"
JF->>AS : "Create principal from claims"
JF-->>Client : "SecurityContext set"
Client->>AC : "@AuthenticationPrincipal AuthenticatedSeller"
AC-->>Client : "Return profile/resource"
```

**Diagram sources**
- [JwtAuthFilter.java:73-179](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L73-L179)
- [AuthController.java:1-33](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L1-L33)
- [AuthenticatedSeller.java:1-7](file://api-gateway/src/main/java/com/smarttijara/security/AuthenticatedSeller.java#L1-L7)

**Section sources**
- [AuthController.java:1-33](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L1-L33)
- [JwtAuthFilter.java:73-179](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L73-L179)

### Tenant Isolation Patterns
- Tenant context enrichment: The filter stores the authenticated seller in request attributes for downstream components.
- Header validation: The filter checks for tenant/seller header mismatches and clears context if inconsistent with the JWT.
- Tenant-aware CORS: Origins are resolved per tenant with caching and deny-all fallback.

```mermaid
flowchart TD
Start(["Request Received"]) --> CheckAuth["Check SecurityContext"]
CheckAuth --> HasSeller{"Has AuthenticatedSeller?"}
HasSeller --> |No| Deny["Clear context and deny"]
HasSeller --> |Yes| CheckHeaders["Validate tenant/seller headers"]
CheckHeaders --> HeadersOK{"Headers OK?"}
HeadersOK --> |No| ClearCtx["Clear context and deny"]
HeadersOK --> |Yes| Enrich["Enrich tenant context"]
Enrich --> Proceed["Proceed to next filter/controller"]
```

**Diagram sources**
- [TenantContextEnrichmentFilter.java:1-30](file://api-gateway/src/main/java/com/smarttijara/security/TenantContextEnrichmentFilter.java#L1-L30)
- [JwtAuthFilter.java:145-179](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L145-L179)
- [TenantCorsConfigurationSource.java:1-33](file://api-gateway/src/main/java/com/smarttijara/security/TenantCorsConfigurationSource.java#L1-L33)

**Section sources**
- [TenantContextEnrichmentFilter.java:1-30](file://api-gateway/src/main/java/com/smarttijara/security/TenantContextEnrichmentFilter.java#L1-L30)
- [JwtAuthFilter.java:145-179](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L145-L179)
- [TenantCorsConfigurationSource.java:1-33](file://api-gateway/src/main/java/com/smarttijara/security/TenantCorsConfigurationSource.java#L1-L33)
- [PropertyBackedTenantCorsRepository.java:1-33](file://api-gateway/src/main/java/com/smarttijara/security/PropertyBackedTenantCorsRepository.java#L1-L33)
- [TenantCorsRepository.java:1-15](file://api-gateway/src/main/java/com/smarttijara/security/TenantCorsRepository.java#L1-L15)

### Onboarding-Based Authorization
- Onboarding gate: When onboarding is incomplete, access to protected resources is blocked and a structured response indicates the requirement and redirect path.
- Integration: The filter returns a dedicated response object indicating the onboarding requirement and default redirect location.

```mermaid
flowchart TD
A["Protected Resource Access"] --> B["OnboardingStatusFilter"]
B --> C{"Onboarding Complete?"}
C --> |No| D["Return OnboardingGateResponse<br/>error=ONBOARDING_REQUIRED,<br/>redirect=/auth/onboarding"]
C --> |Yes| E["Allow Access"]
```

**Diagram sources**
- [OnboardingStatusFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/OnboardingStatusFilter.java)
- [OnboardingGateResponse.java:1-15](file://api-gateway/src/main/java/com/smarttijara/security/OnboardingGateResponse.java#L1-L15)

**Section sources**
- [OnboardingStatusFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/OnboardingStatusFilter.java)
- [OnboardingGateResponse.java:1-15](file://api-gateway/src/main/java/com/smarttijara/security/OnboardingGateResponse.java#L1-L15)

### Plan-Based Restrictions and Dynamic Permission Resolution
- Plan resolution: The resolver fetches the seller’s plan from Redis with a local cache, falling back to the database if needed.
- Rate limiting: The filter enforces per-hour limits based on the resolved plan; PRO plans bypass strict limits.
- Properties: Limits and cache TTL/max size are configurable.

```mermaid
sequenceDiagram
participant Client as "Client"
participant RLF as "RateLimitFilter"
participant SPR as "SellerPlanResolver"
participant Redis as "Redis"
participant DB as "SellerRepository"
Client->>RLF : "Request"
RLF->>SPR : "resolve(sellerId)"
SPR->>Redis : "Get plan"
alt Plan present
Redis-->>SPR : "Plan value"
else Cache miss
SPR->>DB : "Load seller plan"
DB-->>SPR : "Plan value"
SPR->>Redis : "Store plan"
end
SPR-->>RLF : "SellerPlan"
RLF-->>Client : "Apply rate limit or allow"
```

**Diagram sources**
- [RateLimitFilter.java:33-115](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java#L33-L115)
- [SellerPlanResolver.java:1-104](file://api-gateway/src/main/java/com/smarttijara/security/SellerPlanResolver.java#L1-L104)
- [RateLimitProperties.java:1-32](file://api-gateway/src/main/java/com/smarttijara/config/RateLimitProperties.java#L1-L32)

**Section sources**
- [RateLimitFilter.java:33-115](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java#L33-L115)
- [SellerPlanResolver.java:1-104](file://api-gateway/src/main/java/com/smarttijara/security/SellerPlanResolver.java#L1-L104)
- [RateLimitProperties.java:1-32](file://api-gateway/src/main/java/com/smarttijara/config/RateLimitProperties.java#L1-L32)

### Access Control Lists and Resource-Level Permissions
- Resource-level checks: Controllers can use the AuthenticatedSeller principal to enforce fine-grained permissions (e.g., ownership checks).
- Centralized denial handling: AccessDenied exceptions are transformed into structured API problems with appropriate status codes.

```mermaid
sequenceDiagram
participant Client as "Client"
participant AC as "AuthController"
participant Sec as "Spring Security"
participant Handler as "GatewayAccessDeniedHandler"
Client->>AC : "Call endpoint"
AC->>Sec : "Authorize via @PreAuthorize/@PostAuthorize"
Sec-->>AC : "AccessDeniedException"
AC->>Handler : "Delegate"
Handler-->>Client : "Structured API problem (FORBIDDEN)"
```

**Diagram sources**
- [AuthController.java:1-33](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L1-L33)
- [GatewayAccessDeniedHandler.java:1-31](file://api-gateway/src/main/java/com/smarttijara/security/GatewayAccessDeniedHandler.java#L1-L31)
- [GlobalExceptionHandler.java:82-111](file://api-gateway/src/main/java/com/smarttijara/exception/GlobalExceptionHandler.java#L82-L111)

**Section sources**
- [AuthController.java:1-33](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L1-L33)
- [GatewayAccessDeniedHandler.java:1-31](file://api-gateway/src/main/java/com/smarttijara/security/GatewayAccessDeniedHandler.java#L1-L31)
- [GlobalExceptionHandler.java:82-111](file://api-gateway/src/main/java/com/smarttijara/exception/GlobalExceptionHandler.java#L82-L111)

## Dependency Analysis
- JwtAuthFilter depends on AuthenticatedSeller, AuthenticatedSellerResolver, and GatewayAccessDeniedHandler for building and validating the principal and handling failures.
- RateLimitFilter depends on SellerPlanResolver and RateLimitProperties for plan-aware enforcement.
- TenantCorsConfigurationSource depends on PropertyBackedTenantCorsRepository and GatewaySecurityProperties for tenant-aware CORS.
- OnboardingStatusFilter coordinates with the onboarding gate response to block unauthorized access.

```mermaid
graph LR
JF["JwtAuthFilter"] --> AS["AuthenticatedSeller"]
JF --> ASR["AuthenticatedSellerResolver"]
JF --> GC["GatewayAccessDeniedHandler"]
RLF["RateLimitFilter"] --> SPR["SellerPlanResolver"]
SPR --> RLP["RateLimitProperties"]
TCCS["TenantCorsConfigurationSource"] --> PBTCR["PropertyBackedTenantCorsRepository"]
TCCS --> GSP["GatewaySecurityProperties"]
ORF["OnboardingStatusFilter"] --> OGR["OnboardingGateResponse"]
```

**Diagram sources**
- [JwtAuthFilter.java:73-179](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L73-L179)
- [AuthenticatedSellerResolver.java:1-27](file://api-gateway/src/main/java/com/smarttijara/security/AuthenticatedSellerResolver.java#L1-L27)
- [GatewayAccessDeniedHandler.java:1-31](file://api-gateway/src/main/java/com/smarttijara/security/GatewayAccessDeniedHandler.java#L1-L31)
- [RateLimitFilter.java:33-115](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java#L33-L115)
- [SellerPlanResolver.java:1-104](file://api-gateway/src/main/java/com/smarttijara/security/SellerPlanResolver.java#L1-L104)
- [RateLimitProperties.java:1-32](file://api-gateway/src/main/java/com/smarttijara/config/RateLimitProperties.java#L1-L32)
- [TenantCorsConfigurationSource.java:1-33](file://api-gateway/src/main/java/com/smarttijara/security/TenantCorsConfigurationSource.java#L1-L33)
- [PropertyBackedTenantCorsRepository.java:1-33](file://api-gateway/src/main/java/com/smarttijara/security/PropertyBackedTenantCorsRepository.java#L1-L33)
- [GatewaySecurityProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/GatewaySecurityProperties.java)
- [OnboardingStatusFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/OnboardingStatusFilter.java)
- [OnboardingGateResponse.java:1-15](file://api-gateway/src/main/java/com/smarttijara/security/OnboardingGateResponse.java#L1-L15)

**Section sources**
- [JwtAuthFilter.java:73-179](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L73-L179)
- [RateLimitFilter.java:33-115](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java#L33-L115)
- [SellerPlanResolver.java:1-104](file://api-gateway/src/main/java/com/smarttijara/security/SellerPlanResolver.java#L1-L104)
- [TenantCorsConfigurationSource.java:1-33](file://api-gateway/src/main/java/com/smarttijara/security/TenantCorsConfigurationSource.java#L1-L33)
- [PropertyBackedTenantCorsRepository.java:1-33](file://api-gateway/src/main/java/com/smarttijara/security/PropertyBackedTenantCorsRepository.java#L1-L33)
- [OnboardingStatusFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/OnboardingStatusFilter.java)
- [OnboardingGateResponse.java:1-15](file://api-gateway/src/main/java/com/smarttijara/security/OnboardingGateResponse.java#L1-L15)

## Performance Considerations
- Caching: Seller plan resolution uses a local cache with TTL and max size; Redis acts as a distributed cache to avoid thundering herd.
- Rate limiting: Redis-based counters expire hourly; keys are scoped per seller and hour bucket to minimize contention.
- CORS: Tenant origin configurations are cached to reduce repeated lookups.

Recommendations:
- Monitor cache hit rates and tune plan cache TTL and max size based on traffic.
- Ensure Redis availability metrics are tracked; the rate limiter gracefully handles backend unavailability.
- Keep tenant origin lists minimal and validated to reduce CORS computation overhead.

**Section sources**
- [SellerPlanResolver.java:1-104](file://api-gateway/src/main/java/com/smarttijara/security/SellerPlanResolver.java#L1-L104)
- [RateLimitFilter.java:33-115](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java#L33-L115)
- [TenantCorsConfigurationSource.java:1-33](file://api-gateway/src/main/java/com/smarttijara/security/TenantCorsConfigurationSource.java#L1-L33)
- [RateLimitProperties.java:1-32](file://api-gateway/src/main/java/com/smarttijara/config/RateLimitProperties.java#L1-L32)

## Troubleshooting Guide
Common issues and resolutions:
- Unauthorized access due to missing or invalid token:
  - Verify Authorization header presence and format; ensure token validity and issuer configuration.
  - Check that tenant/seller headers do not conflict with the JWT payload.
- Access denied errors:
  - Review AccessDenied exceptions and ensure centralized handler returns structured API problems.
  - Confirm role mapping prefixes ROLE_ and that authorities match expected patterns.
- Onboarding gating:
  - Ensure onboarding status is persisted and reflected in the onboarding filter logic.
  - Validate the onboarding gate response fields and redirect path.
- Rate limit exceeded:
  - Confirm plan resolution and Redis connectivity; check hourly counter keys and TTL.
  - For PRO plans, confirm bypass logic is functioning.
- CORS failures:
  - Validate tenant origin configuration and cache entries; confirm allowed origins and credentials settings.

**Section sources**
- [JwtAuthFilter.java:73-179](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L73-L179)
- [GatewayAccessDeniedHandler.java:1-31](file://api-gateway/src/main/java/com/smarttijara/security/GatewayAccessDeniedHandler.java#L1-L31)
- [GlobalExceptionHandler.java:82-111](file://api-gateway/src/main/java/com/smarttijara/exception/GlobalExceptionHandler.java#L82-L111)
- [OnboardingStatusFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/OnboardingStatusFilter.java)
- [OnboardingGateResponse.java:1-15](file://api-gateway/src/main/java/com/smarttijara/security/OnboardingGateResponse.java#L1-L15)
- [RateLimitFilter.java:33-115](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java#L33-L115)
- [SellerPlanResolver.java:1-104](file://api-gateway/src/main/java/com/smarttijara/security/SellerPlanResolver.java#L1-L104)
- [TenantCorsConfigurationSource.java:1-33](file://api-gateway/src/main/java/com/smarttijara/security/TenantCorsConfigurationSource.java#L1-L33)

## Conclusion
The SmartTijara API Gateway implements a robust, layered authorization model centered on JWT-based authentication, tenant isolation, onboarding gating, plan-aware rate limiting, and tenant-aware CORS. The AuthenticatedSeller principal enables consistent role-based and resource-level controls across controllers and filters. Proper configuration of security properties, caches, and Redis ensures scalability and reliability. The troubleshooting guide provides practical steps to diagnose and resolve common access control issues.

## Appendices
- Best practices:
  - Always validate tenant/seller headers against the JWT principal.
  - Normalize roles to prefixed authorities and keep role names consistent.
  - Use centralized handlers for access-denied and unauthorized responses.
  - Keep plan and CORS configurations auditable and versioned.
  - Monitor cache hit rates and Redis latency for performance tuning.