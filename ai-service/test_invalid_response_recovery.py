"""Shared invalid-output recovery with mocked SDK, tools and transport only."""
from contextlib import ExitStack, asynccontextmanager
import copy
import json
import logging
from types import SimpleNamespace
from unittest.mock import AsyncMock, patch

import pytest

from app import main
from whatsapp_test_support import approved_purchase_transport
from test_bounded_tool_continuation import (
    CONVERSATION, PRODUCTS, SELLER, SUMMARY, candidate_args, dependencies,
    invoke, model_response,
)
from app.pending_basket import PendingBasketStore
from test_pending_basket import (
    DELIVERY, INTEGRATION, MemoryRedis, PRODUCTS as PENDING_PRODUCTS,
    request as pending_request, shortage,
)


REAL_MODEL_CALL = main.call_gemini_with_retry
ENTRIES = ["instagram", "whatsapp", "whatsapp_batch"]
PRIVATE_OUTPUT = "PRIVATE_MODEL_OUTPUT_SENTINEL"


@pytest.fixture(autouse=True)
async def seed_database():
    yield


@asynccontextmanager
async def provider_slot(*arguments):
    yield


@pytest.fixture
def isolated_provider(dependencies, monkeypatch):
    monkeypatch.setenv("MOCK_DELIVERY_MODE", "false")
    monkeypatch.delenv("BACKUP_LLM_API_KEY", raising=False)
    monkeypatch.delenv("BACKUP_LLM_URL", raising=False)
    with ExitStack() as stack:
        stack.enter_context(patch.object(main, "call_gemini_with_retry", REAL_MODEL_CALL))
        stack.enter_context(patch.object(main, "check_and_increment_daily_quota", AsyncMock()))
        stack.enter_context(patch.object(main, "ai_provider_slot", provider_slot))
        stack.enter_context(patch.object(main, "review_cart_completeness", AsyncMock(return_value=True)))
        stack.enter_context(patch.object(main, "review_informational_reply", AsyncMock(return_value=True)))
        sdk = stack.enter_context(patch.object(main.gemini_client.aio.models, "generate_content", AsyncMock()))
        backup = stack.enter_context(patch.object(main, "call_backup_llm", AsyncMock()))
        yield SimpleNamespace(sdk=sdk, backup=backup, dependencies=dependencies)


def empty_response(parts=None):
    return SimpleNamespace(candidates=[SimpleNamespace(content=SimpleNamespace(role="model", parts=parts))])


def assert_safe_degraded(result):
    assert result["generation_outcome"] == "DEGRADED"
    assert result["failure_category"] == "INVALID_RESPONSE"
    assert result["provider_http_status"] == 0
    assert isinstance(result["agent_reply"], str) and result["agent_reply"].strip()
    assert PRIVATE_OUTPUT not in result["agent_reply"]
    assert result.get("order_receipt") is None
    assert result.get("media_url") is None and result.get("media_type") is None


@pytest.mark.asyncio
@pytest.mark.parametrize("entry", ENTRIES)
@pytest.mark.parametrize("response,reason", [
    (empty_response([]), "EMPTY_PARTS"),
    (empty_response(), "INVALID_PARTS"),
    (SimpleNamespace(candidates=[]), "EMPTY_CANDIDATES"),
    (model_response(text="unused"), None),
    (empty_response([{"text": '{"reply_text":"' + PRIVATE_OUTPUT}]), "MALFORMED_JSON"),
    (empty_response([{"text": json.dumps({"message": PRIVATE_OUTPUT})}]), "INVALID_REPLY_SCHEMA"),
    ({"choices": [{"message": {"content": PRIVATE_OUTPUT}}]}, "EMPTY_CANDIDATES"),
])
async def test_successful_sdk_invalid_output_recovers_without_provider_or_business_replay(
        entry, response, reason, isolated_provider, caplog):
    caplog.set_level(logging.INFO)
    isolated_provider.sdk.return_value = copy.deepcopy(response)
    result = await invoke(entry, message="Bonjour, quels produits sont disponibles ?")
    if reason is None:
        assert result["generation_outcome"] == "SUCCESS"
        assert result["agent_reply"] == "unused"
    else:
        assert_safe_degraded(result)
        assert "AI_GENERATION_DEGRADED" in caplog.text
        assert f"response_reason={reason}" in caplog.text
        assert "AI_GENERATION_COMPLETED" not in caplog.text
    assert isolated_provider.sdk.await_count == 1
    isolated_provider.backup.assert_not_awaited()
    isolated_provider.dependencies.search.assert_not_awaited()
    isolated_provider.dependencies.post.assert_not_awaited()
    assert PRIVATE_OUTPUT not in caplog.text


