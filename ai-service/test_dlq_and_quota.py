import pytest
import asyncio
import json
from contextlib import ExitStack
from unittest.mock import AsyncMock, patch, MagicMock
from datetime import datetime, timezone, timedelta
from app.channel_capabilities import OrderToolOutcome
from test_wa_purchase_support import install_approved_wa_purchase
from app.main import (
    ChatRequest,
    chat_with_agent,
    chat_with_agent_batch,
    check_and_increment_daily_quota,
    GeminiDailyQuotaExceededError,
    GeminiMaxQuotaExhaustedError,
    GeminiServerUnavailableError,
    InferenceEngineError,
    ProviderGenerationError,
    DEFAULT_FALLBACK_REPLY,
    DAILY_QUOTA_EXHAUSTED_REPLY,
    BufferedMessage,
)
from scripts.replay_dlq import check_conversation_drift, purge_dedup_keys, run_replay


class MockPart:
    def __init__(self, function_call=None, text=None):
        self.function_call = function_call
        self.text = text


class MockFunctionCall:
    def __init__(self, name, args):
        self.name = name
        self.args = args


class MockContent:
    def __init__(self, parts, role="model"):
        self.parts = parts
        self.role = role


class MockCandidate:
    def __init__(self, parts):
        self.content = MockContent(parts)


class MockResponse:
    def __init__(self, parts, text="Mock text reply"):
        self.candidates = [MockCandidate(parts)]
        self.text = text


@pytest.mark.asyncio
@pytest.mark.parametrize("product_id,accepted", [
    ("11111111-1111-4111-8111-111111111111", True), ("p-123", False)])
async def test_all_fcs_submit_order_direct_no_crash(product_id, accepted):
    """
    Test 1: Non-regression for all_fcs crash (ERR-43B14D51).
    Gemini returns submit_order immediately on initial call.
    Verifies no UnboundLocalError occurs. A valid owned UUID submits;
    an invalid supplied identity cannot be replaced by the matching name.
    """
    fc = MockFunctionCall(
        name="submit_order",
        args={
            "customer_name": "Synthetic recipient",
            "confirmation": dict(intent="CONFIRM_ORDER", explicit_approval=True, requested_changes=False, ambiguous=False),
            "phone_number": "0600000123",
            "city": "Synthetic city",
            "address": "Synthetic address",
            "items": [{"product_id": product_id, "product_name": "MacBook Air M4", "quantity": 1, "agreed_unit_price": 12000}],
        },
    )
    initial_response = MockResponse(parts=[MockPart(function_call=fc)])
    final_response = MockResponse(parts=[MockPart(text='{"reply": "تم تسجيل طلبك بنجاح!"}')], text='{"reply": "تم تسجيل طلبك بنجاح!"}')

    chat_req = ChatRequest(
        seller_id="c4865f58-17cb-4fb8-a236-8eee3374adef",
        user_id="212600000123",
        conversation_id="44cfdd4f-5bd9-4e38-9fa5-7346bcebc2df",
        message_id="msg-direct-submit-1",
        ai_epoch=1,
        source_timestamp=1000,
        message="bghite MacBook Air M4 tanger",
    )

    mock_cat = [{"id": "11111111-1111-4111-8111-111111111111", "name": "MacBook Air M4", "price": 12000.0}]
    with ExitStack() as stack:
        stack.enter_context(patch("app.main.call_gemini_with_retry", side_effect=[initial_response, final_response]))
        stack.enter_context(patch("app.main.get_seller_catalog_context", new_callable=AsyncMock, return_value=(None, "laptops", [])))
        stack.enter_context(patch("app.main.get_active_orders_context", new_callable=AsyncMock, return_value=""))
        lookup = stack.enter_context(patch("app.main.postgres_db.get_products_by_ids", new_callable=AsyncMock, return_value=mock_cat))
        page = stack.enter_context(patch("app.main.postgres_db.get_seller_products", new_callable=AsyncMock))
        install_approved_wa_purchase(stack, mock_cat)
        mock_submit = stack.enter_context(patch(
            "app.main.submit_order_to_gateway",
            new_callable=AsyncMock,
            return_value=OrderToolOutcome("تم تسجيل طلبك بنجاح!", outcome="SUCCESS"),
        ))
        stack.enter_context(patch("app.main.redis_store.get_history", new_callable=AsyncMock, return_value=[]))
        stack.enter_context(patch("app.main.redis_store.get_value", new_callable=AsyncMock, return_value=None))
        stack.enter_context(patch("app.main.redis_store.set_value", new_callable=AsyncMock))

        result = await chat_with_agent(chat_req)
        assert result is not None
        page.assert_not_awaited()
        if accepted:
            assert "تم تسجيل طلبك" in result["agent_reply"]
            mock_submit.assert_awaited_once()
            lookup.assert_awaited_once_with([product_id], chat_req.seller_id, strict=True)
        else:
            assert result["agent_reply"] and "تم تسجيل طلبك" not in result["agent_reply"]
            mock_submit.assert_not_awaited()
            lookup.assert_not_awaited()


