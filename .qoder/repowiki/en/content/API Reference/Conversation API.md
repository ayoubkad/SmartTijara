# Conversation API

<cite>
**Referenced Files in This Document**
- [ConversationController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationController.java)
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)
- [ConversationDTOs.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationDTOs.java)
- [ConversationService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java)
- [ConversationHistoryService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationHistoryService.java)
- [ConversationRepository.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationRepository.java)
- [Conversation.java](file://api-gateway/src/main/java/com/smarttijara/conversation/Conversation.java)
- [ConversationSseBroker.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java)
- [ConversationStreamConstants.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationStreamConstants.java)
- [CustomerController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/CustomerController.java)
- [InternalConversationController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/InternalConversationController.java)
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [EvolutionApiService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionApiService.java)
- [MessageProcessingService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java)
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [openapi.yaml](file://docs/openapi.yaml)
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
This document provides comprehensive API documentation for conversation management endpoints. It covers HTTP methods, URL patterns under /api/conversations, request/response schemas for conversation creation, message sending, conversation history retrieval, and real-time chat via Server-Sent Events (SSE). It also documents parameter descriptions for conversation initiation, message formatting, customer identification, and conversation state management. The SSE endpoint specifications include connection handling, event types, message formats, and streaming protocols. Example requests/responses and client implementation guidance are included for both REST endpoints and SSE streaming.

## Project Structure
The conversation module resides in the API Gateway service and exposes REST endpoints for managing conversations and customer interactions. The module integrates with internal services for message processing and webhook handling, and supports real-time streaming via SSE.

```mermaid
graph TB
subgraph "API Gateway"
CC["ConversationController"]
CSC["ConversationSseController"]
CIC["InternalConversationController"]
CU["CustomerController"]
end
subgraph "Services"
CS["ConversationService"]
CHS["ConversationHistoryService"]
EWC["EvolutionWebhookController"]
EAS["EvolutionApiService"]
MPS["MessageProcessingService"]
end
subgraph "Domain & Persistence"
CONV["Conversation"]
CONV_REPO["ConversationRepository"]
SSE_BROKER["ConversationSseBroker"]
STREAM_CONST["ConversationStreamConstants"]
end
CC --> CS
CSC --> SSE_BROKER
CIC --> CS
CU --> CS
CS --> CONV
CS --> CONV_REPO
EWC --> MPS
MPS --> EAS
SSE_BROKER --> STREAM_CONST
```

**Diagram sources**
- [ConversationController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationController.java)
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)
- [ConversationService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java)
- [ConversationHistoryService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationHistoryService.java)
- [ConversationRepository.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationRepository.java)
- [Conversation.java](file://api-gateway/src/main/java/com/smarttijara/conversation/Conversation.java)
- [ConversationSseBroker.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java)
- [ConversationStreamConstants.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationStreamConstants.java)
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [EvolutionApiService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionApiService.java)
- [MessageProcessingService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java)

**Section sources**
- [ConversationController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationController.java)
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)
- [InternalConversationController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/InternalConversationController.java)
- [CustomerController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/CustomerController.java)

## Core Components
- ConversationController: Exposes public REST endpoints for conversation management.
- ConversationSseController: Provides SSE endpoints for real-time chat streaming.
- ConversationService: Orchestrates conversation lifecycle, state transitions, and persistence.
- ConversationHistoryService: Retrieves conversation histories and paginates messages.
- ConversationRepository: Data access layer for conversations and related entities.
- Conversation: Domain model representing a conversation entity.
- ConversationSseBroker: Manages SSE connections and event broadcasting.
- ConversationStreamConstants: Defines SSE event types and stream identifiers.
- CustomerController: Handles customer-related operations integrated with conversations.
- InternalConversationController: Internal endpoints for administrative operations.
- EvolutionWebhookController and MessageProcessingService: Integrate external messaging systems (e.g., WhatsApp) with conversation events.

**Section sources**
- [ConversationController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationController.java)
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)
- [ConversationService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java)
- [ConversationHistoryService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationHistoryService.java)
- [ConversationRepository.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationRepository.java)
- [Conversation.java](file://api-gateway/src/main/java/com/smarttijara/conversation/Conversation.java)
- [ConversationSseBroker.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java)
- [ConversationStreamConstants.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationStreamConstants.java)
- [CustomerController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/CustomerController.java)
- [InternalConversationController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/InternalConversationController.java)
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [MessageProcessingService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java)

## Architecture Overview
The conversation API follows a layered architecture:
- Presentation Layer: Controllers expose REST and SSE endpoints.
- Application Layer: Services encapsulate business logic and orchestrate operations.
- Persistence Layer: Repository pattern manages data access.
- Integration Layer: Webhooks and external messaging services integrate via dedicated controllers and services.

```mermaid
sequenceDiagram
participant Client as "Client"
participant CC as "ConversationController"
participant CS as "ConversationService"
participant CHS as "ConversationHistoryService"
participant CONV as "Conversation"
participant CONV_REPO as "ConversationRepository"
Client->>CC : "POST /api/conversations"
CC->>CS : "createConversation(initRequest)"
CS->>CONV : "initialize entity"
CS->>CONV_REPO : "save(entity)"
CONV_REPO-->>CS : "saved entity"
CS-->>CC : "conversation response"
CC-->>Client : "201 Created"
Client->>CC : "GET /api/conversations/{id}/history"
CC->>CHS : "getHistory(conversationId, pagination)"
CHS->>CONV_REPO : "fetch messages"
CONV_REPO-->>CHS : "messages"
CHS-->>CC : "history response"
CC-->>Client : "200 OK"
```

**Diagram sources**
- [ConversationController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationController.java)
- [ConversationService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java)
- [ConversationHistoryService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationHistoryService.java)
- [ConversationRepository.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationRepository.java)
- [Conversation.java](file://api-gateway/src/main/java/com/smarttijara/conversation/Conversation.java)

## Detailed Component Analysis

### REST Endpoints Overview
- Base Path: /api/conversations
- Authentication: Requires valid JWT tokens for protected routes.
- Content-Type: application/json unless otherwise noted.
- Error Responses: Standardized problem JSON with error codes and details.

Endpoints:
- POST /api/conversations
  - Purpose: Initiate a new conversation.
  - Request Body Schema: See [ConversationDTOs.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationDTOs.java)
  - Response: 201 Created with conversation resource.
- GET /api/conversations/{id}/history
  - Purpose: Retrieve conversation history with pagination.
  - Path Parameters:
    - id: Conversation identifier (UUID).
  - Query Parameters:
    - limit: Number of messages per page (default and max limits apply).
    - before: Cursor for pagination (RFC 3339 timestamp).
  - Response: 200 OK with message list and pagination metadata.
- GET /api/conversations/stream
  - Purpose: Establish a Server-Sent Events stream for real-time chat updates.
  - Headers:
    - Authorization: Bearer token.
    - Last-Event-ID: Optional cursor for resuming stream.
  - Response: 200 OK with text/event-stream.

Example Requests/Responses:
- Initiate Conversation
  - Request: POST /api/conversations
  - Body: [ConversationDTOs.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationDTOs.java)
  - Response: 201 Created with conversation resource.
- Send Message
  - Request: POST /api/conversations/{id}/messages
  - Body: Message payload (see message DTOs in [ConversationDTOs.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationDTOs.java))
  - Response: 201 Created with message resource.
- Retrieve History
  - Request: GET /api/conversations/{id}/history?limit=50&before=2023-01-01T00:00:00Z
  - Response: 200 OK with messages array and pagination metadata.
- Real-Time Stream
  - Request: GET /api/conversations/stream
  - Headers: Authorization: Bearer <token>, Last-Event-ID: optional
  - Response: 200 OK, text/event-stream with SSE events.

Parameters and Schemas:
- Conversation Initiation
  - customerIdentifier: Unique customer identifier (phone number or external ID).
  - initialMessage: First message content.
  - metadata: Optional key-value pairs for context.
- Message Sending
  - role: Either "customer" or "agent".
  - content: Message text.
  - attachments: Optional media URLs or identifiers.
- Conversation State Management
  - status: Enumerated states (e.g., pending, active, resolved).
  - lastMessageRole: Tracks the last role to maintain conversation directionality.

**Section sources**
- [ConversationController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationController.java)
- [ConversationDTOs.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationDTOs.java)
- [ConversationHistoryService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationHistoryService.java)
- [CustomerController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/CustomerController.java)

### SSE Endpoint Specification
- Endpoint: GET /api/conversations/stream
- Protocol: Server-Sent Events (text/event-stream)
- Connection Handling:
  - Keep-alive heartbeat events are emitted periodically.
  - Clients should handle Last-Event-ID for resuming interrupted streams.
  - Connection timeouts and reconnection strategies are managed by clients.
- Event Types:
  - message: Delivers new messages in the conversation.
  - status_change: Indicates conversation state transitions.
  - keepalive: Periodic server keepalive.
- Message Formats:
  - Each event includes an event type and data payload conforming to SSE.
  - Data payload includes message details and conversation context.
- Streaming Protocols:
  - Clients should parse lines separated by colon for field-value pairs.
  - Support for retry and id fields is recommended.

```mermaid
sequenceDiagram
participant Client as "Client"
participant CSC as "ConversationSseController"
participant SSE as "ConversationSseBroker"
participant StreamConst as "ConversationStreamConstants"
Client->>CSC : "GET /api/conversations/stream"
CSC->>SSE : "registerConnection(clientId, lastEventId)"
SSE->>StreamConst : "validate constants"
SSE-->>Client : "200 OK, text/event-stream"
SSE-->>Client : "event : message/data : {...}"
SSE-->>Client : "event : status_change/data : {...}"
SSE-->>Client : "event : keepalive"
Client->>SSE : "Last-Event-ID header on reconnect"
SSE-->>Client : "resume from lastEventId"
```

**Diagram sources**
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)
- [ConversationSseBroker.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java)
- [ConversationStreamConstants.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationStreamConstants.java)

**Section sources**
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)
- [ConversationSseBroker.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java)
- [ConversationStreamConstants.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationStreamConstants.java)

