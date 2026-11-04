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
from app.catalog_retrieval import (
    CatalogSearchUnavailable, catalog_keyword_query,
    customer_category_constraint, normalize_catalog_text,
    is_catalog_browse_query, is_catalog_lowest_price_query, resolve_catalog_categories,
)

log = logging.getLogger(__name__)

from app.config import (
    EMBEDDING_MODEL_VERSION,
    EMBEDDING_DIMENSIONS,
    REDIS_SOCKET_TIMEOUT_SECONDS,
    REDIS_SOCKET_CONNECT_TIMEOUT_SECONDS,
    REDIS_RETRY_ON_TIMEOUT,
    VECTOR_SEARCH_MAX_DISTANCE,
    SMALL_CATALOG_THRESHOLD,
    HYBRID_SEARCH_CACHE_KEY_PREFIX,
    sanitize_log_value,
)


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

model = SentenceTransformer("intfloat/multilingual-e5-base", device=device,
                            revision=os.getenv("EMBEDDING_MODEL_REVISION") or None)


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
                raw_role = str(data.get("role") or "").strip().upper()
                # Human merchant replies and AI replies are the same seller side
                # of a conversation, including after a takeover is released.
                role_map = {"CUSTOMER": "user", "USER": "user", "HUMAN": "model",
                            "MERCHANT": "model", "SELLER": "model", "AI": "model",
                            "ASSISTANT": "model", "MODEL": "model"}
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
                pipe.expire(redis_key, 86400 * 30)
                await pipe.execute()
        except Exception as e:
            log.warning("Redis write error: %s", sanitize_log_value(e))

    async def get_value(self, key: str) -> Optional[str]:
        return await self.client.get(key)

    async def set_value(self, key: str, value: str, expire: int):
        await self.client.setex(key, expire, value)

    async def clear_search_cache(self, seller_id: Optional[str] = None):
        pattern = f"{HYBRID_SEARCH_CACHE_KEY_PREFIX}{seller_id}:*" if seller_id else f"{HYBRID_SEARCH_CACHE_KEY_PREFIX}*"
        try:
            cursor = "0"
            while True:
                cursor, keys = await self.client.scan(cursor=cursor, match=pattern, count=100)
                if keys:
                    await self.client.delete(*keys)
                if cursor == "0" or cursor == 0:
                    break
        except Exception as e:
            log.warning("Failed to clear search cache in Redis: %s", sanitize_log_value(e))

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
                            timeout=10.0,
                            command_timeout=15.0,
                        )
                        log.info("PostgreSQL connection pool created successfully.")
                    except Exception as e:
                        log.error("Failed to create Postgres pool: %s", sanitize_log_value(e))
                        self.pool = None

    async def ensure_pool(self):
        await self._ensure_pool()

    @staticmethod
    async def _register_codecs(conn):
        try:
            await register_vector(conn)
        except Exception as e:
            log.warning("pgvector codec registration failed: %s", sanitize_log_value(e))

    async def get_products_by_ids(self, product_ids: List[str], seller_id: str, *, strict: bool = False) -> List[Dict[str, Any]]:
        if not product_ids or not seller_id:
            return []

        # Validate seller_id defensively - STRICT FAIL-CLOSED
        try:
            valid_seller_uuid = str(uuid.UUID(str(seller_id).strip()))
        except (ValueError, TypeError, AttributeError):
            log.error("get_products_by_ids called with invalid seller_id=%s — refusing query", sanitize_log_value(seller_id))
            return []

        # Validate UUIDs defensively to prevent PostgreSQL syntax cast crashes
        valid_uuids = []
        for pid in product_ids:
            try:
                valid_uuids.append(str(uuid.UUID(str(pid).strip())))
            except (ValueError, TypeError, AttributeError):
                continue
        if not valid_uuids:
            return []

        await self._ensure_pool()
        if self.pool is None:
            log.error("product_lookup_pool_unavailable")
            if strict:
                raise CatalogSearchUnavailable("Catalog lookup unavailable")
            return []

        try:
            async with self.pool.acquire() as conn:
                rows = await conn.fetch(
                    """SELECT id::text                  AS id,
                              name,
                              price,
                              stock_quantity            AS stock,
                              COALESCE(description, '') AS description,
                              category,
                              COALESCE(cover_image_url, '') AS cover_image_url,
                              COALESCE(cover_image_url, '') AS image_url
                       FROM products
                       WHERE id = ANY ($1::uuid[])
                         AND seller_id = $2::uuid""",
                    valid_uuids,
                    valid_seller_uuid,
                )
                return [dict(r) for r in rows]
        except Exception as e:
            log.error("product_lookup_failed error_class=%s", type(e).__name__)
            if strict:
                raise CatalogSearchUnavailable("Catalog lookup unavailable") from None
            return []


    async def get_seller_categories(self, seller_id: str, *, strict: bool = False) -> List[str]:
        await self._ensure_pool()
        if self.pool is None:
            if strict:
                raise CatalogSearchUnavailable("Catalog database unavailable")
            return []
        try:
            async with self.pool.acquire() as conn:
                rows = await conn.fetch(
                    """SELECT DISTINCT category
                       FROM products
                       WHERE seller_id = $1::uuid
                         AND category IS NOT NULL
                         AND TRIM(category) != ''
                       ORDER BY category ASC""",
                    seller_id,
                )
                return [r["category"] for r in rows if r.get("category")]
        except Exception as e:
            log.warning("Error fetching seller categories: %s", sanitize_log_value(e))
            if strict:
                raise CatalogSearchUnavailable("Catalog category lookup unavailable") from None
            return []

    async def get_seller_products(self, seller_id: str, limit: int = 100, offset: int = 0, *, strict: bool = False) -> List[Dict[str, Any]]:
        await self._ensure_pool()
        if self.pool is None:
            log.error("seller_product_lookup_pool_unavailable")
            if strict:
                raise CatalogSearchUnavailable("Catalog lookup unavailable")
            return []

        try:
            async with self.pool.acquire() as conn:
                rows = await conn.fetch(
                    """SELECT id::text AS id,
                              name,
                              price,
                              stock_quantity            AS stock,
                              COALESCE(description, '') AS description,
                              category,
                              COALESCE(cover_image_url, '') AS cover_image_url,
                              COALESCE(cover_image_url, '') AS image_url
                       FROM products
                       WHERE seller_id = $1::uuid
                       ORDER BY name ASC, id ASC
                       LIMIT $2 OFFSET $3""",
                    seller_id,
                    limit,
                    offset,
                )
                return [dict(r) for r in rows]
        except Exception as e:
            log.error("seller_product_lookup_failed error_class=%s", type(e).__name__)
            if strict:
                raise CatalogSearchUnavailable("Catalog lookup unavailable") from None
            return []

    async def close(self):
        if self.pool:
            await self.pool.close()
            log.info("PostgreSQL connection pool closed.")


