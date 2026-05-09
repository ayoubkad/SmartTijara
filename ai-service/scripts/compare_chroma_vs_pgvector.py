"""Offline parity check between ChromaDB and pgvector for the same query set.

Picks N random sellers and a sample query per seller, runs semantic_search on
both backends, and reports overlap statistics. Use this after backfill but
before flipping reads to pgvector.

Sample run:
    docker compose exec fastapi python -m scripts.compare_chroma_vs_pgvector \
        --sellers 50 --query "حذاء رياضي"
"""
from __future__ import annotations

import argparse
import asyncio
import logging
import os
import random
import sys
from collections import Counter

sys.path.insert(0, os.path.abspath(os.path.join(os.path.dirname(__file__), "..")))

from app.db import ChromaDB, PgVectorStore, postgres_db  # noqa: E402

logging.basicConfig(level=logging.INFO, format="%(message)s")
log = logging.getLogger("compare")


async def _sample_sellers(limit: int):
    await postgres_db._ensure_pool()
    if postgres_db.pool is None:
        raise RuntimeError("Postgres pool unavailable")
    async with postgres_db.pool.acquire() as conn:
        rows = await conn.fetch(
            """
            SELECT seller_id::text AS sid, COUNT(*) AS n
            FROM product_embeddings
            GROUP BY seller_id
            HAVING COUNT(*) >= 1
            ORDER BY random()
            LIMIT $1
            """,
            limit,
        )
    return [r["sid"] for r in rows]


def _jaccard(a, b) -> float:
    sa, sb = set(a), set(b)
    if not sa and not sb:
        return 1.0
    return len(sa & sb) / max(1, len(sa | sb))


async def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--sellers", type=int, default=20)
    parser.add_argument("--query", type=str, default="منتج")
    parser.add_argument("--queries-file", type=str, default=None,
                        help="Optional file of newline-separated queries to randomise.")
    args = parser.parse_args()

    queries = [args.query]
    if args.queries_file:
        with open(args.queries_file, "r", encoding="utf-8") as fh:
            queries = [line.strip() for line in fh if line.strip()] or queries

    chroma = ChromaDB()
    pg = PgVectorStore(postgres_db)

    sellers = await _sample_sellers(args.sellers)
    if not sellers:
        log.error("No sellers found in product_embeddings — run backfill first.")
        return 2

    overlaps = []
    diff_counter = Counter()
    only_chroma_count = 0
    only_pg_count = 0
    full_match = 0

    for sid in sellers:
        q = random.choice(queries)
        try:
            chroma_ids = await chroma.semantic_search(q, sid)
        except Exception as e:
            log.warning("chroma search failed for seller=%s: %s", sid, e)
            chroma_ids = []
        try:
            pg_ids = await pg.semantic_search(q, sid)
        except Exception as e:
            log.warning("pg search failed for seller=%s: %s", sid, e)
            pg_ids = []

        j = _jaccard(chroma_ids, pg_ids)
        overlaps.append(j)
        if j == 1.0:
            full_match += 1
        else:
            diff_counter[(tuple(chroma_ids), tuple(pg_ids))] += 1
        only_chroma_count += len(set(chroma_ids) - set(pg_ids))
        only_pg_count += len(set(pg_ids) - set(chroma_ids))
        log.info("seller=%s q=%r jaccard=%.2f chroma=%s pg=%s",
                 sid, q, j, chroma_ids, pg_ids)

    avg = sum(overlaps) / len(overlaps) if overlaps else 0.0
    log.info("---")
    log.info("samples=%d", len(overlaps))
    log.info("avg_jaccard=%.3f", avg)
    log.info("exact_match=%d / %d", full_match, len(overlaps))
    log.info("ids_only_in_chroma=%d  ids_only_in_pg=%d", only_chroma_count, only_pg_count)
    log.info("Top divergent pairs:")
    for (c, p), n in diff_counter.most_common(5):
        log.info("  x%d  chroma=%s  pg=%s", n, list(c), list(p))

    await postgres_db.close()
    return 0 if avg >= 0.85 else 1


if __name__ == "__main__":
    raise SystemExit(asyncio.run(main()))
