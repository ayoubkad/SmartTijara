## 2024-05-13 - Sync ChromaDB API Blocks FastAPI Event Loop
**Learning:** In the `ai-service` FastAPI application, direct synchronous calls to ChromaDB (`collection.upsert`, `collection.query`, etc.) block the main asyncio event loop. This creates a severe performance bottleneck, reducing concurrency and throughput under load.
**Action:** Always wrap synchronous I/O operations (like ChromaDB client calls) inside `await asyncio.to_thread(...)` when working in async endpoints.
