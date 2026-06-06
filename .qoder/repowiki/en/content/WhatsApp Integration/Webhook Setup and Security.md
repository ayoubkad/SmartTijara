# Webhook Setup and Security

<cite>
**Referenced Files in This Document**
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [EvolutionWebhookCredentialValidator.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidator.java)
- [EvolutionWebhookPayload.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookPayload.java)
- [EvolutionWebhookSecurityFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java)
- [EvolutionApiProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/EvolutionApiProperties.java)
- [EvolutionWebhookGatewayProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/EvolutionWebhookGatewayProperties.java)
- [EvolutionInstanceWebhookConfigurer.java](file://api-gateway/src/main/java/com/smarttijara/auth/EvolutionInstanceWebhookConfigurer.java)
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [EvolutionWebhookCredentialValidatorTest.java](file://api-gateway/src/test/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidatorTest.java)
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
This document explains how to configure and secure webhooks for the Evolution API integration within the API Gateway. It covers:
- Complete webhook configuration process: URL registration, webhook secret setup, and credential validation mechanisms
- Implementation details of the webhook receiver controller, payload parsing/validation, and signature verification
- Security best practices: HMAC-based validation, optional bearer JWT validation, and secure credential management
- Step-by-step setup instructions for Evolution API webhook URLs, authentication tokens, and callback endpoints
- Practical examples of webhook payload formats, validation logic, and error handling strategies
- Common security issues, troubleshooting authentication failures, and monitoring webhook delivery status

## Project Structure
The webhook-related logic resides in the API Gateway module under the webhook and security packages. Configuration is driven by Spring Boot properties and applied at runtime.

```mermaid
graph TB
subgraph "Webhook Receiver"
C["EvolutionWebhookController<br/>POST /api/chat/webhook/{sellerId}"]
V["EvolutionWebhookCredentialValidator<br/>Credentials + JWT validation"]
P["EvolutionWebhookPayload<br/>POJO model"]
end
subgraph "Security"
F["EvolutionWebhookSecurityFilter<br/>Path + sellerId validation"]
end
subgraph "Configuration"
AP["EvolutionApiProperties<br/>EVOLUTION_API_KEY, WEBHOOK_SECRET"]
GP["EvolutionWebhookGatewayProperties<br/>autoRegisterOnInstanceProvision, publicBaseUrl"]
CFG["application.yml<br/>smarttijara.evolution.*"]
end
subgraph "Automation"
WC["EvolutionInstanceWebhookConfigurer<br/>POST /webhook/set/{instance}"]
end
C --> V
C --> P
F --> C
WC --> AP
WC --> GP
AP --> CFG
GP --> CFG
```

**Diagram sources**
- [EvolutionWebhookController.java:30-69](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L30-L69)
- [EvolutionWebhookCredentialValidator.java:25-75](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidator.java#L25-L75)
- [EvolutionWebhookPayload.java:14-111](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookPayload.java#L14-L111)
- [EvolutionWebhookSecurityFilter.java:26-84](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java#L26-L84)
- [EvolutionApiProperties.java:9-19](file://api-gateway/src/main/java/com/smarttijara/config/EvolutionApiProperties.java#L9-L19)
- [EvolutionWebhookGatewayProperties.java:7-14](file://api-gateway/src/main/java/com/smarttijara/config/EvolutionWebhookGatewayProperties.java#L7-L14)
- [EvolutionInstanceWebhookConfigurer.java:56-98](file://api-gateway/src/main/java/com/smarttijara/auth/EvolutionInstanceWebhookConfigurer.java#L56-L98)
- [application.yml:161-169](file://api-gateway/src/main/resources/application.yml#L161-L169)

**Section sources**
- [EvolutionWebhookController.java:30-69](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L30-L69)
- [EvolutionWebhookCredentialValidator.java:25-75](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidator.java#L25-L75)
- [EvolutionWebhookPayload.java:14-111](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookPayload.java#L14-L111)
- [EvolutionWebhookSecurityFilter.java:26-84](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java#L26-L84)
- [EvolutionApiProperties.java:9-19](file://api-gateway/src/main/java/com/smarttijara/config/EvolutionApiProperties.java#L9-L19)
- [EvolutionWebhookGatewayProperties.java:7-14](file://api-gateway/src/main/java/com/smarttijara/config/EvolutionWebhookGatewayProperties.java#L7-L14)
- [EvolutionInstanceWebhookConfigurer.java:56-98](file://api-gateway/src/main/java/com/smarttijara/auth/EvolutionInstanceWebhookConfigurer.java#L56-L98)
- [application.yml:161-169](file://api-gateway/src/main/resources/application.yml#L161-L169)

## Core Components
- EvolutionWebhookController: Receives Evolution webhook POST requests, parses and validates payloads, and delegates to the message processing pipeline.
- EvolutionWebhookCredentialValidator: Validates incoming credentials via multiple channels (apikey in payload/header, webhook secret header/query param, Bearer JWT).
- EvolutionWebhookPayload: Strongly typed model for webhook JSON, including polymorphic message content and nested records.
- EvolutionWebhookSecurityFilter: Pre-filters webhook requests to ensure proper path and registered seller context before controller-level validation.
- EvolutionApiProperties and EvolutionWebhookGatewayProperties: Typed configuration for Evolution API base URL, API key, webhook secret, timeouts, and gateway URL settings.
- EvolutionInstanceWebhookConfigurer: Automates webhook URL registration with Evolution, including outbound header-based authentication.

**Section sources**
- [EvolutionWebhookController.java:30-69](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L30-L69)
- [EvolutionWebhookCredentialValidator.java:25-75](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidator.java#L25-L75)
- [EvolutionWebhookPayload.java:14-111](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookPayload.java#L14-L111)
- [EvolutionWebhookSecurityFilter.java:26-84](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java#L26-L84)
- [EvolutionApiProperties.java:9-19](file://api-gateway/src/main/java/com/smarttijara/config/EvolutionApiProperties.java#L9-L19)
- [EvolutionWebhookGatewayProperties.java:7-14](file://api-gateway/src/main/java/com/smarttijara/config/EvolutionWebhookGatewayProperties.java#L7-L14)
- [EvolutionInstanceWebhookConfigurer.java:56-98](file://api-gateway/src/main/java/com/smarttijara/auth/EvolutionInstanceWebhookConfigurer.java#L56-L98)

## Architecture Overview
The webhook flow integrates path validation, credential verification, payload parsing, and asynchronous message processing.

```mermaid
sequenceDiagram
participant Ev as "Evolution API"
participant GW as "EvolutionWebhookSecurityFilter"
participant Ctrl as "EvolutionWebhookController"
participant Val as "EvolutionWebhookCredentialValidator"
participant Proc as "MessageProcessingService"
Ev->>GW : "POST /api/chat/webhook/{sellerId}"
GW->>GW : "Validate path pattern and extract sellerId"
GW->>GW : "Check Redis for provisioned instance"
GW-->>Ctrl : "Proceed to controller"
Ctrl->>Ctrl : "Parse JSON and map to EvolutionWebhookPayload"
Ctrl->>Val : "Validate credentials (apikey/header, secret header/query, Bearer JWT)"
alt "Valid"
Val-->>Ctrl : "OK"
Ctrl->>Proc : "processIncomingMessage(sellerId, payload, rawNode)"
Proc-->>Ctrl : "Async processing"
Ctrl-->>Ev : "200 OK"
else "Invalid"
Val-->>Ctrl : "Reject"
Ctrl-->>Ev : "401 Unauthorized"
end
```

**Diagram sources**
- [EvolutionWebhookSecurityFilter.java:47-83](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java#L47-L83)
- [EvolutionWebhookController.java:30-69](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L30-L69)
- [EvolutionWebhookCredentialValidator.java:64-75](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidator.java#L64-L75)
- [MessageProcessingService.java:101-104](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L101-L104)

## Detailed Component Analysis

### EvolutionWebhookController
Responsibilities:
- Exposes POST endpoint for Evolution webhooks
- Parses raw JSON, sanitizes malformed content, and maps to a strongly typed payload
- Logs events and delegates to credential validator
- Returns appropriate HTTP responses for success and authentication failure

Key behaviors:
- Payload parsing with exception handling for malformed JSON
- Credential validation prior to processing
- Logging of credential hints for diagnostics
- Asynchronous processing via MessageProcessingService

```mermaid
flowchart TD
Start(["Receive POST /api/chat/webhook/{sellerId}"]) --> Parse["Parse JSON and map to EvolutionWebhookPayload"]
Parse --> ValidPayload{"Parsed successfully?"}
ValidPayload --> |No| Warn["Log warning and return 200 OK"]
ValidPayload --> |Yes| Validate["Validate credentials via EvolutionWebhookCredentialValidator"]
Validate --> ValidCreds{"Credentials valid?"}
ValidCreds --> |No| Reject["Log unauthorized and return 401"]
ValidCreds --> |Yes| Process["Delegate to MessageProcessingService"]
Process --> Ack["Return 200 OK"]
```

**Diagram sources**
- [EvolutionWebhookController.java:30-69](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L30-L69)

**Section sources**
- [EvolutionWebhookController.java:30-69](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L30-L69)

### EvolutionWebhookCredentialValidator
Responsibilities:
- Validates incoming requests using multiple credential channels
- Supports constant-time comparison to mitigate timing attacks
- Initializes a JWT decoder using the webhook secret for Bearer JWT validation

Supported credential methods:
- apikey present in JSON payload or HTTP headers (apikey or x-api-key)
- X-Smarttijara-Webhook-Secret header
- webhook_secret query parameter appended to the URL
- Authorization: Bearer JWT signed with HS256 using the webhook secret; falls back to plaintext secret if not a valid JWT

```mermaid
flowchart TD
Start(["validate(request, payload)"]) --> TryApiKey["Try apikey from payload/header"]
TryApiKey --> |Match| Allow["Allow"]
TryApiKey --> |No match| TryQuery["Try webhook_secret query param"]
TryQuery --> |Match| Allow
TryQuery --> |No match| TryHeader["Try X-Smarttijara-Webhook-Secret header"]
TryHeader --> |Match| Allow
TryHeader --> |No match| TryBearer["Try Authorization Bearer JWT or plaintext secret"]
TryBearer --> |Valid| Allow
TryBearer --> |Invalid| Deny["Deny"]
```

**Diagram sources**
- [EvolutionWebhookCredentialValidator.java:64-75](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidator.java#L64-L75)

**Section sources**
- [EvolutionWebhookCredentialValidator.java:25-75](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidator.java#L25-L75)
- [EvolutionWebhookCredentialValidatorTest.java:36-119](file://api-gateway/src/test/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidatorTest.java#L36-L119)

### EvolutionWebhookPayload
Structure:
- Root record with event, instance, apikey, and data
- Nested records for Data, WebhookMessage, MessageKey, and MessageContent
- Support for polymorphic message content (structured object or plain text alert)

Usage:
- Used to deserialize incoming webhook JSON
- Provides accessors for message keys, content, and status

**Section sources**
- [EvolutionWebhookPayload.java:14-111](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookPayload.java#L14-L111)

### EvolutionWebhookSecurityFilter
Responsibilities:
- Enforces path pattern matching for webhook routes
- Extracts and validates sellerId from URI template
- Confirms the seller instance is provisioned in Redis
- Writes standardized problem responses for validation errors

Behavior:
- Skips filtering for ERROR/ASYNC dispatch types
- Rejects invalid paths with BAD_REQUEST
- Rejects unknown sellerIds with NOT_FOUND

**Section sources**
- [EvolutionWebhookSecurityFilter.java:37-83](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java#L37-L83)

### Configuration Properties
Configuration keys and roles:
- smarttijara.evolution.base-url: Evolution API base URL
- smarttijara.evolution.api-key: API key for Evolution requests
- smarttijara.evolution.webhook-secret: Shared secret for webhook authentication
- smarttijara.evolution.webhook-gateway.auto-register-on-instance-provision: Enable automatic webhook registration
- smarttijara.evolution.webhook-gateway.public-base-url: Public gateway base URL used to construct webhook URLs

These properties are bound to typed configuration classes and used by the webhook automation and validator.

**Section sources**
- [EvolutionApiProperties.java:9-19](file://api-gateway/src/main/java/com/smarttijara/config/EvolutionApiProperties.java#L9-L19)
- [EvolutionWebhookGatewayProperties.java:7-14](file://api-gateway/src/main/java/com/smarttijara/config/EvolutionWebhookGatewayProperties.java#L7-L14)
- [application.yml:161-169](file://api-gateway/src/main/resources/application.yml#L161-L169)

### EvolutionInstanceWebhookConfigurer
Responsibilities:
- Automatically registers the webhook URL with Evolution upon instance provisioning
- Sends a POST to /webhook/set/{instance} with configured headers and events
- Uses the shared webhook secret in an outbound header to ensure delivery even if query strings are stripped

Behavior:
- Builds webhook URL from public base URL and sellerId
- Sets X-Smarttijara-Webhook-Secret header to the configured secret
- Logs warnings on failure or exceptions

**Section sources**
- [EvolutionInstanceWebhookConfigurer.java:56-98](file://api-gateway/src/main/java/com/smarttijara/auth/EvolutionInstanceWebhookConfigurer.java#L56-L98)

## Dependency Analysis
The following diagram shows key dependencies among webhook components:

```mermaid
graph TB
Ctrl["EvolutionWebhookController"] --> Val["EvolutionWebhookCredentialValidator"]
Ctrl --> Pld["EvolutionWebhookPayload"]
Filt["EvolutionWebhookSecurityFilter"] --> Ctrl
Val --> Props["EvolutionApiProperties"]
Reg["EvolutionInstanceWebhookConfigurer"] --> Props
Reg --> GProps["EvolutionWebhookGatewayProperties"]
GProps --> Cfg["application.yml"]
Props --> Cfg
```

**Diagram sources**
- [EvolutionWebhookController.java:26-28](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L26-L28)
- [EvolutionWebhookCredentialValidator.java:35-49](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidator.java#L35-L49)
- [EvolutionWebhookSecurityFilter.java:34-35](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java#L34-L35)
- [EvolutionInstanceWebhookConfigurer.java:34-35](file://api-gateway/src/main/java/com/smarttijara/auth/EvolutionInstanceWebhookConfigurer.java#L34-L35)
- [EvolutionApiProperties.java:9-19](file://api-gateway/src/main/java/com/smarttijara/config/EvolutionApiProperties.java#L9-L19)
- [EvolutionWebhookGatewayProperties.java:7-14](file://api-gateway/src/main/java/com/smarttijara/config/EvolutionWebhookGatewayProperties.java#L7-L14)
- [application.yml:161-169](file://api-gateway/src/main/resources/application.yml#L161-L169)

**Section sources**
- [EvolutionWebhookController.java:26-28](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L26-L28)
- [EvolutionWebhookCredentialValidator.java:35-49](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidator.java#L35-L49)
- [EvolutionWebhookSecurityFilter.java:34-35](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java#L34-L35)
- [EvolutionInstanceWebhookConfigurer.java:34-35](file://api-gateway/src/main/java/com/smarttijara/auth/EvolutionInstanceWebhookConfigurer.java#L34-L35)
- [EvolutionApiProperties.java:9-19](file://api-gateway/src/main/java/com/smarttijara/config/EvolutionApiProperties.java#L9-L19)
- [EvolutionWebhookGatewayProperties.java:7-14](file://api-gateway/src/main/java/com/smarttijara/config/EvolutionWebhookGatewayProperties.java#L7-L14)
- [application.yml:161-169](file://api-gateway/src/main/resources/application.yml#L161-L169)

## Performance Considerations
- Asynchronous processing: Incoming webhooks are processed asynchronously to prevent blocking the HTTP thread.
- Idempotency: A Redis-based idempotency key prevents duplicate processing of the same message ID.
- Processing locks: A per-message processing lock avoids concurrent reprocessing.
- Circuit breakers and resilience: Resilience4j configurations are present for upstream services; ensure similar patterns for webhook consumers if needed.
- Payload parsing: Robust JSON parsing with logging and safe fallbacks reduces error propagation.

[No sources needed since this section provides general guidance]

## Troubleshooting Guide
Common issues and resolutions:
- 401 Unauthorized:
  - Verify that the webhook secret header or query parameter matches the configured secret.
  - Ensure the apikey in payload/header matches the configured Evolution API key.
  - Confirm the Bearer token is either a valid HS256-signed JWT with the correct claims or the plaintext secret.
  - Review debug logs for credential hints indicating which fields were present.
- Malformed payload:
  - The controller tolerates malformed JSON and returns 200 OK; inspect logs for parsing warnings.
- Unknown sellerId:
  - The filter checks Redis for a provisioned instance; ensure the sellerId corresponds to a provisioned instance.
- Delivery failures:
  - Check EvolutionInstanceWebhookConfigurer logs for webhook registration outcomes.
  - Confirm the public base URL in configuration matches the reachable gateway endpoint.

Monitoring:
- Inspect controller logs for received events and processing outcomes.
- Use standardized problem responses for validation errors.
- Track Redis keys for idempotency and processing locks to diagnose duplicates or stuck messages.

**Section sources**
- [EvolutionWebhookController.java:46-62](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java#L46-L62)
- [EvolutionWebhookSecurityFilter.java:70-77](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java#L70-L77)
- [EvolutionInstanceWebhookConfigurer.java:83-97](file://api-gateway/src/main/java/com/smarttijara/auth/EvolutionInstanceWebhookConfigurer.java#L83-L97)

## Conclusion
The webhook implementation provides a robust, multi-layered validation mechanism combining path-level checks, credential validation via multiple channels, and asynchronous processing. Configuration is centralized through typed properties, and automation ensures consistent webhook registration with Evolution. By following the setup steps and security best practices outlined below, teams can reliably integrate Evolution webhooks with strong authentication and resilient processing.

[No sources needed since this section summarizes without analyzing specific files]

## Appendices

### Step-by-Step Setup Instructions
1. Configure Evolution API credentials and gateway URL:
   - Set smarttijara.evolution.base-url, smarttijara.evolution.api-key, and smarttijara.evolution.webhook-secret
   - Set smarttijara.evolution.webhook-gateway.public-base-url to the reachable gateway URL
   - Optionally enable auto-registration via smarttijara.evolution.webhook-gateway.auto-register-on-instance-provision

2. Provision a seller instance:
   - Ensure the seller instance is provisioned and stored in Redis with the expected key prefix

3. Register webhook with Evolution:
   - The system automatically posts to /webhook/set/{instance} with:
     - enabled=true
     - url pointing to POST /api/chat/webhook/{sellerId}
     - headers containing X-Smarttijara-Webhook-Secret set to the configured secret
     - events list including MESSAGES_UPSERT, CONNECTION_UPDATE, QRCODE_UPDATED

4. Validate delivery:
   - Confirm successful registration logs and monitor for webhook reception
   - Use controller logs to verify accepted events and credential validation

**Section sources**
- [application.yml:161-169](file://api-gateway/src/main/resources/application.yml#L161-L169)
- [EvolutionWebhookGatewayProperties.java:7-14](file://api-gateway/src/main/java/com/smarttijara/config/EvolutionWebhookGatewayProperties.java#L7-L14)
- [EvolutionApiProperties.java:9-19](file://api-gateway/src/main/java/com/smarttijara/config/EvolutionApiProperties.java#L9-L19)
- [EvolutionInstanceWebhookConfigurer.java:56-98](file://api-gateway/src/main/java/com/smarttijara/auth/EvolutionInstanceWebhookConfigurer.java#L56-L98)

### Webhook Authentication Methods
- apikey:
  - Provided in the JSON payload or via HTTP headers (apikey or x-api-key)
- X-Smarttijara-Webhook-Secret:
  - Sent as an outbound header during registration; Evolution includes it on inbound callbacks
- webhook_secret query parameter:
  - Appended to the webhook URL (?webhook_secret=...)
- Bearer JWT:
  - HS256-signed JWT with claims app=evolution and action=webhook
  - Falls back to plaintext secret if the token is not a valid JWT

**Section sources**
- [EvolutionWebhookCredentialValidator.java:52-75](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidator.java#L52-L75)
- [EvolutionWebhookCredentialValidatorTest.java:36-119](file://api-gateway/src/test/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidatorTest.java#L36-L119)

### Webhook Payload Formats
Representative structure:
- Root: event, instance, apikey, data
- Data: messages (list), key (single message key), message (polymorphic), status
- WebhookMessage: key, pushName, message, status
- MessageKey: id, remoteJid, fromMe
- MessageContent: conversation, extendedTextMessage, audioMessage, imageMessage, plus unknown fields captured via JsonAnySetter

Validation logic:
- Ignore messages without a valid ID or fromMe=true
- Handle polymorphic message nodes (plain text alerts vs structured objects)
- Use idempotency and processing locks to avoid duplicate processing

**Section sources**
- [EvolutionWebhookPayload.java:14-111](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookPayload.java#L14-L111)
- [MessageProcessingService.java:101-291](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L101-L291)

### Security Best Practices
- Use a strong, randomly generated webhook secret (minimum recommended length applies)
- Prefer header-based authentication over query parameters for secrets
- Validate Bearer JWT with HS256 and enforce required claims
- Apply constant-time comparisons for secret validation
- Restrict webhook endpoints to trusted origins and monitor access logs
- Keep Evolution API key and webhook secret in secure configuration stores

**Section sources**
- [EvolutionWebhookCredentialValidator.java:93-107](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidator.java#L93-L107)
- [EvolutionWebhookCredentialValidator.java:129-134](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidator.java#L129-L134)