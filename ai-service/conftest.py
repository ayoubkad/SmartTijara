"""Shared pytest fixtures for ai-service tests.

The application owns its asyncpg pool, but tests must not let that pool escape
the event loop of the current pytest test.  pytest-asyncio >= 0.23 can run async
fixtures and tests in different loop scopes, so every DB connection/pool created
here is function-scoped and is closed before the next test starts.
"""
from __future__ import annotations

import asyncio
import os
from datetime import datetime, timezone
from typing import AsyncGenerator

import asyncpg
import httpx
import pytest
from httpx import ASGITransport

import sys
from unittest.mock import MagicMock
import numpy as np

class MockSentenceTransformer:
    def __init__(self, *args, **kwargs):
        pass
    def encode(self, text, *args, **kwargs):
        if isinstance(text, list):
            return np.random.randn(len(text), 768)
        return np.random.randn(768)

mock_st_module = MagicMock()
mock_st_module.SentenceTransformer = MockSentenceTransformer
sys.modules['sentence_transformers'] = mock_st_module

os.environ["GEMINI_API_KEY"] = "dummy-key"
os.environ.setdefault("SMARTTIJARA_DASHBOARD_AUTH_REQUIRED", "false")
os.environ.setdefault("SMARTTIJARA_INTERNAL_API_SECRET", "pytest-internal-secret-at-least-32-chars-ok")

from app.main import app
from app.db import postgres_db

SELLER_ID = "a75fb482-5acc-4c21-9086-e093666814d1"

os.environ.setdefault("PG_POOL_MIN", "1")
os.environ.setdefault("PG_POOL_MAX", "5")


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


async def _close_app_postgres_pool() -> None:
    """Close and forget the app pool so the next test creates it on its own loop."""
    pool = postgres_db.pool
    if pool is not None:
        try:
            await pool.close()
        except Exception:
            pass
    postgres_db.pool = None
    postgres_db._lock = asyncio.Lock()


@pytest.fixture(autouse=True)
async def isolate_app_postgres_pool() -> AsyncGenerator[None, None]:
    """Ensure app-level asyncpg resources never leak across pytest tests."""
    await _close_app_postgres_pool()
    try:
        yield
    finally:
        await _close_app_postgres_pool()


@pytest.fixture(autouse=True)
async def seed_database(request: pytest.FixtureRequest) -> None:
    """Seed rows with a short-lived connection local to the current test."""
    try:
        conn = await asyncpg.connect(dsn=_pg_dsn())
    except Exception:
        # If DB connection fails, bypass seeding
        return

    try:
        await _seed_seller(conn, SELLER_ID)

        products = getattr(request.module, "products", None)
        if products:
            for p in products:
                await _seed_product(conn, p["seller_id"], p["product_id"])
    finally:
        try:
            await conn.close()
        except Exception:
            pass


@pytest.fixture
async def client(
    seed_database: None, isolate_app_postgres_pool: None,
) -> AsyncGenerator[httpx.AsyncClient, None]:
    """Function-scoped client with a fresh app-owned asyncpg pool per test."""
    try:
        await postgres_db._ensure_pool()
    except Exception:
        pass

    internal_header = os.getenv("SMARTTIJARA_INTERNAL_API_HEADER", "X-SmartTijara-Internal-Secret")
    internal_secret = os.environ["SMARTTIJARA_INTERNAL_API_SECRET"]
    async with httpx.AsyncClient(
        transport=ASGITransport(app=app),
        base_url="http://test",
        headers={internal_header: internal_secret},
    ) as ac:
        yield ac
