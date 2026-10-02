# Customer Widget

<cite>
**Referenced Files in This Document**
- [WhatsAppConnexionCard.tsx](file://web-widget/components/WhatsAppConnexionCard.tsx)
- [useWhatsAppStatus.ts](file://web-widget/hooks/useWhatsAppStatus.ts)
- [useWhatsAppEventStream.ts](file://web-widget/hooks/useWhatsAppEventStream.ts)
- [whatsappConnectivity.ts](file://web-widget/lib/whatsappConnectivity.ts)
- [api.ts](file://web-widget/lib/api.ts)
- [page.tsx](file://web-widget/app/dashboard/customers/page.tsx)
- [ConversationRow.tsx](file://web-widget/app/dashboard/customers/components/ConversationRow.tsx)
- [ChatHeader.tsx](file://web-widget/app/dashboard/customers/components/ChatHeader.tsx)
- [MessageProcessingService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java)
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)
- [EvolutionApiService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionApiService.java)
- [LiveChatDebouncer.java](file://api-gateway/src/main/java/com/smarttijara/webhook/LiveChatDebouncer.java)
- [WhatsAppRedisStatePublisher.java](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java)
- [package.json](file://web-widget/package.json)
- [next.config.ts](file://web-widget/next.config.ts)
- [tailwind.config.ts](file://web-widget/tailwind.config.ts)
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
This document describes the Customer Widget focused on the visitor-facing chat interface and the associated WhatsApp connectivity monitoring. It explains the widget architecture (standalone and iframe integration), the customer interaction flow, the WhatsApp connectivity card with real-time status and connection indicators, and the event streaming implementation for real-time message updates and status changes. It also covers integration patterns for embedding the widget in external websites, cross-origin communication, WebSocket/SSE connections, message queuing, offline handling, responsive design, performance optimization for low-bandwidth connections, accessibility compliance, and the relationship with the admin dashboard and backend API integration.

## Project Structure
The Customer Widget resides in the Next.js application under web-widget. Key areas include:
- Components: UI elements such as the WhatsApp connectivity card
- Hooks: Data fetching and real-time updates for WhatsApp status and events
- Lib: API utilities and WhatsApp connectivity helpers
- Dashboard pages: Admin-facing customer and conversation management
- Backend gateway: Java-based API gateway handling webhooks, SSE, and WhatsApp state

```mermaid
graph TB
subgraph "Frontend - web-widget"
WC["WhatsAppConnexionCard.tsx"]
UWS["useWhatsAppStatus.ts"]
UWES["useWhatsAppEventStream.ts"]
WCC["whatsappConnectivity.ts"]
API["api.ts"]
DASH["Dashboard Pages<br/>Customers, Conversations"]
end
subgraph "Backend - api-gateway"
SSE["ConversationSseController.java"]
WH["EvolutionWebhookController.java"]
MPS["MessageProcessingService.java"]
EAS["EvolutionApiService.java"]
LBD["LiveChatDebouncer.java"]
WSP["WhatsAppRedisStatePublisher.java"]
end
WC --> UWS
UWS --> API
UWS --> UWES
UWES --> SSE
API --> SSE
DASH --> API
WH --> MPS
MPS --> WSP
WSP --> SSE
EAS --> WH
```

**Diagram sources**
- [WhatsAppConnexionCard.tsx:1-119](file://web-widget/components/WhatsAppConnexionCard.tsx#L1-L119)
- [useWhatsAppStatus.ts:1-96](file://web-widget/hooks/useWhatsAppStatus.ts#L1-L96)
- [useWhatsAppEventStream.ts:1-41](file://web-widget/hooks/useWhatsAppEventStream.ts#L1-L41)
- [whatsappConnectivity.ts:1-50](file://web-widget/lib/whatsappConnectivity.ts#L1-L50)
- [api.ts:1-377](file://web-widget/lib/api.ts#L1-L377)
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [MessageProcessingService.java:330-368](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L330-L368)
- [EvolutionApiService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionApiService.java)
- [LiveChatDebouncer.java](file://api-gateway/src/main/java/com/smarttijara/webhook/LiveChatDebouncer.java)
- [WhatsAppRedisStatePublisher.java](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java)

**Section sources**
- [WhatsAppConnexionCard.tsx:1-119](file://web-widget/components/WhatsAppConnexionCard.tsx#L1-L119)
- [useWhatsAppStatus.ts:1-96](file://web-widget/hooks/useWhatsAppStatus.ts#L1-L96)
- [useWhatsAppEventStream.ts:1-41](file://web-widget/hooks/useWhatsAppEventStream.ts#L1-L41)
- [whatsappConnectivity.ts:1-50](file://web-widget/lib/whatsappConnectivity.ts#L1-L50)
- [api.ts:1-377](file://web-widget/lib/api.ts#L1-L377)

## Core Components
- WhatsApp Connectivity Card: Displays real-time connection status, QR code generation, and actionable guidance for reconnection.
- WhatsApp Status Hook: Fetches and normalizes WhatsApp status, manages polling intervals, and stale QR handling.
- WhatsApp Event Stream Hook: Subscribes to server-sent events (SSE) to receive live state changes and invalidate related queries.
- API Utilities: Centralized Axios instance with CSRF protection, bearer token injection, and typed endpoints for conversations and customers.
- Dashboard Integration: Admin pages for managing customers and conversations, integrating with the same backend APIs.

**Section sources**
- [WhatsAppConnexionCard.tsx:32-118](file://web-widget/components/WhatsAppConnexionCard.tsx#L32-L118)
- [useWhatsAppStatus.ts:56-95](file://web-widget/hooks/useWhatsAppStatus.ts#L56-L95)
- [useWhatsAppEventStream.ts:12-39](file://web-widget/hooks/useWhatsAppEventStream.ts#L12-L39)
- [api.ts:214-281](file://web-widget/lib/api.ts#L214-L281)

## Architecture Overview
The widget architecture supports two primary deployment modes:
- Standalone: Runs within the Next.js app, using local state and SSE for real-time updates.
- Iframe Integration: Embeds the widget in external websites via an iframe. Cross-origin communication is handled by the backend APIs and SSE endpoints configured for CORS.

```mermaid
sequenceDiagram
participant Visitor as "Visitor Browser"
participant Widget as "Next.js App"
participant Hook as "useWhatsAppStatus"
participant SSE as "useWhatsAppEventStream"
participant API as "API Gateway"
participant Backend as "WhatsApp Services"
Visitor->>Widget : Load widget page
Widget->>Hook : Initialize WhatsApp status query
Hook->>API : GET /api/v1/settings/whatsapp-status?merchant_id=...
API-->>Hook : {whatsapp_connected, qrcode, state, stale}
Widget->>SSE : Subscribe to /api/v1/settings/whatsapp-events
Backend-->>SSE : Push state-change/ready events
SSE->>Hook : Invalidate queries
Hook->>API : Refetch status
API-->>Hook : Updated status
Hook-->>Widget : Render connectivity card
```

**Diagram sources**
- [useWhatsAppStatus.ts:35-54](file://web-widget/hooks/useWhatsAppStatus.ts#L35-L54)
- [useWhatsAppEventStream.ts:16-39](file://web-widget/hooks/useWhatsAppEventStream.ts#L16-L39)
- [api.ts:35-41](file://web-widget/lib/api.ts#L35-L41)

## Detailed Component Analysis

### WhatsApp Connectivity Card
The card renders different states based on WhatsApp connectivity:
- Connected: Green operational banner with success messaging.
- Disconnected/Awaiting Scan: Red card with QR code display or skeleton, guidance text, and action prompts.
- Stale QR: Indicates QR expiration and regeneration steps.

```mermaid
flowchart TD
Start(["Render WhatsAppConnexionCard"]) --> CheckLoading{"isLoading?"}
CheckLoading --> |Yes| ShowSkeleton["Show loading skeleton"]
CheckLoading --> |No| CheckConnected{"whatsappConnected?"}
CheckConnected --> |Yes| ShowSuccess["Show green success card"]
CheckConnected --> |No| CheckQR{"has whatsappQrcode?"}
CheckQR --> |Yes| ShowQR["Display QR image"]
CheckQR --> |No| CheckStale{"qrStale?"}
CheckStale --> |Yes| ShowRegen["Show stale QR message"]
CheckStale --> |No| ShowGen["Show generating QR message"]
ShowSuccess --> End(["Done"])
ShowQR --> End
ShowRegen --> End
ShowGen --> End
ShowSkeleton --> End
```

**Diagram sources**
- [WhatsAppConnexionCard.tsx:32-118](file://web-widget/components/WhatsAppConnexionCard.tsx#L32-L118)
- [whatsappConnectivity.ts:26-49](file://web-widget/lib/whatsappConnectivity.ts#L26-L49)

**Section sources**
- [WhatsAppConnexionCard.tsx:32-118](file://web-widget/components/WhatsAppConnexionCard.tsx#L32-L118)
- [whatsappConnectivity.ts:14-49](file://web-widget/lib/whatsappConnectivity.ts#L14-L49)

### WhatsApp Status Hook
Responsibilities:
- Fetches status from the backend with merchant ID parameter.
- Normalizes response fields into a stable shape.
- Implements adaptive polling: shorter intervals when disconnected, longer when connected.
- Preserves last QR during polling gaps to avoid flicker.

```mermaid
sequenceDiagram
participant Hook as "useWhatsAppStatus"
participant API as "api.ts"
participant Query as "React Query"
participant SSE as "useWhatsAppEventStream"
Hook->>Query : useQuery(['settings','whatsapp-status',sellerId])
Query->>API : GET /api/v1/settings/whatsapp-status
API-->>Query : {connected,qrcode,state,revision,stale}
Query-->>Hook : WhatsAppStatus
Hook->>SSE : Subscribe to events
SSE-->>Hook : Invalidate queries on state-change/ready
Query->>API : Refetch with adaptive interval
```

**Diagram sources**
- [useWhatsAppStatus.ts:56-95](file://web-widget/hooks/useWhatsAppStatus.ts#L56-L95)
- [useWhatsAppEventStream.ts:12-39](file://web-widget/hooks/useWhatsAppEventStream.ts#L12-L39)
- [api.ts:35-54](file://web-widget/lib/api.ts#L35-L54)

**Section sources**
- [useWhatsAppStatus.ts:35-95](file://web-widget/hooks/useWhatsAppStatus.ts#L35-L95)

### WhatsApp Event Stream Hook
Implements server-sent events (SSE) to subscribe to WhatsApp state changes:
- Subscribes to /api/v1/settings/whatsapp-events with merchant_id query parameter.
- Listens for state-change and ready events to invalidate related queries.
- Handles errors by closing the connection gracefully.

```mermaid
sequenceDiagram
participant Hook as "useWhatsAppEventStream"
participant SSE as "EventSource"
participant QC as "React QueryClient"
Hook->>Hook : Get sellerId from authStorage
Hook->>SSE : new EventSource(url)
SSE-->>Hook : state-change event
Hook->>QC : invalidateQueries(['settings','whatsapp-status',...])
SSE-->>Hook : ready event
Hook->>QC : invalidateQueries(['dashboard','overview',...])
Hook->>SSE : cleanup on unmount
```

**Diagram sources**
- [useWhatsAppEventStream.ts:12-39](file://web-widget/hooks/useWhatsAppEventStream.ts#L12-L39)

**Section sources**
- [useWhatsAppEventStream.ts:12-39](file://web-widget/hooks/useWhatsAppEventStream.ts#L12-L39)

### API Utilities and Authentication
The API module centralizes:
- Axios instance with base URL, credentials, and XSRF handling.
- Token injection for protected routes.
- Typed endpoints for conversations and customers.
- Conversation stream URL builder with access token support.

```mermaid
classDiagram
class ApiModule {
+get(url, options)
+post(url, payload, options)
+conversationStreamUrl()
+extractErrorMessage(err, fallback)
}
class AuthStorage {
+getSellerId()
+getSellerId()
+setSession(token, sellerId, name)
+clearSession()
}
ApiModule --> AuthStorage : "reads tokens"
```

**Diagram sources**
- [api.ts:214-281](file://web-widget/lib/api.ts#L214-L281)
- [api.ts:58-78](file://web-widget/lib/api.ts#L58-L78)

**Section sources**
- [api.ts:214-281](file://web-widget/lib/api.ts#L214-L281)
- [api.ts:58-78](file://web-widget/lib/api.ts#L58-L78)

### Admin Dashboard Integration
The dashboard pages consume the same API surface:
- Customer listing and conversation management.
- Conversation rows and headers integrate with status metadata and actions.
- Backend SSE controllers expose real-time streams consumed by the frontend.

```mermaid
graph LR
Dash["Dashboard Customers Page"] --> API["api.ts endpoints"]
API --> Conv["Conversations API"]
API --> Cust["Customers API"]
Conv --> SSE["ConversationSseController.java"]
```

**Diagram sources**
- [page.tsx:520-549](file://web-widget/app/dashboard/customers/page.tsx#L520-L549)
- [ConversationRow.tsx:1-33](file://web-widget/app/dashboard/customers/components/ConversationRow.tsx#L1-L33)
- [ChatHeader.tsx:39-84](file://web-widget/app/dashboard/customers/components/ChatHeader.tsx#L39-L84)
- [api.ts:285-358](file://web-widget/lib/api.ts#L285-L358)

**Section sources**
- [page.tsx:520-549](file://web-widget/app/dashboard/customers/page.tsx#L520-L549)
- [ConversationRow.tsx:1-33](file://web-widget/app/dashboard/customers/components/ConversationRow.tsx#L1-L33)
- [ChatHeader.tsx:39-84](file://web-widget/app/dashboard/customers/components/ChatHeader.tsx#L39-L84)
- [api.ts:285-358](file://web-widget/lib/api.ts#L285-L358)

## Dependency Analysis
Frontend dependencies relevant to the widget:
- Next.js runtime and React Query for caching and refetching.
- Axios for HTTP requests with interceptors.
- Tailwind CSS for responsive styling.

Backend dependencies:
- Spring Boot gateway exposing SSE and webhook endpoints.
- Evolution API service for WhatsApp provisioning and state.
- Redis-backed pub/sub for bridging state changes to SSE.

```mermaid
graph TB
subgraph "Frontend"
N["Next.js"]
RQ["React Query"]
AX["Axios"]
TW["Tailwind CSS"]
end
subgraph "Backend"
SB["Spring Boot"]
SSE["SSE Controllers"]
WH["Webhook Handlers"]
EV["Evolution API Service"]
RD["Redis Pub/Sub"]
end
N --> AX
AX --> SB
SB --> SSE
SB --> WH
WH --> EV
WH --> RD
RD --> SSE
```

**Diagram sources**
- [package.json](file://web-widget/package.json)
- [next.config.ts](file://web-widget/next.config.ts)
- [tailwind.config.ts](file://web-widget/tailwind.config.ts)
- [ConversationSseController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationSseController.java)
- [EvolutionWebhookController.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java)
- [EvolutionApiService.java](file://api-gateway/src/main/java/com/smarttijara/webhook/EvolutionApiService.java)
- [WhatsAppRedisStatePublisher.java](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java)

**Section sources**
- [package.json](file://web-widget/package.json)
- [next.config.ts](file://web-widget/next.config.ts)
- [tailwind.config.ts](file://web-widget/tailwind.config.ts)

## Performance Considerations
- Adaptive polling: Shorter intervals when disconnected, longer when connected, reducing unnecessary load.
- Stale-while-revalidate for QR images: Keeps the last QR visible during polling gaps to prevent UI flicker.
- SSE-based event streaming: Efficient real-time updates without constant polling.
- Low-bandwidth optimization: Use minimal image assets, lazy-load non-critical components, and throttle frequent UI updates.
- Caching: React Query caches responses and invalidates on events to minimize redundant network calls.

**Section sources**
- [useWhatsAppStatus.ts:32-73](file://web-widget/hooks/useWhatsAppStatus.ts#L32-L73)
- [whatsappConnectivity.ts:18-24](file://web-widget/lib/whatsappConnectivity.ts#L18-L24)
- [useWhatsAppEventStream.ts:12-39](file://web-widget/hooks/useWhatsAppEventStream.ts#L12-L39)

## Troubleshooting Guide
Common issues and resolutions:
- QR code does not appear:
  - Verify merchant_id is present and valid.
  - Check SSE subscription for state-change/ready events.
  - Confirm backend webhook processing and Redis state publishing.
- Frequent reconnection prompts:
  - Inspect disconnection detection logic in webhook processing.
  - Review state transitions and ensure proper CLOSE/CLOSED/refused handling.
- Offline handling:
  - The widget relies on SSE and HTTP polling; offline behavior is managed by browser defaults and React Query retry/backoff.
  - Consider adding explicit offline detection and retry strategies if needed.

**Section sources**
- [useWhatsAppEventStream.ts:12-39](file://web-widget/hooks/useWhatsAppEventStream.ts#L12-L39)
- [MessageProcessingService.java:330-368](file://api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java#L330-L368)

## Conclusion
The Customer Widget provides a robust, real-time interface for monitoring and interacting with WhatsApp connectivity. Its architecture leverages React Query for efficient data fetching, SSE for live updates, and a clear separation of concerns between UI, hooks, and API utilities. Integration with the admin dashboard ensures a unified experience across customer-facing and operator-facing surfaces. The design accounts for responsive layouts, performance, and accessibility while maintaining strong backend integration through the API gateway.

## Appendices

### Deployment Modes and Embedding
- Standalone mode: Run the Next.js app locally or in-hosted environments.
- Iframe integration: Host the widget on a subdomain and embed via iframe in external sites. Ensure CORS policies permit cross-origin requests to the backend APIs and SSE endpoints.

**Section sources**
- [api.ts:214-225](file://web-widget/lib/api.ts#L214-L225)

### Customization Options
- Theming: Adjust Tailwind classes and color tokens to match brand guidelines.
- Messaging: Localize status messages and guidance text for multilingual support.
- Layout: Modify card layouts and responsive breakpoints for various screen sizes.

**Section sources**
- [tailwind.config.ts](file://web-widget/tailwind.config.ts)
- [WhatsAppConnexionCard.tsx:32-118](file://web-widget/components/WhatsAppConnexionCard.tsx#L32-L118)

### Accessibility Compliance
- Semantic HTML and ARIA roles: Ensure buttons, cards, and status indicators are properly labeled.
- Keyboard navigation: Provide focus management and keyboard shortcuts for actions.
- Screen reader support: Announce dynamic status changes and actionable prompts.

[No sources needed since this section provides general guidance]