@pytest.mark.asyncio
async def test_fc_is_none_text_reply():
    """
    Test 2: When Gemini returns plain text without tool calls (fc is None).
    Verifies that all_fcs is empty, no UnboundLocalError or NameError, and text is returned.
    """
    text_part = MockPart(text='{"reply_text": "أهلاً بك، كيف يمكنني مساعدتك؟"}')
    initial_response = MockResponse(parts=[text_part], text='{"reply_text": "أهلاً بك، كيف يمكنني مساعدتك؟"}')

    chat_req = ChatRequest(
        seller_id="c4865f58-17cb-4fb8-a236-8eee3374adef",
        user_id="212658957078",
        message="Salam labas",
    )

    with patch("app.main.call_gemini_with_retry", return_value=initial_response), \
         patch("app.main.get_seller_catalog_context", new_callable=AsyncMock, return_value=(None, "laptops", [])), \
         patch("app.main.get_active_orders_context", new_callable=AsyncMock, return_value=""), \
         patch("app.main.redis_store.get_history", new_callable=AsyncMock, return_value=[]):

        result = await chat_with_agent(chat_req)
        assert result is not None
        assert "أهلاً بك" in result["agent_reply"]


@pytest.mark.asyncio
async def test_quota_exceptions_not_wrapped_in_inference_engine_error():
    """
    Legacy quota/deadline exceptions remain FAILED: only a typed transient
    SDK failure may create the shared safe DEGRADED response.
    """
    chat_req = ChatRequest(
        seller_id="c4865f58-17cb-4fb8-a236-8eee3374adef",
        user_id="212658957078",
        message="Chhal taman",
    )

    with patch("app.main.call_gemini_with_retry", side_effect=GeminiMaxQuotaExhaustedError("Quota exhausted")), \
         patch("app.main.get_seller_catalog_context", new_callable=AsyncMock, return_value=(None, "laptops", [])), \
         patch("app.main.get_active_orders_context", new_callable=AsyncMock, return_value=""), \
         patch("app.main.redis_store.get_history", new_callable=AsyncMock, return_value=[]):

        with pytest.raises(ProviderGenerationError) as error:
            await chat_with_agent(chat_req)
        assert error.value.failure_category == "QUOTA_OR_DEADLINE"


@pytest.mark.asyncio
async def test_daily_quota_guard_graceful_cutoff():
    """
    The local daily guard stops before provider traffic. It is a terminal
    DAILY_QUOTA failure, not a short-lived provider outage or normal success.
    """
    with patch("app.main.AI_PROVIDER_MAX_RPD", 10), \
         patch("app.main.dashboard_redis.incr", new_callable=AsyncMock, return_value=11), \
         patch("app.main.dashboard_redis.expire", new_callable=AsyncMock):

        with pytest.raises(GeminiDailyQuotaExceededError):
            await check_and_increment_daily_quota("gemini")

    chat_req = ChatRequest(
        seller_id="c4865f58-17cb-4fb8-a236-8eee3374adef",
        user_id="212658957078",
        message="Fin wslat lcommande",
    )

    with patch("app.main.call_gemini_with_retry", side_effect=GeminiDailyQuotaExceededError("Daily limit reached")), \
         patch("app.main.get_seller_catalog_context", new_callable=AsyncMock, return_value=(None, "laptops", [])), \
         patch("app.main.get_active_orders_context", new_callable=AsyncMock, return_value=""), \
         patch("app.main.redis_store.get_history", new_callable=AsyncMock, return_value=[]), \
         patch("app.main.redis_store.client.set", new_callable=AsyncMock, return_value=True):

        with pytest.raises(ProviderGenerationError) as error:
            await chat_with_agent(chat_req)
        assert error.value.failure_category == "DAILY_QUOTA"


