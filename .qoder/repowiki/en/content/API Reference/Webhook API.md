# Webhook API

<cite>
**Referenced Files in This Document**
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [EvolutionWebhookCredentialValidator.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidator.java)
- [EvolutionWebhookPayload.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookPayload.java)
- [MessageProcessingService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java)
- [EvolutionApiService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionApiService.java)
- [EvolutionWebhookSecurityFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java)
- [EvolutionApiProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/EvolutionApiProperties.java)
- [EvolutionWebhookGatewayProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/EvolutionWebhookGatewayProperties.java)
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [EvolutionWebhookControllerTest.java](file://api-gateway/src/test/java/com/smarttijara/webhook/EvolutionWebhookControllerTest.java)
- [EvolutionWebhookCredentialValidatorTest.java](file://api-gateway/src/test/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidatorTest.java)
- [EvolutionWebhookPayloadTest.java](file://api-gateway/src/test/java/com/smarttijara/webhook/EvolutionWebhookPayloadTest.java)
- [MessageProcessingServiceTest.java](file://api-gateway/src/test/java/com/smarttijara/webhook/MessageProcessingServiceTest.java)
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
This document provides comprehensive API documentation for the WhatsApp webhook endpoints integrated via the Evolution API gateway. It covers HTTP methods, URL patterns, request schemas for WhatsApp message payloads, signature verification, credential validation, and security measures. It also includes examples of webhook payloads for different message types (text, media, location), delivery receipts, and status updates, along with configuration requirements, retry mechanisms, error handling, and client implementation guidance.

## Project Structure
The webhook functionality resides in the API Gateway module under the webhook package. Key components include:
- Controller for receiving and validating incoming webhook requests
- Credential validator for verifying webhook credentials
- Payload model representing the structure of incoming webhook events
- Message processing service for handling and transforming events
- Security filter for enforcing webhook security policies
- Configuration properties for Evolution API and webhook gateway settings

```mermaid
graph TB
subgraph "API Gateway"
C["EvolutionWebhookController"]
V["EvolutionWebhookCredentialValidator"]
P["EvolutionWebhookPayload"]
S["MessageProcessingService"]
F["EvolutionWebhookSecurityFilter"]
A["EvolutionApiService"]
end
subgraph "Configuration"
AP["EvolutionApiProperties"]
GP["EvolutionWebhookGatewayProperties"]
YML["application.yml"]
end
C --> V
C --> P
C --> S
C --> F
S --> A
V --> AP
V --> GP
F --> AP
F --> GP
AP --> YML
GP --> YML
```

**Diagram sources**
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [EvolutionWebhookCredentialValidator.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidator.java)
- [EvolutionWebhookPayload.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookPayload.java)
- [MessageProcessingService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java)
- [EvolutionApiService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionApiService.java)
- [EvolutionWebhookSecurityFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java)
- [EvolutionApiProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/EvolutionApiProperties.java)
- [EvolutionWebhookGatewayProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/EvolutionWebhookGatewayProperties.java)
- [application.yml](file://api-gateway/src/main/resources/application.yml)

**Section sources**
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [EvolutionWebhookCredentialValidator.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidator.java)
- [EvolutionWebhookPayload.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookPayload.java)
- [MessageProcessingService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java)
- [EvolutionApiService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionApiService.java)
- [EvolutionWebhookSecurityFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java)
- [EvolutionApiProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/EvolutionApiProperties.java)
- [EvolutionWebhookGatewayProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/EvolutionWebhookGatewayProperties.java)
- [application.yml](file://api-gateway/src/main/resources/application.yml)

## Core Components
- EvolutionWebhookController: Receives incoming webhook events, validates credentials, and delegates processing to the message processing service.
- EvolutionWebhookCredentialValidator: Validates webhook credentials against configured properties and security policies.
- EvolutionWebhookPayload: Defines the structure of incoming webhook events, including message types, contacts, media, and metadata.
- MessageProcessingService: Transforms and routes webhook events to downstream systems or internal services.
- EvolutionWebhookSecurityFilter: Enforces security policies for webhook endpoints, including origin checks and rate limiting.
- EvolutionApiService: Integrates with the Evolution API to manage instances and handle webhook configurations.

**Section sources**
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [EvolutionWebhookCredentialValidator.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidator.java)
- [EvolutionWebhookPayload.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookPayload.java)
- [MessageProcessingService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java)
- [EvolutionApiService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionApiService.java)
- [EvolutionWebhookSecurityFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java)

## Architecture Overview
The webhook architecture follows a layered design:
- Incoming requests are validated by the security filter and credential validator
- The controller parses the payload and delegates to the message processing service
- The message processing service transforms and forwards events to internal systems
- Configuration properties define Evolution API endpoints and webhook gateway settings

```mermaid
sequenceDiagram
participant WA as "WhatsApp Instance"
participant GW as "EvolutionWebhookController"
participant SEC as "EvolutionWebhookSecurityFilter"
participant VAL as "EvolutionWebhookCredentialValidator"
participant PROC as "MessageProcessingService"
participant INT as "Internal Systems"
WA->>GW : "POST /webhook"
GW->>SEC : "Validate security policy"
SEC-->>GW : "Policy check result"
GW->>VAL : "Validate credentials"
VAL-->>GW : "Credentials validity"
GW->>PROC : "Process payload"
PROC->>INT : "Forward transformed event"
INT-->>PROC : "Acknowledge"
PROC-->>GW : "Processing result"
GW-->>WA : "HTTP 200 OK"
```

**Diagram sources**
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [EvolutionWebhookCredentialValidator.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidator.java)
- [MessageProcessingService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java)
- [EvolutionWebhookSecurityFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java)

## Detailed Component Analysis

### EvolutionWebhookController
Responsibilities:
- Define HTTP endpoint for webhook reception
- Validate incoming requests using security filters and credential validators
- Parse and route webhook payloads to the message processing service
- Return appropriate HTTP responses for successful and failed deliveries

Key behaviors:
- Accepts POST requests at the configured webhook URL
- Applies security filtering before processing
- Delegates payload validation to the credential validator
- Invokes message processing service for event handling

**Section sources**
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)

### EvolutionWebhookCredentialValidator
Responsibilities:
- Validate webhook credentials against configured properties
- Enforce security policies for webhook endpoints
- Verify webhook signatures and authenticity

Key behaviors:
- Compares received credentials with configured Evolution API properties
- Validates webhook gateway properties for secure communication
- Ensures origin and rate-limit compliance

**Section sources**
- [EvolutionWebhookCredentialValidator.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidator.java)
- [EvolutionApiProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/EvolutionApiProperties.java)
- [EvolutionWebhookGatewayProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/EvolutionWebhookGatewayProperties.java)

### EvolutionWebhookPayload
Responsibilities:
- Define the schema for incoming webhook events
- Support various message types including text, media, and location
- Include contact information, timestamps, and metadata

Key attributes:
- Message type identifiers (text, media, location)
- Contact identifiers and profile information
- Media metadata (URLs, MIME types, sizes)
- Delivery receipts and status updates
- Event timestamps and correlation IDs

**Section sources**
- [EvolutionWebhookPayload.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookPayload.java)

### MessageProcessingService
Responsibilities:
- Transform webhook payloads into internal event formats
- Route processed events to downstream systems
- Handle errors and retries for failed deliveries

Key behaviors:
- Normalizes message content and metadata
- Generates internal event objects for consumers
- Manages retry logic and error reporting

**Section sources**
- [MessageProcessingService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java)

### EvolutionWebhookSecurityFilter
Responsibilities:
- Enforce security policies for webhook endpoints
- Validate origins and enforce rate limits
- Prevent unauthorized access and abuse

Key behaviors:
- Checks request origins against allowed domains
- Applies rate-limiting to prevent overload
- Logs and reports security violations

**Section sources**
- [EvolutionWebhookSecurityFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java)

### EvolutionApiService
Responsibilities:
- Integrate with the Evolution API for instance management
- Configure and manage webhook subscriptions
- Handle provisioning and deprovisioning of webhook endpoints

Key behaviors:
- Creates and updates webhook configurations
- Manages instance lifecycle and health monitoring
- Coordinates with internal services for event routing

**Section sources**
- [EvolutionApiService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionApiService.java)

## Dependency Analysis
The webhook components are tightly coupled but maintain clear separation of concerns:
- Controller depends on validator, payload model, and message processing service
- Validator depends on configuration properties for credentials and gateway settings
- Message processing service depends on internal systems for event routing
- Security filter depends on configuration properties for policy enforcement

```mermaid
classDiagram
class EvolutionWebhookController {
+receiveWebhook()
+validateCredentials()
+processPayload()
}
class EvolutionWebhookCredentialValidator {
+validateCredentials()
+enforceSecurityPolicy()
}
class EvolutionWebhookPayload {
+messageType
+contactInfo
+mediaMetadata
+deliveryReceipts
+statusUpdates
}
class MessageProcessingService {
+transformPayload()
+routeEvent()
+handleRetry()
}
class EvolutionWebhookSecurityFilter {
+validateOrigin()
+applyRateLimit()
+logViolation()
}
class EvolutionApiService {
+configureWebhook()
+manageInstance()
+coordinateRouting()
}
EvolutionWebhookController --> EvolutionWebhookCredentialValidator : "validates"
EvolutionWebhookController --> EvolutionWebhookPayload : "parses"
EvolutionWebhookController --> MessageProcessingService : "delegates"
EvolutionWebhookController --> EvolutionWebhookSecurityFilter : "enforces"
MessageProcessingService --> EvolutionApiService : "coordinates"
```

**Diagram sources**
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [EvolutionWebhookCredentialValidator.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidator.java)
- [EvolutionWebhookPayload.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookPayload.java)
- [MessageProcessingService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java)
- [EvolutionWebhookSecurityFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java)
- [EvolutionApiService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionApiService.java)

**Section sources**
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [EvolutionWebhookCredentialValidator.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidator.java)
- [EvolutionWebhookPayload.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookPayload.java)
- [MessageProcessingService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java)
- [EvolutionWebhookSecurityFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java)
- [EvolutionApiService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionApiService.java)

## Performance Considerations
- Rate limiting: Apply rate limits in the security filter to prevent abuse and ensure fair resource allocation
- Asynchronous processing: Use asynchronous message processing to avoid blocking webhook responses
- Payload size limits: Implement size limits for media attachments to prevent memory exhaustion
- Retry backoff: Implement exponential backoff for failed deliveries to reduce load on downstream systems
- Monitoring: Track webhook processing metrics to identify performance bottlenecks and failures

## Troubleshooting Guide
Common issues and resolutions:
- Authentication failures: Verify webhook credentials match configured properties and check for typos in URLs
- Signature verification errors: Ensure signature algorithms and keys match between WhatsApp and gateway configurations
- Payload parsing errors: Validate JSON structure against the payload schema and check for missing required fields
- Security policy violations: Review allowed origins and rate limit configurations in security filter settings
- Processing failures: Check message processing logs for exceptions and implement proper error handling and retry logic

**Section sources**
- [EvolutionWebhookCredentialValidatorTest.java](file://api-gateway/src/test/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidatorTest.java)
- [EvolutionWebhookPayloadTest.java](file://api-gateway/src/test/java/com/smarttijara/webhook/EvolutionWebhookPayloadTest.java)
- [MessageProcessingServiceTest.java](file://api-gateway/src/test/java/com/smarttijara/webhook/MessageProcessingServiceTest.java)
- [EvolutionWebhookControllerTest.java](file://api-gateway/src/test/java/com/smarttijara/webhook/EvolutionWebhookControllerTest.java)

## Conclusion
The webhook API provides a robust foundation for integrating WhatsApp messaging events into the SmartTijara platform. With proper configuration, security enforcement, and error handling, it enables reliable real-time communication between WhatsApp instances and internal systems. The modular design allows for easy extension and maintenance while ensuring scalability and performance.

## Appendices

### API Endpoints
- Base URL: Configured via application properties
- Endpoint: POST /webhook
- Content-Type: application/json
- Authentication: Bearer token or shared secret as per configuration

### Request Schema
- messageType: Enumerated value indicating message type (text, media, location)
- contacts: Array containing contact identifiers and profile information
- messages: Array containing message details including timestamps and metadata
- status: Enumerated value for delivery status (sent, delivered, read)
- errors: Optional array for error details

### Signature Verification Process
1. Extract signature from request headers
2. Recompute signature using shared secret and request body
3. Compare computed signature with received signature
4. Reject if mismatch occurs

### Credential Validation Requirements
- Shared secret must match configured value
- Origin domain must be whitelisted
- Rate limits must not be exceeded
- Timestamp freshness must be within acceptable window

### Webhook Configuration Requirements
- Secure HTTPS endpoint
- Proper CORS configuration
- Rate limiting enabled
- Signature verification enabled
- Logging and monitoring configured

### Retry Mechanisms
- Exponential backoff strategy
- Maximum retry attempts configurable
- Dead letter queue for permanent failures
- Health checks for downstream systems

### Example Webhook Payloads
Note: The following examples illustrate typical structures. Refer to the payload model for exact field definitions.

- Text message:
{
  "messaging_product": "whatsapp",
  "entry": [{
    "id": "whatsapp_instance_id",
    "changes": [{
      "value": {
        "contacts": [{"input": "+1234567890", "wa_id": "1234567890"}],
        "messages": [{"from": "1234567890", "id": "wamid.ID", "timestamp": "1699123456", "text": {"body": "Hello"}, "type": "text"}]
      }
    }]
  }]
}

- Media message:
{
  "messaging_product": "whatsapp",
  "entry": [{
    "id": "whatsapp_instance_id",
    "changes": [{
      "value": {
        "contacts": [{"input": "+1234567890", "wa_id": "1234567890"}],
        "messages": [{
          "from": "1234567890",
          "id": "wamid.MEDIA_ID",
          "timestamp": "1699123457",
          "media": {
            "caption": "Sample image",
            "mime_type": "image/jpeg",
            "name": "image.jpg",
            "sha256": "example_hash"
          },
          "type": "image"
        }]
      }
    }]
  }]
}

- Location message:
{
  "messaging_product": "whatsapp",
  "entry": [{
    "id": "whatsapp_instance_id",
    "changes": [{
      "value": {
        "contacts": [{"input": "+1234567890", "wa_id": "1234567890"}],
        "messages": [{
          "from": "1234567890",
          "id": "wamid.LOCATION_ID",
          "timestamp": "1699123458",
          "location": {
            "latitude": 37.7749,
            "longitude": -122.4194,
            "name": "Golden Gate Bridge",
            "address": "San Francisco, CA"
          },
          "type": "location"
        }]
      }
    }]
  }]
}

- Delivery receipt:
{
  "messaging_product": "whatsapp",
  "entry": [{
    "id": "whatsapp_instance_id",
    "changes": [{
      "value": {
        "statuses": [{
          "id": "wamid.DELIVERY_ID",
          "recipient_id": "1234567890",
          "status": "delivered",
          "timestamp": "1699123459"
        }]
      }
    }]
  }]
}

### Client Implementation Examples
- Setting up webhook endpoint:
  - Configure HTTPS endpoint with proper SSL certificate
  - Implement signature verification using shared secret
  - Set up rate limiting and origin validation
  - Configure retry mechanism with exponential backoff

- Validating signatures:
  - Extract signature from headers
  - Recompute signature using HMAC-SHA256
  - Compare with received signature
  - Reject if mismatch occurs

- Processing incoming messages:
  - Parse JSON payload according to schema
  - Validate required fields
  - Transform to internal event format
  - Forward to message processing service

- Managing webhook subscriptions:
  - Register webhook URL with WhatsApp
  - Configure event types to receive
  - Set up callback verification
  - Monitor subscription status and health

**Section sources**
- [EvolutionWebhookPayload.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookPayload.java)
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [EvolutionWebhookCredentialValidator.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookCredentialValidator.java)
- [MessageProcessingService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java)
- [EvolutionWebhookSecurityFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/EvolutionWebhookSecurityFilter.java)
- [EvolutionApiService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionApiService.java)
- [EvolutionApiProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/EvolutionApiProperties.java)
- [EvolutionWebhookGatewayProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/EvolutionWebhookGatewayProperties.java)
- [application.yml](file://api-gateway/src/main/resources/application.yml)