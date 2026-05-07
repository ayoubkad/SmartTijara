import os
import json
import logging
import asyncio
import functools
from typing import List, Dict, Any, Optional
from concurrent.futures import ThreadPoolExecutor

import chromadb
from chromadb.config import Settings
import redis.asyncio as aioredis
import asyncpg
from sentence_transformers import SentenceTransformer
from google.genai import types

log = logging.getLogger(__name__)

# ─────────────────────────────────────────────
# 1. EXECUTORS & EMBEDDING MODEL
# ─────────────────────────────────────────────
_embedding_executor = ThreadPoolExecutor(max_workers=2, thread_name_prefix="embed")
_chroma_executor = ThreadPoolExecutor(max_workers=4, thread_name_prefix="chroma")

# ⚡ OPTIMIZATION: استخدام 'cpu' كافـتراضي لضمان التوافقية العالية في Docker
device = "cpu"
if os.getenv("ENVIRONMENT") == "local":
    try:
        import torch
        if torch.backends.mps.is_available():
            device = "mps"
    except (ImportError, Exception):
        pass

model = SentenceTransformer("intfloat/multilingual-e5-base", device=device)

# ─────────────────────────────────────────────
# 2. REDIS (Session Memory & Caching)
# ─────────────────────────────────────────────
class RedisStore:
    def __init__(self):
        self.client = aioredis.from_url(
            os.getenv("REDIS_URL", "redis://localhost:6379"),
            decode_responses=True
        )

    async def get_history(self, session_key: str) -> List[types.Content]:
        try:
            raw = await self.client.lrange(f"session:{session_key}", 0, 19)
            history = []
            for entry in raw:
                data = json.loads(entry)
                # ⚡ IMPORTANT: Gemini expects 'model' role, not 'assistant'
                role = "model" if data["role"] == "assistant" else data["role"]
                history.append(types.Content(
                    role=role,
                    parts=[types.Part.from_text(text=data["content"])]
                ))
            return history
        except Exception as e:
            log.warning(f"Redis read error: {e}")
            return []

    async def append_history(self, session_key: str, role: str, content: str):
        try:
            redis_key = f"session:{session_key}"
            async with self.client.pipeline(transaction=True) as pipe:
                pipe.rpush(redis_key, json.dumps({"role": role, "content": content}))
                pipe.expire(redis_key, 86400) # 24 hours
                await pipe.execute()
        except Exception as e:
            log.warning(f"Redis write error: {e}")

    # 🟢 الدوال المضافة والضرورية للـ Caching اللي استعملنا فـ main.py
    async def get_value(self, key: str) -> Optional[str]:
        return await self.client.get(key)

    async def set_value(self, key: str, value: str, expire: int):
        await self.client.setex(key, expire, value)

    async def clear_search_cache(self):
        """مسح جميع نتائج البحث المخزنة مؤقتاً"""
        keys = await self.client.keys("cache:search:*")
        if keys:
            await self.client.delete(*keys)

    async def close(self):
        await self.client.close()

redis_store = RedisStore()

# ─────────────────────────────────────────────
# 3. CHROMADB (Semantic Search)
# ─────────────────────────────────────────────
class ChromaDB:
    def __init__(self):
        host = os.getenv("CHROMA_HOST", "localhost")
        port = int(os.getenv("CHROMA_PORT", "8000"))
        token = os.getenv("CHROMA_TOKEN")

        settings = Settings(
            chroma_client_auth_provider="chromadb.auth.token_authn.TokenAuthClientProvider",
            chroma_client_auth_credentials=token
        ) if token else Settings()

        self.client = chromadb.HttpClient(host=host, port=port, settings=settings)
        self.collection = self.client.get_or_create_collection("smart_tijara_products")

    async def upsert_product(self, seller_id: str, product_id: str, content: str, metadata: Dict[str, Any]):
        loop = asyncio.get_running_loop()
        # Ensure embedding uses 'passage: ' prefix for e5 model documents
        embedding = await loop.run_in_executor(
            _embedding_executor,
            lambda: model.encode(f"passage: {content}").tolist()
        )
        
        # Merge seller_id and product_id into metadata for filtering
        full_metadata = {**metadata, "seller_id": seller_id, "product_id": product_id}
        
        await loop.run_in_executor(
            _chroma_executor,
            functools.partial(
                self.collection.upsert,
                ids=[product_id],
                embeddings=[embedding],
                metadatas=[full_metadata],
                documents=[content]
            )
        )

    async def delete_product(self, seller_id: str, product_id: str):
        # We use product_id as the primary key in ChromaDB
        loop = asyncio.get_running_loop()
        await loop.run_in_executor(
            _chroma_executor,
            functools.partial(
                self.collection.delete,
                ids=[product_id]
            )
        )

    async def semantic_search(self, query: str, seller_id: str) -> List[str]:
        loop = asyncio.get_running_loop()
        embedding = await loop.run_in_executor(
            _embedding_executor,
            lambda: model.encode(f"query: {query}").tolist()
        )

        results = await loop.run_in_executor(
            _chroma_executor,
            functools.partial(
                self.collection.query,
                query_embeddings=[embedding],
                n_results=3,
                where={"seller_id": seller_id}
            )
        )

        ids = []
        if results.get("metadatas") and results["metadatas"][0]:
            for meta in results["metadatas"][0]:
                if "product_id" in meta:
                    ids.append(meta["product_id"])
        return ids

chroma_db = ChromaDB()

# ─────────────────────────────────────────────
# 4. POSTGRESQL (Real-time Details)
# ─────────────────────────────────────────────
class PostgresDB:
    def __init__(self):
        self.pool = None
        self._lock = asyncio.Lock()

    async def _ensure_pool(self):
        if self.pool is None:
            async with self._lock:
                if self.pool is None:
                    try:
                        self.pool = await asyncpg.create_pool(
                            host=os.getenv("POSTGRES_HOST", "localhost"),
                            port=int(os.getenv("POSTGRES_PORT", "5432")),
                            user=os.getenv("POSTGRES_USER"),
                            password=os.getenv("POSTGRES_PASSWORD"),
                            database=os.getenv("POSTGRES_DB"),
                            min_size=1,
                            max_size=10 # ⚡ OPTIMIZATION: تحديد حجم الـ Pool
                        )
                    except Exception as e:
                        log.error(f"Failed to create Postgres pool: {e}")

    async def get_products_by_ids(self, product_ids: List[str]) -> List[Dict[str, Any]]:
        if not product_ids:
            return []

        await self._ensure_pool()
        if self.pool is None:
            log.error("Postgres pool is unavailable, returning empty product list.")
            return []

        try:
            async with self.pool.acquire() as conn:
                # ⚡ OPTIMIZATION: ::uuid[] باش مايطيحش ليك إيرور ديال Type Casting
                # ⬅️ التعديل هنا: رديناها stock_quantity AS stock
                rows = await conn.fetch(
                    "SELECT name, price, stock_quantity AS stock FROM products WHERE id = ANY($1::uuid[])",
                    product_ids
                )
                return [dict(r) for r in rows]
        except Exception as e:
            log.error(f"Error fetching products from Postgres: {e}")
            return []

    # 🟢 ضرورية باش يتسد الـ Pool فاش يطفى السيرفر (Graceful Shutdown)
    async def close(self):
        if self.pool:
            await self.pool.close()
            log.info("PostgreSQL connection pool closed.")

postgres_db = PostgresDB()