@pytest.mark.asyncio
async def test_replay_dlq_conversation_drift_skips():
    """
    Test 5: Conversation drift protection in DLQ replay tool.
    Verifies that conversations with newer activity or human takeover status are skipped.
    """
    mock_pool = MagicMock()
    mock_conn = AsyncMock()

    # Case A: status is REQUIRES_ATTENTION -> Skip
    mock_conn.fetchrow.return_value = {
        "id": "conv-1",
        "status": "REQUIRES_ATTENTION",
        "last_activity": datetime.now(timezone.utc),
        "last_message": "Need help",
    }
    mock_pool.acquire.return_value.__aenter__.return_value = mock_conn

    verdict_a, _ = await check_conversation_drift(mock_pool, "seller-1", "0600000000", dead_msg_timestamp=1000.0)
    assert "DRIFT_HUMAN_CARE" in verdict_a

    # Case B: last_activity occurred after dead message timestamp -> Skip
    now_ts = 2000.0
    mock_conn.fetchrow.return_value = {
        "id": "conv-1",
        "status": "AI_HANDLING",
        "last_activity": datetime.fromtimestamp(now_ts, tz=timezone.utc),
        "last_message": "Later msg",
    }
    verdict_b, _ = await check_conversation_drift(mock_pool, "seller-1", "0600000000", dead_msg_timestamp=1000.0)
    assert "DRIFT_PROGRESS" in verdict_b

    # Case C: eligible (no drift, status AI_HANDLING and activity older or equal)
    mock_conn.fetchrow.return_value = {
        "id": "conv-1",
        "status": "AI_HANDLING",
        "last_activity": datetime.fromtimestamp(990.0, tz=timezone.utc),
        "last_message": "Old msg",
    }
    verdict_c, _ = await check_conversation_drift(mock_pool, "seller-1", "0600000000", dead_msg_timestamp=1000.0)
    assert verdict_c == "ELIGIBLE"


@pytest.mark.asyncio
async def test_replay_dlq_purges_both_dedup_key_families():
    """
    Test 6: Purges both worker keys (chat:processed:*) and gateway keys (smarttijara:dedup:msg:*).
    """
    mock_redis = AsyncMock()
    seller_id = "c4865f58-17cb-4fb8-a236-8eee3374adef"
    message_id = "MSG-9999"

    await purge_dedup_keys(mock_redis, seller_id, message_id)

    import hashlib
    digest = hashlib.sha256(message_id.encode("utf-8")).hexdigest()

    mock_redis.delete.assert_awaited_once_with(
        f"chat:processed:WHATSAPP:{seller_id}:{digest}",
        f"smarttijara:dedup:msg:{seller_id}:{message_id}",
        f"smarttijara:webhook:processed:{seller_id}:WHATSAPP:{digest}",
        f"smarttijara:webhook:processing:{seller_id}:WHATSAPP:{digest}",
    )


@pytest.mark.asyncio
@pytest.mark.parametrize("force", [False, True])
@pytest.mark.parametrize("envelope_channel,message_channel", [
    ("INSTAGRAM", "INSTAGRAM"), (None, "INSTAGRAM"), ("UNKNOWN", None),
])
async def test_whatsapp_replay_never_downgrades_other_channels_even_when_forced(force, envelope_channel, message_channel):
    source = {"message_id": "synthetic-provider-source", "type": "text", "content": "synthetic-content"}
    if message_channel:
        source["channel"] = message_channel
    entry = {"seller_id": "c4865f58-17cb-4fb8-a236-8eee3374adef",
             "raw_messages": json.dumps([source])}
    if envelope_channel:
        entry["channel"] = envelope_channel
    redis = AsyncMock()
    redis.xrange.return_value = [("1000000-0", entry)]

    result = await run_replay(redis, None, force=force)

    assert result["replayed_count"] == 0
    assert result["skipped_channel_count"] == 1
    redis.delete.assert_not_awaited()
    redis.xadd.assert_not_awaited()
    redis.xdel.assert_not_awaited()


