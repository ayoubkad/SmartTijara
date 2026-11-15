"""Product catalog ingestion validation, vector upsert handlers, and FastAPI router."""
from __future__ import annotations

import logging
import re
import sys
from typing import Any, Awaitable, Callable, Iterable, List, Optional
import uuid

from fastapi import APIRouter, Depends, HTTPException
from pydantic import BaseModel, Field, field_validator

from app.db import CatalogIdentityError, redis_store, vector_db
from app.internal_security import require_internal_service_secret

log = logging.getLogger("app.main")

_SELLER_UUID_PATTERN = re.compile(r"^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")


def _sanitize(value: Any) -> str:
    return str(value).replace("\r", " ").replace("\n", " ")


def _collab(name: str, default: Any) -> Any:
    main_mod = sys.modules.get("app.main")
    return getattr(main_mod, name, default) if main_mod is not None else default


class IngestRequest(BaseModel):
    seller_id: str
    product_id: str
    content: str = Field(..., min_length=1, max_length=8000)
    metadata: Optional[dict] = {}

    @field_validator("product_id", mode="before")
    @classmethod
    def clean_product_id(cls, v: Any) -> str:
        cleaned = str(v).strip().lower()
        try:
            return str(uuid.UUID(cleaned))
        except Exception:
            raise ValueError(f"Invalid product UUID: {v}")

    @field_validator("seller_id", mode="before")
    @classmethod
    def clean_seller_id(cls, v: Any) -> str:
        cleaned = str(v).strip().lower()
        if not _SELLER_UUID_PATTERN.match(cleaned):
            raise ValueError(f"Invalid seller UUID: {v}")
        return cleaned


class BatchIngestItem(IngestRequest):
    """Single item in a bulk ingestion payload."""


class BatchIngestRequest(BaseModel):
    items: List[BatchIngestItem] = Field(..., min_length=1, max_length=500)


class BatchIngestResponse(BaseModel):
    ingested: int
    skipped_unchanged: int
    failed_product_ids: List[str] = []


def build_batch_upsert_items(req: BatchIngestRequest) -> list[tuple[str, str, str, dict[str, Any]]]:
    return [
        (item.seller_id, item.product_id, item.content, item.metadata or {})
        for item in req.items
    ]


async def clear_seller_search_caches(redis_client: Any, seller_ids: Iterable[str]) -> None:
    for seller_id in set(seller_ids):
        await redis_client.clear_search_cache(seller_id)


async def execute_ingestion_action(
    size: int,
    error_label: str,
    error_detail: str,
    operation: Callable[[], Awaitable[Any]],
) -> Any:
    try:
        return await operation()
    except CatalogIdentityError:
        log.warning("catalog_ingestion_rejected stage=identity size=%d", size)
        raise HTTPException(status_code=422, detail="Invalid catalogue identity.")
    except Exception as exc:
        log.exception("%s: %s", error_label, _sanitize(exc))
        raise HTTPException(status_code=500, detail=error_detail)


router = APIRouter(dependencies=[Depends(require_internal_service_secret)])


@router.post("/ingest")
async def ingest_product(req: IngestRequest):
    log.info("Ingesting product %s for seller %s", _sanitize(req.product_id), _sanitize(req.seller_id))
    vdb = _collab("vector_db", vector_db)
    rstore = _collab("redis_store", redis_store)

    async def _run() -> dict[str, str]:
        await vdb.upsert_product(
            seller_id=req.seller_id,
            product_id=req.product_id,
            content=req.content,
            metadata=req.metadata or {},
        )
        await clear_seller_search_caches(rstore, [req.seller_id])
        return {"status": "success", "message": f"Product {req.product_id} ingested."}

    return await execute_ingestion_action(
        1,
        "Ingestion Error",
        "An error occurred while ingesting the product.",
        _run,
    )


@router.post("/ingest/batch", response_model=BatchIngestResponse)
async def ingest_batch(req: BatchIngestRequest):
    """Bulk ingest endpoint backing CSV imports and reconciliation retries.

    Embeddings are computed in a single batched ST.encode() call (10-30x faster
    than N serial calls) and the upsert runs in one Postgres transaction.
    """
    items = build_batch_upsert_items(req)
    log.info("batch_ingest received count=%d", len(items))
    vdb = _collab("vector_db", vector_db)
    rstore = _collab("redis_store", redis_store)

    async def _run() -> BatchIngestResponse:
        outcome = await vdb.upsert_products_batch(items)
        await clear_seller_search_caches(rstore, (item.seller_id for item in req.items))
        return BatchIngestResponse(**outcome)

    return await execute_ingestion_action(
        len(items),
        "Batch Ingestion Error",
        "An error occurred during batch ingestion.",
        _run,
    )


@router.delete("/ingest/{seller_id}/{product_id}")
async def delete_product(seller_id: str, product_id: str):
    log.info("Deleting product %s for seller %s", _sanitize(product_id), _sanitize(seller_id))
    vdb = _collab("vector_db", vector_db)
    try:
        await vdb.delete_product(seller_id=seller_id, product_id=product_id)
        return {"status": "success", "message": f"Product {product_id} deleted."}
    except Exception as exc:
        log.exception("Deletion Error: %s", _sanitize(exc))
        raise HTTPException(status_code=500, detail="An error occurred while deleting the product.")
