"""Current catalog context from real, lifecycle-managed synthetic PostgreSQL.

No embeddings, model generation, messaging provider or saved catalog are used.
"""
import json
import os
import uuid
from decimal import Decimal
from unittest.mock import AsyncMock, patch

import pytest

from app.db import get_seller_catalog_context, postgres_db


@pytest.fixture
async def sql_catalog_context():
    if os.getenv("SMARTTIJARA_ISOLATED_POSTGRES_TESTS") != "true":
        pytest.skip("Only the disposable PostgreSQL harness may run this contract")
    await postgres_db.ensure_pool()
    assert postgres_db.pool is not None, "Disposable PostgreSQL is required"
    sellers = [uuid.uuid4(), uuid.uuid4()]
    async with postgres_db.pool.acquire() as conn:
        for seller in sellers:
            await conn.execute("""
                INSERT INTO sellers(id,name,email,password,plan,created_at,updated_at)
                VALUES($1,'Synthetic context store',$2,'synthetic-hash','FREE',now(),now())
                """, seller, f"synthetic-context-{seller}@example.test")

    async def add(seller, name="p00", category="C", price=Decimal("1.00"), stock=1, description=""):
        product = uuid.uuid4()
        async with postgres_db.pool.acquire() as conn:
            await conn.execute("""
                INSERT INTO products(id,seller_id,name,description,price,category,stock_quantity,created_at,updated_at)
                VALUES($1,$2,$3,$4,$5,$6,$7,now(),now())
                """, product, seller, name, description, price, category, stock)
        return product

    try:
        with patch("app.db.encode_query", AsyncMock(side_effect=AssertionError("No embedding in catalog context"))), \
             patch("app.db.encode_passage", AsyncMock(side_effect=AssertionError("No embedding in catalog context"))):
            yield sellers, add
    finally:
        async with postgres_db.pool.acquire() as conn:
            await conn.execute("DELETE FROM products WHERE seller_id=ANY($1::uuid[])", sellers)
            await conn.execute("DELETE FROM sellers WHERE id=ANY($1::uuid[])", sellers)


@pytest.mark.asyncio
async def test_real_catalog_sql_isolates_sellers_products_categories_and_sort_order(sql_catalog_context):
    sellers, add = sql_catalog_context
    first = await add(sellers[0], name="Synthetic Alpha", category="A_category", price=Decimal("120.50"), stock=0)
    second = await add(sellers[0], name="Synthetic Beta", category="Z_category", price=Decimal("90.00"), stock=2)
    foreign = await add(sellers[1], name="Synthetic Foreign", category="FOREIGN_category", price=Decimal("999.00"), stock=5)
    catalog_a, categories_a, rows_a = await get_seller_catalog_context(str(sellers[0]))
    catalog_b, categories_b, rows_b = await get_seller_catalog_context(str(sellers[1]))
    compact_a, compact_b = json.loads(catalog_a), json.loads(catalog_b)
    assert [row["id"] for row in rows_a] == [str(first), str(second)]
    assert [row["id"] for row in compact_a] == [str(first), str(second)]
    assert categories_a == "A_category, Z_category"
    assert rows_a[0]["price"] == Decimal("120.50") and rows_a[0]["stock"] == 0
    assert compact_a[0]["price"] == "120.50 MAD" and compact_a[0]["stock"] == 0
    assert categories_b == "FOREIGN_category"
    assert [row["id"] for row in rows_b] == [str(foreign)]
    assert [row["id"] for row in compact_b] == [str(foreign)]
    assert "Synthetic Foreign" not in catalog_a and "FOREIGN_category" not in categories_a
    assert "Synthetic Alpha" not in catalog_b and "A_category" not in categories_b


@pytest.mark.asyncio
async def test_real_catalog_reads_current_price_and_stock_again_on_next_load(sql_catalog_context):
    sellers, add = sql_catalog_context
    product = await add(sellers[0], name="Synthetic Nike Air Max 270", price=Decimal("100.00"), stock=5)
    before, _, before_rows = await get_seller_catalog_context(str(sellers[0]))
    async with postgres_db.pool.acquire() as conn:
        await conn.execute("UPDATE products SET price=150.00,stock_quantity=0,updated_at=now() WHERE id=$1", product)
    after, _, after_rows = await get_seller_catalog_context(str(sellers[0]))
    assert json.loads(before)[0]["price"] == "100.00 MAD" and json.loads(before)[0]["stock"] == 5
    assert json.loads(after)[0]["price"] == "150.00 MAD" and json.loads(after)[0]["stock"] == 0
    assert before_rows[0]["price"] == Decimal("100.00") and before_rows[0]["stock"] == 5
    assert after_rows[0]["price"] == Decimal("150.00") and after_rows[0]["stock"] == 0
    assert before != after


@pytest.mark.asyncio
async def test_real_catalog_threshold_switches_at_thirty_six_products(sql_catalog_context):
    sellers, add = sql_catalog_context
    for index in range(35):
        await add(sellers[0], name=f"p{index:02d}")
    catalog_35, categories_35, rows_35 = await get_seller_catalog_context(str(sellers[0]))
    assert catalog_35 is not None and len(catalog_35) <= 8000
    assert len(json.loads(catalog_35)) == 35 and len(rows_35) == 35
    await add(sellers[0], name="p35")
    catalog_36, categories_36, rows_36 = await get_seller_catalog_context(str(sellers[0]))
    assert catalog_36 is None and len(rows_36) == 36
    assert categories_35 == categories_36 == "C"


@pytest.mark.asyncio
@pytest.mark.parametrize("character", ["x", "ك"], ids=["latin", "arabic_utf8"])
async def test_real_catalog_budget_is_eight_thousand_characters_not_tokens_or_bytes(sql_catalog_context, character):
    sellers, add = sql_catalog_context
    product = await add(sellers[0])
    initial, _, _ = await get_seller_catalog_context(str(sellers[0]))
    description = character * (8000 - len(initial))
    async with postgres_db.pool.acquire() as conn:
        await conn.execute("UPDATE products SET description=$2 WHERE id=$1", product, description)
    at_limit, _, rows_at_limit = await get_seller_catalog_context(str(sellers[0]))
    assert at_limit is not None and len(at_limit) == 8000
    assert rows_at_limit[0]["description"] == description
    if character == "ك":
        assert len(at_limit.encode("utf-8")) > 8000
    async with postgres_db.pool.acquire() as conn:
        await conn.execute("UPDATE products SET description=$2 WHERE id=$1", product, description + character)
    over_limit, categories, rows_over_limit = await get_seller_catalog_context(str(sellers[0]))
    assert over_limit is None and categories == "C"
    assert len(rows_over_limit) == 1 and rows_over_limit[0]["description"] == description + character