@pytest.mark.asyncio
async def test_replay_dedup_cleanup_cannot_delete_another_seller_or_legacy_global_keys():
    redis = AsyncMock()
    sellers = ["c4865f58-17cb-4fb8-a236-8eee3374adef", "ba4fb482-5acc-4c21-9086-e093666814d1"]
    for seller in sellers:
        await purge_dedup_keys(redis, seller, "same-provider-id")
    first, second = [set(call.args) for call in redis.delete.await_args_list]
    assert first.isdisjoint(second)
    assert all(sellers[0] in key for key in first)
    assert all(sellers[1] in key for key in second)
    assert "chat:processed:same-provider-id" not in first | second
    assert "smarttijara:webhook:processed:same-provider-id" not in first | second


@pytest.mark.asyncio
async def test_unmatched_item_rejects_whole_order():
    """
    Test 7: All-or-Nothing policy.
    4 valid catalog items + 1 uncataloged item -> whole order rejected (PRODUCT_NOT_FOUND).
    Zero order submitted to gateway.
    """
    from app.main import resolve_and_anchor_order_items

    seller_id = "c4865f58-17cb-4fb8-a236-8eee3374adef"
    mock_catalog = [
        {"id": "uuid-cpu", "name": "Processeur AMD Ryzen 5 5600X", "price": 1850.0},
        {"id": "uuid-gpu", "name": "Carte Graphique MSI RTX 3060 Ventus 2X 12G", "price": 3600.0},
        {"id": "uuid-ram", "name": "RAM Corsair Vengeance LPX 16Go (2x8Go) DDR4", "price": 550.0},
        {"id": "uuid-ssd", "name": "SSD NVMe M.2 Samsung 980 1To", "price": 850.0},
    ]

    raw_items = [
        {"product_name": "Ryzen 5 5600X", "quantity": 1},
        {"product_name": "RTX 3060", "quantity": 1},
        {"product_name": "RAM Corsair 16Go", "quantity": 1},
        {"product_name": "SSD Samsung 980", "quantity": 1},
        {"product_name": "Watercooling Custom RGB 360mm", "quantity": 1},  # UNCATALOGED
    ]

    with patch("app.main.postgres_db.get_seller_products", new_callable=AsyncMock, return_value=mock_catalog):
        res = await resolve_and_anchor_order_items(seller_id, raw_items)
        assert res["outcome"] == "PRODUCT_NOT_FOUND"
        assert res["unresolved_item"] == "Watercooling Custom RGB 360mm"
        assert "غير متوفر في الكتالوج" in res["error_msg"]


@pytest.mark.asyncio
async def test_ambiguous_name_match_rejects():
    """
    Test 8: Anti-ambiguity policy.
    When a product name matches multiple catalog items, reject whole order (AMBIGUOUS_PRODUCT).
    Never pick first match blindly.
    """
    from app.main import resolve_and_anchor_order_items

    seller_id = "c4865f58-17cb-4fb8-a236-8eee3374adef"
    mock_catalog = [
        {"id": "uuid-box", "name": "AMD Ryzen 5 5600X BOX avec Ventirad", "price": 1950.0},
        {"id": "uuid-tray", "name": "AMD Ryzen 5 5600X Tray sans Ventirad", "price": 1750.0},
    ]

    raw_items = [
        {"product_name": "Ryzen 5 5600X", "quantity": 1}
    ]

    with patch("app.main.postgres_db.get_seller_products", new_callable=AsyncMock, return_value=mock_catalog):
        res = await resolve_and_anchor_order_items(seller_id, raw_items)
        assert res["outcome"] == "AMBIGUOUS_PRODUCT"
        assert len(res["candidates"]) == 2
        assert "أكثر من خيار" in res["error_msg"]


