"""Controlled relational search regression tests, without a real SQL engine.

The connection double applies the fixture's seller/category/budget/exclusion
rules. Real SQL and embedding relevance must also be verified in the isolated
PostgreSQL harness; these tests make the orchestration failure reproducible.
"""
from types import SimpleNamespace as NS
from unittest.mock import AsyncMock, MagicMock, patch
import uuid

import pytest

from app.db import PgVectorStore

SELLER = "9be99887-3986-47b5-b5d2-6a6b7da0a6a1"
OTHER = "f8bcaaab-a3a0-4302-8009-25369d3a617c"


def product(index, name, category="Mode Femme", stock=4, price=120, seller=SELLER):
    return {"id": str(uuid.UUID(int=index + 100)), "name": name, "title": name,
            "category": category, "stock": stock, "price": price, "description": "Données catalogue actuelles",
            "cover_image_url": "", "seller_id": seller}


class CatalogConnection:
    def __init__(self, rows, vector_ids=()):
        self.rows, self.vector_ids, self.calls = rows, vector_ids, []

    async def fetch(self, sql, *args):
        self.calls.append((sql, args))
        rows = [row for row in self.rows if row["seller_id"] == args[0]]
        vector = "INNER JOIN product_embeddings" in sql
        old_vector = vector and isinstance(args[1], list) and args[1] and isinstance(args[1][0], float)
        if old_vector:
            category, excluded, excluded_name, budget = args[2:6]
            query, limit = None, args[7]
        elif vector:
            category, excluded, excluded_name, budget = args[1:5]
            query, limit = None, args[7]
        elif "lower(btrim(p.name))" in sql:
            category, excluded, excluded_name, budget = args[1:5]
            query, limit = args[5:7]
            rows = [row for row in rows if row["name"].strip().lower() == query.strip().lower()]
        else:
            category, excluded, excluded_name, budget = args[1:5]
            query = args[5] if "websearch_to_tsquery" in sql else None
            limit = args[6] if query is not None else args[5]
        if category:
            patterns = category if isinstance(category, list) else [category]
            rows = [row for row in rows if any(
                pattern.strip('%').lower() in row["category"].lower() if '%' in pattern
                else pattern.lower() == row["category"].lower()
                for pattern in patterns)]
        if excluded:
            rows = [row for row in rows if row["id"] != str(excluded)]
        if excluded_name:
            rows = [row for row in rows if excluded_name.strip('%').lower() not in row["name"].lower()]
        if budget is not None:
            rows = [row for row in rows if row["price"] <= budget]
        if vector:
            rows = [row for row in rows if row["id"] in self.vector_ids]
        elif query and "websearch_to_tsquery" in sql:
            tokens = query.lower().split()
            rows = [row for row in rows if all(token in (row['name'] + ' ' + row['description'] + ' ' + row['category']).lower() for token in tokens)]
        if not vector:
            rows = sorted(rows, key=lambda row: (row["stock"] <= 0, row["price"], row["name"]))
        return [dict(row) for row in rows[:limit]]


def store_for(rows, vector_ids=()):
    conn = CatalogConnection(rows, vector_ids)
    pg = NS(pool=MagicMock(), ensure_pool=AsyncMock(),
            get_seller_categories=AsyncMock(return_value=sorted({row["category"] for row in rows if row["seller_id"] == SELLER})))
    pg.pool.acquire.return_value.__aenter__ = AsyncMock(return_value=conn)
    pg.pool.acquire.return_value.__aexit__ = AsyncMock(return_value=None)
    return PgVectorStore(pg), conn


@pytest.mark.asyncio
async def test_every_exact_name_in_large_catalog_beats_semantic_neighbors():
    rows = [product(index, f"Produit contrôlé {index:03d}") for index in range(105)]
    rows += [product(999, "Secret produit autre vendeur", seller=OTHER)]
    store, _ = store_for(rows, [rows[0]["id"]])
    with patch("app.db.encode_query", AsyncMock(return_value=[0.1] * 768)):
        for expected in rows[:105]:
            found = await store.search_store_products(SELLER, expected["name"], limit=1)
            assert found and found[0]["id"] == expected["id"]
            assert found[0]["seller_id"] == SELLER


