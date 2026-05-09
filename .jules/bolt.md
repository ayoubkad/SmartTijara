## 2024-05-18 - Async Blocking with ChromaDB in FastAPI
**Learning:** The ChromaDB HTTP client calls (`upsert`, `query`, `count`, etc.) are synchronous HTTP requests. When called directly inside an `async def` FastAPI endpoint, they block the application's event loop, creating a significant performance bottleneck that limits concurrency.
**Action:** Always wrap synchronous blocking I/O (like network requests from non-async SDKs such as ChromaDB) inside `await asyncio.to_thread(...)` when used in `async def` endpoints, or use `def` endpoints if standard async execution isn't required.
