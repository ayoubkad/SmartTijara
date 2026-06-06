# Shared Utilities & Hooks

<cite>
**Referenced Files in This Document**
- [useDashboardOverview.ts](file://web-widget/hooks/useDashboardOverview.ts)
- [useWhatsAppEventStream.ts](file://web-widget/hooks/useWhatsAppEventStream.ts)
- [useWhatsAppStatus.ts](file://web-widget/hooks/useWhatsAppStatus.ts)
- [api.ts](file://web-widget/lib/api.ts)
- [phone.ts](file://web-widget/lib/phone.ts)
- [whatsappConnectivity.ts](file://web-widget/lib/whatsappConnectivity.ts)
- [page.tsx](file://web-widget/app/dashboard/page.tsx)
- [WhatsAppConnexionCard.tsx](file://web-widget/components/WhatsAppConnexionCard.tsx)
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
This document explains the shared utilities and hooks that power the frontend’s analytics, real-time updates, and WhatsApp connectivity features. It covers:
- Custom hooks for dashboard analytics and WhatsApp status
- Real-time event streaming via Server-Sent Events (SSE)
- An Axios-based API client with authentication and CSRF handling
- Phone normalization and masking utilities
- WhatsApp connectivity utilities for QR rendering and status messaging
- TypeScript interfaces, data fetching patterns, and state management
- Practical usage examples and integration patterns with backend services

## Project Structure
The relevant frontend code resides under the Next.js app in the web-widget directory. The key areas are:
- Hooks: dashboard analytics and WhatsApp status/event streaming
- Utilities: phone formatting and WhatsApp connectivity helpers
- API client: centralized HTTP requests with interceptors and auth storage
- Components: usage sites for the hooks

```mermaid
graph TB
subgraph "Hooks"
UDO["useDashboardOverview.ts"]
UWES["useWhatsAppEventStream.ts"]
UWS["useWhatsAppStatus.ts"]
end
subgraph "Utilities"
PHONE["phone.ts"]
WAC["whatsappConnectivity.ts"]
end
subgraph "API Client"
API["api.ts"]
end
subgraph "Components"
DASH["app/dashboard/page.tsx"]
CARD["components/WhatsAppConnexionCard.tsx"]
end
UDO --> API
UWS --> API
UWES --> API
UDO --> UWES
UWS --> UWES
DASH --> UDO
CARD --> UWS
UDO --> WAC
UWS --> WAC
DASH --> PHONE
```

**Diagram sources**
- [useDashboardOverview.ts:1-181](file://web-widget/hooks/useDashboardOverview.ts#L1-L181)
- [useWhatsAppEventStream.ts:1-41](file://web-widget/hooks/useWhatsAppEventStream.ts#L1-L41)
- [useWhatsAppStatus.ts:1-96](file://web-widget/hooks/useWhatsAppStatus.ts#L1-L96)
- [api.ts:1-429](file://web-widget/lib/api.ts#L1-L429)
- [phone.ts:1-18](file://web-widget/lib/phone.ts#L1-L18)
- [whatsappConnectivity.ts:1-50](file://web-widget/lib/whatsappConnectivity.ts#L1-L50)
- [page.tsx:19](file://web-widget/app/dashboard/page.tsx#L19)
- [WhatsAppConnexionCard.tsx:4](file://web-widget/components/WhatsAppConnexionCard.tsx#L4)

**Section sources**
- [useDashboardOverview.ts:1-181](file://web-widget/hooks/useDashboardOverview.ts#L1-L181)
- [useWhatsAppEventStream.ts:1-41](file://web-widget/hooks/useWhatsAppEventStream.ts#L1-L41)
- [useWhatsAppStatus.ts:1-96](file://web-widget/hooks/useWhatsAppStatus.ts#L1-L96)
- [api.ts:1-429](file://web-widget/lib/api.ts#L1-L429)
- [phone.ts:1-18](file://web-widget/lib/phone.ts#L1-L18)
- [whatsappConnectivity.ts:1-50](file://web-widget/lib/whatsappConnectivity.ts#L1-L50)
- [page.tsx:19](file://web-widget/app/dashboard/page.tsx#L19)
- [WhatsAppConnexionCard.tsx:4](file://web-widget/components/WhatsAppConnexionCard.tsx#L4)

## Core Components
- useDashboardOverview: Fetches and normalizes dashboard analytics, integrates with real-time events, and manages polling intervals based on connectivity.
- useWhatsAppStatus: Polls WhatsApp status and QR state, with stale-while-revalidate behavior for QR display.
- useWhatsAppEventStream: Subscribes to SSE for WhatsApp state changes and invalidates related queries.
- API client (api.ts): Centralized Axios instance with authentication, CSRF protection, and response error handling.
- Phone utilities (phone.ts): Normalize and mask phone numbers for display.
- WhatsApp connectivity utilities (whatsappConnectivity.ts): Define connectivity states, QR image handling, and status messages.

**Section sources**
- [useDashboardOverview.ts:144-181](file://web-widget/hooks/useDashboardOverview.ts#L144-L181)
- [useWhatsAppStatus.ts:56-96](file://web-widget/hooks/useWhatsAppStatus.ts#L56-L96)
- [useWhatsAppEventStream.ts:12-41](file://web-widget/hooks/useWhatsAppEventStream.ts#L12-L41)
- [api.ts:250-333](file://web-widget/lib/api.ts#L250-L333)
- [phone.ts:1-18](file://web-widget/lib/phone.ts#L1-L18)
- [whatsappConnectivity.ts:1-50](file://web-widget/lib/whatsappConnectivity.ts#L1-L50)

## Architecture Overview
The hooks rely on React Query for caching and background refetching, Axios for HTTP requests, and SSE for real-time updates. The API client injects authentication and CSRF tokens automatically and handles session invalidation on 401 responses.

```mermaid
sequenceDiagram
participant Comp as "Component"
participant Hook as "useDashboardOverview"
participant Stream as "useWhatsAppEventStream"
participant Query as "React Query"
participant API as "Axios API"
participant BE as "Backend"
Comp->>Hook : "Call hook"
Hook->>Stream : "Subscribe to SSE"
Stream->>BE : "Open SSE /api/v1/settings/whatsapp-events"
Hook->>Query : "useQuery(...)"
Query->>API : "GET /api/v1/dashboard/overview"
API->>BE : "HTTP request with auth"
BE-->>API : "JSON response"
API-->>Query : "Parsed data"
Query-->>Hook : "DashboardSummary"
Hook-->>Comp : "dashboardSummary, loading, error"
BE-->>Stream : "state-change/ready events"
Stream->>Query : "invalidateQueries([...])"
Query->>API : "Refetch on next interval"
```

**Diagram sources**
- [useDashboardOverview.ts:144-181](file://web-widget/hooks/useDashboardOverview.ts#L144-L181)
- [useWhatsAppEventStream.ts:12-41](file://web-widget/hooks/useWhatsAppEventStream.ts#L12-L41)
- [api.ts:250-333](file://web-widget/lib/api.ts#L250-L333)

## Detailed Component Analysis

### useDashboardOverview
Purpose:
- Fetch dashboard analytics for a seller, including metrics, weekly performance, urgent conversations, and WhatsApp connectivity state.
- Integrate with real-time updates via SSE.
- Dynamically adjust polling frequency based on WhatsApp connectivity.

Key behaviors:
- Uses a seller ID from local storage to enable queries.
- Integrates with useWhatsAppEventStream to invalidate queries on state changes.
- Applies keepPreviousData to avoid UI flicker during refetch.
- Adjusts refetchInterval depending on whether WhatsApp is connected.
- Preserves the last QR code while it is considered stale to prevent UI flicker.

Interfaces and types:
- DashboardSummary and related API response interfaces define the shape of returned data.
- Defaults ensure safe initial state.

Usage example:
- Import and call in a dashboard page to render analytics and connectivity indicators.

**Section sources**
- [useDashboardOverview.ts:7-181](file://web-widget/hooks/useDashboardOverview.ts#L7-L181)
- [page.tsx:19](file://web-widget/app/dashboard/page.tsx#L19)
- [page.tsx:391](file://web-widget/app/dashboard/page.tsx#L391)

### useWhatsAppStatus
Purpose:
- Poll WhatsApp status and QR state for a seller.
- Provide a stable QR display using stale-while-revalidate logic.

Key behaviors:
- Uses React Query with keepPreviousData and dynamic refetchInterval.
- Integrates with useWhatsAppEventStream to react to real-time updates.
- Maintains last QR code in a ref to avoid flicker during polling gaps.

Interfaces and types:
- WhatsAppStatus mirrors connectivity fields.
- ApiResponse maps backend JSON to typed fields.

Usage example:
- Import and call in a connectivity card to render QR and status.

**Section sources**
- [useWhatsAppStatus.ts:14-96](file://web-widget/hooks/useWhatsAppStatus.ts#L14-L96)
- [WhatsAppConnexionCard.tsx:4](file://web-widget/components/WhatsAppConnexionCard.tsx#L4)
- [WhatsAppConnexionCard.tsx:32](file://web-widget/components/WhatsAppConnexionCard.tsx#L32)

### useWhatsAppEventStream
Purpose:
- Subscribe to SSE endpoints for WhatsApp events.
- Invalidate related queries on state-change and ready events.

Key behaviors:
- Opens an EventSource connection with merchant_id query param.
- Listens for state-change and ready events to trigger refetch.
- Handles errors by closing the connection.

Integration:
- Called by both useDashboardOverview and useWhatsAppStatus to keep UI synchronized.

**Section sources**
- [useWhatsAppEventStream.ts:12-41](file://web-widget/hooks/useWhatsAppEventStream.ts#L12-L41)

### API Client Library (api.ts)
Purpose:
- Centralized HTTP client with authentication, CSRF protection, and error handling.

Highlights:
- Authentication storage: token and seller ID persisted in localStorage.
- CSRF handling: ensures XSRF cookie presence for unsafe methods and injects header.
- Request interceptor: adds Authorization header if present and ensures CSRF token for unsafe methods.
- Response interceptor: redirects to onboarding for 403 onboarding-required, clears session and redirects to login on 401 (except credential endpoints).
- Convenience methods: conversations, customers, and other domain-specific endpoints.

Error handling:
- extractErrorMessage provides consistent error messages from Axios errors.

**Section sources**
- [api.ts:58-78](file://web-widget/lib/api.ts#L58-L78)
- [api.ts:276-293](file://web-widget/lib/api.ts#L276-L293)
- [api.ts:314-333](file://web-widget/lib/api.ts#L314-L333)
- [api.ts:263-272](file://web-widget/lib/api.ts#L263-L272)

### Phone Utility Functions (phone.ts)
Purpose:
- Normalize raw phone numbers to a standard format suitable for backend processing.
- Mask phone numbers for display.

Normalization rules:
- Extract digits and apply country-specific transformations.
- Masking keeps last four digits visible with an identifiable prefix.

**Section sources**
- [phone.ts:1-18](file://web-widget/lib/phone.ts#L1-L18)

### WhatsApp Connectivity Utilities (whatsappConnectivity.ts)
Purpose:
- Define connectivity states and fields.
- Provide helpers for QR image rendering and status messages.

Key utilities:
- WhatsAppConnectivityState: CONNECTED, AWAITING_SCAN, DISCONNECTED.
- toQrImageSrc: Ensures QR is a data URI.
- resolveDisplayQrcode: Returns current or last QR during refresh.
- getQrStatusMessage: Human-readable status based on state and fetching.

**Section sources**
- [whatsappConnectivity.ts:1-50](file://web-widget/lib/whatsappConnectivity.ts#L1-L50)

## Dependency Analysis
The hooks depend on:
- React Query for caching and refetching
- Axios for HTTP requests
- Local storage for authentication and seller context
- SSE for real-time updates

```mermaid
graph LR
UDO["useDashboardOverview.ts"] --> API["api.ts"]
UWS["useWhatsAppStatus.ts"] --> API
UWES["useWhatsAppEventStream.ts"] --> API
UDO --> UWES
UWS --> UWES
UDO --> WAC["whatsappConnectivity.ts"]
UWS --> WAC
DASH["app/dashboard/page.tsx"] --> UDO
CARD["components/WhatsAppConnexionCard.tsx"] --> UWS
```

**Diagram sources**
- [useDashboardOverview.ts:1-181](file://web-widget/hooks/useDashboardOverview.ts#L1-L181)
- [useWhatsAppStatus.ts:1-96](file://web-widget/hooks/useWhatsAppStatus.ts#L1-L96)
- [useWhatsAppEventStream.ts:1-41](file://web-widget/hooks/useWhatsAppEventStream.ts#L1-L41)
- [api.ts:1-429](file://web-widget/lib/api.ts#L1-L429)
- [whatsappConnectivity.ts:1-50](file://web-widget/lib/whatsappConnectivity.ts#L1-L50)
- [page.tsx:19](file://web-widget/app/dashboard/page.tsx#L19)
- [WhatsAppConnexionCard.tsx:4](file://web-widget/components/WhatsAppConnexionCard.tsx#L4)

**Section sources**
- [useDashboardOverview.ts:1-181](file://web-widget/hooks/useDashboardOverview.ts#L1-L181)
- [useWhatsAppStatus.ts:1-96](file://web-widget/hooks/useWhatsAppStatus.ts#L1-L96)
- [useWhatsAppEventStream.ts:1-41](file://web-widget/hooks/useWhatsAppEventStream.ts#L1-L41)
- [api.ts:1-429](file://web-widget/lib/api.ts#L1-L429)
- [whatsappConnectivity.ts:1-50](file://web-widget/lib/whatsappConnectivity.ts#L1-L50)
- [page.tsx:19](file://web-widget/app/dashboard/page.tsx#L19)
- [WhatsAppConnexionCard.tsx:4](file://web-widget/components/WhatsAppConnexionCard.tsx#L4)

## Performance Considerations
- Dynamic polling intervals:
  - Connected: long interval to reduce load
  - Disconnected: short interval to keep UX responsive
- keepPreviousData: prevents UI flicker during refetch
- Stale-while-revalidate for QR:
  - Preserve last QR while refetching to avoid blank states
- SSE-driven invalidation:
  - Reacts to real-time updates instead of polling everything
- CSRF warmup:
  - One-time cookie fetch to avoid repeated overhead
- Caching and retries:
  - React Query manages cache keys and retry policies

**Section sources**
- [useDashboardOverview.ts:141-161](file://web-widget/hooks/useDashboardOverview.ts#L141-L161)
- [useWhatsAppStatus.ts:32-73](file://web-widget/hooks/useWhatsAppStatus.ts#L32-L73)
- [api.ts:38-56](file://web-widget/lib/api.ts#L38-L56)

## Troubleshooting Guide
Common issues and resolutions:
- 401 Unauthorized:
  - The API client clears session and navigates to login (except credential endpoints). Ensure token is present in localStorage and not expired.
- 403 Onboarding Required:
  - Redirects to onboarding. Verify onboarding completion and redirect handling.
- SSE connection failures:
  - The stream closes on error; hooks re-invalidate queries on reconnect. Check network and CORS configuration.
- Missing seller context:
  - Hooks require a seller ID from localStorage; ensure authStorage.getSellerId returns a value.
- QR flicker or missing QR:
  - Use stale-while-revalidate logic; confirm last QR ref is populated.

**Section sources**
- [api.ts:314-333](file://web-widget/lib/api.ts#L314-L333)
- [useWhatsAppEventStream.ts:32-38](file://web-widget/hooks/useWhatsAppEventStream.ts#L32-L38)
- [useDashboardOverview.ts:165-172](file://web-widget/hooks/useDashboardOverview.ts#L165-L172)
- [useWhatsAppStatus.ts:77-86](file://web-widget/hooks/useWhatsAppStatus.ts#L77-L86)

## Conclusion
The shared utilities and hooks provide a robust, real-time, and efficient foundation for the dashboard and WhatsApp connectivity features. They leverage React Query for caching and refetching, Axios for reliable HTTP communication, and SSE for live updates. The phone and connectivity utilities ensure consistent UX and predictable behavior across states.

## Appendices

### Usage Examples

- Dashboard overview in a page:
  - Import the hook and call it to obtain dashboardSummary, loading, and error states.
  - Reference: [page.tsx:19](file://web-widget/app/dashboard/page.tsx#L19), [page.tsx:391](file://web-widget/app/dashboard/page.tsx#L391)

- WhatsApp status in a card:
  - Import the hook and render QR and status using connectivity utilities.
  - Reference: [WhatsAppConnexionCard.tsx:4](file://web-widget/components/WhatsAppConnexionCard.tsx#L4), [WhatsAppConnexionCard.tsx:32](file://web-widget/components/WhatsAppConnexionCard.tsx#L32)

- Phone normalization and masking:
  - Use normalizePhone for backend compatibility and maskPhone for UI.
  - Reference: [phone.ts:1-18](file://web-widget/lib/phone.ts#L1-L18)

- WhatsApp connectivity helpers:
  - Use state enums, QR image helpers, and status messages.
  - Reference: [whatsappConnectivity.ts:1-50](file://web-widget/lib/whatsappConnectivity.ts#L1-L50)

### Data Flow and State Management

```mermaid
flowchart TD
Start(["Hook mounted"]) --> CheckSeller["Check seller ID in localStorage"]
CheckSeller --> |Missing| Disabled["Disable queries"]
CheckSeller --> |Present| Enable["Enable queries"]
Enable --> SSE["Subscribe to SSE events"]
Enable --> Poll["Start polling with dynamic interval"]
Poll --> Fetch["Fetch dashboard/status"]
Fetch --> Cache["Store in React Query cache"]
SSE --> Invalidate["Invalidate queries on events"]
Invalidate --> Refetch["Refetch with keepPreviousData"]
Cache --> Render["Render UI with dashboardSummary/status"]
Render --> End(["Idle until next event/poll"])
```

**Diagram sources**
- [useDashboardOverview.ts:144-181](file://web-widget/hooks/useDashboardOverview.ts#L144-L181)
- [useWhatsAppStatus.ts:56-96](file://web-widget/hooks/useWhatsAppStatus.ts#L56-L96)
- [useWhatsAppEventStream.ts:12-41](file://web-widget/hooks/useWhatsAppEventStream.ts#L12-L41)