@pytest.mark.asyncio
@pytest.mark.parametrize("entry", ENTRIES)
async def test_typed_invalid_provider_response_never_enters_transport_retry(entry, isolated_provider):
    isolated_provider.sdk.side_effect = main.ProviderGenerationError("INVALID_RESPONSE")
    result = await invoke(entry)
    assert_safe_degraded(result)
    isolated_provider.sdk.assert_awaited_once()
    isolated_provider.backup.assert_not_awaited()
    isolated_provider.dependencies.post.assert_not_awaited()


@pytest.mark.asyncio
@pytest.mark.parametrize("entry", ENTRIES)
@pytest.mark.parametrize("message", [
    "أريد تعديل كمية التمر إلى اثنين فقط والباقي كما هو",
    "بغيت غير جوج كيلو ديال التمر والباقي يبقى كيف ما هو",
    "Réduisez seulement les dattes à deux et gardez les autres produits.",
    "Please reduce only the dates to two and keep the other products.",
    "sf dire ghire 2kg dyal tmer w lba9i kif ma howa",
    "غير les dattes إلى 2kg et gardez le reste du panier",
])
async def test_multilingual_quantity_followup_invalid_output_never_creates_false_order_or_retry(
        entry, message, isolated_provider):
    isolated_provider.sdk.return_value = empty_response([])
    result = await invoke(entry, message=message)
    assert_safe_degraded(result)
    isolated_provider.sdk.assert_awaited_once()
    isolated_provider.dependencies.post.assert_not_awaited()
    isolated_provider.backup.assert_not_awaited()


@pytest.mark.asyncio
@pytest.mark.parametrize("entry", ENTRIES)
async def test_successful_search_then_empty_response_never_replays_search(entry, isolated_provider):
    isolated_provider.sdk.side_effect = [
        model_response([("search_store", {"query": "Huile"})]), empty_response([]),
    ]
    result = await invoke(entry)
    assert_safe_degraded(result)
    assert isolated_provider.sdk.await_count == 2
    isolated_provider.dependencies.search.assert_awaited_once()
    isolated_provider.dependencies.post.assert_not_awaited()
    isolated_provider.backup.assert_not_awaited()


@pytest.mark.asyncio
@pytest.mark.parametrize("entry", ENTRIES)
async def test_multiple_read_tools_are_handled_once_before_invalid_terminal_response(entry, isolated_provider):
    isolated_provider.sdk.side_effect = [
        model_response([("search_store", {"query": "Huile"}), ("search_store", {"query": "Dattes"})]),
        empty_response([]),
    ]
    result = await invoke(entry)
    assert_safe_degraded(result)
    assert isolated_provider.sdk.await_count == 2
    assert isolated_provider.dependencies.search.await_count == 2
    assert [call.kwargs["query"] for call in isolated_provider.dependencies.search.await_args_list] == ["Huile", "Dattes"]
    isolated_provider.dependencies.post.assert_not_awaited()
    isolated_provider.backup.assert_not_awaited()


