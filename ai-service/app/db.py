import os
# Avoid CPU thrashing on multi-worker systems
os.environ["OMP_NUM_THREADS"] = os.getenv("OMP_NUM_THREADS", "1")
os.environ["MKL_NUM_THREADS"] = os.getenv("MKL_NUM_THREADS", "1")

import asyncio
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
import hashlib
import json
import logging
import re
from typing import Any, Dict, List, Optional, Tuple
import uuid

import asyncpg
from google.genai import types
from pgvector.asyncpg import register_vector
import redis.asyncio as aioredis
from sentence_transformers import SentenceTransformer

from app.catalog_retrieval import CatalogSearchUnavailable
from app.config import (
    HYBRID_SEARCH_CACHE_KEY_PREFIX,
    REDIS_RETRY_ON_TIMEOUT,
    REDIS_SOCKET_CONNECT_TIMEOUT_SECONDS,
    REDIS_SOCKET_TIMEOUT_SECONDS,
    SMALL_CATALOG_THRESHOLD,
    VECTOR_SEARCH_MAX_DISTANCE,
    sanitize_log_value,
)
from app.vector_store import CatalogIdentityError, PgVectorStore, ProductSearchCriteria, ProductUpsertRecord

log = logging.getLogger(__name__)

_embedding_executor = ThreadPoolExecutor(
    max_workers=int(os.getenv("EMBED_WORKERS", "4")),
    thread_name_prefix="embed",
)


def _resolve_device() -> str:
    if os.getenv("ENVIRONMENT") != "local":
        return "cpu"
    try:
        import torch
        return "mps" if torch.backends.mps.is_available() else "cpu"
    except Exception:
        return "cpu"


device = _resolve_device()
model = SentenceTransformer(
    "intfloat/multilingual-e5-base",
    device=device,
    revision=os.getenv("EMBEDDING_MODEL_REVISION") or None,
)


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


_ROLE_MAP = {
    "CUSTOMER": "user",
    "USER": "user",
    "HUMAN": "model",
    "MERCHANT": "model",
    "SELLER": "model",
    "AI": "model",
    "ASSISTANT": "model",
    "MODEL": "model",
}


class RedisStore:
    def __init__(self):
        from app.metrics import InstrumentedRedis

        raw_client = aioredis.from_url(
            os.getenv("REDIS_URL", "redis://localhost:6379"),
            decode_responses=True,
            socket_timeout=REDIS_SOCKET_TIMEOUT_SECONDS,
            socket_connect_timeout=REDIS_SOCKET_CONNECT_TIMEOUT_SECONDS,
            retry_on_timeout=REDIS_RETRY_ON_TIMEOUT,
        )
        self.client = InstrumentedRedis(raw_client)

    async def get_history(self, session_key: str) -> List[types.Content]:
        try:
            raw = await self.client.lrange(f"session:{session_key}", -20, -1)
            history = []
            for entry in raw:
                data = json.loads(entry)
                raw_role = str(data.get("role") or "").strip().upper()
                role = _ROLE_MAP.get(raw_role, "user")
                history.append(types.Content(role=role, parts=[types.Part.from_text(text=data.get("content", ""))]))
            return history
        except Exception as exc:
            log.warning("Redis read error: %s", sanitize_log_value(exc))
            return []

    async def append_history(self, session_key: str, role: str, content: str):
        try:
            redis_key = f"session:{session_key}"
            async with self.client.pipeline(transaction=True) as pipe:
                entry = {
                    "id": str(uuid.uuid4()),
                    "role": role,
                    "content": content,
                    "createdAt": datetime.now(timezone.utc).isoformat().replace("+00:00", "Z"),
                }
                pipe.rpush(redis_key, json.dumps(entry))
                pipe.expire(redis_key, 86400 * 30)
                await pipe.execute()
        except Exception as exc:
            log.warning("Redis write error: %s", sanitize_log_value(exc))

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
                if cursor in ("0", 0):
                    break
        except Exception as exc:
            log.warning("Failed to clear search cache in Redis: %s", sanitize_log_value(exc))

    async def close(self):
        await self.client.close()


