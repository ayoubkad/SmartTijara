# Core Business Entities

<cite>
**Referenced Files in This Document**
- [Seller.java](file://api-gateway/src/main/java/com/smarttijara/auth/Seller.java)
- [Product.java](file://api-gateway/src/main/java/com/smarttijara/product/Product.java)
- [V2__add_sellers_table.sql](file://api-gateway/src/main/resources/db/migration/V2__add_sellers_table.sql)
- [V3__add_seller_plan.sql](file://api-gateway/src/main/resources/db/migration/V3__add_seller_plan.sql)
- [V6__add_seller_personal_phone.sql](file://api-gateway/src/main/resources/db/migration/V6__add_seller_personal_phone.sql)
- [V10__add_seller_custom_prompt.sql](file://api-gateway/src/main/resources/db/migration/V10__add_seller_custom_prompt.sql)
- [V18__add_seller_whatsapp_onboarding.sql](file://api-gateway/src/main/resources/db/migration/V18__add_seller_whatsapp_onboarding.sql)
- [V4__add_product_ai_status.sql](file://api-gateway/src/main/resources/db/migration/V4__add_product_ai_status.sql)
- [V5__add_product_cover_image_url.sql](file://api-gateway/src/main/resources/db/migration/V5__add_product_cover_image_url.sql)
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

## Introduction
This document provides comprehensive data model documentation for SmartTijara’s core business entities: sellers and products. It explains table structures, field definitions, data types, validation rules, business constraints, and entity relationships. It also covers AI ingestion and e-commerce attributes, outlines CRUD and query patterns, and addresses data lifecycle management, business rule enforcement, and audit trail considerations.

## Project Structure
The data models are implemented as JPA entities backed by PostgreSQL migrations. Sellers and products are persisted in separate tables with explicit indexes and constraints. The seller entity integrates plan management and WhatsApp onboarding metadata, while the product entity includes AI ingestion tracking and cover image URL support.

```mermaid
graph TB
subgraph "Database Schema"
S["Table: sellers"]
P["Table: products"]
end
subgraph "JPA Entities"
E_S["Entity: Seller"]
E_P["Entity: Product"]
end
E_S --> |"maps to"| S
E_P --> |"maps to"| P
```

**Diagram sources**
- [Seller.java:26-29](file://api-gateway/src/main/java/com/smarttijara/auth/Seller.java#L26-L29)
- [Product.java:23-28](file://api-gateway/src/main/java/com/smarttijara/product/Product.java#L23-L28)
- [V2__add_sellers_table.sql:1-11](file://api-gateway/src/main/resources/db/migration/V2__add_sellers_table.sql#L1-L11)
- [V4__add_product_ai_status.sql:1-12](file://api-gateway/src/main/resources/db/migration/V4__add_product_ai_status.sql#L1-L12)
- [V5__add_product_cover_image_url.sql:1-2](file://api-gateway/src/main/resources/db/migration/V5__add_product_cover_image_url.sql#L1-L2)

**Section sources**
- [Seller.java:26-29](file://api-gateway/src/main/java/com/smarttijara/auth/Seller.java#L26-L29)
- [Product.java:23-28](file://api-gateway/src/main/java/com/smarttijara/product/Product.java#L23-L28)
- [V2__add_sellers_table.sql:1-11](file://api-gateway/src/main/resources/db/migration/V2__add_sellers_table.sql#L1-L11)
- [V4__add_product_ai_status.sql:1-12](file://api-gateway/src/main/resources/db/migration/V4__add_product_ai_status.sql#L1-L12)
- [V5__add_product_cover_image_url.sql:1-2](file://api-gateway/src/main/resources/db/migration/V5__add_product_cover_image_url.sql#L1-L2)

## Core Components
This section defines the core entities and their fields, data types, and constraints derived from both JPA annotations and SQL migrations.

### Sellers Entity
- Table: sellers
- Primary key: id (UUID)
- Unique constraint: email
- Additional indexes: uk_sellers_email
- Auditing fields: created_at, updated_at (TIMESTAMPTZ)
- Enumerations: plan (VARCHAR with default), whatsapp_status (VARCHAR)
- Optional fields: personal_phone, custom_prompt (TEXT), whatsapp_instance_name, whatsapp_setup_at

Field definitions and constraints:
- id: UUID, primary key, not null, not updatable
- name: VARCHAR(255), not null
- email: VARCHAR(320), not null, unique
- password: VARCHAR(255), not null
- personal_phone: VARCHAR(255)
- custom_prompt: TEXT
- plan: VARCHAR(20), not null, default FREE
- whatsapp_status: VARCHAR(30)
- whatsapp_instance_name: VARCHAR(255)
- whatsapp_setup_at: TIMESTAMPTZ
- created_at: TIMESTAMPTZ, not null, not updatable
- updated_at: TIMESTAMPTZ, not null

Business constraints:
- Email uniqueness enforced at the database level.
- Plan defaults to FREE when not specified.
- WhatsApp provisioning fields are optional and nullable.

**Section sources**
- [V2__add_sellers_table.sql:1-11](file://api-gateway/src/main/resources/db/migration/V2__add_sellers_table.sql#L1-L11)
- [V3__add_seller_plan.sql:1-1](file://api-gateway/src/main/resources/db/migration/V3__add_seller_plan.sql#L1-L1)
- [V6__add_seller_personal_phone.sql:1-1](file://api-gateway/src/main/resources/db/migration/V6__add_seller_personal_phone.sql#L1-L1)
- [V10__add_seller_custom_prompt.sql:1-1](file://api-gateway/src/main/resources/db/migration/V10__add_seller_custom_prompt.sql#L1-L1)
- [V18__add_seller_whatsapp_onboarding.sql:1-4](file://api-gateway/src/main/resources/db/migration/V18__add_seller_whatsapp_onboarding.sql#L1-L4)
- [Seller.java:33-72](file://api-gateway/src/main/java/com/smarttijara/auth/Seller.java#L33-L72)

### Products Entity
- Table: products
- Primary key: id (UUID)
- Indexes: idx_products_seller_id (seller_id)
- Foreign key: seller_id -> sellers.id (referential integrity enforced by application/service layer)
- Auditing fields: created_at, updated_at (TIMESTAMPTZ)
- Enumerations: ai_ingestion_status (VARCHAR with default)
- Optional fields: cover_image_url (VARCHAR(255))

Field definitions and constraints:
- id: UUID, primary key, not null, not updatable
- seller_id: UUID, not null
- name: VARCHAR(255), not null
- description: TEXT, not null
- price: NUMERIC(19, 2), not null
- category: VARCHAR(255), not null
- stock_quantity: INTEGER, not null
- cover_image_url: VARCHAR(255)
- ai_ingestion_status: VARCHAR(20), not null, default PENDING
- ai_ingestion_attempts: INTEGER, not null, default 0
- ai_ingestion_last_error: TEXT
- ai_ingestion_updated_at: TIMESTAMPTZ
- created_at: TIMESTAMPTZ, not null, not updatable
- updated_at: TIMESTAMPTZ, not null

Business constraints:
- seller_id references sellers(id); application/service layer should enforce referential integrity.
- Price stored with precision 19 and scale 2.
- AI ingestion fields track asynchronous ingestion lifecycle.

**Section sources**
- [Product.java:32-82](file://api-gateway/src/main/java/com/smarttijara/product/Product.java#L32-L82)
- [V4__add_product_ai_status.sql:1-12](file://api-gateway/src/main/resources/db/migration/V4__add_product_ai_status.sql#L1-L12)
- [V5__add_product_cover_image_url.sql:1-2](file://api-gateway/src/main/resources/db/migration/V5__add_product_cover_image_url.sql#L1-L2)

## Architecture Overview
The data model architecture centers around two primary entities with clear ownership and relationships. Sellers own multiple products via seller_id. Both entities leverage auditing annotations for automatic creation/update timestamps.

```mermaid
erDiagram
SELLERS {
uuid id PK
varchar name
varchar email UK
varchar password
varchar personal_phone
varchar plan
varchar whatsapp_status
varchar whatsapp_instance_name
timestamptz whatsapp_setup_at
timestamptz created_at
timestamptz updated_at
}
PRODUCTS {
uuid id PK
uuid seller_id FK
varchar name
text description
numeric price
varchar category
integer stock_quantity
varchar cover_image_url
varchar ai_ingestion_status
integer ai_ingestion_attempts
text ai_ingestion_last_error
timestamptz ai_ingestion_updated_at
timestamptz created_at
timestamptz updated_at
}
SELLERS ||--o{ PRODUCTS : "owns"
```

**Diagram sources**
- [Seller.java:33-72](file://api-gateway/src/main/java/com/smarttijara/auth/Seller.java#L33-L72)
- [Product.java:38-82](file://api-gateway/src/main/java/com/smarttijara/product/Product.java#L38-L82)
- [V2__add_sellers_table.sql:1-11](file://api-gateway/src/main/resources/db/migration/V2__add_sellers_table.sql#L1-L11)
- [V4__add_product_ai_status.sql:1-12](file://api-gateway/src/main/resources/db/migration/V4__add_product_ai_status.sql#L1-L12)
- [V5__add_product_cover_image_url.sql:1-2](file://api-gateway/src/main/resources/db/migration/V5__add_product_cover_image_url.sql#L1-L2)

## Detailed Component Analysis

### Sellers Entity Analysis
The Seller entity encapsulates personal information, business details, plan management, and WhatsApp onboarding metadata. It integrates Spring Data auditing and JPA persistence semantics.

Key characteristics:
- Identity: UUID primary key with immutable identity until persisted.
- Uniqueness: Email enforced via unique constraint.
- Plan management: Enumerated plan with default FREE.
- WhatsApp provisioning: Status, instance name, and setup timestamp fields.
- Auditing: Automatic created_at and updated_at timestamps.

```mermaid
classDiagram
class Seller {
+UUID id
+String name
+String email
+String password
+String personalPhone
+String customPrompt
+SellerPlan plan
+WhatsAppProvisioningStatus whatsappStatus
+String whatsappInstanceName
+Instant whatsappSetupAt
+Instant createdAt
+Instant updatedAt
+getId() UUID
+isNew() boolean
}
```

**Diagram sources**
- [Seller.java:31-134](file://api-gateway/src/main/java/com/smarttijara/auth/Seller.java#L31-L134)

**Section sources**
- [Seller.java:33-72](file://api-gateway/src/main/java/com/smarttijara/auth/Seller.java#L33-L72)
- [V2__add_sellers_table.sql:1-11](file://api-gateway/src/main/resources/db/migration/V2__add_sellers_table.sql#L1-L11)
- [V3__add_seller_plan.sql:1-1](file://api-gateway/src/main/resources/db/migration/V3__add_seller_plan.sql#L1-L1)
- [V6__add_seller_personal_phone.sql:1-1](file://api-gateway/src/main/resources/db/migration/V6__add_seller_personal_phone.sql#L1-L1)
- [V10__add_seller_custom_prompt.sql:1-1](file://api-gateway/src/main/resources/db/migration/V10__add_seller_custom_prompt.sql#L1-L1)
- [V18__add_seller_whatsapp_onboarding.sql:1-4](file://api-gateway/src/main/resources/db/migration/V18__add_seller_whatsapp_onboarding.sql#L1-L4)

### Products Entity Analysis
The Product entity models e-commerce attributes and AI ingestion lifecycle. It includes pricing, inventory, categorization, and image metadata.

Key characteristics:
- Ownership: seller_id links products to sellers.
- Pricing: NUMERIC(19, 2) ensures precise financial calculations.
- Inventory: stock_quantity as integer.
- AI ingestion: status, attempts, last error, and updated timestamp.
- Cover image: optional URL field.
- Auditing: automatic created_at and updated_at timestamps.

```mermaid
classDiagram
class Product {
+UUID id
+UUID sellerId
+String name
+String description
+BigDecimal price
+String category
+Integer stockQuantity
+String coverImageUrl
+AiIngestionStatus aiIngestionStatus
+Integer aiIngestionAttempts
+String aiIngestionLastError
+Instant aiIngestionUpdatedAt
+Instant createdAt
+Instant updatedAt
}
class AiIngestionStatus {
<<enumeration>>
PENDING
SUCCESS
FAILED
}
Product --> AiIngestionStatus : "uses"
```

**Diagram sources**
- [Product.java:30-128](file://api-gateway/src/main/java/com/smarttijara/product/Product.java#L30-L128)
- [V4__add_product_ai_status.sql:1-12](file://api-gateway/src/main/resources/db/migration/V4__add_product_ai_status.sql#L1-L12)
- [V5__add_product_cover_image_url.sql:1-2](file://api-gateway/src/main/resources/db/migration/V5__add_product_cover_image_url.sql#L1-L2)

**Section sources**
- [Product.java:38-82](file://api-gateway/src/main/java/com/smarttijara/product/Product.java#L38-L82)
- [V4__add_product_ai_status.sql:1-12](file://api-gateway/src/main/resources/db/migration/V4__add_product_ai_status.sql#L1-L12)
- [V5__add_product_cover_image_url.sql:1-2](file://api-gateway/src/main/resources/db/migration/V5__add_product_cover_image_url.sql#L1-L2)

### Relationship and Referential Integrity
Relationships:
- One-to-many: sellers to products via seller_id.
- Referential integrity: enforced by application/service layer; database does not define a foreign key constraint.

Indexes and constraints:
- sellers: unique index on email; primary key on id.
- products: index on seller_id; primary key on id.
- AI ingestion reconciliation: partial index on ai_ingestion_updated_at where status != SUCCESS.

```mermaid
flowchart TD
Start(["Relationship Validation"]) --> CheckFK["Check Foreign Key Constraint"]
CheckFK --> HasFK{"Is seller_id FK defined?"}
HasFK --> |No| ApplyService["Apply Service-Level Enforcement"]
HasFK --> |Yes| DBFK["Database Enforces Referential Integrity"]
ApplyService --> End(["Validated"])
DBFK --> End
```

**Diagram sources**
- [Product.java:38-39](file://api-gateway/src/main/java/com/smarttijara/product/Product.java#L38-L39)
- [V4__add_product_ai_status.sql:9-11](file://api-gateway/src/main/resources/db/migration/V4__add_product_ai_status.sql#L9-L11)

**Section sources**
- [Product.java:25-27](file://api-gateway/src/main/java/com/smarttijara/product/Product.java#L25-L27)
- [V4__add_product_ai_status.sql:9-11](file://api-gateway/src/main/resources/db/migration/V4__add_product_ai_status.sql#L9-L11)

## Dependency Analysis
- Persistence layer: JPA entities mapped to PostgreSQL tables.
- Auditing: Spring Data annotations manage created_at and updated_at.
- Enumerations: Plan and WhatsApp provisioning status are persisted as VARCHAR with STRING enumeration mapping.
- AI ingestion: Dedicated fields and partial index optimize reconciliation queries.

```mermaid
graph LR
JPA["JPA Annotations"] --> DB["PostgreSQL Tables"]
Enums["Enumerations"] --> DB
Auditing["Auditing Fields"] --> DB
Indexes["Indexes & Constraints"] --> DB
```

**Diagram sources**
- [Seller.java:33-72](file://api-gateway/src/main/java/com/smarttijara/auth/Seller.java#L33-L72)
- [Product.java:38-82](file://api-gateway/src/main/java/com/smarttijara/product/Product.java#L38-L82)
- [V2__add_sellers_table.sql:1-11](file://api-gateway/src/main/resources/db/migration/V2__add_sellers_table.sql#L1-L11)
- [V4__add_product_ai_status.sql:1-12](file://api-gateway/src/main/resources/db/migration/V4__add_product_ai_status.sql#L1-L12)

**Section sources**
- [Seller.java:52-58](file://api-gateway/src/main/java/com/smarttijara/auth/Seller.java#L52-L58)
- [Product.java:59-65](file://api-gateway/src/main/java/com/smarttijara/product/Product.java#L59-L65)

## Performance Considerations
- AI ingestion reconciliation: Partial index on ai_ingestion_updated_at for non-SUCCESS statuses reduces index size and improves query performance at scale.
- Product lookup: Index on seller_id supports efficient seller-scoped queries.
- Numeric precision: Price stored as NUMERIC(19, 2) prevents floating-point errors in financial computations.
- Enumerations: STRING enumeration mapping ensures readability and maintainability.

[No sources needed since this section provides general guidance]

## Troubleshooting Guide
Common issues and resolutions:
- Email uniqueness violation: Ensure email is unique before persisting a new seller.
- AI ingestion failures: Inspect ai_ingestion_last_error and increment ai_ingestion_attempts; reconcile using the partial index on ai_ingestion_updated_at.
- Missing foreign key constraint: Verify service-layer enforcement of seller_id referential integrity.
- Timestamp drift: Rely on auditing fields managed by Spring Data to avoid manual timestamp updates.

**Section sources**
- [V2__add_sellers_table.sql:10-10](file://api-gateway/src/main/resources/db/migration/V2__add_sellers_table.sql#L10-L10)
- [V4__add_product_ai_status.sql:9-11](file://api-gateway/src/main/resources/db/migration/V4__add_product_ai_status.sql#L9-L11)
- [Product.java:76-82](file://api-gateway/src/main/java/com/smarttijara/product/Product.java#L76-L82)

## Conclusion
The sellers and products data models in SmartTijara are designed for clarity, scalability, and maintainability. Sellers capture personal and business metadata with plan and WhatsApp provisioning fields, while products encapsulate e-commerce attributes and AI ingestion lifecycle. Together, they support robust CRUD and query patterns, with auditing and indexing strategies optimized for real-world performance.