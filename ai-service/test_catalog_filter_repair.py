"""Seller-grounded category and identity regressions with isolated SQL/model IO."""
from unittest.mock import AsyncMock, patch

import pytest

from app.catalog_retrieval import CatalogSearchUnavailable, resolve_catalog_categories
from test_catalog_search import OTHER, SELLER, product, store_for
from test_catalog_retrieval import controlled_turn, provider_response


FAMILIES = [
    (["Electronics", "Électronique", "إلكترونيات"], "electronique"),
    (["Phones", "Téléphones", "هواتف"], "والهواتف"),
    (["Computers", "Informatique", "حاسوب"], "COMPUTERS"),
    (["Beauty", "Cosmétique", "تجميل"], "cosmetique"),
    (["Home", "Maison", "منزل"], "بالمنزل"),
    (["Sport", "Sports", "رياضة"], "sports"),
    (["Gifts", "Cadeaux", "هدايا"], "cadeaux"),
    (["Women", "Mode Femme", "نسائية"], "l3yalat"),
]


@pytest.mark.parametrize("labels,hint", FAMILIES)
@pytest.mark.parametrize("reverse", [False, True])
def test_equivalent_existing_labels_expand_even_when_one_is_an_exact_match(labels, hint, reverse):
    categories = labels + [labels[0], "Unrelated", "", None]
    if reverse:
        categories.reverse()
    result = resolve_catalog_categories(categories, "", hint)
    assert set(result) == set(labels)
    assert len(result) == len(labels)
    assert result == resolve_catalog_categories(list(reversed(categories)), "", hint)


@pytest.mark.parametrize("hint", ["Home", "Maison", "منزل"])
def test_category_equivalence_does_not_merge_labels_sharing_a_broad_word(hint):
    categories = ["Maison", "Home", "Maison de jardin", "Home Security", "Home Textiles"]
    assert set(resolve_catalog_categories(categories, "", hint)) == {"Maison", "Home"}


def test_phone_equivalence_does_not_merge_the_broader_electronics_category():
    assert set(resolve_catalog_categories(
        ["Phones", "Téléphones", "Electronics", "Électronique", "Phone Accessories"], "", "Phones"
    )) == {"Phones", "Téléphones"}


@pytest.mark.parametrize("category,related", [("Gaming", "Computers"), ("SSD", "Computers"), ("Deodorant", "Parfum")])
def test_contextual_discovery_alias_is_not_category_equivalence(category, related):
    assert resolve_catalog_categories([category, related], "", category) == [category]


@pytest.mark.parametrize("hint", [None, "", "Unknown aisle", "sport"])
def test_missing_unknown_and_partial_word_collisions_do_not_invent_categories(hint):
    assert resolve_catalog_categories(["Transport", "Sport Nutrition"], "", hint) == []


def test_unique_partial_category_expands_its_existing_equivalents():
    assert set(resolve_catalog_categories(["Computers", "Informatique", "Maison"], "", "inform")) == {
        "Computers", "Informatique"
    }


@pytest.mark.parametrize("categories", [None, [], [None, "", "   "]])
def test_missing_seller_categories_are_empty_membership(categories):
    assert resolve_catalog_categories(categories, "Sport", "Sport") == []


@pytest.mark.asyncio
@pytest.mark.parametrize("category", [None, "Electronics", "Électronique", "Unknown aisle", "Maison"])
async def test_customer_product_identity_survives_inferred_category_hints(category):
    target = product(1, "Samsung Galaxy S26", "Electronics", price=10000, stock=10)
    rows = [target, product(2, "Câble", "Électronique"), product(3, "Lampe", "Maison"),
            product(4, target["name"], "Electronics", seller=OTHER)]
    store, _ = store_for(rows)
    with patch("app.db.encode_query", AsyncMock(side_effect=AssertionError("Exact identity needs no encoder"))):
        found = await store.search_store_products(
            SELLER, target["name"], category=category, customer_query="wach 3andkom Samsung Galaxy S26"
        )
    assert [row["id"] for row in found] == [target["id"]]
    assert (found[0]["name"], found[0]["price"], found[0]["stock"]) == (target["name"], 10000, 10)


@pytest.mark.asyncio
async def test_explicit_customer_category_survives_provider_query_and_category_rewrites():
    target = product(1, "Samsung Galaxy S26", "Electronics")
    sport = product(2, "Ballon", "Sport")
    store, _ = store_for([target, sport], [target["id"]])
    with patch("app.db.encode_query", AsyncMock(return_value=[0.1] * 768)):
        found = await store.search_store_products(
            SELLER, target["name"], category="Electronics", customer_query="وريني غير المنتجات ديال Sport"
        )
    assert [row["id"] for row in found] == [sport["id"]]


