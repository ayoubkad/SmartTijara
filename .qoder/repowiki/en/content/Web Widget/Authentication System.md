# Authentication System

<cite>
**Referenced Files in This Document**
- [AuthController.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java)
- [AuthService.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java)
- [AuthDTOs.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthDTOs.java)
- [SellerService.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerService.java)
- [SecurityConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java)
- [JwtAuthFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java)
- [JwtUtils.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtUtils.java)
- [LoginPage.tsx](file://web-widget/app/auth/login/page.tsx)
- [RegisterPage.tsx](file://web-widget/app/auth/register/page.tsx)
- [AuthShell.tsx](file://web-widget/app/auth/_components/auth-shell.tsx)
- [AuthRouteTransition.tsx](file://web-widget/app/auth/_components/auth-route-transition.tsx)
- [AuthLayout.tsx](file://web-widget/app/auth/layout.tsx)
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
This document explains the Authentication System for user registration, login, and onboarding flows. It covers the backend Java Spring Boot authentication services and the frontend Next.js authentication UI, including route protection, redirect logic, session management, JWT token handling, form validation, and security considerations. It also provides usage examples and best practices for building secure and user-friendly authentication experiences.

## Project Structure
The authentication system spans two primary areas:
- Backend (Spring Boot): Controllers, services, DTOs, JWT utilities, and security filters.
- Frontend (Next.js): Login and registration pages, shared auth shell, route transitions, and layout.

```mermaid
graph TB
subgraph "Backend (Spring Boot)"
AC["AuthController.java"]
AS["AuthService.java"]
SD["AuthDTOs.java"]
SS["SellerService.java"]
SC["SecurityConfig.java"]
JF["JwtAuthFilter.java"]
JU["JwtUtils.java"]
end
subgraph "Frontend (Next.js)"
AL["AuthLayout.tsx"]
ART["AuthRouteTransition.tsx"]
ASH["AuthShell.tsx"]
LP["LoginPage.tsx"]
RP["RegisterPage.tsx"]
end
AC --> AS
AS --> SD
AS --> SS
SC --> JF
JF --> JU
AL --> ART
ART --> LP
ART --> RP
LP --> ASH
RP --> ASH
```

**Diagram sources**
- [AuthController.java:1-110](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L1-L110)
- [AuthService.java:1-288](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java#L1-L288)
- [AuthDTOs.java:1-103](file://api-gateway/src/main/java/com/smarttijara/auth/AuthDTOs.java#L1-L103)
- [SellerService.java:1-37](file://api-gateway/src/main/java/com/smarttijara/auth/SellerService.java#L1-L37)
- [SecurityConfig.java:1-107](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java#L1-L107)
- [JwtAuthFilter.java:1-180](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L1-L180)
- [JwtUtils.java:1-98](file://api-gateway/src/main/java/com/smarttijara/security/JwtUtils.java#L1-L98)
- [AuthLayout.tsx:1-7](file://web-widget/app/auth/layout.tsx#L1-L7)
- [AuthRouteTransition.tsx:1-68](file://web-widget/app/auth/_components/auth-route-transition.tsx#L1-L68)
- [AuthShell.tsx:1-282](file://web-widget/app/auth/_components/auth-shell.tsx#L1-L282)
- [LoginPage.tsx:1-207](file://web-widget/app/auth/login/page.tsx#L1-L207)
- [RegisterPage.tsx:1-551](file://web-widget/app/auth/register/page.tsx#L1-L551)

**Section sources**
- [AuthController.java:1-110](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L1-L110)
- [AuthService.java:1-288](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java#L1-L288)
- [AuthDTOs.java:1-103](file://api-gateway/src/main/java/com/smarttijara/auth/AuthDTOs.java#L1-L103)
- [SellerService.java:1-37](file://api-gateway/src/main/java/com/smarttijara/auth/SellerService.java#L1-L37)
- [SecurityConfig.java:1-107](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java#L1-L107)
- [JwtAuthFilter.java:1-180](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L1-L180)
- [JwtUtils.java:1-98](file://api-gateway/src/main/java/com/smarttijara/security/JwtUtils.java#L1-L98)
- [AuthLayout.tsx:1-7](file://web-widget/app/auth/layout.tsx#L1-L7)
- [AuthRouteTransition.tsx:1-68](file://web-widget/app/auth/_components/auth-route-transition.tsx#L1-L68)
- [AuthShell.tsx:1-282](file://web-widget/app/auth/_components/auth-shell.tsx#L1-L282)
- [LoginPage.tsx:1-207](file://web-widget/app/auth/login/page.tsx#L1-L207)
- [RegisterPage.tsx:1-551](file://web-widget/app/auth/register/page.tsx#L1-L551)

## Core Components
- Backend authentication endpoints expose registration, login, profile updates, and WhatsApp onboarding status.
- Services encapsulate business logic for password verification, token generation, and onboarding state management.
- DTOs define request/response contracts for authentication operations.
- Security configuration enforces stateless JWT authentication, CSRF protection, and CORS policies.
- Frontend pages implement form validation, error handling, and onboarding UX with polling and redirects.

**Section sources**
- [AuthController.java:28-108](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L28-L108)
- [AuthService.java:54-147](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java#L54-L147)
- [AuthDTOs.java:11-102](file://api-gateway/src/main/java/com/smarttijara/auth/AuthDTOs.java#L11-L102)
- [SecurityConfig.java:48-105](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java#L48-L105)
- [LoginPage.tsx:43-93](file://web-widget/app/auth/login/page.tsx#L43-L93)
- [RegisterPage.tsx:35-192](file://web-widget/app/auth/register/page.tsx#L35-L192)

## Architecture Overview
The authentication architecture combines a stateless JWT-based backend with a SPA frontend. Requests pass through security filters that validate tokens and enforce tenant headers. Authentication endpoints set HttpOnly cookies containing JWTs. The frontend stores tokens and orchestrates redirects based on onboarding status.

```mermaid
sequenceDiagram
participant Browser as "Browser"
participant FE as "Next.js Pages"
participant API as "AuthController"
participant SVC as "AuthService"
participant JWT as "JwtUtils"
participant DB as "SellerRepository"
participant WA as "WhatsApp Provisioning"
Browser->>FE : Navigate to /auth/login or /auth/register
FE->>API : POST /api/auth/login or /api/auth/register
API->>SVC : Delegate login/register
SVC->>DB : Load/create seller
SVC->>JWT : Generate JWT
JWT-->>SVC : Signed token
SVC->>WA : Initiate onboarding (if applicable)
SVC-->>API : Response with token and status
API-->>Browser : 200/201 with Set-Cookie : jwt=token
Browser->>FE : Redirect based on status (dashboard or onboarding)
```

**Diagram sources**
- [AuthController.java:59-87](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L59-L87)
- [AuthService.java:54-124](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java#L54-L124)
- [JwtUtils.java:37-53](file://api-gateway/src/main/java/com/smarttijara/security/JwtUtils.java#L37-L53)
- [LoginPage.tsx:72-78](file://web-widget/app/auth/login/page.tsx#L72-L78)
- [RegisterPage.tsx:175-182](file://web-widget/app/auth/register/page.tsx#L175-L182)

## Detailed Component Analysis

### Backend Authentication Controller
- Exposes endpoints for profile retrieval/update, prompt management, login, and registration.
- Returns JWT via HttpOnly cookies with secure attributes and sets redirect targets based on onboarding status.

```mermaid
classDiagram
class AuthController {
+getProfile(authenticatedSeller) ProfileResponse
+updateProfile(authenticatedSeller, request) ProfileResponse
+getPrompt(authenticatedSeller) PromptResponse
+updatePrompt(authenticatedSeller, request) ResponseEntity<void>
+register(request) RegisterResponse
+login(request) AuthResponse
+getWhatsAppOnboarding(authenticatedSeller) WhatsAppOnboardingResponse
+retryWhatsAppOnboarding(authenticatedSeller) WhatsAppOnboardingResponse
}
```

**Diagram sources**
- [AuthController.java:28-108](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L28-L108)

**Section sources**
- [AuthController.java:28-108](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L28-L108)

### Authentication Service and Business Logic
- Registration:
  - Normalizes email, checks for existing incomplete onboarding, creates seller, generates token, initializes onboarding state, and starts provisioning.
  - Implements compensation and cleanup on failures.
- Login:
  - Validates credentials, generates token, and determines redirect target based on WhatsApp provisioning status.
- Onboarding:
  - Reads/writes onboarding status and QR data from Redis, with fallback to database.
  - Provides retry mechanism to restart provisioning.

```mermaid
flowchart TD
Start([Registration Entry]) --> Normalize["Normalize email"]
Normalize --> Exists{"Email exists?"}
Exists --> |Yes| Cleanup["Cleanup abandoned PENDING_ONBOARDING if eligible"]
Cleanup --> Proceed["Proceed with creation or block"]
Exists --> |No| Create["Create seller and instance"]
Create --> Token["Generate JWT"]
Token --> RedisInit["Initialize Redis keys and status"]
RedisInit --> Provision["Start WhatsApp provisioning"]
Provision --> Done([Registration Complete])
Proceed --> Block(["Conflict: Email already exists"])
```

**Diagram sources**
- [AuthService.java:54-124](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java#L54-L124)

**Section sources**
- [AuthService.java:54-147](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java#L54-L147)
- [AuthService.java:178-227](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java#L178-L227)

### DTO Contracts
- Defines structured requests/responses for registration, login, onboarding, profile, and prompt operations.
- Enumerates WhatsApp provisioning statuses used across flows.

```mermaid
classDiagram
class AuthDTOs {
<<interface>>
}
class RegisterRequest {
+email : string
+name : string
+password : string
+personalPhone : string
}
class LoginRequest {
+email : string
+password : string
}
class AuthResponse {
+token : string
+sellerId : uuid
+name : string
+whatsappProvisioningStatus : enum
+redirectTo : string
}
class RegisterResponse {
+token : string
+sellerId : uuid
+name : string
+qrCodeBase64 : string
+whatsappProvisioningStatus : enum
+registrationMessage : string
}
class WhatsAppOnboardingResponse {
+status : enum
+qrCodeBase64 : string
+detail : string
}
class ProfileResponse {
+id : uuid
+name : string
+email : string
+personalPhone : string
+plan : enum
+whatsappStatus : enum
}
class UpdateProfileRequest {
+name : string
+personalPhone : string
+currentPassword : string
}
AuthDTOs --> RegisterRequest
AuthDTOs --> LoginRequest
AuthDTOs --> AuthResponse
AuthDTOs --> RegisterResponse
AuthDTOs --> WhatsAppOnboardingResponse
AuthDTOs --> ProfileResponse
AuthDTOs --> UpdateProfileRequest
```

**Diagram sources**
- [AuthDTOs.java:11-102](file://api-gateway/src/main/java/com/smarttijara/auth/AuthDTOs.java#L11-L102)

**Section sources**
- [AuthDTOs.java:11-102](file://api-gateway/src/main/java/com/smarttijara/auth/AuthDTOs.java#L11-L102)

### Security Configuration and JWT Filters
- SecurityConfig:
  - Disables form/basic/logout/rememberMe and sets stateless sessions.
  - Configures CSRF with cookie repository and SPA handler, CORS, headers, and public routes.
  - Enforces authentication for all other requests and adds logging, webhook, JWT, CSRF, tenant enrichment, rate limit, and onboarding filters.
- JwtAuthFilter:
  - Extracts Bearer token from an explicit Authorization header for non-browser clients or the HttpOnly JWT cookie.
  - Decodes JWT, validates tenant headers, builds authentication principal, and continues filter chain.
  - Writes standardized unauthorized responses on errors.
- JwtUtils:
  - Generates signed JWT with issuer, issued-at, expiry, subject, seller ID, and roles.
  - Decodes JWT and extracts seller ID and roles.

```mermaid
sequenceDiagram
participant Client as "Client"
participant Sec as "SecurityConfig"
participant JwtF as "JwtAuthFilter"
participant JwtU as "JwtUtils"
participant Chain as "Filter Chain"
Client->>Sec : HTTP Request
Sec->>JwtF : Add JwtAuthFilter before UsernamePasswordAuthenticationFilter
JwtF->>JwtF : Extract Authorization header or SSE token
JwtF->>JwtU : Decode JWT
JwtU-->>JwtF : AuthenticatedSeller (id, name, roles)
JwtF->>JwtF : Validate tenant headers
JwtF->>Chain : Continue with authenticated context
Chain-->>Client : Response
```

**Diagram sources**
- [SecurityConfig.java:48-105](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java#L48-L105)
- [JwtAuthFilter.java:74-143](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L74-L143)
- [JwtUtils.java:55-63](file://api-gateway/src/main/java/com/smarttijara/security/JwtUtils.java#L55-L63)

**Section sources**
- [SecurityConfig.java:48-105](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java#L48-L105)
- [JwtAuthFilter.java:59-143](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L59-L143)
- [JwtUtils.java:37-63](file://api-gateway/src/main/java/com/smarttijara/security/JwtUtils.java#L37-L63)

### Frontend Authentication Pages and Shell

#### Login Page
- Implements client-side validation for email format and password presence.
- Submits credentials to backend, retains only non-sensitive seller metadata; authentication uses the HttpOnly cookie, and redirects based on server-provided redirect target.
- Parses error details to show field-specific or general errors.

```mermaid
flowchart TD
Enter([User enters credentials]) --> Validate["Validate email format and password length"]
Validate --> Valid{"Valid?"}
Valid --> |No| ShowError["Show validation error"]
Valid --> |Yes| Submit["POST /api/auth/login"]
Submit --> Success{"HTTP 200/201?"}
Success --> |Yes| Store["Store token in auth storage"]
Store --> Redirect["Navigate to redirectTo or dashboard/products"]
Success --> |No| ParseErr["Parse error detail and show field/general error"]
```

**Diagram sources**
- [LoginPage.tsx:53-93](file://web-widget/app/auth/login/page.tsx#L53-L93)

**Section sources**
- [LoginPage.tsx:43-93](file://web-widget/app/auth/login/page.tsx#L43-L93)

#### Registration Page
- Collects name, email, password, and personal phone; normalizes inputs.
- Submits registration request and retains only non-sensitive seller metadata upon success.
- Polls onboarding status periodically until terminal state (READY, FAILED, DISCONNECTED).
- Handles retry onboarding and redirects to dashboard upon completion.

```mermaid
sequenceDiagram
participant User as "User"
participant FE as "RegisterPage"
participant API as "AuthController"
participant SVC as "AuthService"
participant WA as "WhatsApp Provisioning"
User->>FE : Fill form and submit
FE->>API : POST /api/auth/register
API->>SVC : Register
SVC-->>API : RegisterResponse (token, status)
API-->>FE : 201 with Set-Cookie
FE->>FE : Store token and render onboarding UI
loop Poll onboarding status
FE->>API : GET /api/whatsapp/onboarding/ : id
API->>SVC : Get onboarding status
SVC-->>API : Status and QR
API-->>FE : Status response
end
alt Terminal status READY
FE->>FE : Redirect to /dashboard/products
else FAILED/DISCONNECTED
FE->>FE : Show retry button
end
```

**Diagram sources**
- [RegisterPage.tsx:162-192](file://web-widget/app/auth/register/page.tsx#L162-L192)
- [RegisterPage.tsx:88-135](file://web-widget/app/auth/register/page.tsx#L88-L135)
- [RegisterPage.tsx:297-312](file://web-widget/app/auth/register/page.tsx#L297-L312)

**Section sources**
- [RegisterPage.tsx:35-192](file://web-widget/app/auth/register/page.tsx#L35-L192)
- [RegisterPage.tsx:194-241](file://web-widget/app/auth/register/page.tsx#L194-L241)
- [RegisterPage.tsx:297-312](file://web-widget/app/auth/register/page.tsx#L297-L312)

#### Auth Shell and Route Transition
- AuthShell provides a responsive layout with branding, feature highlights, and animated transitions.
- AuthRouteTransition animates navigation between login and register routes.
- AuthLayout wraps child routes with the transition component.

```mermaid
graph LR
AL["AuthLayout.tsx"] --> ART["AuthRouteTransition.tsx"]
ART --> LP["LoginPage.tsx"]
ART --> RP["RegisterPage.tsx"]
LP --> ASH["AuthShell.tsx"]
RP --> ASH
```

**Diagram sources**
- [AuthLayout.tsx:4-6](file://web-widget/app/auth/layout.tsx#L4-L6)
- [AuthRouteTransition.tsx:36-67](file://web-widget/app/auth/_components/auth-route-transition.tsx#L36-L67)
- [AuthShell.tsx:164-282](file://web-widget/app/auth/_components/auth-shell.tsx#L164-L282)

**Section sources**
- [AuthLayout.tsx:1-7](file://web-widget/app/auth/layout.tsx#L1-L7)
- [AuthRouteTransition.tsx:1-68](file://web-widget/app/auth/_components/auth-route-transition.tsx#L1-L68)
- [AuthShell.tsx:1-282](file://web-widget/app/auth/_components/auth-shell.tsx#L1-L282)

## Dependency Analysis
- Backend:
  - AuthController depends on AuthService and SellerService.
  - AuthService depends on JwtUtils, repositories, Redis template, and provisioning services.
  - SecurityConfig wires JwtAuthFilter and other filters into the filter chain.
- Frontend:
  - Pages depend on shared components (AuthShell, AuthRouteTransition) and API utilities.
  - Pages orchestrate redirects and polling based on backend responses.

```mermaid
graph TB
AC["AuthController"] --> AS["AuthService"]
AC --> SSvc["SellerService"]
AS --> JU["JwtUtils"]
SC["SecurityConfig"] --> JF["JwtAuthFilter"]
JF --> JU
LP["LoginPage.tsx"] --> ASH["AuthShell.tsx"]
RP["RegisterPage.tsx"] --> ASH
AL["AuthLayout.tsx"] --> ART["AuthRouteTransition.tsx"]
ART --> LP
ART --> RP
```

**Diagram sources**
- [AuthController.java:25-26](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L25-L26)
- [AuthService.java:45-52](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java#L45-L52)
- [SecurityConfig.java:48-105](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java#L48-L105)
- [JwtAuthFilter.java:28-57](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L28-L57)
- [LoginPage.tsx:15-15](file://web-widget/app/auth/login/page.tsx#L15-L15)
- [RegisterPage.tsx:26-10](file://web-widget/app/auth/register/page.tsx#L26-L10)
- [AuthLayout.tsx:4-5](file://web-widget/app/auth/layout.tsx#L4-L5)
- [AuthRouteTransition.tsx:36-49](file://web-widget/app/auth/_components/auth-route-transition.tsx#L36-L49)

**Section sources**
- [AuthController.java:25-26](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L25-L26)
- [AuthService.java:45-52](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java#L45-L52)
- [SecurityConfig.java:48-105](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java#L48-L105)
- [JwtAuthFilter.java:28-57](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L28-L57)
- [LoginPage.tsx:15-15](file://web-widget/app/auth/login/page.tsx#L15-L15)
- [RegisterPage.tsx:26-10](file://web-widget/app/auth/register/page.tsx#L26-L10)
- [AuthLayout.tsx:4-5](file://web-widget/app/auth/layout.tsx#L4-L5)
- [AuthRouteTransition.tsx:36-49](file://web-widget/app/auth/_components/auth-route-transition.tsx#L36-L49)

## Performance Considerations
- Stateless JWT authentication reduces server-side session overhead.
- Redis-backed onboarding state minimizes database load and supports polling.
- Frontend uses interval polling with abort controllers to avoid memory leaks and redundant requests.
- Use prefetching for smooth navigation after successful onboarding.

[No sources needed since this section provides general guidance]

## Troubleshooting Guide
- Login fails with credential errors:
  - Verify email normalization and password encoding match expectations.
  - Check tenant header mismatch errors and ensure client supplies correct seller/tenant headers.
- Registration blocks with conflict:
  - Existing incomplete onboarding is cleaned up automatically; otherwise, handle email already exists.
- Onboarding stuck or QR expired:
  - Use retry endpoint to reset and reinitialize provisioning.
  - Monitor Redis keys for status and QR updates.
- Frontend errors:
  - Parse error details to distinguish field-specific vs general errors.
  - Ensure polling is cleared on unmount to prevent stale updates.

**Section sources**
- [AuthService.java:58-71](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java#L58-L71)
- [JwtAuthFilter.java:114-125](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L114-L125)
- [RegisterPage.tsx:194-241](file://web-widget/app/auth/register/page.tsx#L194-L241)
- [LoginPage.tsx:29-41](file://web-widget/app/auth/login/page.tsx#L29-L41)

## Conclusion
The Authentication System integrates a robust backend with Spring Boot and a polished frontend with Next.js. It emphasizes security through stateless JWT authentication, strong validation, and resilient onboarding flows. The frontend provides a seamless user experience with transitions, polling, and clear error messaging, while the backend ensures consistent session management and tenant isolation.

[No sources needed since this section summarizes without analyzing specific files]

## Appendices

### Usage Examples

- Login flow
  - Navigate to the login page, fill credentials, submit, and observe redirect behavior based on onboarding status.
  - Example reference: [LoginPage.tsx:43-93](file://web-widget/app/auth/login/page.tsx#L43-L93), [AuthController.java:74-87](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L74-L87), [AuthService.java:126-147](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java#L126-L147)

- Registration flow
  - Submit registration form, receive token, and monitor onboarding status until terminal state.
  - Example reference: [RegisterPage.tsx:162-192](file://web-widget/app/auth/register/page.tsx#L162-L192), [AuthController.java:59-72](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L59-L72), [AuthService.java:54-124](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java#L54-L124)

- Route protection pattern
  - All non-public routes are authenticated; tenant headers are validated by the JWT filter.
  - Example reference: [SecurityConfig.java:88-95](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java#L88-L95), [JwtAuthFilter.java:114-125](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L114-L125)

- JWT token management
  - Tokens are generated with issuer, expiry, and roles; decoded for authentication and tenant validation.
  - Example reference: [JwtUtils.java:37-63](file://api-gateway/src/main/java/com/smarttijara/security/JwtUtils.java#L37-L63)

- Form validation and error handling
  - Frontend validates inputs and parses backend error details for user feedback.
  - Example reference: [LoginPage.tsx:25-41](file://web-widget/app/auth/login/page.tsx#L25-L41), [RegisterPage.tsx:147-154](file://web-widget/app/auth/register/page.tsx#L147-L154)

### Security Best Practices
- Use HTTPS and secure cookie attributes for JWT storage.
- Enforce tenant header validation to prevent cross-tenant access.
- Apply CSRF protection for state-changing operations.
- Limit password reuse and enforce strong password policies.
- Regularly rotate secrets and review token lifetimes.

[No sources needed since this section provides general guidance]