@pytest.mark.asyncio
@pytest.mark.parametrize("entry", ENTRIES)
async def test_successful_amend_then_empty_response_never_replays_mutation(entry, isolated_provider):
    isolated_provider.sdk.side_effect = [
        model_response([("amend_order", {"operation": "update_quantity", "quantity": 2})]),
        empty_response([]),
    ]
    with patch.object(main, "amend_order_to_gateway", AsyncMock(return_value="Modification vérifiée.")) as amend:
        result = await invoke(entry, message="Je souhaite modifier la quantité de ma commande existante.")
    assert_safe_degraded(result)
    assert isolated_provider.sdk.await_count == 2
    amend.assert_awaited_once()
    isolated_provider.dependencies.post.assert_not_awaited()
    isolated_provider.backup.assert_not_awaited()


@pytest.mark.asyncio
@pytest.mark.parametrize("entry", ENTRIES)
async def test_unexpected_terminal_tool_after_amend_is_not_executed(entry, isolated_provider):
    isolated_provider.sdk.side_effect = [
        model_response([("amend_order", {"operation": "update_quantity", "quantity": 2})]),
        model_response([("amend_order", {"operation": "update_quantity", "quantity": 3})]),
    ]
    with patch.object(main, "amend_order_to_gateway", AsyncMock(return_value="Modification vérifiée.")) as amend:
        result = await invoke(entry, message="Je souhaite modifier la quantité de ma commande existante.")
    assert result["agent_reply"] and result.get("order_receipt") is None
    assert isolated_provider.sdk.await_count == 2
    amend.assert_awaited_once()
    isolated_provider.dependencies.post.assert_not_awaited()
    isolated_provider.backup.assert_not_awaited()


@pytest.mark.asyncio
@pytest.mark.parametrize("entry", ENTRIES)
async def test_dictionary_native_call_parts_are_dispatched_and_not_treated_as_empty(entry, isolated_provider):
    isolated_provider.sdk.side_effect = [
        {"candidates": [{"finishReason": "STOP", "content": {"role": "model", "parts": [
            {"functionCall": {"name": "search_store", "args": {"query": "Huile"}, "id": "native-call"}},
        ]}}]},
        {"candidates": [{"content": {"role": "model", "parts": [
            {"text": json.dumps({"reply_text": "Informations catalogue seulement."})},
        ]}}]},
    ]
    result = await invoke(entry, message="Bonjour, quels produits sont disponibles ?")
    assert result["generation_outcome"] == "SUCCESS"
    assert result["agent_reply"] == "Informations catalogue seulement."
    assert isolated_provider.sdk.await_count == 2
    isolated_provider.dependencies.search.assert_awaited_once()
    isolated_provider.dependencies.post.assert_not_awaited()
    isolated_provider.backup.assert_not_awaited()


@pytest.mark.asyncio
@pytest.mark.parametrize("entry", ENTRIES)
async def test_unexpected_function_call_is_rejected_before_any_business_operation(entry, isolated_provider):
    isolated_provider.sdk.return_value = model_response([("invented_tool", {"private": PRIVATE_OUTPUT})])
    result = await invoke(entry)
    assert result["agent_reply"] and PRIVATE_OUTPUT not in result["agent_reply"]
    assert result.get("order_receipt") is None
    isolated_provider.sdk.assert_awaited_once()
    isolated_provider.dependencies.search.assert_not_awaited()
    isolated_provider.dependencies.post.assert_not_awaited()


@pytest.mark.asyncio
@pytest.mark.parametrize("entry", ENTRIES)
async def test_truncated_native_business_arguments_are_not_coerced_or_replayed(entry, isolated_provider):
    isolated_provider.sdk.return_value = empty_response([{"function_call": {
        "name": "prepare_checkout" if entry == "instagram" else "submit_order", "args": '{"items":',
    }}])
    result = await invoke(entry)
    assert_safe_degraded(result)
    isolated_provider.sdk.assert_awaited_once()
    isolated_provider.dependencies.post.assert_not_awaited()