@pytest.mark.asyncio
async def test_requested_discount_is_preserved_for_authoritative_java_validation():
    """The adapter resolves identity; the shared Java service owns discount policy."""
    from app.main import resolve_and_anchor_order_items
    seller_id = "c4865f58-17cb-4fb8-a236-8eee3374adef"
    mock_catalog = [{"id": "uuid-cpu", "name": "Processeur AMD Ryzen 5 5600X", "price": 1850.0}]
    raw_items = [{"product_name": "Ryzen 5 5600X", "quantity": 1, "agreed_unit_price": 1300.0}]
    with patch("app.main.postgres_db.get_seller_products", new_callable=AsyncMock, return_value=mock_catalog):
        result = await resolve_and_anchor_order_items(seller_id, raw_items)
    assert result["outcome"] == "SUCCESS"
    assert result["items"][0]["agreedUnitPrice"] == "1300.00"
    assert result["items"][0]["catalog_price"] == 1850.0


@pytest.mark.asyncio
async def test_mono_fields_normalization():
    """
    Test 10: Normalization of mono-product top-level args.
    Top-level product_name / agreed_unit_price are normalized into items: [...] and anchored.
    """
    seller_id = "c4865f58-17cb-4fb8-a236-8eee3374adef"
    mock_catalog = [
        {"id": "dfc1efb4-28b9-42b0-804d-9971f96ec441", "name": "MacBook Air M4", "price": 12500.0}
    ]

    fc = MockFunctionCall(
        name="submit_order",
        args={
            "customer_name": "Karim",
            "confirmation": dict(intent="CONFIRM_ORDER", explicit_approval=True, requested_changes=False, ambiguous=False),
            "phone_number": "0661223344",
            "city": "Casablanca",
            "address": "Maarif",
            "product_name": "MacBook Air M4",
            "quantity": 2,
            "agreed_unit_price": 12500.0,
        },
    )
    initial_response = MockResponse(parts=[MockPart(function_call=fc)])
    final_response = MockResponse(parts=[MockPart(text='{"reply": "تم تسجيل طلبك!"}')], text='{"reply": "تم تسجيل طلبك!"}')

    chat_req = ChatRequest(
        seller_id=seller_id,
        user_id="212661223344",
        conversation_id="44cfdd4f-5bd9-4e38-9fa5-7346bcebc2df",
        message_id="msg-mono-1",
        ai_epoch=1,
        source_timestamp=1000,
        message="Bghit 2 MacBook Air M4 Casablanca Maarif Karim 0661223344",
    )

    with ExitStack() as stack:
        stack.enter_context(patch("app.main.call_gemini_with_retry", side_effect=[initial_response, final_response]))
        stack.enter_context(patch("app.main.get_seller_catalog_context", new_callable=AsyncMock, return_value=(None, "laptops", [])))
        stack.enter_context(patch("app.main.get_active_orders_context", new_callable=AsyncMock, return_value=""))
        stack.enter_context(patch("app.main.postgres_db.get_seller_products", new_callable=AsyncMock, return_value=mock_catalog))
        install_approved_wa_purchase(stack, mock_catalog)
        mock_submit = stack.enter_context(patch(
            "app.main.submit_order_to_gateway",
            new_callable=AsyncMock,
            return_value=OrderToolOutcome("Order created #CMD-11", outcome="SUCCESS"),
        ))
        stack.enter_context(patch("app.main.redis_store.get_history", new_callable=AsyncMock, return_value=[]))
        stack.enter_context(patch("app.main.redis_store.get_value", new_callable=AsyncMock, return_value=None))
        stack.enter_context(patch("app.main.redis_store.set_value", new_callable=AsyncMock))

        result = await chat_with_agent(chat_req)
        assert result is not None
        mock_submit.assert_awaited_once()
        call_kwargs = mock_submit.call_args.kwargs
        items = call_kwargs["items"]
        assert len(items) == 1
        assert items[0]["product_id"] == "dfc1efb4-28b9-42b0-804d-9971f96ec441"
        assert items[0]["product_name"] == "MacBook Air M4"
        assert items[0]["quantity"] == 2
        assert items[0]["agreed_unit_price"] == "12500.00"


