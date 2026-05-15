## 2024-05-15 - Offloading ChromaDB I/O in FastAPI
**Learning:** Synchronous ChromaDB operations (`upsert`, `query`, `count`, `peek`) in FastAPI endpoints block the asyncio event loop, severely degrading concurrent request handling.
**Action:** Always wrap synchronous I/O operations in `await asyncio.to_thread(...)` within FastAPI endpoints to maintain non-blocking concurrency.