@pytest.mark.asyncio
@pytest.mark.parametrize("entry", ["whatsapp", "whatsapp_batch"])
async def test_validated_order_tool_receipt_remains_terminal_without_final_output_revalidation(
        entry, isolated_provider):
    approval = dict(intent="CONFIRM_ORDER", explicit_approval=True, requested_changes=False, ambiguous=False)
    isolated_provider.sdk.return_value = model_response([("submit_order", candidate_args(confirmation=approval))])
    arguments = candidate_args()
    with approved_purchase_transport(arguments["items"], PRODUCTS, arguments):
        result = await invoke(entry)
    assert result["generation_outcome"] == "SUCCESS"
    assert result["failure_category"] == "NONE"
    assert result["agent_reply"]
    isolated_provider.sdk.assert_not_awaited()
    isolated_provider.dependencies.post.assert_awaited_once()
    isolated_provider.backup.assert_not_awaited()


@pytest.mark.asyncio
async def test_canonical_preparation_summary_remains_terminal_without_model_rewrite(isolated_provider):
    isolated_provider.sdk.return_value = model_response([("prepare_checkout", candidate_args())])
    result = await invoke("instagram")
    assert result["generation_outcome"] == "SUCCESS"
    assert result["agent_reply"] == SUMMARY
    isolated_provider.sdk.assert_awaited_once()
    isolated_provider.dependencies.post.assert_awaited_once()
    isolated_provider.backup.assert_not_awaited()


@pytest.mark.asyncio
@pytest.mark.parametrize("channel", ["INSTAGRAM", "WHATSAPP"])
async def test_active_stock_rejected_basket_survives_invalid_followup_without_history(
        channel, isolated_provider):
    redis = MemoryRedis()
    store = PendingBasketStore(redis, clock=lambda: 1000)
    seeded = await store.claim_turn(pending_request(channel))
    seeded = await store.save(seeded, PENDING_PRODUCTS, DELIVERY, shortage(), reason="OUT_OF_STOCK")
    before = copy.deepcopy(seeded.state)
    isolated_provider.sdk.return_value = empty_response([])
    message = "Bonjour, pouvez-vous expliquer les caractéristiques des produits de mon panier ?"

    async def current_source(url, **arguments):
        assert url.endswith("/whatsapp/purchase/context")
        assert arguments["json"] == dict(sellerId=SELLER, conversationId=CONVERSATION,
            sourceMessageId="invalid-next-turn", aiEpoch=7)
        return SimpleNamespace(status_code=200, json=lambda **kwargs: dict(status="NONE", sources=[],
            source=dict(messageId="invalid-next-turn", text=message)))

    with patch.object(main, "PendingBasketStore", return_value=store), \
         patch.object(main, "http_post", side_effect=current_source):
        if channel == "INSTAGRAM":
            request = main.ChatRequest(seller_id=SELLER, conversation_id=CONVERSATION, channel=channel,
                user_id="12345678901234567890", integration_id=INTEGRATION, request_id=INTEGRATION,
                history=[], message_id="invalid-next-turn", message=message,
                message_fragments=[dict(message_id="invalid-next-turn", content=message, timestamp=995)])
            result = await main.chat_with_agent(request)
        else:
            fragment = main.BufferedMessage(type="text", content=message, timestamp=995, seller_id=SELLER,
                sender_phone=DELIVERY["delivery_phone"], message_id="invalid-next-turn",
                conversation_id=CONVERSATION, ai_epoch=7)
            result = await main.chat_with_agent_batch([fragment], SELLER, DELIVERY["delivery_phone"],
                                                      conversation_id=CONVERSATION)
    assert_safe_degraded(result)
    after = json.loads(redis.values[seeded.key])
    assert after["status"] == "ACTIVE"
    assert after["items"] == before["items"]
    assert after["delivery"] == before["delivery"]
    assert after["shortages"] == before["shortages"]
    assert after["reason"] == "OUT_OF_STOCK"
    isolated_provider.sdk.assert_awaited_once()
    isolated_provider.dependencies.post.assert_not_awaited()
    isolated_provider.backup.assert_not_awaited()