redis_store = RedisStore()


def _parse_valid_uuid(raw_value: Any) -> Optional[str]:
    try:
        return str(uuid.UUID(str(raw_value).strip()))
    except (ValueError, TypeError, AttributeError):
        return None


def _parse_valid_uuids(product_ids: List[str]) -> List[str]:
    parsed = (_parse_valid_uuid(pid) for pid in product_ids)
    return [pid for pid in parsed if pid is not None]


class PostgresDB:
    def __init__(self):
        self.pool = None
        self._lock = asyncio.Lock()

    async def _ensure_pool(self):
        if self.pool is not None:
            return
        async with self._lock:
            if self.pool is not None:
                return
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
            except Exception as exc:
                log.error("Failed to create Postgres pool: %s", sanitize_log_value(exc))
                self.pool = None

    async def ensure_pool(self):
        await self._ensure_pool()

    @staticmethod
    async def _register_codecs(conn):
        try:
            await register_vector(conn)
        except Exception as exc:
            log.warning("pgvector codec registration failed: %s", sanitize_log_value(exc))

    async def _pool_or_fail(self, strict: bool, log_key: str, error_msg: str) -> bool:
        await self._ensure_pool()
        if self.pool is not None:
            return True
        if log_key:
            log.error(log_key)
        if strict:
            raise CatalogSearchUnavailable(error_msg)
        return False

    async def get_products_by_ids(self, product_ids: List[str], seller_id: str, *, strict: bool = False) -> List[Dict[str, Any]]:
        uuid_re = re.compile(r"[0-9a-fA-F]{8}-?[0-9a-fA-F]{4}-?[0-9a-fA-F]{4}-?[0-9a-fA-F]{4}-?[0-9a-fA-F]{12}")
        seller_text = str(seller_id).strip()
        if not uuid_re.fullmatch(seller_text):
            log.error("get_products_by_ids called with invalid seller_id=%s — refusing query", sanitize_log_value(seller_id))
            return []
        valid_seller_uuid = str(uuid.UUID(seller_text))
        valid_uuids = list(map(str, map(uuid.UUID, filter(uuid_re.fullmatch, map(str.strip, map(str, product_ids or ()))))))
        if not valid_uuids:
            return []
        await self._ensure_pool()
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
                products = list(map(dict, rows))
                await self.attach_product_media(valid_seller_uuid, products)
                return products
        except Exception as exc:
            log.error("product_lookup_failed error_class=%s", type(exc).__name__)
            if strict:
                raise CatalogSearchUnavailable("Catalog lookup unavailable") from None
            return []

    async def get_seller_categories(self, seller_id: str, *, strict: bool = False) -> List[str]:
        if not await self._pool_or_fail(strict, "", "Catalog database unavailable"):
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
        except Exception as exc:
            log.warning("Error fetching seller categories: %s", sanitize_log_value(exc))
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
                products = list(map(dict, rows))
                await self.attach_product_media(seller_id, products)
                return products
        except Exception as exc:
            log.error("seller_product_lookup_failed error_class=%s", type(exc).__name__)
            if strict:
                raise CatalogSearchUnavailable("Catalog lookup unavailable") from None
            return []

    async def _fetch_grouped_product_media(
        self, seller_id: str, ids: List[str]
    ) -> dict[str, list[dict[str, Any]]]:
        if self.pool is None or not ids:
            return {}
        try:
            async with self.pool.acquire() as conn:
                rows = await conn.fetch(
                    """SELECT product_id::text AS product_id, media_type, url, delivery_url, thumbnail_url,
                              is_cover, position, duration_seconds
                       FROM product_media
                       WHERE seller_id=$1::uuid AND product_id = ANY($2::uuid[])
                       ORDER BY is_cover DESC, position ASC""",
                    seller_id,
                    ids,
                )
            return _group_product_media_rows(rows)
        except Exception:
            return {}

    async def attach_product_media(self, seller_id: str, products: List[Dict[str, Any]]) -> None:
        if not products:
            return
        ids = [str(product.get("id")) for product in products if product.get("id")]
        grouped = await self._fetch_grouped_product_media(seller_id, ids)
        for product in products:
            _apply_product_media_views(product, grouped.get(str(product.get("id")), []))

    async def close(self):
        if self.pool:
            await self.pool.close()
            log.info("PostgreSQL connection pool closed.")


