# Authentication & Authorization

<cite>
**Referenced Files in This Document**
- [AuthController.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java)
- [AuthService.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java)
- [AuthDTOs.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthDTOs.java)
- [SellerRepository.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerRepository.java)
- [SellerService.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerService.java)
- [JwtBeanConfiguration.java](file://api-gateway/src/main/java/com/smarttijara/config/JwtBeanConfiguration.java)
- [JwtUtils.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtUtils.java)
- [SecurityConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java)
- [JwtAuthFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java)
- [TenantContextEnrichmentFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/TenantContextEnrichmentFilter.java)
- [GatewaySecurityProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/GatewaySecurityProperties.java)
- [PasswordEncoderConfiguration.java](file://api-gateway/src/main/java/com/smarttijara/config/PasswordEncoderConfiguration.java)
- [AuthenticatedSeller.java](file://api-gateway/src/main/java/com/smarttijara/security/AuthenticatedSeller.java)
- [AuthenticatedSellerResolver.java](file://api-gateway/src/main/java/com/smarttijara/security/AuthenticatedSellerResolver.java)
- [PublicRouteMatcher.java](file://api-gateway/src/main/java/com/smarttijara/security/PublicRouteMatcher.java)
- [RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)
- [RequestLoggingFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RequestLoggingFilter.java)
- [EvolutionWebhookSecurityFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java)
- [OnboardingStatusFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/OnboardingStatusFilter.java)
- [CsrfCookieFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/CsrfCookieFilter.java)
- [SpaCsrfTokenRequestHandler.java](file://api-gateway/src/main/java/com/smarttijara/security/SpaCsrfTokenRequestHandler.java)
- [GatewayAuthenticationEntryPoint.java](file://api-gateway/src/main/java/com/smarttijara/security/GatewayAuthenticationEntryPoint.java)
- [GatewayAccessDeniedHandler.java](file://api-gateway/src/main/java/com/smarttijara/security/GatewayAccessDeniedHandler.java)
- [ApiProblemResponseWriter.java](file://api-gateway/src/main/java/com/smarttijara/security/ApiProblemResponseWriter.java)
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
This document explains the Authentication & Authorization system built on JWT within the SmartTijara API Gateway. It covers the complete flow from user registration and login to token validation, along with seller onboarding, account verification, role-based access control, and tenant context enrichment. It also documents JWT configuration, password encoding, security filters, and integration points with the web widget and AI service components.

## Project Structure
The authentication subsystem spans three main packages:
- auth: Controllers, services, DTOs, repositories, and onboarding orchestration for sellers
- security: Spring Security integration, JWT utilities, filters, and tenant context
- config: Security configuration, JWT bean wiring, and property bindings

```mermaid
graph TB
subgraph "auth"
AC["AuthController"]
AS["AuthService"]
SR["SellerRepository"]
SS["SellerService"]
AD["AuthDTOs"]
end
subgraph "security"
SC["SecurityConfig"]
JF["JwtAuthFilter"]
JU["JwtUtils"]
TCE["TenantContextEnrichmentFilter"]
ASE["AuthenticatedSeller"]
ASER["AuthenticatedSellerResolver"]
PRM["PublicRouteMatcher"]
end
subgraph "config"
JBC["JwtBeanConfiguration"]
GSP["GatewaySecurityProperties"]
PEC["PasswordEncoderConfiguration"]
end
AC --> AS
AS --> SR
AS --> SS
AS --> JU
AS --> AD
SC --> JF
SC --> TCE
SC --> PRM
JF --> JU
JF --> GSP
JU --> JBC
JBC --> GSP
PEC --> AS
```

**Diagram sources**
- [AuthController.java:1-110](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L1-L110)
- [AuthService.java:1-222](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java#L1-L222)
- [SellerRepository.java:1-13](file://api-gateway/src/main/java/com/smarttijara/auth/SellerRepository.java#L1-L13)
- [SellerService.java:1-37](file://api-gateway/src/main/java/com/smarttijara/auth/SellerService.java#L1-L37)
- [AuthDTOs.java:1-86](file://api-gateway/src/main/java/com/smarttijara/auth/AuthDTOs.java#L1-L86)
- [SecurityConfig.java:1-107](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java#L1-L107)
- [JwtAuthFilter.java:1-180](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L1-L180)
- [JwtUtils.java:1-98](file://api-gateway/src/main/java/com/smarttijara/security/JwtUtils.java#L1-L98)
- [TenantContextEnrichmentFilter.java:1-121](file://api-gateway/src/main/java/com/smarttijara/security/TenantContextEnrichmentFilter.java#L1-L121)
- [JwtBeanConfiguration.java:1-71](file://api-gateway/src/main/java/com/smarttijara/config/JwtBeanConfiguration.java#L1-L71)
- [GatewaySecurityProperties.java:1-52](file://api-gateway/src/main/java/com/smarttijara/config/GatewaySecurityProperties.java#L1-L52)
- [PasswordEncoderConfiguration.java:1-16](file://api-gateway/src/main/java/com/smarttijara/config/PasswordEncoderConfiguration.java#L1-L16)

**Section sources**
- [AuthController.java:1-110](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L1-L110)
- [AuthService.java:1-222](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java#L1-L222)
- [SecurityConfig.java:1-107](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java#L1-L107)

## Core Components
- AuthController: Exposes endpoints for registration, login, profile management, prompt customization, and WhatsApp onboarding.
- AuthService: Implements registration, login, profile updates, and onboarding state management using Redis and JWT.
- JwtUtils: Generates and validates JWT tokens with issuer, TTL, and claims mapping.
- JwtBeanConfiguration: Provides JwtDecoder and JwtEncoder beans wired from GatewaySecurityProperties.
- JwtAuthFilter: Extracts Bearer tokens from explicit Authorization headers for non-browser clients or the HttpOnly JWT cookie, decodes JWT, enforces tenant header alignment, and populates SecurityContext.
- SecurityConfig: Defines stateless security policy, CSRF handling, CORS, and filter chain order.
- TenantContextEnrichmentFilter: Injects tenant and seller identifiers into downstream headers and attributes.
- GatewaySecurityProperties: Centralized configuration for JWT secret, issuer, claims, and tenant header names.
- PasswordEncoderConfiguration: Configures BCryptPasswordEncoder for secure password hashing.
- AuthenticatedSeller and AuthenticatedSellerResolver: Model and resolver for authenticated seller identity.
- SellerRepository and SellerService: Persistence and domain operations for seller records and prompts.

**Section sources**
- [AuthController.java:20-110](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L20-L110)
- [AuthService.java:18-222](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java#L18-L222)
- [JwtUtils.java:26-98](file://api-gateway/src/main/java/com/smarttijara/security/JwtUtils.java#L26-L98)
- [JwtBeanConfiguration.java:24-71](file://api-gateway/src/main/java/com/smarttijara/config/JwtBeanConfiguration.java#L24-L71)
- [JwtAuthFilter.java:28-180](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L28-L180)
- [SecurityConfig.java:31-107](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java#L31-L107)
- [TenantContextEnrichmentFilter.java:23-121](file://api-gateway/src/main/java/com/smarttijara/security/TenantContextEnrichmentFilter.java#L23-L121)
- [GatewaySecurityProperties.java:15-52](file://api-gateway/src/main/java/com/smarttijara/config/GatewaySecurityProperties.java#L15-L52)
- [PasswordEncoderConfiguration.java:8-16](file://api-gateway/src/main/java/com/smarttijara/config/PasswordEncoderConfiguration.java#L8-L16)
- [AuthenticatedSeller.java](file://api-gateway/src/main/java/com/smarttijara/security/AuthenticatedSeller.java)
- [AuthenticatedSellerResolver.java](file://api-gateway/src/main/java/com/smarttijara/security/AuthenticatedSellerResolver.java)
- [SellerRepository.java:1-13](file://api-gateway/src/main/java/com/smarttijara/auth/SellerRepository.java#L1-L13)
- [SellerService.java:1-37](file://api-gateway/src/main/java/com/smarttijara/auth/SellerService.java#L1-L37)

## Architecture Overview
The authentication pipeline integrates Spring Security with JWT and Redis-backed onboarding state. The flow begins at AuthController endpoints, delegates to AuthService for business logic, and uses JwtUtils/JwtBeanConfiguration for token lifecycle. JwtAuthFilter validates tokens and enforces tenant alignment, while TenantContextEnrichmentFilter enriches downstream requests with tenant headers.

```mermaid
sequenceDiagram
participant Client as "Client"
participant AC as "AuthController"
participant AS as "AuthService"
participant SR as "SellerRepository"
participant JU as "JwtUtils"
participant JF as "JwtAuthFilter"
participant TCE as "TenantContextEnrichmentFilter"
rect rgb(255,255,255)
Note over Client,AC : Registration/Login Flow
Client->>AC : POST /api/auth/register
AC->>AS : register(RegisterRequest)
AS->>SR : createSeller(...)
AS->>JU : generateToken(sellerId, name, roles)
AS-->>AC : RegisterResponse(token, sellerId, ...)
AC-->>Client : 201 Created + Set-Cookie jwt
Client->>AC : POST /api/auth/login
AC->>AS : login(LoginRequest)
AS->>SR : findByEmail(email)
AS->>JU : generateToken(sellerId, name, roles)
AS-->>AC : AuthResponse(token, sellerId, name)
AC-->>Client : 200 OK + Set-Cookie jwt
end
rect rgb(255,255,255)
Note over Client,JF : Token Validation Flow
Client->>JF : HTTP request with Authorization : Bearer <token>
JF->>JU : decode(token)
JU-->>JF : AuthenticatedSeller(sellerId, roles)
JF->>TCE : set tenant/seller headers
JF-->>Client : Authorized request proceeds
end
```

**Diagram sources**
- [AuthController.java:59-87](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L59-L87)
- [AuthService.java:45-114](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java#L45-L114)
- [JwtUtils.java:37-63](file://api-gateway/src/main/java/com/smarttijara/security/JwtUtils.java#L37-L63)
- [JwtAuthFilter.java:74-143](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L74-L143)
- [TenantContextEnrichmentFilter.java:32-55](file://api-gateway/src/main/java/com/smarttijara/security/TenantContextEnrichmentFilter.java#L32-L55)

## Detailed Component Analysis

### JWT Configuration and Token Lifecycle
- Secret key management: The JWT secret is loaded from GatewaySecurityProperties and validated to reject weak example values. It must be at least 32 bytes for HS256.
- Token generation: Issuer, issued-at, expiration (12 hours), subject, and seller ID claim are set. Roles are included when present.
- Token validation: Decoder validates signature and issuer. Claims extraction supports both array and comma-separated role formats.
- Cookie delivery: AuthController sets HttpOnly, SameSite=Lax cookies with 12-hour max-age for registration and login.

```mermaid
flowchart TD
Start(["Generate Token"]) --> BuildClaims["Build claims:<br/>issuer, iat, exp, sub, sellerId, roles"]
BuildClaims --> Encode["Encode with HS256 via JwtEncoder"]
Encode --> ReturnToken["Return JWT string"]
DecodeStart(["Decode Token"]) --> Verify["Verify signature and issuer"]
Verify --> ExtractClaims["Extract sellerId and roles"]
ExtractClaims --> AuthSeller["Create AuthenticatedSeller"]
AuthSeller --> End(["Proceed with authorized request"])
```

**Diagram sources**
- [JwtUtils.java:37-63](file://api-gateway/src/main/java/com/smarttijara/security/JwtUtils.java#L37-L63)
- [JwtBeanConfiguration.java:33-69](file://api-gateway/src/main/java/com/smarttijara/config/JwtBeanConfiguration.java#L33-L69)
- [AuthController.java:62-86](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L62-L86)

**Section sources**
- [JwtBeanConfiguration.java:24-71](file://api-gateway/src/main/java/com/smarttijara/config/JwtBeanConfiguration.java#L24-L71)
- [JwtUtils.java:26-98](file://api-gateway/src/main/java/com/smarttijara/security/JwtUtils.java#L26-L98)
- [AuthController.java:59-87](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L59-L87)
- [GatewaySecurityProperties.java:17-32](file://api-gateway/src/main/java/com/smarttijara/config/GatewaySecurityProperties.java#L17-L32)

### Authentication Controller and Endpoints
- GET /api/auth/profile: Returns authenticated seller’s profile.
- PUT /api/auth/profile: Updates profile with current password verification.
- GET/PUT /api/auth/prompt: Manages custom prompt per seller.
- POST /api/auth/register: Creates seller, initializes Redis onboarding keys, generates JWT, and starts WhatsApp provisioning.
- POST /api/auth/login: Authenticates existing seller and issues JWT.
- GET/POST /api/auth/whatsapp/onboarding: Retrieves onboarding status and retries provisioning.

```mermaid
sequenceDiagram
participant C as "Client"
participant AC as "AuthController"
participant AS as "AuthService"
participant SR as "SellerRepository"
participant JU as "JwtUtils"
C->>AC : POST /api/auth/register
AC->>AS : register(RegisterRequest)
AS->>SR : createSeller(...)
AS->>JU : generateToken(sellerId, name, roles)
AS-->>AC : RegisterResponse(token, sellerId, ...)
AC-->>C : 201 Created + Set-Cookie jwt
C->>AC : POST /api/auth/login
AC->>AS : login(LoginRequest)
AS->>SR : findByEmail(email)
AS->>JU : generateToken(sellerId, name, roles)
AS-->>AC : AuthResponse(token, sellerId, name)
AC-->>C : 200 OK + Set-Cookie jwt
```

**Diagram sources**
- [AuthController.java:28-87](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L28-L87)
- [AuthService.java:45-114](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java#L45-L114)
- [SellerRepository.java:7-12](file://api-gateway/src/main/java/com/smarttijara/auth/SellerRepository.java#L7-L12)
- [JwtUtils.java:37-53](file://api-gateway/src/main/java/com/smarttijara/security/JwtUtils.java#L37-L53)

**Section sources**
- [AuthController.java:20-110](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L20-L110)
- [AuthService.java:45-114](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java#L45-L114)
- [AuthDTOs.java:11-86](file://api-gateway/src/main/java/com/smarttijara/auth/AuthDTOs.java#L11-L86)

### Role-Based Access Control and Tenant Context
- Roles: AuthenticatedSeller roles are mapped to authorities with ROLE_ prefix normalization.
- Tenant enforcement: JwtAuthFilter compares tenant/seller headers against the JWT seller ID; mismatches yield 403 Forbidden.
- Downstream enrichment: TenantContextEnrichmentFilter injects tenant and seller headers and request ID for tracing.

```mermaid
flowchart TD
A["Request arrives"] --> B["JwtAuthFilter extracts token"]
B --> C["JwtUtils.decode(token)"]
C --> D["AuthenticatedSeller with roles"]
D --> E{"Tenant header matches?"}
E --> |Yes| F["Populate SecurityContext<br/>and headers via TenantContextEnrichmentFilter"]
E --> |No| G["403 Forbidden + metric increment"]
```

**Diagram sources**
- [JwtAuthFilter.java:112-158](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L112-L158)
- [JwtUtils.java:55-63](file://api-gateway/src/main/java/com/smarttijara/security/JwtUtils.java#L55-L63)
- [TenantContextEnrichmentFilter.java:47-52](file://api-gateway/src/main/java/com/smarttijara/security/TenantContextEnrichmentFilter.java#L47-L52)

**Section sources**
- [JwtAuthFilter.java:149-165](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L149-L165)
- [TenantContextEnrichmentFilter.java:23-121](file://api-gateway/src/main/java/com/smarttijara/security/TenantContextEnrichmentFilter.java#L23-L121)
- [AuthenticatedSeller.java](file://api-gateway/src/main/java/com/smarttijara/security/AuthenticatedSeller.java)

### Seller Onboarding and Account Verification
- Registration initializes Redis keys for plan, name, status, instance name, and clears QR/error keys. It attempts to start WhatsApp provisioning and falls back to FAILED state with an error message if needed.
- Onboarding status is derived from Redis and surfaced to clients. QR expiry handling reverts to PENDING_ONBOARDING to allow recovery.
- Retry mechanism resets state and restarts provisioning.

```mermaid
flowchart TD
RegStart["Register"] --> InitRedis["Initialize Redis keys:<br/>plan, name, status=PENDING_ONBOARDING,<br/>instance, clear qr/error"]
InitRedis --> GenToken["Generate JWT"]
GenToken --> Provision["Start WhatsApp provisioning"]
Provision --> ProvisionOK{"Provisioning started?"}
ProvisionOK --> |Yes| ReturnReg["Return RegisterResponse with token and status"]
ProvisionOK --> |No| MarkFailed["Mark status=FAILED and set error message"]
MarkFailed --> ReturnReg
StatusReq["Get Onboarding Status"] --> ReadRedis["Read status and qr from Redis"]
ReadRedis --> Decide["Decide response:<br/>READY hides QR,<br/>AWAITING_SCAN fallback,<br/>DISCONNECTED/FAILED details"]
Decide --> ReturnStatus["Return WhatsAppOnboardingResponse"]
```

**Diagram sources**
- [AuthService.java:45-101](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java#L45-L101)
- [AuthService.java:145-183](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java#L145-L183)

**Section sources**
- [AuthService.java:45-101](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java#L45-L101)
- [AuthService.java:145-183](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java#L145-L183)
- [AuthDTOs.java:74-84](file://api-gateway/src/main/java/com/smarttijara/auth/AuthDTOs.java#L74-L84)

### Security Filters and Configuration
- SecurityConfig: Stateless session policy, CSRF via cookie with SPA handler, strict headers, CORS via TenantCorsConfigurationSource, and ordered filter chain.
- JwtAuthFilter: Handles Bearer token extraction, SSE token parameter fallback, tenant mismatch detection, and unauthorized responses.
- Additional filters: Request logging, rate limiting, evolution webhook security, onboarding status, and CSRF cookie emission.

```mermaid
graph TB
SC["SecurityConfig"] --> CS["CSRF Cookie + SPA Handler"]
SC --> SEC["Stateless Session Policy"]
SC --> Hdrs["Strict Headers (HSTS, CSP, Referrer, Permissions)"]
SC --> CORS["CORS via TenantCorsConfigurationSource"]
SC --> Chain["Filter Chain Order"]
Chain --> RL["RateLimitFilter"]
Chain --> RLF["RequestLoggingFilter"]
Chain --> EWS["EvolutionWebhookSecurityFilter"]
Chain --> JAF["JwtAuthFilter"]
Chain --> TCE["TenantContextEnrichmentFilter"]
Chain --> OSF["OnboardingStatusFilter"]
```

**Diagram sources**
- [SecurityConfig.java:48-102](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java#L48-L102)
- [JwtAuthFilter.java:28-180](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L28-L180)
- [TenantContextEnrichmentFilter.java:23-121](file://api-gateway/src/main/java/com/smarttijara/security/TenantContextEnrichmentFilter.java#L23-L121)

**Section sources**
- [SecurityConfig.java:31-107](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java#L31-L107)
- [JwtAuthFilter.java:59-143](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L59-L143)
- [CsrfCookieFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/CsrfCookieFilter.java)
- [SpaCsrfTokenRequestHandler.java](file://api-gateway/src/main/java/com/smarttijara/security/SpaCsrfTokenRequestHandler.java)
- [RequestLoggingFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RequestLoggingFilter.java)
- [RateLimitFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RateLimitFilter.java)
- [OnboardingStatusFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/OnboardingStatusFilter.java)
- [EvolutionWebhookSecurityFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java)

### Password Encoding Strategy
- BCryptPasswordEncoder is configured and used by AuthService to verify and persist passwords securely.

**Section sources**
- [PasswordEncoderConfiguration.java:8-16](file://api-gateway/src/main/java/com/smarttijara/config/PasswordEncoderConfiguration.java#L8-L16)
- [AuthService.java:108-110](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java#L108-L110)

### Integration with Web Widget and AI Service
- Web widget communicates with API Gateway endpoints under /api/auth and expects HttpOnly cookies for session persistence.
- AI service integration occurs via gateway routes; tenant context enrichment ensures downstream services receive tenant headers aligned with the authenticated seller.

**Section sources**
- [AuthController.java:59-87](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L59-L87)
- [TenantContextEnrichmentFilter.java:47-52](file://api-gateway/src/main/java/com/smarttijara/security/TenantContextEnrichmentFilter.java#L47-L52)

## Dependency Analysis
The following diagram highlights key dependencies among authentication and security components:

```mermaid
graph LR
AC["AuthController"] --> AS["AuthService"]
AS --> SR["SellerRepository"]
AS --> SS["SellerService"]
AS --> JU["JwtUtils"]
AS --> AD["AuthDTOs"]
JU --> JBC["JwtBeanConfiguration"]
JBC --> GSP["GatewaySecurityProperties"]
SC["SecurityConfig"] --> JAF["JwtAuthFilter"]
SC --> TCE["TenantContextEnrichmentFilter"]
SC --> PRM["PublicRouteMatcher"]
JAF --> GSP
JAF --> JU
TCE --> GSP
```

**Diagram sources**
- [AuthController.java:20-27](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L20-L27)
- [AuthService.java:36-44](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java#L36-L44)
- [JwtUtils.java:32-35](file://api-gateway/src/main/java/com/smarttijara/security/JwtUtils.java#L32-L35)
- [JwtBeanConfiguration.java:27-31](file://api-gateway/src/main/java/com/smarttijara/config/JwtBeanConfiguration.java#L27-L31)
- [SecurityConfig.java:37-46](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java#L37-L46)
- [JwtAuthFilter.java:42-57](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L42-L57)
- [TenantContextEnrichmentFilter.java:30-31](file://api-gateway/src/main/java/com/smarttijara/security/TenantContextEnrichmentFilter.java#L30-L31)

**Section sources**
- [AuthController.java:20-27](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L20-L27)
- [AuthService.java:36-44](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java#L36-L44)
- [JwtUtils.java:32-35](file://api-gateway/src/main/java/com/smarttijara/security/JwtUtils.java#L32-L35)
- [JwtBeanConfiguration.java:27-31](file://api-gateway/src/main/java/com/smarttijara/config/JwtBeanConfiguration.java#L27-L31)
- [SecurityConfig.java:37-46](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java#L37-L46)
- [JwtAuthFilter.java:42-57](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L42-L57)
- [TenantContextEnrichmentFilter.java:30-31](file://api-gateway/src/main/java/com/smarttijara/security/TenantContextEnrichmentFilter.java#L30-L31)

## Performance Considerations
- Stateless design: No server-side session storage reduces memory footprint and improves horizontal scaling.
- Token TTL: 12-hour access tokens balance usability and security; consider short-lived access tokens with refresh mechanisms for higher security.
- Redis caching: Onboarding state and plan caching reduce database load; ensure Redis availability and latency SLAs.
- Filter ordering: Proper filter placement minimizes unnecessary work and avoids redundant validations.

[No sources needed since this section provides general guidance]

## Troubleshooting Guide
Common issues and resolutions:
- Invalid or expired token: JwtAuthFilter increments invalid_token counter and responds with 401 Unauthorized. Verify token TTL and issuer configuration.
- Tenant header mismatch: 403 Forbidden indicates client-supplied tenant/seller headers conflict with JWT seller ID; align headers or regenerate token.
- Missing Authorization header: Early unauthorized response when Bearer scheme is absent or blank; ensure clients send Authorization: Bearer <token>.
- Registration failures: Compensation logic deletes seller and Redis keys; check database constraints and Redis connectivity.
- Onboarding QR expiry: Status reverts to PENDING_ONBOARDING to allow retry; trigger retry endpoint to restart provisioning.

**Section sources**
- [JwtAuthFilter.java:112-142](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L112-L142)
- [AuthService.java:185-202](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java#L185-L202)
- [AuthService.java:145-168](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java#L145-L168)

## Conclusion
The SmartTijara authentication system leverages JWT for stateless, scalable authorization, backed by Spring Security and Redis for onboarding state. It enforces tenant alignment, provides robust error handling, and integrates cleanly with downstream services through header enrichment. The design balances security, observability, and operational simplicity.

[No sources needed since this section summarizes without analyzing specific files]

## Appendices

### JWT Configuration Properties
- smarttijara.security.jwt.secret: HS256 secret key (rejects example/default values)
- smarttijara.security.jwt.issuer: Expected issuer in JWT
- smarttijara.security.jwt.sellerIdClaim: Claim key for seller identifier
- smarttijara.security.jwt.rolesClaim: Claim key for roles
- smarttijara.security.tenantHeaderName: Header name for tenant ID
- smarttijara.security.sellerHeaderName: Header name for seller ID
- smarttijara.security.requestIdHeaderName: Header name for request ID

**Section sources**
- [GatewaySecurityProperties.java:17-50](file://api-gateway/src/main/java/com/smarttijara/config/GatewaySecurityProperties.java#L17-L50)
- [JwtBeanConfiguration.java:51-69](file://api-gateway/src/main/java/com/smarttijara/config/JwtBeanConfiguration.java#L51-L69)
- [JwtUtils.java:37-53](file://api-gateway/src/main/java/com/smarttijara/security/JwtUtils.java#L37-L53)

### Example Endpoints and Behaviors
- POST /api/auth/register: Creates seller, initializes Redis, generates JWT, starts provisioning.
- POST /api/auth/login: Authenticates and issues JWT.
- GET /api/auth/profile: Returns profile for authenticated seller.
- PUT /api/auth/profile: Updates profile after verifying current password.
- GET/PUT /api/auth/prompt: Manages custom prompt.
- GET/POST /api/auth/whatsapp/onboarding: Retrieves and retries onboarding status.

**Section sources**
- [AuthController.java:28-101](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L28-L101)
- [AuthService.java:116-143](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java#L116-L143)
- [SellerService.java:15-28](file://api-gateway/src/main/java/com/smarttijara/auth/SellerService.java#L15-L28)