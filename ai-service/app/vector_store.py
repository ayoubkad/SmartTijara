"""PostgreSQL + pgvector store for seller-scoped product embeddings and hybrid search."""
from __future__ import annotations

from dataclasses import dataclass
import inspect
import logging
import sys
from typing import Any, Dict, List, Optional, Tuple
import uuid

from app.catalog_retrieval import (
    CatalogSearchUnavailable,
    LexicalQueryPlan,
    build_lexical_query_plan,
    catalog_keyword_query,
    customer_category_constraint,
    expand_commerce_aliases,
    is_catalog_browse_query,
    is_catalog_lowest_price_query,
    merge_keyword_and_semantic,
    resolve_catalog_categories,
)
from app.config import EMBEDDING_MODEL_VERSION, VECTOR_SEARCH_MAX_DISTANCE, sanitize_log_value

log = logging.getLogger(__name__)

_SEARCH_FILTERS = """
            WHERE p.seller_id = $1::uuid
              AND ($2::text[] IS NULL OR p.category ILIKE ANY($2::text[]))
              AND ($3::uuid IS NULL OR p.id != $3::uuid)
              AND ($4::text IS NULL OR p.name NOT ILIKE $4)
              AND ($5::numeric IS NULL OR p.price <= $5)
        """
_SEARCH_PROJECTION = """
            p.id::text AS id, p.name AS title, p.name,
            COALESCE(p.description, '') AS description, p.price, p.category,
            COALESCE(p.cover_image_url, '') AS image_url,
            COALESCE(p.cover_image_url, '') AS cover_image_url,
            p.stock_quantity AS stock
        """
_SEARCH_ORDER = "ORDER BY (COALESCE(p.stock_quantity, 0) > 0) DESC, p.price ASC, p.name ASC, p.id ASC"

_UPSERT_SQL = """
                INSERT INTO product_embeddings
                  (product_id, seller_id, embedding, content_hash, content,
                   model_version)
                VALUES ($1::uuid, $2::uuid, $3, $4, $5, $6)
                ON CONFLICT (seller_id, product_id) DO UPDATE SET
                    embedding     = EXCLUDED.embedding,
                    content_hash  = EXCLUDED.content_hash,
                    content       = EXCLUDED.content,
                    model_version = EXCLUDED.model_version
                """


class CatalogIdentityError(ValueError):
    """A request has no valid, unique product identity in its seller catalogue."""


@dataclass(frozen=True)
class ProductSearchCriteria:
    seller_id: str
    query: str
    category: Optional[str] = None
    exclude_product_id: Optional[str] = None
    max_price: Optional[float] = None
    limit: int = 6
    browse: bool = False
    lowest_price: bool = False
    customer_query: Optional[str] = None


@dataclass(frozen=True)
class ProductUpsertRecord:
    seller_id: str
    product_id: str
    content: str
    metadata: Dict[str, Any]
    embedding: Optional[list] = None


@dataclass(frozen=True)
class _SearchExecutionContext:
    seller_id: str
    query: str
    limit: int
    args: Tuple[Any, ...]
    browsing: bool
    price_sorted: bool
    keywords: str
    constraint: Optional[List[str]]
    matched_categories: List[str]


def _db_attr(name: str) -> Any:
    db_mod = sys.modules.get("app.db")
    if db_mod is not None and hasattr(db_mod, name):
        return getattr(db_mod, name)
    import app.db as resolved_db
    return getattr(resolved_db, name)


def _coerce_dataclass(args: tuple, kwargs: dict, cls: Any) -> Any:
    if not kwargs and len(args) == 1:
        if isinstance(args[0], cls):
            return args[0]
    return cls(*args, **kwargs)


def _validate_uuid_str(value: Any) -> Optional[str]:
    try:
        return str(uuid.UUID(str(value).strip()))
    except (ValueError, TypeError, AttributeError):
        return None


def _escape_ilike(value: str) -> str:
    return value.replace("%", "\\%").replace("_", "\\_")


def _parse_exclude_filter(exclude_product_id: Optional[str]) -> Tuple[Optional[uuid.UUID], Optional[str]]:
    if not exclude_product_id:
        return None, None
    raw = str(exclude_product_id).strip()
    if not raw:
        return None, None
    try:
        return uuid.UUID(raw), None
    except (ValueError, TypeError, AttributeError):
        escaped = _escape_ilike(raw)
        return None, (f"%{escaped}%" if len(raw) >= 4 else escaped)


