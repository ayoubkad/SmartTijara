"""Isolated production-function regressions; no app startup, secrets or services.

The functions are compiled unchanged from their source AST. Their dependencies
are synthetic mocks, so these tests also run with pytest --noconftest.
"""
import ast
import asyncio
import logging
import math
from pathlib import Path
import re
from types import SimpleNamespace as NS
from typing import Any, Dict, List, Optional
from unittest.mock import AsyncMock, MagicMock
import uuid

import pytest


ROOT = Path(__file__).resolve().parent
SELLER = "22222222-2222-4222-8222-222222222222"
FOREIGN = "44444444-4444-4444-8444-444444444444"
PRODUCT = "11111111-1111-4111-8111-111111111111"
UNKNOWN = "33333333-3333-4333-8333-333333333333"
ITEM = {"id": PRODUCT, "name": "Balance Cuisine Digitale 5kg", "price": 130, "stock": 10}


@pytest.fixture
def production():
    namespace = dict(asyncio=asyncio, math=math, re=re, uuid=uuid, Any=Any,
                     Dict=Dict, List=List, Optional=Optional,
                     log=logging.getLogger("product_grounding_test"),
                     sanitize_log_value=lambda _: "REDACTED")
    nodes = []
    selections = {
        "main.py": {"normalize_arabic_item_name", "resolve_and_anchor_order_items"},
        "checkout_context.py": {"canonical_uuid"},
        "catalog_retrieval.py": {"CatalogSearchUnavailable"},
    }
    for filename, names in selections.items():
        tree = ast.parse((ROOT / "app" / filename).read_text())
        for node in tree.body:
            if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef)) and node.name in names:
                # This pure import is already provided by its production AST.
                if isinstance(node, ast.AsyncFunctionDef):
                    node.body = [statement for statement in node.body
                                 if not isinstance(statement, ast.ImportFrom)]
                nodes.append(node)
            elif (isinstance(node, ast.Assign)
                  and any(isinstance(target, ast.Name) and target.id == "_ARABIC_INDIC_DIGITS"
                          for target in node.targets)):
                nodes.append(node)
    db_tree = ast.parse((ROOT / "app" / "db.py").read_text())
    db = next(node for node in db_tree.body if isinstance(node, ast.ClassDef) and node.name == "PostgresDB")
    db.body = [node for node in db.body if isinstance(node, ast.AsyncFunctionDef)
               and node.name in {"get_products_by_ids", "get_seller_products"}]
    nodes.append(db)
    exec(compile(ast.Module(body=nodes, type_ignores=[]), "production_grounding_functions", "exec"), namespace)
    return namespace


def catalog(production, *, products=None, seller=SELLER):
    products = [dict(ITEM)] if products is None else products

    async def lookup(ids, owner, **kwargs):
        return [row for row in products if row["id"] in ids and owner == seller]

    async def page(*, seller_id, limit, offset, **kwargs):
        return products[offset:offset + limit] if seller_id == seller else []

    database = NS(get_products_by_ids=AsyncMock(side_effect=lookup),
                  get_seller_products=AsyncMock(side_effect=page))
    production["postgres_db"] = database
    return database


@pytest.mark.asyncio
@pytest.mark.parametrize("raw_id", [PRODUCT, " " + PRODUCT + " ", "\n\t" + PRODUCT.upper() + "\t\n"])
async def test_uuid_normalization_is_identical_for_lookup_and_match(production, raw_id):
    database = catalog(production)
    source = {"product_id": raw_id, "product_name": "ميزان المطبخ", "quantity": 2, "agreed_unit_price": 125}
    result = await production["resolve_and_anchor_order_items"](SELLER, [source])
    assert result["outcome"] == "SUCCESS"
    assert result["items"][0]["productId"] == PRODUCT
    assert result["items"][0]["quantity"] == 2 and result["items"][0]["agreedUnitPrice"] == "125.00"
    database.get_products_by_ids.assert_awaited_once_with([PRODUCT], SELLER, strict=True)
    database.get_seller_products.assert_not_awaited()
    assert source["product_id"] == raw_id  # The model's candidate is not mutated.


