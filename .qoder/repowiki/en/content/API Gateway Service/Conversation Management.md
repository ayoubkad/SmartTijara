# Conversation Management

<cite>
**Referenced Files in This Document**
- [Conversation.java](file://api-gateway/src/main/java/com/smarttijara/conversation/Conversation.java)
- [ConversationController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationController.java)
- [ConversationDTOs.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationDTOs.java)
- [ConversationHistoryService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationHistoryService.java)
- [ConversationInternalController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationInternalController.java)
- [ConversationRepository.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationRepository.java)
- [ConversationService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java)
- [ConversationSseBroker.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java)
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)
- [ConversationStreamConstants.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationStreamConstants.java)
- [CustomerController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/CustomerController.java)
- [FailedAgentReply.java](file://api-gateway/src/main/java/com/smarttijara/conversation/FailedAgentReply.java)
- [FailedAgentReplyRepository.java](file://api-gateway/src/main/java/com/smarttijara/conversation/FailedAgentReplyRepository.java)
- [FailedAgentReplyService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/FailedAgentReplyService.java)
- [MessageClassifier.java](file://api-gateway/src/main/java/com/smarttijara/conversation/MessageClassifier.java)
- [InternalConversationController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/InternalConversationController.java)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)
- [AiServiceProperties.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceProperties.java)
- [AiModels.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiModels.java)
- [useConversationStream.ts](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts)
- [api.ts](file://web-widget/lib/api.ts)
- [V12__add_conversations_table.sql](file://api-gateway/src/main/resources/db/migration/V12__add_conversations_table.sql)
- [V13__add_last_message_role.sql](file://api-gateway/src/main/resources/db/migration/V13__add_last_message_role.sql)
- [V14__add_conversation_previous_status.sql](file://api-gateway/src/main/resources/db/migration/V14__add_conversation_previous_status.sql)
- [V15__conversations_normalize_phones_unique_constraint.sql](file://api-gateway/src/main/resources/db/migration/V15__conversations_normalize_phones_unique_constraint.sql)
- [V16__add_conversation_last_message_id.sql](file://api-gateway/src/main/resources/db/migration/V16__add_conversation_last_message_id.sql)
- [V17__add_failed_agent_replies.sql](file://api-gateway/src/main/resources/db/migration/V17__add_failed_agent_replies.sql)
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
This document describes the Conversation Management system responsible for real-time chat functionality and conversation persistence. It covers the complete conversation lifecycle from creation to history management and streaming updates. It documents the Server-Sent Events (SSE) implementation for real-time client-server communication, the conversation classification system, failed reply handling, and customer interaction patterns. Implementation details include controllers, service layers, and repository patterns. Examples illustrate conversation creation, message streaming, history retrieval, and status management. The system integrates with the AI Service for intelligent responses and connects to the web widget frontend via SSE and REST APIs.

## Project Structure
The Conversation Management system resides in the API Gateway module under the conversation package. It includes:
- Domain model and persistence layer (entity, repository)
- Service layer (business logic)
- Controllers (REST endpoints and SSE)
- Streaming infrastructure (broker and constants)
- Classification and failure handling utilities
- Database migrations supporting conversations and related statuses

```mermaid
graph TB
subgraph "API Gateway - Conversation Module"
A["Conversation.java"]
B["ConversationRepository.java"]
C["ConversationService.java"]
D["ConversationController.java"]
E["ConversationInternalController.java"]
F["ConversationSseController.java"]
G["ConversationSseBroker.java"]
H["ConversationStreamConstants.java"]
I["ConversationHistoryService.java"]
J["MessageClassifier.java"]
K["FailedAgentReply.java"]
L["FailedAgentReplyService.java"]
M["FailedAgentReplyRepository.java"]
N["CustomerController.java"]
O["InternalConversationController.java"]
end
subgraph "AI Service Integration"
P["AiServiceClient.java"]
Q["AiServiceProperties.java"]
R["AiModels.java"]
end
subgraph "Web Widget Frontend"
S["useConversationStream.ts"]
T["api.ts"]
end
D --> C
E --> C
F --> G
G --> C
C --> B
C --> J
C --> L
L --> M
C --> P
S --> F
T --> D
```

**Diagram sources**
- [Conversation.java](file://api-gateway/src/main/java/com/smarttijara/conversation/Conversation.java)
- [ConversationRepository.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationRepository.java)
- [ConversationService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java)
- [ConversationController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationController.java)
- [ConversationInternalController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationInternalController.java)
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)
- [ConversationSseBroker.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java)
- [ConversationStreamConstants.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationStreamConstants.java)
- [ConversationHistoryService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationHistoryService.java)
- [MessageClassifier.java](file://api-gateway/src/main/java/com/smarttijara/conversation/MessageClassifier.java)
- [FailedAgentReply.java](file://api-gateway/src/main/java/com/smarttijara/conversation/FailedAgentReply.java)
- [FailedAgentReplyService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/FailedAgentReplyService.java)
- [FailedAgentReplyRepository.java](file://api-gateway/src/main/java/com/smarttijara/conversation/FailedAgentReplyRepository.java)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)
- [AiServiceProperties.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceProperties.java)
- [AiModels.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiModels.java)
- [useConversationStream.ts](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts)
- [api.ts](file://web-widget/lib/api.ts)

**Section sources**
- [Conversation.java](file://api-gateway/src/main/java/com/smarttijara/conversation/Conversation.java)
- [ConversationRepository.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationRepository.java)
- [ConversationService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java)
- [ConversationController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationController.java)
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)
- [ConversationSseBroker.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)

## Core Components
- Conversation entity: Represents persisted conversation records with metadata such as customer identifiers, status, last message role, and timestamps.
- ConversationRepository: Data access interface for CRUD operations and queries on conversations.
- ConversationService: Orchestrates conversation lifecycle, status transitions, classification, and AI response integration.
- ConversationController and ConversationInternalController: Expose REST endpoints for external and internal callers to create, update, and manage conversations.
- ConversationSseController and ConversationSseBroker: Provide real-time streaming of conversation events to clients via Server-Sent Events.
- ConversationHistoryService: Handles historical retrieval and pagination of conversation messages.
- MessageClassifier: Classifies incoming messages to guide routing and status management.
- FailedAgentReply and related service/repository: Tracks and manages failed agent replies for diagnostics and retries.
- AI Service integration: Delegates intelligent responses to the AI Service client and respects configuration properties.

**Section sources**
- [Conversation.java](file://api-gateway/src/main/java/com/smarttijara/conversation/Conversation.java)
- [ConversationRepository.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationRepository.java)
- [ConversationService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java)
- [ConversationController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationController.java)
- [ConversationInternalController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationInternalController.java)
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)
- [ConversationSseBroker.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java)
- [ConversationHistoryService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationHistoryService.java)
- [MessageClassifier.java](file://api-gateway/src/main/java/com/smarttijara/conversation/MessageClassifier.java)
- [FailedAgentReply.java](file://api-gateway/src/main/java/com/smarttijara/conversation/FailedAgentReply.java)
- [FailedAgentReplyService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/FailedAgentReplyService.java)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)

## Architecture Overview
The system follows a layered architecture:
- Presentation Layer: REST controllers expose endpoints; SSE controller streams updates.
- Application Layer: Services encapsulate business logic and orchestrate domain operations.
- Persistence Layer: Repository pattern abstracts database interactions.
- Integration Layer: AI Service client integrates external intelligent responses.
- Frontend Integration: Web widget consumes REST and SSE endpoints.

```mermaid
graph TB
UI["Web Widget<br/>useConversationStream.ts"] --> REST["REST Controllers<br/>ConversationController.java<br/>ConversationInternalController.java"]
UI --> SSE["SSE Controller<br/>ConversationSseController.java"]
REST --> SVC["ConversationService.java"]
SSE --> BROKER["ConversationSseBroker.java"]
SVC --> REPO["ConversationRepository.java"]
SVC --> CLASS["MessageClassifier.java"]
SVC --> FAIL["FailedAgentReplyService.java"]
SVC --> AI["AiServiceClient.java"]
SVC --> HISTORY["ConversationHistoryService.java"]
REPO --> DB["Database<br/>Migrations V12-V17"]
```

**Diagram sources**
- [ConversationController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationController.java)
- [ConversationInternalController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationInternalController.java)
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)
- [ConversationSseBroker.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java)
- [ConversationService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java)
- [ConversationRepository.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationRepository.java)
- [MessageClassifier.java](file://api-gateway/src/main/java/com/smarttijara/conversation/MessageClassifier.java)
- [FailedAgentReplyService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/FailedAgentReplyService.java)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)
- [ConversationHistoryService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationHistoryService.java)
- [V12__add_conversations_table.sql](file://api-gateway/src/main/resources/db/migration/V12__add_conversations_table.sql)
- [V17__add_failed_agent_replies.sql](file://api-gateway/src/main/resources/db/migration/V17__add_failed_agent_replies.sql)

## Detailed Component Analysis

### Conversation Entity and Repository
- Entity fields capture conversation identity, customer linkage, status, last message role, previous status, and metadata for persistence.
- Repository defines methods for saving, finding by customer, paginated history retrieval, and status transitions.
- Database migrations define the schema and constraints for conversations and related audit fields.

```mermaid
classDiagram
class Conversation {
+id
+customerId
+status
+lastMessageRole
+previousStatus
+lastMessageId
+createdAt
+updatedAt
}
class ConversationRepository {
+save(conversation)
+findByCustomerId(customerId)
+findHistoryPaginated(customerId, page, size)
+transitionStatus(id, newStatus, previousStatus)
}
ConversationRepository --> Conversation : "persists"
```

**Diagram sources**
- [Conversation.java](file://api-gateway/src/main/java/com/smarttijara/conversation/Conversation.java)
- [ConversationRepository.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationRepository.java)
- [V12__add_conversations_table.sql](file://api-gateway/src/main/resources/db/migration/V12__add_conversations_table.sql)
- [V13__add_last_message_role.sql](file://api-gateway/src/main/resources/db/migration/V13__add_last_message_role.sql)
- [V14__add_conversation_previous_status.sql](file://api-gateway/src/main/resources/db/migration/V14__add_conversation_previous_status.sql)
- [V15__conversations_normalize_phones_unique_constraint.sql](file://api-gateway/src/main/resources/db/migration/V15__conversations_normalize_phones_unique_constraint.sql)
- [V16__add_conversation_last_message_id.sql](file://api-gateway/src/main/resources/db/migration/V16__add_conversation_last_message_id.sql)

**Section sources**
- [Conversation.java](file://api-gateway/src/main/java/com/smarttijara/conversation/Conversation.java)
- [ConversationRepository.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationRepository.java)
- [V12__add_conversations_table.sql](file://api-gateway/src/main/resources/db/migration/V12__add_conversations_table.sql)
- [V13__add_last_message_role.sql](file://api-gateway/src/main/resources/db/migration/V13__add_last_message_role.sql)
- [V14__add_conversation_previous_status.sql](file://api-gateway/src/main/resources/db/migration/V14__add_conversation_previous_status.sql)
- [V15__conversations_normalize_phones_unique_constraint.sql](file://api-gateway/src/main/resources/db/migration/V15__conversations_normalize_phones_unique_constraint.sql)
- [V16__add_conversation_last_message_id.sql](file://api-gateway/src/main/resources/db/migration/V16__add_conversation_last_message_id.sql)

### Conversation Service and Business Logic
- Manages conversation lifecycle: creation, status transitions, classification, and persistence.
- Integrates with AI Service for intelligent responses and handles failures via FailedAgentReply tracking.
- Coordinates with History Service for retrieving conversation messages and with SSE Broker for real-time notifications.

```mermaid
sequenceDiagram
participant Client as "Web Widget"
participant Controller as "ConversationController"
participant Service as "ConversationService"
participant Repo as "ConversationRepository"
participant AI as "AiServiceClient"
Client->>Controller : "POST /conversations"
Controller->>Service : "createConversation(payload)"
Service->>Repo : "save(conversation)"
Repo-->>Service : "saved conversation"
Service->>AI : "request intelligent response"
AI-->>Service : "response or error"
Service-->>Controller : "conversation DTO"
Controller-->>Client : "201 Created"
```

**Diagram sources**
- [ConversationController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationController.java)
- [ConversationService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java)
- [ConversationRepository.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationRepository.java)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)

**Section sources**
- [ConversationService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)

### SSE Implementation for Real-Time Updates
- SSE Controller exposes a streaming endpoint for clients to receive conversation events.
- SSE Broker manages connections and broadcasts conversation updates to subscribed clients.
- Stream constants define event types and payload shapes for reliable client parsing.

```mermaid
sequenceDiagram
participant Browser as "Browser Client"
participant SSECtrl as "ConversationSseController"
participant Broker as "ConversationSseBroker"
participant Service as "ConversationService"
Browser->>SSECtrl : "GET /sse/conversations/{id}"
SSECtrl->>Broker : "subscribe(clientId, conversationId)"
loop "Streaming Loop"
Service->>Broker : "publish(event)"
Broker-->>Browser : "data : {event}\n\n"
end
Browser-->>SSECtrl : "disconnect"
SSECtrl->>Broker : "unsubscribe(clientId)"
```

**Diagram sources**
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)
- [ConversationSseBroker.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java)
- [ConversationStreamConstants.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationStreamConstants.java)

**Section sources**
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)
- [ConversationSseBroker.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java)
- [ConversationStreamConstants.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationStreamConstants.java)

### Conversation Classification and Failed Reply Handling
- MessageClassifier determines intent and routing for incoming messages, influencing status transitions.
- FailedAgentReply tracks failures during agent reply generation, enabling diagnostics and retry mechanisms.
- FailedAgentReplyService coordinates persistence and retrieval of failed replies.

```mermaid
flowchart TD
Start(["Incoming Message"]) --> Classify["MessageClassifier.classify(message)"]
Classify --> StatusChange{"Requires Status Change?"}
StatusChange --> |Yes| Transition["Transition Conversation Status"]
StatusChange --> |No| Continue["Continue Normal Flow"]
Transition --> Persist["Persist Status Change"]
Continue --> Persist
Persist --> AI["Request AI Response"]
AI --> AIResult{"AI Response OK?"}
AIResult --> |No| MarkFail["Mark Failed Agent Reply"]
AIResult --> |Yes| Publish["Publish SSE Event"]
MarkFail --> Publish
Publish --> End(["Done"])
```

**Diagram sources**
- [MessageClassifier.java](file://api-gateway/src/main/java/com/smarttijara/conversation/MessageClassifier.java)
- [ConversationService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java)
- [FailedAgentReply.java](file://api-gateway/src/main/java/com/smarttijara/conversation/FailedAgentReply.java)
- [FailedAgentReplyService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/FailedAgentReplyService.java)

**Section sources**
- [MessageClassifier.java](file://api-gateway/src/main/java/com/smarttijara/conversation/MessageClassifier.java)
- [FailedAgentReply.java](file://api-gateway/src/main/java/com/smarttijara/conversation/FailedAgentReply.java)
- [FailedAgentReplyService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/FailedAgentReplyService.java)

### Customer Interaction Patterns and History Management
- CustomerController exposes endpoints for customer-facing interactions.
- ConversationHistoryService retrieves paginated message history for a conversation.
- Internal controllers support backend-to-backend operations and administrative tasks.

```mermaid
sequenceDiagram
participant Customer as "Customer"
participant CustCtrl as "CustomerController"
participant HistSvc as "ConversationHistoryService"
participant Repo as "ConversationRepository"
Customer->>CustCtrl : "GET /customer/conversations/{id}/history?page&size"
CustCtrl->>HistSvc : "getHistoryPaginated(id, page, size)"
HistSvc->>Repo : "findHistoryPaginated(id, page, size)"
Repo-->>HistSvc : "page of messages"
HistSvc-->>CustCtrl : "messages"
CustCtrl-->>Customer : "200 OK"
```

**Diagram sources**
- [CustomerController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/CustomerController.java)
- [ConversationHistoryService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationHistoryService.java)
- [ConversationRepository.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationRepository.java)

**Section sources**
- [CustomerController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/CustomerController.java)
- [ConversationHistoryService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationHistoryService.java)

### Frontend Integration with Web Widget
- useConversationStream.ts consumes SSE events for real-time updates.
- api.ts provides REST client utilities for conversation operations.

```mermaid
sequenceDiagram
participant Widget as "Web Widget"
participant Hook as "useConversationStream.ts"
participant API as "api.ts"
participant SSE as "ConversationSseController"
Widget->>Hook : "initialize with conversationId"
Hook->>SSE : "open SSE connection"
SSE-->>Hook : "stream events"
Widget->>API : "call REST endpoints"
API-->>Widget : "responses"
```

**Diagram sources**
- [useConversationStream.ts](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts)
- [api.ts](file://web-widget/lib/api.ts)
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)

**Section sources**
- [useConversationStream.ts](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts)
- [api.ts](file://web-widget/lib/api.ts)

## Dependency Analysis
The system exhibits clean separation of concerns:
- Controllers depend on services for business logic.
- Services depend on repositories for persistence and on classifiers/failure handlers for operational robustness.
- SSE Broker depends on services to publish events.
- AI Service client is integrated at the service boundary.
- Frontend hooks depend on SSE and REST endpoints.

```mermaid
graph LR
Controllers["Controllers"] --> ServiceLayer["Services"]
ServiceLayer --> Repos["Repositories"]
ServiceLayer --> Classifier["MessageClassifier"]
ServiceLayer --> FailSvc["FailedAgentReplyService"]
ServiceLayer --> AISvc["AiServiceClient"]
SSECtrl["SSE Controller"] --> Broker["SSE Broker"]
Broker --> ServiceLayer
Frontend["Web Widget"] --> Controllers
Frontend --> SSECtrl
```

**Diagram sources**
- [ConversationController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationController.java)
- [ConversationService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java)
- [ConversationRepository.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationRepository.java)
- [MessageClassifier.java](file://api-gateway/src/main/java/com/smarttijara/conversation/MessageClassifier.java)
- [FailedAgentReplyService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/FailedAgentReplyService.java)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)
- [ConversationSseBroker.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java)

**Section sources**
- [ConversationController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationController.java)
- [ConversationService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java)
- [ConversationRepository.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationRepository.java)
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)
- [ConversationSseBroker.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java)

## Performance Considerations
- SSE scalability: Limit concurrent connections per client; implement connection pooling and graceful disconnect handling.
- Pagination: Use paginated history retrieval to avoid large payloads.
- AI latency: Integrate timeouts and fallbacks when calling the AI Service to prevent blocking.
- Database indexing: Ensure indexes on frequently queried fields (customer ID, timestamps) to optimize repository queries.
- Classification caching: Cache classification decisions for repeated messages to reduce processing overhead.
- Backpressure: Apply debouncing for rapid message bursts to minimize unnecessary SSE publishes.

## Troubleshooting Guide
- SSE connection drops: Verify client reconnection logic and server-side keep-alive settings.
- Missing events: Check SSE Broker subscription/unsubscription flows and event publishing triggers.
- AI response errors: Inspect AI Service client configuration and error propagation in the service layer.
- Failed replies: Review FailedAgentReply entries to diagnose and retry failed agent responses.
- Status inconsistencies: Validate status transitions and previous status tracking in the repository.

**Section sources**
- [ConversationSseBroker.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)
- [FailedAgentReply.java](file://api-gateway/src/main/java/com/smarttijara/conversation/FailedAgentReply.java)
- [ConversationRepository.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationRepository.java)

## Conclusion
The Conversation Management system provides a robust foundation for real-time chat and persistent conversation handling. Its layered design, SSE streaming, classification, and failure handling mechanisms enable scalable customer interactions. Integration with the AI Service enhances responsiveness, while the web widget frontend benefits from both REST and SSE capabilities. Proper connection management, performance tuning, and error handling ensure reliability in production environments.