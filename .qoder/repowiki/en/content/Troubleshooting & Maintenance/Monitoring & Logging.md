# Monitoring & Logging

<cite>
**Referenced Files in This Document**
- [LogSanitizer.java](file://api-gateway/src/main/java/com/smarttijara/common/LogSanitizer.java)
- [AsyncExecutorHealthIndicator.java](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java)
- [HealthController.java](file://api-gateway/src/main/java/com/smarttijara/web/HealthController.java)
- [InternalConversationController.java](file://api-gateway/src/main/java/com/smarttijara/conversation/InternalConversationController.java)
- [RequestLoggingFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RequestLoggingFilter.java)
- [MdcTaskDecorator.java](file://api-gateway/src/main/java/com/smarttijara/config/MdcTaskDecorator.java)
- [AsyncConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/AsyncConfig.java)
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [copilot-instructions.md](file://.github/copilot-instructions.md)
- [main.py](file://ai-service/app/main.py)
- [test_alert_human_intervention.py](file://ai-service/test_alert_human_intervention.py)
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
This document describes the monitoring and logging systems in SmartTijara with a focus on:
- Application logging configuration and sanitization
- Structured logging patterns and correlation IDs
- Health checks and system status monitoring
- Async executor health indicators
- Performance metrics collection and alerting
- Log analysis, correlation, and distributed tracing
- Dashboard setup, metric collection, and alert configuration
- Log rotation, retention, and aggregation
- Troubleshooting workflows, bottleneck identification, and capacity planning
- Integration with external monitoring tools and observability platforms

## Project Structure
SmartTijara’s monitoring and logging span two primary services:
- API Gateway (Java/Spring Boot): exposes health endpoints, async executors, request logging, and sanitization utilities
- AI Service (Python/FastAPI-style): handles asynchronous tasks, metrics caching, and escalation alerts

```mermaid
graph TB
subgraph "API Gateway (Java)"
HC["HealthController.java"]
ASIH["AsyncExecutorHealthIndicator.java"]
LSan["LogSanitizer.java"]
RLF["RequestLoggingFilter.java"]
MDC["MdcTaskDecorator.java"]
AC["AsyncConfig.java"]
APPYML["application.yml"]
end
subgraph "AI Service (Python)"
MPY["main.py"]
TALERT["test_alert_human_intervention.py"]
end
HC --> ASIH
AC --> ASIH
RLF --> LSan
MDC --> AC
MPY --> HC
TALERT --> MPY
```

**Diagram sources**
- [HealthController.java:1-16](file://api-gateway/src/main/java/com/smarttijara/web/HealthController.java#L1-L16)
- [AsyncExecutorHealthIndicator.java:1-95](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java#L1-L95)
- [LogSanitizer.java:1-22](file://api-gateway/src/main/java/com/smarttijara/common/LogSanitizer.java#L1-L22)
- [RequestLoggingFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RequestLoggingFilter.java)
- [MdcTaskDecorator.java](file://api-gateway/src/main/java/com/smarttijara/config/MdcTaskDecorator.java)
- [AsyncConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/AsyncConfig.java)
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [main.py:999-1049](file://ai-service/app/main.py#L999-L1049)
- [test_alert_human_intervention.py:49-74](file://ai-service/test_alert_human_intervention.py#L49-L74)

**Section sources**
- [HealthController.java:1-16](file://api-gateway/src/main/java/com/smarttijara/web/HealthController.java#L1-L16)
- [AsyncExecutorHealthIndicator.java:1-95](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java#L1-L95)
- [LogSanitizer.java:1-22](file://api-gateway/src/main/java/com/smarttijara/common/LogSanitizer.java#L1-L22)
- [RequestLoggingFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RequestLoggingFilter.java)
- [MdcTaskDecorator.java](file://api-gateway/src/main/java/com/smarttijara/config/MdcTaskDecorator.java)
- [AsyncConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/AsyncConfig.java)
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [main.py:999-1049](file://ai-service/app/main.py#L999-L1049)
- [test_alert_human_intervention.py:49-74](file://ai-service/test_alert_human_intervention.py#L49-L74)

## Core Components
- HealthController: Lightweight endpoint returning service status for basic uptime checks
- AsyncExecutorHealthIndicator: Aggregates health for named executors (webhook, ai-call, escalation-notification) using queue usage thresholds
- LogSanitizer: Prevents log injection by sanitizing control characters from inputs before logging
- RequestLoggingFilter: Centralized request logging with sanitization and correlation ID propagation
- MdcTaskDecorator: Propagates correlation IDs into async task contexts via Mapped Diagnostic Context (MDC)
- AsyncConfig: Defines named executors and thread pools used by the application
- application.yml: Spring Boot configuration enabling Actuator and health indicators
- AI Service main.py: Asynchronous metrics caching, stale-while-revalidate behavior, and escalation alerting to the gateway
- test_alert_human_intervention.py: Validates logging behavior during escalation alerts

**Section sources**
- [HealthController.java:1-16](file://api-gateway/src/main/java/com/smarttijara/web/HealthController.java#L1-L16)
- [AsyncExecutorHealthIndicator.java:1-95](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java#L1-L95)
- [LogSanitizer.java:1-22](file://api-gateway/src/main/java/com/smarttijara/common/LogSanitizer.java#L1-L22)
- [RequestLoggingFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RequestLoggingFilter.java)
- [MdcTaskDecorator.java](file://api-gateway/src/main/java/com/smarttijara/config/MdcTaskDecorator.java)
- [AsyncConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/AsyncConfig.java)
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [main.py:999-1049](file://ai-service/app/main.py#L999-L1049)
- [test_alert_human_intervention.py:49-74](file://ai-service/test_alert_human_intervention.py#L49-L74)

## Architecture Overview
The monitoring stack integrates Spring Boot Actuator health endpoints, custom health indicators, and application-level logging with async task orchestration and optional AI service alerting.

```mermaid
sequenceDiagram
participant Client as "Client"
participant HC as "HealthController"
participant ASIH as "AsyncExecutorHealthIndicator"
participant Exec as "Executors"
participant AI as "AI Service main.py"
Client->>HC : GET /health
HC-->>Client : {status, service}
Client->>ASIH : GET /actuator/health
ASIH->>Exec : inspect queue sizes and pool stats
Exec-->>ASIH : metrics
ASIH-->>Client : composite health (UP/Degraded/Down)
AI->>HC : POST /api/internal/conversations/escalate (alert)
```

**Diagram sources**
- [HealthController.java:1-16](file://api-gateway/src/main/java/com/smarttijara/web/HealthController.java#L1-L16)
- [AsyncExecutorHealthIndicator.java:1-95](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java#L1-L95)
- [main.py:1034-1049](file://ai-service/app/main.py#L1034-L1049)

## Detailed Component Analysis

### Health Checks and System Status Monitoring
- Basic health endpoint: returns a simple JSON response indicating service availability
- Composite health: aggregates executor health with thresholds for degraded/down states
- Thresholds: down when queue usage exceeds 95%, degraded above 80%

```mermaid
flowchart TD
Start(["/actuator/health"]) --> CheckExec["Check each named executor"]
CheckExec --> Resolve["Resolve ThreadPoolExecutor"]
Resolve --> IsShutdown{"Shutdown/Terminated?"}
IsShutdown --> |Yes| Down["Mark DOWN"]
IsShutdown --> |No| Queue["Compute queue usage"]
Queue --> Usage{"Usage > 95%?"}
Usage --> |Yes| Down
Usage --> |No| Degraded{"Usage > 80%?"}
Degraded --> |Yes| Deg["Mark DEGRADED"]
Degraded --> |No| Up["Mark UP"]
Down --> Aggregate["Aggregate overall status"]
Deg --> Aggregate
Up --> Aggregate
Aggregate --> End(["Return composite health"])
```

**Diagram sources**
- [AsyncExecutorHealthIndicator.java:27-95](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java#L27-L95)

**Section sources**
- [HealthController.java:1-16](file://api-gateway/src/main/java/com/smarttijara/web/HealthController.java#L1-L16)
- [AsyncExecutorHealthIndicator.java:1-95](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java#L1-L95)

### Async Executor Health Indicators
- Executors monitored: webhookExecutor, aiCallExecutor, escalationNotificationExecutor
- Metrics collected: queue size, queue capacity, usage percentage, active threads, pool size
- Status determination: DOWN > 95%, DEGRADED > 80%, UP otherwise
- Resolution supports both raw ThreadPoolExecutor and Spring ThreadPoolTaskExecutor

```mermaid
classDiagram
class AsyncExecutorHealthIndicator {
+health() Health
-checkExecutor(name, executor) Health.Builder
-resolveThreadPool(executor) ThreadPoolExecutor
-determineOverallStatus(s1, s2) Status
}
class Executor
class ThreadPoolExecutor
class ThreadPoolTaskExecutor
AsyncExecutorHealthIndicator --> Executor : "depends on"
AsyncExecutorHealthIndicator --> ThreadPoolExecutor : "resolves"
ThreadPoolTaskExecutor --> ThreadPoolExecutor : "delegates"
```

**Diagram sources**
- [AsyncExecutorHealthIndicator.java:14-95](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java#L14-L95)

**Section sources**
- [AsyncExecutorHealthIndicator.java:1-95](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java#L1-L95)

### Logging Configuration and Sanitization
- LogSanitizer: replaces control characters to prevent log injection
- RequestLoggingFilter: centralizes request logs with sanitization and correlation ID propagation
- MdcTaskDecorator: ensures correlation IDs propagate into async tasks
- Copilot instructions emphasize parameterized logging and sanitization of external inputs

```mermaid
sequenceDiagram
participant Client as "Client"
participant Filter as "RequestLoggingFilter"
participant MDC as "MdcTaskDecorator"
participant Handler as "Controller/Service"
participant Logger as "Logger"
Client->>Filter : HTTP Request
Filter->>Filter : sanitize(headers, params)
Filter->>MDC : set correlationId in MDC
MDC->>Handler : execute task
Handler->>Logger : info/warn/error with {} placeholders
Logger-->>Client : HTTP Response
```

**Diagram sources**
- [LogSanitizer.java:16-21](file://api-gateway/src/main/java/com/smarttijara/common/LogSanitizer.java#L16-L21)
- [RequestLoggingFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RequestLoggingFilter.java)
- [MdcTaskDecorator.java](file://api-gateway/src/main/java/com/smarttijara/config/MdcTaskDecorator.java)
- [copilot-instructions.md:122-124](file://.github/copilot-instructions.md#L122-L124)

**Section sources**
- [LogSanitizer.java:1-22](file://api-gateway/src/main/java/com/smarttijara/common/LogSanitizer.java#L1-L22)
- [RequestLoggingFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RequestLoggingFilter.java)
- [MdcTaskDecorator.java](file://api-gateway/src/main/java/com/smarttijara/config/MdcTaskDecorator.java)
- [copilot-instructions.md:122-124](file://.github/copilot-instructions.md#L122-L124)

### Structured Logging Patterns and Correlation IDs
- Parameterized placeholders avoid string concatenation and improve performance
- Correlation IDs propagated via MDC and included in logs for cross-service tracing
- Sanitized inputs logged to prevent injection and preserve log integrity

```mermaid
flowchart TD
A["Incoming Request"] --> B["Set correlationId in MDC"]
B --> C["Sanitize external inputs"]
C --> D["Structured log with placeholders"]
D --> E["Include correlationId from MDC"]
E --> F["Forward to downstream services"]
```

**Diagram sources**
- [MdcTaskDecorator.java](file://api-gateway/src/main/java/com/smarttijara/config/MdcTaskDecorator.java)
- [RequestLoggingFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RequestLoggingFilter.java)
- [LogSanitizer.java:16-21](file://api-gateway/src/main/java/com/smarttijara/common/LogSanitizer.java#L16-L21)

**Section sources**
- [MdcTaskDecorator.java](file://api-gateway/src/main/java/com/smarttijara/config/MdcTaskDecorator.java)
- [RequestLoggingFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RequestLoggingFilter.java)
- [LogSanitizer.java:1-22](file://api-gateway/src/main/java/com/smarttijara/common/LogSanitizer.java#L1-L22)

### Performance Metrics Collection and Alerting
- AI Service caches dashboard metrics with stale-while-revalidate behavior and logs cache hits/stale refreshes
- Escalation alerting posts to the gateway’s internal escalation endpoint with sanitized error reasons
- Tests validate logging outcomes for escalation decisions

```mermaid
sequenceDiagram
participant AI as "AI Service main.py"
participant Cache as "Metrics Cache"
participant GW as "API Gateway"
AI->>Cache : check freshness
alt fresh
Cache-->>AI : serve cached metrics
AI->>AI : log cache hit
else stale
Cache-->>AI : serve stale and refresh
AI->>GW : POST /api/internal/conversations/escalate
GW-->>AI : {outcome, conversationId}
AI->>AI : log escalation outcome
end
```

**Diagram sources**
- [main.py:999-1049](file://ai-service/app/main.py#L999-L1049)
- [test_alert_human_intervention.py:49-74](file://ai-service/test_alert_human_intervention.py#L49-L74)

**Section sources**
- [main.py:999-1049](file://ai-service/app/main.py#L999-L1049)
- [test_alert_human_intervention.py:49-74](file://ai-service/test_alert_human_intervention.py#L49-L74)

### Error Tracking and Alerting Mechanisms
- InternalConversationController asynchronously notifies sellers and logs exceptions with sanitized inputs
- AsyncExecutorHealthIndicator surfaces executor backpressure and shutdown states
- HealthController provides a simple readiness/liveness surface

```mermaid
sequenceDiagram
participant Conv as "InternalConversationController"
participant Exec as "escalationNotificationExecutor"
participant Log as "Logger"
Conv->>Exec : submit notification task
Exec-->>Conv : CompletableFuture
Conv->>Log : warn on invalidation failure (sanitized)
Exec-->>Log : error on task failure (sanitized)
```

**Diagram sources**
- [InternalConversationController.java:82-106](file://api-gateway/src/main/java/com/smarttijara/conversation/InternalConversationController.java#L82-L106)
- [AsyncExecutorHealthIndicator.java:45-74](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java#L45-L74)
- [HealthController.java:1-16](file://api-gateway/src/main/java/com/smarttijara/web/HealthController.java#L1-L16)

**Section sources**
- [InternalConversationController.java:82-106](file://api-gateway/src/main/java/com/smarttijara/conversation/InternalConversationController.java#L82-L106)
- [AsyncExecutorHealthIndicator.java:1-95](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java#L1-L95)
- [HealthController.java:1-16](file://api-gateway/src/main/java/com/smarttijara/web/HealthController.java#L1-L16)

### Distributed Tracing and Correlation IDs
- Correlation IDs are set in MDC and propagated to async tasks
- RequestLoggingFilter sanitizes and logs request metadata with correlation context
- Use correlation IDs to join logs across API Gateway and AI Service

```mermaid
sequenceDiagram
participant Client as "Client"
participant RLF as "RequestLoggingFilter"
participant MDC as "MdcTaskDecorator"
participant AI as "AI Service main.py"
Client->>RLF : HTTP Request with correlationId
RLF->>MDC : set correlationId in MDC
MDC->>AI : forward request (correlationId preserved)
AI-->>Client : Response (logs correlated)
```

**Diagram sources**
- [MdcTaskDecorator.java](file://api-gateway/src/main/java/com/smarttijara/config/MdcTaskDecorator.java)
- [RequestLoggingFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RequestLoggingFilter.java)
- [main.py:999-1049](file://ai-service/app/main.py#L999-L1049)

**Section sources**
- [MdcTaskDecorator.java](file://api-gateway/src/main/java/com/smarttijara/config/MdcTaskDecorator.java)
- [RequestLoggingFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RequestLoggingFilter.java)
- [main.py:999-1049](file://ai-service/app/main.py#L999-L1049)

### Monitoring Dashboard Setup, Metric Collection, and Alerts
- Enable Spring Boot Actuator endpoints for health and metrics exposure
- Configure executor beans in AsyncConfig and expose health via AsyncExecutorHealthIndicator
- Use correlation IDs and structured logs to build dashboards correlating requests, async tasks, and escalations
- Set up alerts for:
  - Health DOWN when executor queue usage exceeds threshold
  - Frequent escalation alert logs indicating model inference failures
  - Cache miss/failure rates in AI Service

[No sources needed since this section provides general guidance]

### Log Rotation, Retention, and Aggregation
- Log rotation and retention policies should be configured at the container/host level (e.g., logrotate, systemd-journald, or cloud logging agents)
- Sanitized logs enable safe aggregation in centralized logging systems (ELK, Loki, Cloud Logging)
- Use correlation IDs to correlate logs across services

[No sources needed since this section provides general guidance]

## Dependency Analysis
The following diagram shows how monitoring components depend on each other and on configuration.

```mermaid
graph LR
AC["AsyncConfig.java"] --> ASIH["AsyncExecutorHealthIndicator.java"]
MDC["MdcTaskDecorator.java"] --> AC
RLF["RequestLoggingFilter.java"] --> LSan["LogSanitizer.java"]
HC["HealthController.java"] --> APPYML["application.yml"]
ASIH --> APPYML
MPY["main.py"] --> HC
```

**Diagram sources**
- [AsyncConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/AsyncConfig.java)
- [AsyncExecutorHealthIndicator.java:1-95](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java#L1-L95)
- [MdcTaskDecorator.java](file://api-gateway/src/main/java/com/smarttijara/config/MdcTaskDecorator.java)
- [RequestLoggingFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RequestLoggingFilter.java)
- [LogSanitizer.java:1-22](file://api-gateway/src/main/java/com/smarttijara/common/LogSanitizer.java#L1-L22)
- [HealthController.java:1-16](file://api-gateway/src/main/java/com/smarttijara/web/HealthController.java#L1-L16)
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [main.py:1034-1049](file://ai-service/app/main.py#L1034-L1049)

**Section sources**
- [AsyncConfig.java](file://api-gateway/src/main/java/com/smarttijara/config/AsyncConfig.java)
- [AsyncExecutorHealthIndicator.java:1-95](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java#L1-L95)
- [MdcTaskDecorator.java](file://api-gateway/src/main/java/com/smarttijara/config/MdcTaskDecorator.java)
- [RequestLoggingFilter.java](file://api-gateway/src/main/java/com/smarttijara/security/RequestLoggingFilter.java)
- [LogSanitizer.java:1-22](file://api-gateway/src/main/java/com/smarttijara/common/LogSanitizer.java#L1-L22)
- [HealthController.java:1-16](file://api-gateway/src/main/java/com/smarttijara/web/HealthController.java#L1-L16)
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [main.py:1034-1049](file://ai-service/app/main.py#L1034-L1049)

## Performance Considerations
- Use parameterized logging to avoid unnecessary string concatenation
- Sanitize inputs before logging to prevent injection and reduce log volume
- Monitor executor queue usage; set thresholds to trigger alerts before saturation
- Prefer stale-while-revalidate caching for metrics to reduce latency spikes
- Ensure async tasks propagate correlation IDs to maintain traceability

[No sources needed since this section provides general guidance]

## Troubleshooting Guide
- Use correlation IDs to trace requests across API Gateway and AI Service
- Inspect executor health for signs of backpressure (queue usage > 80%)
- Review escalation alert logs to identify recurring model inference failures
- Validate cache hit/miss logs to detect stale data serving and refresh bottlenecks
- Confirm sanitization is applied consistently to prevent malformed log entries

**Section sources**
- [AsyncExecutorHealthIndicator.java:1-95](file://api-gateway/src/main/java/com/smarttijara/config/AsyncExecutorHealthIndicator.java#L1-L95)
- [main.py:999-1049](file://ai-service/app/main.py#L999-L1049)
- [test_alert_human_intervention.py:49-74](file://ai-service/test_alert_human_intervention.py#L49-L74)

## Conclusion
SmartTijara’s monitoring and logging system combines Spring Boot Actuator health endpoints, custom async executor health indicators, centralized request logging with sanitization, and correlation ID propagation. The AI Service contributes metrics caching and escalation alerting. Together, these components enable robust observability, efficient troubleshooting, and scalable alerting.

[No sources needed since this section summarizes without analyzing specific files]

## Appendices
- Enable Actuator and health endpoints via application.yml
- Define named executors in AsyncConfig and wire them to health indicators
- Integrate centralized logging and tracing platforms using correlation IDs and sanitized logs

[No sources needed since this section provides general guidance]