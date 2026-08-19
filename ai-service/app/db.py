import os
# Avoid CPU thrashing on multi-worker systems
os.environ["OMP_NUM_THREADS"] = os.getenv("OMP_NUM_THREADS", "1")
os.environ["MKL_NUM_THREADS"] = os.getenv("MKL_NUM_THREADS", "1")

import json
import hashlib
import logging
import asyncio
import uuid
from datetime import datetime, timezone
from typing import List, Dict, Any, Optional, Tuple
from concurrent.futures import ThreadPoolExecutor

import redis.asyncio as aioredis
import asyncpg
from pgvector.asyncpg import register_vector
from sentence_transformers import SentenceTransformer
from google.genai import types

log = logging.getLogger(__name__)

EMBEDDING_MODEL_VERSION = "e5-base-v1"
EMBEDDING_DIMENSIONS = 768
REDIS_SOCKET_TIMEOUT_SECONDS = float(os.getenv("REDIS_SOCKET_TIMEOUT_SECONDS", "10.0"))
REDIS_SOCKET_CONNECT_TIMEOUT_SECONDS = float(os.getenv("REDIS_SOCKET_CONNECT_TIMEOUT_SECONDS", "5.0"))
REDIS_RETRY_ON_TIMEOUT = os.getenv("REDIS_RETRY_ON_TIMEOUT", "false").lower() == "true"


def sanitize_log_value(value: Any) -> str:
    return str(value).replace("\r", " ").replace("\n", " ")

# ─────────────────────────────────────────────
# 1. EXECUTORS & EMBEDDING MODEL
# ─────────────────────────────────────────────
_embedding_executor = ThreadPoolExecutor(
    max_workers=int(os.getenv("EMBED_WORKERS", "4")),
    thread_name_prefix="embed",
)

device = "cpu"
if os.getenv("ENVIRONMENT") == "local":
    try:
        import torch
        if torch.backends.mps.is_available():
            device = "mps"
    except (ImportError, Exception):
        pass

model = SentenceTransformer("intfloat/multilingual-e5-base", device=device)


async def encode_passage(text: str) -> List[float]:
    loop = asyncio.get_running_loop()
    return await loop.run_in_executor(
        _embedding_executor,
        lambda: model.encode(f"passage: {text}", normalize_embeddings=True).tolist(),
    )


async def encode_query(text: str) -> List[float]:
    loop = asyncio.get_running_loop()
    return await loop.run_in_executor(
        _embedding_executor,
        lambda: model.encode(f"query: {text}", normalize_embeddings=True).tolist(),
    )


async def encode_passages_batch(texts: List[str]) -> List[List[float]]:
    if not texts:
        return []
    prefixed = [f"passage: {t}" for t in texts]
    loop = asyncio.get_running_loop()
    arr = await loop.run_in_executor(
        _embedding_executor,
        lambda: model.encode(
            prefixed,
            batch_size=int(os.getenv("EMBED_BATCH_SIZE", "32")),
            normalize_embeddings=True,
            show_progress_bar=False,
        ),
    )
    return [row.tolist() for row in arr]


def compute_content_hash(content: str) -> str:
    return hashlib.sha256(f"passage: {content}".encode("utf-8")).hexdigest()


# ─────────────────────────────────────────────
# 2. REDIS (Session Memory & Caching)
# ─────────────────────────────────────────────
class RedisStore:
    def __init__(self):
        from app.metrics import InstrumentedRedis
        raw_client = aioredis.from_url(
            os.getenv("REDIS_URL", "redis://localhost:6379"),
            decode_responses=True,
            socket_timeout=REDIS_SOCKET_TIMEOUT_SECONDS,
            socket_connect_timeout=REDIS_SOCKET_CONNECT_TIMEOUT_SECONDS,
            retry_on_timeout=REDIS_RETRY_ON_TIMEOUT
        )
        self.client = InstrumentedRedis(raw_client)

    async def get_history(self, session_key: str) -> List[types.Content]:
        try:
            raw = await self.client.lrange(f"session:{session_key}", -20, -1)
            history = []
            for entry in raw:
                data = json.loads(entry)
                raw_role = data.get("role", "")
                role_map = {"CUSTOMER": "user", "HUMAN": "user", "USER": "user", "AI": "model", "MERCHANT": "user", "assistant": "model"}
                role = role_map.get(raw_role, "user")
                history.append(types.Content(
                    role=role,
                    parts=[types.Part.from_text(text=data.get("content", ""))]
                ))
            return history
        except Exception as e:
            log.warning("Redis read error: %s", sanitize_log_value(e))
            return []

    async def append_history(self, session_key: str, role: str, content: str):
        try:
            redis_key = f"session:{session_key}"
            async with self.client.pipeline(transaction=True) as pipe:
                entry = {
                    "id": str(uuid.uuid4()),
                    "role": role,
                    "content": content,
                    "createdAt": datetime.now(timezone.utc).isoformat().replace("+00:00", "Z")
                }
                pipe.rpush(redis_key, json.dumps(entry))
                pipe.expire(redis_key, 86400)
                await pipe.execute()
        except Exception as e:
            log.warning("Redis write error: %s", sanitize_log_value(e))

    async def get_value(self, key: str) -> Optional[str]:
        return await self.client.get(key)

    async def set_value(self, key: str, value: str, expire: int):
        await self.client.setex(key, expire, value)

    async def clear_search_cache(self):
        keys = await self.client.keys("cache:search:*")
        if keys:
            await self.client.delete(*keys)

    async def close(self):
        await self.client.close()