@pytest.mark.asyncio
async def test_zero_semantic_and_foreign_language_keywords_fall_back_to_existing_category():
    blouse = product(1, "Blouse Élégance", price=250)
    store, _ = store_for([blouse, product(2, "Secret autre vendeur", seller=OTHER)])
    with patch("app.db.encode_query", AsyncMock(return_value=[0.1] * 768)):
        found = await store.search_store_products(SELLER, "أزياء نسائية عصرية", category="Mode Femme")
    assert [row["id"] for row in found] == [blouse["id"]]


@pytest.mark.asyncio
async def test_database_failure_is_not_reported_as_no_inventory():
    store, conn = store_for([])
    conn.fetch = AsyncMock(side_effect=RuntimeError("controlled database unavailable"))
    with patch("app.db.encode_query", AsyncMock(return_value=[0.1] * 768)):
        with pytest.raises(RuntimeError):
            await store.search_store_products(SELLER, "SSD")


@pytest.mark.asyncio
async def test_embedding_failure_preserves_exact_current_database_lookup():
    current = product(1, "Samsung SSD 1TB Updated", "Informatique", price=900, stock=3)
    store, _ = store_for([current])
    with patch("app.db.encode_query", AsyncMock(side_effect=RuntimeError("controlled encoder unavailable"))):
        found = await store.search_store_products(SELLER, current["name"])
    assert found[0]["price"] == 900
    assert found[0]["stock"] == 3
    assert found[0]["name"] == current["name"]


@pytest.mark.asyncio
async def test_exact_name_is_not_hidden_by_category_inferred_from_its_words():
    hub = product(1, "Google Home Hub", "Électronique")
    table = product(2, "Table basse", "Maison")
    store, _ = store_for([hub, table])
    with patch("app.db.encode_query", AsyncMock(return_value=[0.1] * 768)):
        found = await store.search_store_products(SELLER, hub["name"])
    assert [row["id"] for row in found] == [hub["id"]]


@pytest.mark.asyncio
@pytest.mark.parametrize("query", [
    "Montre-moi les vêtements femme.",
    "ما هي الملابس النسائية المتوفرة؟",
    "شنو عندكم ف حوايج العيالات؟",
    "chno 3ndkom f l7wayj dyal l3yalat",
    "bghit cadeau moderne l khatibti budget 500 MAD",
])
async def test_multilingual_category_fallback_uses_real_affordable_seller_inventory(query):
    blouse = product(1, "Blouse Élégance", price=250)
    store, _ = store_for([blouse, product(2, "Robe premium", price=1200),
                          product(3, "Secret autre vendeur", seller=OTHER)])
    with patch("app.db.encode_query", AsyncMock(return_value=[0.1] * 768)):
        found = await store.search_store_products(SELLER, query, max_price=500)
    assert [row["id"] for row in found] == [blouse["id"]]


@pytest.mark.asyncio
async def test_gaming_request_can_find_existing_ssd_without_inventing_missing_components():
    ssd = product(1, "Samsung SSD 1TB", "Informatique", price=850)
    store, _ = store_for([ssd, product(2, "Lampe", "Maison")])
    with patch("app.db.encode_query", AsyncMock(return_value=[0.1] * 768)):
        found = await store.search_store_products(SELLER, "بغيت نقاد configuration PC gaming واش عندكم les pièces؟")
    assert [row["id"] for row in found] == [ssd["id"]]
    assert found[0]["matched_by"] == "category"


@pytest.mark.asyncio
@pytest.mark.parametrize("query", ["ach katbi3o", "Axe ttbi3o", "غير عطيني داكشي لي عندك نختار", "وريني شنو عندك"])
async def test_explicit_browse_returns_real_stock_first_without_semantic_dependency(query):
    available = product(1, "Blouse", stock=4, price=250)
    unavailable = product(2, "Robe", stock=0, price=50)
    store, _ = store_for([available, unavailable, product(3, "Secret", seller=OTHER)])
    with patch("app.db.encode_query", AsyncMock(side_effect=AssertionError("Browse should not need an encoder"))):
        found = await store.search_store_products(SELLER, query)
    assert [row["id"] for row in found] == [available["id"], unavailable["id"]]
    assert found[1]["stock"] == 0


