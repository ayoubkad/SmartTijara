# Customer Management

<cite>
**Referenced Files in This Document**
- [page.tsx](file://web-widget/app/dashboard/customers/page.tsx)
- [types.ts](file://web-widget/app/dashboard/customers/types.ts)
- [useConversationStream.ts](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts)
- [ChatBubble.tsx](file://web-widget/app/dashboard/customers/components/ChatBubble.tsx)
- [ConversationRow.tsx](file://web-widget/app/dashboard/customers/components/ConversationRow.tsx)
- [ContextMenu.tsx](file://web-widget/app/dashboard/customers/components/ContextMenu.tsx)
- [CustomerStatsStrip.tsx](file://web-widget/app/dashboard/customers/components/CustomerStatsStrip.tsx)
- [mergeConversation.ts](file://web-widget/app/dashboard/customers/utils/mergeConversation.ts)
- [sortConversations.ts](file://web-widget/app/dashboard/customers/utils/sortConversations.ts)
- [conversationIdKey.ts](file://web-widget/app/dashboard/customers/utils/conversationIdKey.ts)
- [formatRelativeTime.ts](file://web-widget/app/dashboard/customers/utils/formatRelativeTime.ts)
- [formatTime.ts](file://web-widget/app/dashboard/customers/utils/formatTime.ts)
- [isRtlText.ts](file://web-widget/app/dashboard/customers/utils/isRtlText.ts)
- [truncate.ts](file://web-widget/app/dashboard/customers/utils/truncate.ts)
- [useNow.ts](file://web-widget/app/dashboard/customers/utils/useNow.ts)
- [RelativeTime.tsx](file://web-widget/app/dashboard/customers/components/RelativeTime.tsx)
- [CustomerAvatar.tsx](file://web-widget/app/dashboard/customers/components/CustomerAvatar.tsx)
- [CustomerNotes.tsx](file://web-widget/app/dashboard/customers/components/CustomerNotes.tsx)
- [NewCustomerDialog.tsx](file://web-widget/app/dashboard/customers/components/NewCustomerDialog.tsx)
- [EditCustomerDialog.tsx](file://web-widget/app/dashboard/customers/components/EditCustomerDialog.tsx)
- [ConfirmDeleteDialog.tsx](file://web-widget/app/dashboard/customers/components/ConfirmDeleteDialog.tsx)
- [LoadingState.tsx](file://web-widget/app/dashboard/customers/components/LoadingState.tsx)
- [EmptyState.tsx](file://web-widget/app/dashboard/customers/components/EmptyState.tsx)
- [ConversationHistoryService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationHistoryService.java)
- [ConversationSseBroker.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java)
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)
- [ConversationStreamConstants.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationStreamConstants.java)
- [CustomerController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/CustomerController.java)
- [ConversationService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java)
- [ConversationRepository.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationRepository.java)
- [Conversation.java](file://api-gateway/src/main/java/com/smarttijara/conversation/Conversation.java)
- [MessageProcessingService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java)
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [LiveChatDebouncer.java](file://api-gateway/src/main/java/com/smarttijara/webhook/LiveChatDebouncer.java)
- [WhatsAppRedisStatePublisher.java](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java)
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
This document describes the Customer Management section of the SmartTijara platform, focusing on the comprehensive customer interaction interface. It covers the main customer page layout, conversation list display, filtering and search capabilities, and the real-time conversation streaming pipeline. It also documents key UI components for rendering messages, conversation summaries, context menus, and customer analytics, along with the backend services that power real-time updates and data synchronization.

## Project Structure
The customer management feature spans the frontend Next.js application under web-widget and the backend Spring Boot API gateway. The frontend provides the UI components and real-time streaming hook, while the backend exposes customer and conversation APIs, manages SSE streams, and processes incoming webhook events.

```mermaid
graph TB
subgraph "Frontend (Next.js)"
Page["Customers Page<br/>page.tsx"]
Hooks["Hooks<br/>useConversationStream.ts"]
Utils["Utilities<br/>mergeConversation.ts, sortConversations.ts,<br/>conversationIdKey.ts, formatRelativeTime.ts,<br/>formatTime.ts, isRtlText.ts, truncate.ts, useNow.ts"]
Components["Components<br/>ChatBubble.tsx, ConversationRow.tsx,<br/>ContextMenu.tsx, CustomerStatsStrip.tsx,<br/>RelativeTime.tsx, CustomerAvatar.tsx,<br/>CustomerNotes.tsx, NewCustomerDialog.tsx,<br/>EditCustomerDialog.tsx, ConfirmDeleteDialog.tsx,<br/>LoadingState.tsx, EmptyState.tsx"]
end
subgraph "Backend (Spring Boot)"
API["API Gateway<br/>CustomerController.java, ConversationService.java,<br/>ConversationRepository.java, Conversation.java"]
SSE["SSE Broker & Controller<br/>ConversationSseBroker.java, ConversationSseController.java,<br/>ConversationStreamConstants.java"]
History["Conversation History Service<br/>ConversationHistoryService.java"]
Webhook["Webhook Processing<br/>MessageProcessingService.java,<br/>EvolutionWebhookController.java,<br/>LiveChatDebouncer.java, WhatsAppRedisStatePublisher.java"]
end
Page --> Hooks
Page --> Components
Hooks --> SSE
Components --> API
API --> History
API --> Webhook
SSE --> API
```

**Diagram sources**
- [page.tsx](file://web-widget/app/dashboard/customers/page.tsx)
- [useConversationStream.ts](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts)
- [ChatBubble.tsx](file://web-widget/app/dashboard/customers/components/ChatBubble.tsx)
- [ConversationRow.tsx](file://web-widget/app/dashboard/customers/components/ConversationRow.tsx)
- [ContextMenu.tsx](file://web-widget/app/dashboard/customers/components/ContextMenu.tsx)
- [CustomerStatsStrip.tsx](file://web-widget/app/dashboard/customers/components/CustomerStatsStrip.tsx)
- [mergeConversation.ts](file://web-widget/app/dashboard/customers/utils/mergeConversation.ts)
- [sortConversations.ts](file://web-widget/app/dashboard/customers/utils/sortConversations.ts)
- [conversationIdKey.ts](file://web-widget/app/dashboard/customers/utils/conversationIdKey.ts)
- [formatRelativeTime.ts](file://web-widget/app/dashboard/customers/utils/formatRelativeTime.ts)
- [formatTime.ts](file://web-widget/app/dashboard/customers/utils/formatTime.ts)
- [isRtlText.ts](file://web-widget/app/dashboard/customers/utils/isRtlText.ts)
- [truncate.ts](file://web-widget/app/dashboard/customers/utils/truncate.ts)
- [useNow.ts](file://web-widget/app/dashboard/customers/utils/useNow.ts)
- [CustomerController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/CustomerController.java)
- [ConversationService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java)
- [ConversationRepository.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationRepository.java)
- [Conversation.java](file://api-gateway/src/main/java/com/smarttijara/conversation/Conversation.java)
- [ConversationSseBroker.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java)
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)
- [ConversationStreamConstants.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationStreamConstants.java)
- [ConversationHistoryService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationHistoryService.java)
- [MessageProcessingService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java)
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [LiveChatDebouncer.java](file://api-gateway/src/main/java/com/smarttijara/webhook/LiveChatDebouncer.java)
- [WhatsAppRedisStatePublisher.java](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java)

**Section sources**
- [page.tsx](file://web-widget/app/dashboard/customers/page.tsx)
- [types.ts](file://web-widget/app/dashboard/customers/types.ts)

## Core Components
This section outlines the primary building blocks of the customer interaction interface and their responsibilities.

- Customers Page (layout and state orchestration)
  - Renders the conversation list, filters/search controls, and integrates real-time updates via the useConversationStream hook.
  - Coordinates loading, empty states, and dialog components for customer actions.

- ChatBubble
  - Renders individual messages with appropriate styling and interaction patterns.
  - Handles RTL text detection and truncation for long content.

- ConversationRow
  - Displays conversation summaries with status indicators and quick actions.
  - Supports selection and context menu operations.

- ContextMenu
  - Provides customer-specific operations and bulk actions (e.g., delete, edit, export).
  - Integrates with selection state from the conversation list.

- CustomerStatsStrip
  - Presents customer analytics and engagement metrics for quick insights.

- Real-time Streaming Hook (useConversationStream)
  - Manages WebSocket/SSE connection lifecycle, subscription to conversation events, and data synchronization.
  - Normalizes and merges incoming updates into the local conversation list.

- Utilities
  - mergeConversation: Merges new conversation fragments into existing items.
  - sortConversations: Sorts conversations by last message time and status.
  - conversationIdKey: Generates stable keys for conversation items.
  - formatRelativeTime/formatTime: Human-readable timestamps.
  - isRtlText: Detects right-to-left languages for proper text rendering.
  - truncate/useNow: Truncates long text and provides current time for freshness.

**Section sources**
- [page.tsx](file://web-widget/app/dashboard/customers/page.tsx)
- [ChatBubble.tsx](file://web-widget/app/dashboard/customers/components/ChatBubble.tsx)
- [ConversationRow.tsx](file://web-widget/app/dashboard/customers/components/ConversationRow.tsx)
- [ContextMenu.tsx](file://web-widget/app/dashboard/customers/components/ContextMenu.tsx)
- [CustomerStatsStrip.tsx](file://web-widget/app/dashboard/customers/components/CustomerStatsStrip.tsx)
- [useConversationStream.ts](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts)
- [mergeConversation.ts](file://web-widget/app/dashboard/customers/utils/mergeConversation.ts)
- [sortConversations.ts](file://web-widget/app/dashboard/customers/utils/sortConversations.ts)
- [conversationIdKey.ts](file://web-widget/app/dashboard/customers/utils/conversationIdKey.ts)
- [formatRelativeTime.ts](file://web-widget/app/dashboard/customers/utils/formatRelativeTime.ts)
- [formatTime.ts](file://web-widget/app/dashboard/customers/utils/formatTime.ts)
- [isRtlText.ts](file://web-widget/app/dashboard/customers/utils/isRtlText.ts)
- [truncate.ts](file://web-widget/app/dashboard/customers/utils/truncate.ts)
- [useNow.ts](file://web-widget/app/dashboard/customers/utils/useNow.ts)

## Architecture Overview
The customer management interface combines a React-based frontend with a Spring Boot backend. The frontend subscribes to server-sent events (SSE) or WebSocket channels to receive real-time updates about conversations. Backend services handle customer and conversation queries, maintain SSE subscriptions, and process incoming webhook events from the WhatsApp ecosystem.

```mermaid
sequenceDiagram
participant UI as "Customers Page<br/>page.tsx"
participant Hook as "useConversationStream.ts"
participant SSE as "ConversationSseController.java"
participant Broker as "ConversationSseBroker.java"
participant Service as "ConversationService.java"
participant Repo as "ConversationRepository.java"
participant Model as "Conversation.java"
UI->>Hook : Initialize streaming
Hook->>SSE : Establish SSE connection
SSE->>Broker : Publish conversation events
Broker-->>Hook : Streamed conversation updates
Hook->>Service : Merge and normalize updates
Service->>Repo : Query conversations
Repo-->>Service : Conversation entities
Service-->>Hook : Conversation data
Hook-->>UI : Updated conversation list
```

**Diagram sources**
- [page.tsx](file://web-widget/app/dashboard/customers/page.tsx)
- [useConversationStream.ts](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts)
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)
- [ConversationSseBroker.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java)
- [ConversationService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java)
- [ConversationRepository.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationRepository.java)
- [Conversation.java](file://api-gateway/src/main/java/com/smarttijara/conversation/Conversation.java)

## Detailed Component Analysis

### Customers Page Layout and Interaction Patterns
- Layout composition
  - Hosts the conversation list, filtering/search controls, and action dialogs.
  - Integrates CustomerStatsStrip for analytics and ContextMenu for operations.
- State management
  - Maintains selected conversations, search/filter criteria, and loading states.
  - Delegates real-time updates to useConversationStream hook.
- Dialog components
  - NewCustomerDialog, EditCustomerDialog, and ConfirmDeleteDialog encapsulate CRUD operations with validation and persistence triggers.

**Section sources**
- [page.tsx](file://web-widget/app/dashboard/customers/page.tsx)
- [types.ts](file://web-widget/app/dashboard/customers/types.ts)
- [NewCustomerDialog.tsx](file://web-widget/app/dashboard/customers/components/NewCustomerDialog.tsx)
- [EditCustomerDialog.tsx](file://web-widget/app/dashboard/customers/components/EditCustomerDialog.tsx)
- [ConfirmDeleteDialog.tsx](file://web-widget/app/dashboard/customers/components/ConfirmDeleteDialog.tsx)

### ChatBubble Component
- Purpose
  - Render a single message with appropriate styling and interaction affordances.
- Rendering logic
  - Applies RTL-aware text direction and truncates long messages for readability.
  - Uses RelativeTime for dynamic timestamp updates.
- Interaction patterns
  - Supports hover actions and selection states within a conversation context.

```mermaid
classDiagram
class ChatBubble {
+render()
-isRTL(text)
-truncate(text, limit)
+RelativeTime
}
class RelativeTime {
+value
+update()
}
ChatBubble --> RelativeTime : "uses"
```

**Diagram sources**
- [ChatBubble.tsx](file://web-widget/app/dashboard/customers/components/ChatBubble.tsx)
- [RelativeTime.tsx](file://web-widget/app/dashboard/customers/components/RelativeTime.tsx)
- [isRtlText.ts](file://web-widget/app/dashboard/customers/utils/isRtlText.ts)
- [truncate.ts](file://web-widget/app/dashboard/customers/utils/truncate.ts)
- [useNow.ts](file://web-widget/app/dashboard/customers/utils/useNow.ts)

**Section sources**
- [ChatBubble.tsx](file://web-widget/app/dashboard/customers/components/ChatBubble.tsx)
- [RelativeTime.tsx](file://web-widget/app/dashboard/customers/components/RelativeTime.tsx)
- [isRtlText.ts](file://web-widget/app/dashboard/customers/utils/isRtlText.ts)
- [truncate.ts](file://web-widget/app/dashboard/customers/utils/truncate.ts)
- [useNow.ts](file://web-widget/app/dashboard/customers/utils/useNow.ts)

### ConversationRow Component
- Purpose
  - Display a concise summary of a conversation including status, last message preview, and quick actions.
- Rendering logic
  - Uses CustomerAvatar for customer identity and RelativeTime for freshness.
  - Highlights unread or recent activity based on status.
- Interactions
  - Supports selection, context menu invocation, and navigation to the conversation detail.

```mermaid
classDiagram
class ConversationRow {
+render()
+CustomerAvatar
+RelativeTime
+ContextMenu
}
class CustomerAvatar
class RelativeTime
class ContextMenu
ConversationRow --> CustomerAvatar : "uses"
ConversationRow --> RelativeTime : "uses"
ConversationRow --> ContextMenu : "invokes"
```

**Diagram sources**
- [ConversationRow.tsx](file://web-widget/app/dashboard/customers/components/ConversationRow.tsx)
- [CustomerAvatar.tsx](file://web-widget/app/dashboard/customers/components/CustomerAvatar.tsx)
- [RelativeTime.tsx](file://web-widget/app/dashboard/customers/components/RelativeTime.tsx)
- [ContextMenu.tsx](file://web-widget/app/dashboard/customers/components/ContextMenu.tsx)

**Section sources**
- [ConversationRow.tsx](file://web-widget/app/dashboard/customers/components/ConversationRow.tsx)
- [CustomerAvatar.tsx](file://web-widget/app/dashboard/customers/components/CustomerAvatar.tsx)
- [RelativeTime.tsx](file://web-widget/app/dashboard/customers/components/RelativeTime.tsx)
- [ContextMenu.tsx](file://web-widget/app/dashboard/customers/components/ContextMenu.tsx)

### ContextMenu Component
- Purpose
  - Provide customer-specific operations and bulk actions from the conversation list.
- Operations
  - Supports actions like delete, edit, export, and mark as read/unread.
  - Integrates with selection state to enable bulk operations.
- UX patterns
  - Appears near the selected row and closes on outside click or action execution.

```mermaid
flowchart TD
Start(["Open ContextMenu"]) --> Select["Select Conversation Row"]
Select --> Actions{"Available Actions"}
Actions --> |Single| SingleAction["Execute Single Action"]
Actions --> |Multiple| BulkAction["Execute Bulk Action"]
SingleAction --> Close(["Close Menu"])
BulkAction --> Close
```

**Diagram sources**
- [ContextMenu.tsx](file://web-widget/app/dashboard/customers/components/ContextMenu.tsx)

**Section sources**
- [ContextMenu.tsx](file://web-widget/app/dashboard/customers/components/ContextMenu.tsx)

### CustomerStatsStrip
- Purpose
  - Present customer analytics and engagement metrics at a glance.
- Metrics
  - Includes counts, response times, sentiment indicators, and activity trends.
- Presentation
  - Responsive layout with icons and color-coded statuses for quick scanning.

**Section sources**
- [CustomerStatsStrip.tsx](file://web-widget/app/dashboard/customers/components/CustomerStatsStrip.tsx)

### Real-time Conversation Streaming (useConversationStream)
- Responsibilities
  - Establish and manage SSE/WebSocket connections to the backend.
  - Subscribe to conversation events and synchronize updates locally.
  - Merge new data with existing conversation items and re-sort lists.
- Data flow
  - Receives streamed events, normalizes them, and applies merge/sort utilities.
  - Emits updated conversation arrays to the UI for rendering.

```mermaid
sequenceDiagram
participant Hook as "useConversationStream.ts"
participant Broker as "ConversationSseBroker.java"
participant Controller as "ConversationSseController.java"
participant Service as "ConversationService.java"
participant UtilMerge as "mergeConversation.ts"
participant UtilSort as "sortConversations.ts"
Hook->>Controller : Connect to SSE endpoint
Controller-->>Hook : Stream events
Hook->>UtilMerge : Merge incoming updates
UtilMerge-->>Hook : Merged items
Hook->>UtilSort : Sort by last message time
UtilSort-->>Hook : Sorted list
Hook-->>UI : Updated conversations
```

**Diagram sources**
- [useConversationStream.ts](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts)
- [ConversationSseBroker.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java)
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)
- [mergeConversation.ts](file://web-widget/app/dashboard/customers/utils/mergeConversation.ts)
- [sortConversations.ts](file://web-widget/app/dashboard/customers/utils/sortConversations.ts)

**Section sources**
- [useConversationStream.ts](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts)
- [ConversationSseBroker.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java)
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)
- [mergeConversation.ts](file://web-widget/app/dashboard/customers/utils/mergeConversation.ts)
- [sortConversations.ts](file://web-widget/app/dashboard/customers/utils/sortConversations.ts)

### Conversation Merging and Sorting Utilities
- mergeConversation
  - Merges partial conversation updates into existing items without duplicating entries.
  - Ensures last message and status are accurately reflected after updates.
- sortConversations
  - Sorts conversations by last message timestamp (descending) and status priority.
  - Improves perceived responsiveness by keeping recent items at the top.
- Additional helpers
  - conversationIdKey: Stable keys for efficient React reconciliation.
  - formatRelativeTime/formatTime: Consistent human-readable timestamps.
  - isRtlText: Proper text direction handling for international locales.
  - truncate: Prevents long previews from breaking layouts.
  - useNow: Supplies current time for freshness calculations.

```mermaid
flowchart TD
Start(["Incoming Conversation Update"]) --> Normalize["Normalize Payload"]
Normalize --> FindExisting["Find Existing Item by ID"]
FindExisting --> Merge["mergeConversation"]
Merge --> Sort["sortConversations"]
Sort --> Apply["Apply to UI List"]
Apply --> End(["Render Updated List"])
```

**Diagram sources**
- [mergeConversation.ts](file://web-widget/app/dashboard/customers/utils/mergeConversation.ts)
- [sortConversations.ts](file://web-widget/app/dashboard/customers/utils/sortConversations.ts)
- [conversationIdKey.ts](file://web-widget/app/dashboard/customers/utils/conversationIdKey.ts)
- [formatRelativeTime.ts](file://web-widget/app/dashboard/customers/utils/formatRelativeTime.ts)
- [formatTime.ts](file://web-widget/app/dashboard/customers/utils/formatTime.ts)
- [isRtlText.ts](file://web-widget/app/dashboard/customers/utils/isRtlText.ts)
- [truncate.ts](file://web-widget/app/dashboard/customers/utils/truncate.ts)
- [useNow.ts](file://web-widget/app/dashboard/customers/utils/useNow.ts)

**Section sources**
- [mergeConversation.ts](file://web-widget/app/dashboard/customers/utils/mergeConversation.ts)
- [sortConversations.ts](file://web-widget/app/dashboard/customers/utils/sortConversations.ts)
- [conversationIdKey.ts](file://web-widget/app/dashboard/customers/utils/conversationIdKey.ts)
- [formatRelativeTime.ts](file://web-widget/app/dashboard/customers/utils/formatRelativeTime.ts)
- [formatTime.ts](file://web-widget/app/dashboard/customers/utils/formatTime.ts)
- [isRtlText.ts](file://web-widget/app/dashboard/customers/utils/isRtlText.ts)
- [truncate.ts](file://web-widget/app/dashboard/customers/utils/truncate.ts)
- [useNow.ts](file://web-widget/app/dashboard/customers/utils/useNow.ts)

### Backend Services Supporting Customer Management
- CustomerController
  - Exposes endpoints for customer-related operations and conversation retrieval.
- ConversationService
  - Orchestrates conversation queries, merges results, and coordinates with repositories.
- ConversationRepository
  - Persists and retrieves conversation entities with indexing for performance.
- ConversationSseBroker/Controller
  - Publishes and manages server-sent event streams for real-time updates.
- ConversationHistoryService
  - Maintains historical conversation records and supports analytics.
- MessageProcessingService and Webhook Controllers
  - Process incoming WhatsApp events, debounce rapid updates, and publish state changes.

```mermaid
graph LR
Controller["CustomerController.java"] --> Service["ConversationService.java"]
Service --> Repo["ConversationRepository.java"]
Service --> History["ConversationHistoryService.java"]
Controller --> SSECtrl["ConversationSseController.java"]
SSECtrl --> SseBroker["ConversationSseBroker.java"]
Webhook["EvolutionWebhookController.java"] --> MsgProc["MessageProcessingService.java"]
MsgProc --> Debouncer["LiveChatDebouncer.java"]
MsgProc --> RedisPub["WhatsAppRedisStatePublisher.java"]
```

**Diagram sources**
- [CustomerController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/CustomerController.java)
- [ConversationService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java)
- [ConversationRepository.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationRepository.java)
- [ConversationHistoryService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationHistoryService.java)
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)
- [ConversationSseBroker.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java)
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [MessageProcessingService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java)
- [LiveChatDebouncer.java](file://api-gateway/src/main/java/com/smarttijara/webhook/LiveChatDebouncer.java)
- [WhatsAppRedisStatePublisher.java](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java)

**Section sources**
- [CustomerController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/CustomerController.java)
- [ConversationService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java)
- [ConversationRepository.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationRepository.java)
- [ConversationHistoryService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationHistoryService.java)
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)
- [ConversationSseBroker.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java)
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [MessageProcessingService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java)
- [LiveChatDebouncer.java](file://api-gateway/src/main/java/com/smarttijara/webhook/LiveChatDebouncer.java)
- [WhatsAppRedisStatePublisher.java](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java)

## Dependency Analysis
The customer management feature exhibits strong separation of concerns between frontend and backend. The frontend depends on the backend for data and real-time updates, while the backend depends on repositories, services, and webhook processors to maintain data consistency and freshness.

```mermaid
graph TB
UI["Customers Page<br/>page.tsx"] --> Hook["useConversationStream.ts"]
Hook --> SSE["ConversationSseController.java"]
SSE --> Broker["ConversationSseBroker.java"]
UI --> Components["UI Components<br/>ChatBubble.tsx, ConversationRow.tsx, ContextMenu.tsx, CustomerStatsStrip.tsx"]
Components --> Utils["Utilities<br/>mergeConversation.ts, sortConversations.ts, formatRelativeTime.ts, truncate.ts"]
UI --> API["CustomerController.java"]
API --> Service["ConversationService.java"]
Service --> Repo["ConversationRepository.java"]
API --> History["ConversationHistoryService.java"]
API --> Webhook["MessageProcessingService.java"]
```

**Diagram sources**
- [page.tsx](file://web-widget/app/dashboard/customers/page.tsx)
- [useConversationStream.ts](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts)
- [ChatBubble.tsx](file://web-widget/app/dashboard/customers/components/ChatBubble.tsx)
- [ConversationRow.tsx](file://web-widget/app/dashboard/customers/components/ConversationRow.tsx)
- [ContextMenu.tsx](file://web-widget/app/dashboard/customers/components/ContextMenu.tsx)
- [CustomerStatsStrip.tsx](file://web-widget/app/dashboard/customers/components/CustomerStatsStrip.tsx)
- [mergeConversation.ts](file://web-widget/app/dashboard/customers/utils/mergeConversation.ts)
- [sortConversations.ts](file://web-widget/app/dashboard/customers/utils/sortConversations.ts)
- [formatRelativeTime.ts](file://web-widget/app/dashboard/customers/utils/formatRelativeTime.ts)
- [truncate.ts](file://web-widget/app/dashboard/customers/utils/truncate.ts)
- [CustomerController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/CustomerController.java)
- [ConversationService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java)
- [ConversationRepository.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationRepository.java)
- [ConversationHistoryService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationHistoryService.java)
- [MessageProcessingService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java)

**Section sources**
- [page.tsx](file://web-widget/app/dashboard/customers/page.tsx)
- [useConversationStream.ts](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts)
- [CustomerController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/CustomerController.java)
- [ConversationService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java)
- [ConversationRepository.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationRepository.java)
- [ConversationHistoryService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationHistoryService.java)
- [MessageProcessingService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java)

## Performance Considerations
- Efficient rendering
  - Use conversationIdKey for stable keys to minimize re-renders.
  - Truncate long previews and apply isRtlText to avoid layout thrashing.
- Real-time updates
  - Debounce rapid updates with LiveChatDebouncer to reduce redundant renders.
  - Merge and sort updates in batches to keep UI responsive.
- Data access
  - Leverage ConversationRepository indexing and ConversationService caching for fast lookups.
- Streaming
  - Close SSE connections when inactive and reconnect gracefully to preserve bandwidth.

## Troubleshooting Guide
- Real-time updates not appearing
  - Verify SSE connection is established and ConversationSseBroker is publishing events.
  - Check useConversationStream hook logs for errors and confirm merge/sort utilities are applied.
- Conversation list not updating
  - Ensure ConversationService is returning updated data and ConversationRepository queries are correct.
  - Confirm webhook processing via MessageProcessingService and EvolutionWebhookController.
- UI rendering issues
  - Validate ChatBubble and ConversationRow props and ensure RelativeTime updates correctly.
  - Check ContextMenu positioning and selection state propagation.

**Section sources**
- [useConversationStream.ts](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts)
- [ConversationSseBroker.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseBroker.java)
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)
- [ConversationService.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java)
- [ConversationRepository.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationRepository.java)
- [MessageProcessingService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java)
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)

## Conclusion
The Customer Management section provides a robust, real-time interface for managing customer conversations. Its architecture cleanly separates frontend UI components and real-time streaming from backend services, repositories, and webhook processors. The combination of efficient merging and sorting utilities, RTL-aware rendering, and SSE-driven updates ensures a responsive and scalable customer interaction experience.

## Appendices
- Example workflows
  - Viewing conversations: Load page → establish SSE → render list → apply merge/sort → display summaries.
  - Real-time chat: Receive webhook → process message → publish SSE → merge/update list → notify user.
  - Managing conversations: Select rows → open ContextMenu → choose action → confirm dialog → persist changes.