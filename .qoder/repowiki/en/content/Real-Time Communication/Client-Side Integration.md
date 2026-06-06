# Client-Side Integration

<cite>
**Referenced Files in This Document**
- [useWhatsAppEventStream.ts](file://web-widget/hooks/useWhatsAppEventStream.ts)
- [useDashboardOverview.ts](file://web-widget/hooks/useDashboardOverview.ts)
- [useWhatsAppStatus.ts](file://web-widget/hooks/useWhatsAppStatus.ts)
- [api.ts](file://web-widget/lib/api.ts)
- [whatsappConnectivity.ts](file://web-widget/lib/whatsappConnectivity.ts)
- [useConversationStream.ts](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts)
- [page.tsx](file://web-widget/app/dashboard/customers/page.tsx)
- [types.ts](file://web-widget/app/dashboard/customers/types.ts)
- [providers.tsx](file://web-widget/app/providers.tsx)
- [layout.tsx](file://web-widget/app/dashboard/layout.tsx)
- [next.config.ts](file://web-widget/next.config.ts)
- [package.json](file://web-widget/package.json)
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
This document explains client-side real-time integration patterns implemented in the JavaScript/TypeScript frontend of the SmartTijara web widget. It focuses on event stream hooks, WebSocket/SSE client connection handling, event parsing, state management, authentication token handling, retry logic, error recovery, event filtering, message deduplication, and performance optimizations. It also covers real-time data binding, UI updates, user experience patterns, browser compatibility, connection limits, and graceful degradation strategies for unreliable networks.

## Project Structure
The real-time integration is primarily implemented in the Next.js application under the web-widget directory. Key areas include:
- Hooks for real-time streams and status: useWhatsAppEventStream.ts, useDashboardOverview.ts, useWhatsAppStatus.ts
- API utilities and connectivity helpers: api.ts, whatsappConnectivity.ts
- Dashboard customer conversation stream: useConversationStream.ts
- UI pages and providers: page.tsx, layout.tsx, providers.tsx
- Build and runtime configuration: next.config.ts, package.json

```mermaid
graph TB
subgraph "Frontend Real-Time Layer"
Hooks["Hooks<br/>useWhatsAppEventStream.ts<br/>useDashboardOverview.ts<br/>useWhatsAppStatus.ts"]
Lib["Libraries<br/>api.ts<br/>whatsappConnectivity.ts"]
Dashboard["Dashboard<br/>useConversationStream.ts<br/>page.tsx<br/>types.ts"]
Providers["Providers<br/>providers.tsx"]
end
subgraph "Backend Services"
Gateway["API Gateway"]
SSE["SSE Broker"]
WS["WebSocket Endpoint"]
end
Hooks --> Lib
Dashboard --> Hooks
Dashboard --> Providers
Lib --> Gateway
Gateway --> SSE
Gateway --> WS
```

**Diagram sources**
- [useWhatsAppEventStream.ts](file://web-widget/hooks/useWhatsAppEventStream.ts)
- [useDashboardOverview.ts](file://web-widget/hooks/useDashboardOverview.ts)
- [useWhatsAppStatus.ts](file://web-widget/hooks/useWhatsAppStatus.ts)
- [api.ts](file://web-widget/lib/api.ts)
- [whatsappConnectivity.ts](file://web-widget/lib/whatsappConnectivity.ts)
- [useConversationStream.ts](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts)
- [page.tsx](file://web-widget/app/dashboard/customers/page.tsx)
- [types.ts](file://web-widget/app/dashboard/customers/types.ts)
- [providers.tsx](file://web-widget/app/providers.tsx)

**Section sources**
- [useWhatsAppEventStream.ts](file://web-widget/hooks/useWhatsAppEventStream.ts)
- [useDashboardOverview.ts](file://web-widget/hooks/useDashboardOverview.ts)
- [useWhatsAppStatus.ts](file://web-widget/hooks/useWhatsAppStatus.ts)
- [api.ts](file://web-widget/lib/api.ts)
- [whatsappConnectivity.ts](file://web-widget/lib/whatsappConnectivity.ts)
- [useConversationStream.ts](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts)
- [page.tsx](file://web-widget/app/dashboard/customers/page.tsx)
- [types.ts](file://web-widget/app/dashboard/customers/types.ts)
- [providers.tsx](file://web-widget/app/providers.tsx)

## Core Components
- Event Stream Hook: useWhatsAppEventStream.ts
  - Purpose: Establish and manage a real-time event stream connection, parse events, and expose normalized state to consumers.
  - Responsibilities: Authentication token handling, connection lifecycle, retry/backoff, error recovery, event filtering, deduplication, and performance optimizations.
- Dashboard Overview Hook: useDashboardOverview.ts
  - Purpose: Aggregate and maintain dashboard metrics and summaries in real time.
  - Responsibilities: Stream subscription, state normalization, and UI-ready data shaping.
- WhatsApp Status Hook: useWhatsAppStatus.ts
  - Purpose: Track and surface WhatsApp instance connectivity and health signals.
  - Responsibilities: Connection state, reconnection attempts, and status indicators.
- Connectivity Utilities: whatsappConnectivity.ts
  - Purpose: Provide reusable connection helpers, token refresh, and robust transport selection.
- API Utilities: api.ts
  - Purpose: Centralized HTTP and streaming client configuration, interceptors, and base URLs.
- Conversation Stream: useConversationStream.ts
  - Purpose: Manage real-time conversation updates for the customer dashboard.
  - Responsibilities: Stream consumption, merging, sorting, and UI binding.

**Section sources**
- [useWhatsAppEventStream.ts](file://web-widget/hooks/useWhatsAppEventStream.ts)
- [useDashboardOverview.ts](file://web-widget/hooks/useDashboardOverview.ts)
- [useWhatsAppStatus.ts](file://web-widget/hooks/useWhatsAppStatus.ts)
- [whatsappConnectivity.ts](file://web-widget/lib/whatsappConnectivity.ts)
- [api.ts](file://web-widget/lib/api.ts)
- [useConversationStream.ts](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts)

## Architecture Overview
The client consumes real-time updates via two primary mechanisms:
- Server-Sent Events (SSE): Used for continuous event delivery from the backend.
- WebSocket: Optional or complementary transport for bidirectional messaging.

```mermaid
sequenceDiagram
participant UI as "UI Components"
participant Hook as "useWhatsAppEventStream.ts"
participant Conn as "whatsappConnectivity.ts"
participant API as "api.ts"
participant GW as "API Gateway"
participant SSE as "SSE Broker"
UI->>Hook : subscribe()
Hook->>Conn : establishConnection()
Conn->>API : buildTransport(token)
API->>GW : connect(stream endpoint)
GW->>SSE : open stream
SSE-->>API : push events
API-->>Hook : parsed events
Hook->>Hook : filter/deduplicate/state update
Hook-->>UI : normalized state
```

**Diagram sources**
- [useWhatsAppEventStream.ts](file://web-widget/hooks/useWhatsAppEventStream.ts)
- [whatsappConnectivity.ts](file://web-widget/lib/whatsappConnectivity.ts)
- [api.ts](file://web-widget/lib/api.ts)

## Detailed Component Analysis

### useWhatsAppEventStream Hook
- Connection Lifecycle
  - Initializes transport (SSE/WebSocket) with authentication token.
  - Implements exponential backoff and jitter for retries.
  - Handles connection close/reopen gracefully.
- Event Parsing and Filtering
  - Parses raw event payloads into typed structures.
  - Filters out irrelevant or stale events based on identifiers and timestamps.
- Deduplication
  - Maintains a set of seen event IDs to avoid reprocessing.
- State Management
  - Normalizes events into UI-friendly structures.
  - Exposes derived state (loading, error, lastUpdated).
- Performance Optimizations
  - Debounces frequent updates.
  - Limits memory footprint by capping event history.
- Error Recovery
  - Retries transient failures automatically.
  - Surfaces recoverable errors to UI for user feedback.

```mermaid
flowchart TD
Start(["Hook Initialization"]) --> BuildTransport["Build Transport with Token"]
BuildTransport --> Connect["Open Stream"]
Connect --> OnEvent["Receive Event"]
OnEvent --> Parse["Parse Payload"]
Parse --> Filter["Filter by Type/Scope"]
Filter --> Seen{"Seen Before?"}
Seen --> |Yes| Skip["Skip Duplicate"]
Seen --> |No| Dedupe["Add to Seen Set"]
Dedupe --> Normalize["Normalize to State"]
Normalize --> Update["Update Reactive Store"]
Update --> Notify["Notify UI"]
OnEvent --> |Error| Retry["Exponential Backoff Retry"]
Retry --> Connect
Notify --> End(["Ready"])
```

**Diagram sources**
- [useWhatsAppEventStream.ts](file://web-widget/hooks/useWhatsAppEventStream.ts)

**Section sources**
- [useWhatsAppEventStream.ts](file://web-widget/hooks/useWhatsAppEventStream.ts)

### useDashboardOverview Hook
- Aggregates metrics and summaries from multiple sources.
- Subscribes to relevant streams and merges updates efficiently.
- Maintains a stable, normalized dataset for dashboard components.
- Provides loading/error states and last-updated timestamps.

```mermaid
sequenceDiagram
participant UI as "Dashboard Components"
participant Hook as "useDashboardOverview.ts"
participant Streams as "Multiple Streams"
participant State as "Normalized State"
UI->>Hook : request overview
Hook->>Streams : subscribe()
Streams-->>Hook : incremental updates
Hook->>State : merge and normalize
State-->>UI : overview data
```

**Diagram sources**
- [useDashboardOverview.ts](file://web-widget/hooks/useDashboardOverview.ts)

**Section sources**
- [useDashboardOverview.ts](file://web-widget/hooks/useDashboardOverview.ts)

### useWhatsAppStatus Hook
- Monitors connectivity and health of the WhatsApp instance.
- Tracks reconnection attempts and exposes status indicators.
- Integrates with token refresh and transport fallback logic.

```mermaid
stateDiagram-v2
[*] --> Disconnected
Disconnected --> Connecting : "initiate"
Connecting --> Connected : "success"
Connecting --> Reconnecting : "retry"
Connected --> Disconnected : "close/error"
Reconnecting --> Connected : "success"
Reconnecting --> Disconnected : "give up"
```

**Diagram sources**
- [useWhatsAppStatus.ts](file://web-widget/hooks/useWhatsAppStatus.ts)

**Section sources**
- [useWhatsAppStatus.ts](file://web-widget/hooks/useWhatsAppStatus.ts)

### Conversation Stream Integration
- The customer dashboard consumes a conversation stream via useConversationStream.ts.
- Merges new messages into existing conversations while preserving order.
- Sorts and truncates lists to optimize rendering performance.
- Uses reactive state to drive real-time UI updates.

```mermaid
sequenceDiagram
participant Page as "Customers Page"
participant Hook as "useConversationStream.ts"
participant API as "api.ts"
participant GW as "API Gateway"
Page->>Hook : subscribe()
Hook->>API : fetch stream
API->>GW : subscribe to conversations
GW-->>Hook : stream events
Hook->>Hook : merge/sort/truncate
Hook-->>Page : updated conversation list
```

**Diagram sources**
- [useConversationStream.ts](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts)
- [page.tsx](file://web-widget/app/dashboard/customers/page.tsx)
- [types.ts](file://web-widget/app/dashboard/customers/types.ts)
- [api.ts](file://web-widget/lib/api.ts)

**Section sources**
- [useConversationStream.ts](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts)
- [page.tsx](file://web-widget/app/dashboard/customers/page.tsx)
- [types.ts](file://web-widget/app/dashboard/customers/types.ts)

### Authentication Token Handling
- Tokens are injected into transport configuration to authorize SSE/WebSocket connections.
- Token refresh is coordinated with connectivity utilities to prevent dropped streams during rotation.
- Secure storage and retrieval patterns are enforced to minimize exposure.

**Section sources**
- [whatsappConnectivity.ts](file://web-widget/lib/whatsappConnectivity.ts)
- [api.ts](file://web-widget/lib/api.ts)

### Browser Compatibility and Transport Fallback
- SSE is used as the primary transport; WebSocket is available as a fallback for environments where SSE is restricted.
- Feature detection determines transport availability; fallback logic ensures continuity.
- Connection limits and per-origin policies are respected to avoid throttling.

**Section sources**
- [whatsappConnectivity.ts](file://web-widget/lib/whatsappConnectivity.ts)
- [next.config.ts](file://web-widget/next.config.ts)

### UI Updates and Real-Time Data Binding
- React hooks orchestrate subscription lifecycles and state updates.
- Derived state and memoized selectors reduce unnecessary renders.
- Components bind to normalized data structures for predictable updates.

**Section sources**
- [useConversationStream.ts](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts)
- [page.tsx](file://web-widget/app/dashboard/customers/page.tsx)
- [providers.tsx](file://web-widget/app/providers.tsx)

## Dependency Analysis
The real-time layer depends on:
- API utilities for transport configuration and interceptors.
- Connectivity helpers for robust connection management.
- Dashboard hooks for higher-level aggregation.
- Provider layer for global state and theme/context.

```mermaid
graph LR
UI["UI Pages & Components"] --> Hooks["Real-Time Hooks"]
Hooks --> API["api.ts"]
Hooks --> Conn["whatsappConnectivity.ts"]
API --> Backend["API Gateway"]
Conn --> Backend
Hooks --> Dashboard["Dashboard Hooks"]
Dashboard --> UI
```

**Diagram sources**
- [useWhatsAppEventStream.ts](file://web-widget/hooks/useWhatsAppEventStream.ts)
- [useDashboardOverview.ts](file://web-widget/hooks/useDashboardOverview.ts)
- [useWhatsAppStatus.ts](file://web-widget/hooks/useWhatsAppStatus.ts)
- [api.ts](file://web-widget/lib/api.ts)
- [whatsappConnectivity.ts](file://web-widget/lib/whatsappConnectivity.ts)
- [providers.tsx](file://web-widget/app/providers.tsx)

**Section sources**
- [useWhatsAppEventStream.ts](file://web-widget/hooks/useWhatsAppEventStream.ts)
- [useDashboardOverview.ts](file://web-widget/hooks/useDashboardOverview.ts)
- [useWhatsAppStatus.ts](file://web-widget/hooks/useWhatsAppStatus.ts)
- [api.ts](file://web-widget/lib/api.ts)
- [whatsappConnectivity.ts](file://web-widget/lib/whatsappConnectivity.ts)
- [providers.tsx](file://web-widget/app/providers.tsx)

## Performance Considerations
- Event Filtering and Deduplication
  - Filter by type and scope to reduce noise.
  - Maintain a bounded set of seen IDs to cap memory usage.
- Debouncing and Batching
  - Debounce rapid updates to avoid thrashing the UI.
  - Batch state updates to minimize re-renders.
- Memory Management
  - Truncate event histories and conversation lists.
  - Dispose subscriptions on unmount to prevent leaks.
- Rendering Optimizations
  - Use memoization and stable references for props.
  - Virtualize long lists in the dashboard.

[No sources needed since this section provides general guidance]

## Troubleshooting Guide
- Connection Drops
  - Verify token validity and refresh flow.
  - Inspect retry intervals and backoff thresholds.
- Event Gaps or Duplicates
  - Confirm deduplication logic and event ID uniqueness.
  - Validate timestamp ordering and filtering rules.
- UI Not Updating
  - Ensure hooks are subscribed and state is properly normalized.
  - Check provider wiring and context availability.
- Network Reliability
  - Enable fallback transports and monitor origin limits.
  - Implement graceful degradation for offline-like states.

**Section sources**
- [useWhatsAppEventStream.ts](file://web-widget/hooks/useWhatsAppEventStream.ts)
- [useConversationStream.ts](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts)
- [providers.tsx](file://web-widget/app/providers.tsx)

## Conclusion
The client-side real-time integration leverages robust hooks, transport utilities, and state management to deliver responsive, reliable updates. By combining SSE/WebSocket transports, strict filtering and deduplication, resilient retry logic, and performance-conscious rendering, the system achieves a smooth user experience across varied network conditions.

[No sources needed since this section summarizes without analyzing specific files]

## Appendices
- Configuration References
  - Next.js configuration and runtime settings.
  - Package dependencies relevant to networking and real-time features.

**Section sources**
- [next.config.ts](file://web-widget/next.config.ts)
- [package.json](file://web-widget/package.json)