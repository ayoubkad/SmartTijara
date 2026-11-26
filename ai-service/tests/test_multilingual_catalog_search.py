"""Regression tests for multilingual catalog search, Darija alias expansion, and prompt grounding."""
from __future__ import annotations

import json
from types import SimpleNamespace as NS
from unittest.mock import AsyncMock, MagicMock, patch
import uuid

import pytest

from app.catalog_retrieval import expand_commerce_aliases
from app.config import VECTOR_SEARCH_MAX_DISTANCE
from app.db import PgVectorStore
from app.main import BufferedMessage, ChatRequest, chat_with_agent, chat_with_agent_batch
from app.prompt_builder import get_system_prompt, search_store_tool

SELLER_ID = "9be99887-3986-47b5-b5d2-6a6b7da0a6a1"
OTHER_SELLER_ID = "f8bcaaab-a3a0-4302-8009-25369d3a617c"
CUSTOMER_PHONE = "212661234567"

FEATURED_PRODUCTS = (
    ("Ballon Football Taille 5", "Sports", 180, 20),
    ("Chaussures Running Pro", "Sports", 420, 12),
    ("T-Shirt Sport Respirant", "Mode Homme", 150, 15),
    ("Pantalon Jogging Slim", "Mode Homme", 230, 9),
    ("Sac à Dos Urbain", "Accessoires", 260, 8),
    ("Montre Connectée Sport", "Électronique", 550, 6),
    ("Casque Bluetooth ANC", "Électronique", 390, 10),
)


def _make_product(index: int, name: str, category: str = "Maison", price: int = 120) -> dict:
    return {
        "id": str(uuid.UUID(int=index + 1000)),
        "name": name,
        "title": name,
        "category": category,
        "price": price,
        "stock": 10,
        "description": f"Article authentique {category}",
        "cover_image_url": "",
        "image_url": "",
        "seller_id": SELLER_ID,
    }


def _build_68_product_catalog() -> list[dict]:
    items = [_make_product(idx, f"Article Maison {idx:02d}", "Maison", 90 + idx) for idx in range(61)]
    offset = len(items)
    for pos, (name, category, price, stock) in enumerate(FEATURED_PRODUCTS):
        items.append({**_make_product(offset + pos, name, category, price), "stock": stock})
    assert len(items) == 68
    return items


def _matches_ilike_patterns(row: dict, patterns: list[str]) -> bool:
    haystack = f"{row['name']} {row['description']}".lower()
    return any(pat.strip("%").lower() in haystack for pat in patterns)


def _count_name_ilike(row: dict, patterns: list[str]) -> int:
    lower_name = row["name"].lower()
    return sum(1 for pat in patterns if pat.strip("%").lower() in lower_name)


def _matches_or_tsquery(row: dict, or_query: str) -> bool:
    haystack = f"{row['name']} {row['description']} {row['category']}".lower()
    terms = [part.strip().lower() for part in or_query.split(" OR ") if part.strip()]
    return any(term in haystack for term in terms)


def _row_matches_category(row: dict, categories: list[str] | None) -> bool:
    if not categories:
        return True
    return row["category"].lower() in {c.strip("%").lower() for c in categories}


def _row_matches_exclusions(row: dict, excluded_uuid: object, excluded_name: str | None) -> bool:
    if excluded_uuid is not None and row["id"] == str(excluded_uuid):
        return False
    if excluded_name and excluded_name.strip("%").lower() in row["name"].lower():
        return False
    return True


def _row_matches_filters(row: dict, args: tuple) -> bool:
    seller_id, categories, excluded_uuid, excluded_name, max_price = args[:5]
    if row["seller_id"] != seller_id:
        return False
    if max_price is not None and row["price"] > max_price:
        return False
    return _row_matches_category(row, categories) and _row_matches_exclusions(row, excluded_uuid, excluded_name)


def _filter_common_sql(rows: list[dict], args: tuple) -> list[dict]:
    return [row for row in rows if _row_matches_filters(row, args)]


