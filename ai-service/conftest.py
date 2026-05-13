"""Shared pytest fixtures for ai-service tests.

The ingestion endpoint writes into ``product_embeddings`` which has a foreign
key referencing ``products(id)``. The test database is initialised with schema
only (no seed data), so we insert the minimal product + seller rows required
for the FK to succeed before every test run.
"""
from __future__ import annotations

import asyncio
import os
from datetime import datetime, timezone

import asyncpg
import pytest

# These IDs must match the constants used in ``test_ai.py``.
SELLER_ID = "a75fb482-5acc-4c21-9086-e093666814d1"


def _pg_dsn() -> str:
    return (
        f"postgres://{os.getenv('POSTGRES_USER', 'testuser')}:"
        f"{os.getenv('POSTGRES_PASSWORD', 'testpassword')}@"
        f"{os.getenv('POSTGRES_HOST', 'localhost')}:"
        f"{os.getenv('POSTGRES_PORT', '5432')}/"
        f"{os.getenv('POSTGRES_DB', 'testdb')}"
    )


async def _seed(pool: asyncpg.Pool, seller_id: str) -> None:
    async with pool.acquire() as conn:
        now = datetime.now(timezone.utc)
        # Seller row (idempotent upsert on primary key).
        await conn.execute(
            """
            INSERT INTO sellers (id, name, email, password, created_at, updated_at, plan)
            VALUES ($1::uuid, $2, $3, $4, $5, $5, 'FREE')
            ON CONFLICT (id) DO NOTHING
            """,
            seller_id,
            "test-seller",
            f"seller-{seller_id}@example.com",
            "test-password-hash",
            now,
        )


async def _seed_product(pool: asyncpg.Pool, seller_id: str, product_id: str) -> None:
    async with pool.acquire() as conn:
        now = datetime.now(timezone.utc)
        await conn.execute(
            """
            INSERT INTO products (id, seller_id, name, description, price,
                                  category, stock_quantity, created_at, updated_at)
            VALUES ($1::uuid, $2::uuid, $3, $4, $5, $6, $7, $8, $8)
            ON CONFLICT (id) DO NOTHING
            """,
            product_id,
            seller_id,
            f"test-product-{product_id[:8]}",
            "seeded by ai-service conftest for FK satisfaction",
            100,
            "test",
            10,
            now,
        )


@pytest.fixture(scope="session", autouse=True)
def seed_seller() -> None:
    """Ensure the shared seller exists before any ingestion test runs."""
    async def _run() -> None:
        pool = await asyncpg.create_pool(
            dsn=_pg_dsn(),
            min_size=1,
            max_size=int(os.getenv("PG_POOL_MAX", "5")),
        )
        try:
            await _seed(pool, SELLER_ID)
        finally:
            await pool.close()

    asyncio.run(_run())


@pytest.fixture(autouse=True)
def seed_products_for_ingestion(request: pytest.FixtureRequest) -> None:
    """For ingestion-style tests, seed matching product rows extracted from the
    ``products`` list declared in the test module. Skips tests that don't need
    DB seeding (no ``products`` attribute defined)."""
    products = getattr(request.module, "products", None)
    if not products:
        return

    async def _run() -> None:
        pool = await asyncpg.create_pool(
            dsn=_pg_dsn(),
            min_size=1,
            max_size=int(os.getenv("PG_POOL_MAX", "5")),
        )
        try:
            for p in products:
                await _seed_product(pool, p["seller_id"], p["product_id"])
        finally:
            await pool.close()

    asyncio.run(_run())
