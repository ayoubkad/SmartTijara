# Database Schema & Migrations

<cite>
**Referenced Files in This Document**
- [V1__init_schema.sql](file://api-gateway/src/main/resources/db/migration/V1__init_schema.sql)
- [V2__add_sellers_table.sql](file://api-gateway/src/main/resources/db/migration/V2__add_sellers_table.sql)
- [V3__add_seller_plan.sql](file://api-gateway/src/main/resources/db/migration/V3__add_seller_plan.sql)
- [V4__add_product_ai_status.sql](file://api-gateway/src/main/resources/db/migration/V4__add_product_ai_status.sql)
- [V5__add_product_cover_image_url.sql](file://api-gateway/src/main/resources/db/migration/V5__add_product_cover_image_url.sql)
- [V6__add_seller_personal_phone.sql](file://api-gateway/src/main/resources/db/migration/V6__add_seller_personal_phone.sql)
- [V7__add_pgvector_and_product_embeddings.sql](file://api-gateway/src/main/resources/db/migration/V7__add_pgvector_and_product_embeddings.sql)
- [V8__add_product_fts.sql](file://api-gateway/src/main/resources/db/migration/V8__add_product_fts.sql)
- [V9__add_product_embeddings_hnsw_index_concurrently.sql](file://api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql)
- [V10__add_seller_custom_prompt.sql](file://api-gateway/src/main/resources/db/migration/V10__add_seller_custom_prompt.sql)
- [V12__add_conversations_table.sql](file://api-gateway/src/main/resources/db/migration/V12__add_conversations_table.sql)
- [V13__add_last_message_role.sql](file://api-gateway/src/main/resources/db/migration/V13__add_last_message_role.sql)
- [V14__add_conversation_previous_status.sql](file://api-gateway/src/main/resources/db/migration/V14__add_conversation_previous_status.sql)
- [V15__conversations_normalize_phones_unique_constraint.sql](file://api-gateway/src/main/resources/db/migration/V15__conversations_normalize_phones_unique_constraint.sql)
- [V16__add_conversation_last_message_id.sql](file://api-gateway/src/main/resources/db/migration/V16__add_conversation_last_message_id.sql)
- [V17__add_failed_agent_replies.sql](file://api-gateway/src/main/resources/db/migration/V17__add_failed_agent_replies.sql)
- [V18__add_seller_whatsapp_onboarding.sql](file://api-gateway/src/main/resources/db/migration/V18__add_seller_whatsapp_onboarding.sql)
- [init-extensions.sql](file://postgres-init/init-extensions.sql)
- [ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)
- [Product.java](file://api-gateway/src/main/java/com/smarttijara/product/Product.java)
- [ProductRepository.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductRepository.java)
- [Conversation.java](file://api-gateway/src/main/java/com/smarttijara/conversation/Conversation.java)
- [ConversationRepository.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationRepository.java)
- [FailedAgentReply.java](file://api-gateway/src/main/java/com/smarttijara/conversation/FailedAgentReply.java)
- [FailedAgentReplyRepository.java](file://api-gateway/src/main/java/com/smarttijara/conversation/FailedAgentReplyRepository.java)
- [Seller.java](file://api-gateway/src/main/java/com/smarttijara/auth/Seller.java)
- [SellerRepository.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerRepository.java)
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [TestFlywayPostgresConfiguration.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/TestFlywayPostgresConfiguration.java)
- [PgVectorPostgresContainer.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/PgVectorPostgresContainer.java)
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
This document provides comprehensive data model documentation for the SmartTijara PostgreSQL database schema with pgvector support. It covers entity relationships among sellers, conversations, products, and failed agent replies, detailing field definitions, data types, primary and foreign keys, indexes, and constraints. It also explains the schema evolution via Flyway migrations, vector index management, validation rules, referential integrity, common queries and search patterns, performance considerations, data lifecycle and retention, and operational procedures for migrations, backups, and maintenance.

## Project Structure
The database schema is managed through Flyway migrations located under the API gateway module’s resources. The schema evolves incrementally through numbered migration files. Supporting initialization scripts enable PostgreSQL extensions (notably pgvector), and shell scripts assist in ensuring vector indexes exist after schema updates. Java domain entities and repositories define the ORM mapping and persistence logic.

```mermaid
graph TB
subgraph "Migrations"
V1["V1__init_schema.sql"]
V2["V2__add_sellers_table.sql"]
V3["V3__add_seller_plan.sql"]
V4["V4__add_product_ai_status.sql"]
V5["V5__add_product_cover_image_url.sql"]
V6["V6__add_seller_personal_phone.sql"]
V7["V7__add_pgvector_and_product_embeddings.sql"]
V8["V8__add_product_fts.sql"]
V9["V9__add_product_embeddings_hnsw_index_concurrently.sql"]
V10["V10__add_seller_custom_prompt.sql"]
V12["V12__add_conversations_table.sql"]
V13["V13__add_last_message_role.sql"]
V14["V14__add_conversation_previous_status.sql"]
V15["V15__conversations_normalize_phones_unique_constraint.sql"]
V16["V16__add_conversation_last_message_id.sql"]
V17["V17__add_failed_agent_replies.sql"]
V18["V18__add_seller_whatsapp_onboarding.sql"]
end
subgraph "Extensions"
EXT["init-extensions.sql"]
end
subgraph "Operations"
SH["ensure_vector_index.sh"]
end
EXT --> V7
V7 --> V9
V9 --> SH
```

**Diagram sources**
- [V1__init_schema.sql](file://api-gateway/src/main/resources/db/migration/V1__init_schema.sql)
- [V2__add_sellers_table.sql](file://api-gateway/src/main/resources/db/migration/V2__add_sellers_table.sql)
- [V3__add_seller_plan.sql](file://api-gateway/src/main/resources/db/migration/V3__add_seller_plan.sql)
- [V4__add_product_ai_status.sql](file://api-gateway/src/main/resources/db/migration/V4__add_product_ai_status.sql)
- [V5__add_product_cover_image_url.sql](file://api-gateway/src/main/resources/db/migration/V5__add_product_cover_image_url.sql)
- [V6__add_seller_personal_phone.sql](file://api-gateway/src/main/resources/db/migration/V6__add_seller_personal_phone.sql)
- [V7__add_pgvector_and_product_embeddings.sql](file://api-gateway/src/main/resources/db/migration/V7__add_pgvector_and_product_embeddings.sql)
- [V8__add_product_fts.sql](file://api-gateway/src/main/resources/db/migration/V8__add_product_fts.sql)
- [V9__add_product_embeddings_hnsw_index_concurrently.sql](file://api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql)
- [V10__add_seller_custom_prompt.sql](file://api-gateway/src/main/resources/db/migration/V10__add_seller_custom_prompt.sql)
- [V12__add_conversations_table.sql](file://api-gateway/src/main/resources/db/migration/V12__add_conversations_table.sql)
- [V13__add_last_message_role.sql](file://api-gateway/src/main/resources/db/migration/V13__add_last_message_role.sql)
- [V14__add_conversation_previous_status.sql](file://api-gateway/src/main/resources/db/migration/V14__add_conversation_previous_status.sql)
- [V15__conversations_normalize_phones_unique_constraint.sql](file://api-gateway/src/main/resources/db/migration/V15__conversations_normalize_phones_unique_constraint.sql)
- [V16__add_conversation_last_message_id.sql](file://api-gateway/src/main/resources/db/migration/V16__add_conversation_last_message_id.sql)
- [V17__add_failed_agent_replies.sql](file://api-gateway/src/main/resources/db/migration/V17__add_failed_agent_replies.sql)
- [V18__add_seller_whatsapp_onboarding.sql](file://api-gateway/src/main/resources/db/migration/V18__add_seller_whatsapp_onboarding.sql)
- [init-extensions.sql](file://postgres-init/init-extensions.sql)
- [ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)

**Section sources**
- [V1__init_schema.sql](file://api-gateway/src/main/resources/db/migration/V1__init_schema.sql)
- [V2__add_sellers_table.sql](file://api-gateway/src/main/resources/db/migration/V2__add_sellers_table.sql)
- [V7__add_pgvector_and_product_embeddings.sql](file://api-gateway/src/main/resources/db/migration/V7__add_pgvector_and_product_embeddings.sql)
- [V9__add_product_embeddings_hnsw_index_concurrently.sql](file://api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql)
- [init-extensions.sql](file://postgres-init/init-extensions.sql)
- [ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)

## Core Components
This section documents the core database entities and their relationships, derived from the migrations and Java domain classes.

- Sellers
  - Purpose: Stores seller profiles and onboarding metadata.
  - Key fields: identifiers, contact info, plan, prompts, and onboarding flags.
  - Constraints: Unique constraints on normalized phone numbers per seller; optional personal phone number.
  - Related to: Conversations (via customer phone), Products (AI ingestion triggers), FailedAgentReply (agent reply failures).

- Conversations
  - Purpose: Stores customer conversations with status tracking and last message metadata.
  - Key fields: customer phone (normalized), status, previous status, last message role, last message ID, timestamps.
  - Constraints: Unique constraint on normalized phone per seller; foreign key to Sellers via phone normalization.
  - Related to: FailedAgentReply (failed replies associated with conversation).

- Products
  - Purpose: Stores product listings with AI ingestion status, cover image URL, and vector embeddings.
  - Key fields: identifiers, metadata, AI status, cover image URL, embeddings vector, FTS text search column.
  - Indexes: Vector index for similarity search; Full Text Search index; unique constraints on seller-product combinations.
  - Related to: Sellers (owner), Conversations (context for search/recommendation).

- Failed Agent Replies
  - Purpose: Tracks failed agent replies for diagnostics and retry workflows.
  - Key fields: conversation association, payload, error details, timestamps.
  - Related to: Conversations (failure context).

```mermaid
erDiagram
SELLER {
uuid id PK
string external_id
string email
string name
string phone
string personal_phone
string plan
text custom_prompt
boolean whatsapp_onboarded
timestamp created_at
timestamp updated_at
}
CONVERSATION {
uuid id PK
uuid seller_id FK
string customer_phone
string status
string previous_status
string last_message_role
string last_message_id
timestamp created_at
timestamp updated_at
}
PRODUCT {
uuid id PK
uuid seller_id FK
string name
text description
decimal price
string currency
string cover_image_url
string ai_status
text search_tsv
vector embeddings
timestamp created_at
timestamp updated_at
}
FAILED_AGENT_REPLY {
uuid id PK
uuid conversation_id FK
jsonb payload
text error_message
timestamp created_at
}
SELLER ||--o{ CONVERSATION : "owns"
SELLER ||--o{ PRODUCT : "owns"
CONVERSATION ||--o{ FAILED_AGENT_REPLY : "has"
```

**Diagram sources**
- [V2__add_sellers_table.sql](file://api-gateway/src/main/resources/db/migration/V2__add_sellers_table.sql)
- [V3__add_seller_plan.sql](file://api-gateway/src/main/resources/db/migration/V3__add_seller_plan.sql)
- [V6__add_seller_personal_phone.sql](file://api-gateway/src/main/resources/db/migration/V6__add_seller_personal_phone.sql)
- [V10__add_seller_custom_prompt.sql](file://api-gateway/src/main/resources/db/migration/V10__add_seller_custom_prompt.sql)
- [V18__add_seller_whatsapp_onboarding.sql](file://api-gateway/src/main/resources/db/migration/V18__add_seller_whatsapp_onboarding.sql)
- [V12__add_conversations_table.sql](file://api-gateway/src/main/resources/db/migration/V12__add_conversations_table.sql)
- [V13__add_last_message_role.sql](file://api-gateway/src/main/resources/db/migration/V13__add_last_message_role.sql)
- [V14__add_conversation_previous_status.sql](file://api-gateway/src/main/resources/db/migration/V14__add_conversation_previous_status.sql)
- [V15__conversations_normalize_phones_unique_constraint.sql](file://api-gateway/src/main/resources/db/migration/V15__conversations_normalize_phones_unique_constraint.sql)
- [V16__add_conversation_last_message_id.sql](file://api-gateway/src/main/resources/db/migration/V16__add_conversation_last_message_id.sql)
- [V17__add_failed_agent_replies.sql](file://api-gateway/src/main/resources/db/migration/V17__add_failed_agent_replies.sql)
- [V4__add_product_ai_status.sql](file://api-gateway/src/main/resources/db/migration/V4__add_product_ai_status.sql)
- [V5__add_product_cover_image_url.sql](file://api-gateway/src/main/resources/db/migration/V5__add_product_cover_image_url.sql)
- [V7__add_pgvector_and_product_embeddings.sql](file://api-gateway/src/main/resources/db/migration/V7__add_pgvector_and_product_embeddings.sql)
- [V8__add_product_fts.sql](file://api-gateway/src/main/resources/db/migration/V8__add_product_fts.sql)

**Section sources**
- [Seller.java](file://api-gateway/src/main/java/com/smarttijara/auth/Seller.java)
- [SellerRepository.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerRepository.java)
- [Conversation.java](file://api-gateway/src/main/java/com/smarttijara/conversation/Conversation.java)
- [ConversationRepository.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationRepository.java)
- [Product.java](file://api-gateway/src/main/java/com/smarttijara/product/Product.java)
- [ProductRepository.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductRepository.java)
- [FailedAgentReply.java](file://api-gateway/src/main/java/com/smarttijara/conversation/FailedAgentReply.java)
- [FailedAgentReplyRepository.java](file://api-gateway/src/main/java/com/smarttijara/conversation/FailedAgentReplyRepository.java)

## Architecture Overview
The database architecture centers on PostgreSQL with pgvector for vector similarity search and full-text search capabilities. Flyway manages schema evolution through ordered migrations. Extensions are initialized during container startup. Vector indexes are maintained via dedicated scripts to ensure availability after migrations.

```mermaid
graph TB
APP["API Gateway Application"]
FW["Flyway Migrations"]
PG["PostgreSQL"]
EXT["pgvector + FTS Extensions"]
IDX["Vector Index (HNSW)"]
FTS["Full Text Search Index"]
APP --> FW
FW --> PG
PG --> EXT
PG --> IDX
PG --> FTS
```

**Diagram sources**
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [init-extensions.sql](file://postgres-init/init-extensions.sql)
- [V7__add_pgvector_and_product_embeddings.sql](file://api-gateway/src/main/resources/db/migration/V7__add_pgvector_and_product_embeddings.sql)
- [V8__add_product_fts.sql](file://api-gateway/src/main/resources/db/migration/V8__add_product_fts.sql)
- [V9__add_product_embeddings_hnsw_index_concurrently.sql](file://api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql)
- [ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)

## Detailed Component Analysis

### Sellers Entity
- Purpose: Central identity and profile for sellers, including onboarding and prompt customization.
- Primary key: id
- Notable constraints:
  - Unique external_id
  - Unique normalized phone per seller (enforced via unique constraint)
- Related entities:
  - Owns Products
  - Creates Conversations (customer phone linkage)
  - Triggers FailedAgentReply entries

```mermaid
classDiagram
class Seller {
+uuid id
+string external_id
+string email
+string name
+string phone
+string personal_phone
+string plan
+text custom_prompt
+boolean whatsapp_onboarded
+timestamp created_at
+timestamp updated_at
}
```

**Diagram sources**
- [V2__add_sellers_table.sql](file://api-gateway/src/main/resources/db/migration/V2__add_sellers_table.sql)
- [V3__add_seller_plan.sql](file://api-gateway/src/main/resources/db/migration/V3__add_seller_plan.sql)
- [V6__add_seller_personal_phone.sql](file://api-gateway/src/main/resources/db/migration/V6__add_seller_personal_phone.sql)
- [V10__add_seller_custom_prompt.sql](file://api-gateway/src/main/resources/db/migration/V10__add_seller_custom_prompt.sql)
- [V18__add_seller_whatsapp_onboarding.sql](file://api-gateway/src/main/resources/db/migration/V18__add_seller_whatsapp_onboarding.sql)

**Section sources**
- [Seller.java](file://api-gateway/src/main/java/com/smarttijara/auth/Seller.java)
- [SellerRepository.java](file://api-gateway/src/main/java/com/smarttijara/auth/SellerRepository.java)

### Conversations Entity
- Purpose: Manages customer conversations with status tracking and last message metadata.
- Primary key: id
- Foreign key: seller_id references Sellers.id
- Unique constraint: normalized customer_phone per seller_id
- Additional fields: status, previous_status, last_message_role, last_message_id
- Related entities:
  - Owns FailedAgentReply entries
  - Linked to Products via search/recommendation context

```mermaid
classDiagram
class Conversation {
+uuid id
+uuid seller_id
+string customer_phone
+string status
+string previous_status
+string last_message_role
+string last_message_id
+timestamp created_at
+timestamp updated_at
}
class FailedAgentReply {
+uuid id
+uuid conversation_id
+jsonb payload
+text error_message
+timestamp created_at
}
Conversation "1" o-- "0..*" FailedAgentReply : "has"
```

**Diagram sources**
- [V12__add_conversations_table.sql](file://api-gateway/src/main/resources/db/migration/V12__add_conversations_table.sql)
- [V13__add_last_message_role.sql](file://api-gateway/src/main/resources/db/migration/V13__add_last_message_role.sql)
- [V14__add_conversation_previous_status.sql](file://api-gateway/src/main/resources/db/migration/V14__add_conversation_previous_status.sql)
- [V15__conversations_normalize_phones_unique_constraint.sql](file://api-gateway/src/main/resources/db/migration/V15__conversations_normalize_phones_unique_constraint.sql)
- [V16__add_conversation_last_message_id.sql](file://api-gateway/src/main/resources/db/migration/V16__add_conversation_last_message_id.sql)
- [V17__add_failed_agent_replies.sql](file://api-gateway/src/main/resources/db/migration/V17__add_failed_agent_replies.sql)

**Section sources**
- [Conversation.java](file://api-gateway/src/main/java/com/smarttijara/conversation/Conversation.java)
- [ConversationRepository.java](file://api-gateway/src/main/java/com/smarttijara/conversation/ConversationRepository.java)
- [FailedAgentReply.java](file://api-gateway/src/main/java/com/smarttijara/conversation/FailedAgentReply.java)
- [FailedAgentReplyRepository.java](file://api-gateway/src/main/java/com/smarttijara/conversation/FailedAgentReplyRepository.java)

### Products Entity
- Purpose: Stores product catalog with AI ingestion status, cover images, and vector embeddings for similarity search.
- Primary key: id
- Foreign key: seller_id references Sellers.id
- Unique constraints: seller_id + name combination enforced
- Vector column: embeddings (pgvector)
- Full-text search column: search_tsv
- Indexes:
  - Vector index for HNSW similarity search
  - GIN index for full-text search
- Related entities:
  - Owned by Sellers
  - Used in search/recommendation contexts with Conversations

```mermaid
classDiagram
class Product {
+uuid id
+uuid seller_id
+string name
+text description
+decimal price
+string currency
+string cover_image_url
+string ai_status
+text search_tsv
+vector embeddings
+timestamp created_at
+timestamp updated_at
}
```

**Diagram sources**
- [V4__add_product_ai_status.sql](file://api-gateway/src/main/resources/db/migration/V4__add_product_ai_status.sql)
- [V5__add_product_cover_image_url.sql](file://api-gateway/src/main/resources/db/migration/V5__add_product_cover_image_url.sql)
- [V7__add_pgvector_and_product_embeddings.sql](file://api-gateway/src/main/resources/db/migration/V7__add_pgvector_and_product_embeddings.sql)
- [V8__add_product_fts.sql](file://api-gateway/src/main/resources/db/migration/V8__add_product_fts.sql)

**Section sources**
- [Product.java](file://api-gateway/src/main/java/com/smarttijara/product/Product.java)
- [ProductRepository.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductRepository.java)

### Migration Workflow and Vector Index Management
- Initialization: pgvector extension enabled via init script.
- Schema evolution: Flyway applies migrations in order.
- Vector index creation: Dedicated migration creates HNSW index concurrently; a shell script ensures index existence after upgrades.

```mermaid
sequenceDiagram
participant Dev as "Developer"
participant Flyway as "Flyway"
participant DB as "PostgreSQL"
participant Script as "ensure_vector_index.sh"
Dev->>Flyway : Run migrations
Flyway->>DB : Apply V7 (embeddings)
Flyway->>DB : Apply V9 (HNSW index)
DB-->>Flyway : Success
Flyway->>Script : Trigger index verification
Script->>DB : Ensure HNSW index exists
DB-->>Script : Verified
```

**Diagram sources**
- [V7__add_pgvector_and_product_embeddings.sql](file://api-gateway/src/main/resources/db/migration/V7__add_pgvector_and_product_embeddings.sql)
- [V9__add_product_embeddings_hnsw_index_concurrently.sql](file://api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql)
- [ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)

**Section sources**
- [init-extensions.sql](file://postgres-init/init-extensions.sql)
- [ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)

## Dependency Analysis
- Sellers → Products: One-to-many ownership
- Sellers → Conversations: One-to-many customer conversations
- Conversations → FailedAgentReply: One-to-many failure records
- Products ↔ Conversations: Indirect relationship via search/recommendation context

```mermaid
graph LR
SELLER["Seller"] --> PRODUCT["Product"]
SELLER --> CONVERSATION["Conversation"]
CONVERSATION --> FAILED_AGENT_REPLY["FailedAgentReply"]
```

**Diagram sources**
- [V2__add_sellers_table.sql](file://api-gateway/src/main/resources/db/migration/V2__add_sellers_table.sql)
- [V12__add_conversations_table.sql](file://api-gateway/src/main/resources/db/migration/V12__add_conversations_table.sql)
- [V17__add_failed_agent_replies.sql](file://api-gateway/src/main/resources/db/migration/V17__add_failed_agent_replies.sql)

**Section sources**
- [V2__add_sellers_table.sql](file://api-gateway/src/main/resources/db/migration/V2__add_sellers_table.sql)
- [V12__add_conversations_table.sql](file://api-gateway/src/main/resources/db/migration/V12__add_conversations_table.sql)
- [V17__add_failed_agent_replies.sql](file://api-gateway/src/main/resources/db/migration/V17__add_failed_agent_replies.sql)

## Performance Considerations
- Vector similarity search
  - Use HNSW index for efficient nearest neighbor retrieval.
  - Prefer scalar filters before vector similarity to reduce candidate set.
- Full-text search
  - Leverage GIN index on tsv column for fast text matching.
- Concurrency
  - Use concurrent index creation to minimize downtime.
- Maintenance
  - Regularly rebuild or reindex vector indexes if data distribution shifts significantly.
  - Monitor index size and query performance metrics.

[No sources needed since this section provides general guidance]

## Troubleshooting Guide
- Vector index missing after upgrade
  - Run the index verification script to recreate the HNSW index if absent.
- Migration errors
  - Verify Flyway metadata and checksums; resolve conflicts by aligning migration versions.
- Test environment setup
  - Use the provided Postgres container with pgvector enabled for local testing.

**Section sources**
- [ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)
- [TestFlywayPostgresConfiguration.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/TestFlywayPostgresConfiguration.java)
- [PgVectorPostgresContainer.java](file://api-gateway/src/test/java/com/smarttijara/testsupport/PgVectorPostgresContainer.java)

## Conclusion
The SmartTijara database schema leverages PostgreSQL with pgvector to power product search and recommendation workflows, while maintaining robust conversation and seller management. Flyway-driven migrations ensure controlled evolution, and dedicated scripts maintain vector indexes. The documented entities, constraints, and indexes provide a solid foundation for scalable, searchable commerce data management.

[No sources needed since this section summarizes without analyzing specific files]

## Appendices

### Appendix A: Migration Timeline and Highlights
- V1: Initial schema bootstrap
- V2: Add sellers table
- V3: Add seller plan
- V4: Add product AI status
- V5: Add product cover image URL
- V6: Add seller personal phone
- V7: Add pgvector and product embeddings
- V8: Add product FTS
- V9: Add product embeddings HNSW index concurrently
- V10: Add seller custom prompt
- V12: Add conversations table
- V13: Add last message role
- V14: Add conversation previous status
- V15: Normalize phones and unique constraint
- V16: Add conversation last message ID
- V17: Add failed agent replies
- V18: Add seller WhatsApp onboarding

**Section sources**
- [V1__init_schema.sql](file://api-gateway/src/main/resources/db/migration/V1__init_schema.sql)
- [V2__add_sellers_table.sql](file://api-gateway/src/main/resources/db/migration/V2__add_sellers_table.sql)
- [V3__add_seller_plan.sql](file://api-gateway/src/main/resources/db/migration/V3__add_seller_plan.sql)
- [V4__add_product_ai_status.sql](file://api-gateway/src/main/resources/db/migration/V4__add_product_ai_status.sql)
- [V5__add_product_cover_image_url.sql](file://api-gateway/src/main/resources/db/migration/V5__add_product_cover_image_url.sql)
- [V6__add_seller_personal_phone.sql](file://api-gateway/src/main/resources/db/migration/V6__add_seller_personal_phone.sql)
- [V7__add_pgvector_and_product_embeddings.sql](file://api-gateway/src/main/resources/db/migration/V7__add_pgvector_and_product_embeddings.sql)
- [V8__add_product_fts.sql](file://api-gateway/src/main/resources/db/migration/V8__add_product_fts.sql)
- [V9__add_product_embeddings_hnsw_index_concurrently.sql](file://api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql)
- [V10__add_seller_custom_prompt.sql](file://api-gateway/src/main/resources/db/migration/V10__add_seller_custom_prompt.sql)
- [V12__add_conversations_table.sql](file://api-gateway/src/main/resources/db/migration/V12__add_conversations_table.sql)
- [V13__add_last_message_role.sql](file://api-gateway/src/main/resources/db/migration/V13__add_last_message_role.sql)
- [V14__add_conversation_previous_status.sql](file://api-gateway/src/main/resources/db/migration/V14__add_conversation_previous_status.sql)
- [V15__conversations_normalize_phones_unique_constraint.sql](file://api-gateway/src/main/resources/db/migration/V15__conversations_normalize_phones_unique_constraint.sql)
- [V16__add_conversation_last_message_id.sql](file://api-gateway/src/main/resources/db/migration/V16__add_conversation_last_message_id.sql)
- [V17__add_failed_agent_replies.sql](file://api-gateway/src/main/resources/db/migration/V17__add_failed_agent_replies.sql)
- [V18__add_seller_whatsapp_onboarding.sql](file://api-gateway/src/main/resources/db/migration/V18__add_seller_whatsapp_onboarding.sql)

### Appendix B: Example Queries and Search Patterns
- Find similar products by embedding vector
  - Use vector distance functions with HNSW index; apply scalar filters first.
- Full-text search on product descriptions
  - Use GIN index on tsv column with text search operators.
- Conversation-based product recommendations
  - Join Conversations with Products using seller context and embedding similarity.

[No sources needed since this section provides general guidance]

### Appendix C: Data Lifecycle and Retention
- Embedding lifecycle
  - Generated during product ingestion; refreshed on updates.
- Conversation retention
  - Define TTL policies for old conversations; archive or purge per business needs.
- Audit and compliance
  - Maintain logs for embedding updates and index rebuilds.

[No sources needed since this section provides general guidance]

### Appendix D: Backup and Maintenance Procedures
- Backups
  - Use logical backups for schema and data; ensure pgvector extension compatibility.
- Maintenance
  - Periodic vacuum/analyze; reindex vector indexes if degradation observed.
- Monitoring
  - Track index sizes, query performance, and migration status.

[No sources needed since this section provides general guidance]