@pytest.mark.asyncio
async def test_5_item_pc_order_anchored_and_submitted():
    """
    Test 11: Complete 5-component PC build order.
    Verifies that all 5 components are resolved, UUIDs injected, and 7,950 MAD submitted to gateway.
    """
    seller_id = "c4865f58-17cb-4fb8-a236-8eee3374adef"
    mock_catalog = [
        {"id": "1bb7c6b2-236a-40e3-b4aa-36a9c5555bef", "name": "Processeur AMD Ryzen 5 5600X", "price": 1850.0},
        {"id": "f4a74ebe-1fc6-4064-b969-5d0dca95177d", "name": "Carte Graphique MSI RTX 3060 Ventus 2X 12G", "price": 3600.0},
        {"id": "94b04d72-d53a-41e7-8656-b36c58666c44", "name": "RAM Corsair Vengeance LPX 16Go (2x8Go) DDR4", "price": 550.0},
        {"id": "549042a7-a47c-4658-a554-657c7e1f816a", "name": "SSD NVMe M.2 Samsung 980 1To", "price": 850.0},
        {"id": "1a819769-4fd2-4e10-9965-057fb846857a", "name": "Boîtier PC Gamer Corsair 4000D Airflow", "price": 1100.0},
    ]

    fc = MockFunctionCall(
        name="submit_order",
        args={
            "customer_name": "Hamza",
            "confirmation": dict(intent="CONFIRM_ORDER", explicit_approval=True, requested_changes=False, ambiguous=False),
            "phone_number": "0658957078",
            "city": "Tangier",
            "address": "Centre Ville",
            "items": [
                {"product_name": "Processeur AMD Ryzen 5 5600X", "quantity": 1},
                {"product_name": "Carte Graphique MSI RTX 3060", "quantity": 1},
                {"product_name": "RAM Corsair Vengeance 16Go", "quantity": 1},
                {"product_name": "SSD NVMe Samsung 980 1To", "quantity": 1},
                {"product_name": "Boîtier Corsair 4000D Airflow", "quantity": 1},
            ],
        },
    )
    initial_response = MockResponse(parts=[MockPart(function_call=fc)])
    final_response = MockResponse(parts=[MockPart(text='{"reply": "تم تسجيل طلب التجميعة بنجاح!"}')], text='{"reply": "تم تسجيل طلب التجميعة بنجاح!"}')

    chat_req = ChatRequest(
        seller_id=seller_id,
        user_id="212658957078",
        conversation_id="44cfdd4f-5bd9-4e38-9fa5-7346bcebc2df",
        message_id="msg-pc-5-items",
        ai_epoch=1,
        source_timestamp=1000,
        message="Bghit tjemmi3a PC: Ryzen 5 5600X, RTX 3060, RAM Corsair 16Go, SSD Samsung 980 1To, Boitier Corsair 4000D",
    )

    with ExitStack() as stack:
        stack.enter_context(patch("app.main.call_gemini_with_retry", side_effect=[initial_response, final_response]))
        stack.enter_context(patch("app.main.get_seller_catalog_context", new_callable=AsyncMock, return_value=(None, "pc", [])))
        stack.enter_context(patch("app.main.get_active_orders_context", new_callable=AsyncMock, return_value=""))
        stack.enter_context(patch("app.main.postgres_db.get_seller_products", new_callable=AsyncMock, return_value=mock_catalog))
        wa_stub = install_approved_wa_purchase(stack, mock_catalog)
        mock_submit = stack.enter_context(patch(
            "app.main.submit_order_to_gateway",
            new_callable=AsyncMock,
            return_value=OrderToolOutcome("Order created #CMD-12", outcome="SUCCESS"),
        ))
        stack.enter_context(patch("app.main.redis_store.get_history", new_callable=AsyncMock, return_value=[]))
        stack.enter_context(patch("app.main.redis_store.get_value", new_callable=AsyncMock, return_value=None))
        stack.enter_context(patch("app.main.redis_store.set_value", new_callable=AsyncMock))

        result = await chat_with_agent(chat_req)
        assert result is not None
        mock_submit.assert_awaited_once()
        call_kwargs = mock_submit.call_args.kwargs
        items = call_kwargs["items"]
        assert len(items) == 5

        # No invented price or Python-computed total sent to quote; Java owns pricing.
        assert wa_stub.quote_posts
        assert all(item.get("agreedUnitPrice") is None for item in wa_stub.quote_posts[-1]["items"])

        # Verify all 5 UUIDs are present and match
        item_uuids = [it["product_id"] for it in items]
        for expected_prod in mock_catalog:
            assert expected_prod["id"] in item_uuids


