## 2024-05-07 - Non-blocking ChromaDB calls in FastAPI
**Learning:** ChromaDB HTTP client operations (like `upsert`, `query`, `count`, `peek`) are synchronous. In a FastAPI asynchronous application, running them directly blocks the event loop, causing degraded concurrency and potential timeout errors under high load.
**Action:** Always wrap synchronous HTTP/IO bound operations from external clients (like ChromaDB) using `await asyncio.to_thread(func, *args, **kwargs)` when inside `async def` endpoints.
