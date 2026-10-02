# SmartTijara: Omnichannel AI Sales Agent

SmartTijara is a high-performance, multi-service e-commerce platform that leverages Generative AI (Google Gemini) to act as a professional sales agent on WhatsApp and Web. It features real-time chat, product discovery via RAG (Retrieval-Augmented Generation), and seamless order placement.

---

## 🏗 Project Overview & Architecture

The project is structured as a microservices architecture managed via Docker Compose:

1.  **`api-gateway` (Java/Spring Boot)**:
    *   Central entry point for all client requests and webhooks.
    *   Handles authentication (JWT), seller management, product inventory, and conversation state.
    *   Integrates with **Evolution API** for WhatsApp connectivity.
    *   Orchestrates events via **Redis Streams**.

2.  **`ai-service` (Python/FastAPI)**:
    *   Orchestrates the AI agent's logic using **Google Gemini**.
    *   Implements **RAG** using **pgvector** on PostgreSQL for semantic product search.
    *   Processes chat messages and ingestion tasks asynchronously via **Redis Workers**.
    *   Features a sophisticated system prompt optimized for Moroccan Darija and professional sales.

3.  **`web-widget` (Next.js/TypeScript)**:
    *   A modern dashboard and chat interface for sellers to manage customers and conversations.
    *   Built with TailwindCSS and Framer Motion for a polished UI.

4.  **Infrastructure**:
    *   **PostgreSQL**: Primary data store with `pgvector` for embeddings and GIN indexes for Full-Text Search.
    *   **Redis**: Shared cache and message broker for inter-service communication via Streams.
    *   **Evolution API**: WhatsApp gateway for real-time messaging.

---

## 🚀 Building and Running

### Prerequisites
*   Docker & Docker Compose
*   Java 21 (for local gateway development)
*   Python 3.10+ (for local AI service development)
*   Node.js 18+ (for local web-widget development)

### Quick Start (Docker)
1.  Configure your environment:
    ```bash
    cp .env.example .env
    # Fill in GEMINI_API_KEY, EVOLUTION_API_KEY, and other secrets
    ```
2.  Start the core stack:
    ```bash
    docker compose up -d
    ```

Optional crawling and Langfuse infrastructure use the `crawl` and `observability`
Compose profiles. See [Docker deployment](docs/docker-deployment.md) for secrets,
production cookie settings, and profile commands.

### Service-Specific Commands

| Service | Build Command | Run Command | Test Command |
| :--- | :--- | :--- | :--- |
| **API Gateway** | `./mvnw clean package` | `./mvnw spring-boot:run` | `./mvnw test` |
| **AI Service** | `pip install -r requirements.txt` | `uvicorn app.main:app --port 8001` | `pytest` |
| **Web Widget** | `npm install` | `npm run dev` | `npm run lint` |

---

## 🧩 MCP Servers

This project is configured with Model Context Protocol (MCP) servers to enhance AI capabilities:

*   **Playwright**: Enables the AI to interact with web pages, perform automated testing, and scrape data.
*   **Chrome DevTools**: Provides deep integration with Chrome for debugging, performance analysis, and DOM manipulation.

Configuration is located in `.ai/mcp/mcp.json` and local CLI settings in `.gemini/settings.json`.

---

## 🛠 Development Conventions

### General
*   **API Design**: RESTful APIs are used for service communication. Evolution API webhooks are handled by the gateway.
*   **State Management**: Conversation state is tracked in PostgreSQL, with real-time updates pushed via Redis.
*   **Database Migrations**: Managed via **Flyway** in the `api-gateway` (`src/main/resources/db/migration`).

### AI Service
*   **Gemini Integration**: Uses `google-genai` client.
*   **Prompt Engineering**: System prompts are located in `ai-service/app/main.py`. Focus is on professional sales, handling human intervention requests, and Moroccan Darija support.
*   **RAG Flow**: Query -> Embedding (Gemini) -> Vector Search (PostgreSQL/pgvector) -> Context -> Gemini Response.

### API Gateway
*   **Security**: Spring Security with JWT. Webhooks are secured with a shared secret (`EVOLUTION_WEBHOOK_SECRET`).
*   **Domain-Driven Structure**: Logic is organized by domain (auth, product, conversation, etc.).

### Testing
*   **Python**: `pytest` is used for the AI service. Includes specialized tests for chat workers and database interactions.
*   **Java**: JUnit and Mockito for unit tests; Spring Boot Test for integration tests.
*   **Scripts**: `ci_full_test.sh` provides integration checks; reusable diagnostics live in `scripts/debug/` and database maintenance lives in `scripts/db/`.

---

## 📅 Maintenance & Monitoring
*   **Evolution API**: Ensure the webhook is correctly set pointing to the gateway's `/api/chat/webhook/{sellerId}`.
*   **Vector Index**: The `vector-index` container ensures HNSW indexes are applied to the `product_embeddings` table for fast RAG.
