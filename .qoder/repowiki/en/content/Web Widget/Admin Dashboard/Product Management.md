# Product Management

<cite>
**Referenced Files in This Document**
- [web-widget/app/dashboard/products/page.tsx](file://web-widget/app/dashboard/products/page.tsx)
- [api-gateway/src/main/java/com/smarttijara/product/ProductController.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java)
- [api-gateway/src/main/java/com/smarttijara/product/ProductService.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductService.java)
- [api-gateway/src/main/java/com/smarttijara/product/ProductRepository.java](file://api-gateway/src/main/java/com/smarttijara/product/ProductRepository.java)
- [web-widget/lib/api.ts](file://web-widget/lib/api.ts)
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
This document describes the Product Management section of the e-commerce product catalog interface. It covers the product listing page with grid display, filtering, and search; product data visualization patterns, image handling, and metadata presentation; CRUD operations (create, edit, delete) with workflows; backend API integration and real-time product updates; analytics and inventory tracking; sales performance metrics; bulk operations; product categorization strategies; responsive design patterns; and integration with the AI service for product recommendations.

## Project Structure
The product management feature spans a frontend dashboard built with Next.js and a Spring Boot API gateway:
- Frontend: Next.js page component orchestrating queries, forms, modals, and analytics.
- Backend: REST endpoints for product CRUD and bulk import, with persistence and event publishing.

```mermaid
graph TB
subgraph "Frontend"
UI["Products Page<br/>web-widget/app/dashboard/products/page.tsx"]
API["HTTP Client<br/>web-widget/lib/api.ts"]
end
subgraph "Backend"
PC["ProductController<br/>api-gateway/.../product/ProductController.java"]
PS["ProductService<br/>api-gateway/.../product/ProductService.java"]
PR["ProductRepository<br/>api-gateway/.../product/ProductRepository.java"]
IMG["ImageStorageService<br/>api-gateway/.../storage/ImageStorageService.java"]
end
UI --> API
API --> PC
PC --> PS
PS --> PR
PC --> IMG
```

**Diagram sources**
- [web-widget/app/dashboard/products/page.tsx:63-722](file://web-widget/app/dashboard/products/page.tsx#L63-L722)
- [web-widget/lib/api.ts:250-429](file://web-widget/lib/api.ts#L250-L429)
- [api-gateway/src/main/java/com/smarttijara/product/ProductController.java:24-99](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java#L24-L99)
- [api-gateway/src/main/java/com/smarttijara/product/ProductService.java:25-202](file://api-gateway/src/main/java/com/smarttijara/product/ProductService.java#L25-L202)
- [api-gateway/src/main/java/com/smarttijara/product/ProductRepository.java:12-35](file://api-gateway/src/main/java/com/smarttijara/product/ProductRepository.java#L12-L35)

**Section sources**
- [web-widget/app/dashboard/products/page.tsx:63-722](file://web-widget/app/dashboard/products/page.tsx#L63-L722)
- [api-gateway/src/main/java/com/smarttijara/product/ProductController.java:24-99](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java#L24-L99)

## Core Components
- Product listing page with pagination, search, and actions.
- Product form modal supporting image upload and metadata editing.
- Bulk import modal for CSV-based ingestion.
- Analytics cards for inventory statistics.
- Backend REST endpoints for product CRUD and bulk import.
- Persistence and event publishing for AI ingestion and real-time updates.

**Section sources**
- [web-widget/app/dashboard/products/page.tsx:28-49](file://web-widget/app/dashboard/products/page.tsx#L28-L49)
- [web-widget/app/dashboard/products/page.tsx:86-121](file://web-widget/app/dashboard/products/page.tsx#L86-L121)
- [web-widget/app/dashboard/products/page.tsx:106-112](file://web-widget/app/dashboard/products/page.tsx#L106-L112)
- [api-gateway/src/main/java/com/smarttijara/product/ProductController.java:32-90](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java#L32-L90)
- [api-gateway/src/main/java/com/smarttijara/product/ProductService.java:34-189](file://api-gateway/src/main/java/com/smarttijara/product/ProductService.java#L34-L189)

## Architecture Overview
The product management flow integrates a Next.js UI with a Spring Boot API gateway. The UI uses React Query to fetch paginated product lists, exposes search and filters, and manages product creation/editing via modals. The backend enforces seller scoping, persists products, optionally uploads images, and publishes events for AI ingestion and real-time synchronization.

```mermaid
sequenceDiagram
participant Browser as "Browser"
participant UI as "Products Page<br/>page.tsx"
participant AX as "HTTP Client<br/>api.ts"
participant GW as "ProductController<br/>ProductController.java"
participant SVC as "ProductService<br/>ProductService.java"
participant REPO as "ProductRepository<br/>ProductRepository.java"
Browser->>UI : Navigate to /dashboard/products
UI->>AX : GET /api/products?page,size
AX->>GW : HTTP GET /api/products
GW->>SVC : getProducts(sellerId, pageable)
SVC->>REPO : findBySellerId(...)
REPO-->>SVC : Page<Product>
SVC-->>GW : Page<ProductResponse>
GW-->>AX : 200 OK PageResponse
AX-->>UI : data.content
UI-->>Browser : Render product grid
Browser->>UI : Click "Add New Product"
UI->>AX : POST /api/products (multipart/form-data)
AX->>GW : HTTP POST /api/products
GW->>SVC : createProduct(sellerId, request, image?)
SVC->>REPO : save(product)
SVC-->>GW : ProductResponse
GW-->>AX : 201 Created
AX-->>UI : Invalidate cache and refresh list
```

**Diagram sources**
- [web-widget/app/dashboard/products/page.tsx:56-61](file://web-widget/app/dashboard/products/page.tsx#L56-L61)
- [web-widget/lib/api.ts:250-261](file://web-widget/lib/api.ts#L250-L261)
- [api-gateway/src/main/java/com/smarttijara/product/ProductController.java:47-54](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java#L47-L54)
- [api-gateway/src/main/java/com/smarttijara/product/ProductService.java:66-70](file://api-gateway/src/main/java/com/smarttijara/product/ProductService.java#L66-L70)
- [api-gateway/src/main/java/com/smarttijara/product/ProductRepository.java:14](file://api-gateway/src/main/java/com/smarttijara/product/ProductRepository.java#L14)

## Detailed Component Analysis

### Product Listing Page (Next.js)
- Pagination: Uses React Query with a stable query key and placeholder data to smooth transitions between pages.
- Filtering and Search: Client-side filter by name, ID, or category.
- Analytics Cards: Computes totals, in-stock/out-of-stock counts, and estimated inventory value.
- Modals: Add/Edit product modal with image preview and form validation; Bulk Import modal with CSV template download and submission.
- Actions: Delete triggers a confirmation and backend removal.

```mermaid
flowchart TD
Start(["Render Products Page"]) --> Load["Fetch Page via React Query"]
Load --> HasData{"Has data?"}
HasData --> |No| Loading["Show loading state"]
HasData --> |Yes| Filter["Apply client-side filter"]
Filter --> RenderGrid["Render product grid with image, stock, price"]
RenderGrid --> Actions{"User actions"}
Actions --> |Add/Edit| OpenModal["Open product modal"]
Actions --> |Delete| Confirm["Confirm deletion"]
Confirm --> DeleteAPI["Call DELETE /api/products/{id}"]
DeleteAPI --> Invalidate["Invalidate query cache"]
Invalidate --> Reload["Refetch products"]
OpenModal --> Submit["Submit form (POST/PUT)"]
Submit --> Invalidate
RenderGrid --> Export["Export to CSV"]
RenderGrid --> Import["Open bulk import modal"]
Import --> SubmitCSV["Submit CSV (POST /api/products/bulk-import)"]
SubmitCSV --> Invalidate
```

**Diagram sources**
- [web-widget/app/dashboard/products/page.tsx:86-121](file://web-widget/app/dashboard/products/page.tsx#L86-L121)
- [web-widget/app/dashboard/products/page.tsx:114-121](file://web-widget/app/dashboard/products/page.tsx#L114-L121)
- [web-widget/app/dashboard/products/page.tsx:106-112](file://web-widget/app/dashboard/products/page.tsx#L106-L112)
- [web-widget/app/dashboard/products/page.tsx:177-187](file://web-widget/app/dashboard/products/page.tsx#L177-L187)
- [web-widget/app/dashboard/products/page.tsx:189-215](file://web-widget/app/dashboard/products/page.tsx#L189-L215)
- [web-widget/app/dashboard/products/page.tsx:254-271](file://web-widget/app/dashboard/products/page.tsx#L254-L271)

**Section sources**
- [web-widget/app/dashboard/products/page.tsx:86-121](file://web-widget/app/dashboard/products/page.tsx#L86-L121)
- [web-widget/app/dashboard/products/page.tsx:114-121](file://web-widget/app/dashboard/products/page.tsx#L114-L121)
- [web-widget/app/dashboard/products/page.tsx:106-112](file://web-widget/app/dashboard/products/page.tsx#L106-L112)
- [web-widget/app/dashboard/products/page.tsx:177-187](file://web-widget/app/dashboard/products/page.tsx#L177-L187)
- [web-widget/app/dashboard/products/page.tsx:189-215](file://web-widget/app/dashboard/products/page.tsx#L189-L215)
- [web-widget/app/dashboard/products/page.tsx:254-271](file://web-widget/app/dashboard/products/page.tsx#L254-L271)

### Product Form Modal (Add/Edit)
- Supports image upload with preview and recommended dimensions.
- Fields: name, description, price, category, stock quantity.
- Submission builds multipart/form-data payload and routes to POST (create) or PUT (update).

```mermaid
sequenceDiagram
participant UI as "Products Page"
participant MODAL as "Product Modal"
participant AX as "HTTP Client"
participant GW as "ProductController"
participant SVC as "ProductService"
UI->>MODAL : Open Add/Edit
MODAL->>MODAL : Capture form inputs and image
MODAL->>AX : POST/PUT /api/products (multipart/form-data)
AX->>GW : HTTP POST/PUT
GW->>SVC : create/updateProduct(...)
SVC-->>GW : ProductResponse
GW-->>AX : 201/200 OK
AX-->>UI : Invalidate cache and close modal
```

**Diagram sources**
- [web-widget/app/dashboard/products/page.tsx:519-647](file://web-widget/app/dashboard/products/page.tsx#L519-L647)
- [web-widget/lib/api.ts:250-261](file://web-widget/lib/api.ts#L250-L261)
- [api-gateway/src/main/java/com/smarttijara/product/ProductController.java:32-70](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java#L32-L70)
- [api-gateway/src/main/java/com/smarttijara/product/ProductService.java:34-108](file://api-gateway/src/main/java/com/smarttijara/product/ProductService.java#L34-L108)

**Section sources**
- [web-widget/app/dashboard/products/page.tsx:519-647](file://web-widget/app/dashboard/products/page.tsx#L519-L647)
- [api-gateway/src/main/java/com/smarttijara/product/ProductController.java:32-70](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java#L32-L70)
- [api-gateway/src/main/java/com/smarttijara/product/ProductService.java:34-108](file://api-gateway/src/main/java/com/smarttijara/product/ProductService.java#L34-L108)

### Bulk Import Modal
- Downloads a CSV template with required headers.
- Submits CSV to POST /api/products/bulk-import and displays success/error feedback.

```mermaid
sequenceDiagram
participant UI as "Products Page"
participant IMPORT as "Bulk Import Modal"
participant AX as "HTTP Client"
participant GW as "ProductController"
participant SVC as "ProductService"
UI->>IMPORT : Open import modal
IMPORT->>IMPORT : Select CSV file
IMPORT->>AX : POST /api/products/bulk-import (multipart/form-data)
AX->>GW : HTTP POST
GW->>SVC : bulkImportProducts(sellerId, file)
SVC-->>GW : BulkImportResponse
GW-->>AX : 200 OK
AX-->>UI : Show success count and reset page
```

**Diagram sources**
- [web-widget/app/dashboard/products/page.tsx:649-718](file://web-widget/app/dashboard/products/page.tsx#L649-L718)
- [web-widget/lib/api.ts:250-261](file://web-widget/lib/api.ts#L250-L261)
- [api-gateway/src/main/java/com/smarttijara/product/ProductController.java:82-90](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java#L82-L90)
- [api-gateway/src/main/java/com/smarttijara/product/ProductService.java:123-189](file://api-gateway/src/main/java/com/smarttijara/product/ProductService.java#L123-L189)

**Section sources**
- [web-widget/app/dashboard/products/page.tsx:649-718](file://web-widget/app/dashboard/products/page.tsx#L649-L718)
- [api-gateway/src/main/java/com/smarttijara/product/ProductController.java:82-90](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java#L82-L90)
- [api-gateway/src/main/java/com/smarttijara/product/ProductService.java:123-189](file://api-gateway/src/main/java/com/smarttijara/product/ProductService.java#L123-L189)

### Backend Product API
- GET /api/products: Returns paginated products scoped to the authenticated seller.
- POST /api/products: Creates a product; optional image upload handled by the controller.
- PUT /api/products/{productId}: Updates a product; optional image replacement.
- DELETE /api/products/{productId}: Deletes a product.
- POST /api/products/bulk-import: Imports products from CSV.

```mermaid
classDiagram
class ProductController {
+createProduct(authenticatedSeller, product, image) ProductResponse
+getProducts(authenticatedSeller, pageable) Page
+updateProduct(authenticatedSeller, productId, product, image) ProductResponse
+deleteProduct(authenticatedSeller, productId) Void
+bulkImportProducts(authenticatedSeller, file) BulkImportResponse
}
class ProductService {
+createProduct(sellerId, request, imageUrl) ProductResponse
+getProducts(sellerId, pageable) Page
+updateProduct(sellerId, productId, request, imageUrl) ProductResponse
+deleteProduct(sellerId, productId) void
+bulkImportProducts(sellerId, file) BulkImportResponse
}
class ProductRepository {
+findBySellerId(sellerId, pageable) Page
+findStaleIngestions(status, updatedBefore, maxAttempts, pageable) List
}
ProductController --> ProductService : "delegates"
ProductService --> ProductRepository : "persists"
```

**Diagram sources**
- [api-gateway/src/main/java/com/smarttijara/product/ProductController.java:24-99](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java#L24-L99)
- [api-gateway/src/main/java/com/smarttijara/product/ProductService.java:25-202](file://api-gateway/src/main/java/com/smarttijara/product/ProductService.java#L25-L202)
- [api-gateway/src/main/java/com/smarttijara/product/ProductRepository.java:12-35](file://api-gateway/src/main/java/com/smarttijara/product/ProductRepository.java#L12-L35)

**Section sources**
- [api-gateway/src/main/java/com/smarttijara/product/ProductController.java:32-90](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java#L32-L90)
- [api-gateway/src/main/java/com/smarttijara/product/ProductService.java:34-189](file://api-gateway/src/main/java/com/smarttijara/product/ProductService.java#L34-L189)
- [api-gateway/src/main/java/com/smarttijara/product/ProductRepository.java:14-33](file://api-gateway/src/main/java/com/smarttijara/product/ProductRepository.java#L14-L33)

### Real-Time Product Updates and AI Integration
- After successful create/update, the service publishes product events and enqueues AI ingestion events.
- The UI invalidates cached queries to reflect changes immediately.

```mermaid
sequenceDiagram
participant SVC as "ProductService"
participant TX as "Transaction Sync"
participant RS as "RedisStreamProducer"
participant PUB as "ApplicationEventPublisher"
SVC->>TX : Register afterCommit
TX-->>SVC : afterCommit()
SVC->>RS : publishProductEvent(sellerId, productId, content, metadata)
SVC->>PUB : publish ProductCreatedEvent / ProductBulkIngestRequestedEvent
```

**Diagram sources**
- [api-gateway/src/main/java/com/smarttijara/product/ProductService.java:50-60](file://api-gateway/src/main/java/com/smarttijara/product/ProductService.java#L50-L60)
- [api-gateway/src/main/java/com/smarttijara/product/ProductService.java:93-103](file://api-gateway/src/main/java/com/smarttijara/product/ProductService.java#L93-L103)
- [api-gateway/src/main/java/com/smarttijara/product/ProductService.java:173-178](file://api-gateway/src/main/java/com/smarttijara/product/ProductService.java#L173-L178)

**Section sources**
- [api-gateway/src/main/java/com/smarttijara/product/ProductService.java:50-60](file://api-gateway/src/main/java/com/smarttijara/product/ProductService.java#L50-L60)
- [api-gateway/src/main/java/com/smarttijara/product/ProductService.java:93-103](file://api-gateway/src/main/java/com/smarttijara/product/ProductService.java#L93-L103)
- [api-gateway/src/main/java/com/smarttijara/product/ProductService.java:173-178](file://api-gateway/src/main/java/com/smarttijara/product/ProductService.java#L173-L178)

## Dependency Analysis
- Frontend depends on a typed HTTP client for API communication and React Query for caching and pagination.
- Backend controllers depend on services for business logic and repositories for persistence.
- Services coordinate image storage and event publishing.

```mermaid
graph LR
UI["Products Page<br/>page.tsx"] --> AX["HTTP Client<br/>api.ts"]
AX --> PC["ProductController"]
PC --> PS["ProductService"]
PS --> PR["ProductRepository"]
PC --> IMG["ImageStorageService"]
```

**Diagram sources**
- [web-widget/app/dashboard/products/page.tsx:3-5](file://web-widget/app/dashboard/products/page.tsx#L3-L5)
- [web-widget/lib/api.ts:250-261](file://web-widget/lib/api.ts#L250-L261)
- [api-gateway/src/main/java/com/smarttijara/product/ProductController.java:24-31](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java#L24-L31)
- [api-gateway/src/main/java/com/smarttijara/product/ProductService.java:25-32](file://api-gateway/src/main/java/com/smarttijara/product/ProductService.java#L25-L32)
- [api-gateway/src/main/java/com/smarttijara/product/ProductRepository.java:12](file://api-gateway/src/main/java/com/smarttijara/product/ProductRepository.java#L12)

**Section sources**
- [web-widget/app/dashboard/products/page.tsx:3-5](file://web-widget/app/dashboard/products/page.tsx#L3-L5)
- [web-widget/lib/api.ts:250-261](file://web-widget/lib/api.ts#L250-L261)
- [api-gateway/src/main/java/com/smarttijara/product/ProductController.java:24-31](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java#L24-L31)
- [api-gateway/src/main/java/com/smarttijara/product/ProductService.java:25-32](file://api-gateway/src/main/java/com/smarttijara/product/ProductService.java#L25-L32)
- [api-gateway/src/main/java/com/smarttijara/product/ProductRepository.java:12](file://api-gateway/src/main/java/com/smarttijara/product/ProductRepository.java#L12)

## Performance Considerations
- Pagination: The frontend uses a fixed page size and placeholder data to avoid layout shifts and reduce re-renders during navigation.
- Caching: A moderate stale time balances freshness with reduced network requests.
- Client-side filtering: Efficient for small to medium catalogs; consider server-side filtering for larger datasets.
- Image handling: Prefer optimized images and lazy loading for improved perceived performance.
- Bulk import: CSV parsing occurs server-side; ensure proper validation and batch sizes to prevent timeouts.

[No sources needed since this section provides general guidance]

## Troubleshooting Guide
- Authentication errors: The HTTP client clears session on 401 (except login/register) and redirects to the login page.
- CSRF protection: Unsafe methods automatically warm up CSRF cookies before sending requests.
- Error extraction: Utility extracts user-friendly messages from API responses.
- Product operations: Errors surface via banners and modal alerts; confirm network connectivity and seller scope.

**Section sources**
- [web-widget/lib/api.ts:297-333](file://web-widget/lib/api.ts#L297-L333)
- [web-widget/lib/api.ts:263-272](file://web-widget/lib/api.ts#L263-L272)
- [web-widget/app/dashboard/products/page.tsx:51-54](file://web-widget/app/dashboard/products/page.tsx#L51-L54)
- [web-widget/app/dashboard/products/page.tsx:98-100](file://web-widget/app/dashboard/products/page.tsx#L98-L100)

## Conclusion
The Product Management section provides a robust, real-time product catalog interface with efficient listing, filtering, and CRUD operations. The frontend integrates seamlessly with backend endpoints, supports bulk ingestion, and exposes analytics for inventory oversight. Real-time updates are achieved through event publishing and cache invalidation, while image handling and responsive design ensure a smooth user experience.

[No sources needed since this section summarizes without analyzing specific files]

## Appendices

### Product Data Visualization Patterns
- Grid layout with image thumbnails, category badges, stock indicators, and pricing.
- Hover states and transitions for interactive feedback.
- Responsive breakpoints for mobile and desktop layouts.

**Section sources**
- [web-widget/app/dashboard/products/page.tsx:432-489](file://web-widget/app/dashboard/products/page.tsx#L432-L489)

### Image Handling and Metadata Display
- Image preview in modal with recommended dimensions.
- Fallback icon when no cover image is present.
- Category and stock quantity displayed per product row.

**Section sources**
- [web-widget/app/dashboard/products/page.tsx:437-443](file://web-widget/app/dashboard/products/page.tsx#L437-L443)
- [web-widget/app/dashboard/products/page.tsx:543-565](file://web-widget/app/dashboard/products/page.tsx#L543-L565)
- [web-widget/app/dashboard/products/page.tsx:446-466](file://web-widget/app/dashboard/products/page.tsx#L446-L466)

### Product CRUD Workflows
- Create: Open modal, fill form, attach image, submit, invalidate cache.
- Edit: Pre-fill modal with existing values, replace image if desired, submit.
- Delete: Confirmation prompt, backend removal, event publication, cache invalidation.

**Section sources**
- [web-widget/app/dashboard/products/page.tsx:217-246](file://web-widget/app/dashboard/products/page.tsx#L217-L246)
- [web-widget/app/dashboard/products/page.tsx:177-187](file://web-widget/app/dashboard/products/page.tsx#L177-L187)
- [api-gateway/src/main/java/com/smarttijara/product/ProductController.java:32-70](file://api-gateway/src/main/java/com/smarttijara/product/ProductController.java#L32-L70)

### Integration with Backend API
- Base URL and credentials managed by the HTTP client.
- Automatic CSRF tokens for unsafe methods.
- Typed page responses and error handling utilities.

**Section sources**
- [web-widget/lib/api.ts:12-12](file://web-widget/lib/api.ts#L12-L12)
- [web-widget/lib/api.ts:276-293](file://web-widget/lib/api.ts#L276-L293)
- [web-widget/lib/api.ts:192-199](file://web-widget/lib/api.ts#L192-L199)

### Real-Time Product Updates and AI Recommendations
- After commit, product events are published for AI ingestion and catalog sync.
- UI invalidates queries to reflect changes instantly.

**Section sources**
- [api-gateway/src/main/java/com/smarttijara/product/ProductService.java:50-60](file://api-gateway/src/main/java/com/smarttijara/product/ProductService.java#L50-L60)
- [api-gateway/src/main/java/com/smarttijara/product/ProductService.java:93-103](file://api-gateway/src/main/java/com/smarttijara/product/ProductService.java#L93-L103)
- [web-widget/app/dashboard/products/page.tsx:102-104](file://web-widget/app/dashboard/products/page.tsx#L102-L104)