class RealisticSqlConnection:
    """In-memory SQL double supporting exact, vector distance, FTS OR, and ILIKE ANY($8::text[])."""

    def __init__(self, rows: list[dict], distances: dict[str, float] | None = None):
        self.rows = rows
        self.distances = distances or {}
        self.calls: list[tuple[str, tuple]] = []

    def _handle_hybrid_cte_sql(self, args: tuple) -> list[dict]:
        patterns = args[5]
        matched = [r for r in self.rows if r["seller_id"] == args[0] and _matches_ilike_patterns(r, patterns)]
        return [{"product_id": r["id"]} for r in matched[: args[3]]]

    def _handle_exact_sql(self, candidates: list[dict], args: tuple) -> list[dict]:
        target = args[5].strip().lower()
        exact = [r for r in candidates if r["name"].strip().lower() == target]
        return [dict(r) for r in exact[: args[6]]]

    def _handle_vector_sql(self, candidates: list[dict], args: tuple) -> list[dict]:
        max_dist, limit = args[6], args[7]
        matched = [
            dict(r, distance=self.distances[r["id"]])
            for r in candidates
            if self.distances.get(r["id"], max_dist + 1.0) <= max_dist
        ]
        matched.sort(key=lambda r: r["distance"])
        return matched[:limit]

    def _handle_lexical_sql(self, candidates: list[dict], args: tuple) -> list[dict]:
        limit = args[6]
        patterns = args[7] if len(args) > 7 else []
        or_query = args[8] if len(args) > 8 else args[5]
        matched = [
            r for r in candidates if _matches_ilike_patterns(r, patterns) or _matches_or_tsquery(r, or_query)
        ]
        matched.sort(
            key=lambda r: (-_count_name_ilike(r, patterns), r["stock"] <= 0, r["price"], r["name"])
        )
        return [dict(r) for r in matched[:limit]]

    async def fetch(self, sql: str, *args):
        self.calls.append((sql, args))
        if "FULL OUTER JOIN fts_search" in sql:
            return self._handle_hybrid_cte_sql(args)
        candidates = _filter_common_sql(self.rows, args)
        if "lower(btrim(p.name))" in sql:
            return self._handle_exact_sql(candidates, args)
        if "INNER JOIN product_embeddings" in sql:
            return self._handle_vector_sql(candidates, args)
        if "websearch_to_tsquery" in sql:
            return self._handle_lexical_sql(candidates, args)
        candidates.sort(key=lambda r: (r["stock"] <= 0, r["price"], r["name"]))
        return [dict(r) for r in candidates[: args[5]]]


def _build_vector_store(rows: list[dict], distances: dict[str, float] | None = None) -> tuple[PgVectorStore, RealisticSqlConnection]:
    conn = RealisticSqlConnection(rows, distances)
    categories = sorted({r["category"] for r in rows if r["seller_id"] == SELLER_ID})
    pg = NS(
        pool=MagicMock(),
        ensure_pool=AsyncMock(),
        get_seller_categories=AsyncMock(return_value=categories),
    )
    pg.pool.acquire.return_value.__aenter__ = AsyncMock(return_value=conn)
    pg.pool.acquire.return_value.__aexit__ = AsyncMock(return_value=None)
    return PgVectorStore(pg), conn


def _provider_reply(tool: str | None = None, args: dict | None = None, reply: str = "", product_id: str | None = None):
    payload = json.dumps({"reply_text": reply, "product_id": product_id, "media_url": None, "media_type": None})
    part = NS(
        function_call=NS(name=tool, args=args or {}) if tool else None,
        text=None if tool else payload,
    )
    return NS(candidates=[NS(content=NS(role="model", parts=[part]))], text=None if tool else payload)