@pytest.mark.asyncio
async def test_explicit_missing_customer_category_does_not_become_unrestricted_browsing():
    store, _ = store_for([product(1, "Lampe", "Maison")])
    found = await store.search_store_products(
        SELLER, "catalog", category="Sport", browse=True, customer_query="show only Sport products"
    )
    assert found == []


@pytest.mark.asyncio
@pytest.mark.parametrize("hint", ["Unknown aisle", "Maison"])
async def test_general_customer_browse_ignores_provider_category_guess(hint):
    rows = [product(1, "Lampe", "Maison"), product(2, "Ballon", "Sport")]
    store, _ = store_for(rows)
    found = await store.search_store_products(
        SELLER, "catalog", category=hint, browse=True, customer_query="show me what you have"
    )
    assert {row["id"] for row in found} == {row["id"] for row in rows}


@pytest.mark.asyncio
@pytest.mark.parametrize("query", ["Google Home Hub", "Sport Watch", "PC Gaming Pro", "Home 3000", "Sport 2000", "PC 2026"])
@pytest.mark.parametrize("request_text", ["show me {}", "only {}"])
async def test_category_alias_in_a_product_name_is_not_customer_filter_consent(query, request_text):
    target = product(1, query, "Electronics")
    store, _ = store_for([target, product(2, "Table", "Maison"), product(3, "Ballon", "Sport")])
    found = await store.search_store_products(
        SELLER, query, category="Maison", customer_query=request_text.format(query)
    )
    assert [row["id"] for row in found] == [target["id"]]


@pytest.mark.asyncio
@pytest.mark.parametrize("query,hint,category", [
    ("wach 3andkom samsung s26", "Électronique", "Electronics"),
    ("telephone samsung", "Téléphones", "Phones"),
    ("bghit pc gaming", "Informatique", "Computers"),
    ("وريني هواتف سامسونج", "Téléphones", "هواتف"),
    ("je cherche un ordinateur", "Informatique", "حاسوب"),
])
async def test_semantic_candidates_are_not_lost_to_equivalent_or_inaccurate_hints(query, hint, category):
    target = product(1, "Controlled relevant catalog product", category, stock=0, price=370)
    store, _ = store_for([target, product(2, "Other", hint)], [target["id"]])
    with patch("app.db.encode_query", AsyncMock(return_value=[0.1] * 768)):
        found = await store.search_store_products(SELLER, query, category=hint, customer_query=query, limit=1)
    assert [row["id"] for row in found] == [target["id"]]
    assert (found[0]["stock"], found[0]["price"]) == (0, 370)


@pytest.mark.asyncio
async def test_strong_partial_name_is_not_suppressed_by_irrelevant_semantic_neighbors():
    target = product(1, "Samsung Galaxy S26", "Electronics")
    neighbor = product(2, "Samsung Galaxy S25", "Electronics")
    store, _ = store_for([target, neighbor], [neighbor["id"]])
    with patch("app.db.encode_query", AsyncMock(return_value=[0.1] * 768)):
        found = await store.search_store_products(
            SELLER, "Galaxy S26", category="Unknown aisle", customer_query="wach 3andkom Galaxy S26", limit=1
        )
    assert [row["id"] for row in found] == [target["id"]]
    assert found[0]["matched_by"] == "keyword"


@pytest.mark.asyncio
@pytest.mark.parametrize("restriction", ["budget", "uuid_exclusion", "name_exclusion"])
async def test_relaxing_a_hint_never_relaxes_budget_exclusion_or_seller(restriction):
    target = product(1, "Exact catalog product", "Electronics", price=10000)
    foreign = product(2, target["name"], "Electronics", seller=OTHER, price=1)
    store, _ = store_for([target, foreign])
    options = {"max_price": 500} if restriction == "budget" else {
        "exclude_product_id": target["id"] if restriction == "uuid_exclusion" else target["name"]
    }
    with patch("app.db.encode_query", AsyncMock(return_value=[0.1] * 768)):
        found = await store.search_store_products(
            SELLER, target["name"], category="Unknown aisle", customer_query=target["name"], **options
        )
    assert found == []


@pytest.mark.asyncio
async def test_category_database_failure_is_not_empty_inventory():
    store, _ = store_for([])
    store._postgres.get_seller_categories.side_effect = RuntimeError("controlled category read failure")
    with pytest.raises(CatalogSearchUnavailable):
        await store.search_store_products(SELLER, "catalog", browse=True)