@pytest.mark.asyncio
async def test_worker_aborts_on_requires_attention():
    """
    Test 12: Worker status gating (Option A - Strict).
    When conversation status is REQUIRES_ATTENTION, execute_batch aborts AI execution immediately.
    """
    from app.chat_worker import ChatWorker
    from app.main import BufferedMessage

    worker = ChatWorker()

    mock_msg = BufferedMessage(
        seller_id="c4865f58-17cb-4fb8-a236-8eee3374adef",
        sender_phone="212658957078",
        content="Salam, fin wsel le PC dyali?",
        timestamp=1000.0,
        message_id="MSG-ATTENTION-1",
        type="text",
    )

    # Mock _upsert_conversation returning REQUIRES_ATTENTION
    conv_requires_attention = {
        "id": "conv-uuid-7078",
        "status": "REQUIRES_ATTENTION",
        "customer_name": "Hamza",
    }

    with patch.object(worker, "_upsert_conversation", new_callable=AsyncMock, return_value=conv_requires_attention), \
         patch("app.main.chat_with_agent", new_callable=AsyncMock) as mock_ai_call:

        await worker._execute_batch([mock_msg])
        # AI call must NEVER be executed when status is REQUIRES_ATTENTION
        mock_ai_call.assert_not_called()


@pytest.mark.asyncio
@pytest.mark.parametrize("batch", [False, True])
async def test_chat_dispatches_explicit_amendment_without_creation(batch):
    fc = MockFunctionCall(name="amend_order", args={"address": "New address"})
    initial = MockResponse(parts=[MockPart(function_call=fc)])
    final = MockResponse(parts=[MockPart(text='{"reply":"تم التعديل"}')], text='{"reply":"تم التعديل"}')
    req = ChatRequest(seller_id="c4865f58-17cb-4fb8-a236-8eee3374adef", user_id="212661223344",
                      conversation_id="44cfdd4f-5bd9-4e38-9fa5-7346bcebc2df", message_id="stable-M2", message="بدل عنوان الطلب")
    with patch("app.main.call_gemini_with_retry", side_effect=[initial, final]) as llm, \
         patch("app.main.get_seller_catalog_context", new_callable=AsyncMock, return_value=(None, "pc", [])), \
         patch("app.main.get_active_orders_context", new_callable=AsyncMock, return_value="CMD-000001 A x1"), \
         patch("app.main.amend_order_to_gateway", new_callable=AsyncMock, return_value='{"amended":true}') as amend, \
         patch("app.main.submit_order_to_gateway", new_callable=AsyncMock) as submit, \
         patch("app.main.redis_store.get_history", new_callable=AsyncMock, return_value=[]), \
         patch("app.main.redis_store.get_value", new_callable=AsyncMock, return_value=None), \
         patch("app.main.redis_store.set_value", new_callable=AsyncMock):
        if batch:
            messages = [BufferedMessage(type="text", content=req.message, timestamp=1000.0,
                                        seller_id=req.seller_id, sender_phone=req.user_id, message_id="stable-M2")]
            await chat_with_agent_batch(messages, req.seller_id, req.user_id, conversation_id=req.conversation_id)
        else:
            await chat_with_agent(req)
        amend.assert_awaited_once_with(req.seller_id, req.conversation_id, "stable-M2", {"address": "New address"})
        submit.assert_not_awaited()