@pytest.mark.asyncio
@pytest.mark.parametrize("query", ["Ballon", "ballon", "BALLON", "ballon football"])
async def test_catalog_vector_search_ballon_matches_ballon_football_taille_5_in_68_product_store(query: str):
    catalog = _build_68_product_catalog()
    ballon = next(item for item in catalog if item["name"] == "Ballon Football Taille 5")
    # Simulate vector distance exceeding VECTOR_SEARCH_MAX_DISTANCE for Ballon while 6 unrelated items are closer.
    distractors = {catalog[idx]["id"]: 0.25 + idx * 0.02 for idx in range(6)}
    distractors[ballon["id"]] = VECTOR_SEARCH_MAX_DISTANCE + 0.12
    store, _ = _build_vector_store(catalog, distances=distractors)

    with patch("app.db.encode_query", AsyncMock(return_value=[0.1] * 768)):
        found = await store.search_store_products(SELLER_ID, query, limit=6)

    assert found, f"Expected catalog match for query={query!r}"
    assert found[0]["id"] == ballon["id"]
    assert found[0]["name"] == "Ballon Football Taille 5"


@pytest.mark.asyncio
@pytest.mark.parametrize(
    "query",
    ["كورة", "الكورة", "كرة", "واش عندكم كورة؟", "kora", "korate", "ballon football كرة"],
)
async def test_catalog_vector_search_darija_kora_expands_and_matches_ballon_football_taille_5(query: str):
    catalog = _build_68_product_catalog()
    ballon = next(item for item in catalog if item["name"] == "Ballon Football Taille 5")
    distractors = {catalog[idx]["id"]: 0.30 for idx in range(6)}
    store, _ = _build_vector_store(catalog, distances=distractors)

    with patch("app.db.encode_query", AsyncMock(return_value=[0.1] * 768)):
        found = await store.search_store_products(SELLER_ID, query, customer_query=query, limit=6)

    assert found, f"Expected Darija query={query!r} to match Ballon Football Taille 5"
    assert found[0]["id"] == ballon["id"]
    assert found[0]["name"] == "Ballon Football Taille 5"


@pytest.mark.asyncio
@pytest.mark.parametrize(
    "darija_query,expected_name",
    [
        ("كورة", "Ballon Football Taille 5"),
        ("سبرديلة", "Chaussures Running Pro"),
        ("تريكو", "T-Shirt Sport Respirant"),
        ("سروال", "Pantalon Jogging Slim"),
        ("صاك", "Sac à Dos Urbain"),
        ("ساعة", "Montre Connectée Sport"),
        ("montre", "Montre Connectée Sport"),
        ("كاسك", "Casque Bluetooth ANC"),
    ],
)
async def test_catalog_vector_aliases_surface_french_indexed_products(darija_query: str, expected_name: str):
    catalog = _build_68_product_catalog()
    catalog.append({**_make_product(999, expected_name, "Sports", 10), "seller_id": OTHER_SELLER_ID})
    store, _ = _build_vector_store(catalog, distances={})

    with patch("app.db.encode_query", AsyncMock(return_value=[0.1] * 768)):
        found = await store.search_store_products(SELLER_ID, darija_query, customer_query=darija_query, limit=6)

    assert found
    assert found[0]["name"] == expected_name
    assert all(item["seller_id"] == SELLER_ID for item in found)


@pytest.mark.asyncio
@pytest.mark.parametrize("query", ["كورة", "Ballon"])
async def test_hybrid_vector_db_search_surfaces_ballon_via_expanded_lexical_cte(query: str):
    catalog = _build_68_product_catalog()
    ballon = next(item for item in catalog if item["name"] == "Ballon Football Taille 5")
    store, conn = _build_vector_store(catalog, distances={})

    with patch("app.db.encode_query", AsyncMock(return_value=[0.1] * 768)):
        ids = await store.hybrid_search(query, SELLER_ID, top_k=3)

    assert ballon["id"] in ids
    assert conn.calls[0][1][4] == VECTOR_SEARCH_MAX_DISTANCE


def test_catalog_commerce_alias_expansion_table_covers_moroccan_darija_terms():
    assert "ballon" in expand_commerce_aliases("كورة")
    assert "chaussure" in expand_commerce_aliases("سبرديلة")
    assert "t-shirt" in expand_commerce_aliases("تريكو")
    assert "pantalon" in expand_commerce_aliases("سروال")
    assert "sac" in expand_commerce_aliases("صاك")
    assert "montre" in expand_commerce_aliases("ساعة")
    assert "casque" in expand_commerce_aliases("كاسك")
    assert expand_commerce_aliases("فكرة عامة") == []


