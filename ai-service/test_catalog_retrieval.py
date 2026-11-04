"""Catalog regression tests with controlled providers and database boundaries.

These tests do not measure Gemini or real embedding relevance. PostgreSQL and
provider calls are mocked; the real chat orchestration and tool payloads run.
"""
import json
import logging
from contextlib import ExitStack
from types import SimpleNamespace as NS
from unittest.mock import AsyncMock, patch

import pytest

from app.main import (
    BufferedMessage, ChatRequest, ProviderGenerationError,
    cached_hybrid_search, chat_with_agent, chat_with_agent_batch,
)
from app.catalog_retrieval import CatalogSearchUnavailable

SELLER = "9be99887-3986-47b5-b5d2-6a6b7da0a6a1"
USER = "212661234567"
CATEGORIES = "Mode Femme, Informatique"


def provider_response(tool=None, args=None, reply="Catalogue contrôlé"):
    text = json.dumps({"reply_text": reply, "product_id": None, "media_url": None})
    # Gemini's text shortcut is derived from candidate.parts. A final response
    # with empty parts is invalid even if a synthetic .text attribute exists.
    part = NS(function_call=NS(name=tool, args=args or {}) if tool else None,
              text=None if tool else text)
    return NS(candidates=[NS(content=NS(role="model", parts=[part]))],
              text=None if tool else text)


async def controlled_turn(batch, responses, message="شنو عندكم ف Mode Femme؟", products=None,
                          search_error=None, expected_failure=None):
    with ExitStack() as stack:
        def mock(name, **kwargs):
            return stack.enter_context(patch("app.main." + name, new_callable=AsyncMock, **kwargs))
        llm = mock("call_gemini_with_retry", side_effect=responses)
        mock("get_seller_catalog_context", return_value=(None, CATEGORIES, []))
        mock("get_active_orders_context", return_value=None)
        mock("redis_store.get_history", return_value=[])
        mock("redis_store.get_value", return_value=None)
        mock("redis_store.set_value")
        search = mock("vector_db.search_store_products", return_value=products or [], side_effect=search_error)
        if batch:
            generation = chat_with_agent_batch([
                BufferedMessage(type="text", content=message, timestamp=1, seller_id=SELLER,
                                sender_phone=USER, message_id="controlled-catalog-test")
            ], seller_id=SELLER, user_id=USER)
        else:
            generation = chat_with_agent(ChatRequest(seller_id=SELLER, user_id=USER, message=message))
        if expected_failure is not None:
            with pytest.raises(ProviderGenerationError) as error:
                await generation
            assert error.value.failure_category == expected_failure
            result = error.value
        else:
            result = await generation
        return result, llm, search


@pytest.mark.asyncio
@pytest.mark.parametrize("batch", [False, True])
async def test_native_search_continuation_retains_seller_categories(batch):
    result, llm, search = await controlled_turn(batch, [
        provider_response("search_store", {"query": "أزياء نسائية عصرية", "category": "Mode Femme"}),
        provider_response(),
    ])
    assert result["generation_outcome"] == "SUCCESS" and result["agent_reply"] == "Catalogue contrôlé"
    assert llm.await_count == 2
    for call in llm.await_args_list:
        assert f"Store Niches/Categories: {CATEGORIES}" in call.kwargs["config"].system_instruction
    search.assert_awaited_once()
    assert search.await_args.kwargs["seller_id"] == SELLER


@pytest.mark.asyncio
async def test_hybrid_cache_separates_requested_result_limits():
    cache = {}

    async def get(key):
        return cache.get(key)

    async def set_value(key, value, expire):
        cache[key] = value

    async def search(query, seller_id, top_k):
        return [f"product-{index}" for index in range(top_k)]

    with patch("app.main.redis_store.get_value", AsyncMock(side_effect=get)), \
         patch("app.main.redis_store.set_value", AsyncMock(side_effect=set_value)), \
         patch("app.main.vector_db.hybrid_search", AsyncMock(side_effect=search)):
        assert len(await cached_hybrid_search("SSD", SELLER, top_k=3)) == 3
        assert len(await cached_hybrid_search("SSD", SELLER, top_k=10)) == 10


@pytest.mark.asyncio
@pytest.mark.parametrize("batch", [False, True])
async def test_provider_failure_does_not_claim_catalog_is_empty(batch):
    result, _, search = await controlled_turn(batch, ProviderGenerationError("TEMPORARY_PROVIDER_ERROR", 503))
    search.assert_not_awaited()
    assert result["generation_outcome"] == "DEGRADED"
    assert result["failure_category"] == "TEMPORARY_PROVIDER_ERROR" and result["provider_http_status"] == 503
    assert result["agent_reply"]
    assert "لم يتم العثور" not in result["agent_reply"]
    assert "aucun produit" not in result["agent_reply"].lower()


