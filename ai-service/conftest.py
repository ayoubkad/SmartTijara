"""Shared pytest fixtures for ai-service tests.

All fixtures are async (pytest-asyncio) so that seeding, the FastAPI lifespan,
and the test itself share a single event loop.  This avoids the asyncpg
InterfaceError "cannot perform operation: another operation is in progress"
that occurs when ``asyncio.run()`` creates a fresh loop whose connections are
later driven by a different loop inside TestClient / httpx.
"""
from __future__ import annotations

import os
from datetime import datetime, timezone
from typing import AsyncGenerator

import asyncpg
import httpx
import pytest
from httpx import ASGITransport

from app.main import app
from app.db import postgres_db

SELLER_ID = "a75fb482-5acc-4c21-9086-e093666814d1"


def _pg_dsn() -> str:
    return (
        f"postgres://{os.getenv('POSTGRES_USER', 'testuser')}:"
        f"{os.getenv('POSTGRES_PASSWORD', 'testpassword')}@"
        f"{os.getenv('POSTGRES_HOST', 'localhost')}:"
        f"{os.getenv('POSTGRES_PORT', '5432')}/"
        f"{os.getenv('POSTGRES_DB', 'testdb')}"
    )


async def _seed_seller(conn: asyncpg.Connection, seller_id: str) -> None:
    now = datetime.now(timezone.utc)
    await conn.execute(
        """
        INSERT INTO sellers (id, name, email, password, created_at, updated_at, plan)
        VALUES ($1::uuid, $2, $3, $4, $5, $5, 'FREE')
        ON CONFLICT (id) DO NOTHING
        """,
        seller_id, "test-seller", f"seller-{seller_id}@example.com",
        "test-password-hash", now,
    )


async def _seed_product(conn: asyncpg.Connection, seller_id: str, product_id: str) -> None:
    now = datetime.now(timezone.utc)
    await conn.execute(
        """
        INSERT INTO products (id, seller_id, name, description, price,
                              category, stock_quantity, created_at, updated_at)
        VALUES ($1::uuid, $2::uuid, $3, $4, $5, $6, $7, $8, $8)
        ON CONFLICT (id) DO NOTHING
        """,
        product_id, seller_id, f"test-product-{product_id[:8]}",
        "seeded by ai-service conftest for FK satisfaction",
        100, "test", 10, now,
    )


@pytest.fixture(scope="session")
async def _seed_pool() -> AsyncGenerator[asyncpg.Pool, None]:
    """Session-scoped pool used *only* for seeding rows before tests."""
    pool = await asyncpg.create_pool(
        dsn=_pg_dsn(),
        min_size=1,
        max_size=int(os.getenv("PG_POOL_MAX", "5")),
    )
    try:
        yield pool
    finally:
        await pool.close()


@pytest.fixture(scope="session", autouse=True)
async def seed_seller(_seed_pool: asyncpg.Pool) -> None:
    """Ensure the shared seller exists before any test runs."""
    async with _seed_pool.acquire() as conn:
        await _seed_seller(conn, SELLER_ID)


@pytest.fixture(autouse=True)
async def seed_products_for_ingestion(
    request: pytest.FixtureRequest, _seed_pool: asyncpg.Pool,
) -> None:
    """Seed product rows for tests that declare a module-level ``products`` list."""
    products = getattr(request.module, "products", None)
    if not products:
        return
    async with _seed_pool.acquire() as conn:
        for p in products:
            await _seed_product(conn, p["seller_id"], p["product_id"])


@pytest.fixture(scope="session")
async def client() -> AsyncGenerator[httpx.AsyncClient, None]:
    """Session-scoped httpx client whose lifetime matches the FastAPI lifespan."""
    async with httpx.AsyncClient(
        transport=ASGITransport(app=app), base_url="http://test"
    ) as ac:
        # Ensure the app's own postgres pool is ready before any test runs.
        await postgres_db._ensure_pool()
        yield ac
