# Observability & Monitoring

<cite>
**Referenced Files in This Document**
- [langfuse_tracing.py](file://ai-service/app/langfuse_tracing.py)
- [main.py](file://ai-service/app/main.py)
- [RequestLoggingFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RequestLoggingFilter.java)
- [LogSanitizer.java](file://api-gateway/src/main/java/com/smarttijara/common/LogSanitizer.java)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)
- [AiServiceProperties.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceProperties.java)
- [AiServiceException.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceException.java)
- [AiServiceRecoveryHandler.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceRecoveryHandler.java)
- [instrumentation.md](file://.gemini/skills/langfuse/references/instrumentation.md)
- [sdk-upgrade.md](file://.gemini/skills/langfuse/references/sdk-upgrade.md)
- [error-analysis.md](file://.gemini/skills/langfuse/references/error-analysis.md)
- [user-feedback.md](file://.gemini/skills/langfuse/references/user-feedback.md)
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
This document explains the observability and monitoring architecture for the SmartTijara platform with a focus on Langfuse tracing and application-wide monitoring. It covers tracing setup, observation lifecycle, correlation ID generation, telemetry collection, error tracking, and distributed tracing across services. It also documents safe handling of sensitive data in logs, integration with external monitoring systems, configuration options, and best practices for alerting and performance optimization.

## Project Structure
The observability stack spans two primary services:
- API Gateway: request correlation, logging, and forwarding to AI Service.
- AI Service: Langfuse tracing initialization, observation management, and shutdown.

```mermaid
graph TB
subgraph "API Gateway"
RL["RequestLoggingFilter.java"]
LS["LogSanitizer.java"]
AIS["AiServiceClient.java"]
AIP["AiServiceProperties.java"]
AIE["AiServiceException.java"]
AIR["AiServiceRecoveryHandler.java"]
end
subgraph "AI Service"
LM["main.py"]
LT["langfuse_tracing.py"]
end
RL --> AIS
AIS --> LM
LM --> LT
RL --> LS
```

**Diagram sources**
- [RequestLoggingFilter.java:1-103](file://api-gateway/src/main/java/com/smarttijara/security/RequestLoggingFilter.java#L1-L103)
- [LogSanitizer.java](file://api-gateway/src/main/java/com/smarttijara/common/LogSanitizer.java)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)
- [AiServiceProperties.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceProperties.java)
- [AiServiceException.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceException.java)
- [AiServiceRecoveryHandler.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceRecoveryHandler.java)
- [main.py:1700-2030](file://ai-service/app/main.py#L1700-L2030)
- [langfuse_tracing.py:131-171](file://ai-service/app/langfuse_tracing.py#L131-L171)

**Section sources**
- [RequestLoggingFilter.java:1-103](file://api-gateway/src/main/java/com/smarttijara/security/RequestLoggingFilter.java#L1-L103)
- [main.py:1700-2030](file://ai-service/app/main.py#L1700-L2030)
- [langfuse_tracing.py:131-171](file://ai-service/app/langfuse_tracing.py#L131-L171)

## Core Components
- Langfuse tracing module:
  - Singleton client initialization with environment-driven configuration.
  - Safe masking of sensitive data and optional redaction of raw content.
  - Stable pseudonymous identifiers for users and sellers.
  - Attribute propagation for session, user, tags, and trace names.
  - Graceful shutdown with no-fail semantics.
- API Gateway request correlation:
  - Generates and propagates a safe request ID header.
  - Enriches logs with sanitized fields and response timing.
  - Integrates with AI Service client for downstream requests.

Key responsibilities:
- Ensure every trace has model name, token usage, descriptive names, proper span hierarchy, correct observation types, masked sensitive data, and meaningful input/output.
- Maintain correlation across API Gateway and AI Service using a stable request ID and Langfuse attributes.

**Section sources**
- [langfuse_tracing.py:131-171](file://ai-service/app/langfuse_tracing.py#L131-L171)
- [RequestLoggingFilter.java:48-85](file://api-gateway/src/main/java/com/smarttijara/security/RequestLoggingFilter.java#L48-L85)

## Architecture Overview
The monitoring architecture establishes trace propagation from the API Gateway to the AI Service, with Langfuse capturing observations and telemetry.

```mermaid
sequenceDiagram
participant Client as "Client"
participant Gateway as "API Gateway<br/>RequestLoggingFilter"
participant AISvc as "AI Service<br/>main.py"
participant Langfuse as "Langfuse<br/>langfuse_tracing.py"
Client->>Gateway : "HTTP request with optional request ID header"
Gateway->>Gateway : "Generate/validate request ID<br/>Sanitize headers/logs"
Gateway->>AISvc : "Forward request with X-Request-Id"
AISvc->>Langfuse : "propagate_attributes(session_id,user_id,tags,trace_name)"
AISvc->>Langfuse : "Start observation (generation/span)"
AISvc-->>Gateway : "Response"
Gateway-->>Client : "Response with X-Request-Id"
AISvc->>Langfuse : "Flush/shutdown on exit"
```

**Diagram sources**
- [RequestLoggingFilter.java:48-85](file://api-gateway/src/main/java/com/smarttijara/security/RequestLoggingFilter.java#L48-L85)
- [main.py:1734-1740](file://ai-service/app/main.py#L1734-L1740)
- [main.py:2014-2030](file://ai-service/app/main.py#L2014-L2030)
- [langfuse_tracing.py:36-57](file://ai-service/app/langfuse_tracing.py#L36-L57)

## Detailed Component Analysis

### Langfuse Tracing Module
Responsibilities:
- Initialize a singleton Langfuse client when credentials and host are present.
- Configure flush behavior via environment variables.
- Provide a masking function that redacts emails, phone numbers, and optionally redacts raw content when capture is disabled.
- Offer stable pseudonymous identifiers for users and sellers.
- Propagate trace/session/user/tags/trace name attributes.
- Shutdown with no-fail semantics.

Implementation highlights:
- Environment-driven configuration for public key, secret key, host, flush_at, and flush_interval.
- Redaction policy controlled by a capture flag; otherwise, raw content is replaced with a fingerprint-like structure.
- Attribute propagation uses a single entry point to set correlating attributes consistently.

```mermaid
flowchart TD
Start(["Init Langfuse"]) --> CheckEnv["Check LANGFUSE_* env vars"]
CheckEnv --> |Missing| ReturnNone["Return None (client not initialized)"]
CheckEnv --> |Present| BuildClient["Build Langfuse client with flush settings"]
BuildClient --> Store["Store singleton client"]
Store --> End(["Ready"])
MaskStart["Mask Data"] --> TypeCheck{"Type?"}
TypeCheck --> |str| StrPath["Apply email/phone redaction<br/>or redact raw content if disabled"]
TypeCheck --> |dict| DictPath["Recursively mask dict values"]
TypeCheck --> |list| ListPath["Recursively mask list items"]
TypeCheck --> |other| OtherPath["Return unchanged"]
StrPath --> Done(["Masked"])
DictPath --> Done
ListPath --> Done
OtherPath --> Done
```

**Diagram sources**
- [langfuse_tracing.py:131-171](file://ai-service/app/langfuse_tracing.py#L131-L171)
- [langfuse_tracing.py:111-129](file://ai-service/app/langfuse_tracing.py#L111-L129)

**Section sources**
- [langfuse_tracing.py:131-171](file://ai-service/app/langfuse_tracing.py#L131-L171)
- [langfuse_tracing.py:111-129](file://ai-service/app/langfuse_tracing.py#L111-L129)

### Observation Lifecycle Management
- Start a trace/session when handling requests in the AI Service.
- Propagate correlating attributes (session_id, user_id, tags, trace_name) to align traces across services.
- Create nested spans for multi-step operations to identify bottlenecks.
- Set input/output on root observations directly for clarity and safety.
- Flush and shutdown the Langfuse client gracefully on application exit.

Best practices:
- Use descriptive trace names and ensure observation types are correct.
- Avoid logging sensitive data; rely on the masking function.
- Prefer framework integrations when available.

**Section sources**
- [main.py:1734-1740](file://ai-service/app/main.py#L1734-L1740)
- [main.py:2014-2030](file://ai-service/app/main.py#L2014-L2030)
- [instrumentation.md:24-66](file://.gemini/skills/langfuse/references/instrumentation.md#L24-L66)
- [sdk-upgrade.md:167-176](file://.gemini/skills/langfuse/references/sdk-upgrade.md#L167-L176)

### Correlation ID Generation and Propagation
- API Gateway generates a safe request ID if none is provided, validates it against a safe character set, and enforces length limits.
- Sets a response header carrying the request ID for downstream correlation.
- Logs are enriched with sanitized fields and response timing.
- AI Service receives the request ID and propagates it to Langfuse attributes for trace alignment.

```mermaid
sequenceDiagram
participant Client as "Client"
participant Gateway as "RequestLoggingFilter"
participant AISvc as "AI Service main.py"
participant Langfuse as "Langfuse"
Client->>Gateway : "Request (optional X-Request-Id)"
Gateway->>Gateway : "Resolve/Generate safe request ID"
Gateway->>Client : "X-Request-Id response header"
Gateway->>AISvc : "Forward with X-Request-Id"
AISvc->>Langfuse : "propagate_attributes(..., trace_name=X-Request-Id)"
```

**Diagram sources**
- [RequestLoggingFilter.java:87-95](file://api-gateway/src/main/java/com/smarttijara/security/RequestLoggingFilter.java#L87-L95)
- [main.py:1734-1740](file://ai-service/app/main.py#L1734-L1740)

**Section sources**
- [RequestLoggingFilter.java:25-46](file://api-gateway/src/main/java/com/smarttijara/security/RequestLoggingFilter.java#L25-L46)
- [RequestLoggingFilter.java:87-95](file://api-gateway/src/main/java/com/smarttijara/security/RequestLoggingFilter.java#L87-L95)
- [main.py:1734-1740](file://ai-service/app/main.py#L1734-L1740)

### Safe Handling of Sensitive Data
- Email and phone number redaction is applied by the masking function.
- When content capture is disabled, raw strings are replaced with a redacted structure containing length and a hash.
- Sanitization utilities are used in logs to prevent log injection and ensure safe output.

```mermaid
flowchart TD
A["Incoming Data"] --> B{"Capture Enabled?"}
B --> |No| C["Replace with redacted structure<br/>(length + hash)"]
B --> |Yes| D{"Contains PII?"}
D --> |Yes| E["Redact emails/phones"]
D --> |No| F["Return as-is"]
C --> G["Proceed to tracing"]
E --> G
F --> G
```

**Diagram sources**
- [langfuse_tracing.py:111-129](file://ai-service/app/langfuse_tracing.py#L111-L129)
- [LogSanitizer.java](file://api-gateway/src/main/java/com/smarttijara/common/LogSanitizer.java)

**Section sources**
- [langfuse_tracing.py:111-129](file://ai-service/app/langfuse_tracing.py#L111-L129)
- [LogSanitizer.java](file://api-gateway/src/main/java/com/smarttijara/common/LogSanitizer.java)

### Telemetry Collection and Distributed Tracing
- AI Service starts observations for chat and related operations, sets input/output, and applies attribute propagation.
- API Gateway enriches logs with response time and status, enabling cross-service correlation via request ID.
- Langfuse SDK handles asynchronous flushing and graceful shutdown.

```mermaid
graph TB
subgraph "AI Service"
O1["Start observation"]
O2["Nested spans for steps"]
O3["Set input/output on root"]
O4["Flush on completion"]
end
subgraph "API Gateway"
L1["Log response time/status"]
L2["Propagate X-Request-Id"]
end
O1 --> O2 --> O3 --> O4
L1 --> L2
```

**Diagram sources**
- [main.py:1734-1740](file://ai-service/app/main.py#L1734-L1740)
- [main.py:2014-2030](file://ai-service/app/main.py#L2014-L2030)
- [RequestLoggingFilter.java:66-82](file://api-gateway/src/main/java/com/smarttijara/security/RequestLoggingFilter.java#L66-L82)

**Section sources**
- [main.py:1734-1740](file://ai-service/app/main.py#L1734-L1740)
- [main.py:2014-2030](file://ai-service/app/main.py#L2014-L2030)
- [RequestLoggingFilter.java:66-82](file://api-gateway/src/main/java/com/smarttijara/security/RequestLoggingFilter.java#L66-L82)

### Error Tracking and Escalation
- AI Service escalates unexpected inference failures to the API Gateway via an internal endpoint, including correlation ID and sanitized reason.
- API Gateway’s AI Service client encapsulates retries, timeouts, and recovery behavior.

```mermaid
sequenceDiagram
participant AISvc as "AI Service"
participant Gateway as "API Gateway"
participant AISvcClient as "AiServiceClient"
AISvc->>AISvc : "Detect inference error"
AISvc->>Gateway : "POST /api/internal/conversations/escalate<br/>with sellerId, userId, correlationId, reason"
AISvcClient-->>AISvc : "Handle response/retry"
```

**Diagram sources**
- [main.py:1034-1049](file://ai-service/app/main.py#L1034-L1049)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)
- [AiServiceRecoveryHandler.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceRecoveryHandler.java)

**Section sources**
- [main.py:1034-1049](file://ai-service/app/main.py#L1034-L1049)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)
- [AiServiceRecoveryHandler.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceRecoveryHandler.java)

## Dependency Analysis
- AI Service depends on Langfuse tracing utilities for initialization, masking, and attribute propagation.
- API Gateway depends on request correlation and logging utilities to produce sanitized logs and propagate correlation IDs.
- AI Service client and recovery handler manage downstream reliability and error handling.

```mermaid
graph LR
RL["RequestLoggingFilter.java"] --> AISvc["AI Service main.py"]
AISvc --> LT["langfuse_tracing.py"]
RL --> LS["LogSanitizer.java"]
AISvcClient["AiServiceClient.java"] --> AISvc
AISvcRecovery["AiServiceRecoveryHandler.java"] --> AISvc
```

**Diagram sources**
- [RequestLoggingFilter.java:1-103](file://api-gateway/src/main/java/com/smarttijara/security/RequestLoggingFilter.java#L1-L103)
- [main.py:1700-2030](file://ai-service/app/main.py#L1700-L2030)
- [langfuse_tracing.py:131-171](file://ai-service/app/langfuse_tracing.py#L131-L171)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)
- [AiServiceRecoveryHandler.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceRecoveryHandler.java)

**Section sources**
- [main.py:1700-2030](file://ai-service/app/main.py#L1700-L2030)
- [langfuse_tracing.py:131-171](file://ai-service/app/langfuse_tracing.py#L131-L171)
- [RequestLoggingFilter.java:1-103](file://api-gateway/src/main/java/com/smarttijara/security/RequestLoggingFilter.java#L1-L103)

## Performance Considerations
- Use nested spans to decompose multi-step operations and isolate slow steps.
- Prefer framework integrations to reduce manual instrumentation overhead.
- Keep trace input minimal and relevant to avoid leaking sensitive arguments.
- Tune flush_at and flush_interval to balance latency and throughput.
- Monitor response times and error rates at the API Gateway to detect regressions early.

[No sources needed since this section provides general guidance]

## Troubleshooting Guide
Common pitfalls and fixes:
- Ensure flush is called in scripts and applications to guarantee traces are sent.
- Use descriptive trace names and nested spans to simplify failure localization.
- Avoid logging sensitive data; rely on masking and sanitization.
- Import Langfuse after environment variables are loaded and before importing clients that require patching.
- Use the Langfuse CLI to verify credentials and inspect traces; follow the error analysis cookbook for systematic failure categorization.

**Section sources**
- [instrumentation.md:123-135](file://.gemini/skills/langfuse/references/instrumentation.md#L123-L135)
- [error-analysis.md:1-101](file://.gemini/skills/langfuse/references/error-analysis.md#L1-101)

## Conclusion
The observability stack integrates API Gateway request correlation with AI Service Langfuse tracing to deliver end-to-end visibility. By enforcing safe data handling, propagating correlating attributes, and applying best practices for tracing and error escalation, the system supports robust monitoring, debugging, and performance optimization across distributed components.

[No sources needed since this section summarizes without analyzing specific files]

## Appendices

### Configuration Options
- Langfuse client configuration is driven by environment variables:
  - LANGFUSE_PUBLIC_KEY, LANGFUSE_SECRET_KEY, LANGFUSE_HOST/LANGFUSE_BASE_URL
  - LANGFUSE_FLUSH_AT, LANGFUSE_FLUSH_INTERVAL
- API Gateway request ID header name is configurable via security properties.

**Section sources**
- [langfuse_tracing.py:137-146](file://ai-service/app/langfuse_tracing.py#L137-L146)
- [AiServiceProperties.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceProperties.java)

### Usage Examples for Monitoring AI Service Performance
- Start a trace per chat request and propagate session_id and user_id derived from stable pseudonymous identifiers.
- Create nested spans for preprocessing, model invocation, and postprocessing steps.
- Capture only relevant input (e.g., user message) and meaningful outputs.
- Use tags to identify features or tenants for filtering and aggregation.

**Section sources**
- [main.py:1734-1740](file://ai-service/app/main.py#L1734-L1740)
- [main.py:2014-2030](file://ai-service/app/main.py#L2014-L2030)
- [instrumentation.md:24-66](file://.gemini/skills/langfuse/references/instrumentation.md#L24-L66)

### Relationship with Debugging and Troubleshooting
- Use Langfuse traces to reconstruct end-to-end flows and identify bottlenecks.
- Apply the Langfuse error analysis cookbook to categorize failures and prioritize fixes.
- Integrate user feedback as scores on traces to track quality trends.

**Section sources**
- [error-analysis.md:13-35](file://.gemini/skills/langfuse/references/error-analysis.md#L13-L35)
- [user-feedback.md:12-33](file://.gemini/skills/langfuse/references/user-feedback.md#L12-L33)

### Best Practices for Observability in Distributed Systems
- Always enable debug logging during migrations and verify trace hierarchy.
- Compose custom span filters carefully and test thoroughly.
- Migrate incrementally and adopt new patterns after resolving breaking changes.

**Section sources**
- [sdk-upgrade.md:167-176](file://.gemini/skills/langfuse/references/sdk-upgrade.md#L167-L176)