def _group_product_media_rows(rows: Any) -> dict[str, list[dict[str, Any]]]:
    grouped: dict[str, list[dict[str, Any]]] = {}
    for row in rows:
        item = dict(row)
        if "media_type" not in item:
            raise KeyError("media_type")
        grouped.setdefault(str(item.get("product_id")), []).append(item)
    return grouped


def _to_media_asset_view(asset: dict[str, Any]) -> dict[str, Any]:
    view: dict[str, Any] = {
        "url": asset.get("url"),
        "delivery_url": asset.get("delivery_url") or asset.get("url"),
        "thumbnail_url": asset.get("thumbnail_url"),
        "is_cover": bool(asset.get("is_cover")),
        "position": asset.get("position") or 0,
    }
    if asset.get("media_type") == "video":
        view["duration_seconds"] = asset.get("duration_seconds")
    return view


def _fallback_cover_images(product: Dict[str, Any]) -> list[dict[str, Any]]:
    cover = product.get("cover_image_url") or product.get("image_url") or ""
    if not cover:
        return []
    return [{"url": cover, "delivery_url": cover, "thumbnail_url": None, "is_cover": True, "position": 0}]


def _apply_product_media_views(product: Dict[str, Any], assets: list[dict[str, Any]]) -> None:
    images: list[dict[str, Any]] = []
    video: Optional[dict[str, Any]] = None
    for asset in assets:
        view = _to_media_asset_view(asset)
        if asset.get("media_type") == "video":
            video = view
        else:
            images.append(view)
    if not images:
        images = _fallback_cover_images(product)
    product["images"] = images
    product["video"] = video
    product["image_count"] = len(images)
    product["has_video"] = video is not None


postgres_db = PostgresDB()
vector_db = PgVectorStore(postgres_db)


def _compact_catalog_entry(product: Dict[str, Any]) -> Dict[str, Any]:
    return {
        "id": str(product.get("id")),
        "name": product.get("name"),
        "category": product.get("category"),
        "price": f"{product.get('price')} MAD",
        "stock": product.get("stock", 0),
        "description": product.get("description", ""),
        "image_url": product.get("cover_image_url") or None,
        "image_count": product.get("image_count", 1 if product.get("cover_image_url") else 0),
        "has_video": bool(product.get("has_video")),
        "video_duration": (product.get("video") or {}).get("duration_seconds") if isinstance(product.get("video"), dict) else None,
    }


async def get_seller_catalog_context(
    seller_id: str,
    max_token_char_budget: int = 8000,
) -> Tuple[Optional[str], str, List[Dict[str, Any]]]:
    """Adaptive catalog strategy: inject compact JSON when <= threshold, else use tool search."""
    all_categories = await postgres_db.get_seller_categories(seller_id)
    products = await postgres_db.get_seller_products(seller_id, limit=SMALL_CATALOG_THRESHOLD + 1)
    if not products and not all_categories:
        return None, "General", []

    categories_str = ", ".join(all_categories) if all_categories else "General"
    if len(products) <= SMALL_CATALOG_THRESHOLD:
        compact_catalog = [_compact_catalog_entry(p) for p in products]
        catalog_json = json.dumps(compact_catalog, ensure_ascii=False, separators=(",", ":"))
        if len(catalog_json) <= max_token_char_budget:
            return catalog_json, categories_str, products

    return None, categories_str, products


__all__ = [
    "CatalogIdentityError",
    "PgVectorStore",
    "PostgresDB",
    "ProductSearchCriteria",
    "ProductUpsertRecord",
    "RedisStore",
    "VECTOR_SEARCH_MAX_DISTANCE",
    "compute_content_hash",
    "device",
    "encode_passage",
    "encode_passages_batch",
    "encode_query",
    "get_seller_catalog_context",
    "model",
    "postgres_db",
    "redis_store",
    "vector_db",
]