@pytest.mark.asyncio
@pytest.mark.parametrize("labels,hint", FAMILIES)
async def test_mixed_origin_catalog_browses_equivalent_labels_with_authoritative_facts(labels, hint):
    # Origin is deliberately not search metadata: these are the same canonical
    # rows whether created manually or by CSV, in different insertion orders.
    rows = [product(index, f"Catalog item {index}", category, price=100 + index, stock=index)
            for index, category in enumerate(labels)]
    rows += [product(10, "Foreign item", labels[0], seller=OTHER),
             product(11, "Unrelated item", "Unrelated")]
    store, _ = store_for(list(reversed(rows)))
    found = await store.search_store_products(
        SELLER, "catalog", category=hint, browse=True, customer_query=f"show only {hint} products"
    )
    assert {row["id"] for row in found} == {rows[index]["id"] for index in range(3)}
    assert {(row["price"], row["stock"]) for row in found} == {(100, 0), (101, 1), (102, 2)}


@pytest.mark.asyncio
@pytest.mark.parametrize("batch", [False, True])
async def test_native_search_retains_customer_constraints_and_retrieves_trusted_product_facts(batch):
    excluded = product(1, "Excluded ball", "Sport", price=100)
    available = product(2, "Catalog ball", "Sports", price=400, stock=0)
    rows = [excluded, available, product(3, "Expensive ball", "رياضة", price=900),
            product(4, "Phone", "Electronics"), product(5, "Foreign ball", "Sport", seller=OTHER)]
    store, _ = store_for(rows)
    message = "chno katbi3o only Sport products under 500"
    with patch("app.db.encode_query", AsyncMock(return_value=[0.1] * 768)):
        _, llm, search = await controlled_turn(batch, [
            provider_response("search_store", {"query": "Phone", "category": "Electronics",
                                               "exclude_product_id": excluded["id"], "max_price": 500}),
            provider_response(),
        ], message=message, search_error=store.search_store_products)
    assert search.await_args.kwargs["customer_query"].strip() == message
    assert search.await_args.kwargs["exclude_product_id"] == excluded["id"]
    assert search.await_args.kwargs["max_price"] == 500
    assert llm.await_count == 2
    content = llm.await_args_list[1].kwargs["contents"][-1].parts[0].function_response.response["result"]
    assert available["id"] in content and "400MAD" in content and "OutOfStock" in content
    assert all(row["id"] not in content for row in rows if row["id"] != available["id"])


@pytest.mark.asyncio
@pytest.mark.parametrize("message", [
    "show me Sport products under 500",
    "show me products in Sport",
    "montre moi les produits dans Sport",
    "وريني المنتجات في Sport",
])
async def test_customer_category_request_keeps_scope_with_budget_or_prepositions(message):
    phone = product(1, "Named phone", "Electronics", price=100)
    ball = product(2, "Ballon", "Sport", price=200)
    store, _ = store_for([phone, ball], [phone["id"], ball["id"]])
    with patch("app.db.encode_query", AsyncMock(return_value=[0.1] * 768)):
        found = await store.search_store_products(
            SELLER, phone["name"], category="Electronics", customer_query=message, max_price=500
        )
    assert [row["id"] for row in found] == [ball["id"]]


@pytest.mark.asyncio
async def test_customer_category_union_does_not_include_an_incompatible_provider_identity():
    phone = product(1, "Named phone", "Electronics")
    ball, mobile = product(2, "Ballon", "Sport"), product(3, "Mobile", "Phones")
    store, _ = store_for([phone, ball, mobile], [phone["id"], ball["id"], mobile["id"]])
    with patch("app.db.encode_query", AsyncMock(return_value=[0.1] * 768)):
        found = await store.search_store_products(
            SELLER, phone["name"], category="Electronics", customer_query="show me Sport and Phones products"
        )
    assert {row["id"] for row in found} == {ball["id"], mobile["id"]}


@pytest.mark.asyncio
async def test_single_brand_token_preserves_semantic_order_instead_of_promoting_cheaper_lexical_hits():
    phone = product(1, "Samsung Galaxy S26", "Electronics", price=10000)
    ssd = product(2, "Samsung SSD 980", "Informatique", price=850)
    store, _ = store_for([phone, ssd], [phone["id"]])
    with patch("app.db.encode_query", AsyncMock(return_value=[0.1] * 768)):
        found = await store.search_store_products(SELLER, "Samsung", customer_query="Samsung", limit=1)
    assert [row["id"] for row in found] == [phone["id"]]
    assert found[0]["matched_by"] == "semantic"
