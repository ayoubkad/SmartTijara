# Personalization & Settings

<cite>
**Referenced Files in This Document**
- [web-widget/app/dashboard/personalization/page.tsx](file://web-widget/app/dashboard/personalization/page.tsx)
- [web-widget/app/dashboard/settings/page.tsx](file://web-widget/app/dashboard/settings/page.tsx)
- [web-widget/lib/api.ts](file://web-widget/lib/api.ts)
- [api-gateway/src/main/java/com/smarttijara/auth/AuthController.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java)
- [api-gateway/src/main/java/com/smarttijara/auth/SellerService.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerService.java)
- [api-gateway/src/main/java/com/smarttijara/auth/SellerPersistenceService.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerPersistenceService.java)
- [api-gateway/src/main/java/com/smarttijara/auth/SellerRepository.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerRepository.java)
- [api-gateway/src/main/java/com/smarttijara/auth/UpdatePromptRequest.java](file://api-gateway/src/main/java/com/smarttijara/auth/UpdatePromptRequest.java)
- [api-gateway/src/main/resources/db/migration/V10__add_seller_custom_prompt.sql](file://api-gateway/src/main/resources/db/migration/V10__add_seller_custom_prompt.sql)
- [ai-service/app/main.py](file://ai-service/app/main.py)
- [ai-service/app/chat_worker.py](file://ai-service/app/chat_worker.py)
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
This document covers the Personalization and Settings sections of the SmartTijara platform. It explains how sellers customize AI agent behavior via personalized prompts, manage business profile settings, and configure integrations. It also documents the AI prompt customization interface, real-time feedback, validation, and the backend integration for saving and retrieving settings. The goal is to provide a clear understanding of the frontend implementation, backend services, and the end-to-end workflows that power AI customization and business configuration.

## Project Structure
The Personalization and Settings features span the Next.js frontend under the web-widget module and the Spring Boot API gateway for backend services. The AI service consumes the seller’s custom prompt to tailor agent behavior.

```mermaid
graph TB
subgraph "Frontend (Next.js)"
WP["web-widget/app/dashboard/personalization/page.tsx"]
WS["web-widget/app/dashboard/settings/page.tsx"]
WA["web-widget/lib/api.ts"]
end
subgraph "Backend (API Gateway)"
AC["api-gateway/src/main/java/com/smarttijara/auth/AuthController.java"]
SS["api-gateway/src/main/java/com/smarttijara/auth/SellerService.java"]
SPR["api-gateway/src/main/java/com/smarttijara/auth/SellerPersistenceService.java"]
SR["api-gateway/src/main/java/com/smarttijara/auth/SellerRepository.java"]
UPR["api-gateway/src/main/java/com/smarttijara/auth/UpdatePromptRequest.java"]
end
subgraph "AI Service"
AIM["ai-service/app/main.py"]
ACW["ai-service/app/chat_worker.py"]
end
WP --> WA
WS --> WA
WA --> AC
AC --> SS
SS --> SPR
SPR --> SR
SS --> UPR
ACW --> AIM
ACW --> SS
```

**Diagram sources**
- [web-widget/app/dashboard/personalization/page.tsx:1-120](file://web-widget/app/dashboard/personalization/page.tsx#L1-L120)
- [web-widget/app/dashboard/settings/page.tsx:1-120](file://web-widget/app/dashboard/settings/page.tsx#L1-L120)
- [web-widget/lib/api.ts](file://web-widget/lib/api.ts)
- [api-gateway/src/main/java/com/smarttijara/auth/AuthController.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java)
- [api-gateway/src/main/java/com/smarttijara/auth/SellerService.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerService.java)
- [api-gateway/src/main/java/com/smarttijara/auth/SellerPersistenceService.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerPersistenceService.java)
- [api-gateway/src/main/java/com/smarttijara/auth/SellerRepository.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerRepository.java)
- [api-gateway/src/main/java/com/smarttijara/auth/UpdatePromptRequest.java](file://api-gateway/src/main/java/com/smarttijara/auth/UpdatePromptRequest.java)
- [ai-service/app/main.py:142-150](file://ai-service/app/main.py#L142-L150)
- [ai-service/app/chat_worker.py:677-703](file://ai-service/app/chat_worker.py#L677-L703)

**Section sources**
- [web-widget/app/dashboard/personalization/page.tsx:1-120](file://web-widget/app/dashboard/personalization/page.tsx#L1-L120)
- [web-widget/app/dashboard/settings/page.tsx:1-120](file://web-widget/app/dashboard/settings/page.tsx#L1-L120)
- [web-widget/lib/api.ts](file://web-widget/lib/api.ts)
- [api-gateway/src/main/java/com/smarttijara/auth/AuthController.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java)
- [api-gateway/src/main/java/com/smarttijara/auth/SellerService.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerService.java)
- [api-gateway/src/main/java/com/smarttijara/auth/SellerPersistenceService.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerPersistenceService.java)
- [api-gateway/src/main/java/com/smarttijara/auth/SellerRepository.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerRepository.java)
- [api-gateway/src/main/java/com/smarttijara/auth/UpdatePromptRequest.java](file://api-gateway/src/main/java/com/smarttijara/auth/UpdatePromptRequest.java)
- [ai-service/app/main.py:142-150](file://ai-service/app/main.py#L142-L150)
- [ai-service/app/chat_worker.py:677-703](file://ai-service/app/chat_worker.py#L677-L703)

## Core Components
- Personalization Page: Loads and saves a seller’s custom AI prompt, validates length, and shows success/error messages.
- Settings Page: Manages business profile and related preferences, integrates with external services (e.g., WhatsApp), and displays formatted phone numbers.
- API Layer: Exposes endpoints for prompt retrieval and updates, and supports profile operations.
- AI Service: Consumes the custom prompt to shape agent behavior during conversations.

**Section sources**
- [web-widget/app/dashboard/personalization/page.tsx:15-120](file://web-widget/app/dashboard/personalization/page.tsx#L15-L120)
- [web-widget/app/dashboard/settings/page.tsx:19-120](file://web-widget/app/dashboard/settings/page.tsx#L19-L120)
- [web-widget/lib/api.ts](file://web-widget/lib/api.ts)
- [api-gateway/src/main/java/com/smarttijara/auth/AuthController.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java)
- [api-gateway/src/main/java/com/smarttijara/auth/SellerService.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerService.java)
- [ai-service/app/main.py:142-150](file://ai-service/app/main.py#L142-L150)

## Architecture Overview
The Personalization and Settings features follow a layered architecture:
- Frontend Next.js pages call shared API utilities.
- API gateway exposes REST endpoints secured by authentication.
- Business logic resides in services backed by repositories and persistence.
- AI service consumes persisted seller settings to personalize agent behavior.

```mermaid
sequenceDiagram
participant UI as "Personalization Page<br/>page.tsx"
participant API as "API Utility<br/>lib/api.ts"
participant GW as "AuthController<br/>AuthController.java"
participant SVC as "SellerService<br/>SellerService.java"
participant PS as "SellerPersistenceService<br/>SellerPersistenceService.java"
participant DB as "SellerRepository<br/>SellerRepository.java"
UI->>API : GET /api/auth/prompt
API->>GW : GET /api/auth/prompt
GW->>SVC : fetchCustomPrompt(sellerId)
SVC->>PS : retrieve custom prompt
PS->>DB : SELECT customPrompt
DB-->>PS : customPrompt
PS-->>SVC : customPrompt
SVC-->>GW : PromptResponse
GW-->>API : 200 OK
API-->>UI : PromptResponse
UI->>API : PUT /api/auth/prompt {customPrompt}
API->>GW : PUT /api/auth/prompt
GW->>SVC : updateCustomPrompt(sellerId, customPrompt)
SVC->>PS : persist custom prompt
PS->>DB : UPDATE customPrompt
DB-->>PS : OK
PS-->>SVC : OK
SVC-->>GW : OK
GW-->>API : 200 OK
API-->>UI : Success
```

**Diagram sources**
- [web-widget/app/dashboard/personalization/page.tsx:24-77](file://web-widget/app/dashboard/personalization/page.tsx#L24-L77)
- [web-widget/lib/api.ts](file://web-widget/lib/api.ts)
- [api-gateway/src/main/java/com/smarttijara/auth/AuthController.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java)
- [api-gateway/src/main/java/com/smarttijara/auth/SellerService.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerService.java)
- [api-gateway/src/main/java/com/smarttijara/auth/SellerPersistenceService.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerPersistenceService.java)
- [api-gateway/src/main/java/com/smarttijara/auth/SellerRepository.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerRepository.java)

## Detailed Component Analysis

### Personalization Page Implementation
The Personalization page enables sellers to:
- Load the current custom prompt on mount.
- Edit the prompt with live validation for maximum length.
- Save the prompt with optimistic UI feedback and error handling.
- Display loading, success, and validation states.

Key behaviors:
- Initial load triggers a GET to the prompt endpoint.
- Real-time validation enforces a maximum character limit.
- Save operation sends a PUT with the updated prompt and shows success or error messaging.

```mermaid
flowchart TD
Start(["Open Personalization Page"]) --> Load["Fetch Prompt<br/>GET /api/auth/prompt"]
Load --> Display["Render Textarea with Current Prompt"]
Display --> Edit{"User Edits Prompt?"}
Edit --> |Yes| Validate["Validate Length <= 2000"]
Validate --> |Invalid| ShowErr["Show Validation Error"]
Validate --> |Valid| Ready["Ready to Save"]
Edit --> |No| Wait["Await Action"]
Ready --> Save["PUT /api/auth/prompt"]
Save --> Success["Show Success Message"]
Save --> Error["Show Error Message"]
ShowErr --> Edit
Success --> Edit
Error --> Edit
```

**Diagram sources**
- [web-widget/app/dashboard/personalization/page.tsx:24-77](file://web-widget/app/dashboard/personalization/page.tsx#L24-L77)
- [web-widget/lib/api.ts](file://web-widget/lib/api.ts)

**Section sources**
- [web-widget/app/dashboard/personalization/page.tsx:15-120](file://web-widget/app/dashboard/personalization/page.tsx#L15-L120)
- [web-widget/lib/api.ts](file://web-widget/lib/api.ts)

### Settings Page Architecture
The Settings page manages:
- Business profile data (name, personal phone).
- Authentication-related updates (current password).
- Integration connectivity (e.g., WhatsApp).
- Formatted phone number display for better UX.

It uses a shared API utility for network operations and transitions for improved rendering performance.

```mermaid
sequenceDiagram
participant UI as "Settings Page<br/>page.tsx"
participant API as "API Utility<br/>lib/api.ts"
participant GW as "AuthController<br/>AuthController.java"
participant SVC as "SellerService<br/>SellerService.java"
UI->>API : GET /api/auth/profile
API->>GW : GET /api/auth/profile
GW->>SVC : getSellerProfile(sellerId)
SVC-->>GW : ProfileResponse
GW-->>API : 200 OK
API-->>UI : ProfileResponse
UI->>API : PUT /api/auth/profile {UpdateProfileRequest}
API->>GW : PUT /api/auth/profile
GW->>SVC : updateProfile(sellerId, request)
SVC-->>GW : ProfileResponse
GW-->>API : 200 OK
API-->>UI : ProfileResponse
```

**Diagram sources**
- [web-widget/app/dashboard/settings/page.tsx:19-120](file://web-widget/app/dashboard/settings/page.tsx#L19-L120)
- [web-widget/lib/api.ts](file://web-widget/lib/api.ts)
- [api-gateway/src/main/java/com/smarttijara/auth/AuthController.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java)
- [api-gateway/src/main/java/com/smarttijara/auth/SellerService.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerService.java)

**Section sources**
- [web-widget/app/dashboard/settings/page.tsx:19-120](file://web-widget/app/dashboard/settings/page.tsx#L19-L120)
- [web-widget/lib/api.ts](file://web-widget/lib/api.ts)

### AI Prompt Customization Interface
The AI prompt customization interface allows sellers to:
- Enter instructions that guide the AI agent’s tone, behavior, and priorities.
- See immediate validation feedback.
- Persist changes that are consumed by the AI service.

The AI service composes a system prompt that includes the seller’s custom instructions alongside contextual store information.

```mermaid
classDiagram
class PersonalizationPage {
+loadPrompt()
+handleChange()
+handleSave()
+validationError
+success
+error
}
class APIService {
+get(path)
+put(path, payload)
}
class AuthController {
+getPrompt()
+updatePrompt()
}
class SellerService {
+fetchCustomPrompt()
+updateCustomPrompt()
}
class SellerPersistenceService {
+retrieveCustomPrompt()
+persistCustomPrompt()
}
class SellerRepository {
+selectCustomPrompt()
+updateCustomPrompt()
}
class AIService {
+get_system_prompt()
+chat_worker()
}
PersonalizationPage --> APIService : "uses"
APIService --> AuthController : "calls"
AuthController --> SellerService : "delegates"
SellerService --> SellerPersistenceService : "uses"
SellerPersistenceService --> SellerRepository : "persists"
AIService --> SellerService : "consumes"
AIService --> PersonalizationPage : "uses customPrompt"
```

**Diagram sources**
- [web-widget/app/dashboard/personalization/page.tsx:24-77](file://web-widget/app/dashboard/personalization/page.tsx#L24-L77)
- [web-widget/lib/api.ts](file://web-widget/lib/api.ts)
- [api-gateway/src/main/java/com/smarttijara/auth/AuthController.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java)
- [api-gateway/src/main/java/com/smarttijara/auth/SellerService.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerService.java)
- [api-gateway/src/main/java/com/smarttijara/auth/SellerPersistenceService.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerPersistenceService.java)
- [api-gateway/src/main/java/com/smarttijara/auth/SellerRepository.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerRepository.java)
- [ai-service/app/main.py:142-150](file://ai-service/app/main.py#L142-L150)
- [ai-service/app/chat_worker.py:677-703](file://ai-service/app/chat_worker.py#L677-L703)

**Section sources**
- [web-widget/app/dashboard/personalization/page.tsx:15-120](file://web-widget/app/dashboard/personalization/page.tsx#L15-L120)
- [api-gateway/src/main/java/com/smarttijara/auth/UpdatePromptRequest.java:1-8](file://api-gateway/src/main/java/com/smarttijara/auth/UpdatePromptRequest.java#L1-L8)
- [api-gateway/src/main/resources/db/migration/V10__add_seller_custom_prompt.sql](file://api-gateway/src/main/resources/db/migration/V10__add_seller_custom_prompt.sql)
- [ai-service/app/main.py:142-150](file://ai-service/app/main.py#L142-L150)
- [ai-service/app/chat_worker.py:677-703](file://ai-service/app/chat_worker.py#L677-L703)

### Business Settings Management
Business settings include:
- Company/business name and contact details.
- Operational preferences exposed via the profile API.
- Integration cards for connectivity (e.g., WhatsApp).

The frontend handles formatting for phone numbers and coordinates with backend services for persistence.

**Section sources**
- [web-widget/app/dashboard/settings/page.tsx:19-120](file://web-widget/app/dashboard/settings/page.tsx#L19-L120)
- [web-widget/lib/api.ts](file://web-widget/lib/api.ts)

### Real-Time Preview and Validation
- Real-time validation prevents oversized prompts and immediately surfaces errors.
- Success and error notifications provide clear feedback after save attempts.
- The AI service consumes the latest prompt to influence agent behavior, enabling a form of real-time preview effect during conversations.

**Section sources**
- [web-widget/app/dashboard/personalization/page.tsx:42-77](file://web-widget/app/dashboard/personalization/page.tsx#L42-L77)
- [ai-service/app/chat_worker.py:677-703](file://ai-service/app/chat_worker.py#L677-L703)

### Backend Integration for Saving and Retrieving Settings
- AuthController exposes endpoints for prompt retrieval and updates.
- SellerService orchestrates domain logic and delegates persistence to SellerPersistenceService.
- SellerPersistenceService interacts with SellerRepository to read/write custom prompts.
- UpdatePromptRequest enforces a maximum length constraint at the API boundary.

**Section sources**
- [api-gateway/src/main/java/com/smarttijara/auth/AuthController.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java)
- [api-gateway/src/main/java/com/smarttijara/auth/SellerService.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerService.java)
- [api-gateway/src/main/java/com/smarttijara/auth/SellerPersistenceService.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerPersistenceService.java)
- [api-gateway/src/main/java/com/smarttijara/auth/SellerRepository.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerRepository.java)
- [api-gateway/src/main/java/com/smarttijara/auth/UpdatePromptRequest.java:1-8](file://api-gateway/src/main/java/com/smarttijara/auth/UpdatePromptRequest.java#L1-L8)
- [api-gateway/src/main/resources/db/migration/V10__add_seller_custom_prompt.sql](file://api-gateway/src/main/resources/db/migration/V10__add_seller_custom_prompt.sql)

## Dependency Analysis
The Personalization and Settings features exhibit low coupling and clear separation of concerns:
- Frontend pages depend on a shared API utility for HTTP operations.
- API gateway controllers delegate to services, which encapsulate persistence.
- AI service depends on seller settings to personalize prompts.

```mermaid
graph LR
UI_P["Personalization Page<br/>page.tsx"] --> API["API Utility<br/>lib/api.ts"]
UI_S["Settings Page<br/>page.tsx"] --> API
API --> CTRL["AuthController<br/>AuthController.java"]
CTRL --> SVC["SellerService<br/>SellerService.java"]
SVC --> PERS["SellerPersistenceService<br/>SellerPersistenceService.java"]
PERS --> REPO["SellerRepository<br/>SellerRepository.java"]
AI["AI Service<br/>ai-service/app/main.py"] --> SVC
AI --> CW["Chat Worker<br/>chat_worker.py"]
```

**Diagram sources**
- [web-widget/app/dashboard/personalization/page.tsx:1-120](file://web-widget/app/dashboard/personalization/page.tsx#L1-L120)
- [web-widget/app/dashboard/settings/page.tsx:1-120](file://web-widget/app/dashboard/settings/page.tsx#L1-L120)
- [web-widget/lib/api.ts](file://web-widget/lib/api.ts)
- [api-gateway/src/main/java/com/smarttijara/auth/AuthController.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java)
- [api-gateway/src/main/java/com/smarttijara/auth/SellerService.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerService.java)
- [api-gateway/src/main/java/com/smarttijara/auth/SellerPersistenceService.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerPersistenceService.java)
- [api-gateway/src/main/java/com/smarttijara/auth/SellerRepository.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerRepository.java)
- [ai-service/app/main.py:142-150](file://ai-service/app/main.py#L142-L150)
- [ai-service/app/chat_worker.py:677-703](file://ai-service/app/chat_worker.py#L677-L703)

**Section sources**
- [web-widget/app/dashboard/personalization/page.tsx:1-120](file://web-widget/app/dashboard/personalization/page.tsx#L1-L120)
- [web-widget/app/dashboard/settings/page.tsx:1-120](file://web-widget/app/dashboard/settings/page.tsx#L1-L120)
- [web-widget/lib/api.ts](file://web-widget/lib/api.ts)
- [api-gateway/src/main/java/com/smarttijara/auth/AuthController.java](file://api-gateway/src/main/java/com/smarttijara/auth/AuthController.java)
- [api-gateway/src/main/java/com/smarttijara/auth/SellerService.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerService.java)
- [api-gateway/src/main/java/com/smarttijara/auth/SellerPersistenceService.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerPersistenceService.java)
- [api-gateway/src/main/java/com/smarttijara/auth/SellerRepository.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerRepository.java)
- [ai-service/app/main.py:142-150](file://ai-service/app/main.py#L142-L150)
- [ai-service/app/chat_worker.py:677-703](file://ai-service/app/chat_worker.py#L677-L703)

## Performance Considerations
- Debounce or throttle frequent validation feedback to reduce re-renders.
- Use optimistic UI for saves with rollback on failure to improve perceived responsiveness.
- Cache recent prompts locally to minimize repeated network calls.
- Keep prompt length bounded to avoid heavy LLM payloads and reduce latency.

## Troubleshooting Guide
Common issues and resolutions:
- Prompt too long: The UI enforces a maximum length and shows a validation error. Trim the prompt to meet the limit.
- Save failures: Network errors or server-side validation failures surface as error messages. Retry after checking credentials and connection.
- Load failures: On initial load, errors are shown with details from the backend. Verify authentication and endpoint availability.
- Phone formatting: Use the provided formatting helper for display; ensure international numbers are normalized before persistence.

**Section sources**
- [web-widget/app/dashboard/personalization/page.tsx:42-77](file://web-widget/app/dashboard/personalization/page.tsx#L42-L77)
- [web-widget/app/dashboard/settings/page.tsx:31-39](file://web-widget/app/dashboard/settings/page.tsx#L31-L39)

## Conclusion
The Personalization and Settings sections provide a cohesive, validated, and responsive experience for customizing AI agent behavior and managing business configuration. The frontend pages integrate with a robust API gateway and persistence layer, while the AI service consumes these settings to deliver tailored conversational experiences. Clear validation, real-time feedback, and structured backend services ensure reliability and maintainability.

## Appendices

### Personalization Workflows
- Load and edit custom prompt: Open the Personalization page, review the current prompt, adjust as needed, and save.
- Validate before saving: Ensure the prompt length does not exceed the maximum allowed.
- Observe real-time effects: Updated prompts influence agent behavior in subsequent conversations.

**Section sources**
- [web-widget/app/dashboard/personalization/page.tsx:24-77](file://web-widget/app/dashboard/personalization/page.tsx#L24-L77)
- [ai-service/app/chat_worker.py:677-703](file://ai-service/app/chat_worker.py#L677-L703)

### Prompt Optimization Strategies
- Keep instructions concise and actionable.
- Focus on tone, priority keywords, and decision-making rules.
- Test incrementally and measure impact on conversation quality.

### Business Configuration Best Practices
- Maintain accurate contact information and format numbers consistently.
- Use secure passwords and update them periodically.
- Integrate external services thoughtfully and monitor connectivity.