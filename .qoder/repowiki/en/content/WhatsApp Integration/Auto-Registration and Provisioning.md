# Auto-Registration and Provisioning

<cite>
**Referenced Files in This Document**
- [WhatsAppProvisioningService.java](file://api-gateway/src/main/java/com/smarttijara/auth/WhatsAppProvisioningService.java)
- [EvolutionOnboardingClient.java](file://api-gateway/src/main/java/com/smarttijara/auth/EvolutionOnboardingClient.java)
- [EvolutionInstanceWebhookConfigurer.java](file://api-gateway/src/main/java/com/smarttijara/auth/EvolutionInstanceWebhookConfigurer.java)
- [WhatsAppOnboardingController.java](file://api-gateway/src/main/java/com/smarttijara/auth/WhatsAppOnboardingController.java)
- [AuthController.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java)
- [AuthService.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java)
- [WhatsAppRedisStatePublisher.java](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java)
- [EvolutionApiProperties.java](file://api-gateway/src/main/java/com/smarttijara/config/EvolutionApiProperties.java)
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [AuthDTOs.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthDTOs.java)
- [EvolutionInstanceAlreadyConnectedException.java](file://api-gateway/src/main/java/com/smarttijara/auth/EvolutionInstanceAlreadyConnectedException.java)
- [WhatsAppConnexionCard.tsx](file://web-widget/components/WhatsAppConnexionCard.tsx)
- [useWhatsAppStatus.ts](file://web-widget/hooks/useWhatsAppStatus.ts)
- [whatsappConnectivity.ts](file://web-widget/lib/whatsappConnectivity.ts)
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
This document explains the auto-registration and provisioning system for WhatsApp instances powered by the Evolution API. It covers the automated lifecycle of a WhatsApp instance, including QR code generation, device pairing, and activation. It documents the services involved, their responsibilities, and how they integrate with the broader authentication and onboarding system. Practical workflows, scanning instructions, connection verification, troubleshooting, and multi-instance considerations are included.

## Project Structure
The provisioning system spans backend services and frontend UI components:
- Backend Java services orchestrate instance creation, QR retrieval, webhook synchronization, and state publication.
- Frontend React components render QR codes, manage polling intervals, and reflect connection status.

```mermaid
graph TB
subgraph "Backend"
A["AuthService"]
B["WhatsAppProvisioningService"]
C["EvolutionOnboardingClient"]
D["EvolutionInstanceWebhookConfigurer"]
E["WhatsAppRedisStatePublisher"]
F["AuthController"]
G["WhatsAppOnboardingController"]
end
subgraph "Frontend"
H["WhatsAppConnexionCard.tsx"]
I["useWhatsAppStatus.ts"]
J["whatsappConnectivity.ts"]
end
subgraph "External"
K["Evolution API"]
L["Redis"]
end
F --> A
G --> A
A --> B
B --> C
B --> D
B --> E
D --> K
C --> K
E --> L
H --> I
I --> J
```

**Diagram sources**
- [AuthService.java:1-288](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java#L1-L288)
- [WhatsAppProvisioningService.java:1-270](file://api-gateway/src/main/java/com/smarttijara/auth/WhatsAppProvisioningService.java#L1-L270)
- [EvolutionOnboardingClient.java:1-476](file://api-gateway/src/main/java/com/smarttijara/auth/EvolutionOnboardingClient.java#L1-L476)
- [EvolutionInstanceWebhookConfigurer.java:1-108](file://api-gateway/src/main/java/com/smarttijara/auth/EvolutionInstanceWebhookConfigurer.java#L1-L108)
- [WhatsAppRedisStatePublisher.java:1-316](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java#L1-L316)
- [AuthController.java:1-110](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L1-L110)
- [WhatsAppOnboardingController.java:1-48](file://api-gateway/src/main/java/com/smarttijara/auth/WhatsAppOnboardingController.java#L1-L48)
- [WhatsAppConnexionCard.tsx:1-119](file://web-widget/components/WhatsAppConnexionCard.tsx#L1-L119)
- [useWhatsAppStatus.ts:1-96](file://web-widget/hooks/useWhatsAppStatus.ts#L1-L96)
- [whatsappConnectivity.ts:1-50](file://web-widget/lib/whatsappConnectivity.ts#L1-L50)

**Section sources**
- [AuthService.java:54-124](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java#L54-L124)
- [application.yml:161-170](file://api-gateway/src/main/resources/application.yml#L161-L170)

## Core Components
- WhatsAppProvisioningService: Orchestrates provisioning with distributed locking, idempotent instance reuse, QR caching, and error handling.
- EvolutionOnboardingClient: Manages Evolution API calls for instance creation, QR retrieval, connection state checks, and webhook payload rendering.
- EvolutionInstanceWebhookConfigurer: Synchronizes instance webhook settings with the gateway.
- WhatsAppRedisStatePublisher: Publishes and persists onboarding state, QR codes, errors, and revision counters in Redis.
- AuthService: Coordinates registration, onboarding status queries, and triggers provisioning tasks.
- AuthController and WhatsAppOnboardingController: Expose endpoints for onboarding status and retry actions.
- Frontend components: Render QR codes, poll status, and guide users through scanning.

**Section sources**
- [WhatsAppProvisioningService.java:48-103](file://api-gateway/src/main/java/com/smarttijara/auth/WhatsAppProvisioningService.java#L48-L103)
- [EvolutionOnboardingClient.java:99-111](file://api-gateway/src/main/java/com/smarttijara/auth/EvolutionOnboardingClient.java#L99-L111)
- [EvolutionInstanceWebhookConfigurer.java:56-98](file://api-gateway/src/main/java/com/smarttijara/auth/EvolutionInstanceWebhookConfigurer.java#L56-L98)
- [WhatsAppRedisStatePublisher.java:130-192](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java#L130-L192)
- [AuthService.java:178-227](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java#L178-L227)
- [AuthController.java:89-101](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L89-L101)
- [WhatsAppOnboardingController.java:22-36](file://api-gateway/src/main/java/com/smarttijara/auth/WhatsAppOnboardingController.java#L22-L36)

## Architecture Overview
The provisioning pipeline integrates backend services and external systems:
- Registration initializes a seller and schedules provisioning asynchronously.
- Provisioning creates or reuses an instance, synchronizes webhooks, and stores QR codes in Redis.
- Frontend polls status and displays QR codes for user scanning.
- Webhooks from Evolution update connection state, clearing onboarding artifacts upon readiness.

```mermaid
sequenceDiagram
participant FE as "Frontend"
participant AC as "AuthController"
participant AS as "AuthService"
participant WPS as "WhatsAppProvisioningService"
participant EOC as "EvolutionOnboardingClient"
participant EWC as "EvolutionInstanceWebhookConfigurer"
participant WSP as "WhatsAppRedisStatePublisher"
participant EV as "Evolution API"
FE->>AC : "POST /api/auth/register"
AC->>AS : "register()"
AS->>AS : "create seller + set initial status"
AS->>WPS : "provisionSellerInstance(sellerId, instanceName)"
WPS->>WSP : "beginProvisioningUnlessReady()"
WPS->>EOC : "createInstance()/fetchQrCodeWithRetry()"
EOC->>EV : "POST /instance/create"
EV-->>EOC : "QR payload or instance"
EOC-->>WPS : "QR base64"
WPS->>EWC : "synchronizeInstanceWebhook()"
EWC->>EV : "POST /webhook/set/{instance}"
WPS->>WSP : "storeQrCodeUnlessReady()"
WSP-->>FE : "status=AWAITING_SCAN"
FE->>FE : "scan QR with WhatsApp"
EV-->>WSP : "webhook CONNECTION_UPDATE/READY"
WSP->>AS : "clear onboarding artifacts + evict cache"
AS-->>FE : "status=READY"
```

**Diagram sources**
- [AuthService.java:55-124](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java#L55-L124)
- [WhatsAppProvisioningService.java:117-176](file://api-gateway/src/main/java/com/smarttijara/auth/WhatsAppProvisioningService.java#L117-L176)
- [EvolutionOnboardingClient.java:99-111](file://api-gateway/src/main/java/com/smarttijara/auth/EvolutionOnboardingClient.java#L99-L111)
- [EvolutionInstanceWebhookConfigurer.java:56-98](file://api-gateway/src/main/java/com/smarttijara/auth/EvolutionInstanceWebhookConfigurer.java#L56-L98)
- [WhatsAppRedisStatePublisher.java:130-192](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java#L130-L192)

## Detailed Component Analysis

### WhatsAppProvisioningService
Responsibilities:
- Enforces multi-tab safety with a distributed lock and Redis-based state transitions.
- Resolves instance names via Redis → DB → default to avoid divergence.
- Reuses existing alive instances to prevent duplication and leaks.
- Stores QR codes with TTL and handles pre-existing connections.
- Marks failures with detailed messages and releases locks.

Key behaviors:
- Distributed lock acquisition and release using Redis SETNX with TTL.
- Idempotent reuse of existing instances via connection state checks.
- Three-tier instance name resolution to maintain consistency across tabs.
- Cleanup of orphaned instances prior to creating new ones.

```mermaid
flowchart TD
Start(["provisionSellerInstance"]) --> CheckReady["isReady?"]
CheckReady --> |Yes| End(["Skip"])
CheckReady --> |No| AcquireLock["acquireProvisioningLock()"]
AcquireLock --> |Fail| End
AcquireLock --> Begin["beginProvisioningUnlessReady()"]
Begin --> Name["resolveInstanceName()"]
Name --> Cleanup["cleanupOrphanedInstance()"]
Cleanup --> Alive{"isExistingInstanceAlive()"}
Alive --> |Yes| SyncWebhook["synchronizeInstanceWebhook()"]
SyncWebhook --> QRReuse["fetchQrCodeWithRetry()"]
QRReuse --> Store["storeQrCodeUnlessReady()"]
Alive --> |No| Exists{"instance exists?"}
Exists --> |Yes| Create["createInstance()"]
Exists --> |No| Fetch["fetchQrCodeWithRetry()"]
Create --> SyncWebhook
Fetch --> Store
Store --> End
```

**Diagram sources**
- [WhatsAppProvisioningService.java:48-103](file://api-gateway/src/main/java/com/smarttijara/auth/WhatsAppProvisioningService.java#L48-L103)
- [WhatsAppProvisioningService.java:117-176](file://api-gateway/src/main/java/com/smarttijara/auth/WhatsAppProvisioningService.java#L117-L176)
- [EvolutionOnboardingClient.java:113-116](file://api-gateway/src/main/java/com/smarttijara/auth/EvolutionOnboardingClient.java#L113-L116)

**Section sources**
- [WhatsAppProvisioningService.java:48-103](file://api-gateway/src/main/java/com/smarttijara/auth/WhatsAppProvisioningService.java#L48-L103)
- [WhatsAppProvisioningService.java:117-176](file://api-gateway/src/main/java/com/smarttijara/auth/WhatsAppProvisioningService.java#L117-L176)
- [WhatsAppProvisioningService.java:183-248](file://api-gateway/src/main/java/com/smarttijara/auth/WhatsAppProvisioningService.java#L183-L248)

### EvolutionOnboardingClient
Responsibilities:
- Creates instances and retrieves QR codes with retry logic.
- Detects already-connected instances and throws a dedicated exception.
- Renders QR payloads as base64 images when Evolution returns plain text codes.
- Schedules asynchronous deletions with exponential backoff and publishes recovery events.

Key behaviors:
- Retry loop for QR fetch with bounded attempts and delays.
- Robust QR extraction across multiple response shapes.
- Connection state probing to detect pre-existing connections.

```mermaid
flowchart TD
A["createInstance(instanceName)"] --> B["POST /instance/create"]
B --> C{"Has QR?"}
C --> |Yes| D["extractQrCodeBase64()"]
C --> |No| E["fetchQrCodeWithRetry()"]
E --> F["GET /instance/connect/{instanceName} (loop)"]
F --> G{"Connected?"}
G --> |Yes| H["throw AlreadyConnectedException"]
G --> |No| I["return QR base64"]
D --> J["renderQrPayloadAsBase64()"]
J --> I
```

**Diagram sources**
- [EvolutionOnboardingClient.java:99-111](file://api-gateway/src/main/java/com/smarttijara/auth/EvolutionOnboardingClient.java#L99-L111)
- [EvolutionOnboardingClient.java:242-274](file://api-gateway/src/main/java/com/smarttijara/auth/EvolutionOnboardingClient.java#L242-L274)
- [EvolutionOnboardingClient.java:344-417](file://api-gateway/src/main/java/com/smarttijara/auth/EvolutionOnboardingClient.java#L344-L417)

**Section sources**
- [EvolutionOnboardingClient.java:99-111](file://api-gateway/src/main/java/com/smarttijara/auth/EvolutionOnboardingClient.java#L99-L111)
- [EvolutionOnboardingClient.java:242-274](file://api-gateway/src/main/java/com/smarttijara/auth/EvolutionOnboardingClient.java#L242-L274)
- [EvolutionOnboardingClient.java:313-330](file://api-gateway/src/main/java/com/smarttijara/auth/EvolutionOnboardingClient.java#L313-L330)

### EvolutionInstanceWebhookConfigurer
Responsibilities:
- Pushes webhook configuration to Evolution instances, including events and authentication headers.
- Conditionally auto-registers webhooks based on configuration.

Behavior:
- Builds webhook URL from gateway properties and attaches a secret header.
- Logs warnings on rejection and ignores non-recoverable exceptions.

**Section sources**
- [EvolutionInstanceWebhookConfigurer.java:56-98](file://api-gateway/src/main/java/com/smarttijara/auth/EvolutionInstanceWebhookConfigurer.java#L56-L98)
- [application.yml:167-169](file://api-gateway/src/main/resources/application.yml#L167-L169)

### WhatsAppRedisStatePublisher
Responsibilities:
- Atomic state transitions and artifact management in Redis.
- Publishes revisioned events to channels for real-time UI updates.
- Clears onboarding artifacts and evicts caches after database commits.

Key scripts:
- SET_STATUS_UNLESS_READY_SCRIPT: Guard against overwriting READY state.
- STORE_QR_UNLESS_READY_SCRIPT: Atomically set QR and timestamps.
- MARK_FAILED_UNLESS_READY_SCRIPT: Record failure details.
- MARK_CONNECTED_SCRIPT: Clear artifacts and mark READY.

**Section sources**
- [WhatsAppRedisStatePublisher.java:130-192](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java#L130-L192)
- [WhatsAppRedisStatePublisher.java:194-214](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java#L194-L214)
- [WhatsAppRedisStatePublisher.java:241-272](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java#L241-L272)

### AuthService and Controllers
Responsibilities:
- AuthService manages registration, sets initial Redis state, and triggers provisioning.
- AuthController and WhatsAppOnboardingController expose endpoints for onboarding status and retries.
- Onboarding status resolves from Redis cache or DB, with fallbacks for expired QRs and disconnected states.

**Section sources**
- [AuthService.java:55-124](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java#L55-L124)
- [AuthService.java:178-227](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java#L178-L227)
- [AuthController.java:89-101](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java#L89-L101)
- [WhatsAppOnboardingController.java:22-36](file://api-gateway/src/main/java/com/smarttijara/auth/WhatsAppOnboardingController.java#L22-L36)

### Frontend Integration
Responsibilities:
- WhatsAppConnexionCard renders QR codes and guidance for scanning.
- useWhatsAppStatus polls backend for status and adjusts polling interval based on connectivity.
- whatsappConnectivity utilities format QR images and derive status messages.

**Section sources**
- [WhatsAppConnexionCard.tsx:32-119](file://web-widget/components/WhatsAppConnexionCard.tsx#L32-L119)
- [useWhatsAppStatus.ts:35-73](file://web-widget/hooks/useWhatsAppStatus.ts#L35-L73)
- [whatsappConnectivity.ts:14-50](file://web-widget/lib/whatsappConnectivity.ts#L14-L50)

## Dependency Analysis
- WhatsAppProvisioningService depends on:
  - EvolutionOnboardingClient for API interactions.
  - EvolutionInstanceWebhookConfigurer for webhook synchronization.
  - WhatsAppRedisStatePublisher for state persistence and events.
  - SellerRepository for instance name resolution and status checks.
- EvolutionOnboardingClient depends on:
  - EvolutionApiProperties for base URL, API key, and timeouts.
  - ObjectMapper for error parsing.
  - ScheduledExecutorService for asynchronous deletions.
- EvolutionInstanceWebhookConfigurer depends on:
  - EvolutionApiProperties and EvolutionWebhookGatewayProperties for configuration.
- WhatsAppRedisStatePublisher depends on:
  - StringRedisTemplate and Lua scripts for atomic operations.
- Frontend components depend on:
  - useWhatsAppStatus and whatsappConnectivity for data and presentation.

```mermaid
graph LR
WPS["WhatsAppProvisioningService"] --> EOC["EvolutionOnboardingClient"]
WPS --> EWC["EvolutionInstanceWebhookConfigurer"]
WPS --> WSP["WhatsAppRedisStatePublisher"]
EOC --> EAP["EvolutionApiProperties"]
EWC --> EAP
EWC --> EWGP["EvolutionWebhookGatewayProperties"]
WSP --> RT["StringRedisTemplate"]
```

**Diagram sources**
- [WhatsAppProvisioningService.java:42-46](file://api-gateway/src/main/java/com/smarttijara/auth/WhatsAppProvisioningService.java#L42-L46)
- [EvolutionOnboardingClient.java:61-64](file://api-gateway/src/main/java/com/smarttijara/auth/EvolutionOnboardingClient.java#L61-L64)
- [EvolutionInstanceWebhookConfigurer.java:34-36](file://api-gateway/src/main/java/com/smarttijara/auth/EvolutionInstanceWebhookConfigurer.java#L34-L36)
- [EvolutionApiProperties.java:11-18](file://api-gateway/src/main/java/com/smarttijara/config/EvolutionApiProperties.java#L11-L18)
- [application.yml:161-170](file://api-gateway/src/main/resources/application.yml#L161-L170)

**Section sources**
- [EvolutionApiProperties.java:11-18](file://api-gateway/src/main/java/com/smarttijara/config/EvolutionApiProperties.java#L11-L18)
- [application.yml:161-170](file://api-gateway/src/main/resources/application.yml#L161-L170)

## Performance Considerations
- Asynchronous provisioning: Provisioning runs off the main request thread to avoid blocking registration.
- Distributed locking: Prevents redundant instance creation across tabs and mitigates race conditions.
- Atomic Redis operations: Lua scripts ensure consistent state transitions and artifact updates.
- Retry and backoff: QR fetch retries with fixed delays reduce transient API failures.
- Polling intervals: Frontend adapts polling frequency based on connection state to balance responsiveness and load.

[No sources needed since this section provides general guidance]

## Troubleshooting Guide
Common scenarios and resolutions:
- QR code expired: The system detects missing QR when status is AWAITING_SCAN and resets to PENDING_ONBOARDING to regenerate the QR.
- Instance already connected: A dedicated exception short-circuits provisioning and marks the instance READY.
- Provisioning failure: Errors are captured with detailed messages and stored until the instance becomes READY.
- Disconnected state: The UI prompts for retry; the backend resets state and restarts provisioning.
- Orphaned instances: Synchronous cleanup removes stale instances before creating new ones.

Operational tips:
- Verify Evolution API connectivity and credentials.
- Ensure webhook auto-registration is enabled if relying on webhooks for activation.
- Monitor Redis availability for state persistence and event publishing.
- Confirm frontend polling and SSE channels are functioning for real-time updates.

**Section sources**
- [AuthService.java:196-211](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java#L196-L211)
- [EvolutionOnboardingClient.java:230-240](file://api-gateway/src/main/java/com/smarttijara/auth/EvolutionOnboardingClient.java#L230-L240)
- [WhatsAppProvisioningService.java:78-102](file://api-gateway/src/main/java/com/smarttijara/auth/WhatsAppProvisioningService.java#L78-L102)
- [EvolutionInstanceAlreadyConnectedException.java:1-12](file://api-gateway/src/main/java/com/smarttijara/auth/EvolutionInstanceAlreadyConnectedException.java#L1-L12)

## Conclusion
The provisioning system combines robust backend orchestration with resilient frontend UX to deliver a seamless WhatsApp onboarding experience. Through distributed locking, idempotent instance reuse, and atomic state management, it minimizes conflicts and improves reliability. The integration with Evolution’s API and webhooks ensures timely activation and real-time updates, while the frontend provides clear guidance and feedback throughout the process.

[No sources needed since this section summarizes without analyzing specific files]

## Appendices

### Practical Workflows and Examples
- Registration and initial provisioning:
  - The registration endpoint initializes seller data, sets status, and triggers asynchronous provisioning.
  - Example path: [AuthService.java:55-124](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java#L55-L124)
- QR code scanning:
  - The frontend displays QR codes and guides users to scan from their phones.
  - Example path: [WhatsAppConnexionCard.tsx:32-119](file://web-widget/components/WhatsAppConnexionCard.tsx#L32-L119)
- Instance connection verification:
  - After scanning, webhooks update the connection state; the system clears onboarding artifacts and marks READY.
  - Example path: [WhatsAppRedisStatePublisher.java:241-272](file://api-gateway/src/main/java/com/smarttijara/webhook/WhatsAppRedisStatePublisher.java#L241-L272)

### Multi-Instance Management
- Instance naming:
  - Uses a deterministic prefix plus seller ID to ensure uniqueness and consistency.
  - Example path: [AuthService.java:74](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java#L74)
- Orphaned instance cleanup:
  - Removes stale instances before creating new ones to prevent memory leaks.
  - Example path: [WhatsAppProvisioningService.java:234-248](file://api-gateway/src/main/java/com/smarttijara/auth/WhatsAppProvisioningService.java#L234-L248)

### Authentication and Onboarding Integration
- Status tracking:
  - Onboarding status is resolved from Redis cache or DB with fallbacks for stale QRs and disconnected states.
  - Example path: [AuthService.java:178-212](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java#L178-L212)
- Retry mechanism:
  - Users can retry onboarding; the backend resets state and restarts provisioning.
  - Example path: [AuthService.java:214-227](file://api-gateway/src/main/java/com/smarttijara/auth/AuthService.java#L214-L227)