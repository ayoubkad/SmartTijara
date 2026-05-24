"""Backfill product_embeddings from the existing products table.

Use after deploying V7 migration but BEFORE flipping VECTOR_BACKEND_MODE to a
mode that reads from pgvector. Idempotent: re-running only embeds rows whose
content_hash differs (or is missing).

Run from inside the ai-service container:
    docker compose exec fastapi python -m scripts.backfill_embeddings

Tunables (env):
    BACKFILL_PAGE_SIZE   Postgres SELECT page (default 500)
    EMBED_BATCH_SIZE     ST encoder batch (default 32; from db.py)
"""
from __future__ import annotations

import asyncio
import logging
import os
import sys
import time
from typing import Any, List

# Allow running as `python scripts/backfill_embeddings.py` from the project root.
sys.path.insert(0, os.path.abspath(os.path.join(os.path.dirname(__file__), "..")))

from app.db import (  # noqa: E402
    PgVectorStore,
    postgres_db,
)

logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s %(levelname)s %(name)s %(message)s",
)
log = logging.getLogger("backfill")

PAGE_SIZE = int(os.getenv("BACKFILL_PAGE_SIZE", "500"))


def _build_content(name: str, category: str, description: str) -> str:
    """Mirrors the format used by ProductAiIngestionListener in Spring Boot."""
    parts = [(name or "").strip(), (category or "").strip(), (description or "").strip()]
    return " | ".join(p for p in parts if p)


async def _fetch_page(after_id: Any, limit: int) -> List[Any]:
    await postgres_db.ensure_pool()
    if postgres_db.pool is None:
        raise RuntimeError("Postgres pool unavailable")
    async with postgres_db.pool.acquire() as conn:
        if after_id is None:
            rows = await conn.fetch(
                """
                SELECT id, seller_id, name, category, description
                FROM products
                ORDER BY id
                LIMIT $1
                """,
                limit,
            )
        else:
            rows = await conn.fetch(
                """
                SELECT id, seller_id, name, category, description
                FROM products
                WHERE id > $1
                ORDER BY id
                LIMIT $2
                """,
                after_id,
                limit,
            )
    return list(rows)


async def main() -> int:
    pg_store = PgVectorStore(postgres_db)
    after_id = None
    total_seen = 0
    total_written = 0
    started = time.monotonic()

    while True:
        rows = await _fetch_page(after_id, PAGE_SIZE)
        if not rows:
            break

        items = [
            (
                str(r["seller_id"]),
                str(r["id"]),
                _build_content(r["name"], r["category"], r["description"]),
                {},
            )
            for r in rows
        ]
        before = await _count_embeddings()
        await pg_store.upsert_products_batch(items)
        after = await _count_embeddings()

        total_seen += len(rows)
        total_written += max(0, after - before)
        after_id = rows[-1]["id"]

        log.info(
            "backfill page seen=%d total_seen=%d written_so_far=%d last_id=%s",
            len(rows), total_seen, total_written, after_id,
        )

    elapsed = time.monotonic() - started
    log.info(
        "backfill complete total_products=%d new_or_updated_embeddings=%d elapsed=%.1fs",
        total_seen, total_written, elapsed,
    )
    await postgres_db.close()
    return 0


async def _count_embeddings() -> int:
    if postgres_db.pool is None:
        return 0
    async with postgres_db.pool.acquire() as conn:
        count = await conn.fetchval("SELECT COUNT(*) FROM product_embeddings")
    return int(count or 0)


if __name__ == "__main__":
    raise SystemExit(asyncio.run(main()))
