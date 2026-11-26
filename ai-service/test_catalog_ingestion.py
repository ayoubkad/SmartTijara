"""Real PostgreSQL contract tests; only the expensive embedding calculation is stubbed.

Run against the lifecycle-managed isolated audit database, never the saved catalogue.
"""
import uuid
from unittest.mock import AsyncMock, patch

import pytest

from app.db import postgres_db


@pytest.fixture
async def catalogue(client):
    await postgres_db.ensure_pool()
    if postgres_db.pool is None:
        pytest.skip("isolated PostgreSQL is required")
    sellers = [uuid.uuid4(), uuid.uuid4()]
    products = [uuid.uuid4(), uuid.uuid4()]
    async with postgres_db.pool.acquire() as conn:
        for seller in sellers:
            await conn.execute("""
                INSERT INTO sellers(id,name,email,password,plan,created_at,updated_at)
                VALUES($1,'Ingestion contract test',$2,'synthetic-hash','FREE',now(),now())
            """, seller, f"contract-{seller}@example.test")
        for index, product in enumerate(products):
            await conn.execute("""
                INSERT INTO products(id,seller_id,name,description,price,category,
                  stock_quantity,created_at,updated_at,ai_ingestion_status,ai_ingestion_updated_at)
                VALUES($1,$2,$3,'Description',25.50,'Informatique',2,now(),now(),'SUCCESS',now())
            """, product, sellers[0], f"Contract product {index}")
    items = [{"seller_id":str(sellers[0]),"product_id":str(product),
              "content":f"Contract product {index} | Informatique | Description",
              "metadata":{"price":"25.50","stock":2,"category":"Informatique"}}
             for index, product in enumerate(products)]
    try:
        with patch("app.db.encode_passage", AsyncMock(return_value=[0.01] * 768)), \
             patch("app.db.encode_passages_batch", AsyncMock(side_effect=lambda texts: [[0.01] * 768 for _ in texts])):
            yield client, sellers, products, items
    finally:
        async with postgres_db.pool.acquire() as conn:
            await conn.execute("DELETE FROM products WHERE id=ANY($1::uuid[])", products)
            await conn.execute("DELETE FROM sellers WHERE id=ANY($1::uuid[])", sellers)


async def test_single_unchanged_content_cannot_acknowledge_another_seller(catalogue):
    client,sellers,products,items=catalogue
    assert (await client.post("/ingest",json=items[0])).status_code==200
    wrong={**items[0],"seller_id":str(sellers[1])}
    response=await client.post("/ingest",json=wrong)
    assert response.status_code==422
    async with postgres_db.pool.acquire() as conn:
        rows=await conn.fetch("SELECT seller_id FROM product_embeddings WHERE product_id=$1",products[0])
    assert len(rows)==1 and rows[0]["seller_id"]==sellers[0]


async def test_batch_unchanged_content_cannot_acknowledge_another_seller(catalogue):
    client,sellers,products,items=catalogue
    assert (await client.post("/ingest/batch",json={"items":items})).status_code==200
    wrong={**items[0],"seller_id":str(sellers[1])}
    response=await client.post("/ingest/batch",json={"items":[wrong]})
    assert response.status_code==422
    async with postgres_db.pool.acquire() as conn:
        assert await conn.fetchval("SELECT count(*) FROM product_embeddings WHERE seller_id=$1",sellers[1])==0


async def test_batch_acknowledgment_distinguishes_new_vectors_and_unchanged(catalogue):
    client,_,_,items=catalogue
    response=await client.post("/ingest/batch",json={"items":items})
    assert response.status_code==200
    assert response.json()=={"ingested":2,"skipped_unchanged":0,"failed_product_ids":[]}
    repeated=await client.post("/ingest/batch",json={"items":items})
    assert repeated.status_code==200
    assert repeated.json()=={"ingested":0,"skipped_unchanged":2,"failed_product_ids":[]}


async def test_batch_mixed_changed_and_unchanged_reports_actual_counts(catalogue):
    client,_,products,items=catalogue
    assert (await client.post("/ingest/batch",json={"items":items})).status_code==200
    async with postgres_db.pool.acquire() as conn:
        await conn.execute("UPDATE products SET name='Updated contract product' WHERE id=$1",products[0])
    changed={**items[0],"content":"Updated contract product | Informatique | Description"}
    response=await client.post("/ingest/batch",json={"items":[changed,items[1]]})
    assert response.status_code==200
    assert response.json()=={"ingested":1,"skipped_unchanged":1,"failed_product_ids":[]}
    async with postgres_db.pool.acquire() as conn:
        assert await conn.fetchval("SELECT content FROM product_embeddings WHERE product_id=$1",products[0])==changed["content"]
        assert await conn.fetchval("SELECT count(*) FROM product_embeddings WHERE product_id=ANY($1::uuid[])",products)==2


async def test_missing_product_is_a_non_retryable_validation_error(catalogue):
    client,_,_,items=catalogue
    missing={**items[0],"product_id":str(uuid.uuid4())}
    assert (await client.post("/ingest",json=missing)).status_code==422
    assert (await client.post("/ingest/batch",json={"items":[missing]})).status_code==422


async def test_duplicate_identity_in_batch_is_rejected_before_writes(catalogue):
    client,_,products,items=catalogue
    response=await client.post("/ingest/batch",json={"items":[items[0],items[0]]})
    assert response.status_code==422
    async with postgres_db.pool.acquire() as conn:
        assert await conn.fetchval("SELECT count(*) FROM product_embeddings WHERE product_id=ANY($1::uuid[])",products)==0


async def test_batch_identity_failure_is_atomic(catalogue):
    client,sellers,products,items=catalogue
    wrong={**items[1],"seller_id":str(sellers[1])}
    response=await client.post("/ingest/batch",json={"items":[items[0],wrong]})
    assert response.status_code==422
    async with postgres_db.pool.acquire() as conn:
        assert await conn.fetchval("SELECT count(*) FROM product_embeddings WHERE product_id=ANY($1::uuid[])",products)==0


async def test_real_vectors_are_written_before_success_response(catalogue):
    client,sellers,products,items=catalogue
    response=await client.post("/ingest/batch",json={"items":items})
    assert response.status_code==200
    async with postgres_db.pool.acquire() as conn:
        rows=await conn.fetch("""SELECT product_id,seller_id,vector_dims(embedding) AS dimensions
            FROM product_embeddings WHERE product_id=ANY($1::uuid[])""",products)
    assert {r["product_id"] for r in rows}==set(products)
    assert all(r["seller_id"]==sellers[0] and r["dimensions"]==768 for r in rows)
