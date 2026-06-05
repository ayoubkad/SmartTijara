# Authentication API

<cite>
**Referenced Files in This Document**
- [AuthController.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java)
- [AuthService.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java)
- [AuthDTOs.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthDTOs.java)
- [SellerService.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerService.java)
- [Seller.java](file://api-gateway/src/main/java/com/smarttijara/auth/Seller.java)
- [SecurityConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java)
- [JwtBeanConfiguration.java](file://api-gateway/src/main/java/com/smarttijara/config/JwtBeanConfiguration.java)
- [JwtAuthFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java)
- [ApiProblemFactory.java](file://api-gateway/src/main/java/com/smarttijara/exception/ApiProblemFactory.java)
- [ApiErrorCode.java](file://api-gateway/src/main/java/com/smarttijara/exception/ApiErrorCode.java)
- [GlobalExceptionHandler.java](file://api-gateway/src/main/java/com/smarttijara/exception/GlobalExceptionHandler.java)
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [api.ts](file://web-widget/lib/api.ts)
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
This document provides comprehensive API documentation for the authentication endpoints exposed by the system. It covers HTTP methods, URL patterns, request and response schemas, validation rules, JWT token handling, cookie configuration, authentication requirements, and error response formats. It also includes example requests and responses for user registration, login flow, profile retrieval, and prompt customization workflows. Client implementation guidance is provided for JWT token usage, cookie handling, and profile management.

## Project Structure
The authentication API is implemented in the Java-based API Gateway module under the package com.smarttijara.auth. The primary controller exposes endpoints under /api/auth, delegating to service layers for business logic and persistence. Security is configured via Spring Security with stateless JWT authentication and CSRF handling tailored for a Single Page Application (SPA).

```mermaid
graph TB
subgraph "API Gateway"
AC["AuthController<br/>/api/auth/*"]
AS["AuthService"]
SS["SellerService"]
SR["SellerRepository"]
CFG["SecurityConfig<br/>Spring Security"]
JBC["JwtBeanConfiguration<br/>JWT Beans"]
JAF["JwtAuthFilter<br/>JWT Filter"]
end
subgraph "Web Widget"
WAPI["api.ts<br/>HTTP Client"]
end
AC --> AS
AS --> SS
SS --> SR
CFG --> JBC
CFG --> JAF
WAPI --> AC
```

**Diagram sources**
- [AuthController.java:20-87](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L20-L87)
- [AuthService.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java)
- [SellerService.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerService.java)
- [SecurityConfig.java:48-71](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java#L48-L71)
- [JwtBeanConfiguration.java:24-70](file://api-gateway/src/main/java/com/smarttijara/config/JwtBeanConfiguration.java#L24-L70)
- [JwtAuthFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java)
- [api.ts](file://web-widget/lib/api.ts)

**Section sources**
- [AuthController.java:20-87](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L20-L87)
- [SecurityConfig.java:48-71](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java#L48-L71)

## Core Components
- AuthController: Exposes endpoints for registration, login, and profile retrieval. Manages cookie-based JWT distribution and response status codes.
- AuthService: Orchestrates registration and login flows, delegates to domain services, and constructs response DTOs.
- AuthDTOs: Defines request/response DTOs for registration, login, and profile operations.
- SellerService: Handles seller-specific operations and integrates with persistence.
- SecurityConfig: Configures stateless JWT authentication, CSRF handling, and exception handling.
- JwtBeanConfiguration: Provides JWT encoder/decoder beans and validates secrets.
- JwtAuthFilter: Extracts and validates JWT from cookies for protected routes.
- GlobalExceptionHandler and ApiProblemFactory: Standardize error responses.

**Section sources**
- [AuthController.java:20-87](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L20-L87)
- [AuthService.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java)
- [AuthDTOs.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthDTOs.java)
- [SellerService.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerService.java)
- [SecurityConfig.java:48-71](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java#L48-L71)
- [JwtBeanConfiguration.java:24-70](file://api-gateway/src/main/java/com/smarttijara/config/JwtBeanConfiguration.java#L24-L70)
- [JwtAuthFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java)
- [ApiProblemFactory.java](file://api-gateway/src/main/java/com/smarttijara/exception/ApiProblemFactory.java)
- [ApiErrorCode.java](file://api-gateway/src/main/java/com/smarttijara/exception/ApiErrorCode.java)
- [GlobalExceptionHandler.java](file://api-gateway/src/main/java/com/smarttijara/exception/GlobalExceptionHandler.java)

## Architecture Overview
The authentication flow is stateless and cookie-based. Upon successful registration or login, the server responds with a Set-Cookie header containing an HttpOnly JWT cookie. Subsequent requests include this cookie automatically, and the JwtAuthFilter validates the token before granting access to protected endpoints.

```mermaid
sequenceDiagram
participant C as "Client"
participant AC as "AuthController"
participant AS as "AuthService"
participant SS as "SellerService"
participant CFG as "SecurityConfig"
participant JAF as "JwtAuthFilter"
C->>AC : POST /api/auth/register
AC->>AS : register(RegisterRequest)
AS->>SS : persist seller
SS-->>AS : seller created
AS-->>AC : RegisterResponse(token)
AC->>AC : set Set-Cookie : jwt=token; HttpOnly; Path=/; Max-Age=43200; SameSite=Lax
AC-->>C : 201 Created + JWT Cookie
C->>AC : POST /api/auth/login
AC->>AS : login(LoginRequest)
AS-->>AC : AuthResponse(token)
AC->>AC : set Set-Cookie : jwt=token; HttpOnly; Path=/; Max-Age=43200; SameSite=Lax
AC-->>C : 200 OK + JWT Cookie
C->>AC : GET /api/auth/profile
AC->>JAF : validate JWT (cookie)
JAF-->>AC : AuthenticatedSeller
AC->>AS : getProfile(sellerId)
AS-->>AC : ProfileResponse
AC-->>C : 200 OK + Profile
```

**Diagram sources**
- [AuthController.java:59-87](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L59-L87)
- [AuthService.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java)
- [SellerService.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerService.java)
- [SecurityConfig.java:48-71](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java#L48-L71)
- [JwtAuthFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java)

## Detailed Component Analysis

### Endpoint Catalog
- POST /api/auth/register
  - Purpose: Register a new seller account.
  - Authentication: Not required.
  - Response: 201 Created with JWT cookie set.
  - Body: RegisterRequest (see Request Schemas).
  - Success Response: RegisterResponse (see Response Schemas).

- POST /api/auth/login
  - Purpose: Authenticate an existing seller.
  - Authentication: Not required.
  - Response: 200 OK with JWT cookie set.
  - Body: LoginRequest (see Request Schemas).
  - Success Response: AuthResponse (see Response Schemas).

- GET /api/auth/profile
  - Purpose: Retrieve authenticated seller’s profile.
  - Authentication: Required (JWT cookie).
  - Response: 200 OK with ProfileResponse.
  - Success Response: ProfileResponse (see Response Schemas).

**Section sources**
- [AuthController.java:28-87](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L28-L87)

### Request Schemas
- RegisterRequest
  - Fields:
    - email: string, required, validated as email.
    - password: string, required, minimum length enforced.
    - name: string, required.
    - personalPhone: string, optional.
  - Validation Rules:
    - Email must be syntactically valid.
    - Password must meet minimum length requirement.
    - Name must be present.
    - Personal phone is optional but must pass normalization/validation if provided.

- LoginRequest
  - Fields:
    - email: string, required, must match registered email.
    - password: string, required, must match stored hash.
  - Validation Rules:
    - Email must be present.
    - Password must be present.

- ProfileResponse
  - Fields:
    - id: UUID, unique identifier.
    - email: string, registered email.
    - name: string.
    - personalPhone: string, optional.
    - createdAt: datetime.
    - updatedAt: datetime.

- RegisterResponse
  - Fields:
    - token: string, JWT issued upon successful registration.

- AuthResponse
  - Fields:
    - token: string, JWT issued upon successful login.

**Section sources**
- [AuthDTOs.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthDTOs.java)
- [Seller.java](file://api-gateway/src/main/java/com/smarttijara/auth/Seller.java)

### Response Schemas
- RegisterResponse
  - token: string, JWT.
  - Status: 201 Created on success.

- AuthResponse
  - token: string, JWT.
  - Status: 200 OK on success.

- ProfileResponse
  - id: UUID.
  - email: string.
  - name: string.
  - personalPhone: string, optional.
  - createdAt: datetime.
  - updatedAt: datetime.
  - Status: 200 OK on success.

**Section sources**
- [AuthController.java:59-87](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L59-L87)
- [AuthDTOs.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthDTOs.java)

### JWT Token Handling and Cookie Configuration
- Issuance:
  - Both registration and login endpoints issue a JWT via a Set-Cookie header.
  - Cookie attributes:
    - Name: jwt
    - HttpOnly: true
    - Path: /
    - Max-Age: 12 hours (43200 seconds)
    - SameSite: Lax
- Validation:
  - JwtAuthFilter extracts the cookie and validates the JWT signature and claims.
  - JwtBeanConfiguration configures HS256 signing with a secret key and issuer validation.
- SecurityConfig:
  - Session management is stateless.
  - CSRF protection is enabled with SPA-friendly token handling.

**Section sources**
- [AuthController.java:62-86](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L62-L86)
- [JwtBeanConfiguration.java:33-69](file://api-gateway/src/main/java/com/smarttijara/config/JwtBeanConfiguration.java#L33-L69)
- [SecurityConfig.java:48-71](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java#L48-L71)
- [JwtAuthFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java)

### Authentication Requirements
- GET /api/auth/profile requires a valid JWT cookie.
- Other endpoints do not require authentication.
- On authentication failure, GlobalExceptionHandler produces standardized error responses.

**Section sources**
- [AuthController.java:28-33](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L28-L33)
- [GlobalExceptionHandler.java](file://api-gateway/src/main/java/com/smarttijara/exception/GlobalExceptionHandler.java)
- [ApiProblemFactory.java](file://api-gateway/src/main/java/com/smarttijara/exception/ApiProblemFactory.java)
- [ApiErrorCode.java](file://api-gateway/src/main/java/com/smarttijara/exception/ApiErrorCode.java)

### Example Workflows

#### Registration Workflow
- Request
  - Method: POST
  - URL: /api/auth/register
  - Headers: Content-Type: application/json
  - Body: RegisterRequest
- Response
  - Status: 201 Created
  - Headers: Set-Cookie: jwt=<token>; HttpOnly; Path=/; Max-Age=43200; SameSite=Lax
  - Body: RegisterResponse

**Section sources**
- [AuthController.java:59-72](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L59-L72)
- [AuthDTOs.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthDTOs.java)

#### Login Workflow
- Request
  - Method: POST
  - URL: /api/auth/login
  - Headers: Content-Type: application/json
  - Body: LoginRequest
- Response
  - Status: 200 OK
  - Headers: Set-Cookie: jwt=<token>; HttpOnly; Path=/; Max-Age=43200; SameSite=Lax
  - Body: AuthResponse

**Section sources**
- [AuthController.java:74-87](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L74-L87)
- [AuthDTOs.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthDTOs.java)

#### Profile Retrieval Workflow
- Request
  - Method: GET
  - URL: /api/auth/profile
  - Cookies: jwt=<token>
- Response
  - Status: 200 OK
  - Body: ProfileResponse

**Section sources**
- [AuthController.java:28-33](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L28-L33)
- [AuthDTOs.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthDTOs.java)

### Error Response Formats and Status Codes
- Standardized Problem Details:
  - Type: Typically an absolute URI identifying the error category.
  - Title: Short, human-readable summary.
  - Status: HTTP status code.
  - Detail: Human-readable explanation.
  - Instance: Optional URI reference to the request.
- Common Authentication Errors:
  - Invalid credentials during login.
  - Unknown account during login.
  - Registration failures (e.g., duplicate account).
  - Missing or invalid JWT cookie for protected endpoints.
- Status Codes:
  - 201 Created: Successful registration.
  - 200 OK: Successful login and profile retrieval.
  - 400 Bad Request: Validation errors.
  - 401 Unauthorized: Authentication failure.
  - 403 Forbidden: Access denied.
  - 422 Unprocessable Entity: Business validation failures.
  - 500 Internal Server Error: Unexpected server errors.

**Section sources**
- [ApiProblemFactory.java](file://api-gateway/src/main/java/com/smarttijara/exception/ApiProblemFactory.java)
- [ApiErrorCode.java](file://api-gateway/src/main/java/com/smarttijara/exception/ApiErrorCode.java)
- [GlobalExceptionHandler.java](file://api-gateway/src/main/java/com/smarttijara/exception/GlobalExceptionHandler.java)

### Client Implementation Examples
- Using the Web Widget HTTP Client:
  - The web-widget provides an HTTP client library that can be used to call authentication endpoints.
  - Example usage patterns:
    - POST /api/auth/register with RegisterRequest payload.
    - POST /api/auth/login with LoginRequest payload.
    - GET /api/auth/profile with automatic cookie handling.
  - The client leverages the browser’s cookie jar for HttpOnly cookies, ensuring secure token handling.

**Section sources**
- [api.ts](file://web-widget/lib/api.ts)

## Dependency Analysis
The authentication subsystem exhibits clear separation of concerns:
- AuthController depends on AuthService for orchestration.
- AuthService depends on SellerService for domain operations.
- SecurityConfig configures JwtBeanConfiguration and JwtAuthFilter.
- GlobalExceptionHandler centralizes error formatting.

```mermaid
graph LR
AC["AuthController"] --> AS["AuthService"]
AS --> SS["SellerService"]
SS --> SR["SellerRepository"]
CFG["SecurityConfig"] --> JBC["JwtBeanConfiguration"]
CFG --> JAF["JwtAuthFilter"]
AC --> ACERR["GlobalExceptionHandler"]
AS --> ACERR
SS --> ACERR
```

**Diagram sources**
- [AuthController.java:20-87](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L20-L87)
- [AuthService.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java)
- [SellerService.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerService.java)
- [SecurityConfig.java:48-71](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java#L48-L71)
- [JwtBeanConfiguration.java:24-70](file://api-gateway/src/main/java/com/smarttijara/config/JwtBeanConfiguration.java#L24-L70)
- [JwtAuthFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java)
- [GlobalExceptionHandler.java](file://api-gateway/src/main/java/com/smarttijara/exception/GlobalExceptionHandler.java)

**Section sources**
- [AuthController.java:20-87](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L20-L87)
- [AuthService.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java)
- [SellerService.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerService.java)
- [SecurityConfig.java:48-71](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java#L48-L71)
- [JwtBeanConfiguration.java:24-70](file://api-gateway/src/main/java/com/smarttijara/config/JwtBeanConfiguration.java#L24-L70)
- [JwtAuthFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java)
- [GlobalExceptionHandler.java](file://api-gateway/src/main/java/com/smarttijara/exception/GlobalExceptionHandler.java)

## Performance Considerations
- Stateless JWT reduces server-side session overhead.
- Cookie-based token distribution minimizes CORS complexity for SPAs.
- Ensure the JWT secret is strong and at least 32 bytes for HS256.
- Consider rate limiting for registration and login endpoints to mitigate abuse.

## Troubleshooting Guide
- Symptom: 401 Unauthorized on /api/auth/profile
  - Cause: Missing or invalid jwt cookie.
  - Resolution: Re-authenticate via /api/auth/login or /api/auth/register to obtain a valid cookie.
- Symptom: Registration fails with 400/422
  - Cause: Invalid email, weak password, or missing required fields.
  - Resolution: Validate input against RegisterRequest schema and retry.
- Symptom: CSRF token errors
  - Cause: SPA CSRF handling misconfiguration.
  - Resolution: Verify CSRF token repository and request handler configuration in SecurityConfig.
- Symptom: JWT validation failures
  - Cause: Incorrect secret, expired token, or wrong issuer.
  - Resolution: Regenerate secret (minimum 32 bytes), verify issuer, and refresh tokens.

**Section sources**
- [SecurityConfig.java:48-71](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java#L48-L71)
- [JwtBeanConfiguration.java:51-69](file://api-gateway/src/main/java/com/smarttijara/config/JwtBeanConfiguration.java#L51-L69)
- [GlobalExceptionHandler.java](file://api-gateway/src/main/java/com/smarttijara/exception/GlobalExceptionHandler.java)

## Conclusion
The authentication API provides a secure, stateless, cookie-based mechanism for managing seller accounts. It enforces validation, standardizes error responses, and integrates seamlessly with SPA clients through CSRF-aware cookie handling. Following the documented schemas and workflows ensures reliable client-server interactions.

## Appendices

### Endpoint Reference Summary
- POST /api/auth/register
  - Authentication: Not required
  - Success: 201 Created
  - Body: RegisterRequest
  - Response: RegisterResponse

- POST /api/auth/login
  - Authentication: Not required
  - Success: 200 OK
  - Body: LoginRequest
  - Response: AuthResponse

- GET /api/auth/profile
  - Authentication: Required (JWT cookie)
  - Success: 200 OK
  - Response: ProfileResponse

**Section sources**
- [AuthController.java:28-87](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L28-L87)
- [AuthDTOs.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthDTOs.java)