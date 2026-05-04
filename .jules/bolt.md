## 2024-05-20 - Fastapi Sync I/O Block
**Learning:** In FastAPI, calling synchronous I/O operations like `collection.upsert()` and `collection.query()` from the ChromaDB HTTP client directly inside `async def` endpoints blocks the entire asyncio event loop.
**Action:** Always offload synchronous I/O calls to a separate thread using `asyncio.to_thread()` in `async def` routes to maintain high concurrency.