@pytest.mark.asyncio
@pytest.mark.parametrize("raw_id", [UNKNOWN, " " + UNKNOWN + " "])
async def test_unknown_uuid_never_falls_back_to_known_name(production, raw_id):
    database = catalog(production)
    result = await production["resolve_and_anchor_order_items"](SELLER,
        [{"product_id": raw_id, "product_name": ITEM["name"], "quantity": 1}])
    assert result["outcome"] == "PRODUCT_NOT_FOUND"
    database.get_seller_products.assert_not_awaited()


@pytest.mark.asyncio
@pytest.mark.parametrize("raw_id", ["not-a-uuid", " ", "11111111-1111-4111-8111-11111111111Z", True, False, 0])
async def test_nonempty_invalid_id_is_not_replaced_by_name(production, raw_id):
    database = catalog(production)
    result = await production["resolve_and_anchor_order_items"](SELLER,
        [{"product_id": raw_id, "product_name": ITEM["name"], "quantity": 1}])
    assert result["outcome"] == "INVALID_PRODUCT"
    database.get_products_by_ids.assert_not_awaited()
    database.get_seller_products.assert_not_awaited()


@pytest.mark.asyncio
async def test_uuid_of_another_seller_is_rejected(production):
    database = catalog(production)
    result = await production["resolve_and_anchor_order_items"](FOREIGN,
        [{"product_id": PRODUCT, "product_name": ITEM["name"], "quantity": 1}])
    assert result["outcome"] == "PRODUCT_NOT_FOUND"
    database.get_products_by_ids.assert_awaited_once_with([PRODUCT], FOREIGN, strict=True)
    database.get_seller_products.assert_not_awaited()


@pytest.mark.asyncio
@pytest.mark.parametrize("alias", ["product_id", "productId"])
async def test_uuid_aliases_deduplicate_one_lookup_without_combining_cart_rows(production, alias):
    database = catalog(production)
    result = await production["resolve_and_anchor_order_items"](SELLER,
        [{alias: " " + PRODUCT + " ", "quantity": 1}, {alias: PRODUCT, "quantity": 3}])
    assert result["outcome"] == "SUCCESS"
    assert [row["quantity"] for row in result["items"]] == [1, 3]
    database.get_products_by_ids.assert_awaited_once_with([PRODUCT], SELLER, strict=True)


@pytest.mark.asyncio
@pytest.mark.parametrize("name", [ITEM["name"], "Balance Cuisine", "ميزان المطبخ"])
async def test_name_only_resolution_does_not_invent_translations(production, name):
    catalog(production)
    result = await production["resolve_and_anchor_order_items"](SELLER,
        [{"product_name": name, "quantity": 1}])
    assert result["outcome"] == ("PRODUCT_NOT_FOUND" if name == "ميزان المطبخ" else "SUCCESS")


@pytest.mark.asyncio
async def test_multiple_catalog_matches_ask_for_clarification(production):
    catalog(production, products=[dict(ITEM), dict(ITEM, id=UNKNOWN)])
    result = await production["resolve_and_anchor_order_items"](SELLER,
        [{"product_name": ITEM["name"], "quantity": 1}])
    assert result["outcome"] == "AMBIGUOUS_PRODUCT"


@pytest.mark.asyncio
@pytest.mark.parametrize("lookup", ["get_products_by_ids", "get_seller_products"])
async def test_typed_database_failure_is_technical_not_missing_product(production, lookup):
    database = catalog(production)
    getattr(database, lookup).side_effect = production["CatalogSearchUnavailable"]("synthetic outage")
    item = {"quantity": 1, "product_id": PRODUCT} if lookup == "get_products_by_ids" else {
        "quantity": 1, "product_name": ITEM["name"]}
    result = await production["resolve_and_anchor_order_items"](SELLER, [item])
    assert result == {"outcome": "CATALOG_UNAVAILABLE"}


