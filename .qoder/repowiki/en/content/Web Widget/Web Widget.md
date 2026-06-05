# Web Widget

<cite>
**Referenced Files in This Document**
- [package.json](file://web-widget/package.json)
- [next.config.ts](file://web-widget/next.config.ts)
- [tailwind.config.ts](file://web-widget/tailwind.config.ts)
- [postcss.config.mjs](file://web-widget/postcss.config.mjs)
- [tsconfig.json](file://web-widget/tsconfig.json)
- [app/layout.tsx](file://web-widget/app/layout.tsx)
- [app/providers.tsx](file://web-widget/app/providers.tsx)
- [app/page.tsx](file://web-widget/app/page.tsx)
- [app/auth/layout.tsx](file://web-widget/app/auth/layout.tsx)
- [app/auth/_components/auth-shell.tsx](file://web-widget/app/auth/_components/auth-shell.tsx)
- [app/auth/_components/auth-route-transition.tsx](file://web-widget/app/auth/_components/auth-route-transition.tsx)
- [app/auth/login/page.tsx](file://web-widget/app/auth/login/page.tsx)
- [app/auth/register/page.tsx](file://web-widget/app/auth/register/page.tsx)
- [app/auth/onboarding/page.tsx](file://web-widget/app/auth/onboarding/page.tsx)
- [app/dashboard/layout.tsx](file://web-widget/app/dashboard/layout.tsx)
- [app/dashboard/page.tsx](file://web-widget/app/dashboard/page.tsx)
- [app/dashboard/customers/page.tsx](file://web-widget/app/dashboard/customers/page.tsx)
- [app/dashboard/customers/types.ts](file://web-widget/app/dashboard/customers/types.ts)
- [app/dashboard/customers/hooks/useConversationStream.ts](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts)
- [app/dashboard/customers/utils/conversationIdKey.ts](file://web-widget/app/dashboard/customers/utils/conversationIdKey.ts)
- [app/dashboard/customers/utils/formatRelativeTime.ts](file://web-widget/app/dashboard/customers/utils/formatRelativeTime.ts)
- [app/dashboard/customers/utils/formatTime.ts](file://web-widget/app/dashboard/customers/utils/formatTime.ts)
- [app/dashboard/customers/utils/isConversationSummary.ts](file://web-widget/app/dashboard/customers/utils/isConversationSummary.ts)
- [app/dashboard/customers/utils/isRtlText.ts](file://web-widget/app/dashboard/customers/utils/isRtlText.ts)
- [app/dashboard/customers/utils/mergeConversation.ts](file://web-widget/app/dashboard/customers/utils/mergeConversation.ts)
- [app/dashboard/customers/utils/sortConversations.ts](file://web-widget/app/dashboard/customers/utils/sortConversations.ts)
- [app/dashboard/customers/utils/truncate.ts](file://web-widget/app/dashboard/customers/utils/truncate.ts)
- [app/dashboard/customers/utils/useNow.ts](file://web-widget/app/dashboard/customers/utils/useNow.ts)
- [components/WhatsAppConnexionCard.tsx](file://web-widget/components/WhatsAppConnexionCard.tsx)
- [hooks/useDashboardOverview.ts](file://web-widget/hooks/useDashboardOverview.ts)
- [hooks/useWhatsAppEventStream.ts](file://web-widget/hooks/useWhatsAppEventStream.ts)
- [hooks/useWhatsAppStatus.ts](file://web-widget/hooks/useWhatsAppStatus.ts)
- [lib/api.ts](file://web-widget/lib/api.ts)
- [lib/phone.ts](file://web-widget/lib/phone.ts)
- [lib/whatsappConnectivity.ts](file://web-widget/lib/whatsappConnectivity.ts)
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
This document describes the Web Widget frontend built with Next.js, focusing on the dual-application architecture: an admin dashboard for business owners and a customer-facing chat widget. It explains the frontend architecture, React components, TypeScript implementation, custom hooks for API integration and real-time updates, state management patterns, and UI styling with Tailwind CSS. It also covers authentication flows, WhatsApp connectivity status display, WebSocket connections, responsive design, and usage examples for both admin and customer interfaces.

## Project Structure
The Web Widget is organized as a Next.js application under the web-widget directory. Key areas:
- app/: Next.js App Router pages and layouts for authentication and dashboard routes
- app/dashboard/customers/: customer management and chat interface
- components/: reusable UI components (e.g., WhatsApp connection card)
- hooks/: custom React hooks for dashboard overview and WhatsApp status/event streams
- lib/: API client and utility modules for phone formatting and WhatsApp connectivity
- Styles and build configuration via Tailwind CSS, PostCSS, and Next.js configuration

```mermaid
graph TB
subgraph "App Router"
Auth["Auth Pages<br/>login/register/onboarding"]
Dashboard["Dashboard Pages<br/>overview/products/settings/personalization"]
Customers["Customers Page<br/>chat and conversation list"]
end
subgraph "Shared"
Providers["Providers Layout<br/>theme, store, etc."]
Globals["Global Styles"]
end
subgraph "Lib & Hooks"
API["API Client"]
Utils["Phone Formatting"]
WC["WhatsApp Connectivity"]
Hooks["Custom Hooks"]
end
subgraph "Components"
WCC["WhatsAppConnexionCard"]
end
Auth --> Providers
Dashboard --> Providers
Customers --> Providers
Providers --> Globals
Customers --> Hooks
Hooks --> API
Hooks --> WC
WCC --> WC
API --> |"HTTP/SSE"| Backend["Backend API Gateway"]
```

**Diagram sources**
- [app/layout.tsx](file://web-widget/app/layout.tsx)
- [app/auth/layout.tsx](file://web-widget/app/auth/layout.tsx)
- [app/dashboard/layout.tsx](file://web-widget/app/dashboard/layout.tsx)
- [app/dashboard/customers/page.tsx](file://web-widget/app/dashboard/customers/page.tsx)
- [components/WhatsAppConnexionCard.tsx](file://web-widget/components/WhatsAppConnexionCard.tsx)
- [hooks/useWhatsAppStatus.ts](file://web-widget/hooks/useWhatsAppStatus.ts)
- [hooks/useWhatsAppEventStream.ts](file://web-widget/hooks/useWhatsAppEventStream.ts)
- [lib/api.ts](file://web-widget/lib/api.ts)
- [lib/whatsappConnectivity.ts](file://web-widget/lib/whatsappConnectivity.ts)

**Section sources**
- [package.json](file://web-widget/package.json)
- [next.config.ts](file://web-widget/next.config.ts)
- [tailwind.config.ts](file://web-widget/tailwind.config.ts)
- [postcss.config.mjs](file://web-widget/postcss.config.mjs)
- [tsconfig.json](file://web-widget/tsconfig.json)
- [app/layout.tsx](file://web-widget/app/layout.tsx)
- [app/providers.tsx](file://web-widget/app/providers.tsx)

## Core Components
- Authentication shell and route transitions for secure onboarding and login flows
- Dashboard layout and pages for overview, products, settings, and personalization
- Customer management page with chat interface, conversation list, and related utilities
- Reusable WhatsApp connection status card
- Custom hooks for dashboard overview metrics, WhatsApp status, and event streaming
- API client and utilities for phone formatting and WhatsApp connectivity

Key implementation patterns:
- TypeScript strictness and type-safe props
- Custom hooks encapsulating data fetching and subscriptions
- Utility modules for deterministic conversation sorting, merging, and formatting
- Tailwind CSS for responsive styling and theme consistency

**Section sources**
- [app/auth/_components/auth-shell.tsx](file://web-widget/app/auth/_components/auth-shell.tsx)
- [app/auth/_components/auth-route-transition.tsx](file://web-widget/app/auth/_components/auth-route-transition.tsx)
- [app/dashboard/layout.tsx](file://web-widget/app/dashboard/layout.tsx)
- [app/dashboard/customers/page.tsx](file://web-widget/app/dashboard/customers/page.tsx)
- [components/WhatsAppConnexionCard.tsx](file://web-widget/components/WhatsAppConnexionCard.tsx)
- [hooks/useDashboardOverview.ts](file://web-widget/hooks/useDashboardOverview.ts)
- [hooks/useWhatsAppStatus.ts](file://web-widget/hooks/useWhatsAppStatus.ts)
- [hooks/useWhatsAppEventStream.ts](file://web-widget/hooks/useWhatsAppEventStream.ts)
- [lib/api.ts](file://web-widget/lib/api.ts)
- [lib/phone.ts](file://web-widget/lib/phone.ts)
- [lib/whatsappConnectivity.ts](file://web-widget/lib/whatsappConnectivity.ts)

## Architecture Overview
The Web Widget follows a dual-application pattern:
- Admin dashboard: authenticated business owner interface for managing customers, viewing analytics, configuring products, and monitoring WhatsApp connectivity
- Customer-facing chat widget: embedded UI for customers to initiate and participate in conversations

```mermaid
graph TB
Client["Browser"]
Next["Next.js App Router"]
AuthShell["Auth Shell"]
Dashboard["Dashboard Layout"]
Customers["Customers Page"]
WCC["WhatsAppConnexionCard"]
Hooks["Custom Hooks"]
API["API Client"]
WS["WebSocket/SSE"]
Backend["API Gateway"]
Client --> Next
Next --> AuthShell
Next --> Dashboard
Dashboard --> Customers
Customers --> Hooks
Hooks --> API
Hooks --> WS
API --> Backend
WS --> Backend
WCC --> Hooks
```

**Diagram sources**
- [app/auth/_components/auth-shell.tsx](file://web-widget/app/auth/_components/auth-shell.tsx)
- [app/dashboard/layout.tsx](file://web-widget/app/dashboard/layout.tsx)
- [app/dashboard/customers/page.tsx](file://web-widget/app/dashboard/customers/page.tsx)
- [components/WhatsAppConnexionCard.tsx](file://web-widget/components/WhatsAppConnexionCard.tsx)
- [hooks/useWhatsAppStatus.ts](file://web-widget/hooks/useWhatsAppStatus.ts)
- [hooks/useWhatsAppEventStream.ts](file://web-widget/hooks/useWhatsAppEventStream.ts)
- [lib/api.ts](file://web-widget/lib/api.ts)

## Detailed Component Analysis

### Authentication Flow
The authentication shell manages protected routes and transitions during onboarding, login, and registration. It ensures users are directed appropriately based on onboarding state and credentials.

```mermaid
sequenceDiagram
participant Browser as "Browser"
participant AuthShell as "Auth Shell"
participant LoginPage as "Login Page"
participant RegisterPage as "Register Page"
participant OnboardingPage as "Onboarding Page"
Browser->>AuthShell : Navigate to auth routes
AuthShell->>AuthShell : Check onboarding and auth state
AuthShell->>LoginPage : Render login if unauthenticated
AuthShell->>RegisterPage : Render register if needed
AuthShell->>OnboardingPage : Redirect to onboarding if pending
LoginPage-->>AuthShell : Submit credentials
RegisterPage-->>AuthShell : Submit registration
OnboardingPage-->>AuthShell : Complete onboarding
AuthShell-->>Browser : Redirect to dashboard
```

**Diagram sources**
- [app/auth/_components/auth-shell.tsx](file://web-widget/app/auth/_components/auth-shell.tsx)
- [app/auth/_components/auth-route-transition.tsx](file://web-widget/app/auth/_components/auth-route-transition.tsx)
- [app/auth/login/page.tsx](file://web-widget/app/auth/login/page.tsx)
- [app/auth/register/page.tsx](file://web-widget/app/auth/register/page.tsx)
- [app/auth/onboarding/page.tsx](file://web-widget/app/auth/onboarding/page.tsx)

**Section sources**
- [app/auth/layout.tsx](file://web-widget/app/auth/layout.tsx)
- [app/auth/_components/auth-shell.tsx](file://web-widget/app/auth/_components/auth-shell.tsx)
- [app/auth/_components/auth-route-transition.tsx](file://web-widget/app/auth/_components/auth-route-transition.tsx)
- [app/auth/login/page.tsx](file://web-widget/app/auth/login/page.tsx)
- [app/auth/register/page.tsx](file://web-widget/app/auth/register/page.tsx)
- [app/auth/onboarding/page.tsx](file://web-widget/app/auth/onboarding/page.tsx)

### Dashboard Overview and Navigation
The dashboard layout provides navigation to overview, products, settings, and personalization pages. The overview hook fetches metrics for KPIs and status indicators.

```mermaid
flowchart TD
Start(["Dashboard Layout"]) --> Nav["Render Navigation Links"]
Nav --> Overview["Overview Page"]
Nav --> Products["Products Page"]
Nav --> Settings["Settings Page"]
Nav --> Personalization["Personalization Page"]
Overview --> Hook["useDashboardOverview()"]
Hook --> Metrics["Fetch Dashboard Metrics"]
Metrics --> Display["Display KPIs and Status"]
```

**Diagram sources**
- [app/dashboard/layout.tsx](file://web-widget/app/dashboard/layout.tsx)
- [app/dashboard/page.tsx](file://web-widget/app/dashboard/page.tsx)
- [hooks/useDashboardOverview.ts](file://web-widget/hooks/useDashboardOverview.ts)

**Section sources**
- [app/dashboard/layout.tsx](file://web-widget/app/dashboard/layout.tsx)
- [app/dashboard/page.tsx](file://web-widget/app/dashboard/page.tsx)
- [hooks/useDashboardOverview.ts](file://web-widget/hooks/useDashboardOverview.ts)

### Customer Management and Real-Time Chat
The customer management page renders a chat interface and conversation list. It uses a custom hook to subscribe to conversation events via server-sent events or WebSocket and utilities for sorting, merging, and formatting conversations.

```mermaid
sequenceDiagram
participant User as "Admin User"
participant CustomersPage as "Customers Page"
participant Hook as "useConversationStream"
participant API as "API Client"
participant Backend as "API Gateway"
participant Utils as "Conversation Utils"
User->>CustomersPage : Open customer management
CustomersPage->>Hook : Initialize stream subscription
Hook->>API : Establish SSE/WebSocket connection
API->>Backend : Subscribe to conversation events
Backend-->>API : Stream conversation updates
API-->>Hook : Deliver events
Hook->>Utils : Merge, sort, format conversations
Utils-->>CustomersPage : Render updated UI
CustomersPage-->>User : Display chat and list
```

**Diagram sources**
- [app/dashboard/customers/page.tsx](file://web-widget/app/dashboard/customers/page.tsx)
- [app/dashboard/customers/hooks/useConversationStream.ts](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts)
- [lib/api.ts](file://web-widget/lib/api.ts)
- [app/dashboard/customers/utils/mergeConversation.ts](file://web-widget/app/dashboard/customers/utils/mergeConversation.ts)
- [app/dashboard/customers/utils/sortConversations.ts](file://web-widget/app/dashboard/customers/utils/sortConversations.ts)
- [app/dashboard/customers/utils/formatRelativeTime.ts](file://web-widget/app/dashboard/customers/utils/formatRelativeTime.ts)

**Section sources**
- [app/dashboard/customers/page.tsx](file://web-widget/app/dashboard/customers/page.tsx)
- [app/dashboard/customers/hooks/useConversationStream.ts](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts)
- [app/dashboard/customers/utils/conversationIdKey.ts](file://web-widget/app/dashboard/customers/utils/conversationIdKey.ts)
- [app/dashboard/customers/utils/formatRelativeTime.ts](file://web-widget/app/dashboard/customers/utils/formatRelativeTime.ts)
- [app/dashboard/customers/utils/formatTime.ts](file://web-widget/app/dashboard/customers/utils/formatTime.ts)
- [app/dashboard/customers/utils/isConversationSummary.ts](file://web-widget/app/dashboard/customers/utils/isConversationSummary.ts)
- [app/dashboard/customers/utils/isRtlText.ts](file://web-widget/app/dashboard/customers/utils/isRtlText.ts)
- [app/dashboard/customers/utils/mergeConversation.ts](file://web-widget/app/dashboard/customers/utils/mergeConversation.ts)
- [app/dashboard/customers/utils/sortConversations.ts](file://web-widget/app/dashboard/customers/utils/sortConversations.ts)
- [app/dashboard/customers/utils/truncate.ts](file://web-widget/app/dashboard/customers/utils/truncate.ts)
- [app/dashboard/customers/utils/useNow.ts](file://web-widget/app/dashboard/customers/utils/useNow.ts)

### WhatsApp Connectivity Status
The WhatsApp connection card displays current connectivity status and integrates with hooks that subscribe to real-time events and status updates.

```mermaid
flowchart TD
Start(["WhatsAppConnexionCard"]) --> Hook["useWhatsAppStatus()"]
Hook --> Stream["useWhatsAppEventStream()"]
Stream --> Events["Receive Connectivity Events"]
Events --> Status["Compute Status"]
Status --> Display["Render Card with Status"]
```

**Diagram sources**
- [components/WhatsAppConnexionCard.tsx](file://web-widget/components/WhatsAppConnexionCard.tsx)
- [hooks/useWhatsAppStatus.ts](file://web-widget/hooks/useWhatsAppStatus.ts)
- [hooks/useWhatsAppEventStream.ts](file://web-widget/hooks/useWhatsAppEventStream.ts)
- [lib/whatsappConnectivity.ts](file://web-widget/lib/whatsappConnectivity.ts)

**Section sources**
- [components/WhatsAppConnexionCard.tsx](file://web-widget/components/WhatsAppConnexionCard.tsx)
- [hooks/useWhatsAppStatus.ts](file://web-widget/hooks/useWhatsAppStatus.ts)
- [hooks/useWhatsAppEventStream.ts](file://web-widget/hooks/useWhatsAppEventStream.ts)
- [lib/whatsappConnectivity.ts](file://web-widget/lib/whatsappConnectivity.ts)

### API Integration and Utilities
The API client encapsulates HTTP requests and streaming endpoints. Utilities support phone number formatting and WhatsApp connectivity logic.

```mermaid
classDiagram
class API {
+request(config)
+subscribeToEvents()
}
class PhoneUtils {
+format(phone)
+normalize(phone)
}
class WhatsAppConnectivity {
+getStatus()
+parseEvent(event)
}
API -->|"fetches"| Backend["API Gateway"]
API -->|"subscribes to"| Backend
PhoneUtils -->|"formats"| API
WhatsAppConnectivity -->|"consumes"| API
```

**Diagram sources**
- [lib/api.ts](file://web-widget/lib/api.ts)
- [lib/phone.ts](file://web-widget/lib/phone.ts)
- [lib/whatsappConnectivity.ts](file://web-widget/lib/whatsappConnectivity.ts)

**Section sources**
- [lib/api.ts](file://web-widget/lib/api.ts)
- [lib/phone.ts](file://web-widget/lib/phone.ts)
- [lib/whatsappConnectivity.ts](file://web-widget/lib/whatsappConnectivity.ts)

## Dependency Analysis
The Web Widget relies on Next.js App Router for routing, Tailwind CSS for styling, and custom hooks for data and real-time updates. Dependencies are declared in package.json and configured via Next.js, PostCSS, and Tailwind configurations.

```mermaid
graph LR
Pkg["package.json"]
NextCfg["next.config.ts"]
TailwindCfg["tailwind.config.ts"]
PostCSS["postcss.config.mjs"]
TS["tsconfig.json"]
Pkg --> NextCfg
Pkg --> TailwindCfg
Pkg --> PostCSS
Pkg --> TS
```

**Diagram sources**
- [package.json](file://web-widget/package.json)
- [next.config.ts](file://web-widget/next.config.ts)
- [tailwind.config.ts](file://web-widget/tailwind.config.ts)
- [postcss.config.mjs](file://web-widget/postcss.config.mjs)
- [tsconfig.json](file://web-widget/tsconfig.json)

**Section sources**
- [package.json](file://web-widget/package.json)
- [next.config.ts](file://web-widget/next.config.ts)
- [tailwind.config.ts](file://web-widget/tailwind.config.ts)
- [postcss.config.mjs](file://web-widget/postcss.config.mjs)
- [tsconfig.json](file://web-widget/tsconfig.json)

## Performance Considerations
- Streaming updates: Prefer server-sent events or WebSocket for real-time chat to minimize polling overhead
- Memoization: Use memoized selectors and stable callbacks in hooks to avoid unnecessary re-renders
- Lazy loading: Defer heavy computations until after initial render; leverage Next.js dynamic imports for large components
- Bundle size: Keep custom hooks and utilities modular; avoid bundling unused utilities
- Rendering: Virtualize long conversation lists; batch UI updates when merging new messages
- Network: Implement exponential backoff for reconnecting streams; cache frequently accessed metadata

## Troubleshooting Guide
Common issues and resolutions:
- Authentication loops: Verify auth shell logic and route transitions; ensure onboarding state is persisted and respected
- Real-time updates not appearing: Check stream initialization and error handling in the conversation stream hook; confirm backend connectivity
- WhatsApp status not updating: Validate event parsing and status computation; ensure the event stream hook is subscribed
- Styling inconsistencies: Confirm Tailwind configuration and PostCSS pipeline; check for conflicting global styles
- Build errors: Review TypeScript strictness and module resolution; ensure all dependencies are installed

**Section sources**
- [app/auth/_components/auth-shell.tsx](file://web-widget/app/auth/_components/auth-shell.tsx)
- [app/auth/_components/auth-route-transition.tsx](file://web-widget/app/auth/_components/auth-route-transition.tsx)
- [app/dashboard/customers/hooks/useConversationStream.ts](file://web-widget/app/dashboard/customers/hooks/useConversationStream.ts)
- [hooks/useWhatsAppEventStream.ts](file://web-widget/hooks/useWhatsAppEventStream.ts)
- [hooks/useWhatsAppStatus.ts](file://web-widget/hooks/useWhatsAppStatus.ts)
- [tailwind.config.ts](file://web-widget/tailwind.config.ts)
- [postcss.config.mjs](file://web-widget/postcss.config.mjs)
- [tsconfig.json](file://web-widget/tsconfig.json)

## Conclusion
The Web Widget implements a robust dual-application frontend with a secure admin dashboard and a customer-facing chat interface. Its architecture leverages Next.js App Router, TypeScript, custom hooks for API and real-time updates, and Tailwind CSS for responsive design. The solution supports authentication flows, real-time chat, and WhatsApp connectivity status, with clear patterns for performance and maintainability.

## Appendices

### Usage Examples

- Admin dashboard
  - Access the dashboard after successful login; navigate to overview, products, settings, and personalization pages
  - Use the overview hook to display KPIs and status cards
  - Manage customer conversations via the customers page; rely on the conversation stream hook for live updates

- Customer chat widget
  - Embed the customer management page within your site; ensure the chat interface is visible and responsive
  - Use the WhatsApp connection card to inform users about connectivity status
  - Leverage conversation utilities for consistent rendering and formatting

**Section sources**
- [app/dashboard/layout.tsx](file://web-widget/app/dashboard/layout.tsx)
- [app/dashboard/page.tsx](file://web-widget/app/dashboard/page.tsx)
- [app/dashboard/customers/page.tsx](file://web-widget/app/dashboard/customers/page.tsx)
- [components/WhatsAppConnexionCard.tsx](file://web-widget/components/WhatsAppConnexionCard.tsx)
- [hooks/useDashboardOverview.ts](file://web-widget/hooks/useDashboardOverview.ts)
- [hooks/useWhatsAppStatus.ts](file://web-widget/hooks/useWhatsAppStatus.ts)
- [hooks/useWhatsAppEventStream.ts](file://web-widget/hooks/useWhatsAppEventStream.ts)