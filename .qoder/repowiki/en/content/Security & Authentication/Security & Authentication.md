# Security & Authentication

<cite>
**Referenced Files in This Document**
- [SecurityConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java)
- [JwtBeanConfiguration.java](file://api-gateway/src/main/java/com/smarttijara/config/JwtBeanConfiguration.java)
- [GatewaySecurityProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/GatewaySecurityProperties.java)
- [RateLimitProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/RateLimitProperties.java)
- [JwtAuthFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java)
- [JwtUtils.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtUtils.java)
- [CsrfCookieFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/CsrfCookieFilter.java)
- [SpaCsrfTokenRequestHandler.java](file://api-gateway/src/main/java/com/smarttijara/security/SpaCsrfTokenRequestHandler.java)
- [RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)
- [TenantContextEnrichmentFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantContextEnrichmentFilter.java)
- [TenantCorsRepository.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantCorsRepository.java)
- [TenantCorsConfigurationSource.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantCorsConfigurationSource.java)
- [PropertyBackedTenantCorsRepository.java](file://api-gateway/src/main/java/com/smarttijara/security/PropertyBackedTenantCorsRepository.java)
- [PublicRouteMatcher.java](file://api-gateway/src/main/java/com/smarttijara/security/PublicRouteMatcher.java)
- [OnboardingStatusFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/OnboardingStatusFilter.java)
- [EvolutionWebhookSecurityFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java)
- [GatewayAuthenticationEntryPoint.java](file://api-gateway/src/main/java/com/smarttijara/security/GatewayAuthenticationEntryPoint.java)
- [GatewayAccessDeniedHandler.java](file://api-gateway/src/main/java/com/smarttijara/security/GatewayAccessDeniedHandler.java)
- [ApiProblemResponseWriter.java](file://api-gateway/src/main/java/com/smarttijara/security/ApiProblemResponseWriter.java)
- [AuthController.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java)
- [AuthService.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java)
- [AuthDTOs.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthDTOs.java)
- [SellerService.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerService.java)
- [SellerPersistenceService.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerPersistenceService.java)
- [SellerRepository.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerRepository.java)
- [Seller.java](file://api-gateway/src/main/java/com/smarttijara/auth/Seller.java)
- [InvalidLoginPasswordException.java](file://api-gateway/src/main/java/com/smarttijara/auth/InvalidLoginPasswordException.java)
- [UnknownLoginAccountException.java](file://api-gateway/src/main/java/com/smarttijara/auth/UnknownLoginAccountException.java)
- [RegistrationFailedException.java](file://api-gateway/src/main/java/com/smarttijara/auth/RegistrationFailedException.java)
- [SellerAlreadyExistsException.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerAlreadyExistsException.java)
- [EvolutionOnboardingClient.java](file://api-gateway/src/main/java/com/smarttijara/auth/EvolutionOnboardingClient.java)
- [WhatsAppOnboardingController.java](file://api-gateway/src/main/java/com/smarttijara/auth/WhatsAppOnboardingController.java)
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
This document describes the Security & Authentication system for SmartTijara, focusing on JWT-based authentication and authorization mechanisms. It explains token generation, validation, and refresh processes; authentication flows for business owners including registration, login, and onboarding; authorization patterns such as role-based access control, tenant isolation, and resource-level permissions; and the implementation of security filters, CORS configuration, CSRF protection, and rate limiting. It also covers error handling, security best practices, vulnerability mitigation, compliance considerations, and the relationships between authentication and authorization across services.

## Project Structure
The security system spans two primary packages:
- config: Spring Security configuration beans, JWT bean configuration, gateway security properties, and rate limit properties.
- security: Security filters, JWT utilities, CORS configuration, CSRF handling, tenant context enrichment, onboarding checks, and authentication/authorization entry points.

```mermaid
graph TB
subgraph "Config"
SC["SecurityConfig.java"]
JBC["JwtBeanConfiguration.java"]
GSP["GatewaySecurityProperties.java"]
RLP["RateLimitProperties.java"]
end
subgraph "Security Filters"
JAF["JwtAuthFilter.java"]
CSF["CsrfCookieFilter.java"]
SCTR["SpaCsrfTokenRequestHandler.java"]
RLF["RateLimitFilter.java"]
TCE["TenantContextEnrichmentFilter.java"]
TCR["TenantCorsRepository.java"]
TCCS["TenantCorsConfigurationSource.java"]
PBR["PropertyBackedTenantCorsRepository.java"]
PRM["PublicRouteMatcher.java"]
OSF["OnboardingStatusFilter.java"]
EWSF["EvolutionWebhookSecurityFilter.java"]
end
subgraph "Auth Services"
AC["AuthController.java"]
AS["AuthService.java"]
SD["AuthDTOs.java"]
SS["SellerService.java"]
SPR["SellerPersistenceService.java"]
SR["SellerRepository.java"]
SEL["Seller.java"]
end
SC --> JAF
SC --> CSF
SC --> RLF
SC --> TCE
SC --> OSF
SC --> EWSF
JBC --> JAF
GSP --> SC
RLP --> RLF
TCR --> SC
TCCS --> SC
PBR --> SC
PRM --> SC
AC --> AS
AS --> SS
SS --> SPR
SPR --> SR
SR --> SEL
```

**Diagram sources**
- [SecurityConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java)
- [JwtBeanConfiguration.java](file://api-gateway/src/main/java/com/smarttijara/config/JwtBeanConfiguration.java)
- [GatewaySecurityProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/GatewaySecurityProperties.java)
- [RateLimitProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/RateLimitProperties.java)
- [JwtAuthFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java)
- [CsrfCookieFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/CsrfCookieFilter.java)
- [SpaCsrfTokenRequestHandler.java](file://api-gateway/src/main/java/com/smarttijara/security/SpaCsrfTokenRequestHandler.java)
- [RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)
- [TenantContextEnrichmentFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantContextEnrichmentFilter.java)
- [TenantCorsRepository.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantCorsRepository.java)
- [TenantCorsConfigurationSource.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantCorsConfigurationSource.java)
- [PropertyBackedTenantCorsRepository.java](file://api-gateway/src/main/java/com/smarttijara/security/PropertyBackedTenantCorsRepository.java)
- [PublicRouteMatcher.java](file://api-gateway/src/main/java/com/smarttijara/security/PublicRouteMatcher.java)
- [OnboardingStatusFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/OnboardingStatusFilter.java)
- [EvolutionWebhookSecurityFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java)
- [AuthController.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java)
- [AuthService.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java)
- [SellerService.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerService.java)
- [SellerPersistenceService.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerPersistenceService.java)
- [SellerRepository.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerRepository.java)
- [Seller.java](file://api-gateway/src/main/java/com/smarttijara/auth/Seller.java)

**Section sources**
- [SecurityConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java)
- [application.yml](file://api-gateway/src/main/resources/application.yml)

## Core Components
- JWT Authentication Filter: Validates bearer tokens and populates the security context.
- JWT Utilities: Token parsing, claims extraction, and validation helpers.
- CSRF Protection: Cookie-based CSRF filter and SPA-specific token request handler.
- Rate Limiting: Per-IP or per-user rate limiting filter.
- Tenant Isolation: Tenant context enrichment and CORS repositories for multi-tenant routing.
- Onboarding Status Filter: Enforces onboarding completion before granting access.
- Evolution Webhook Security Filter: Validates external webhook signatures.
- Authentication/Authorization Entry Points: Customized entry points and access denied handlers.
- Auth Controllers and Services: Registration, login, seller persistence, and onboarding orchestration.

**Section sources**
- [JwtAuthFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java)
- [JwtUtils.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtUtils.java)
- [CsrfCookieFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/CsrfCookieFilter.java)
- [SpaCsrfTokenRequestHandler.java](file://api-gateway/src/main/java/com/smarttijara/security/SpaCsrfTokenRequestHandler.java)
- [RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)
- [TenantContextEnrichmentFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantContextEnrichmentFilter.java)
- [TenantCorsRepository.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantCorsRepository.java)
- [OnboardingStatusFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/OnboardingStatusFilter.java)
- [EvolutionWebhookSecurityFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java)
- [GatewayAuthenticationEntryPoint.java](file://api-gateway/src/main/java/com/smarttijara/security/GatewayAuthenticationEntryPoint.java)
- [GatewayAccessDeniedHandler.java](file://api-gateway/src/main/java/com/smarttijara/security/GatewayAccessDeniedHandler.java)
- [AuthController.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java)
- [AuthService.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java)
- [SellerService.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerService.java)

## Architecture Overview
The security architecture integrates Spring Security with custom filters and services to enforce authentication and authorization policies. JWT-based authentication validates tokens; tenant isolation ensures multi-tenant boundaries; CSRF protection secures state-changing requests; rate limiting prevents abuse; and onboarding enforcement gates access until required steps are completed.

```mermaid
graph TB
Client["Client"]
GW["API Gateway"]
SEC["Spring Security Chain"]
JAF["JwtAuthFilter"]
CSF["CsrfCookieFilter"]
RLF["RateLimitFilter"]
TCE["TenantContextEnrichmentFilter"]
OSF["OnboardingStatusFilter"]
EWSF["EvolutionWebhookSecurityFilter"]
AUTH["AuthController/AuthService"]
STORE["SellerRepository/SellerPersistenceService"]
Client --> GW
GW --> SEC
SEC --> JAF
SEC --> CSF
SEC --> RLF
SEC --> TCE
SEC --> OSF
SEC --> EWSF
AUTH --> STORE
```

**Diagram sources**
- [SecurityConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java)
- [JwtAuthFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java)
- [CsrfCookieFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/CsrfCookieFilter.java)
- [RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)
- [TenantContextEnrichmentFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantContextEnrichmentFilter.java)
- [OnboardingStatusFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/OnboardingStatusFilter.java)
- [EvolutionWebhookSecurityFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java)
- [AuthController.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java)
- [AuthService.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java)
- [SellerRepository.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerRepository.java)
- [SellerPersistenceService.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerPersistenceService.java)

## Detailed Component Analysis

### JWT-Based Authentication and Authorization
- Token Generation: JWT beans are configured to produce signed tokens with issuer, audience, expiration, and claims. The configuration exposes a JWT signing/verification mechanism suitable for service-to-service or API access.
- Token Validation: The JWT filter extracts the bearer token, validates signature and claims, and sets the authentication in the security context. Claims are used to derive tenant and user identity.
- Refresh Process: While explicit refresh endpoints are not shown in the referenced files, the JWT utilities support claim verification and token lifecycle checks. A typical pattern involves issuing short-lived access tokens and long-lived refresh tokens stored securely (e.g., httpOnly cookies) to regenerate access tokens server-side.

```mermaid
sequenceDiagram
participant C as "Client"
participant GW as "API Gateway"
participant SEC as "Security Chain"
participant JAF as "JwtAuthFilter"
participant JU as "JwtUtils"
C->>GW : "HTTP Request with Authorization : Bearer <token>"
GW->>SEC : "Dispatch"
SEC->>JAF : "Attempt authentication"
JAF->>JU : "Validate token and extract claims"
JU-->>JAF : "Claims and validity"
JAF-->>SEC : "Set authenticated principal"
SEC-->>GW : "Proceed to controller"
GW-->>C : "Authorized response"
```

**Diagram sources**
- [JwtAuthFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java)
- [JwtUtils.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtUtils.java)
- [JwtBeanConfiguration.java](file://api-gateway/src/main/java/com/smarttijara/config/JwtBeanConfiguration.java)

**Section sources**
- [JwtAuthFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java)
- [JwtUtils.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtUtils.java)
- [JwtBeanConfiguration.java](file://api-gateway/src/main/java/com/smarttijara/config/JwtBeanConfiguration.java)

### Authentication Flows for Business Owners
- Registration: The Auth Controller exposes registration endpoints; the Auth Service orchestrates creation and persistence via the Seller Service/Persistence Service and Repository. Exceptions capture validation and duplication scenarios.
- Login: The Auth Controller handles login requests; the Auth Service authenticates credentials and issues JWT tokens upon successful authentication.
- Onboarding: The Onboarding Status Filter enforces that sellers complete onboarding before accessing protected routes. The Auth Controller and Services coordinate onboarding steps and state transitions.

```mermaid
sequenceDiagram
participant BO as "Business Owner"
participant AC as "AuthController"
participant AS as "AuthService"
participant SS as "SellerService"
participant SPR as "SellerPersistenceService"
participant SR as "SellerRepository"
BO->>AC : "POST /register"
AC->>AS : "Register(payload)"
AS->>SS : "Create seller"
SS->>SPR : "Persist"
SPR->>SR : "Save entity"
SR-->>SPR : "Saved"
SPR-->>SS : "Success"
SS-->>AS : "Seller created"
AS-->>AC : "Registration result"
BO->>AC : "POST /login"
AC->>AS : "Authenticate(credentials)"
AS-->>AC : "JWT token"
AC-->>BO : "Authentication response"
```

**Diagram sources**
- [AuthController.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java)
- [AuthService.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java)
- [SellerService.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerService.java)
- [SellerPersistenceService.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerPersistenceService.java)
- [SellerRepository.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerRepository.java)

**Section sources**
- [AuthController.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java)
- [AuthService.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java)
- [SellerService.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerService.java)
- [SellerPersistenceService.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerPersistenceService.java)
- [SellerRepository.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerRepository.java)
- [OnboardingStatusFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/OnboardingStatusFilter.java)

### Authorization Patterns
- Role-Based Access Control (RBAC): Authentication contexts can be enriched with roles/authorities derived from JWT claims. Controllers and services enforce method-level or route-level access policies using Spring Security annotations or custom authorization checks.
- Tenant Isolation: The Tenant Context Enrichment Filter injects tenant identifiers into the security context or request attributes, ensuring cross-service isolation. Tenant-aware repositories and services use this context to scope queries and mutations.
- Resource-Level Permissions: Fine-grained authorization can be enforced at the controller/service level using tenant-scoped identifiers and ownership checks.

```mermaid
flowchart TD
Start(["Request Received"]) --> ExtractClaims["Extract Claims from JWT"]
ExtractClaims --> SetAuth["Set Authentication in SecurityContext"]
SetAuth --> EnrichTenant["Enrich Tenant Context"]
EnrichTenant --> RBAC["Evaluate Roles/Authorities"]
RBAC --> ResourceCheck["Verify Ownership/Permissions"]
ResourceCheck --> Allowed{"Allowed?"}
Allowed --> |Yes| Proceed["Proceed to Handler"]
Allowed --> |No| Deny["Access Denied"]
```

**Diagram sources**
- [JwtAuthFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java)
- [TenantContextEnrichmentFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantContextEnrichmentFilter.java)

**Section sources**
- [JwtAuthFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java)
- [TenantContextEnrichmentFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantContextEnrichmentFilter.java)

### Security Filters and Middleware
- CSRF Protection: The CSRF cookie filter sets secure cookies; the SPA CSRF token request handler adapts token delivery for single-page applications.
- Rate Limiting: The rate limit filter applies quotas per client identifier (IP or user) to mitigate brute force and abuse.
- CORS Configuration: Tenant-aware CORS repositories and configuration sources manage origins, methods, headers, and exposed headers per tenant.
- Public Route Matcher: Public routes bypass authentication; others require valid JWT.
- Webhook Security: The Evolution webhook filter validates incoming webhook signatures to prevent spoofing.

```mermaid
classDiagram
class SecurityConfig
class JwtAuthFilter
class CsrfCookieFilter
class SpaCsrfTokenRequestHandler
class RateLimitFilter
class TenantContextEnrichmentFilter
class TenantCorsRepository
class TenantCorsConfigurationSource
class PropertyBackedTenantCorsRepository
class PublicRouteMatcher
class OnboardingStatusFilter
class EvolutionWebhookSecurityFilter
SecurityConfig --> JwtAuthFilter : "registers"
SecurityConfig --> CsrfCookieFilter : "registers"
SecurityConfig --> SpaCsrfTokenRequestHandler : "uses"
SecurityConfig --> RateLimitFilter : "registers"
SecurityConfig --> TenantContextEnrichmentFilter : "registers"
SecurityConfig --> TenantCorsRepository : "configures"
SecurityConfig --> TenantCorsConfigurationSource : "uses"
SecurityConfig --> PropertyBackedTenantCorsRepository : "uses"
SecurityConfig --> PublicRouteMatcher : "uses"
SecurityConfig --> OnboardingStatusFilter : "registers"
SecurityConfig --> EvolutionWebhookSecurityFilter : "registers"
```

**Diagram sources**
- [SecurityConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java)
- [JwtAuthFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java)
- [CsrfCookieFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/CsrfCookieFilter.java)
- [SpaCsrfTokenRequestHandler.java](file://api-gateway/src/main/java/com/smarttijara/security/SpaCsrfTokenRequestHandler.java)
- [RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)
- [TenantContextEnrichmentFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantContextEnrichmentFilter.java)
- [TenantCorsRepository.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantCorsRepository.java)
- [TenantCorsConfigurationSource.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantCorsConfigurationSource.java)
- [PropertyBackedTenantCorsRepository.java](file://api-gateway/src/main/java/com/smarttijara/security/PropertyBackedTenantCorsRepository.java)
- [PublicRouteMatcher.java](file://api-gateway/src/main/java/com/smarttijara/security/PublicRouteMatcher.java)
- [OnboardingStatusFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/OnboardingStatusFilter.java)
- [EvolutionWebhookSecurityFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java)

**Section sources**
- [SecurityConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java)
- [CsrfCookieFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/CsrfCookieFilter.java)
- [SpaCsrfTokenRequestHandler.java](file://api-gateway/src/main/java/com/smarttijara/security/SpaCsrfTokenRequestHandler.java)
- [RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)
- [TenantContextEnrichmentFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantContextEnrichmentFilter.java)
- [TenantCorsRepository.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantCorsRepository.java)
- [TenantCorsConfigurationSource.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantCorsConfigurationSource.java)
- [PropertyBackedTenantCorsRepository.java](file://api-gateway/src/main/java/com/smarttijara/security/PropertyBackedTenantCorsRepository.java)
- [PublicRouteMatcher.java](file://api-gateway/src/main/java/com/smarttijara/security/PublicRouteMatcher.java)
- [OnboardingStatusFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/OnboardingStatusFilter.java)
- [EvolutionWebhookSecurityFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java)

### Error Handling and Security Responses
- Authentication Entry Point: Unauthenticated requests receive standardized problem responses.
- Access Denied Handler: Unauthorized access attempts return structured errors.
- Problem Response Writer: Centralized writing of API problem details for consistent error reporting.

```mermaid
sequenceDiagram
participant C as "Client"
participant SEC as "Security Chain"
participant EP as "GatewayAuthenticationEntryPoint"
participant ADH as "GatewayAccessDeniedHandler"
participant PRW as "ApiProblemResponseWriter"
C->>SEC : "Unauthorized request"
SEC->>EP : "Commence authentication"
EP->>PRW : "Write problem response"
PRW-->>C : "401 Unauthorized"
C->>SEC : "Forbidden request"
SEC->>ADH : "Handle access denied"
ADH->>PRW : "Write problem response"
PRW-->>C : "403 Forbidden"
```

**Diagram sources**
- [GatewayAuthenticationEntryPoint.java](file://api-gateway/src/main/java/com/smarttijara/security/GatewayAuthenticationEntryPoint.java)
- [GatewayAccessDeniedHandler.java](file://api-gateway/src/main/java/com/smarttijara/security/GatewayAccessDeniedHandler.java)
- [ApiProblemResponseWriter.java](file://api-gateway/src/main/java/com/smarttijara/security/ApiProblemResponseWriter.java)

**Section sources**
- [GatewayAuthenticationEntryPoint.java](file://api-gateway/src/main/java/com/smarttijara/security/GatewayAuthenticationEntryPoint.java)
- [GatewayAccessDeniedHandler.java](file://api-gateway/src/main/java/com/smarttijara/security/GatewayAccessDeniedHandler.java)
- [ApiProblemResponseWriter.java](file://api-gateway/src/main/java/com/smarttijara/security/ApiProblemResponseWriter.java)

### Configuration and Properties
- Security Configuration: Spring Security chain setup, filter ordering, and matcher configuration.
- JWT Bean Configuration: Signing/verification keys and token properties.
- Gateway Security Properties: Security-related toggles and thresholds.
- Rate Limit Properties: Quota definitions and limits.

**Section sources**
- [SecurityConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java)
- [JwtBeanConfiguration.java](file://api-gateway/src/main/java/com/smarttijara/config/JwtBeanConfiguration.java)
- [GatewaySecurityProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/GatewaySecurityProperties.java)
- [RateLimitProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/RateLimitProperties.java)
- [application.yml](file://api-gateway/src/main/resources/application.yml)

## Dependency Analysis
The security system exhibits low coupling and high cohesion:
- Filters are registered by SecurityConfig and operate independently.
- JWT utilities are consumed by the JWT filter and can be reused by other services.
- Tenant isolation is centralized in the tenant enrichment filter and CORS repositories.
- Auth services depend on persistence abstractions, enabling testability and modularity.

```mermaid
graph LR
SC["SecurityConfig"] --> JAF["JwtAuthFilter"]
SC --> CSF["CsrfCookieFilter"]
SC --> RLF["RateLimitFilter"]
SC --> TCE["TenantContextEnrichmentFilter"]
SC --> OSF["OnboardingStatusFilter"]
SC --> EWSF["EvolutionWebhookSecurityFilter"]
JAF --> JU["JwtUtils"]
TCE --> TCR["TenantCorsRepository"]
TCR --> TCCS["TenantCorsConfigurationSource"]
AC["AuthController"] --> AS["AuthService"]
AS --> SS["SellerService"]
SS --> SPR["SellerPersistenceService"]
SPR --> SR["SellerRepository"]
```

**Diagram sources**
- [SecurityConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java)
- [JwtAuthFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java)
- [JwtUtils.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtUtils.java)
- [TenantContextEnrichmentFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantContextEnrichmentFilter.java)
- [TenantCorsRepository.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantCorsRepository.java)
- [TenantCorsConfigurationSource.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantCorsConfigurationSource.java)
- [AuthController.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java)
- [AuthService.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java)
- [SellerService.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerService.java)
- [SellerPersistenceService.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerPersistenceService.java)
- [SellerRepository.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerRepository.java)

**Section sources**
- [SecurityConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java)
- [JwtAuthFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java)
- [JwtUtils.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtUtils.java)
- [TenantContextEnrichmentFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantContextEnrichmentFilter.java)
- [TenantCorsRepository.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantCorsRepository.java)
- [TenantCorsConfigurationSource.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantCorsConfigurationSource.java)
- [AuthController.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java)
- [AuthService.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java)
- [SellerService.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerService.java)
- [SellerPersistenceService.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerPersistenceService.java)
- [SellerRepository.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerRepository.java)

## Performance Considerations
- Token Validation Overhead: Ensure efficient claim extraction and signature verification; cache public keys if applicable.
- Rate Limiting Granularity: Use IP/user-based limits judiciously to avoid false positives while preventing abuse.
- CORS Preflight Caching: Configure appropriate caching for preflight responses to reduce latency.
- Tenant Context Propagation: Minimize overhead by enriching context only once per request and avoiding redundant lookups.

## Troubleshooting Guide
Common authentication and authorization error scenarios:
- Invalid Credentials: Thrown when login credentials are incorrect; clients should prompt re-entry or reset flows.
- Unknown Account: Indicates account does not exist; guide users to register or check details.
- Registration Failure: Captures validation or persistence failures during registration; surface actionable messages.
- Duplicate Seller: Prevents multiple registrations for the same identifier; advise resolution steps.
- Authentication Entry Point Errors: Unauthenticated requests receive standardized problem responses; verify token presence and validity.
- Access Denied Errors: Unauthorized access attempts return structured errors; confirm roles/permissions and tenant context.
- Onboarding Not Completed: Requests are blocked until onboarding is finished; redirect users accordingly.

Mitigation strategies:
- Validate tokens early and fail fast.
- Log sanitized request IDs and user agents for traceability.
- Use consistent error response formats for client consumption.
- Monitor rate-limit triggers and adjust thresholds.

**Section sources**
- [InvalidLoginPasswordException.java](file://api-gateway/src/main/java/com/smarttijara/auth/InvalidLoginPasswordException.java)
- [UnknownLoginAccountException.java](file://api-gateway/src/main/java/com/smarttijara/auth/UnknownLoginAccountException.java)
- [RegistrationFailedException.java](file://api-gateway/src/main/java/com/smarttijara/auth/RegistrationFailedException.java)
- [SellerAlreadyExistsException.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerAlreadyExistsException.java)
- [GatewayAuthenticationEntryPoint.java](file://api-gateway/src/main/java/com/smarttijara/security/GatewayAuthenticationEntryPoint.java)
- [GatewayAccessDeniedHandler.java](file://api-gateway/src/main/java/com/smarttijara/security/GatewayAccessDeniedHandler.java)
- [OnboardingStatusFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/OnboardingStatusFilter.java)

## Conclusion
SmartTijara’s Security & Authentication system leverages JWT for robust authentication, integrates tenant isolation and CORS management, and employs CSRF protection, rate limiting, and onboarding enforcement. The modular design enables clear separation of concerns, while centralized configuration and error handling ensure consistent behavior across services. Adhering to best practices and continuously monitoring security metrics will maintain a resilient and compliant platform.

## Appendices
- Compliance Considerations: Align token lifetimes, encryption, and audit logging with organizational policies. Ensure CORS and CSRF protections meet industry standards.
- Best Practices: Rotate signing keys, enforce HTTPS, sanitize logs, and apply least privilege principles. Regularly review and test security configurations.