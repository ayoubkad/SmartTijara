# Monitoring & Observability

<cite>
**Referenced Files in This Document**
- [AsyncExecutorHealthIndicator.java](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java)
- [AsyncConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/AsyncConfig.java)
- [HealthController.java](file://api-gateway/src/main/java/com/smarttijara/web/HealthController.java)
- [LogSanitizer.java](file://api-gateway/src/main/java/com/smarttijara/common/LogSanitizer.java)
- [RequestLoggingFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RequestLoggingFilter.java)
- [GlobalExceptionHandler.java](file://api-gateway/src/main/java/com/smarttijara/exception/GlobalExceptionHandler.java)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)
- [AiServiceException.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceException.java)
- [AiServiceRecoveryHandler.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceRecoveryHandler.java)
- [langfuse_tracing.py](file://ai-service/app/langfuse_tracing.py)
- [MdcTaskDecorator.java](file://api-gateway/src/main/java/com/smarttijara/config/MdcTaskDecorator.java)
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [copilot-instructions.md](file://.github/copilot-instructions.md)
- [instrumentation.md](file://.gemini/skills/langfuse/references/instrumentation.md)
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
This document provides a comprehensive guide to Monitoring & Observability for the SmartTijara platform. It focuses on system health monitoring, performance tracking, operational visibility, logging configuration and sanitization, structured logging practices, tracing and monitoring via Langfuse, distributed tracing patterns, metrics collection, error tracking, exception monitoring, incident response procedures, capacity planning, performance optimization, bottleneck identification, and integration with monitoring tools, log aggregation systems, and alerting platforms.

## Project Structure
The observability surface spans two primary services:
- API Gateway (Java/Spring Boot): exposes health endpoints, async executors, request logging, global exception handling, and AI service client integration.
- AI Service (Python/FastAPI): integrates Langfuse tracing for LLM interactions and streaming.

Key observability-relevant modules:
- Health and async executor monitoring in the API Gateway
- Structured request logging and log sanitization
- Global exception handling and error tracking
- Langfuse tracing integration in the AI service
- Configuration and property-driven behavior

```mermaid
graph TB
subgraph "API Gateway (Java)"
HC["HealthController.java"]
AEHI["AsyncExecutorHealthIndicator.java"]
AC["AsyncConfig.java"]
RLF["RequestLoggingFilter.java"]
LS["LogSanitizer.java"]
GEH["GlobalExceptionHandler.java"]
ASC["AiServiceClient.java"]
end
subgraph "AI Service (Python)"
LFT["langfuse_tracing.py"]
end
HC --> AEHI
HC --> AC
RLF --> LS
GEH --> HC
ASC --> LFT
```

**Diagram sources**
- [HealthController.java](file://api-gateway/src/main/java/com/smarttijara/web/HealthController.java)
- [AsyncExecutorHealthIndicator.java](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java)
- [AsyncConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/AsyncConfig.java)
- [RequestLoggingFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RequestLoggingFilter.java)
- [LogSanitizer.java](file://api-gateway/src/main/java/com/smarttijara/common/LogSanitizer.java)
- [GlobalExceptionHandler.java](file://api-gateway/src/main/java/com/smarttijara/exception/GlobalExceptionHandler.java)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)
- [langfuse_tracing.py](file://ai-service/app/langfuse_tracing.py)

**Section sources**
- [HealthController.java](file://api-gateway/src/main/java/com/smarttijara/web/HealthController.java)
- [AsyncExecutorHealthIndicator.java](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java)
- [AsyncConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/AsyncConfig.java)
- [RequestLoggingFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RequestLoggingFilter.java)
- [LogSanitizer.java](file://api-gateway/src/main/java/com/smarttijara/common/LogSanitizer.java)
- [GlobalExceptionHandler.java](file://api-gateway/src/main/java/com/smarttijara/exception/GlobalExceptionHandler.java)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)
- [langfuse_tracing.py](file://ai-service/app/langfuse_tracing.py)

## Core Components
- Health endpoint: Exposes system health status, including async executor health.
- Async executor health indicator: Monitors queue usage, pool sizes, and thread activity for named executors.
- Request logging filter: Centralized request logging with sanitization and MDC enrichment.
- Log sanitizer: Prevents log injection by removing control characters.
- Global exception handler: Converts exceptions to structured problem responses and logs errors.
- AI service client: Integrates with the AI service and surfaces recoverability and error handling.
- Langfuse tracing: Distributed tracing for LLM interactions and streaming in the AI service.

**Section sources**
- [HealthController.java](file://api-gateway/src/main/java/com/smarttijara/web/HealthController.java)
- [AsyncExecutorHealthIndicator.java](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java)
- [RequestLoggingFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RequestLoggingFilter.java)
- [LogSanitizer.java](file://api-gateway/src/main/java/com/smarttijara/common/LogSanitizer.java)
- [GlobalExceptionHandler.java](file://api-gateway/src/main/java/com/smarttijara/exception/GlobalExceptionHandler.java)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)
- [langfuse_tracing.py](file://ai-service/app/langfuse_tracing.py)

## Architecture Overview
The observability architecture combines Spring Boot Actuator-style health checks, async executor monitoring, centralized request logging, structured error handling, and Langfuse-based distributed tracing for AI interactions.

```mermaid
sequenceDiagram
participant Client as "Client"
participant HC as "HealthController"
participant AEHI as "AsyncExecutorHealthIndicator"
participant AC as "AsyncConfig"
participant RLF as "RequestLoggingFilter"
participant GEH as "GlobalExceptionHandler"
participant ASC as "AiServiceClient"
participant LFT as "LangfuseTracing"
Client->>HC : GET /health
HC->>AEHI : health()
AEHI-->>HC : Health status + executor details
HC-->>Client : Health response
Client->>RLF : HTTP request
RLF->>RLP : Log request (sanitized)
RLF-->>Client : Response
Client->>ASC : AI call
ASC->>LFT : Trace generation
LFT-->>ASC : Traced operation
ASC-->>Client : AI response
Client->>GEH : Exception scenario
GEH-->>Client : Structured error response
```

**Diagram sources**
- [HealthController.java](file://api-gateway/src/main/java/com/smarttijara/web/HealthController.java)
- [AsyncExecutorHealthIndicator.java](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java)
- [AsyncConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/AsyncConfig.java)
- [RequestLoggingFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RequestLoggingFilter.java)
- [GlobalExceptionHandler.java](file://api-gateway/src/main/java/com/smarttijara/exception/GlobalExceptionHandler.java)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)
- [langfuse_tracing.py](file://ai-service/app/langfuse_tracing.py)

## Detailed Component Analysis

### Health Endpoint and Async Executor Monitoring
The health endpoint aggregates health signals from multiple subsystems, including async executor health. The async executor health indicator evaluates:
- Whether the executor is a supported type (ThreadPoolExecutor or ThreadPoolTaskExecutor)
- Shutdown or termination state
- Queue size and capacity utilization thresholds
- Active threads and pool size metrics

```mermaid
flowchart TD
Start(["Health Check Entry"]) --> ResolveExec["Resolve ThreadPoolExecutor"]
ResolveExec --> IsSupported{"Supported Type?"}
IsSupported --> |No| Unknown["Mark Unknown<br/>Detail: Not a ThreadPoolExecutor"]
IsSupported --> |Yes| CheckState["Check Shutdown/Terminated"]
CheckState --> IsDown{"Down?"}
IsDown --> |Yes| Down["Mark Down<br/>Detail: Executor shutdown or terminated"]
IsDown --> |No| ComputeUsage["Compute Queue Usage"]
ComputeUsage --> Threshold{"Usage > 95%?"}
Threshold --> |Yes| Down2["Mark Down"]
Threshold --> |No| Degraded{"Usage > 80%?"}
Degraded --> |Yes| Deg["Mark DEGRADED"]
Degraded --> |No| Up["Mark UP"]
Down2 --> Details["Attach queueSize, queueCapacity, usage, activeThreads, poolSize"]
Deg --> Details
Up --> Details
Details --> End(["Health Result"])
```

**Diagram sources**
- [AsyncExecutorHealthIndicator.java](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java)

**Section sources**
- [HealthController.java](file://api-gateway/src/main/java/com/smarttijara/web/HealthController.java)
- [AsyncExecutorHealthIndicator.java](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java)
- [AsyncConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/AsyncConfig.java)

### Logging Configuration and Log Sanitization
Centralized logging is implemented via a request logging filter that:
- Sanitizes input strings to remove control characters
- Enriches logs with MDC context for correlation
- Logs request metadata consistently

Log sanitization prevents log injection by replacing carriage return and line feed characters with spaces.

```mermaid
flowchart TD
Entry(["Request Received"]) --> Sanitize["Sanitize Input Strings"]
Sanitize --> MDC["Enrich MDC Context"]
MDC --> LogReq["Log Request Metadata"]
LogReq --> Exit(["Response Sent"])
```

**Diagram sources**
- [RequestLoggingFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RequestLoggingFilter.java)
- [LogSanitizer.java](file://api-gateway/src/main/java/com/smarttijara/common/LogSanitizer.java)
- [MdcTaskDecorator.java](file://api-gateway/src/main/java/com/smarttijara/config/MdcTaskDecorator.java)

**Section sources**
- [RequestLoggingFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RequestLoggingFilter.java)
- [LogSanitizer.java](file://api-gateway/src/main/java/com/smarttijara/common/LogSanitizer.java)
- [MdcTaskDecorator.java](file://api-gateway/src/main/java/com/smarttijara/config/MdcTaskDecorator.java)

### Structured Error Tracking and Exception Monitoring
The global exception handler converts application exceptions into structured problem responses, ensuring:
- Consistent error payloads for clients
- Internal logging of stack traces and sanitized details
- Operational visibility into failure modes

```mermaid
sequenceDiagram
participant Client as "Client"
participant Controller as "API Controller"
participant GEH as "GlobalExceptionHandler"
participant Logger as "Logger"
Client->>Controller : Request
Controller->>Controller : Business Logic
Controller->>GEH : Throw Exception
GEH->>Logger : Log sanitized error details
GEH-->>Client : Structured Problem Response
```

**Diagram sources**
- [GlobalExceptionHandler.java](file://api-gateway/src/main/java/com/smarttijara/exception/GlobalExceptionHandler.java)

**Section sources**
- [GlobalExceptionHandler.java](file://api-gateway/src/main/java/com/smarttijara/exception/GlobalExceptionHandler.java)

### Tracing and Monitoring with Langfuse
The AI service integrates Langfuse tracing for:
- Capturing model names and token usage
- Establishing span hierarchy for multi-step operations
- Ensuring sensitive data masking
- Attaching meaningful input/output to traces
- Supporting sessions, user IDs, and feature tagging for advanced analytics

```mermaid
sequenceDiagram
participant Client as "Client"
participant ASC as "AiServiceClient"
participant LFT as "LangfuseTracing"
participant AIS as "AI Service"
Client->>ASC : AI request
ASC->>LFT : Start trace/span
LFT->>AIS : Invoke LLM with tracing context
AIS-->>LFT : Generation result
LFT-->>ASC : Finish trace/span
ASC-->>Client : AI response
```

**Diagram sources**
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)
- [langfuse_tracing.py](file://ai-service/app/langfuse_tracing.py)

**Section sources**
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)
- [langfuse_tracing.py](file://ai-service/app/langfuse_tracing.py)
- [instrumentation.md](file://.gemini/skills/langfuse/references/instrumentation.md)

### AI Service Availability Checks
The API Gateway includes an AI service client and recovery handler to:
- Detect service unavailability
- Apply circuit breaker-like behavior
- Surface recoverable failures to callers

```mermaid
flowchart TD
Start(["AI Call"]) --> Call["Invoke AiServiceClient"]
Call --> Success{"Success?"}
Success --> |Yes| Return["Return Result"]
Success --> |No| Recover["Apply AiServiceRecoveryHandler"]
Recover --> Retry{"Retry Allowed?"}
Retry --> |Yes| Call
Retry --> |No| Error["Raise AiServiceException"]
Error --> Return
```

**Diagram sources**
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)
- [AiServiceRecoveryHandler.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceRecoveryHandler.java)
- [AiServiceException.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceException.java)

**Section sources**
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)
- [AiServiceRecoveryHandler.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceRecoveryHandler.java)
- [AiServiceException.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceException.java)

## Dependency Analysis
Observability components are loosely coupled and primarily interact through:
- Health controller invoking health indicators
- Request logging filter enriching MDC and sanitizing inputs
- Global exception handler centralizing error responses
- AI service client coordinating with Langfuse tracing

```mermaid
graph LR
HC["HealthController"] --> AEHI["AsyncExecutorHealthIndicator"]
HC --> AC["AsyncConfig"]
RLF["RequestLoggingFilter"] --> LS["LogSanitizer"]
RLF --> MDC["MdcTaskDecorator"]
GEH["GlobalExceptionHandler"] --> HC
ASC["AiServiceClient"] --> LFT["LangfuseTracing"]
```

**Diagram sources**
- [HealthController.java](file://api-gateway/src/main/java/com/smarttijara/web/HealthController.java)
- [AsyncExecutorHealthIndicator.java](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java)
- [AsyncConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/AsyncConfig.java)
- [RequestLoggingFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RequestLoggingFilter.java)
- [LogSanitizer.java](file://api-gateway/src/main/java/com/smarttijara/common/LogSanitizer.java)
- [MdcTaskDecorator.java](file://api-gateway/src/main/java/com/smarttijara/config/MdcTaskDecorator.java)
- [GlobalExceptionHandler.java](file://api-gateway/src/main/java/com/smarttijara/exception/GlobalExceptionHandler.java)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)
- [langfuse_tracing.py](file://ai-service/app/langfuse_tracing.py)

**Section sources**
- [HealthController.java](file://api-gateway/src/main/java/com/smarttijara/web/HealthController.java)
- [AsyncExecutorHealthIndicator.java](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java)
- [AsyncConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/AsyncConfig.java)
- [RequestLoggingFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RequestLoggingFilter.java)
- [LogSanitizer.java](file://api-gateway/src/main/java/com/smarttijara/common/LogSanitizer.java)
- [MdcTaskDecorator.java](file://api-gateway/src/main/java/com/smarttijara/config/MdcTaskDecorator.java)
- [GlobalExceptionHandler.java](file://api-gateway/src/main/java/com/smarttijara/exception/GlobalExceptionHandler.java)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)
- [langfuse_tracing.py](file://ai-service/app/langfuse_tracing.py)

## Performance Considerations
- Async executor monitoring thresholds:
  - Down threshold: queue usage > 95%
  - Degraded threshold: queue usage > 80%
  - These thresholds inform capacity planning and alerting decisions.
- Request logging overhead:
  - Sanitization and MDC enrichment add minimal CPU overhead but improve observability.
- Exception handling:
  - Structured error responses reduce client-side retries and improve resilience.
- AI service reliability:
  - Recovery handler and exception types enable graceful degradation and retry policies.

[No sources needed since this section provides general guidance]

## Troubleshooting Guide
Common scenarios and actions:
- Health DOWN/Degraded:
  - Inspect executor queue usage, active threads, and pool size from health details.
  - Scale executors or adjust workload distribution.
- High error rates:
  - Review structured error responses and logs enriched with MDC context.
  - Focus on recurring exception categories surfaced by the global exception handler.
- AI service unavailability:
  - Validate recovery handler behavior and circuit breaker semantics.
  - Monitor Langfuse trace spans for latency and error rates.

**Section sources**
- [AsyncExecutorHealthIndicator.java](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java)
- [GlobalExceptionHandler.java](file://api-gateway/src/main/java/com/smarttijara/exception/GlobalExceptionHandler.java)
- [AiServiceRecoveryHandler.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceRecoveryHandler.java)

## Conclusion
The SmartTijara observability stack combines Spring Boot health monitoring, async executor metrics, centralized request logging with sanitization, structured error handling, and Langfuse-based distributed tracing. Together, these components provide operational visibility, performance insights, and robust incident response capabilities. Aligning alerting and dashboards with the documented metrics and thresholds enables proactive capacity planning and bottleneck identification.

[No sources needed since this section summarizes without analyzing specific files]

## Appendices

### Monitoring Dashboards and Alerting Rules
- Dashboards:
  - Health status overview (UP/DOWN/DEGRADED) per executor
  - Queue usage percentage and absolute queue size
  - Active threads and pool size trends
  - Request rate, latency, and error rate by endpoint
  - AI service latency and error rates with Langfuse
- Alerting rules:
  - Executor queue usage > 95% triggers critical alert
  - Executor queue usage > 80% triggers warning alert
  - Health DOWN triggers immediate alert
  - AI service error rate > threshold triggers alert
  - Latency p95/p99 exceeding SLO thresholds triggers alert

[No sources needed since this section provides general guidance]

### Operational Metrics Catalog
- Health metrics:
  - Executor status (UP/DOWN/DEGRADED)
  - Queue size and capacity
  - Active threads and pool size
- Request metrics:
  - Request count, latency, error rate
  - Sanitized request attributes for correlation
- AI service metrics:
  - Trace duration and error counts
  - Token usage and model name tagging
  - Session and user ID grouping for analytics

[No sources needed since this section provides general guidance]

### Capacity Planning and Bottleneck Identification
- Use executor queue usage and thread metrics to identify saturation.
- Correlate request latency with downstream AI service performance.
- Apply MDC context to trace end-to-end flows and isolate bottlenecks.
- Adjust async executor sizes and apply backpressure when usage exceeds thresholds.

[No sources needed since this section provides general guidance]

### Integration Guidance
- Monitoring tools:
  - Export health and executor metrics to Prometheus/Grafana.
  - Stream logs to Elasticsearch/OpenSearch or similar for centralized log aggregation.
- Alerting platforms:
  - Configure alerts based on health status and executor thresholds.
  - Use Langfuse dashboards for LLM performance and cost analytics.
- Best practices:
  - Prefer framework integrations for tracing where possible.
  - Attach meaningful tags (session_id, user_id, feature) to traces.
  - Mask sensitive data and avoid logging raw exception messages to clients.

[No sources needed since this section provides general guidance]