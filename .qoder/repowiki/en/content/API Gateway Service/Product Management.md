# Product Management

<cite>
**Referenced Files in This Document**
- [Product.java](file://api-gateway/src/main/java/com/smarttijara/product/Product.java)
- [ProductController.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java)
- [ProductService.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductService.java)
- [ProductRepository.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductRepository.java)
- [ProductDTOs.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductDTOs.java)
- [ProductAiIngestionListener.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductAiIngestionListener.java)
- [ProductBulkIngestRequestedEvent.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductBulkIngestRequestedEvent.java)
- [ProductIngestionStatusService.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductIngestionStatusService.java)
- [ProductIngestionReconciliationJob.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductIngestionReconciliationJob.java)
- [RedisStreamProducer.java](file://api-gateway/src/main/java/com/smarttijara/product/RedisStreamProducer.java)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)
- [AiServiceProperties.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceProperties.java)
- [AiServiceException.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceException.java)
- [AiServiceRecoveryHandler.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceRecoveryHandler.java)
- [application.yml](file://api-gateway/src/main/resources/application.yml)
- [V7__add_pgvector_and_product_embeddings.sql](file://api-gateway/src/main/resources/db/migration/V7__add_pgvector_and_product_embeddings.sql)
- [V9__add_product_embeddings_hnsw_index_concurrently.sql](file://api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql)
- [ensure_vector_index.sh](file://scripts/db/ensure_vector_index.sh)
- [docker-compose.yml](file://docker-compose.yml)
</cite>

## Table of Contents
1. [Introduction](#introduction)
2. [Project Structure](#project-structure)
3. [Core Components](#core-components)
4. [Architecture Overview](#architecture-overview)
5. [Detailed Component Analysis](#detailed-component-analysis)
6. [AI Ingestion Pipeline](#ai-ingestion-pipeline)
7. [Event-Driven Architecture with Redis Streams](#event-driven-architecture-with-redis-streams)
8. [Product Lifecycle Management](#product-lifecycle-management)
9. [Bulk Operations and Reconciliation](#bulk-operations-and-reconciliation)
10. [Performance Optimization](#performance-optimization)
11. [Error Handling and Resilience](#error-handling-and-resilience)
12. [Integration with AI Service](#integration-with-ai-service)
13. [Database Schema and Indexing](#database-schema-and-indexing)
14. [Conclusion](#conclusion)

## Introduction
The Product Management system is a comprehensive e-commerce solution designed to handle product catalog operations with AI-powered ingestion capabilities. This system manages the complete product lifecycle from creation through updates to deletion, while providing advanced features like bulk operations, reconciliation processes, and intelligent product recommendations through vector embeddings and similarity search.

The platform leverages modern technologies including PostgreSQL with pgvector for vector database operations, Redis streams for asynchronous processing, and a sophisticated AI service integration for intelligent product processing. The system is built with scalability and performance optimization in mind, supporting large datasets and complex search operations.

## Project Structure
The Product Management system follows a layered architecture pattern with clear separation of concerns across multiple components:

```mermaid
graph TB
subgraph "API Gateway Layer"
PC[ProductController]
DTOs[ProductDTOs]
end
subgraph "Service Layer"
PS[ProductService]
PIS[ProductIngestionStatusService]
AIR[ProductAiIngestionListener]
end
subgraph "Repository Layer"
PR[ProductRepository]
RSP[RedisStreamProducer]
end
subgraph "Infrastructure"
PG[(PostgreSQL with pgvector)]
RS[(Redis Streams)]
AIS[AI Service]
end
PC --> PS
PS --> PR
PS --> PIS
PS --> AIR
PR --> PG
PIS --> RS
AIR --> AIS
RSP --> RS
```

**Diagram sources**
- [ProductController.java:1-100](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java#L1-L100)
- [ProductService.java:1-120](file://api-gateway/src/main/java/com/smarttijara/product/ProductService.java#L1-L120)
- [ProductRepository.java:1-150](file://api-gateway/src/main/java/com/smarttijara/product/ProductRepository.java#L1-L150)

The system is organized into distinct modules that handle specific aspects of product management:

- **Product Core**: CRUD operations, data models, and business logic
- **AI Integration**: Vector embeddings, similarity search, and intelligent processing
- **Event Processing**: Asynchronous workflows and status tracking
- **Infrastructure**: Database connections, Redis streams, and external service integrations

**Section sources**
- [ProductController.java:1-100](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java#L1-L100)
- [ProductService.java:1-120](file://api-gateway/src/main/java/com/smarttijara/product/ProductService.java#L1-L120)
- [ProductRepository.java:1-150](file://api-gateway/src/main/java/com/smarttijara/product/ProductRepository.java#L1-L150)

## Core Components
The Product Management system consists of several interconnected components that work together to provide comprehensive product catalog functionality:

### Product Data Model
The Product entity serves as the central data structure representing e-commerce products with support for AI-enhanced features:

```mermaid
classDiagram
class Product {
+UUID id
+String name
+String description
+BigDecimal price
+String currency
+String category
+Map~String,String~ attributes
+double[] embeddings
+String coverImageUrl
+ProductStatus status
+Timestamp createdAt
+Timestamp updatedAt
}
class ProductStatus {
+CREATED
+PUBLISHED
+ARCHIVED
+DELETED
}
class ProductDTOs {
+CreateProductRequest
+UpdateProductRequest
+ProductResponse
+BulkProductRequest
}
Product --> ProductStatus
ProductDTOs --> Product
```

**Diagram sources**
- [Product.java:1-200](file://api-gateway/src/main/java/com/smarttijara/product/Product.java#L1-L200)
- [ProductDTOs.java:1-150](file://api-gateway/src/main/java/com/smarttijara/product/ProductDTOs.java#L1-L150)

### Product Controller Layer
The ProductController provides RESTful endpoints for product management operations, implementing proper HTTP semantics and response handling:

```mermaid
sequenceDiagram
participant Client as "Client Application"
participant Controller as "ProductController"
participant Service as "ProductService"
participant Repo as "ProductRepository"
Client->>Controller : GET /products/{id}
Controller->>Service : getProduct(id)
Service->>Repo : findById(id)
Repo-->>Service : Product
Service-->>Controller : ProductResponse
Controller-->>Client : 200 OK
Client->>Controller : POST /products
Controller->>Controller : validate(CreateProductRequest)
Controller->>Service : createProduct(request)
Service->>Repo : save(product)
Repo-->>Service : Product
Service-->>Controller : ProductResponse
Controller-->>Client : 201 Created
```

**Diagram sources**
- [ProductController.java:1-200](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java#L1-L200)
- [ProductService.java:1-200](file://api-gateway/src/main/java/com/smarttijara/product/ProductService.java#L1-L200)

**Section sources**
- [Product.java:1-200](file://api-gateway/src/main/java/com/smarttijara/product/Product.java#L1-L200)
- [ProductController.java:1-200](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java#L1-L200)
- [ProductDTOs.java:1-150](file://api-gateway/src/main/java/com/smarttijara/product/ProductDTOs.java#L1-L150)

## Architecture Overview
The Product Management system implements a modern microservices architecture with clear separation between concerns and robust integration patterns:

```mermaid
graph TB
subgraph "Client Layer"
Web[Web Dashboard]
Mobile[Mobile App]
API[External APIs]
end
subgraph "API Gateway"
PC[ProductController]
AC[AuthController]
WC[WebhookController]
end
subgraph "Business Logic"
PS[ProductService]
AS[AiServiceClient]
IS[IngestionStatusService]
end
subgraph "Data Access"
PR[ProductRepository]
IR[ImageRepository]
end
subgraph "Infrastructure"
PG[PostgreSQL + pgvector]
RD[Redis Streams]
S3[S3 Storage]
end
Web --> PC
Mobile --> PC
API --> PC
PC --> PS
PS --> PR
PS --> AS
PS --> IS
PR --> PG
AS --> AIS[AI Service]
IS --> RD
PR --> S3
```

**Diagram sources**
- [ProductController.java:1-150](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java#L1-L150)
- [ProductService.java:1-150](file://api-gateway/src/main/java/com/smarttijara/product/ProductService.java#L1-L150)
- [AiServiceClient.java:1-120](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java#L1-L120)

The architecture emphasizes:
- **Event-Driven Processing**: Asynchronous workflows using Redis streams
- **AI Integration**: Seamless integration with external AI services for intelligent processing
- **Scalable Data Storage**: PostgreSQL with vector extensions for advanced search capabilities
- **Resilient Communication**: Robust error handling and recovery mechanisms

## Detailed Component Analysis

### Product Repository Implementation
The ProductRepository handles all database operations with optimized queries and transaction management:

```mermaid
classDiagram
class ProductRepository {
+save(Product) Product
+findById(UUID) Optional~Product~
+findAll(Pageable) Page~Product~
+searchByEmbeddings(double[], int) Product[]
+findByCategory(String, Pageable) Page~Product~
+deleteById(UUID) void
+existsById(UUID) boolean
}
class VectorOperations {
+cosineSimilarity(double[], double[]) double
+euclideanDistance(double[], double[]) double
+normalizeVector(double[]) double[]
}
class BatchOperations {
+bulkInsert(Product[]) void
+bulkUpdate(Product[]) void
+bulkDelete(UUID[]) void
}
ProductRepository --> VectorOperations
ProductRepository --> BatchOperations
```

**Diagram sources**
- [ProductRepository.java:1-200](file://api-gateway/src/main/java/com/smarttijara/product/ProductRepository.java#L1-L200)

### Product Service Layer
The ProductService orchestrates business logic and coordinates between repositories and external services:

```mermaid
sequenceDiagram
participant Service as "ProductService"
participant Repo as "ProductRepository"
participant AI as "AiServiceClient"
participant Status as "ProductIngestionStatusService"
participant Stream as "RedisStreamProducer"
Service->>Repo : save(product)
Repo-->>Service : savedProduct
Service->>AI : generateEmbeddings(product)
AI-->>Service : embeddings
Service->>Repo : updateEmbeddings(savedProduct.id, embeddings)
Service->>Status : createIngestionRecord(product.id)
Status-->>Service : statusId
Service->>Stream : publishIngestionEvent(statusId)
Stream-->>Service : acknowledgment
Service-->>Service : return ProductResponse
```

**Diagram sources**
- [ProductService.java:1-250](file://api-gateway/src/main/java/com/smarttijara/product/ProductService.java#L1-L250)
- [ProductIngestionStatusService.java:1-120](file://api-gateway/src/main/java/com/smarttijara/product/ProductIngestionStatusService.java#L1-L120)

**Section sources**
- [ProductRepository.java:1-200](file://api-gateway/src/main/java/com/smarttijara/product/ProductRepository.java#L1-L200)
- [ProductService.java:1-250](file://api-gateway/src/main/java/com/smarttijara/product/ProductService.java#L1-L250)

## AI Ingestion Pipeline
The AI ingestion pipeline transforms raw product data into vector embeddings for similarity search and intelligent recommendations:

```mermaid
flowchart TD
Start([Product Ingestion Request]) --> Validate["Validate Product Data"]
Validate --> Valid{"Valid Product?"}
Valid --> |No| Error["Return Validation Error"]
Valid --> |Yes| Extract["Extract Text Features"]
Extract --> Generate["Generate AI Embeddings"]
Generate --> Store["Store Vector Embeddings"]
Store --> Index["Update Search Index"]
Index --> Publish["Publish Status Update"]
Publish --> Complete["Ingestion Complete"]
Error --> End([End])
Complete --> End
```

**Diagram sources**
- [ProductAiIngestionListener.java:1-150](file://api-gateway/src/main/java/com/smarttijara/product/ProductAiIngestionListener.java#L1-L150)
- [AiServiceClient.java:1-120](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java#L1-L120)

### Vector Embedding Generation
The system generates high-quality vector embeddings using advanced AI models for semantic understanding:

```mermaid
sequenceDiagram
participant Listener as "ProductAiIngestionListener"
participant AI as "AiServiceClient"
participant PG as "PostgreSQL"
participant Redis as "Redis Streams"
Listener->>AI : requestEmbeddings(productData)
AI->>AI : processWithAIModel(textFeatures)
AI-->>Listener : embeddingVector
Listener->>PG : updateProductEmbeddings(productId, vector)
PG-->>Listener : success
Listener->>Redis : publishIngestionComplete(productId)
Redis-->>Listener : acknowledged
Listener-->>Listener : triggerRecommendationEngine
```

**Diagram sources**
- [ProductAiIngestionListener.java:1-200](file://api-gateway/src/main/java/com/smarttijara/product/ProductAiIngestionListener.java#L1-L200)

**Section sources**
- [ProductAiIngestionListener.java:1-200](file://api-gateway/src/main/java/com/smarttijara/product/ProductAiIngestionListener.java#L1-L200)
- [AiServiceClient.java:1-120](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java#L1-L120)

## Event-Driven Architecture with Redis Streams
The system implements a robust event-driven architecture using Redis streams for asynchronous processing and real-time status tracking:

```mermaid
sequenceDiagram
participant Producer as "RedisStreamProducer"
participant Stream as "Redis Stream"
participant Consumer as "ProductAiIngestionListener"
participant DB as "ProductRepository"
Producer->>Stream : XADD ingestion_events {productId : "uuid", status : "processing"}
Stream-->>Producer : entryId
Consumer->>Stream : XREAD COUNT 10 BLOCK 5000 STREAMS ingestion_events 0
Stream-->>Consumer : [entryId, {productId, status, timestamp}]
Consumer->>DB : updateProductStatus(productId, "processed")
DB-->>Consumer : success
Consumer->>Stream : XACK ingestion_events entryId
Stream-->>Consumer : acknowledged
loop Heartbeat
Consumer->>Stream : XADD ingestion_events {heartbeat : "alive", timestamp : now}
end
```

**Diagram sources**
- [RedisStreamProducer.java:1-120](file://api-gateway/src/main/java/com/smarttijara/product/RedisStreamProducer.java#L1-L120)
- [ProductAiIngestionListener.java:1-150](file://api-gateway/src/main/java/com/smarttijara/product/ProductAiIngestionListener.java#L1-L150)

### Event Types and Processing
The system defines several event types for different product lifecycle stages:

| Event Type | Purpose | Payload Fields |
|------------|---------|----------------|
| ProductBulkIngestRequestedEvent | Initiates bulk product ingestion | productIdList, batchSize, priority |
| ProductCreatedEvent | Signals new product creation | productId, productName, timestamp |
| ProductUpdatedEvent | Notifies product modifications | productId, modifiedFields, timestamp |
| ProductDeletedEvent | Handles product removal | productId, deletionReason, timestamp |
| ProductIngestionStatusEvent | Tracks ingestion progress | productId, status, progress, timestamp |

**Section sources**
- [RedisStreamProducer.java:1-120](file://api-gateway/src/main/java/com/smarttijara/product/RedisStreamProducer.java#L1-L120)
- [ProductBulkIngestRequestedEvent.java:1-80](file://api-gateway/src/main/java/com/smarttijara/product/ProductBulkIngestRequestedEvent.java#L1-L80)

## Product Lifecycle Management
The Product Management system supports a complete product lifecycle from creation to deletion with comprehensive tracking and validation:

```mermaid
stateDiagram-v2
[*] --> Created
Created --> Published : createProduct()
Created --> Archived : archiveProduct()
Created --> Deleted : deleteProduct()
Published --> Updated : updateProduct()
Published --> Archived : archiveProduct()
Published --> Deleted : deleteProduct()
Updated --> Published : publishUpdated()
Updated --> Archived : archiveProduct()
Updated --> Deleted : deleteProduct()
Archived --> Published : unarchiveProduct()
Archived --> Deleted : deleteProduct()
Deleted --> [*]
Archived --> [*]
Published --> [*]
Updated --> [*]
Created --> [*]
```

### CRUD Operations Implementation
Each CRUD operation follows standardized patterns with validation, persistence, and event publishing:

**Create Operation Flow:**
1. Validate product data against business rules
2. Generate unique identifiers
3. Save product to database
4. Trigger AI ingestion pipeline
5. Publish creation event
6. Return success response

**Update Operation Flow:**
1. Verify product exists and ownership
2. Apply business rule validation
3. Update product fields
4. Re-run AI processing if needed
5. Publish update event
6. Invalidate cached recommendations

**Delete Operation Flow:**
1. Verify product can be deleted
2. Mark as deleted in database
3. Remove from search index
4. Publish deletion event
5. Clean up associated resources

**Section sources**
- [ProductController.java:1-200](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java#L1-L200)
- [ProductService.java:1-250](file://api-gateway/src/main/java/com/smarttijara/product/ProductService.java#L1-L250)

## Bulk Operations and Reconciliation
The system provides comprehensive bulk operation capabilities for efficient product management at scale:

```mermaid
flowchart TD
BulkStart([Bulk Ingestion Request]) --> ValidateBulk["Validate Bulk Request"]
ValidateBulk --> SplitBatch["Split Into Batches"]
SplitBatch --> ProcessBatch["Process Batch"]
ProcessBatch --> ValidateBatch["Validate Batch Results"]
ValidateBatch --> Success{"All Items Success?"}
Success --> |Yes| PublishSuccess["Publish Bulk Success"]
Success --> |No| IdentifyFailures["Identify Failed Items"]
IdentifyFailures --> RetryFailed["Retry Failed Items"]
RetryFailed --> FinalValidation["Final Validation"]
FinalValidation --> PublishSuccess
PublishSuccess --> BulkComplete([Bulk Operation Complete])
ProcessBatch --> QueueStream["Queue Redis Stream Events"]
QueueStream --> MonitorProgress["Monitor Progress"]
MonitorProgress --> ProcessBatch
```

**Diagram sources**
- [ProductBulkIngestRequestedEvent.java:1-100](file://api-gateway/src/main/java/com/smarttijara/product/ProductBulkIngestRequestedEvent.java#L1-L100)
- [ProductIngestionReconciliationJob.java:1-120](file://api-gateway/src/main/java/com/smarttijara/product/ProductIngestionReconciliationJob.java#L1-L120)

### Reconciliation Process
The reconciliation job ensures data consistency between the product catalog and AI processing systems:

```mermaid
sequenceDiagram
participant Job as "ProductIngestionReconciliationJob"
participant DB as "ProductRepository"
participant AI as "AiServiceClient"
participant Status as "ProductIngestionStatusService"
Job->>DB : findProductsNeedingReconciliation()
DB-->>Job : productList
loop For each product
Job->>AI : checkEmbeddingsStatus(productId)
AI-->>Job : status
alt Embeddings missing or outdated
Job->>AI : regenerateEmbeddings(product)
AI-->>Job : regeneratedEmbeddings
Job->>DB : updateEmbeddings(productId, embeddings)
DB-->>Job : success
else Already processed
Job->>Status : markAsProcessed(productId)
Status-->>Job : success
end
end
Job->>Status : updateReconciliationMetrics()
Status-->>Job : metrics
```

**Diagram sources**
- [ProductIngestionReconciliationJob.java:1-150](file://api-gateway/src/main/java/com/smarttijara/product/ProductIngestionReconciliationJob.java#L1-L150)

**Section sources**
- [ProductBulkIngestRequestedEvent.java:1-100](file://api-gateway/src/main/java/com/smarttijara/product/ProductBulkIngestRequestedEvent.java#L1-L100)
- [ProductIngestionReconciliationJob.java:1-150](file://api-gateway/src/main/java/com/smarttijara/product/ProductIngestionReconciliationJob.java#L1-L150)

## Performance Optimization
The system implements several performance optimization strategies for handling large datasets efficiently:

### Database Optimization Strategies
- **Vector Indexing**: HNSW index implementation for fast similarity search
- **Connection Pooling**: Optimized database connection management
- **Batch Operations**: Efficient bulk insert/update/delete operations
- **Caching Layers**: Multi-level caching for frequently accessed products
- **Query Optimization**: Indexed queries with appropriate selectivity

### Memory Management
- **Streaming Processing**: Large dataset processing without memory overflow
- **Lazy Loading**: Deferred loading of non-critical product attributes
- **Object Pooling**: Reuse of expensive objects like AI model instances
- **Garbage Collection**: Optimized GC settings for high-throughput scenarios

### Network Optimization
- **Async Processing**: Non-blocking operations for external service calls
- **Retry Policies**: Exponential backoff for resilient network calls
- **Timeout Management**: Configurable timeouts for all external operations
- **Load Balancing**: Distribution of requests across multiple service instances

**Section sources**
- [V9__add_product_embeddings_hnsw_index_concurrently.sql:1-80](file://api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql#L1-L80)
- [ensure_vector_index.sh:1-50](file://scripts/db/ensure_vector_index.sh#L1-L50)

## Error Handling and Resilience
The system implements comprehensive error handling and resilience mechanisms:

```mermaid
flowchart TD
Request[Incoming Request] --> Validate[Validate Input]
Validate --> Valid{"Valid?"}
Valid --> |No| BadRequest[Return 400 Bad Request]
Valid --> |Yes| Process[Process Business Logic]
Process --> Success{"Operation Success?"}
Success --> |Yes| SuccessResponse[Return Success Response]
Success --> |No| ErrorType{Error Type}
ErrorType --> ValidationErr[Validation Error]
ErrorType --> BusinessErr[Business Rule Violation]
ErrorType --> SystemErr[System Error]
ErrorType --> ExternalErr[External Service Error]
ValidationErr --> Return422[Return 422 Unprocessable Entity]
BusinessErr --> Return409[Return 409 Conflict]
SystemErr --> RetryLogic[Apply Retry Logic]
ExternalErr --> CircuitBreaker[Circuit Breaker Pattern]
RetryLogic --> MaxRetries{Max Retries Reached?}
MaxRetries --> |No| Backoff[Exponential Backoff]
MaxRetries --> |Yes| Return503[Return 503 Service Unavailable]
Backoff --> Process
CircuitBreaker --> OpenState{Circuit Open?}
OpenState --> |Yes| Return503
OpenState --> |No| Process
```

**Diagram sources**
- [AiServiceRecoveryHandler.java:1-120](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceRecoveryHandler.java#L1-L120)
- [AiServiceException.java:1-80](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceException.java#L1-L80)

### Circuit Breaker Implementation
The system implements circuit breaker patterns to prevent cascading failures:

| State | Description | Behavior |
|-------|-------------|----------|
| Closed | Normal operation | Requests pass through normally |
| Open | Service failure detected | All requests fail fast |
| Half-Open | Testing recovery | Limited requests allowed |
| Reset | Recovery successful | Return to closed state |

**Section sources**
- [AiServiceRecoveryHandler.java:1-120](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceRecoveryHandler.java#L1-L120)
- [AiServiceException.java:1-80](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceException.java#L1-L80)

## Integration with AI Service
The Product Management system integrates seamlessly with external AI services for intelligent product processing:

```mermaid
sequenceDiagram
participant Client as "ProductService"
participant AIS as "AiServiceClient"
participant AP as "AiServiceProperties"
participant AH as "AiServiceRecoveryHandler"
Client->>AP : loadAiServiceConfig()
AP-->>Client : configuration
Client->>AIS : generateEmbeddings(productData)
AIS->>AH : checkCircuitBreaker()
AH-->>AIS : state
alt Circuit Closed
AIS->>AIS : processWithAIModel(productData)
AIS-->>Client : embeddingVector
else Circuit Open
AIS->>AH : incrementFailureCount()
AH-->>AIS : triggerRecovery
AIS-->>Client : fallbackToDefaultEmbeddings
end
Client->>Client : cacheEmbeddings()
Client-->>Client : return processedProduct
```

**Diagram sources**
- [AiServiceClient.java:1-150](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java#L1-L150)
- [AiServiceProperties.java:1-100](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceProperties.java#L1-L100)

### AI Service Configuration
The AI service integration supports flexible configuration and deployment options:

| Configuration | Purpose | Default Value |
|---------------|---------|---------------|
| ai.service.url | AI service endpoint | http://localhost:8000 |
| ai.service.timeout | Request timeout in ms | 30000 |
| ai.service.maxRetries | Maximum retry attempts | 3 |
| ai.service.circuitBreaker.enabled | Enable circuit breaker | true |
| ai.service.embeddings.model | Embedding model name | "text-embedding-ada-002" |

**Section sources**
- [AiServiceClient.java:1-150](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java#L1-L150)
- [AiServiceProperties.java:1-100](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceProperties.java#L1-L100)

## Database Schema and Indexing
The system utilizes PostgreSQL with advanced vector extensions for sophisticated product search and recommendation capabilities:

```mermaid
erDiagram
PRODUCT {
uuid id PK
string name
text description
decimal price
string currency
string category
jsonb attributes
vector embeddings
string cover_image_url
enum status
timestamp created_at
timestamp updated_at
}
EMBEDDINGS_INDEX {
uuid product_id FK
vector embedding_vector
timestamp generated_at
string model_version
}
INGESTION_STATUS {
uuid id PK
uuid product_id FK
enum status
string progress
timestamp started_at
timestamp completed_at
text error_message
}
PRODUCT ||--o{ EMBEDDINGS_INDEX : "has"
PRODUCT ||--o{ INGESTION_STATUS : "tracked_by"
```

**Diagram sources**
- [V7__add_pgvector_and_product_embeddings.sql:1-120](file://api-gateway/src/main/resources/db/migration/V7__add_pgvector_and_product_embeddings.sql#L1-L120)
- [V9__add_product_embeddings_hnsw_index_concurrently.sql:1-80](file://api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql#L1-L80)

### Vector Index Implementation
The system implements HNSW (Hierarchical Navigable Small World) indexes for optimal similarity search performance:

| Index Type | Purpose | Configuration |
|------------|---------|---------------|
| HNSW Index | Vector similarity search | ef_construction=200, m=16 |
| GIN Index | Text search and filtering | trigram_ops |
| B-tree Index | Primary key and foreign keys | standard |
| Hash Index | Status and category filtering | hash_ops |

**Section sources**
- [V7__add_pgvector_and_product_embeddings.sql:1-120](file://api-gateway/src/main/resources/db/migration/V7__add_pgvector_and_product_embeddings.sql#L1-L120)
- [V9__add_product_embeddings_hnsw_index_concurrently.sql:1-80](file://api-gateway/src/main/resources/db/migration/V9__add_product_embeddings_hnsw_index_concurrently.sql#L1-L80)

## Conclusion
The Product Management system represents a comprehensive solution for e-commerce product catalog operations with advanced AI capabilities. The system successfully combines traditional CRUD operations with modern vector database technology and event-driven architecture to provide scalable, intelligent product management.

Key strengths of the implementation include:

- **Complete Product Lifecycle Management**: Full support for product creation, updates, archiving, and deletion with proper state transitions
- **AI-Powered Intelligence**: Sophisticated vector embeddings and similarity search for intelligent recommendations
- **Event-Driven Architecture**: Robust asynchronous processing using Redis streams for reliable status tracking
- **Performance Optimization**: Advanced indexing strategies and batch operations for handling large datasets efficiently
- **Resilient Design**: Comprehensive error handling, circuit breakers, and recovery mechanisms
- **Extensible Architecture**: Clean separation of concerns with well-defined interfaces for easy maintenance and enhancement

The system provides a solid foundation for e-commerce platforms requiring intelligent product management capabilities while maintaining high performance and reliability standards.