# Authentication Flows & User Management

<cite>
**Referenced Files in This Document**
- [AuthController.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java)
- [AuthService.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java)
- [AuthDTOs.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthDTOs.java)
- [Seller.java](file://api-gateway/src/main/java/com/smarttijara/auth/Seller.java)
- [SellerService.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerService.java)
- [JwtUtils.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtUtils.java)
- [JwtAuthFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java)
- [AuthenticatedSeller.java](file://api-gateway/src/main/java/com/smarttijara/security/AuthenticatedSeller.java)
- [InvalidLoginPasswordException.java](file://api-gateway/src/main/java/com/smarttijara/auth/InvalidLoginPasswordException.java)
- [UnknownLoginAccountException.java](file://api-gateway/src/main/java/com/smarttijara/auth/UnknownLoginAccountException.java)
- [SellerAlreadyExistsException.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerAlreadyExistsException.java)
- [RegistrationFailedException.java](file://api-gateway/src/main/java/com/smarttijara/auth/RegistrationFailedException.java)
- [UpdatePromptRequest.java](file://api-gateway/src/main/java/com/smarttijara/auth/UpdatePromptRequest.java)
- [PromptResponse.java](file://api-gateway/src/main/java/com/smarttijara/auth/PromptResponse.java)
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
This document explains the authentication and user management system for sellers in the SmartTijara platform. It covers the complete lifecycle from registration and login to profile management and session handling. It also documents the AuthController endpoints for registration, login, profile retrieval and updates, custom prompt management, and WhatsApp onboarding. The document details request/response structures, validation rules, token issuance via cookies, error handling, and security controls including JWT decoding, tenant checks, and access control integration.

## Project Structure
The authentication subsystem is primarily implemented in the api-gateway module under the auth and security packages. Key components include:
- Controllers: AuthController exposes endpoints for authentication and user management.
- Services: AuthService orchestrates registration, login, profile updates, and WhatsApp onboarding. SellerService manages custom prompts.
- DTOs and Entities: AuthDTOs defines request/response structures; Seller entity persists seller data.
- Security: JwtUtils generates and decodes JWTs; JwtAuthFilter enforces authentication and tenant checks.

```mermaid
graph TB
subgraph "Auth Package"
AC["AuthController"]
AS["AuthService"]
SS["SellerService"]
DTO["AuthDTOs"]
SELL["Seller"]
UPR["UpdatePromptRequest"]
PR["PromptResponse"]
end
subgraph "Security Package"
JU["JwtUtils"]
JAF["JwtAuthFilter"]
ASL["AuthenticatedSeller"]
end
AC --> AS
AC --> SS
AS --> JU
AS --> SELL
SS --> SELL
JAF --> JU
JAF --> ASL
DTO --> SELL
UPR --> SS
PR --> SS
```

**Diagram sources**
- [AuthController.java:20-110](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L20-L110)
- [AuthService.java:18-222](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java#L18-L222)
- [SellerService.java:9-37](file://api-gateway/src/main/java/com/smarttijara/auth/SellerService.java#L9-L37)
- [AuthDTOs.java:9-86](file://api-gateway/src/main/java/com/smarttijara/auth/AuthDTOs.java#L9-L86)
- [Seller.java:25-134](file://api-gateway/src/main/java/com/smarttijara/auth/Seller.java#L25-L134)
- [JwtUtils.java:26-98](file://api-gateway/src/main/java/com/smarttijara/security/JwtUtils.java#L26-L98)
- [JwtAuthFilter.java:28-180](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L28-L180)
- [AuthenticatedSeller.java:6-7](file://api-gateway/src/main/java/com/smarttijara/security/AuthenticatedSeller.java#L6-L7)
- [UpdatePromptRequest.java:5-8](file://api-gateway/src/main/java/com/smarttijara/auth/UpdatePromptRequest.java#L5-L8)
- [PromptResponse.java:3-4](file://api-gateway/src/main/java/com/smarttijara/auth/PromptResponse.java#L3-L4)

**Section sources**
- [AuthController.java:20-110](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L20-L110)
- [AuthService.java:18-222](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java#L18-L222)
- [SellerService.java:9-37](file://api-gateway/src/main/java/com/smarttijara/auth/SellerService.java#L9-L37)
- [AuthDTOs.java:9-86](file://api-gateway/src/main/java/com/smarttijara/auth/AuthDTOs.java#L9-L86)
- [Seller.java:25-134](file://api-gateway/src/main/java/com/smarttijara/auth/Seller.java#L25-L134)
- [JwtUtils.java:26-98](file://api-gateway/src/main/java/com/smarttijara/security/JwtUtils.java#L26-L98)
- [JwtAuthFilter.java:28-180](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L28-L180)
- [AuthenticatedSeller.java:6-7](file://api-gateway/src/main/java/com/smarttijara/security/AuthenticatedSeller.java#L6-L7)
- [UpdatePromptRequest.java:5-8](file://api-gateway/src/main/java/com/smarttijara/auth/UpdatePromptRequest.java#L5-L8)
- [PromptResponse.java:3-4](file://api-gateway/src/main/java/com/smarttijara/auth/PromptResponse.java#L3-L4)

## Core Components
- AuthController: Exposes endpoints for registration, login, profile retrieval/update, custom prompt retrieval/update, and WhatsApp onboarding.
- AuthService: Implements registration, login, profile update, and WhatsApp onboarding workflows; integrates JWT generation and Redis-backed state.
- SellerService: Manages custom prompts per seller.
- AuthDTOs: Defines request/response records and enums for WhatsApp provisioning status.
- Seller Entity: Persists seller data including credentials, plan, and WhatsApp fields.
- Security Utilities: JwtUtils handles token generation/decoding; JwtAuthFilter enforces authentication and tenant header validation.

**Section sources**
- [AuthController.java:20-110](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L20-L110)
- [AuthService.java:18-222](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java#L18-L222)
- [SellerService.java:9-37](file://api-gateway/src/main/java/com/smarttijara/auth/SellerService.java#L9-L37)
- [AuthDTOs.java:9-86](file://api-gateway/src/main/java/com/smarttijara/auth/AuthDTOs.java#L9-L86)
- [Seller.java:25-134](file://api-gateway/src/main/java/com/smarttijara/auth/Seller.java#L25-L134)
- [JwtUtils.java:26-98](file://api-gateway/src/main/java/com/smarttijara/security/JwtUtils.java#L26-L98)
- [JwtAuthFilter.java:28-180](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L28-L180)

## Architecture Overview
The authentication architecture centers on JWT-based session management with cookie-based token delivery for browser clients. Registration and login produce signed JWTs stored in HttpOnly cookies. Controllers delegate to services that interact with repositories and external provisioning systems. Security filters enforce authentication and tenant alignment.

```mermaid
sequenceDiagram
participant C as "Client"
participant AC as "AuthController"
participant AS as "AuthService"
participant JU as "JwtUtils"
participant SR as "SellerRepository"
participant RT as "StringRedisTemplate"
rect rgb(255,255,255)
Note over C,AC : Registration Flow
C->>AC : POST /api/auth/register
AC->>AS : register(RegisterRequest)
AS->>SR : createSeller(...)
AS->>JU : generateToken(...)
AS->>RT : initialize onboarding keys
AS-->>AC : RegisterResponse {token, qr, status}
AC-->>C : 201 Created + Set-Cookie : jwt=...
end
rect rgb(255,255,255)
Note over C,AC : Login Flow
C->>AC : POST /api/auth/login
AC->>AS : login(LoginRequest)
AS->>SR : findByEmail(email)
AS->>JU : generateToken(...)
AS-->>AC : AuthResponse {token}
AC-->>C : 200 OK + Set-Cookie : jwt=...
end
```

**Diagram sources**
- [AuthController.java:59-87](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L59-L87)
- [AuthService.java:45-114](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java#L45-L114)
- [JwtUtils.java:37-53](file://api-gateway/src/main/java/com/smarttijara/security/JwtUtils.java#L37-L53)
- [Seller.java:25-134](file://api-gateway/src/main/java/com/smarttijara/auth/Seller.java#L25-L134)

## Detailed Component Analysis

### AuthController Endpoints
- POST /api/auth/register
  - Accepts RegisterRequest with email, name, password, optional personal phone.
  - Returns RegisterResponse with token, sellerId, name, optional QR, provisioning status, and registration message.
  - Sets HttpOnly, SameSite=Lax, path=/ cookie named jwt with 12-hour maxAge.
- POST /api/auth/login
  - Accepts LoginRequest with email and password.
  - Returns AuthResponse with token, sellerId, name.
  - Sets jwt cookie identical to registration.
- GET /api/auth/profile
  - Requires authentication; returns ProfileResponse with id, name, email, personalPhone, plan.
- PUT /api/auth/profile
  - Requires authentication; accepts UpdateProfileRequest with name, personalPhone, currentPassword.
  - Validates currentPassword against stored hash; normalizes and saves personalPhone.
  - Returns updated ProfileResponse.
- GET /api/auth/prompt
  - Returns PromptResponse containing seller’s custom prompt (empty string if null).
- PUT /api/auth/prompt
  - Updates seller’s custom prompt; trims input; saves null if empty.
- GET /api/auth/whatsapp/onboarding
  - Returns WhatsAppOnboardingResponse with status, optional QR, and detail message.
- POST /api/auth/whatsapp/onboarding/retry
  - Resets onboarding state if not ready and restarts provisioning; returns updated onboarding status.

**Section sources**
- [AuthController.java:28-101](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L28-L101)
- [AuthDTOs.java:11-86](file://api-gateway/src/main/java/com/smarttijara/auth/AuthDTOs.java#L11-L86)
- [SellerService.java:15-28](file://api-gateway/src/main/java/com/smarttijara/auth/SellerService.java#L15-L28)

### AuthService Implementation Patterns
- Registration
  - Normalizes email, ensures uniqueness, creates seller with hashed password, initializes Redis keys for plan, name, status, instance, and QR/error placeholders, generates JWT, and starts WhatsApp provisioning asynchronously.
  - On failure, compensates by deleting seller and cleaning Redis keys.
- Login
  - Normalizes email, validates credentials, generates JWT.
- Profile Update
  - Validates currentPassword, normalizes and updates name and personalPhone, saves to repository, invalidates cached name.
- WhatsApp Onboarding
  - Reads status and QR from Redis, derives detail messages for disconnected/failed/expired scenarios, and supports retry by resetting state and re-provisioning.

```mermaid
flowchart TD
Start([Entry: register]) --> Normalize["Normalize email"]
Normalize --> Exists{"Seller exists?"}
Exists --> |Yes| ThrowExists["Throw SellerAlreadyExistsException"]
Exists --> |No| CreateSeller["Create seller with hashed password"]
CreateSeller --> InitRedis["Initialize Redis keys:<br/>plan, name, status=PENDING_ONBOARDING,<br/>instance, clear qr/error"]
InitRedis --> GenToken["Generate JWT"]
GenToken --> Provision["Start WhatsApp provisioning"]
Provision --> ProvisionOk{"Provisioning started?"}
ProvisionOk --> |Yes| ReturnReg["Return RegisterResponse with token,<br/>status=PENDING_ONBOARDING,<br/>message accepted"]
ProvisionOk --> |No| MarkFailed["Mark status=FAILED and set error"]
MarkFailed --> ReturnReg
ThrowExists --> End([Exit])
ReturnReg --> End
```

**Diagram sources**
- [AuthService.java:45-101](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java#L45-L101)

**Section sources**
- [AuthService.java:45-222](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java#L45-L222)

### DTOs and Request/Response Structures
- RegisterRequest
  - Fields: email (required, email format), name (required), password (required, min length 8), personalPhone (optional).
- LoginRequest
  - Fields: email (required), password (required).
- AuthResponse
  - Fields: token, sellerId, name.
- RegisterResponse
  - Fields: token, sellerId, name, qrCodeBase64 (optional), whatsappProvisioningStatus, registrationMessage.
- ProfileResponse
  - Fields: id, name, email, personalPhone, plan.
  - Factory: fromEntity(Seller).
- UpdateProfileRequest
  - Fields: name (required), personalPhone (optional), currentPassword (optional).
- WhatsAppProvisioningStatus
  - Enum values: PENDING_ONBOARDING, PENDING, PROVISIONING, READY, AWAITING_SCAN, DISCONNECTED, FAILED.
- WhatsAppOnboardingResponse
  - Fields: status, qrCodeBase64 (optional), detail (optional).
- UpdatePromptRequest
  - Fields: customPrompt (max length 2000).
- PromptResponse
  - Fields: customPrompt.

Validation highlights:
- Email constraints on RegisterRequest and LoginRequest.
- Password minimum length on RegisterRequest.
- Size constraints on UpdateProfileRequest and UpdatePromptRequest.

**Section sources**
- [AuthDTOs.java:11-86](file://api-gateway/src/main/java/com/smarttijara/auth/AuthDTOs.java#L11-L86)
- [UpdatePromptRequest.java:5-8](file://api-gateway/src/main/java/com/smarttijara/auth/UpdatePromptRequest.java#L5-L8)
- [PromptResponse.java:3-4](file://api-gateway/src/main/java/com/smarttijara/auth/PromptResponse.java#L3-L4)

### Token Issuance and Session Handling
- Token generation
  - HS256-signed JWT with issuer, issuedAt, expiresAt (12 hours), subject, sellerId claim, roles claim.
- Cookie delivery
  - Both register and login endpoints set a Set-Cookie header with:
    - Name: jwt
    - HttpOnly: true
    - SameSite: Lax
    - Path: /
    - Max-Age: 12 hours
- Access control integration
  - JwtAuthFilter extracts Bearer token from an explicit Authorization header for non-browser clients or the HttpOnly JWT cookie, decodes via JwtUtils, validates tenant headers, and populates SecurityContext with AuthenticatedSeller.

```mermaid
sequenceDiagram
participant F as "JwtAuthFilter"
participant R as "HttpServletRequest"
participant JU as "JwtUtils"
participant SC as "SecurityContext"
F->>R : Read Authorization header or SSE token
alt Missing token
F-->>R : 401 Unauthorized
else Valid Bearer token
F->>JU : decode(token)
JU-->>F : AuthenticatedSeller
F->>F : Validate tenant headers
alt Tenant mismatch
F-->>R : 403 Forbidden
else Valid
F->>SC : Set Authentication(AuthenticatedSeller)
F-->>R : Continue filter chain
end
end
```

**Diagram sources**
- [JwtAuthFilter.java:74-143](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L74-L143)
- [JwtUtils.java:55-63](file://api-gateway/src/main/java/com/smarttijara/security/JwtUtils.java#L55-L63)
- [AuthenticatedSeller.java:6-7](file://api-gateway/src/main/java/com/smarttijara/security/AuthenticatedSeller.java#L6-L7)

**Section sources**
- [AuthController.java:62-86](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L62-L86)
- [JwtUtils.java:37-53](file://api-gateway/src/main/java/com/smarttijara/security/JwtUtils.java#L37-L53)
- [JwtAuthFilter.java:74-143](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L74-L143)

### Profile Management and Custom Prompts
- Profile retrieval
  - Fetches seller by authenticated ID and returns ProfileResponse.
- Profile update
  - Validates currentPassword, trims and normalizes name, normalizes personalPhone, persists, and invalidates cached name.
- Custom prompts
  - Retrieve: returns empty string if no prompt set.
  - Update: trims input, stores null if empty, otherwise stores trimmed prompt.

```mermaid
flowchart TD
Start([Entry: updateProfile]) --> Load["Load seller by ID"]
Load --> ValidatePass{"currentPassword provided?"}
ValidatePass --> |Yes| CheckPass["Verify password matches"]
CheckPass --> |No| ThrowInvalid["Throw InvalidLoginPasswordException"]
ValidatePass --> |No| Next["Proceed"]
Next --> TrimName["Trim name"]
TrimName --> NormalizePhone["Normalize personalPhone"]
NormalizePhone --> Save["Save seller"]
Save --> Invalidate["Delete cached name key"]
Invalidate --> Return["Return ProfileResponse"]
ThrowInvalid --> End([Exit])
Return --> End
```

**Diagram sources**
- [AuthService.java:122-143](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java#L122-L143)
- [SellerService.java:22-28](file://api-gateway/src/main/java/com/smarttijara/auth/SellerService.java#L22-L28)

**Section sources**
- [AuthService.java:116-143](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java#L116-L143)
- [SellerService.java:15-28](file://api-gateway/src/main/java/com/smarttijara/auth/SellerService.java#L15-L28)

### WhatsApp Onboarding Workflows
- Status retrieval
  - Reads status and QR from Redis; derives detail messages for READY, AWAITING_SCAN (with fallback), DISCONNECTED, and FAILED states.
- Retry mechanism
  - Resets onboarding state unless already READY, then restarts provisioning and returns updated status.

```mermaid
sequenceDiagram
participant C as "Client"
participant AC as "AuthController"
participant AS as "AuthService"
participant RT as "Redis"
participant WP as "WhatsAppProvisioningService"
C->>AC : GET /api/auth/whatsapp/onboarding
AC->>AS : getWhatsAppOnboarding(sellerId)
AS->>RT : Get status, qr, error
AS-->>AC : WhatsAppOnboardingResponse
AC-->>C : {status, qr?, detail?}
C->>AC : POST /api/auth/whatsapp/onboarding/retry
AC->>AS : retryWhatsAppProvisioning(sellerId)
AS->>WP : provisionSellerInstance(...)
AS-->>AC : WhatsAppOnboardingResponse
AC-->>C : {status, qr?, detail?}
```

**Diagram sources**
- [AuthController.java:89-101](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L89-L101)
- [AuthService.java:145-183](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java#L145-L183)

**Section sources**
- [AuthService.java:145-183](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java#L145-L183)
- [AuthDTOs.java:74-84](file://api-gateway/src/main/java/com/smarttijara/auth/AuthDTOs.java#L74-L84)

### Authentication Security Patterns
- Input validation
  - DTOs enforce presence and size constraints; exceptions are thrown for invalid inputs.
- Password handling
  - PasswordEncoder is used during registration and login verification.
- Token security
  - HS256 JWT with fixed TTL; HttpOnly cookies mitigate XSS; SameSite=Lax balances CSRF protection with cross-site usage.
- Tenant isolation
  - JwtAuthFilter validates tenant headers against the JWT sellerId to prevent cross-tenant access.
- Access control
  - AuthenticatedSeller is injected into controller methods via @AuthenticationPrincipal; unauthorized access is rejected with 401.

**Section sources**
- [AuthDTOs.java:11-23](file://api-gateway/src/main/java/com/smarttijara/auth/AuthDTOs.java#L11-L23)
- [AuthService.java:103-114](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java#L103-L114)
- [JwtAuthFilter.java:112-142](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L112-L142)
- [AuthenticatedSeller.java:6-7](file://api-gateway/src/main/java/com/smarttijara/security/AuthenticatedSeller.java#L6-L7)

## Dependency Analysis
The following diagram shows key dependencies among authentication components:

```mermaid
classDiagram
class AuthController {
+register(RegisterRequest)
+login(LoginRequest)
+getProfile(AuthenticatedSeller)
+updateProfile(AuthenticatedSeller, UpdateProfileRequest)
+getPrompt(AuthenticatedSeller)
+updatePrompt(AuthenticatedSeller, UpdatePromptRequest)
+getWhatsAppOnboarding(AuthenticatedSeller)
+retryWhatsAppOnboarding(AuthenticatedSeller)
}
class AuthService {
+register(RegisterRequest)
+login(LoginRequest)
+getProfile(UUID)
+updateProfile(UUID, UpdateProfileRequest)
+getWhatsAppOnboarding(UUID)
+retryWhatsAppProvisioning(UUID)
}
class SellerService {
+getCustomPrompt(UUID)
+updateCustomPrompt(UUID, String)
}
class JwtUtils {
+generateToken(UUID, String, Set~String~)
+decode(String) AuthenticatedSeller
}
class JwtAuthFilter {
+doFilterInternal(...)
}
class AuthenticatedSeller
class Seller
AuthController --> AuthService : "delegates"
AuthController --> SellerService : "delegates"
AuthService --> JwtUtils : "generates/decodes tokens"
AuthService --> Seller : "persists"
JwtAuthFilter --> JwtUtils : "decodes tokens"
JwtAuthFilter --> AuthenticatedSeller : "populates"
```

**Diagram sources**
- [AuthController.java:20-110](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L20-L110)
- [AuthService.java:18-222](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java#L18-L222)
- [SellerService.java:9-37](file://api-gateway/src/main/java/com/smarttijara/auth/SellerService.java#L9-L37)
- [JwtUtils.java:26-98](file://api-gateway/src/main/java/com/smarttijara/security/JwtUtils.java#L26-L98)
- [JwtAuthFilter.java:28-180](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L28-L180)
- [AuthenticatedSeller.java:6-7](file://api-gateway/src/main/java/com/smarttijara/security/AuthenticatedSeller.java#L6-L7)
- [Seller.java:25-134](file://api-gateway/src/main/java/com/smarttijara/auth/Seller.java#L25-L134)

**Section sources**
- [AuthController.java:20-110](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L20-L110)
- [AuthService.java:18-222](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java#L18-L222)
- [SellerService.java:9-37](file://api-gateway/src/main/java/com/smarttijara/auth/SellerService.java#L9-L37)
- [JwtUtils.java:26-98](file://api-gateway/src/main/java/com/smarttijara/security/JwtUtils.java#L26-L98)
- [JwtAuthFilter.java:28-180](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L28-L180)
- [AuthenticatedSeller.java:6-7](file://api-gateway/src/main/java/com/smarttijara/security/AuthenticatedSeller.java#L6-L7)
- [Seller.java:25-134](file://api-gateway/src/main/java/com/smarttijara/auth/Seller.java#L25-L134)

## Performance Considerations
- Token TTL and caching
  - 12-hour token TTL reduces refresh frequency; Redis caches plan and name for quick reads.
- Redis operations
  - Minimal key mutations during onboarding; QR and error keys are cleared or reset as needed.
- Validation overhead
  - DTO validation occurs before service calls; password hashing is handled by Spring Security encoder.
- Concurrency
  - Registration uses atomic creation and compensation; retries reset state to avoid inconsistent states.

[No sources needed since this section provides general guidance]

## Troubleshooting Guide
Common errors and resolutions:
- Registration failures
  - Duplicate email triggers SellerAlreadyExistsException; check email normalization and uniqueness constraints.
  - Database or Redis failures trigger RegistrationFailedException; compensation cleans up partial state.
- Login failures
  - Unknown account triggers UnknownLoginAccountException; verify email normalization.
  - Incorrect password triggers InvalidLoginPasswordException; confirm credential matching.
- Profile update failures
  - Wrong currentPassword triggers InvalidLoginPasswordException; ensure currentPassword is provided and matches.
- WhatsApp onboarding issues
  - FAILED status indicates provisioning startup error; detail message is stored in Redis error key.
  - DISCONNECTED status suggests re-provisioning via retry endpoint.
  - AWAITING_SCAN with missing QR falls back to PENDING_ONBOARDING to allow recovery.

**Section sources**
- [SellerAlreadyExistsException.java:3-8](file://api-gateway/src/main/java/com/smarttijara/auth/SellerAlreadyExistsException.java#L3-L8)
- [RegistrationFailedException.java:3-8](file://api-gateway/src/main/java/com/smarttijara/auth/RegistrationFailedException.java#L3-L8)
- [UnknownLoginAccountException.java:3-8](file://api-gateway/src/main/java/com/smarttijara/auth/UnknownLoginAccountException.java#L3-L8)
- [InvalidLoginPasswordException.java:3-8](file://api-gateway/src/main/java/com/smarttijara/auth/InvalidLoginPasswordException.java#L3-L8)
- [AuthService.java:84-91](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java#L84-L91)
- [AuthService.java:161-165](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java#L161-L165)

## Conclusion
The authentication subsystem provides a robust, cookie-based JWT session model with strong validation, tenant-aware access control, and integrated WhatsApp onboarding. Registration and login securely establish sessions, while profile and prompt management enable seller customization. The design emphasizes resilience through Redis-backed state and compensation on failures, ensuring consistent user experiences across onboarding and daily operations.

[No sources needed since this section summarizes without analyzing specific files]