@pytest.mark.asyncio
async def test_category_fallback_keeps_exclusion_budget_and_seller_filters():
    excluded = product(1, "Blouse", price=250)
    substitute = product(2, "Robe", price=300)
    store, _ = store_for([excluded, substitute, product(3, "Premium", price=900), product(4, "Secret", seller=OTHER)])
    with patch("app.db.encode_query", AsyncMock(return_value=[0.1] * 768)):
        found = await store.search_store_products(SELLER, "أزياء نسائية عصرية", category="Mode Femme",
                                                 exclude_product_id=excluded["id"], max_price=500)
    assert [row["id"] for row in found] == [substitute["id"]]


@pytest.mark.asyncio
async def test_explicit_canonical_category_does_not_include_similarly_named_category():
    home = product(1, "Lampe", "Maison")
    garden = product(2, "Pelle", "Maison de jardin")
    store, _ = store_for([home, garden])
    with patch("app.db.encode_query", AsyncMock(return_value=[0.1] * 768)):
        found = await store.search_store_products(SELLER, "عرض المنتجات", category="Maison")
    assert [row["id"] for row in found] == [home["id"]]


@pytest.mark.asyncio
async def test_cheapest_category_request_is_not_decided_by_semantic_neighbor_rank():
    cheap = product(1, "Blouse", price=150)
    premium = product(2, "Robe", price=1200)
    unavailable = product(3, "Jupe", stock=0, price=50)
    store, _ = store_for([cheap, premium, unavailable], [premium["id"]])
    with patch("app.db.encode_query", AsyncMock(return_value=[0.1] * 768)):
        found = await store.search_store_products(SELLER, "شنو أرخص حاجة ف Mode Femme؟", limit=1)
    assert [row["id"] for row in found] == [cheap["id"]]


@pytest.mark.asyncio
async def test_missing_database_pool_is_a_technical_error():
    from app.catalog_retrieval import CatalogSearchUnavailable
    store, _ = store_for([])
    store._postgres.pool = None
    with pytest.raises(CatalogSearchUnavailable):
        await store.search_store_products(SELLER, "SSD")


@pytest.mark.asyncio
async def test_encoder_failure_without_a_relational_match_is_a_technical_error():
    from app.catalog_retrieval import CatalogSearchUnavailable
    store, _ = store_for([])
    with patch("app.db.encode_query", AsyncMock(side_effect=RuntimeError("controlled encoder unavailable"))):
        with pytest.raises(CatalogSearchUnavailable):
            await store.search_store_products(SELLER, "Controlled nonexistent product")


@pytest.mark.asyncio
async def test_semantic_hits_are_hydrated_from_current_live_product_and_deleted_ids_disappear():
    current = product(1, "Samsung SSD 1TB Updated", "Informatique", stock=0, price=900)
    deleted = product(2, "Removed SSD", "Informatique")
    foreign = product(3, "Secret SSD", "Informatique", seller=OTHER)
    store, _ = store_for([current, foreign], [current["id"], deleted["id"], foreign["id"]])
    with patch("app.db.encode_query", AsyncMock(return_value=[0.1] * 768)):
        found = await store.search_store_products(SELLER, "SSD avant mise à jour")
    assert [row["id"] for row in found] == [current["id"]]
    assert found[0]["name"] == "Samsung SSD 1TB Updated"
    assert found[0]["price"] == 900
    assert found[0]["stock"] == 0


@pytest.mark.asyncio
async def test_cheapest_specific_product_does_not_select_an_unrelated_cheaper_category_item():
    mouse = product(1, "Souris USB", "Informatique", price=30)
    ssd = product(2, "Samsung SSD 1TB", "Informatique", price=850)
    premium = product(3, "Samsung SSD 2TB", "Informatique", price=1200)
    store, _ = store_for([mouse, ssd, premium], [premium["id"]])
    with patch("app.db.encode_query", AsyncMock(side_effect=AssertionError("Price sorting uses current SQL facts"))):
        found = await store.search_store_products(SELLER, "SSD", category="Informatique", lowest_price=True, limit=1)
    assert [row["id"] for row in found] == [ssd["id"]]


@pytest.mark.asyncio
async def test_price_browse_keeps_zero_stock_when_that_is_the_only_catalog_product():
    unavailable = product(1, "Robe", stock=0, price=50)
    store, _ = store_for([unavailable])
    with patch("app.db.encode_query", AsyncMock(side_effect=AssertionError("Price browse does not need an encoder"))):
        found = await store.search_store_products(SELLER, "شنو أرخص حاجة؟")
    assert [row["id"] for row in found] == [unavailable["id"]]
    assert found[0]["stock"] == 0
