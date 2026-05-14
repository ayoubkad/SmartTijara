## 2024-11-20 - Fastapi Event Loop Blocking by ChromaDB
**Learning:** ChromaDB HTTP Client API calls (`collection.upsert`, `collection.query`, `collection.count`, etc.) are synchronous HTTP requests. Calling them directly inside FastAPI asynchronous endpoints (`async def`) will block the main event loop, significantly reducing concurrency and causing timeouts under load.
**Action:** Always wrap synchronous I/O operations (like ChromaDB client calls) with `await asyncio.to_thread(...)` when executing them within async FastAPI endpoints to offload the blocking work to background threads.
