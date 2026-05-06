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

# Load model once
model = SentenceTransformer("intfloat/multilingual-e5-base")

# ─────────────────────────────────────────────
# 2. REDIS (Session Memory)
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
                history.append(types.Content(
                    role=data["role"],
                    parts=[types.Part(text=data["content"])]
                ))
            return history
        except Exception as e:
            log.warning(f"Redis read error: {e}")
            return []

    async def append_history(self, session_key: str, role: str, content: str):
        try:
            redis_key = f"session:{session_key}"
            await self.client.rpush(redis_key, json.dumps({"role": role, "content": content}))
            await self.client.expire(redis_key, 86400)
        except Exception as e:
            log.warning(f"Redis write error: {e}")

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

    async def semantic_search(self, query: str, seller_id: str) -> List[str]:
        # Embed query
        loop = asyncio.get_running_loop()
        embedding = await loop.run_in_executor(
            _embedding_executor,
            lambda: model.encode(f"query: {query}").tolist()
        )

        # Run Chroma query in executor
        results = await loop.run_in_executor(
            _chroma_executor,
            functools.partial(
                self.collection.query,
                query_embeddings=[embedding],
                n_results=3,
                where={"seller_id": seller_id}
            )
        )
        
        # Extract product_ids from metadata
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

    async def _ensure_pool(self):
        if self.pool is None:
            self.pool = await asyncpg.create_pool(
                host=os.getenv("POSTGRES_HOST", "localhost"),
                port=int(os.getenv("POSTGRES_PORT", "5432")),
                user=os.getenv("POSTGRES_USER"),
                password=os.getenv("POSTGRES_PASSWORD"),
                database=os.getenv("POSTGRES_DB")
            )

    async def get_products_by_ids(self, product_ids: List[str]) -> List[Dict[str, Any]]:
        await self._ensure_pool()
        async with self.pool.acquire() as conn:
            # Note: Mapping our product metadata to the schema in V1/V2 migrations
            # Assuming table name is 'products' and columns are 'name', 'price', 'stock'
            rows = await conn.fetch(
                "SELECT name, price, stock FROM products WHERE id = ANY($1)",
                product_ids
            )
            return [dict(r) for r in rows]

postgres_db = PostgresDB()