### Data Models and Relationships
```mermaid
classDiagram
class Conversation {
+uuid id
+string customerIdentifier
+string status
+datetime createdAt
+datetime updatedAt
+string lastMessageRole
+uuid lastMessageId
}
class ConversationService {
+createConversation(initRequest) Conversation
+getHistory(id, pagination) HistoryPage
+updateStatus(id, status) Conversation
}
class ConversationHistoryService {
+getHistory(id, pagination) HistoryPage
}
class ConversationRepository {
+save(conversation) Conversation
+findById(id) Conversation
+findByCustomer(customerId) Conversation[]
}
ConversationService --> Conversation : "manages"
ConversationService --> ConversationRepository : "persists"
ConversationHistoryService --> ConversationRepository : "queries"
```

**Diagram sources**
- [Conversation.java](file://api-gateway/src/main/java/com/smarttijara/conversation/Conversation.java)
- [ConversationService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java)
- [ConversationHistoryService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationHistoryService.java)
- [ConversationRepository.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationRepository.java)

**Section sources**
- [Conversation.java](file://api-gateway/src/main/java/com/smarttijara/conversation/Conversation.java)
- [ConversationService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java)
- [ConversationHistoryService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationHistoryService.java)
- [ConversationRepository.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationRepository.java)

### Webhook Integration and Message Processing
External messaging systems (e.g., WhatsApp) integrate via webhook controllers and message processing services. These components translate incoming events into conversation messages and trigger SSE broadcasts.

```mermaid
sequenceDiagram
participant Ext as "External Messaging Platform"
participant EWC as "EvolutionWebhookController"
participant MPS as "MessageProcessingService"
participant CS as "ConversationService"
participant SSE as "ConversationSseBroker"
Ext->>EWC : "Webhook POST /webhook/evolution"
EWC->>MPS : "processIncomingMessage(payload)"
MPS->>CS : "createMessageFromWebhook(webhookMessage)"
CS-->>MPS : "message persisted"
MPS->>SSE : "publishEvent(message)"
SSE-->>Clients : "SSE event : message"
```

**Diagram sources**
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [MessageProcessingService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java)
- [EvolutionApiService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionApiService.java)
- [ConversationService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java)
- [ConversationSseBroker.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java)

**Section sources**
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [MessageProcessingService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java)
- [EvolutionApiService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionApiService.java)
- [ConversationService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java)
- [ConversationSseBroker.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java)

## Dependency Analysis
- Controllers depend on services for business logic.
- Services depend on repositories for persistence.
- SSE broker depends on stream constants for event typing.
- Webhook controllers depend on message processing services and external APIs.

```mermaid
graph LR
CC["ConversationController"] --> CS["ConversationService"]
CSC["ConversationSseController"] --> SSE["ConversationSseBroker"]
CIC["InternalConversationController"] --> CS
CU["CustomerController"] --> CS
CS --> CONV_REPO["ConversationRepository"]
SSE --> STREAM_CONST["ConversationStreamConstants"]
EWC["EvolutionWebhookController"] --> MPS["MessageProcessingService"]
MPS --> EAS["EvolutionApiService"]
```

**Diagram sources**
- [ConversationController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationController.java)
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)
- [ConversationService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java)
- [ConversationRepository.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationRepository.java)
- [ConversationSseBroker.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java)
- [ConversationStreamConstants.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationStreamConstants.java)
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [MessageProcessingService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java)
- [EvolutionApiService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionApiService.java)

**Section sources**
- [ConversationController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationController.java)
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)
- [ConversationService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java)
- [ConversationRepository.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationRepository.java)
- [ConversationSseBroker.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java)
- [ConversationStreamConstants.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationStreamConstants.java)
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [MessageProcessingService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java)
- [EvolutionApiService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionApiService.java)

