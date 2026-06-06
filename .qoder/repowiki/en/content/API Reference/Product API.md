# Product API

<cite>
**Referenced Files in This Document**
- [ProductController.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java)
- [ProductService.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductService.java)
- [ProductDTOs.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductDTOs.java)
- [Product.java](file://api-gateway/src/main/java/com/smarttijara/product/Product.java)
- [ProductRepository.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductRepository.java)
- [ProductIngestionStatusService.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductIngestionStatusService.java)
- [ProductAiIngestionListener.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductAiIngestionListener.java)
- [ProductBulkIngestRequestedEvent.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductBulkIngestRequestedEvent.java)
- [RedisStreamProducer.java](file://api-gateway/src/main/java/com/smarttijara/product/RedisStreamProducer.java)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)
- [AiModels.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiModels.java)
- [openapi.yaml](file://docs/openapi.yaml)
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
This document provides comprehensive API documentation for product management endpoints in the SmartTijara platform. It covers HTTP methods, URL patterns under /api/products, request/response schemas for product catalog operations, AI-powered product ingestion, bulk operations, and product search functionality. It also documents parameter descriptions for product creation, update, deletion, bulk upload, and search queries with filters and sorting options. Additionally, it outlines AI ingestion endpoints for automatic product data extraction and embedding generation, ingestion status tracking, error handling for failed ingestions, batch operation management, and client implementation examples for product catalog management and AI-powered product discovery workflows.

## Project Structure
The product API is implemented within the API Gateway module under the com.smarttijara.product package. The primary components include:
- ProductController: Exposes REST endpoints for product operations
- ProductService: Orchestrates product business logic and integrates with repositories and external services
- ProductDTOs: Defines request/response DTOs for product operations
- Product: Entity model representing product data
- ProductRepository: Data access layer for product persistence
- ProductIngestionStatusService: Manages ingestion job status and reconciliation
- ProductAiIngestionListener: Listens to ingestion events and triggers AI processing
- ProductBulkIngestRequestedEvent: Event payload for bulk ingestion requests
- RedisStreamProducer: Publishes ingestion events to Redis streams
- AiServiceClient and AiModels: Integration with the AI service for product data extraction and embeddings

```mermaid
graph TB
subgraph "API Gateway"
PC["ProductController"]
PS["ProductService"]
PR["ProductRepository"]
PIS["ProductIngestionStatusService"]
PAI["ProductAiIngestionListener"]
PBIE["ProductBulkIngestRequestedEvent"]
RSP["RedisStreamProducer"]
end
subgraph "AI Service"
ASC["AiServiceClient"]
AIM["AiModels"]
end
PC --> PS
PS --> PR
PS --> PIS
PS --> PAI
PAI --> PBIE
PAI --> RSP
PAI --> ASC
ASC --> AIM
```

**Diagram sources**
- [ProductController.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java)
- [ProductService.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductService.java)
- [ProductRepository.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductRepository.java)
- [ProductIngestionStatusService.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductIngestionStatusService.java)
- [ProductAiIngestionListener.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductAiIngestionListener.java)
- [ProductBulkIngestRequestedEvent.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductBulkIngestRequestedEvent.java)
- [RedisStreamProducer.java](file://api-gateway/src/main/java/com/smarttijara/product/RedisStreamProducer.java)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)
- [AiModels.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiModels.java)

**Section sources**
- [ProductController.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java)
- [ProductService.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductService.java)
- [ProductDTOs.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductDTOs.java)
- [Product.java](file://api-gateway/src/main/java/com/smarttijara/product/Product.java)
- [ProductRepository.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductRepository.java)
- [ProductIngestionStatusService.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductIngestionStatusService.java)
- [ProductAiIngestionListener.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductAiIngestionListener.java)
- [ProductBulkIngestRequestedEvent.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductBulkIngestRequestedEvent.java)
- [RedisStreamProducer.java](file://api-gateway/src/main/java/com/smarttijara/product/RedisStreamProducer.java)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)
- [AiModels.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiModels.java)

## Core Components
This section documents the core product management endpoints and their schemas.

### Base URL and Authentication
- Base URL: https://your-domain.com/api
- Authentication: JWT-based via Authorization header (Bearer token)
- Content-Type: application/json unless otherwise specified

### Product Endpoints

#### Create Product
- Method: POST
- Path: /api/products
- Description: Creates a new product with optional AI-powered ingestion
- Request Body Schema (ProductDTOs.CreateRequest):
  - Required fields: name, price
  - Optional fields: description, coverImageUrl, metadata
- Response: ProductDTOs.Response (includes generated identifiers and timestamps)

Example request path:
- [ProductDTOs.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductDTOs.java)

Example response path:
- [ProductDTOs.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductDTOs.java)

#### Get Product by ID
- Method: GET
- Path: /api/products/{id}
- Path Parameters:
  - id (string): Unique product identifier
- Response: ProductDTOs.Response

Example response path:
- [ProductDTOs.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductDTOs.java)

#### Update Product
- Method: PUT
- Path: /api/products/{id}
- Path Parameters:
  - id (string): Unique product identifier
- Request Body Schema (ProductDTOs.UpdateRequest):
  - Fields: name, price, description, coverImageUrl, metadata (optional updates)
- Response: ProductDTOs.Response

Example request path:
- [ProductDTOs.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductDTOs.java)

#### Delete Product
- Method: DELETE
- Path: /api/products/{id}
- Path Parameters:
  - id (string): Unique product identifier
- Response: 204 No Content

#### Search Products
- Method: GET
- Path: /api/products/search
- Query Parameters:
  - q (string): Text query for full-text search
  - limit (integer, optional): Maximum number of results (default: 20)
  - offset (integer, optional): Pagination offset (default: 0)
  - sortBy (string, optional): Sort field (name, price, createdAt)
  - sortOrder (string, optional): Sort direction (asc, desc)
  - minPrice (number, optional): Minimum price filter
  - maxPrice (number, optional): Maximum price filter
  - metadataFilters (object, optional): JSON object of metadata key-value pairs
- Response: Array of ProductDTOs.Response

Example response path:
- [ProductDTOs.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductDTOs.java)

#### Vector Similarity Search
- Method: POST
- Path: /api/products/vector-search
- Request Body Schema (ProductDTOs.VectorSearchRequest):
  - vector (array): Embedding vector
  - limit (integer, optional): Number of results (default: 20)
  - minPrice (number, optional)
  - maxPrice (number, optional)
  - metadataFilters (object, optional)
- Response: Array of ProductDTOs.Response

Example request path:
- [ProductDTOs.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductDTOs.java)

#### Bulk Upload Products
- Method: POST
- Path: /api/products/bulk
- Description: Submits a bulk ingestion request; returns a job ID for status tracking
- Request Body Schema (ProductDTOs.BulkUploadRequest):
  - products (array): Array of ProductDTOs.CreateRequest entries
  - batchId (string, optional): Identifier for batch correlation
- Response: ProductDTOs.BulkUploadResponse (jobId, submittedCount)

Example request path:
- [ProductDTOs.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductDTOs.java)

#### Get Bulk Ingestion Status
- Method: GET
- Path: /api/products/bulk/status/{jobId}
- Path Parameters:
  - jobId (string): Job identifier returned by bulk upload
- Response: ProductDTOs.BulkStatusResponse (status, processedCount, failedCount, failures)

Example response path:
- [ProductDTOs.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductDTOs.java)

#### AI-Powered Product Ingestion
- Method: POST
- Path: /api/products/ai-ingest
- Description: Initiates AI-powered product data extraction and embedding generation
- Request Body Schema (AiModels.AiIngestionRequest):
  - url (string): Source URL for product data
  - productId (string, optional): Existing product identifier to update
  - extractEmbeddings (boolean): Whether to generate embeddings
- Response: ProductDTOs.AiIngestionResponse (jobId, productId, status)

Example request path:
- [AiModels.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiModels.java)
- [ProductDTOs.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductDTOs.java)

#### Get AI Ingestion Status
- Method: GET
- Path: /api/products/ai-ingest/status/{jobId}
- Path Parameters:
  - jobId (string): AI ingestion job identifier
- Response: ProductDTOs.AiIngestionStatusResponse (status, productId, errors)

Example response path:
- [ProductDTOs.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductDTOs.java)

**Section sources**
- [ProductController.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java)
- [ProductDTOs.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductDTOs.java)
- [AiModels.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiModels.java)

## Architecture Overview
The product API follows a layered architecture:
- Presentation Layer: ProductController exposes REST endpoints
- Application Layer: ProductService orchestrates operations, validates inputs, and coordinates repositories and external services
- Domain Layer: Product entity encapsulates product data and business rules
- Persistence Layer: ProductRepository handles database operations
- Integration Layer: ProductIngestionStatusService manages ingestion jobs, ProductAiIngestionListener processes ingestion events, RedisStreamProducer publishes events, and AiServiceClient interacts with the AI service

```mermaid
sequenceDiagram
participant Client as "Client"
participant Controller as "ProductController"
participant Service as "ProductService"
participant Repo as "ProductRepository"
participant Ingest as "ProductIngestionStatusService"
participant Listener as "ProductAiIngestionListener"
participant Producer as "RedisStreamProducer"
participant AIService as "AiServiceClient"
Client->>Controller : "POST /api/products"
Controller->>Service : "createProduct(createRequest)"
Service->>Repo : "save(product)"
Repo-->>Service : "savedProduct"
Service-->>Controller : "productResponse"
Controller-->>Client : "201 Created"
Client->>Controller : "POST /api/products/bulk"
Controller->>Service : "bulkUpload(bulkRequest)"
Service->>Ingest : "createBulkJob(jobId)"
Service->>Listener : "publishBulkEvent(event)"
Listener->>Producer : "enqueue(event)"
Producer-->>Listener : "ack"
Listener->>AIService : "triggerAIProcessing(event)"
Service-->>Controller : "bulkResponse"
Controller-->>Client : "202 Accepted"
```

**Diagram sources**
- [ProductController.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java)
- [ProductService.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductService.java)
- [ProductRepository.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductRepository.java)
- [ProductIngestionStatusService.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductIngestionStatusService.java)
- [ProductAiIngestionListener.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductAiIngestionListener.java)
- [RedisStreamProducer.java](file://api-gateway/src/main/java/com/smarttijara/product/RedisStreamProducer.java)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)

## Detailed Component Analysis

### ProductController
Responsibilities:
- Exposes REST endpoints for product CRUD, search, bulk operations, and AI ingestion
- Validates request parameters and DTOs
- Translates domain entities to DTOs for responses
- Handles HTTP status codes and error propagation

Key endpoint mappings:
- POST /api/products -> createProduct
- GET /api/products/{id} -> getProductById
- PUT /api/products/{id} -> updateProduct
- DELETE /api/products/{id} -> deleteProduct
- GET /api/products/search -> searchProducts
- POST /api/products/vector-search -> vectorSearch
- POST /api/products/bulk -> bulkUpload
- GET /api/products/bulk/status/{jobId} -> getBulkStatus
- POST /api/products/ai-ingest -> aiIngest
- GET /api/products/ai-ingest/status/{jobId} -> getAiIngestionStatus

Error handling:
- Throws exceptions mapped to appropriate HTTP status codes
- Uses global exception handler for consistent error responses

**Section sources**
- [ProductController.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java)

### ProductService
Responsibilities:
- Coordinates product operations across repositories and services
- Integrates with AI service for data extraction and embeddings
- Manages ingestion job lifecycle and status tracking
- Applies business rules for search filters and pagination

Core operations:
- createProduct: Validates input, persists product, publishes events
- updateProduct: Partial updates with validation
- deleteProduct: Cascade delete with event publishing
- searchProducts: Full-text search with filters and sorting
- vectorSearch: Vector similarity search with metadata filtering
- bulkUpload: Batch ingestion orchestration
- aiIngest: AI-powered ingestion pipeline

**Section sources**
- [ProductService.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductService.java)

### ProductDTOs
Defines request/response schemas:
- CreateRequest: name, price, description, coverImageUrl, metadata
- UpdateRequest: optional fields for partial updates
- Response: complete product representation with identifiers and timestamps
- VectorSearchRequest: embedding vector and filters
- BulkUploadRequest: array of products and optional batchId
- BulkUploadResponse: jobId and counts
- BulkStatusResponse: job status and metrics
- AiIngestionRequest: url, productId, extractEmbeddings
- AiIngestionResponse: jobId, productId, status
- AiIngestionStatusResponse: status, productId, errors

Validation:
- DTO validation ensures required fields and type safety
- Metadata is validated as JSON object

**Section sources**
- [ProductDTOs.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductDTOs.java)

### Product Entity and Repository
Entity fields:
- id, name, description, price, coverImageUrl, metadata, embeddings, createdAt, updatedAt

Repository operations:
- findById, save, delete
- search by name/description (full-text)
- vector similarity search with hnsw index
- paginated results with sorting

Indexes:
- pgvector embeddings index for efficient similarity search
- Full-text search index for text queries

**Section sources**
- [Product.java](file://api-gateway/src/main/java/com/smarttijara/product/Product.java)
- [ProductRepository.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductRepository.java)

### AI Integration Components
ProductAiIngestionListener:
- Consumes ingestion events from Redis streams
- Triggers AI service for data extraction and embedding generation
- Updates product records with extracted data and embeddings

ProductIngestionStatusService:
- Tracks ingestion job progress and completion
- Provides status endpoints for clients
- Manages reconciliation for failed or pending jobs

RedisStreamProducer:
- Publishes ingestion events to Redis streams
- Ensures reliable delivery to listeners

AiServiceClient:
- Calls AI service endpoints for product data extraction
- Handles embedding generation and vector normalization
- Manages retries and error propagation

**Section sources**
- [ProductAiIngestionListener.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductAiIngestionListener.java)
- [ProductIngestionStatusService.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductIngestionStatusService.java)
- [RedisStreamProducer.java](file://api-gateway/src/main/java/com/smarttijara/product/RedisStreamProducer.java)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)
- [AiModels.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiModels.java)

## Dependency Analysis
The product API components exhibit clear separation of concerns with low coupling and high cohesion:
- ProductController depends on ProductService for business logic
- ProductService depends on ProductRepository for persistence and ProductIngestionStatusService for ingestion management
- ProductAiIngestionListener depends on RedisStreamProducer and AiServiceClient
- AiServiceClient depends on AiModels for request/response structures

Potential circular dependencies:
- None observed; dependencies form a clean hierarchy

External dependencies:
- PostgreSQL with pgvector extension for embeddings
- Redis for streaming ingestion events
- AI service for data extraction and embeddings

```mermaid
classDiagram
class ProductController {
+createProduct()
+getProductById()
+updateProduct()
+deleteProduct()
+searchProducts()
+vectorSearch()
+bulkUpload()
+getBulkStatus()
+aiIngest()
+getAiIngestionStatus()
}
class ProductService {
+createProduct()
+updateProduct()
+deleteProduct()
+searchProducts()
+vectorSearch()
+bulkUpload()
+aiIngest()
}
class ProductRepository {
+findById()
+save()
+delete()
+search()
+vectorSimilaritySearch()
}
class ProductIngestionStatusService {
+createBulkJob()
+getBulkStatus()
+reconcileJobs()
}
class ProductAiIngestionListener {
+onBulkEvent()
+onAiEvent()
}
class RedisStreamProducer {
+enqueue()
}
class AiServiceClient {
+extractProductData()
+generateEmbeddings()
}
ProductController --> ProductService : "uses"
ProductService --> ProductRepository : "uses"
ProductService --> ProductIngestionStatusService : "uses"
ProductService --> ProductAiIngestionListener : "uses"
ProductAiIngestionListener --> RedisStreamProducer : "uses"
ProductAiIngestionListener --> AiServiceClient : "uses"
```

**Diagram sources**
- [ProductController.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java)
- [ProductService.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductService.java)
- [ProductRepository.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductRepository.java)
- [ProductIngestionStatusService.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductIngestionStatusService.java)
- [ProductAiIngestionListener.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductAiIngestionListener.java)
- [RedisStreamProducer.java](file://api-gateway/src/main/java/com/smarttijara/product/RedisStreamProducer.java)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)

**Section sources**
- [ProductController.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java)
- [ProductService.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductService.java)
- [ProductRepository.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductRepository.java)
- [ProductIngestionStatusService.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductIngestionStatusService.java)
- [ProductAiIngestionListener.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductAiIngestionListener.java)
- [RedisStreamProducer.java](file://api-gateway/src/main/java/com/smarttijara/product/RedisStreamProducer.java)
- [AiServiceClient.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiServiceClient.java)

## Performance Considerations
- Vector similarity search leverages PostgreSQL with pgvector and HNSW indexes for efficient nearest neighbor retrieval
- Full-text search utilizes PostgreSQL text search capabilities with appropriate indexes
- Bulk operations use asynchronous ingestion with job status tracking to avoid blocking requests
- Pagination parameters (limit, offset) help manage large result sets
- Metadata filters reduce result set size before ranking
- Embedding generation is offloaded to AI service to keep API latency low

## Troubleshooting Guide
Common issues and resolutions:
- Validation errors: Ensure all required fields are present and properly formatted according to DTO schemas
- Authentication failures: Verify JWT token presence and validity in Authorization header
- Search performance: Use appropriate filters and limit parameters; consider vector search for semantic similarity
- Bulk ingestion failures: Check job status endpoint for detailed failure reasons and retry policies
- AI ingestion errors: Review AI service logs and ensure source URLs are accessible and valid

Error handling patterns:
- DTO validation errors return 400 Bad Request with field-specific messages
- Business rule violations return 400 Bad Request with descriptive messages
- Resource not found returns 404 Not Found
- Server errors return 500 Internal Server Error with sanitized messages

**Section sources**
- [ProductController.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java)

## Conclusion
The SmartTijara product API provides a comprehensive set of endpoints for product catalog management, supporting traditional CRUD operations alongside advanced features like vector similarity search, bulk ingestion, and AI-powered product data extraction. The architecture emphasizes scalability, maintainability, and performance through proper separation of concerns, asynchronous processing, and optimized database indexing.

## Appendices

### OpenAPI Specification Reference
For the most up-to-date endpoint definitions, request/response schemas, and example requests/responses, refer to the OpenAPI specification:
- [openapi.yaml](file://docs/openapi.yaml)

### Client Implementation Examples
Example workflows for client applications:

1. Product Catalog Management
```javascript
// Create a new product
const response = await fetch('/api/products', {
  method: 'POST',
  headers: {'Authorization': 'Bearer YOUR_TOKEN'},
  body: JSON.stringify({name: 'Widget', price: 29.99})
});

// Update product metadata
await fetch(`/api/products/${productId}`, {
  method: 'PUT',
  headers: {'Authorization': 'Bearer YOUR_TOKEN'},
  body: JSON.stringify({metadata: {color: 'blue'}})
});
```

2. AI-Powered Product Discovery
```javascript
// Submit AI ingestion request
const ingestionResponse = await fetch('/api/products/ai-ingest', {
  method: 'POST',
  headers: {'Authorization': 'Bearer YOUR_TOKEN'},
  body: JSON.stringify({url: 'https://example.com/product'})
});

const {jobId} = await ingestionResponse.json();
// Poll for completion
const statusResponse = await fetch(`/api/products/ai-ingest/status/${jobId}`);
```

3. Vector Similarity Search
```javascript
// Perform semantic search using embeddings
const vectorResponse = await fetch('/api/products/vector-search', {
  method: 'POST',
  headers: {'Authorization': 'Bearer YOUR_TOKEN'},
  body: JSON.stringify({
    vector: [0.1, 0.2, 0.3],
    limit: 10,
    metadataFilters: {category: 'electronics'}
  })
});
```

4. Bulk Operations
```javascript
// Submit bulk upload
const bulkResponse = await fetch('/api/products/bulk', {
  method: 'POST',
  headers: {'Authorization': 'Bearer YOUR_TOKEN'},
  body: JSON.stringify({
    products: [
      {name: 'Item 1', price: 10},
      {name: 'Item 2', price: 20}
    ]
  })
});

const {jobId} = await bulkResponse.json();
// Track progress
const statusResponse = await fetch(`/api/products/bulk/status/${jobId}`);
```

**Section sources**
- [openapi.yaml](file://docs/openapi.yaml)
- [ProductDTOs.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductDTOs.java)
- [AiModels.java](file://api-gateway/src/main/java/com/smarttijara/ai/AiModels.java)