# Admin Dashboard

<cite>
**Referenced Files in This Document**
- [layout.tsx](file://web-widget/app/dashboard/layout.tsx)
- [page.tsx](file://web-widget/app/dashboard/page.tsx)
- [customers/page.tsx](file://web-widget/app/dashboard/customers/page.tsx)
- [personalization/page.tsx](file://web-widget/app/dashboard/personalization/page.tsx)
- [products/page.tsx](file://web-widget/app/dashboard/products/page.tsx)
- [settings/page.tsx](file://web-widget/app/dashboard/settings/page.tsx)
- [ChatBubble.tsx](file://web-widget/app/dashboard/customers/components/ChatBubble.tsx)
- [ConversationRow.tsx](file://web-widget/app/dashboard/customers/components/ConversationRow.tsx)
- [useConversationStream.ts](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts)
- [mergeConversation.ts](file://web-widget/app/dashboard/customers/utils/mergeConversation.ts)
- [sortConversations.ts](file://web-widget/app/dashboard/customers/utils/sortConversations.ts)
- [formatRelativeTime.ts](file://web-widget/app/dashboard/customers/utils/formatRelativeTime.ts)
- [CustomerStatsStrip.tsx](file://web-widget/app/dashboard/customers/components/CustomerStatsStrip.tsx)
- [CustomerNotes.tsx](file://web-widget/app/dashboard/customers/components/CustomerNotes.tsx)
- [NewCustomerDialog.tsx](file://web-widget/app/dashboard/customers/components/NewCustomerDialog.tsx)
- [EditCustomerDialog.tsx](file://web-widget/app/dashboard/customers/components/EditCustomerDialog.tsx)
- [ConfirmDeleteDialog.tsx](file://web-widget/app/dashboard/customers/components/ConfirmDeleteDialog.tsx)
- [ContextMenu.tsx](file://web-widget/app/dashboard/customers/components/ContextMenu.tsx)
- [CustomerAvatar.tsx](file://web-widget/app/dashboard/customers/components/CustomerAvatar.tsx)
- [RelativeTime.tsx](file://web-widget/app/dashboard/customers/components/RelativeTime.tsx)
- [EmptyState.tsx](file://web-widget/app/dashboard/customers/components/EmptyState.tsx)
- [LoadingState.tsx](file://web-widget/app/dashboard/customers/components/LoadingState.tsx)
- [conversationIdKey.ts](file://web-widget/app/dashboard/customers/utils/conversationIdKey.ts)
- [isConversationSummary.ts](file://web-widget/app/dashboard/customers/utils/isConversationSummary.ts)
- [truncate.ts](file://web-widget/app/dashboard/customers/utils/truncate.ts)
- [useNow.ts](file://web-widget/app/dashboard/customers/utils/useNow.ts)
- [api.ts](file://web-widget/app/lib/api.ts)
- [whatsappConnectivity.ts](file://web-widget/app/lib/whatsappConnectivity.ts)
- [useWhatsAppEventStream.ts](file://web-widget/app/hooks/useWhatsAppEventStream.ts)
- [useDashboardOverview.ts](file://web-widget/app/hooks/useDashboardOverview.ts)
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)
- [ConversationStreamConstants.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationStreamConstants.java)
- [ConversationService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java)
- [ConversationRepository.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationRepository.java)
- [ConversationHistoryService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationHistoryService.java)
- [ProductController.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java)
- [ProductService.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductService.java)
- [ProductRepository.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductRepository.java)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)
- [AiModels.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiModels.java)
- [AiServiceProperties.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceProperties.java)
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
This document describes the Admin Dashboard for business owners, focusing on the customer management system, conversation workflows, personalization settings, products management, and real-time streaming capabilities. It explains the frontend architecture built with Next.js, the backend APIs exposed via Spring Boot, and the integration points for real-time updates and WhatsApp connectivity.

## Project Structure
The Admin Dashboard is implemented as a Next.js application under web-widget. The dashboard routes include:
- Customers: Real-time chat, conversation history, and customer interaction tools
- Personalization: AI prompt customization
- Products: Product catalog management
- Settings: General configuration

```mermaid
graph TB
subgraph "Frontend (Next.js)"
L["dashboard/layout.tsx"]
H["dashboard/page.tsx"]
C["dashboard/customers/page.tsx"]
P["dashboard/personalization/page.tsx"]
PR["dashboard/products/page.tsx"]
S["dashboard/settings/page.tsx"]
end
subgraph "Backend (Spring Boot)"
EWC["webhook/EvolutionWebhookController.java"]
CSC["conversation/ConversationSseController.java"]
CSVC["conversation/ConversationService.java"]
CR["conversation/ConversationRepository.java"]
CHS["conversation/ConversationHistoryService.java"]
PC["product/ProductController.java"]
PS["product/ProductService.java"]
PRD["product/ProductRepository.java"]
ASC["ai/AiServiceClient.java"]
end
L --> H
H --> C
H --> P
H --> PR
H --> S
C --> CSC
C --> CSVC
C --> CHS
C --> EWC
PR --> PC
PC --> PS
PS --> PRD
P --> ASC
```

**Diagram sources**
- [layout.tsx](file://web-widget/app/dashboard/layout.tsx)
- [page.tsx](file://web-widget/app/dashboard/page.tsx)
- [customers/page.tsx](file://web-widget/app/dashboard/customers/page.tsx)
- [personalization/page.tsx](file://web-widget/app/dashboard/personalization/page.tsx)
- [products/page.tsx](file://web-widget/app/dashboard/products/page.tsx)
- [settings/page.tsx](file://web-widget/app/dashboard/settings/page.tsx)
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)
- [ConversationService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java)
- [ConversationRepository.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationRepository.java)
- [ConversationHistoryService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationHistoryService.java)
- [ProductController.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java)
- [ProductService.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductService.java)
- [ProductRepository.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductRepository.java)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)

**Section sources**
- [layout.tsx](file://web-widget/app/dashboard/layout.tsx)
- [page.tsx](file://web-widget/app/dashboard/page.tsx)

## Core Components
- Main Layout and Navigation: The dashboard layout defines the shell and navigation structure, while the root page renders the main content area.
- Customer Management: Includes real-time chat, conversation rows, customer stats, and dialogs for adding/editing/deleting customers.
- Personalization: AI prompt customization page integrated with the AI service client.
- Products Management: Product listing and management pages backed by product services.
- Settings: Configuration page for general settings.
- Real-time Streaming: SSE-based conversation streaming and WhatsApp event streams.

**Section sources**
- [layout.tsx](file://web-widget/app/dashboard/layout.tsx)
- [page.tsx](file://web-widget/app/dashboard/page.tsx)
- [customers/page.tsx](file://web-widget/app/dashboard/customers/page.tsx)
- [personalization/page.tsx](file://web-widget/app/dashboard/personalization/page.tsx)
- [products/page.tsx](file://web-widget/app/dashboard/products/page.tsx)
- [settings/page.tsx](file://web-widget/app/dashboard/settings/page.tsx)

## Architecture Overview
The Admin Dashboard follows a layered architecture:
- Presentation Layer: Next.js pages and components
- Domain Services: Spring Boot controllers and services
- Data Access: Repositories and database
- External Integrations: AI service, WhatsApp webhook, SSE streaming

```mermaid
graph TB
subgraph "Presentation"
D["Dashboard Pages<br/>Customers, Personalization, Products, Settings"]
W["WhatsApp Connectivity Hooks"]
end
subgraph "Domain Services"
CON["Conversation Service"]
PROD["Product Service"]
AI["AI Service Client"]
end
subgraph "Data"
DB["PostgreSQL"]
REDIS["Redis Streams"]
end
subgraph "External"
WH["Evolution API/Webhooks"]
AIEXT["AI Service"]
end
D --> CON
D --> PROD
D --> AI
D --> W
CON --> DB
PROD --> DB
CON --> REDIS
W --> WH
AI --> AIEXT
```

**Diagram sources**
- [customers/page.tsx](file://web-widget/app/dashboard/customers/page.tsx)
- [personalization/page.tsx](file://web-widget/app/dashboard/personalization/page.tsx)
- [products/page.tsx](file://web-widget/app/dashboard/products/page.tsx)
- [useWhatsAppEventStream.ts](file://web-widget/app/hooks/useWhatsAppEventStream.ts)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)

## Detailed Component Analysis

### Customer Management System
The customer management interface centers around real-time chat, conversation history, and customer interaction tools.

- Real-time Chat Interface
  - ChatBubble: Renders individual messages with sender/receiver indicators and timestamps.
  - ConversationRow: Displays conversation summaries with customer info and last message preview.
  - useConversationStream: Manages SSE connection for live conversation updates, merging new events into the conversation list.
  - mergeConversation: Merges incoming stream events into existing conversations.
  - sortConversations: Sorts conversations by recency or status.
  - formatRelativeTime: Formats timestamps for human-readable relative time.
  - conversationIdKey: Generates stable keys for conversation items.
  - isConversationSummary: Identifies summary vs. full message events.
  - truncate: Truncates long text for previews.
  - useNow: Provides reactive current time for live updates.

- Conversation History Display
  - CustomerStatsStrip: Shows aggregated metrics per customer (e.g., total messages, response time).
  - CustomerNotes: Allows adding notes per customer.
  - EmptyState/LoadingState: Handles empty and loading states during data fetch/stream.

- Customer Interaction Tools
  - NewCustomerDialog: Modal to add new customers.
  - EditCustomerDialog: Modal to edit customer details.
  - ConfirmDeleteDialog: Confirmation dialog for deletion actions.
  - ContextMenu: Right-click menu for quick actions.
  - CustomerAvatar: Avatar component for customer identity.
  - RelativeTime: Reusable relative time formatter.

```mermaid
sequenceDiagram
participant UI as "Customers Page"
participant Hook as "useConversationStream"
participant SSE as "ConversationSseController"
participant Repo as "ConversationRepository"
participant Hist as "ConversationHistoryService"
UI->>Hook : Initialize stream
Hook->>SSE : Establish SSE connection
SSE->>Repo : Query recent conversations
Repo-->>SSE : Conversation list
SSE-->>Hook : Stream events
Hook->>Hist : Merge and sort events
Hist-->>UI : Updated conversation list
UI->>UI : Render ChatBubble/ConversationRow
```

**Diagram sources**
- [customers/page.tsx](file://web-widget/app/dashboard/customers/page.tsx)
- [useConversationStream.ts](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts)
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)
- [ConversationRepository.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationRepository.java)
- [ConversationHistoryService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationHistoryService.java)

**Section sources**
- [ChatBubble.tsx](file://web-widget/app/dashboard/customers/components/ChatBubble.tsx)
- [ConversationRow.tsx](file://web-widget/app/dashboard/customers/components/ConversationRow.tsx)
- [useConversationStream.ts](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts)
- [mergeConversation.ts](file://web-widget/app/dashboard/customers/utils/mergeConversation.ts)
- [sortConversations.ts](file://web-widget/app/dashboard/customers/utils/sortConversations.ts)
- [formatRelativeTime.ts](file://web-widget/app/dashboard/customers/utils/formatRelativeTime.ts)
- [conversationIdKey.ts](file://web-widget/app/dashboard/customers/utils/conversationIdKey.ts)
- [isConversationSummary.ts](file://web-widget/app/dashboard/customers/utils/isConversationSummary.ts)
- [truncate.ts](file://web-widget/app/dashboard/customers/utils/truncate.ts)
- [useNow.ts](file://web-widget/app/dashboard/customers/utils/useNow.ts)
- [CustomerStatsStrip.tsx](file://web-widget/app/dashboard/customers/components/CustomerStatsStrip.tsx)
- [CustomerNotes.tsx](file://web-widget/app/dashboard/customers/components/CustomerNotes.tsx)
- [EmptyState.tsx](file://web-widget/app/dashboard/customers/components/EmptyState.tsx)
- [LoadingState.tsx](file://web-widget/app/dashboard/customers/components/LoadingState.tsx)
- [NewCustomerDialog.tsx](file://web-widget/app/dashboard/customers/components/NewCustomerDialog.tsx)
- [EditCustomerDialog.tsx](file://web-widget/app/dashboard/customers/components/EditCustomerDialog.tsx)
- [ConfirmDeleteDialog.tsx](file://web-widget/app/dashboard/customers/components/ConfirmDeleteDialog.tsx)
- [ContextMenu.tsx](file://web-widget/app/dashboard/customers/components/ContextMenu.tsx)
- [CustomerAvatar.tsx](file://web-widget/app/dashboard/customers/components/CustomerAvatar.tsx)
- [RelativeTime.tsx](file://web-widget/app/dashboard/customers/components/RelativeTime.tsx)

### Conversation Management Components
- ChatBubble
  - Purpose: Render a single message bubble with role, content, and timestamp.
  - Complexity: O(1) render cost per bubble; efficient DOM structure.
  - Integration: Consumed by the chat UI and updated via stream merges.

- ConversationRow
  - Purpose: Display a compact row representing a conversation with customer avatar, last message, and status.
  - Complexity: O(n log n) sorting dominates when updating the list; rendering is O(1) per row.
  - Integration: Drives selection and navigation to the full chat view.

- Customer Statistics Display
  - CustomerStatsStrip: Aggregates metrics like total conversations, average response time, and sentiment.
  - Implementation pattern: Computed from conversation history and streamed updates.

**Section sources**
- [ChatBubble.tsx](file://web-widget/app/dashboard/customers/components/ChatBubble.tsx)
- [ConversationRow.tsx](file://web-widget/app/dashboard/customers/components/ConversationRow.tsx)
- [CustomerStatsStrip.tsx](file://web-widget/app/dashboard/customers/components/CustomerStatsStrip.tsx)

### Personalization Settings Page
- Purpose: Allow business owners to customize AI prompts and assistant behavior.
- Integration: Uses AiServiceClient to send updates to the AI service.
- Configuration: Controlled by AiServiceProperties and AiModels.

```mermaid
sequenceDiagram
participant Owner as "Owner"
participant UI as "Personalization Page"
participant API as "AiServiceClient"
participant Model as "AiModels"
Owner->>UI : Modify prompt settings
UI->>API : Save prompt changes
API->>Model : Apply model configuration
Model-->>UI : Acknowledge update
UI-->>Owner : Show success feedback
```

**Diagram sources**
- [personalization/page.tsx](file://web-widget/app/dashboard/personalization/page.tsx)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)
- [AiModels.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiModels.java)
- [AiServiceProperties.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceProperties.java)

**Section sources**
- [personalization/page.tsx](file://web-widget/app/dashboard/personalization/page.tsx)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)
- [AiModels.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiModels.java)
- [AiServiceProperties.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceProperties.java)

### Products Management Interface
- Purpose: Manage product listings, images, and metadata.
- Backend: ProductController delegates to ProductService, which uses ProductRepository.
- Data Flow: CRUD operations synchronized with ingestion listeners and reconciliation jobs.

```mermaid
flowchart TD
Start(["Products Page"]) --> Load["Load Products"]
Load --> List{"Has Products?"}
List --> |Yes| Render["Render Product Grid"]
List --> |No| Empty["Show Empty State"]
Render --> Actions["Add/Edit/Delete"]
Actions --> Sync["Sync with Backend"]
Sync --> Update["Update Local State"]
Update --> Render
Empty --> Actions
```

**Diagram sources**
- [products/page.tsx](file://web-widget/app/dashboard/products/page.tsx)
- [ProductController.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java)
- [ProductService.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductService.java)
- [ProductRepository.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductRepository.java)

**Section sources**
- [products/page.tsx](file://web-widget/app/dashboard/products/page.tsx)
- [ProductController.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java)
- [ProductService.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductService.java)
- [ProductRepository.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductRepository.java)

### Settings Configuration
- Purpose: Centralized configuration for the platform, including rate limits, CORS, JWT, and Redis streams.
- Integration: Loaded from application.yml and consumed by various filters and controllers.

**Section sources**
- [settings/page.tsx](file://web-widget/app/dashboard/settings/page.tsx)
- [application.yml](file://api-gateway/src/main/resources/application.yml)

## Dependency Analysis
- Frontend-to-Backend Coupling
  - Customers page depends on SSE controller and conversation services for real-time updates.
  - Personalization page depends on AI service client and models.
  - Products page depends on product services and repositories.
  - Settings page consumes application configuration.

- External Dependencies
  - WhatsApp webhook integration via EvolutionWebhookController.
  - Real-time streaming via ConversationSseController and Redis streams.
  - AI service integration via AiServiceClient.

```mermaid
graph LR
Chat["Customers Chat UI"] --> SSE["ConversationSseController"]
Chat --> Hist["ConversationHistoryService"]
Chat --> Repo["ConversationRepository"]
Pers["Personalization UI"] --> AiCli["AiServiceClient"]
Pers --> AiProps["AiServiceProperties"]
Pers --> AiModels["AiModels"]
Prod["Products UI"] --> ProdCtrl["ProductController"]
ProdCtrl --> ProdSvc["ProductService"]
ProdSvc --> ProdRepo["ProductRepository"]
Settings["Settings UI"] --> AppCfg["application.yml"]
Chat --> WH["EvolutionWebhookController"]
```

**Diagram sources**
- [customers/page.tsx](file://web-widget/app/dashboard/customers/page.tsx)
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)
- [ConversationHistoryService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationHistoryService.java)
- [ConversationRepository.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationRepository.java)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)
- [AiServiceProperties.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceProperties.java)
- [AiModels.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiModels.java)
- [ProductController.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java)
- [ProductService.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductService.java)
- [ProductRepository.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductRepository.java)
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [application.yml](file://api-gateway/src/main/resources/application.yml)

**Section sources**
- [openapi.yaml](file://docs/openapi.yaml)

## Performance Considerations
- Real-time Updates
  - Use SSE efficiently: keep a single persistent connection and merge incremental updates.
  - Debounce UI re-renders by batching state updates after stream merges.

- Large Conversation Datasets
  - Virtualize conversation lists to avoid rendering thousands of rows.
  - Paginate and lazy-load older conversations; maintain a rolling window of active chats.

- Rendering Optimizations
  - Memoize computed values (e.g., formatted relative times) and derived stats.
  - Use stable keys for list items to minimize re-mounts.

- Network Efficiency
  - Minimize payload sizes by sending only changed fields in stream events.
  - Compress or chunk large payloads when necessary.

- State Management
  - Centralize conversation state in a dedicated hook to avoid prop drilling.
  - Normalize conversation data to enable fast updates and lookups.

[No sources needed since this section provides general guidance]

## Troubleshooting Guide
- Real-time Chat Not Updating
  - Verify SSE endpoint availability and network connectivity.
  - Check stream event merging logic for conflicts or missing keys.

- Conversation Sorting Issues
  - Ensure sortConversations handles edge cases (undefined timestamps).
  - Validate conversationIdKey stability across updates.

- AI Prompt Changes Not Applied
  - Confirm AiServiceClient is reachable and credentials are configured.
  - Review AiServiceProperties for correct model parameters.

- Product Management Failures
  - Inspect ProductController error handling and repository constraints.
  - Validate ingestion reconciliation job logs.

- WhatsApp Webhook Problems
  - Confirm EvolutionWebhookController signature validation and payload parsing.
  - Check webhook credentials and retry policies.

**Section sources**
- [useConversationStream.ts](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts)
- [sortConversations.ts](file://web-widget/app/dashboard/customers/utils/sortConversations.ts)
- [conversationIdKey.ts](file://web-widget/app/dashboard/customers/utils/conversationIdKey.ts)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)
- [AiServiceProperties.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceProperties.java)
- [ProductController.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java)
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)

## Conclusion
The Admin Dashboard provides a comprehensive business owner interface with real-time customer engagement, robust conversation management, AI customization, product administration, and configuration settings. Its architecture balances frontend interactivity with backend reliability, enabling scalable operations and smooth user experiences.

[No sources needed since this section summarizes without analyzing specific files]

## Appendices

### Usage Examples

- Customer Management Workflow
  - Open the Customers page and select a conversation row to view chat history.
  - Use the real-time chat interface to respond to customers; observe live updates via SSE.
  - Add a new customer using the NewCustomerDialog, then manage notes and stats via CustomerNotes and CustomerStatsStrip.

- Conversation Analysis
  - Monitor conversation trends using CustomerStatsStrip metrics.
  - Sort conversations by recency using sortConversations and inspect details via ConversationRow.

- Business Configuration
  - Customize AI prompts in the Personalization page; confirm changes are applied through AiServiceClient.
  - Configure platform-wide settings in the Settings page, ensuring application.yml reflects the intended properties.

[No sources needed since this section provides general guidance]