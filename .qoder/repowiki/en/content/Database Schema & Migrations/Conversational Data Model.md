# Conversational Data Model

<cite>
**Referenced Files in This Document**
- [Conversation.java](file://api-gateway/src/main/java/com/smarttijara/conversation/Conversation.java)
- [FailedAgentReply.java](file://api-gateway/src/main/java/com/smarttijara/conversation/FailedAgentReply.java)
- [PhoneNormalizer.java](file://api-gateway/src/main/java/com/smarttijara/common/PhoneNormalizer.java)
- [MessageClassifier.java](file://api-gateway/src/main/java/com/smarttijara/conversation/MessageClassifier.java)
- [V12__add_conversations_table.sql](file://api-gateway/src/main/resources/db/migration/V12__add_conversations_table.sql)
- [V15__conversations_normalize_phones_unique_constraint.sql](file://api-gateway/src/main/resources/db/migration/V15__conversations_normalize_phones_unique_constraint.sql)
- [V17__add_failed_agent_replies.sql](file://api-gateway/src/main/resources/db/migration/V17__add_failed_agent_replies.sql)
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
This document describes the conversational data model for SmartTijara, focusing on the persistence of conversations, messages, and customer interactions. It covers the conversations table schema, phone normalization and deduplication, status tracking, message metadata, and the failed agent replies table for error handling and retries. It also documents indexing strategies, performance optimizations for real-time chat, lifecycle management, threading, status transitions, query patterns, retention, deduplication, and state management.

## Project Structure
The conversational domain spans Java JPA entities and PostgreSQL migrations:
- Entities define the persisted model for conversations and failed agent replies.
- Migrations define the canonical schema, constraints, and indexes.
- Utilities provide phone normalization and status classification logic used during ingestion and processing.

```mermaid
graph TB
subgraph "Java Entities"
Conv["Conversation.java"]
FAR["FailedAgentReply.java"]
PC["MessageClassifier.java"]
PN["PhoneNormalizer.java"]
end
subgraph "Database Schema"
SQL12["V12__add_conversations_table.sql"]
SQL15["V15__conversations_normalize_phones_unique_constraint.sql"]
SQL17["V17__add_failed_agent_replies.sql"]
end
Conv --> SQL12
Conv --> SQL15
FDR["FailedAgentReplyService / Repository"] --> SQL17
PC --> Conv
PN --> Conv
```

**Diagram sources**
- [Conversation.java:1-181](file://api-gateway/src/main/java/com/smarttijara/conversation/Conversation.java#L1-L181)
- [FailedAgentReply.java:1-42](file://api-gateway/src/main/java/com/smarttijara/conversation/FailedAgentReply.java#L1-L42)
- [MessageClassifier.java:1-78](file://api-gateway/src/main/java/com/smarttijara/conversation/MessageClassifier.java#L1-L78)
- [PhoneNormalizer.java:1-25](file://api-gateway/src/main/java/com/smarttijara/common/PhoneNormalizer.java#L1-L25)
- [V12__add_conversations_table.sql:1-25](file://api-gateway/src/main/resources/db/migration/V12__add_conversations_table.sql#L1-L25)
- [V15__conversations_normalize_phones_unique_constraint.sql:1-63](file://api-gateway/src/main/resources/db/migration/V15__conversations_normalize_phones_unique_constraint.sql#L1-L63)
- [V17__add_failed_agent_replies.sql:1-12](file://api-gateway/src/main/resources/db/migration/V17__add_failed_agent_replies.sql#L1-L12)

**Section sources**
- [Conversation.java:1-181](file://api-gateway/src/main/java/com/smarttijara/conversation/Conversation.java#L1-L181)
- [FailedAgentReply.java:1-42](file://api-gateway/src/main/java/com/smarttijara/conversation/FailedAgentReply.java#L1-L42)
- [MessageClassifier.java:1-78](file://api-gateway/src/main/java/com/smarttijara/conversation/MessageClassifier.java#L1-L78)
- [PhoneNormalizer.java:1-25](file://api-gateway/src/main/java/com/smarttijara/common/PhoneNormalizer.java#L1-L25)
- [V12__add_conversations_table.sql:1-25](file://api-gateway/src/main/resources/db/migration/V12__add_conversations_table.sql#L1-L25)
- [V15__conversations_normalize_phones_unique_constraint.sql:1-63](file://api-gateway/src/main/resources/db/migration/V15__conversations_normalize_phones_unique_constraint.sql#L1-L63)
- [V17__add_failed_agent_replies.sql:1-12](file://api-gateway/src/main/resources/db/migration/V17__add_failed_agent_replies.sql#L1-L12)

## Core Components
- Conversations table: Stores per-seller, per-customer threads with status, priority, and activity timestamps. Includes message metadata (last message content, role, and external ID).
- Failed agent replies table: Tracks agent reply failures with error reasons and resolution state for retry workflows.
- Phone normalization: Canonicalizes Moroccan phone numbers to a standard international-like format to prevent duplicates.
- Status classification: Classifies incoming messages into statuses (requires attention, hot lead, AI handling, human taken, resolved) and computes priority deltas.

**Section sources**
- [Conversation.java:18-75](file://api-gateway/src/main/java/com/smarttijara/conversation/Conversation.java#L18-L75)
- [FailedAgentReply.java:14-41](file://api-gateway/src/main/java/com/smarttijara/conversation/FailedAgentReply.java#L14-L41)
- [PhoneNormalizer.java:10-23](file://api-gateway/src/main/java/com/smarttijara/common/PhoneNormalizer.java#L10-L23)
- [MessageClassifier.java:36-69](file://api-gateway/src/main/java/com/smarttijara/conversation/MessageClassifier.java#L36-L69)

## Architecture Overview
The conversational data model centers on two primary tables:
- conversations: tenant-scoped, normalized phone-based uniqueness, status tracking, and message metadata.
- failed_agent_replies: error log and retry queue for agent reply failures.

```mermaid
erDiagram
CONVERSATIONS {
uuid id PK
uuid seller_id FK
varchar customer_phone
varchar customer_name
text last_message
varchar last_message_role
varchar last_message_id
varchar status
integer priority_score
timestamptz last_activity
timestamptz created_at
timestamptz updated_at
}
FAILED_AGENT_REPLIES {
bigint id PK
uuid seller_id
varchar phone
text agent_reply
text error_reason
timestamptz created_at
boolean resolved
}
CONVERSATIONS ||--o{ FAILED_AGENT_REPLIES : "related to agent replies"
```

**Diagram sources**
- [V12__add_conversations_table.sql:1-25](file://api-gateway/src/main/resources/db/migration/V12__add_conversations_table.sql#L1-L25)
- [V15__conversations_normalize_phones_unique_constraint.sql:54-62](file://api-gateway/src/main/resources/db/migration/V15__conversations_normalize_phones_unique_constraint.sql#L54-L62)
- [V17__add_failed_agent_replies.sql:1-12](file://api-gateway/src/main/resources/db/migration/V17__add_failed_agent_replies.sql#L1-L12)

## Detailed Component Analysis

### Conversations Table Schema
- Purpose: Per-seller, per-customer conversation thread with status, priority, and activity metadata.
- Key fields:
  - seller_id: tenant identifier.
  - customer_phone: normalized phone number (unique per seller).
  - customer_name: optional customer name.
  - last_message, last_message_role, last_message_id: message metadata for UI and threading.
  - status: enumerated status with constraints.
  - priority_score: numeric priority derived from message classification.
  - last_activity: timestamp of most recent activity.
  - created_at, updated_at: audit timestamps.
- Constraints and indexes:
  - Unique constraint on (seller_id, customer_phone) enforced via a named constraint after normalization.
  - Indexes on (seller_id, status) and (seller_id, last_activity) to support real-time dashboards and sorting.
- Status values and transitions:
  - Enumerated statuses include requires_attention, hot_lead, ai_handling, human_taken, resolved.
  - Transitions are managed by classification and manual updates; previous_status captures prior state for analytics.

```mermaid
classDiagram
class Conversation {
+UUID id
+UUID sellerId
+String customerPhone
+String customerName
+String lastMessage
+String lastMessageRole
+String lastMessageId
+String status
+Integer priorityScore
+Instant lastActivity
+Instant createdAt
+Instant updatedAt
+String previousStatus
}
```

**Diagram sources**
- [Conversation.java:31-75](file://api-gateway/src/main/java/com/smarttijara/conversation/Conversation.java#L31-L75)

**Section sources**
- [Conversation.java:18-75](file://api-gateway/src/main/java/com/smarttijara/conversation/Conversation.java#L18-L75)
- [V12__add_conversations_table.sql:1-25](file://api-gateway/src/main/resources/db/migration/V12__add_conversations_table.sql#L1-L25)
- [V15__conversations_normalize_phones_unique_constraint.sql:54-62](file://api-gateway/src/main/resources/db/migration/V15__conversations_normalize_phones_unique_constraint.sql#L54-L62)

### Phone Normalization and Deduplication
- Normalization rules:
  - Removes non-digit characters.
  - Converts leading zero to country code prefix when length allows.
  - Adds country code prefix for 9-digit sequences starting with allowed prefixes.
- Deduplication strategy:
  - Migration removes duplicates by grouping on normalized phone and keeping the most recent record by last_activity, then updated_at, then id.
  - Enforces a named unique constraint on (seller_id, customer_phone) to prevent future duplicates.
- Impact:
  - Ensures single conversation per seller and normalized phone.
  - Prevents churn from various input formats.

```mermaid
flowchart TD
Start(["Normalize Phone"]) --> Clean["Remove non-digits"]
Clean --> CheckLeadZero{"Starts with '0' and length >= 9?"}
CheckLeadZero --> |Yes| Prefix0["Prefix with country code"]
CheckLeadZero --> |No| CheckLen9{"Length == 9 and starts with allowed digit?"}
CheckLen9 --> |Yes| Prefix9["Prefix with country code"]
CheckLen9 --> |No| Keep["Keep as-is"]
Prefix0 --> Done(["Normalized"])
Prefix9 --> Done
Keep --> Done
```

**Diagram sources**
- [PhoneNormalizer.java:10-23](file://api-gateway/src/main/java/com/smarttijara/common/PhoneNormalizer.java#L10-L23)
- [V15__conversations_normalize_phones_unique_constraint.sql:8-27](file://api-gateway/src/main/resources/db/migration/V15__conversations_normalize_phones_unique_constraint.sql#L8-L27)

**Section sources**
- [PhoneNormalizer.java:10-23](file://api-gateway/src/main/java/com/smarttijara/common/PhoneNormalizer.java#L10-L23)
- [V15__conversations_normalize_phones_unique_constraint.sql:1-63](file://api-gateway/src/main/resources/db/migration/V15__conversations_normalize_phones_unique_constraint.sql#L1-L63)

### Status Classification and Priority
- Classification logic:
  - Detects escalation and hot lead keywords to set appropriate statuses.
  - Defaults to AI handling for neutral messages.
- Priority scoring:
  - Provides priority deltas for escalations and hot leads to drive prioritization.
- Validation:
  - Normalizes and validates statuses to known set.

```mermaid
flowchart TD
In(["Incoming Message"]) --> Empty{"Has text?"}
Empty --> |No| AI["Set status: AI_HANDLING"]
Empty --> |Yes| Trim["Trim and normalize"]
Trim --> Escalation{"Contains escalation keywords?"}
Escalation --> |Yes| RA["Set status: REQUIRES_ATTENTION"]
Escalation --> |No| HotLead{"Contains hot lead keywords?"}
HotLead --> |Yes| HL["Set status: HOT_LEAD"]
HotLead --> |No| AI
```

**Diagram sources**
- [MessageClassifier.java:36-49](file://api-gateway/src/main/java/com/smarttijara/conversation/MessageClassifier.java#L36-L49)

**Section sources**
- [MessageClassifier.java:7-77](file://api-gateway/src/main/java/com/smarttijara/conversation/MessageClassifier.java#L7-L77)

### Failed Agent Replies Table
- Purpose: Capture agent reply failures with error context and resolution flag for retry workflows.
- Fields:
  - seller_id, phone: tenant and customer identity.
  - agent_reply: the reply payload that failed.
  - error_reason: optional reason for failure.
  - created_at: failure timestamp.
  - resolved: whether the issue is resolved.
- Indexing:
  - Partial index on unresolved items to efficiently query pending retries.

```mermaid
classDiagram
class FailedAgentReply {
+Long id
+UUID sellerId
+String phone
+String agentReply
+String errorReason
+Instant createdAt
+Boolean resolved
}
```

**Diagram sources**
- [FailedAgentReply.java:14-41](file://api-gateway/src/main/java/com/smarttijara/conversation/FailedAgentReply.java#L14-L41)

**Section sources**
- [FailedAgentReply.java:14-41](file://api-gateway/src/main/java/com/smarttijara/conversation/FailedAgentReply.java#L14-L41)
- [V17__add_failed_agent_replies.sql:1-12](file://api-gateway/src/main/resources/db/migration/V17__add_failed_agent_replies.sql#L1-L12)

### Conversation Lifecycle Management
- Creation:
  - Insert a new conversation row with normalized customer_phone and initial status.
- Activity:
  - Update last_activity and optionally last_message metadata on each inbound/outbound message.
- Status transitions:
  - Classify incoming messages to adjust status and priority_score.
  - Manual overrides supported; previous_status can capture prior state.
- Resolution:
  - Transition to resolved when the conversation concludes.
- Release and handoff:
  - Human agents can take over (human_taken) and later release back to AI handling.

```mermaid
stateDiagram-v2
[*] --> AI_HANDLING
AI_HANDLING --> REQUIRES_ATTENTION : "escalation detected"
AI_HANDLING --> HOT_LEAD : "hot lead detected"
AI_HANDLING --> HUMAN_TAKEN : "agent takeover"
REQUIRES_ATTENTION --> AI_HANDLING : "de-escalated"
REQUIRES_ATTENTION --> HUMAN_TAKEN : "agent takeover"
HOT_LEAD --> AI_HANDLING : "handled"
HUMAN_TAKEN --> AI_HANDLING : "release to AI"
HUMAN_TAKEN --> RESOLVED : "conversation closed"
AI_HANDLING --> RESOLVED : "auto-close or manual"
```

**Diagram sources**
- [MessageClassifier.java:9-14](file://api-gateway/src/main/java/com/smarttijara/conversation/MessageClassifier.java#L9-L14)
- [Conversation.java:57-67](file://api-gateway/src/main/java/com/smarttijara/conversation/Conversation.java#L57-L67)

**Section sources**
- [MessageClassifier.java:36-69](file://api-gateway/src/main/java/com/smarttijara/conversation/MessageClassifier.java#L36-L69)
- [Conversation.java:57-67](file://api-gateway/src/main/java/com/smarttijara/conversation/Conversation.java#L57-L67)

### Message Threading and Metadata
- Thread identity:
  - seller_id + normalized customer_phone forms the conversation thread.
- Message metadata:
  - last_message stores the latest message content.
  - last_message_role indicates sender role (e.g., user, agent, system).
  - last_message_id stores an external provider message ID for deduplication and reference.
- Ordering:
  - last_activity drives recency ordering for real-time dashboards.

**Section sources**
- [Conversation.java:48-55](file://api-gateway/src/main/java/com/smarttijara/conversation/Conversation.java#L48-L55)
- [V12__add_conversations_table.sql:6-11](file://api-gateway/src/main/resources/db/migration/V12__add_conversations_table.sql#L6-L11)

### Query Patterns and Analytics
- Conversation history:
  - Filter by seller_id and customer_phone to retrieve a specific thread.
  - Sort by last_activity for timeline views.
- Customer service workflows:
  - List open conversations by status and priority_score for triage.
  - Paginate by last_activity and status for agent queues.
- Analytics reporting:
  - Count conversations by status and time buckets.
  - Compute average time-to-first-response and resolution rates by status.
- Retention and cleanup:
  - Archive or delete resolved conversations older than policy thresholds.

[No sources needed since this section provides general guidance]

### Data Retention, Deduplication, and State Management
- Retention:
  - Define TTL on resolved or stale conversations; archive before deletion.
- Deduplication:
  - Use normalized phone and unique constraint to avoid duplicates.
  - Migration cleans existing duplicates by last_activity and timestamps.
- State management:
  - Maintain previous_status for trend analysis.
  - Use atomic updates to last_activity and status to preserve consistency.

**Section sources**
- [V15__conversations_normalize_phones_unique_constraint.sql:29-52](file://api-gateway/src/main/resources/db/migration/V15__conversations_normalize_phones_unique_constraint.sql#L29-L52)
- [Conversation.java:63-67](file://api-gateway/src/main/java/com/smarttijara/conversation/Conversation.java#L63-L67)

## Dependency Analysis
- Entities and migrations:
  - Conversation entity maps to the canonical schema defined by V12 and refined by V15.
  - FailedAgentReply entity maps to V17 schema.
- Utility dependencies:
  - PhoneNormalizer is used to normalize input before persistence.
  - MessageClassifier is used to derive status and priority during ingestion.

```mermaid
graph LR
PN["PhoneNormalizer.java"] --> Conv["Conversation.java"]
PC["MessageClassifier.java"] --> Conv
Conv --> SQL12["V12__add_conversations_table.sql"]
Conv --> SQL15["V15__conversations_normalize_phones_unique_constraint.sql"]
FARE["FailedAgentReply.java"] --> SQL17["V17__add_failed_agent_replies.sql"]
```

**Diagram sources**
- [PhoneNormalizer.java:10-23](file://api-gateway/src/main/java/com/smarttijara/common/PhoneNormalizer.java#L10-L23)
- [MessageClassifier.java:36-69](file://api-gateway/src/main/java/com/smarttijara/conversation/MessageClassifier.java#L36-L69)
- [Conversation.java:18-75](file://api-gateway/src/main/java/com/smarttijara/conversation/Conversation.java#L18-L75)
- [V12__add_conversations_table.sql:1-25](file://api-gateway/src/main/resources/db/migration/V12__add_conversations_table.sql#L1-L25)
- [V15__conversations_normalize_phones_unique_constraint.sql:1-63](file://api-gateway/src/main/resources/db/migration/V15__conversations_normalize_phones_unique_constraint.sql#L1-L63)
- [FailedAgentReply.java:14-41](file://api-gateway/src/main/java/com/smarttijara/conversation/FailedAgentReply.java#L14-L41)
- [V17__add_failed_agent_replies.sql:1-12](file://api-gateway/src/main/resources/db/migration/V17__add_failed_agent_replies.sql#L1-L12)

**Section sources**
- [Conversation.java:18-75](file://api-gateway/src/main/java/com/smarttijara/conversation/Conversation.java#L18-L75)
- [FailedAgentReply.java:14-41](file://api-gateway/src/main/java/com/smarttijara/conversation/FailedAgentReply.java#L14-L41)
- [PhoneNormalizer.java:10-23](file://api-gateway/src/main/java/com/smarttijara/common/PhoneNormalizer.java#L10-L23)
- [MessageClassifier.java:36-69](file://api-gateway/src/main/java/com/smarttijara/conversation/MessageClassifier.java#L36-L69)
- [V12__add_conversations_table.sql:1-25](file://api-gateway/src/main/resources/db/migration/V12__add_conversations_table.sql#L1-L25)
- [V15__conversations_normalize_phones_unique_constraint.sql:1-63](file://api-gateway/src/main/resources/db/migration/V15__conversations_normalize_phones_unique_constraint.sql#L1-L63)
- [V17__add_failed_agent_replies.sql:1-12](file://api-gateway/src/main/resources/db/migration/V17__add_failed_agent_replies.sql#L1-L12)

## Performance Considerations
- Indexing:
  - (seller_id, status) supports triage and queue queries.
  - (seller_id, last_activity DESC) optimizes real-time dashboards and pagination.
  - Partial index on failed_agent_replies(resolved=false) accelerates retry scans.
- Normalization:
  - Centralized normalization reduces duplication and improves join/select performance.
- Audit fields:
  - created_at and updated_at enable efficient time-range filtering and change tracking.
- Message metadata:
  - Storing last_message and last_message_role avoids expensive joins for UI rendering.

[No sources needed since this section provides general guidance]

## Troubleshooting Guide
- Duplicate conversations:
  - Verify normalized phone and unique constraint are applied; check migration logs for deduplication steps.
- Status anomalies:
  - Validate status normalization and classification logic; unknown statuses raise exceptions.
- Retry workflows:
  - Use unresolved partial index to scan pending failures; mark resolved upon successful retry.
- Phone format issues:
  - Ensure input passes through PhoneNormalizer before persistence.

**Section sources**
- [V15__conversations_normalize_phones_unique_constraint.sql:54-62](file://api-gateway/src/main/resources/db/migration/V15__conversations_normalize_phones_unique_constraint.sql#L54-L62)
- [MessageClassifier.java:59-69](file://api-gateway/src/main/java/com/smarttijara/conversation/MessageClassifier.java#L59-L69)
- [V17__add_failed_agent_replies.sql:11-12](file://api-gateway/src/main/resources/db/migration/V17__add_failed_agent_replies.sql#L11-L12)
- [PhoneNormalizer.java:10-23](file://api-gateway/src/main/java/com/smarttijara/common/PhoneNormalizer.java#L10-L23)

## Conclusion
The conversational data model for SmartTijara is designed around normalized phone-based threads, robust status tracking, and efficient indexing for real-time dashboards. Phone normalization and deduplication ensure data integrity, while message metadata and priority scoring support intelligent triage and analytics. The failed agent replies table provides a structured mechanism for error handling and retries. Together, these components enable scalable, maintainable, and observable customer interactions.

## Appendices
- Example fields and types summary:
  - Conversations: id, seller_id, customer_phone, customer_name, last_message, last_message_role, last_message_id, status, priority_score, last_activity, created_at, updated_at, previous_status.
  - Failed Agent Replies: id, seller_id, phone, agent_reply, error_reason, created_at, resolved.

[No sources needed since this section provides general guidance]