@pytest.mark.asyncio
async def test_later_catalog_page_failure_cannot_authorize_partial_result(production):
    database = catalog(production)
    first_page = [dict(ITEM, id=str(uuid.UUID(int=index + 1))) for index in range(200)]
    database.get_seller_products.side_effect = [first_page, production["CatalogSearchUnavailable"]("synthetic outage")]
    result = await production["resolve_and_anchor_order_items"](SELLER,
        [{"product_name": ITEM["name"], "quantity": 1}])
    assert result == {"outcome": "CATALOG_UNAVAILABLE"}


@pytest.mark.asyncio
async def test_genuine_empty_catalog_remains_business_not_found(production):
    catalog(production, products=[])
    result = await production["resolve_and_anchor_order_items"](SELLER,
        [{"product_name": ITEM["name"], "quantity": 1}])
    assert result["outcome"] == "PRODUCT_NOT_FOUND"


def database_stub(production, *, available=True, failure=None):
    database = production["PostgresDB"]()
    database._ensure_pool = AsyncMock()
    database.attach_product_media = AsyncMock()
    connection = NS(fetch=AsyncMock(return_value=[dict(ITEM)], side_effect=failure))
    lease = MagicMock()
    lease.__aenter__ = AsyncMock(return_value=connection)
    lease.__aexit__ = AsyncMock(return_value=None)
    database.pool = NS(acquire=MagicMock(return_value=lease)) if available else None
    return database, connection


@pytest.mark.asyncio
@pytest.mark.parametrize("method", ["get_products_by_ids", "get_seller_products"])
@pytest.mark.parametrize("failure", ["pool", "query"])
async def test_strict_lookup_reports_pool_and_query_failures_without_sql_details(production, method, failure, caplog):
    private_sql = "SYNTHETIC_PRIVATE_SQL_DETAIL"
    database, _ = database_stub(production, available=failure != "pool",
                               failure=RuntimeError(private_sql) if failure == "query" else None)
    args = ([PRODUCT], SELLER) if method == "get_products_by_ids" else (SELLER,)
    with caplog.at_level(logging.ERROR), pytest.raises(production["CatalogSearchUnavailable"]) as error:
        await getattr(database, method)(*args, strict=True)
    assert private_sql not in str(error.value) and private_sql not in caplog.text


@pytest.mark.asyncio
@pytest.mark.parametrize("method", ["get_products_by_ids", "get_seller_products"])
@pytest.mark.parametrize("failure", ["pool", "query"])
async def test_default_lookup_contract_remains_compatible(production, method, failure):
    database, _ = database_stub(production, available=failure != "pool",
                               failure=RuntimeError("synthetic outage") if failure == "query" else None)
    args = ([PRODUCT], SELLER) if method == "get_products_by_ids" else (SELLER,)
    assert await getattr(database, method)(*args) == []


@pytest.mark.asyncio
@pytest.mark.parametrize("method", ["get_products_by_ids", "get_seller_products"])
async def test_strict_lookup_preserves_seller_sql_filter_and_success(production, method):
    database, connection = database_stub(production)
    args = ([PRODUCT], SELLER) if method == "get_products_by_ids" else (SELLER,)
    assert await getattr(database, method)(*args, strict=True) == [ITEM]
    sql, *params = connection.fetch.call_args.args
    assert ("AND seller_id = $2::uuid" if method == "get_products_by_ids"
            else "WHERE seller_id = $1::uuid") in sql
    assert SELLER in params


@pytest.mark.asyncio
@pytest.mark.parametrize("quantity", [0, True, 100])
async def test_invalid_quantity_is_rejected_before_any_lookup(production, quantity):
    database = catalog(production)
    assert (await production["resolve_and_anchor_order_items"](SELLER,
        [{"product_id": PRODUCT, "quantity": quantity}]))["outcome"] == "INVALID_QUANTITY"
    database.get_products_by_ids.assert_not_awaited()
    database.get_seller_products.assert_not_awaited()