def _format_search_results(rows: list, matched_by: str) -> List[Dict[str, Any]]:
    return [dict(row, matched_by=matched_by) for row in rows]


def _resolve_category_constraint(
    available_categories: List[str],
    criteria: ProductSearchCriteria,
    matched_categories: List[str],
) -> Optional[List[str]]:
    if criteria.customer_query is not None:
        return customer_category_constraint(available_categories, criteria.customer_query, criteria.category)
    if criteria.category and criteria.category.strip():
        return matched_categories
    return None


def _resolve_effective_categories(
    criteria: ProductSearchCriteria,
    constraint: Optional[List[str]],
    matched_categories: List[str],
    browsing: bool,
) -> List[str]:
    if constraint is not None:
        return constraint
    if criteria.customer_query is not None:
        return []
    if browsing and not matched_categories:
        return []
    return matched_categories


def _validate_batch_items(items: List[Tuple[str, str, str, Dict[str, Any]]]) -> List[Tuple[str, str, str, Dict[str, Any]]]:
    valid_items: List[Tuple[str, str, str, Dict[str, Any]]] = []
    for seller_id, product_id, content, metadata in items:
        try:
            valid_items.append((str(uuid.UUID(str(seller_id))), str(uuid.UUID(str(product_id))), str(content), metadata))
        except (ValueError, TypeError, AttributeError) as error:
            raise CatalogIdentityError("Invalid catalogue UUID in batch") from error
    return valid_items


def _assert_batch_ownership(items: list, existing: dict) -> None:
    for seller_id, product_id, _, _ in items:
        if product_id not in existing or existing[product_id]["owner"] != seller_id:
            raise CatalogIdentityError("No product matching requested catalogue identity")


def _existing_embedding_unchanged(existing_row: Any, content_hash: str) -> bool:
    if not existing_row or existing_row["content_hash"] != content_hash:
        return False
    return existing_row.get("model_version") == EMBEDDING_MODEL_VERSION


def _stale_batch_indices(items: list, existing_rows: dict, hashes: List[str]) -> List[int]:
    existing = {pid: (row["content_hash"], row["model_version"]) for pid, row in existing_rows.items()}
    return [i for i, (_, pid, _, _) in enumerate(items) if existing.get(pid) != (hashes[i], EMBEDDING_MODEL_VERSION)]


def _prepare_batch_rows(items: list, to_embed_idx: List[int], hashes: List[str], computed: list) -> list:
    return [
        (items[idx][1], items[idx][0], computed[pos], hashes[idx], items[idx][2], EMBEDDING_MODEL_VERSION)
        for pos, idx in enumerate(to_embed_idx)
    ]


def _is_browsing_request(criteria: ProductSearchCriteria, query: str, price_sorted: bool, keywords: str) -> bool:
    if criteria.browse or not query:
        return True
    if is_catalog_browse_query(query):
        return True
    return price_sorted and not keywords


