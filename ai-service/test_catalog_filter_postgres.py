"""Opt-in SQL regressions against a disposable pgvector PostgreSQL database.

Set CATALOG_FILTER_POSTGRES_TEST=1, CATALOG_FILTER_TEST_DB to a database named
catalog_filter_test_*, and CATALOG_FILTER_TEST_SOCKET to its Unix socket directory.
The dedicated connection owns temporary tables; no application database pool or
provider is used. Fixed 768-dimensional vectors test SQL selection, not E5 quality.
"""
from contextlib import asynccontextmanager
from decimal import Decimal
import os
from types import SimpleNamespace
import uuid
from unittest.mock import AsyncMock, patch

import asyncpg
from pgvector.asyncpg import register_vector
import pytest

from app.catalog_retrieval import CatalogSearchUnavailable
from app.db import PgVectorStore, PostgresDB


pytestmark = [
    pytest.mark.asyncio,
    pytest.mark.skipif(os.getenv("CATALOG_FILTER_POSTGRES_TEST") != "1",
                       reason="opt-in disposable PostgreSQL test"),
]
SELLER = "949cfc20-4d4e-447c-9ae7-c08293269f0b"
OTHER = "e4ea159b-9414-4631-8f42-f17dd97e08c2"
QUERY_VECTOR = [1.0, 0.0] + [0.0] * 766
DISTANT_VECTOR = [0.0, 1.0] + [0.0] * 766
NEAR_VECTOR = [0.8, 0.6] + [0.0] * 766


@pytest.fixture(autouse=True)
def seed_database():
    """Override the general conftest fixture: never connect to the app database."""


class SingleConnectionPool:
    def __init__(self, connection):
        self.connection = connection

    @asynccontextmanager
    async def acquire(self):
        yield self.connection


@pytest.fixture
async def catalog():
    database = os.getenv("CATALOG_FILTER_TEST_DB", "")
    socket_dir = os.getenv("CATALOG_FILTER_TEST_SOCKET", "")
    if not database.startswith("catalog_filter_test_") or not os.path.isabs(socket_dir):
        pytest.fail("Use a named disposable catalog_filter_test_* DB over an absolute Unix socket directory")
    connection = await asyncpg.connect(
        host=socket_dir, database=database,
        user=os.getenv("CATALOG_FILTER_TEST_USER", "postgres"), timeout=3,
    )
    try:
        assert await connection.fetchval("SELECT current_database()") == database
        await connection.execute("CREATE EXTENSION IF NOT EXISTS vector")
        await register_vector(connection)
        await connection.execute("""
            CREATE TEMP TABLE products (
                id uuid PRIMARY KEY, seller_id uuid NOT NULL,
                name text NOT NULL, description text NOT NULL,
                price numeric(19,2) NOT NULL, category text NOT NULL,
                stock_quantity integer NOT NULL, cover_image_url text,
                fts tsvector GENERATED ALWAYS AS (
                    to_tsvector('simple', name || ' ' || description || ' ' || category)
                ) STORED,
                UNIQUE (id, seller_id)
            );
            CREATE TEMP TABLE product_embeddings (
                product_id uuid NOT NULL, seller_id uuid NOT NULL,
                embedding vector(768) NOT NULL,
                UNIQUE (seller_id, product_id),
                FOREIGN KEY (product_id, seller_id) REFERENCES products(id, seller_id) ON DELETE CASCADE
            );
        """)
        postgres = PostgresDB()
        postgres.pool = SingleConnectionPool(connection)
        with patch("app.db.encode_query", AsyncMock(return_value=QUERY_VECTOR)) as encoder:
            yield SimpleNamespace(connection=connection, store=PgVectorStore(postgres), encoder=encoder)
    finally:
        await connection.close()