def test_system_prompt_catalog_grounding_requires_bilingual_search_store_before_unavailable():
    prompt = get_system_prompt("Boutique Sport Atlas", categories="Sports, Accessoires")
    assert "<dynamic_tool_search_rules>" in prompt
    assert "search_store" in prompt
    assert "bilingual" in prompt.lower()
    assert "ballon football كرة" in prompt
    assert "chaussures sneakers" in prompt
    assert "Never Trust Prior Assistant Negations Blindly" in prompt
    assert "Partial Catalog Awareness" in prompt

    partial_preview = json.dumps([{"id": "1", "name": "Article Maison 01", "price": "90 MAD"}])
    partial_prompt = get_system_prompt(
        "Boutique Sport Atlas",
        in_context_catalog=partial_preview,
        catalog_total_count=68,
    )
    assert "Partial inline catalog preview" in partial_prompt
    assert "subset of 68 store products" in partial_prompt
    assert "search_store" in partial_prompt

    tool_decl = search_store_tool.function_declarations[0]
    assert "ballon football كرة" in tool_decl.parameters.properties["query"].description
    assert "unavailable" in tool_decl.description.lower()


@pytest.mark.asyncio
@pytest.mark.parametrize("batch_mode", [False, True])
@pytest.mark.parametrize("customer_text,tool_query", [("كورة", "ballon football كرة"), ("Ballon", "Ballon")])
async def test_chat_catalog_grounding_after_prior_negation_finds_ballon_in_68_product_store(
    batch_mode: bool, customer_text: str, tool_query: str
):
    catalog = _build_68_product_catalog()
    ballon = next(item for item in catalog if item["name"] == "Ballon Football Taille 5")
    store, _ = _build_vector_store(catalog, distances={catalog[0]["id"]: 0.28})
    prior_history = [
        NS(role="user", parts=[NS(text="واش عندكم شي حاجة ديال الرياضة؟")]),
        NS(role="model", parts=[NS(text='{"reply_text":"ما لقيتش هاد المنتج دابا.","product_id":null}')]),
    ]
    expected_reply = "اه مرحبا! عندنا Ballon Football Taille 5 بثمن 180 درهم ومتوفرة فالمخزون."
    llm_responses = [
        _provider_reply("search_store", {"query": tool_query}),
        _provider_reply(reply=expected_reply, product_id=ballon["id"]),
    ]

    with patch("app.main.call_gemini_with_retry", AsyncMock(side_effect=llm_responses)) as llm_mock, \
         patch("app.main.get_seller_catalog_context", AsyncMock(return_value=(None, "Maison, Sports", []))), \
         patch("app.main.get_active_orders_context", AsyncMock(return_value=None)), \
         patch("app.main.redis_store.get_history", AsyncMock(return_value=prior_history)), \
         patch("app.main.redis_store.get_value", AsyncMock(return_value=None)), \
         patch("app.main.redis_store.set_value", AsyncMock()), \
         patch("app.db.encode_query", AsyncMock(return_value=[0.1] * 768)), \
         patch.object(store, "search_store_products", wraps=store.search_store_products) as search_spy, \
         patch("app.main.vector_db", store):
        if batch_mode:
            msg = BufferedMessage(
                type="text",
                content=customer_text,
                timestamp=1000.0,
                seller_id=SELLER_ID,
                sender_phone=CUSTOMER_PHONE,
                message_id="msg-ballon-retry",
            )
            result = await chat_with_agent_batch([msg], seller_id=SELLER_ID, user_id=CUSTOMER_PHONE)
        else:
            req = ChatRequest(seller_id=SELLER_ID, user_id=CUSTOMER_PHONE, message=customer_text)
            result = await chat_with_agent(req)

    assert result["generation_outcome"] == "SUCCESS"
    assert "Ballon Football Taille 5" in result["agent_reply"]
    search_spy.assert_awaited_once()
    tool_msg = llm_mock.await_args_list[1].kwargs["contents"][-1].parts[0].function_response.response["result"]
    assert "Ballon Football Taille 5" in tool_msg
    assert "180MAD" in tool_msg