postgres_db = PostgresDB()


# ─────────────────────────────────────────────
# 4. PGVECTOR STORE (vector search in Postgres)
# ─────────────────────────────────────────────
class CatalogIdentityError(ValueError):
    """A request has no valid, unique product identity in its seller catalogue."""


class PgVectorStore:
    """Vector store backed by Postgres + pgvector. Same interface as the old ChromaDB."""

    def __init__(self, postgres: PostgresDB):
        self._postgres = postgres

    async def _validated_existing(self, items):
        """Check canonical ownership before considering an unchanged vector a success."""
        ids = [product_id for _, product_id, _, _ in items]
        if len(ids) != len(set(ids)):
            raise CatalogIdentityError("Duplicate product identity in ingestion batch")
        await self._postgres.ensure_pool()
        if self._postgres.pool is None:
            raise RuntimeError("Postgres pool unavailable for pgvector ingestion")
        async with self._postgres.pool.acquire() as conn:
            rows = await conn.fetch("""
                SELECT p.id::text AS pid, p.seller_id::text AS owner,
                       e.content_hash, e.model_version
                FROM products p
                LEFT JOIN product_embeddings e
                  ON e.product_id = p.id AND e.seller_id = p.seller_id
                WHERE p.id = ANY($1::uuid[])
            """, ids)
        existing = {row["pid"]: row for row in rows}
        for seller_id, product_id, _, _ in items:
            if product_id not in existing or existing[product_id]["owner"] != seller_id:
                raise CatalogIdentityError("No product matching requested catalogue identity")
        return existing

    async def upsert_product(self, seller_id: str, product_id: str, content: str, metadata: Dict[str, Any], embedding: Optional[list] = None):
        if metadata:
            log.debug(
                "pgvector metadata received product_id=%s keys=%s",
                sanitize_log_value(product_id),
                sorted(sanitize_log_value(str(k)) for k in metadata.keys()),
            )
        # Validate UUIDs defensively
        try:
            seller_id = str(uuid.UUID(str(seller_id)))
            product_id = str(uuid.UUID(str(product_id)))
        except (ValueError, TypeError, AttributeError) as e:
            raise CatalogIdentityError("Invalid catalogue UUID") from e

        existing_rows = await self._validated_existing([(seller_id, product_id, content, metadata)])

        content_hash = compute_content_hash(content)

        existing = existing_rows[product_id]

        if existing and existing["content_hash"] == content_hash and existing.get("model_version") == EMBEDDING_MODEL_VERSION:
            log.debug("pgvector upsert skipped (unchanged) product_id=%s", sanitize_log_value(product_id))
            return {"ingested": 0, "skipped_unchanged": 1}

        if embedding is None:
            embedding = await encode_passage(content)

        async with self._postgres.pool.acquire() as conn:
            await conn.execute(
                """
                INSERT INTO product_embeddings
                  (product_id, seller_id, embedding, content_hash, content,
                   model_version)
                VALUES ($1::uuid, $2::uuid, $3, $4, $5, $6)
                ON CONFLICT (seller_id, product_id) DO UPDATE SET
                    embedding     = EXCLUDED.embedding,
                    content_hash  = EXCLUDED.content_hash,
                    content       = EXCLUDED.content,
                    model_version = EXCLUDED.model_version
                """,
                product_id, seller_id, embedding, content_hash, content, EMBEDDING_MODEL_VERSION,
            )
        return {"ingested": 1, "skipped_unchanged": 0}

    async def upsert_products_batch(self, items: List[Tuple[str, str, str, Dict[str, Any]]],
                                   embeddings: Optional[list] = None):
        if not items:
            return {"ingested": 0, "skipped_unchanged": 0, "failed_product_ids": []}

        # Defensive UUID validation on all items
        valid_items = []
        for s_id, p_id, c, m in items:
            try:
                valid_items.append((str(uuid.UUID(str(s_id))), str(uuid.UUID(str(p_id))), str(c), m))
            except (ValueError, TypeError, AttributeError) as error:
                raise CatalogIdentityError("Invalid catalogue UUID in batch") from error
        items = valid_items

        if embeddings is not None and len(embeddings) != len(items):
            raise ValueError(f"embeddings length ({len(embeddings)}) does not match items length ({len(items)})")

        existing_rows = await self._validated_existing(items)

        contents = [c for _, _, c, _ in items]
        hashes = [compute_content_hash(c) for c in contents]

        existing = {pid: (row["content_hash"], row["model_version"]) for pid, row in existing_rows.items()}

        to_embed_idx = [
            i for i, (_, pid, _, _) in enumerate(items)
            if existing.get(pid) != (hashes[i], EMBEDDING_MODEL_VERSION)
        ]
        if not to_embed_idx:
            log.info("pgvector batch upsert: all %d items unchanged", len(items))
            return {"ingested": 0, "skipped_unchanged": len(items), "failed_product_ids": []}

        if embeddings is None:
            texts = [contents[i] for i in to_embed_idx]
            computed = await encode_passages_batch(texts)
        else:
            computed = [embeddings[i] for i in to_embed_idx]
        if len(computed) != len(to_embed_idx):
            raise RuntimeError("Embedding batch did not return one vector per requested product")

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
        return {"ingested": len(to_embed_idx), "skipped_unchanged": len(items) - len(to_embed_idx),
                "failed_product_ids": []}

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
                  AND (embedding <=> $2) <= $3
                ORDER BY embedding <=> $2
                LIMIT 3
                """,
                seller_id, embedding, VECTOR_SEARCH_MAX_DISTANCE,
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
                      AND (embedding <=> $2) <= $5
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
                top_k,
                VECTOR_SEARCH_MAX_DISTANCE,
            )
        
        return [r["product_id"] for r in rows]

    async def search_store_products(
        self,
        seller_id: str,
        query: str,
        category: Optional[str] = None,
        exclude_product_id: Optional[str] = None,
        max_price: Optional[float] = None,
        limit: int = 6,
        browse: bool = False,
        lowest_price: bool = False,
        *,
        customer_query: Optional[str] = None,
    ) -> List[Dict[str, Any]]:
        """Current relational facts, with exact, semantic, lexical and category search.

        Category aliases resolve only to this seller's actual categories. An
        unavailable database is a technical error, never an empty inventory.
        """
        try:
            seller_id = str(uuid.UUID(str(seller_id).strip()))
        except (ValueError, TypeError, AttributeError):
            return []
        await self._postgres.ensure_pool()
        if self._postgres.pool is None:
            raise CatalogSearchUnavailable("Catalog database unavailable")

        exclude_uuid = None
        exclude_name_pattern = None
        if exclude_product_id:
            raw_exclude = str(exclude_product_id).strip()
            if raw_exclude:
                try:
                    exclude_uuid = uuid.UUID(raw_exclude)
                except (ValueError, TypeError, AttributeError):
                    escaped = raw_exclude.replace("%", "\\%").replace("_", "\\_")
                    exclude_name_pattern = f"%{escaped}%" if len(raw_exclude) >= 4 else escaped

        query = str(query or "").strip()
        price_sorted = lowest_price or is_catalog_lowest_price_query(query)
        keywords = catalog_keyword_query(query, strip_price_intent=price_sorted)
        try:
            available_categories = await self._postgres.get_seller_categories(seller_id, strict=True)
        except Exception as error:
            raise CatalogSearchUnavailable("Catalog category lookup unavailable") from error
        matched_categories = resolve_catalog_categories(available_categories, query, category)
        # Legacy internal callers have no provenance, so keep their resolved
        # category constraint. Native searches pass original customer text:
        # Gemini's category argument alone is only a hint, never customer consent.
        constraint = (customer_category_constraint(available_categories, customer_query, category)
                      if customer_query is not None else matched_categories if category and category.strip() else None)
        if constraint == [] and customer_query is not None:
            return []
        effective_categories = constraint if constraint is not None else matched_categories
        browsing = browse or not query or is_catalog_browse_query(query) or (price_sorted and not keywords)
        if customer_query is not None and constraint is None:
            effective_categories = []
        elif browsing and not matched_categories and constraint is None:
            effective_categories = []
        category_filters = [value.replace("%", "\\%").replace("_", "\\_")
                            for value in effective_categories] or None
        filters = """
            WHERE p.seller_id = $1::uuid
              AND ($2::text[] IS NULL OR p.category ILIKE ANY($2::text[]))
              AND ($3::uuid IS NULL OR p.id != $3::uuid)
              AND ($4::text IS NULL OR p.name NOT ILIKE $4)
              AND ($5::numeric IS NULL OR p.price <= $5)
        """
        projection = """
            p.id::text AS id, p.name AS title, p.name,
            COALESCE(p.description, '') AS description, p.price, p.category,
            COALESCE(p.cover_image_url, '') AS image_url,
            COALESCE(p.cover_image_url, '') AS cover_image_url,
            p.stock_quantity AS stock
        """
        args = (seller_id, category_filters, exclude_uuid, exclude_name_pattern, max_price)
        order = "ORDER BY (COALESCE(p.stock_quantity, 0) > 0) DESC, p.price ASC, p.name ASC, p.id ASC"

        def results(rows, matched_by):
            return [dict(row, matched_by=matched_by) for row in rows]

        try:
            async with self._postgres.pool.acquire() as conn:
                if not browsing:
                    # A category inferred from words in the product name must
                    # not hide an exact identity (for example Google Home Hub).
                    exact_args = args if constraint is not None else (
                        seller_id, None, exclude_uuid, exclude_name_pattern, max_price,
                    )
                    rows = await conn.fetch(
                        f"SELECT {projection} FROM products p {filters} "
                        f"AND lower(btrim(p.name)) = lower(btrim($6::text)) {order} LIMIT $7",
                        *exact_args, query, limit,
                    )
                    if rows:
                        return results(rows, "exact_name")
                if browsing:
                    rows = await conn.fetch(
                        f"SELECT {projection} FROM products p {filters} {order} LIMIT $6",
                        *args, limit,
                    )
                    return results(rows, "browse")

            embedding_failed = False
            semantic_results = []
            if not price_sorted:
                try:
                    embedding = await encode_query(query)
                except Exception as error:
                    embedding_failed = True
                    log.warning("catalog_search_embedding_unavailable error_class=%s", type(error).__name__)
                else:
                    async with self._postgres.pool.acquire() as conn:
                        rows = await conn.fetch(
                            f"SELECT {projection}, (pe.embedding <=> $6) AS distance FROM products p "
                            "INNER JOIN product_embeddings pe ON p.id = pe.product_id AND p.seller_id = pe.seller_id "
                            f"{filters} AND (pe.embedding <=> $6) <= $7 ORDER BY distance ASC LIMIT $8",
                            *args, embedding, VECTOR_SEARCH_MAX_DISTANCE, limit,
                        )
                        if rows:
                            semantic_results = results(rows, "semantic")

            keywords = keywords or query
            literal_pattern = "%" + keywords.replace("%", "\\%").replace("_", "\\_") + "%"
            async with self._postgres.pool.acquire() as conn:
                rows = await conn.fetch(
                    f"SELECT {projection} FROM products p {filters} AND ("
                    "(p.fts IS NOT NULL AND p.fts @@ websearch_to_tsquery('simple', $6)) "
                    "OR p.name ILIKE $8 OR p.description ILIKE $8 OR p.category ILIKE $8) "
                    + (order if price_sorted else
                       "ORDER BY CASE WHEN p.fts IS NOT NULL AND p.fts @@ websearch_to_tsquery('simple', $6) "
                       "THEN ts_rank_cd(p.fts, websearch_to_tsquery('simple', $6)) ELSE 0.0 END DESC, "
                       "(COALESCE(p.stock_quantity, 0) > 0) DESC, p.price ASC, p.name ASC")
                    + " LIMIT $7",
                    *args, keywords, limit, literal_pattern,
                )
                if semantic_results:
                    # A full set of literal name tokens is stronger identity
                    # evidence than a nearby vector (S26 must not lose to S25).
                    # Other lexical/category hits do not change vector ordering.
                    name_tokens = set(keywords.split())
                    strong = [row for row in rows if len(name_tokens) >= 2 and name_tokens.issubset(
                        normalize_catalog_text(row["name"]).split())]
                    merged = results(strong, "keyword") + semantic_results
                    seen = set()
                    unique = []
                    for row in merged:
                        if row["id"] not in seen:
                            seen.add(row["id"])
                            unique.append(row)
                    return unique[:limit]
                if rows:
                    return results(rows, "keyword")
                # Context/category fallback is intentionally broader than the
                # original query. Tool metadata prevents claiming absent specs.
                fallback_categories = constraint if constraint is not None else matched_categories
                if fallback_categories:
                    rows = await conn.fetch(
                        f"SELECT {projection} FROM products p {filters} {order} LIMIT $6",
                        seller_id, [value.replace("%", "\\%").replace("_", "\\_") for value in fallback_categories],
                        exclude_uuid, exclude_name_pattern, max_price, limit,
                    )
                    if rows:
                        return results(rows, "category")
            if embedding_failed:
                raise CatalogSearchUnavailable("Semantic search unavailable and no relational match")
            return []
        except CatalogSearchUnavailable:
            raise
        except Exception as error:
            log.error("catalog_search_database_failed error_class=%s", type(error).__name__)
            raise CatalogSearchUnavailable("Catalog lookup unavailable") from error


# ─────────────────────────────────────────────
# Public binding (used by main.py)
# ─────────────────────────────────────────────
vector_db = PgVectorStore(postgres_db)


async def get_seller_catalog_context(
    seller_id: str,
    max_token_char_budget: int = 8000
) -> Tuple[Optional[str], str, List[Dict[str, Any]]]:
    """
    Adaptive Catalog Strategy:
    - If active products count <= SMALL_CATALOG_THRESHOLD (35) AND catalog JSON size <= token budget:
      Returns (catalog_json, categories_str, products) for in-context catalog injection.
    - If active products count > SMALL_CATALOG_THRESHOLD or exceeds token budget:
      Returns (None, categories_str, products) for structured tool search mode.
    """
    all_categories = await postgres_db.get_seller_categories(seller_id)
    products = await postgres_db.get_seller_products(seller_id, limit=SMALL_CATALOG_THRESHOLD + 1)
    if not products and not all_categories:
        return None, "General", []

    categories_str = ", ".join(all_categories) if all_categories else "General"

    if len(products) <= SMALL_CATALOG_THRESHOLD:
        compact_catalog = []
        for p in products:
            price_val = p.get("price")
            price_str = f"{price_val} MAD" if price_val is not None else "السعر عند الطلب"
            compact_catalog.append({
                "id": str(p.get("id")),
                "name": p.get("name"),
                "category": p.get("category"),
                "price": f"{p.get('price')} MAD",
                "stock": p.get("stock", 0),
                "description": p.get("description", ""),
                "image_url": p.get("cover_image_url") or None,
            })
        catalog_json = json.dumps(compact_catalog, ensure_ascii=False, indent=2)
        if len(catalog_json) <= max_token_char_budget:
            return catalog_json, categories_str, products

    return None, categories_str, products