async def add_product(catalog, name, category, *, seller=SELLER, price="125.50", stock=4,
                      vector=None, description="Recorded catalog description"):
    product_id = str(uuid.uuid4())
    await catalog.connection.execute("""
        INSERT INTO products(id, seller_id, name, description, price, category, stock_quantity)
        VALUES($1::uuid, $2::uuid, $3, $4, $5, $6, $7)
    """, product_id, seller, name, description, Decimal(price), category, stock)
    if vector is not None:
        await catalog.connection.execute("""
            INSERT INTO product_embeddings(product_id, seller_id, embedding)
            VALUES($1::uuid, $2::uuid, $3)
        """, product_id, seller, vector)
    return product_id


FAMILIES = [
    (["Electronics", "Électronique", "إلكترونيات"], "Électronique"),
    (["Phones", "Téléphones", "هواتف"], "والهواتف"),
    (["Computers", "Informatique", "حاسوب"], "COMPUTERS"),
    (["Beauty", "Cosmétique", "تجميل"], "cosmetique"),
    (["Home", "Maison", "منزل"], "بالمنزل"),
    (["Sport", "Sports", "رياضة"], "Sports"),
    (["Gifts", "Cadeaux", "هدايا"], "cadeaux"),
    (["Women", "Mode Femme", "نسائية"], "l3yalat"),
]


@pytest.mark.parametrize("labels,hint", FAMILIES)
@pytest.mark.parametrize("reverse", [False, True])
async def test_category_equivalence_reaches_real_sql_for_all_existing_labels(catalog, labels, hint, reverse):
    expected = set()
    for index, category in enumerate(reversed(labels) if reverse else labels):
        expected.add(await add_product(catalog, f"Fixture product {index}", category))
    await add_product(catalog, "Other department", "Unrelated")
    await add_product(catalog, "Other seller", labels[0], seller=OTHER)
    found = await catalog.store.search_store_products(SELLER, "catalog", category=hint, browse=True)
    assert {row["id"] for row in found} == expected
    assert all(row["matched_by"] == "browse" for row in found)
    catalog.encoder.assert_not_awaited()


@pytest.mark.parametrize("hint", [None, "Electronics", "Électronique", "Unknown aisle", "Maison"])
async def test_exact_identity_outweighs_inferred_hint_without_cross_seller_leak(catalog, hint):
    target = await add_product(catalog, "Samsung Galaxy S26", "Electronics", price="10000", stock=10)
    await add_product(catalog, "Câble", "Électronique")
    await add_product(catalog, "Lampe", "Maison")
    await add_product(catalog, "Samsung Galaxy S26", "Electronics", seller=OTHER)
    found = await catalog.store.search_store_products(
        SELLER, "Samsung Galaxy S26", category=hint,
        customer_query="wach 3andkom Samsung Galaxy S26",
    )
    assert [row["id"] for row in found] == [target]
    assert (found[0]["name"], found[0]["price"], found[0]["stock"]) == (
        "Samsung Galaxy S26", Decimal("10000.00"), 10,
    )
    catalog.encoder.assert_not_awaited()


async def test_customer_sport_restriction_survives_rewritten_query_and_hint(catalog):
    await add_product(catalog, "Samsung Galaxy S26", "Electronics", vector=QUERY_VECTOR)
    sport = await add_product(catalog, "Ballon", "Sport", vector=DISTANT_VECTOR)
    found = await catalog.store.search_store_products(
        SELLER, "Samsung Galaxy S26", category="Electronics",
        customer_query="وريني غير المنتجات ديال Sport",
    )
    assert [row["id"] for row in found] == [sport]


async def test_absent_explicit_category_never_falls_back_to_full_catalog(catalog):
    await add_product(catalog, "Lampe", "Maison", vector=QUERY_VECTOR)
    assert await catalog.store.search_store_products(
        SELLER, "catalog", category="Sport", browse=True,
        customer_query="show only Sport products",
    ) == []


@pytest.mark.parametrize("hint", ["Unknown aisle", "Maison"])
async def test_general_browse_ignores_model_category_guess(catalog, hint):
    expected = {await add_product(catalog, "Lampe", "Maison"),
                await add_product(catalog, "Ballon", "Sport")}
    found = await catalog.store.search_store_products(
        SELLER, "catalog", category=hint, browse=True,
        customer_query="show me what you have",
    )
    assert {row["id"] for row in found} == expected