redis_store = RedisStore()


# ─────────────────────────────────────────────
# 3. POSTGRESQL (Relational data)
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
                            min_size=int(os.getenv("PG_POOL_MIN", "2")),
                            max_size=int(os.getenv("PG_POOL_MAX", "20")),
                            init=self._register_codecs,
                        )
                    except Exception as e:
                        log.error("Failed to create Postgres pool: %s", sanitize_log_value(e))

    async def ensure_pool(self):
        await self._ensure_pool()

    @staticmethod
    async def _register_codecs(conn):
        try:
            await register_vector(conn)
        except Exception as e:
            log.warning("pgvector codec registration failed: %s", sanitize_log_value(e))

    async def get_products_by_ids(self, product_ids: List[str]) -> List[Dict[str, Any]]:
        if not product_ids:
            return []

        await self._ensure_pool()
        if self.pool is None:
            log.error("Postgres pool is unavailable, returning empty product list.")
            return []

        try:
            async with self.pool.acquire() as conn:
                rows = await conn.fetch(
                    """SELECT name,
                              price,
                              stock_quantity            AS stock,
                              COALESCE(description, '') AS description,
                              category,
                              COALESCE(cover_image_url, '') AS cover_image_url
                       FROM products
                       WHERE id = ANY ($1::uuid[])""",
                    product_ids
                )
                return [dict(r) for r in rows]
        except Exception as e:
            log.error("Error fetching products from Postgres: %s", sanitize_log_value(e))
            return []

    async def close(self):
        if self.pool:
            await self.pool.close()
            log.info("PostgreSQL connection pool closed.")


postgres_db = PostgresDB()