@pytest.mark.asyncio
@pytest.mark.parametrize("batch", [False, True])
async def test_catalog_failure_stops_before_a_false_empty_tool_response(batch, caplog):
    caplog.set_level(logging.INFO)
    result, llm, search = await controlled_turn(batch, [
        provider_response("search_store", {"query": "SSD"}),
    ], search_error=CatalogSearchUnavailable("controlled lookup outage"), expected_failure="TOOL_FAILURE")
    assert llm.await_count == 1
    search.assert_awaited_once()
    assert result.failure_category == "TOOL_FAILURE" and result.status_code == 0
    assert "AI_GENERATION_FAILED" in caplog.text
    assert "AI_FALLBACK_CREATED" not in caplog.text
    assert "NO_PRODUCT_MATCH:" not in caplog.text


@pytest.mark.asyncio
@pytest.mark.parametrize("batch", [False, True])
async def test_browse_uses_trusted_tenant_and_current_tool_facts(batch):
    current = {"id": "78b6dfcb-0472-4922-9037-458ed094e782", "name": "Samsung SSD 1TB Updated",
               "price": 900, "stock": 0, "category": "Informatique", "description": "SSD 1TB",
               "cover_image_url": "", "matched_by": "browse"}
    result, llm, search = await controlled_turn(batch, [
        provider_response("search_store", {"query": "AXE", "category": "Invented category",
                                          "seller_id": "f8bcaaab-a3a0-4302-8009-25369d3a617c"}),
        provider_response(reply="Ce SSD existe mais il est en rupture."),
    ], message="Axe ttbi3o", products=[current])
    assert result["generation_outcome"] == "SUCCESS"
    assert result["agent_reply"] == "Ce SSD existe mais il est en rupture."
    assert search.await_args.kwargs["seller_id"] == SELLER
    assert search.await_args.kwargs["browse"] is True
    assert search.await_args.kwargs["query"] == "Axe ttbi3o"
    assert search.await_args.kwargs["category"] is None
    assert llm.await_count == 2
    contents = llm.await_args_list[1].kwargs["contents"]
    tool_payload = contents[-1].parts[0].function_response.response["result"]
    assert tool_payload.startswith("CATALOG_BROWSE:")
    assert current["id"] in tool_payload
    assert "900MAD" in tool_payload
    assert "stock: 0" in tool_payload
    assert "OutOfStock" in tool_payload
    assert "InStock" not in tool_payload
    assert "match_scope: browse" in tool_payload
    assert "850" not in tool_payload


@pytest.mark.asyncio
@pytest.mark.parametrize("batch", [False, True])
async def test_zero_results_remain_distinct_from_technical_failure(batch):
    result, llm, _ = await controlled_turn(batch, [
        provider_response("search_store", {"query": "Controlled absent product"}),
        provider_response(reply="Aucun produit correspondant."),
    ], products=[])
    assert result["generation_outcome"] == "SUCCESS" and result["agent_reply"] == "Aucun produit correspondant."
    contents = llm.await_args_list[1].kwargs["contents"]
    tool_payload = contents[-1].parts[0].function_response.response["result"]
    assert tool_payload.startswith("NO_PRODUCT_MATCH:")


@pytest.mark.asyncio
@pytest.mark.parametrize("batch", [False, True])
async def test_lowest_price_intent_survives_provider_query_rewrite(batch):
    result, _, search = await controlled_turn(batch, [
        provider_response("search_store", {"query": "SSD", "category": "Informatique"}),
        provider_response(),
    ], message="Je voudrais le SSD le moins cher.")
    assert result["generation_outcome"] == "SUCCESS" and result["agent_reply"] == "Catalogue contrôlé"
    assert search.await_args.kwargs["lowest_price"] is True


def test_brand_axe_alone_does_not_override_a_specific_product_search_as_browse():
    from app.catalog_retrieval import is_catalog_browse_query
    assert is_catalog_browse_query("Axe ttbi3o")
    assert not is_catalog_browse_query("AXE")
    assert not is_catalog_browse_query("Avez-vous le déodorant AXE ?")


@pytest.mark.parametrize("query", ["ach katbi3o", "ash ttbi3o", "shno tbi3o", "شنو كتبيعو؟", "Que vendez-vous ?"])
def test_general_catalog_question_keeps_broad_scope(query):
    from app.catalog_retrieval import is_general_catalog_browse_query
    assert is_general_catalog_browse_query(query)