async def test_lexical_model_identity_beats_closer_semantic_neighbor_at_limit_one(catalog):
    target = await add_product(catalog, "Samsung Galaxy S26", "Electronics", vector=DISTANT_VECTOR)
    await add_product(catalog, "Samsung Galaxy S25", "Electronics", vector=QUERY_VECTOR)
    found = await catalog.store.search_store_products(SELLER, "Samsung S26", limit=1)
    assert [row["id"] for row in found] == [target]
    assert found[0]["matched_by"] == "keyword"


async def test_single_word_brand_preserves_semantic_ranking(catalog):
    target = await add_product(catalog, "Samsung Galaxy S26", "Electronics", price="10000", vector=QUERY_VECTOR)
    await add_product(catalog, "Samsung SSD", "Computers", price="100", vector=NEAR_VECTOR)
    found = await catalog.store.search_store_products(SELLER, "Samsung", limit=1)
    assert [row["id"] for row in found] == [target]
    assert found[0]["matched_by"] == "semantic"


async def test_fixed_vector_semantic_query_uses_equivalent_category_sql_join(catalog):
    target = await add_product(catalog, "Portable Orion", "Computers", vector=QUERY_VECTOR)
    await add_product(catalog, "Bureau Atlas", "Informatique", vector=NEAR_VECTOR)
    await add_product(catalog, "Bureau autre vendeur", "Informatique", seller=OTHER, vector=QUERY_VECTOR)
    found = await catalog.store.search_store_products(
        SELLER, "je cherche un ordinateur", category="Informatique", limit=1,
    )
    assert [row["id"] for row in found] == [target]
    assert found[0]["matched_by"] == "semantic"
    catalog.encoder.assert_awaited_once_with("je cherche un ordinateur")


@pytest.mark.parametrize("mode", ["exact", "semantic", "browse"])
async def test_seller_budget_and_exclusion_constraints_survive_hint_repair(catalog, mode):
    target = await add_product(catalog, "Portable Orion", "Computers", price="100", vector=QUERY_VECTOR)
    await add_product(catalog, "Portable Orion", "Computers", seller=OTHER, price="1", vector=QUERY_VECTOR)
    await add_product(catalog, "Budget distraction", "Informatique", price="500", vector=DISTANT_VECTOR)
    query = {"exact": "Portable Orion", "semantic": "portable compact", "browse": "catalog"}[mode]
    kwargs = {"category": "Unknown aisle", "customer_query": "I want Portable Orion",
              "browse": mode == "browse"}
    found = await catalog.store.search_store_products(SELLER, query, max_price=100, **kwargs)
    assert [row["id"] for row in found] == [target]
    assert await catalog.store.search_store_products(SELLER, query, max_price=99, **kwargs) == []
    assert await catalog.store.search_store_products(
        SELLER, query, max_price=100, exclude_product_id=target, **kwargs,
    ) == []


async def test_current_relational_price_stock_and_delete_override_stale_vectors(catalog):
    target = await add_product(catalog, "Inventory fixture", "Electronics", vector=QUERY_VECTOR)
    await catalog.connection.execute(
        "UPDATE products SET price=79.25, stock_quantity=0 WHERE id=$1::uuid", target,
    )
    found = await catalog.store.search_store_products(SELLER, "unrelated semantic wording", limit=1)
    assert [row["id"] for row in found] == [target]
    assert (found[0]["price"], found[0]["stock"]) == (Decimal("79.25"), 0)
    await catalog.connection.execute("DELETE FROM products WHERE id=$1::uuid", target)
    assert await catalog.connection.fetchval("SELECT count(*) FROM product_embeddings") == 0
    assert await catalog.store.search_store_products(SELLER, "unrelated semantic wording") == []


async def test_database_failure_is_technical_failure_not_empty_inventory(catalog):
    await catalog.connection.execute("DROP TABLE product_embeddings, products")
    with pytest.raises(CatalogSearchUnavailable):
        await catalog.store.search_store_products(SELLER, "Fixture")