## Performance Considerations
- Pagination: Use limit and before parameters to control history retrieval volume.
- SSE Keep-Alive: Configure appropriate intervals to balance responsiveness and bandwidth.
- Caching: Consider caching frequently accessed conversation summaries.
- Indexing: Ensure database indexes on customerIdentifier, timestamps, and status for efficient queries.
- Concurrency: Use asynchronous processing for webhook events to avoid blocking SSE streams.

## Troubleshooting Guide
Common Issues and Resolutions:
- Authentication Failure
  - Symptom: 401 Unauthorized on protected endpoints.
  - Resolution: Verify Bearer token validity and expiration.
- Invalid Conversation ID
  - Symptom: 404 Not Found when accessing history or messages.
  - Resolution: Confirm conversation exists and identifiers are correct.
- SSE Connection Drops
  - Symptom: Stream disconnects mid-session.
  - Resolution: Implement Last-Event-ID resume and exponential backoff reconnection.
- Rate Limiting
  - Symptom: 429 Too Many Requests.
  - Resolution: Implement client-side rate limiting and jittered retries.
- Timeout Handling
  - Symptom: 504 Gateway Timeout during long polling or streaming.
  - Resolution: Adjust upstream timeouts and consider chunked responses for SSE.

**Section sources**
- [GlobalExceptionHandler.java](file://api-gateway/src/main/java/com/smarttijara/exception/GlobalExceptionHandler.java)
- [ApiProblemFactory.java](file://api-gateway/src/main/java/com/smarttijara/exception/ApiProblemFactory.java)

## Conclusion
The conversation API provides robust capabilities for initiating conversations, exchanging messages, retrieving histories, and engaging in real-time chat via SSE. Its modular design ensures clear separation of concerns, while integration points support external messaging platforms. Proper client-side handling of SSE events, pagination, and error scenarios is essential for reliable operation.

## Appendices

### OpenAPI Reference
For detailed endpoint definitions, schemas, and examples, refer to the OpenAPI specification.

**Section sources**
- [openapi.yaml](file://docs/openapi.yaml)

### Configuration Notes
- CORS and Security: Ensure proper CORS configuration for SSE and REST endpoints.
- Logging: Enable structured logging for SSE events and webhook processing.
- Monitoring: Track SSE connection counts, message throughput, and error rates.

**Section sources**
- [application.yml](file://api-gateway/src/main/resources/application.yml)