class PgVectorStore:
    """Vector store backed by Postgres + pgvector. Same interface as the old ChromaDB."""

    def __init__(self, postgres: Any):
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
            rows = await conn.fetch(
                """
                SELECT p.id::text AS pid, p.seller_id::text AS owner,
                       e.content_hash, e.model_version
                FROM products p
                LEFT JOIN product_embeddings e
                  ON e.product_id = p.id AND e.seller_id = p.seller_id
                WHERE p.id = ANY($1::uuid[])
                """,
                ids,
            )
        existing = {row["pid"]: row for row in rows}
        _assert_batch_ownership(items, existing)
        return existing

    @staticmethod
    def _validate_upsert_identity(record: ProductUpsertRecord) -> Tuple[str, str]:
        if record.metadata:
            log.debug(
                "pgvector metadata received product_id=%s keys=%s",
                sanitize_log_value(record.product_id),
                sorted(sanitize_log_value(str(k)) for k in record.metadata.keys()),
            )
        seller_id = _validate_uuid_str(record.seller_id)
        product_id = _validate_uuid_str(record.product_id)
        if seller_id is None or product_id is None:
            raise CatalogIdentityError("Invalid catalogue UUID")
        return seller_id, product_id

    async def upsert_product(self, *args, **kwargs):
        record = _coerce_dataclass(args, kwargs, ProductUpsertRecord)
        seller_id, product_id = self._validate_upsert_identity(record)
        existing_rows = await self._validated_existing([(seller_id, product_id, record.content, record.metadata)])
        content_hash = _db_attr("compute_content_hash")(record.content)
        if _existing_embedding_unchanged(existing_rows[product_id], content_hash):
            log.debug("pgvector upsert skipped (unchanged) product_id=%s", sanitize_log_value(product_id))
            return {"ingested": 0, "skipped_unchanged": 1}

        embedding = record.embedding if record.embedding is not None else await _db_attr("encode_passage")(record.content)
        async with self._postgres.pool.acquire() as conn:
            await conn.execute(_UPSERT_SQL, product_id, seller_id, embedding, content_hash, record.content, EMBEDDING_MODEL_VERSION)
        return {"ingested": 1, "skipped_unchanged": 0}

    async def _resolve_batch_embeddings(
        self,
        to_embed_idx: List[int],
        contents: List[str],
        embeddings: Optional[list],
    ) -> list:
        if embeddings is None:
            computed = await _db_attr("encode_passages_batch")([contents[i] for i in to_embed_idx])
        else:
            computed = [embeddings[i] for i in to_embed_idx]
        if len(computed) != len(to_embed_idx):
            raise RuntimeError("Embedding batch did not return one vector per requested product")
        return computed

    async def _commit_batch_rows(self, rows: list) -> None:
        async with self._postgres.pool.acquire() as conn:
            async with conn.transaction():
                await conn.executemany(_UPSERT_SQL, rows)

    async def upsert_products_batch(self, items: List[Tuple[str, str, str, Dict[str, Any]]], embeddings: Optional[list] = None):
        if not items:
            return {"ingested": 0, "skipped_unchanged": 0, "failed_product_ids": []}
        items = _validate_batch_items(items)
        if embeddings is not None and len(embeddings) != len(items):
            raise ValueError(f"embeddings length ({len(embeddings)}) does not match items length ({len(items)})")

        existing_rows = await self._validated_existing(items)
        compute_hash = _db_attr("compute_content_hash")
        contents = [content for _, _, content, _ in items]
        hashes = [compute_hash(content) for content in contents]
        to_embed_idx = _stale_batch_indices(items, existing_rows, hashes)
        if not to_embed_idx:
            log.info("pgvector batch upsert: all %d items unchanged", len(items))
            return {"ingested": 0, "skipped_unchanged": len(items), "failed_product_ids": []}

        computed = await self._resolve_batch_embeddings(to_embed_idx, contents, embeddings)
        await self._commit_batch_rows(_prepare_batch_rows(items, to_embed_idx, hashes, computed))
        skipped = len(items) - len(to_embed_idx)
        log.info("pgvector batch upsert ok: total=%d embedded=%d skipped=%d", len(items), len(to_embed_idx), skipped)
        return {"ingested": len(to_embed_idx), "skipped_unchanged": skipped, "failed_product_ids": []}

    async def delete_product(self, seller_id: str, product_id: str):
        await self._postgres.ensure_pool()
        if self._postgres.pool is None:
            return
        async with self._postgres.pool.acquire() as conn:
            await conn.execute("DELETE FROM product_embeddings WHERE seller_id = $1::uuid AND product_id = $2::uuid", seller_id, product_id)

    async def semantic_search(self, query: str, seller_id: str) -> List[str]:
        await self._postgres.ensure_pool()
        if self._postgres.pool is None:
            return []
        embedding = await _db_attr("encode_query")(query)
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
        """Perform Hybrid Search combining Vector Search and lexical/alias FTS+ILIKE with RRF."""
        await self._postgres.ensure_pool()
        if self._postgres.pool is None:
            return []
        plan = build_lexical_query_plan(catalog_keyword_query(query) or query)
        semantic_text = f"{query} {' '.join(plan.alias_terms)}".strip() if plan.alias_terms else query
        embedding = await _db_attr("encode_query")(semantic_text)
        async with self._postgres.pool.acquire() as conn:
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
                           ROW_NUMBER() OVER (
                               ORDER BY
                                   (SELECT COUNT(*) FROM unnest($6::text[]) AS pat WHERE name ILIKE pat) DESC,
                                   ts_rank_cd(fts, websearch_to_tsquery('simple', $7)) DESC
                           ) as rank
                    FROM products
                    WHERE seller_id = $1::uuid
                      AND (
                          (fts IS NOT NULL AND (
                              fts @@ websearch_to_tsquery('simple', $3)
                              OR fts @@ websearch_to_tsquery('simple', $7)
                          ))
                          OR name ILIKE ANY($6::text[])
                          OR description ILIKE ANY($6::text[])
                      )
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
                seller_id, embedding, query, top_k, VECTOR_SEARCH_MAX_DISTANCE, plan.patterns, plan.or_query,
            )
        return [r["product_id"] for r in rows]

    async def _load_seller_categories(self, seller_id: str) -> List[str]:
        try:
            return await self._postgres.get_seller_categories(seller_id, strict=True)
        except Exception as error:
            raise CatalogSearchUnavailable("Catalog category lookup unavailable") from error

    @staticmethod
    def _assemble_search_context(
        seller_id: str,
        criteria: ProductSearchCriteria,
        available_categories: List[str],
    ) -> Optional[_SearchExecutionContext]:
        query = str(criteria.query or "").strip()
        price_sorted = criteria.lowest_price or is_catalog_lowest_price_query(query)
        keywords = catalog_keyword_query(query, strip_price_intent=price_sorted)
        matched_categories = resolve_catalog_categories(available_categories, query, criteria.category)
        constraint = _resolve_category_constraint(available_categories, criteria, matched_categories)
        if constraint == [] and criteria.customer_query is not None:
            return None
        browsing = _is_browsing_request(criteria, query, price_sorted, keywords)
        effective_categories = _resolve_effective_categories(criteria, constraint, matched_categories, browsing)
        category_filters = [_escape_ilike(val) for val in effective_categories] or None
        exclude_uuid, exclude_name_pattern = _parse_exclude_filter(criteria.exclude_product_id)
        args = (seller_id, category_filters, exclude_uuid, exclude_name_pattern, criteria.max_price)
        return _SearchExecutionContext(
            seller_id=seller_id, query=query, limit=criteria.limit, args=args, browsing=browsing,
            price_sorted=price_sorted, keywords=keywords, constraint=constraint, matched_categories=matched_categories,
        )

    async def _build_search_context(self, criteria: ProductSearchCriteria) -> Optional[_SearchExecutionContext]:
        seller_id = _validate_uuid_str(criteria.seller_id)
        if seller_id is None:
            return None
        await self._postgres.ensure_pool()
        if self._postgres.pool is None:
            raise CatalogSearchUnavailable("Catalog database unavailable")
        available_categories = await self._load_seller_categories(seller_id)
        return self._assemble_search_context(seller_id, criteria, available_categories)

    async def _fetch_exact_or_browse(self, ctx: _SearchExecutionContext) -> Optional[List[Dict[str, Any]]]:
        async with self._postgres.pool.acquire() as conn:
            if not ctx.browsing:
                exact_args = ctx.args if ctx.constraint is not None else (ctx.seller_id, None, ctx.args[2], ctx.args[3], ctx.args[4])
                rows = await conn.fetch(
                    f"SELECT {_SEARCH_PROJECTION} FROM products p {_SEARCH_FILTERS} AND lower(btrim(p.name)) = lower(btrim($6::text)) {_SEARCH_ORDER} LIMIT $7",
                    *exact_args, ctx.query, ctx.limit,
                )
                return _format_search_results(rows, "exact_name") if rows else None
            rows = await conn.fetch(f"SELECT {_SEARCH_PROJECTION} FROM products p {_SEARCH_FILTERS} {_SEARCH_ORDER} LIMIT $6", *ctx.args, ctx.limit)
            return _format_search_results(rows, "browse")

    async def _fetch_semantic_results(
        self, ctx: _SearchExecutionContext, plan: LexicalQueryPlan
    ) -> Tuple[List[Dict[str, Any]], bool]:
        if ctx.price_sorted:
            return [], False
        semantic_text = f"{ctx.query} {' '.join(plan.alias_terms)}".strip() if plan.alias_terms else ctx.query
        try:
            embedding = await _db_attr("encode_query")(semantic_text)
        except Exception as error:
            log.warning("catalog_search_embedding_unavailable error_class=%s", type(error).__name__)
            return [], True
        async with self._postgres.pool.acquire() as conn:
            rows = await conn.fetch(
                f"SELECT {_SEARCH_PROJECTION}, (pe.embedding <=> $6) AS distance FROM products p "
                "INNER JOIN product_embeddings pe ON p.id = pe.product_id AND p.seller_id = pe.seller_id "
                f"{_SEARCH_FILTERS} AND (pe.embedding <=> $6) <= $7 ORDER BY distance ASC LIMIT $8",
                *ctx.args, embedding, VECTOR_SEARCH_MAX_DISTANCE, ctx.limit,
            )
        return (_format_search_results(rows, "semantic") if rows else []), False

    async def _query_keyword_sql(
        self, conn: Any, ctx: _SearchExecutionContext, ts_query: str, plan: LexicalQueryPlan
    ) -> list:
        order_clause = (
            _SEARCH_ORDER if ctx.price_sorted else
            "ORDER BY (SELECT COUNT(*) FROM unnest($8::text[]) AS pat WHERE p.name ILIKE pat) DESC, "
            "CASE WHEN p.fts IS NOT NULL AND p.fts @@ websearch_to_tsquery('simple', $6) "
            "THEN ts_rank_cd(p.fts, websearch_to_tsquery('simple', $6)) + 1.0 "
            "WHEN p.fts IS NOT NULL AND p.fts @@ websearch_to_tsquery('simple', $9) "
            "THEN ts_rank_cd(p.fts, websearch_to_tsquery('simple', $9)) ELSE 0.0 END DESC, "
            "(COALESCE(p.stock_quantity, 0) > 0) DESC, p.price ASC, p.name ASC"
        )
        return await conn.fetch(
            f"SELECT {_SEARCH_PROJECTION} FROM products p {_SEARCH_FILTERS} AND ("
            "(p.fts IS NOT NULL AND (p.fts @@ websearch_to_tsquery('simple', $6) "
            "OR p.fts @@ websearch_to_tsquery('simple', $9))) "
            "OR p.name ILIKE ANY($8::text[]) OR p.description ILIKE ANY($8::text[])) "
            + order_clause + " LIMIT $7",
            *ctx.args, ts_query, ctx.limit, plan.patterns, plan.or_query,
        )

    async def _fetch_lexical_candidates(self, ctx: _SearchExecutionContext) -> Tuple[list, LexicalQueryPlan]:
        plan = build_lexical_query_plan(ctx.keywords or ctx.query)
        async with self._postgres.pool.acquire() as conn:
            rows = await self._query_keyword_sql(conn, ctx, plan.primary_query, plan)
            for alt_query in plan.fallback_queries:
                if rows:
                    break
                rows = await self._query_keyword_sql(conn, ctx, alt_query, plan)
        return rows, plan

    async def _fetch_category_stage(self, ctx: _SearchExecutionContext) -> Optional[List[Dict[str, Any]]]:
        fallback_categories = ctx.constraint if ctx.constraint is not None else ctx.matched_categories
        if not fallback_categories:
            return None
        category_filters = [_escape_ilike(val) for val in fallback_categories]
        async with self._postgres.pool.acquire() as conn:
            rows = await conn.fetch(
                f"SELECT {_SEARCH_PROJECTION} FROM products p {_SEARCH_FILTERS} {_SEARCH_ORDER} LIMIT $6",
                ctx.seller_id, category_filters, ctx.args[2], ctx.args[3], ctx.args[4], ctx.limit,
            )
        return _format_search_results(rows, "category") if rows else None

    async def _execute_search_stages(self, ctx: _SearchExecutionContext) -> List[Dict[str, Any]]:
        direct = await self._fetch_exact_or_browse(ctx)
        if direct is not None:
            return direct
        keyword_rows, plan = await self._fetch_lexical_candidates(ctx)
        semantic_results, embedding_failed = await self._fetch_semantic_results(ctx, plan)
        merged = merge_keyword_and_semantic(keyword_rows, semantic_results, plan, ctx.limit)
        if merged:
            return merged
        category_rows = await self._fetch_category_stage(ctx)
        if category_rows is not None:
            return category_rows
        if embedding_failed:
            raise CatalogSearchUnavailable("Semantic search unavailable and no relational match")
        return []

    async def search_store_products(self, *args, **kwargs) -> List[Dict[str, Any]]:
        """Current relational facts, with exact, semantic, lexical and category search."""
        criteria = _coerce_dataclass(args, kwargs, ProductSearchCriteria)
        ctx = await self._build_search_context(criteria)
        if ctx is None:
            return []
        try:
            products = await self._execute_search_stages(ctx)
            attach_media = getattr(self._postgres, "attach_product_media", None)
            if inspect.iscoroutinefunction(attach_media):
                await attach_media(criteria.seller_id, products)
            return products
        except CatalogSearchUnavailable:
            raise
        except Exception as error:
            log.error("catalog_search_database_failed error_class=%s", type(error).__name__)
            raise CatalogSearchUnavailable("Catalog lookup unavailable") from error
