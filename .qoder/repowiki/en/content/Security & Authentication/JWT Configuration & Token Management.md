# JWT Configuration & Token Management

<cite>
**Referenced Files in This Document**
- [JwtBeanConfiguration.java](file://api-gateway/src/main/java/com/smarttijara/config/JwtBeanConfiguration.java)
- [JwtUtils.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtUtils.java)
- [JwtAuthFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java)
- [SecurityConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java)
- [GatewaySecurityProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/GatewaySecurityProperties.java)
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [AuthenticatedSeller.java](file://api-gateway/src/main/java/com/smarttijara/security/AuthenticatedSeller.java)
- [PublicRouteMatcher.java](file://api-gateway/src/main/java/com/smarttijara/security/PublicRouteMatcher.java)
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
This document explains the JWT configuration and token management security infrastructure in the API Gateway module. It covers HMAC-SHA256 encoder/decoder setup, secret key validation, token generation and validation, expiration handling, and the integration with Spring Security filters. It also documents secret key management practices, security property integration, and operational guidance for token lifecycle, rotation strategies, and troubleshooting.

## Project Structure
The JWT-related implementation is organized around three primary areas:
- Configuration beans for JWT encoder/decoder and validation
- Utilities for token generation and claims extraction
- Authentication filter that validates incoming requests

```mermaid
graph TB
subgraph "Configuration"
A["JwtBeanConfiguration<br/>Beans: jwtDecoder, jwtEncoder"]
B["GatewaySecurityProperties<br/>Record: jwt, cors, headers"]
C["application.yml<br/>smarttijara.security.jwt.*"]
end
subgraph "Security"
D["SecurityConfig<br/>SecurityFilterChain<br/>adds JwtAuthFilter"]
E["JwtAuthFilter<br/>extracts Bearer token<br/>validates and sets SecurityContext"]
F["PublicRouteMatcher<br/>permitted routes"]
end
subgraph "Utilities"
G["JwtUtils<br/>generateToken()<br/>decode()"]
H["AuthenticatedSeller<br/>claims wrapper"]
end
C --> B
B --> A
A --> G
D --> E
E --> G
F --> E
```

**Diagram sources**
- [JwtBeanConfiguration.java:33-49](file://api-gateway/src/main/java/com/smarttijara/config/JwtBeanConfiguration.java#L33-L49)
- [GatewaySecurityProperties.java:17-32](file://api-gateway/src/main/java/com/smarttijara/config/GatewaySecurityProperties.java#L17-L32)
- [application.yml:88-114](file://api-gateway/src/main/resources/application.yml#L88-L114)
- [SecurityConfig.java:48-102](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java#L48-L102)
- [JwtAuthFilter.java:28-57](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L28-L57)
- [JwtUtils.java:26-36](file://api-gateway/src/main/java/com/smarttijara/security/JwtUtils.java#L26-L36)
- [AuthenticatedSeller.java:6](file://api-gateway/src/main/java/com/smarttijara/security/AuthenticatedSeller.java#L6)
- [PublicRouteMatcher.java:14-35](file://api-gateway/src/main/java/com/smarttijara/security/PublicRouteMatcher.java#L14-L35)

**Section sources**
- [JwtBeanConfiguration.java:24-71](file://api-gateway/src/main/java/com/smarttijara/config/JwtBeanConfiguration.java#L24-L71)
- [JwtUtils.java:26-98](file://api-gateway/src/main/java/com/smarttijara/security/JwtUtils.java#L26-L98)
- [JwtAuthFilter.java:28-180](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L28-L180)
- [SecurityConfig.java:31-107](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java#L31-L107)
- [GatewaySecurityProperties.java:15-52](file://api-gateway/src/main/java/com/smarttijara/config/GatewaySecurityProperties.java#L15-L52)
- [application.yml:88-114](file://api-gateway/src/main/resources/application.yml#L88-L114)
- [AuthenticatedSeller.java:6](file://api-gateway/src/main/java/com/smarttijara/security/AuthenticatedSeller.java#L6)
- [PublicRouteMatcher.java:14-59](file://api-gateway/src/main/java/com/smarttijara/security/PublicRouteMatcher.java#L14-L59)

## Core Components
- JWT Encoder/Decoder beans: Configured with HMAC-SHA256 and issuer validation.
- JWT Utilities: Generate access tokens with TTL and decode tokens to extract claims.
- Authentication Filter: Extract Bearer tokens, validate, enforce tenant headers, and populate SecurityContext.
- Security Configuration: Registers the JWT filter in the filter chain and defines permitted routes.
- Properties: Centralized configuration for JWT secret, issuer, and claim names.

**Section sources**
- [JwtBeanConfiguration.java:33-69](file://api-gateway/src/main/java/com/smarttijara/config/JwtBeanConfiguration.java#L33-L69)
- [JwtUtils.java:37-53](file://api-gateway/src/main/java/com/smarttijara/security/JwtUtils.java#L37-L53)
- [JwtUtils.java:55-96](file://api-gateway/src/main/java/com/smarttijara/security/JwtUtils.java#L55-L96)
- [JwtAuthFilter.java:74-143](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L74-L143)
- [SecurityConfig.java:48-102](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java#L48-L102)
- [GatewaySecurityProperties.java:26-32](file://api-gateway/src/main/java/com/smarttijara/config/GatewaySecurityProperties.java#L26-L32)

## Architecture Overview
The JWT pipeline integrates configuration, utilities, and filters to secure HTTP requests.

```mermaid
sequenceDiagram
participant Client as "Client"
participant Filter as "JwtAuthFilter"
participant Utils as "JwtUtils"
participant Beans as "JwtBeanConfiguration"
participant Sec as "SecurityConfig"
Client->>Filter : "HTTP request with Authorization : Bearer ..."
Filter->>Filter : "Extract and validate Bearer token"
alt "Valid token"
Filter->>Utils : "decode(token)"
Utils->>Beans : "jwtDecoder.decode(token)"
Beans-->>Utils : "Jwt"
Utils-->>Filter : "AuthenticatedSeller"
Filter->>Filter : "Verify tenant headers"
Filter->>Sec : "Populate SecurityContext"
Filter-->>Client : "Proceed to target controller"
else "Invalid/expired token"
Filter-->>Client : "401 Unauthorized"
end
```

**Diagram sources**
- [JwtAuthFilter.java:74-143](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L74-L143)
- [JwtUtils.java:55-63](file://api-gateway/src/main/java/com/smarttijara/security/JwtUtils.java#L55-L63)
- [JwtBeanConfiguration.java:34-44](file://api-gateway/src/main/java/com/smarttijara/config/JwtBeanConfiguration.java#L34-L44)
- [SecurityConfig.java:96-102](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java#L96-L102)

## Detailed Component Analysis

### JWT Encoder/Decoder Configuration (HMAC-SHA256)
- Encoder and decoder are created with a shared secret key derived from properties.
- The decoder is configured with HMAC-SHA256 and issuer validation.
- Secret key validation rejects example/default values and enforces a minimum length suitable for HS256.

Implementation highlights:
- Decoder creation with issuer validator and HS256 MAC algorithm.
- Encoder creation backed by an immutable secret key.
- Secret key derivation with validation for non-empty, non-default values and minimum length.

**Section sources**
- [JwtBeanConfiguration.java:34-49](file://api-gateway/src/main/java/com/smarttijara/config/JwtBeanConfiguration.java#L34-L49)
- [JwtBeanConfiguration.java:51-69](file://api-gateway/src/main/java/com/smarttijara/config/JwtBeanConfiguration.java#L51-L69)

### Token Generation and Validation
- Generation:
  - Issuer, issued-at, expiration, subject, seller ID claim, and optional roles claim are set.
  - Token is encoded with HS256 and returned as a string.
- Decoding:
  - The decoder validates signature and issuer.
  - Claims are extracted to build an AuthenticatedSeller object.
  - Seller ID is parsed as UUID; roles are normalized from string or array formats.

```mermaid
flowchart TD
Start(["Generate Token"]) --> BuildClaims["Build claims:<br/>issuer, iat, exp, subject,<br/>seller_id, roles"]
BuildClaims --> Encode["Encode with HS256"]
Encode --> Result(["JWT string"])
DecodeStart(["Decode Token"]) --> Validate["Validate signature and issuer"]
Validate --> ParseClaims["Extract claims"]
ParseClaims --> RolesCheck{"Roles present?"}
RolesCheck --> |Yes| NormalizeRoles["Normalize roles to Set"]
RolesCheck --> |No| EmptyRoles["Use empty set"]
NormalizeRoles --> BuildSeller["Build AuthenticatedSeller"]
EmptyRoles --> BuildSeller
BuildSeller --> Done(["AuthenticatedSeller"])
```

**Diagram sources**
- [JwtUtils.java:37-53](file://api-gateway/src/main/java/com/smarttijara/security/JwtUtils.java#L37-L53)
- [JwtUtils.java:55-96](file://api-gateway/src/main/java/com/smarttijara/security/JwtUtils.java#L55-L96)
- [JwtBeanConfiguration.java:34-44](file://api-gateway/src/main/java/com/smarttijara/config/JwtBeanConfiguration.java#L34-L44)

**Section sources**
- [JwtUtils.java:37-53](file://api-gateway/src/main/java/com/smarttijara/security/JwtUtils.java#L37-L53)
- [JwtUtils.java:55-96](file://api-gateway/src/main/java/com/smarttijara/security/JwtUtils.java#L55-L96)

### Secret Key Management and Validation
- Secret key is loaded from properties and validated:
  - Must not be blank.
  - Rejected if it appears to be an example/default value.
  - Enforced minimum length appropriate for HS256.
- The secret is converted to a HmacSHA256 SecretKeySpec for use by the encoder/decoder.

Best practices:
- Generate a cryptographically random secret of sufficient length.
- Store the secret in environment variables or a secrets manager.
- Rotate secrets periodically and invalidate old tokens as part of your rollout strategy.

**Section sources**
- [JwtBeanConfiguration.java:51-69](file://api-gateway/src/main/java/com/smarttijara/config/JwtBeanConfiguration.java#L51-L69)
- [application.yml:110](file://api-gateway/src/main/resources/application.yml#L110)

### Token Parsing and Claims Extraction
- The decoder decodes the token and JwtUtils extracts:
  - Seller ID claim mapped to UUID.
  - Roles claim supporting both comma-separated strings and arrays.
- Errors are raised for missing or malformed claims.

Operational notes:
- Ensure claim names align with the configured property values.
- Keep roles claim format consistent across issuing systems.

**Section sources**
- [JwtUtils.java:65-96](file://api-gateway/src/main/java/com/smarttijara/security/JwtUtils.java#L65-L96)
- [GatewaySecurityProperties.java:26-32](file://api-gateway/src/main/java/com/smarttijara/config/GatewaySecurityProperties.java#L26-L32)

### Authentication Filter and Security Integration
- JwtAuthFilter:
  - Extracts an explicit Authorization header for non-browser clients or the HttpOnly JWT cookie.
  - Validates Bearer scheme and non-empty token.
  - Calls JwtUtils.decode to obtain AuthenticatedSeller.
  - Enforces tenant header alignment with the authenticated seller.
  - Populates SecurityContext with authorities derived from roles.
- SecurityConfig registers JwtAuthFilter early in the filter chain and defines public routes.

```mermaid
sequenceDiagram
participant S as "Servlet"
participant F as "JwtAuthFilter"
participant PM as "PublicRouteMatcher"
participant U as "JwtUtils"
participant P as "GatewaySecurityProperties"
S->>F : "doFilter"
F->>PM : "matches(request)?"
alt "Public route"
F-->>S : "continue"
else "Protected route"
F->>F : "extract Bearer token"
F->>U : "decode(token)"
U-->>F : "AuthenticatedSeller"
F->>P : "read tenant/seller headers"
F->>F : "enforce header alignment"
F->>S : "set SecurityContext and continue"
end
```

**Diagram sources**
- [JwtAuthFilter.java:59-143](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L59-L143)
- [PublicRouteMatcher.java:33-35](file://api-gateway/src/main/java/com/smarttijara/security/PublicRouteMatcher.java#L33-L35)
- [JwtUtils.java:55-63](file://api-gateway/src/main/java/com/smarttijara/security/JwtUtils.java#L55-L63)
- [SecurityConfig.java:96-102](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java#L96-L102)

**Section sources**
- [JwtAuthFilter.java:59-143](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L59-L143)
- [SecurityConfig.java:48-102](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java#L48-L102)
- [PublicRouteMatcher.java:14-59](file://api-gateway/src/main/java/com/smarttijara/security/PublicRouteMatcher.java#L14-L59)

### Configuration Beans and Properties
- Beans:
  - jwtDecoder: configured with HS256 and issuer validator.
  - jwtEncoder: backed by the immutable secret.
- Properties:
  - smarttijara.security.jwt.secret, issuer, seller-id-claim, roles-claim.
  - Header names and public routes are also configurable.

**Section sources**
- [JwtBeanConfiguration.java:33-49](file://api-gateway/src/main/java/com/smarttijara/config/JwtBeanConfiguration.java#L33-L49)
- [GatewaySecurityProperties.java:26-32](file://api-gateway/src/main/java/com/smarttijara/config/GatewaySecurityProperties.java#L26-L32)
- [application.yml:109-114](file://api-gateway/src/main/resources/application.yml#L109-L114)

## Dependency Analysis
The components are loosely coupled via Spring-managed beans and properties.

```mermaid
classDiagram
class GatewaySecurityProperties {
+publicRoutes
+tenantHeaderName
+sellerHeaderName
+requestIdHeaderName
+jwt
}
class JwtProperties {
+secret
+issuer
+sellerIdClaim
+rolesClaim
}
class JwtBeanConfiguration {
+jwtDecoder()
+jwtEncoder()
-jwtSecretKey()
}
class JwtUtils {
+generateToken(...)
+decode(token)
}
class JwtAuthFilter {
+doFilterInternal(...)
}
class SecurityConfig {
+securityFilterChain(...)
}
class AuthenticatedSeller
GatewaySecurityProperties --> JwtProperties : "contains"
JwtBeanConfiguration --> GatewaySecurityProperties : "reads"
JwtUtils --> JwtBeanConfiguration : "uses encoder/decoder"
JwtAuthFilter --> JwtUtils : "uses"
JwtAuthFilter --> GatewaySecurityProperties : "reads headers"
SecurityConfig --> JwtAuthFilter : "registers"
JwtUtils --> AuthenticatedSeller : "returns"
```

**Diagram sources**
- [GatewaySecurityProperties.java:17-32](file://api-gateway/src/main/java/com/smarttijara/config/GatewaySecurityProperties.java#L17-L32)
- [JwtBeanConfiguration.java:27-31](file://api-gateway/src/main/java/com/smarttijara/config/JwtBeanConfiguration.java#L27-L31)
- [JwtUtils.java:32-35](file://api-gateway/src/main/java/com/smarttijara/security/JwtUtils.java#L32-L35)
- [JwtAuthFilter.java:35-50](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L35-L50)
- [SecurityConfig.java:37-46](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java#L37-L46)
- [AuthenticatedSeller.java:6](file://api-gateway/src/main/java/com/smarttijara/security/AuthenticatedSeller.java#L6)

**Section sources**
- [JwtBeanConfiguration.java:27-31](file://api-gateway/src/main/java/com/smarttijara/config/JwtBeanConfiguration.java#L27-L31)
- [JwtUtils.java:32-35](file://api-gateway/src/main/java/com/smarttijara/security/JwtUtils.java#L32-L35)
- [JwtAuthFilter.java:35-50](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L35-L50)
- [SecurityConfig.java:37-46](file://api-gateway/src/main/java/com/smarttijara/config/SecurityConfig.java#L37-L46)

## Performance Considerations
- Stateless sessions: The configuration enforces stateless behavior, reducing server-side overhead.
- Lightweight decoding: Nimbus decoder performs signature and issuer validation efficiently.
- Minimal allocations: Role parsing avoids unnecessary collections; tenant mismatch checks short-circuit.
- Observability: Counters track invalid tokens and tenant mismatches to monitor abuse or misconfiguration.

[No sources needed since this section provides general guidance]

## Troubleshooting Guide
Common issues and resolutions:
- Missing or empty Authorization header:
  - Symptom: 401 Unauthorized with requirement message.
  - Resolution: Include a Bearer token in the Authorization header.
- Invalid Bearer scheme:
  - Symptom: 401 Unauthorized indicating scheme must be Bearer.
  - Resolution: Ensure the header starts with the Bearer prefix followed by a space and token.
- Blank token:
  - Symptom: 401 Unauthorized indicating the token must not be blank.
  - Resolution: Provide a non-empty token after the Bearer prefix.
- Expired or invalid token:
  - Symptom: 401 Unauthorized with invalid/expired token message; metrics increment.
  - Resolution: Regenerate a token with current time and valid claims.
- Tenant header mismatch:
  - Symptom: 403 Forbidden indicating tenant headers do not match JWT seller.
  - Resolution: Ensure X-Tenant-ID and/or X-Seller-ID headers match the authenticated seller.
- Missing seller_id claim:
  - Symptom: JwtException indicating missing seller identifier claim.
  - Resolution: Ensure tokens include the configured seller ID claim.
- Unsupported roles claim format:
  - Symptom: JwtException indicating unsupported roles format.
  - Resolution: Use a string or array format supported by the extractor.

Operational tips:
- Verify JWT secret and issuer configuration match the issuing service.
- Confirm claim names (seller ID and roles) align with properties.
- Monitor counters for invalid_token and tenant_mismatch to detect anomalies.

**Section sources**
- [JwtAuthFilter.java:89-142](file://api-gateway/src/main/java/com/smarttijara/security/JwtAuthFilter.java#L89-L142)
- [JwtUtils.java:65-96](file://api-gateway/src/main/java/com/smarttijara/security/JwtUtils.java#L65-L96)
- [application.yml:106-114](file://api-gateway/src/main/resources/application.yml#L106-L114)

## Conclusion
The JWT configuration leverages HMAC-SHA256 with robust secret validation and issuer verification. Token generation embeds essential claims and TTL, while the authentication filter enforces bearer validation, tenant alignment, and proper SecurityContext population. The design emphasizes security, observability, and maintainability through centralized properties and clear separation of concerns.

[No sources needed since this section summarizes without analyzing specific files]

## Appendices

### Configuration Reference
- smarttijara.security.jwt.secret: Required secret for HS256 signing.
- smarttijara.security.jwt.issuer: Expected issuer for tokens.
- smarttijara.security.jwt.seller-id-claim: Claim key for seller identifier.
- smarttijara.security.jwt.roles-claim: Claim key for roles.
- smarttijara.security.tenant-header-name and seller-header-name: Headers used for tenant enforcement.
- smarttijara.security.public-routes: Routes permitted without authentication.

**Section sources**
- [application.yml:109-114](file://api-gateway/src/main/resources/application.yml#L109-L114)
- [GatewaySecurityProperties.java:17-32](file://api-gateway/src/main/java/com/smarttijara/config/GatewaySecurityProperties.java#L17-L32)

### Token Lifecycle and Rotation Strategies
- Short-lived access tokens with TTL and refresh tokens for extended sessions.
- Periodic secret rotation with staged rollout and cache invalidation.
- Immediate revocation via short TTL and issuer changes during emergency.

[No sources needed since this section provides general guidance]