# ─────────────────────────────────────────────
# 4. PGVECTOR STORE (vector search in Postgres)
# ─────────────────────────────────────────────
class PgVectorStore:
    """Vector store backed by Postgres + pgvector. Same interface as the old ChromaDB."""

    def __init__(self, postgres: PostgresDB):
        self._postgres = postgres

    async def upsert_product(self, seller_id: str, product_id: str, content: str, metadata: Dict[str, Any], embedding: Optional[list] = None):
        if metadata:
            log.debug(
                "pgvector metadata received product_id=%s keys=%s",
                sanitize_log_value(product_id),
                sorted(sanitize_log_value(str(k)) for k in metadata.keys()),
            )
        await self._postgres.ensure_pool()
        if self._postgres.pool is None:
            raise RuntimeError("Postgres pool unavailable for pgvector upsert")

        content_hash = compute_content_hash(content)

        # Read current hash first, then release the connection before any CPU-bound embedding work.
        async with self._postgres.pool.acquire() as conn:
            existing = await conn.fetchrow(
                "SELECT content_hash FROM product_embeddings WHERE product_id = $1::uuid",
                product_id,
            )

        if existing and existing["content_hash"] == content_hash:
            log.debug("pgvector upsert skipped (unchanged) product_id=%s", sanitize_log_value(product_id))
            return

        if embedding is None:
            embedding = await encode_passage(content)

        async with self._postgres.pool.acquire() as conn:
            await conn.execute(
                """
                INSERT INTO product_embeddings
                  (product_id, seller_id, embedding, content_hash, content,
                   model_version)
                VALUES ($1::uuid, $2::uuid, $3, $4, $5, $6)
                -- Conflict target uses the (seller_id, product_id) UNIQUE
                -- constraint added in V7. A cross-tenant write attempt (same
                -- product_id but a different seller_id) falls through to the
                -- product_id PRIMARY KEY and aborts the upsert, preventing
                -- one seller's embedding from being silently overwritten.
                -- seller_id is intentionally omitted from DO UPDATE SET
                -- (immutable per row); updated_at is maintained by the
                -- trg_product_embeddings_updated_at BEFORE UPDATE trigger.
                ON CONFLICT (seller_id, product_id) DO UPDATE SET
                    embedding     = EXCLUDED.embedding,
                    content_hash  = EXCLUDED.content_hash,
                    content       = EXCLUDED.content,
                    model_version = EXCLUDED.model_version
                """,
                product_id, seller_id, embedding, content_hash, content, EMBEDDING_MODEL_VERSION,
            )

    async def upsert_products_batch(self, items: List[Tuple[str, str, str, Dict[str, Any]]],
                                   embeddings: Optional[list] = None):
        if not items:
            return
        await self._postgres.ensure_pool()
        if self._postgres.pool is None:
            raise RuntimeError("Postgres pool unavailable for pgvector batch upsert")

        contents = [c for _, _, c, _ in items]
        hashes = [compute_content_hash(c) for c in contents]

        # Fetch existing hashes first, then release the connection before embedding generation.
        async with self._postgres.pool.acquire() as conn:
            existing_rows = await conn.fetch(
                "SELECT product_id::text AS pid, content_hash FROM product_embeddings WHERE product_id = ANY($1::uuid[])",
                [pid for _, pid, _, _ in items],
            )
        existing = {r["pid"]: r["content_hash"] for r in existing_rows}

        to_embed_idx = [i for i, (_, pid, _, _) in enumerate(items) if existing.get(pid) != hashes[i]]
        if not to_embed_idx:
            log.info("pgvector batch upsert: all %d items unchanged", len(items))
            return

        if embeddings is None:
            texts = [contents[i] for i in to_embed_idx]
            computed = await encode_passages_batch(texts)
        else:
            computed = [embeddings[i] for i in to_embed_idx]

        rows = []
        for k, i in enumerate(to_embed_idx):
            seller_id, product_id, content, _meta = items[i]
            rows.append((product_id, seller_id, computed[k], hashes[i], content, EMBEDDING_MODEL_VERSION))

        async with self._postgres.pool.acquire() as conn:
            async with conn.transaction():
                await conn.executemany(
                    """
                    INSERT INTO product_embeddings
                      (product_id, seller_id, embedding, content_hash, content,
                       model_version)
                    VALUES ($1::uuid, $2::uuid, $3, $4, $5, $6)
                    -- See upsert_product for rationale: tenant-scoped conflict
                    -- target preserves multi-tenant integrity; trigger handles
                    -- updated_at; seller_id is immutable.
                    ON CONFLICT (seller_id, product_id) DO UPDATE SET
                        embedding     = EXCLUDED.embedding,
                        content_hash  = EXCLUDED.content_hash,
                        content       = EXCLUDED.content,
                        model_version = EXCLUDED.model_version
                    """,
                    rows,
                )

        log.info("pgvector batch upsert ok: total=%d embedded=%d skipped=%d",
                 len(items), len(to_embed_idx), len(items) - len(to_embed_idx))

    async def delete_product(self, seller_id: str, product_id: str):
        await self._postgres.ensure_pool()
        if self._postgres.pool is None:
            return
        async with self._postgres.pool.acquire() as conn:
            await conn.execute(
                "DELETE FROM product_embeddings WHERE seller_id = $1::uuid AND product_id = $2::uuid",
                seller_id,
                product_id,
            )

    async def semantic_search(self, query: str, seller_id: str) -> List[str]:
        await self._postgres.ensure_pool()
        if self._postgres.pool is None:
            return []

        embedding = await encode_query(query)

        async with self._postgres.pool.acquire() as conn:
            rows = await conn.fetch(
                """
                SELECT product_id::text AS product_id
                FROM product_embeddings
                WHERE seller_id = $1::uuid
                ORDER BY embedding <=> $2
                LIMIT 3
                """,
                seller_id, embedding,
            )
        return [r["product_id"] for r in rows]

    async def hybrid_search(self, query: str, seller_id: str, top_k: int = 3) -> List[str]:
        """
        Performs Hybrid Search combining Vector Search and Full-Text Search (FTS)
        using the Reciprocal Rank Fusion (RRF) algorithm.
        """
        await self._postgres.ensure_pool()
        if self._postgres.pool is None:
            return []

        # 1. Compute embedding for Vector Search
        embedding = await encode_query(query)

        # 2. Execute unified RRF query
        async with self._postgres.pool.acquire() as conn:
            # We fetch top 20 from each to have a healthy overlap for RRF
            rows = await conn.fetch(
                """
                WITH vector_search AS (
                    SELECT product_id,
                           ROW_NUMBER() OVER (ORDER BY embedding <=> $2) as rank
                    FROM product_embeddings
                    WHERE seller_id = $1::uuid
                    ORDER BY embedding <=> $2
                    LIMIT 20
                ),
                fts_search AS (
                    SELECT id as product_id,
                           ROW_NUMBER() OVER (ORDER BY ts_rank_cd(fts, websearch_to_tsquery('simple', $3)) DESC) as rank
                    FROM products
                    WHERE seller_id = $1::uuid
                      AND fts @@ websearch_to_tsquery('simple', $3)
                    ORDER BY rank
                    LIMIT 20
                )
                SELECT COALESCE(v.product_id, f.product_id)::text as product_id
                FROM vector_search v
                FULL OUTER JOIN fts_search f ON v.product_id = f.product_id
                ORDER BY (
                    COALESCE(1.0 / (60 + v.rank), 0.0) +
                    COALESCE(1.0 / (60 + f.rank), 0.0)
                ) DESC
                LIMIT $4
                """,
                seller_id,
                embedding,
                query,
                top_k
            )
        
        return [r["product_id"] for r in rows]


# ─────────────────────────────────────────────
# Public binding (used by main.py)
# ─────────────────────────────────────────────
vector_db = PgVectorStore(postgres_db)
