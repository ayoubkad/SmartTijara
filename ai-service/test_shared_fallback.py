"""One shared provider-failure policy: synthetic data, no live provider or sends.

The central regression is model success -> read-only tool success -> two 429s.
Both entry points must expose DEGRADED, never disguise it as a normal answer.
"""
import asyncio
import copy
import json
import logging
import re
import time
from contextlib import asynccontextmanager, nullcontext
from types import SimpleNamespace as NS
from unittest.mock import AsyncMock, patch

import pytest
from google.genai import types

from app import main
from whatsapp_test_support import approved_purchase_transport
from test_instagram_ai import CONVERSATION, SELLER, ai_request
from test_shared_debounce import isolated_redis, redis_server

REAL_PROVIDER_SLOT = main.ai_provider_slot


@asynccontextmanager
async def provider_slot(*args):
    yield


def provider_failure(status):
    error = RuntimeError("PRIVATE_PROVIDER_BODY_SENTINEL")
    error.code = status
    return error


def tool_answer(name="search_store"):
    args = {"query": "SYNTHETIC_PRODUCT"} if name == "search_store" else {
        "items": [{"product_id": "synthetic-product", "quantity": 1}],
        "delivery_phone": "212600000001", "delivery_name": "SYNTHETIC",
        "city": "Marrakech", "address": "SYNTHETIC",
    }
    if name == "submit_order":
        args["confirmation"] = dict(intent="CONFIRM_ORDER", explicit_approval=True, requested_changes=False, ambiguous=False)
    return NS(candidates=[NS(content=types.Content(role="model", parts=[
        types.Part(function_call=types.FunctionCall(name=name, args=args))
    ]))])


def normal_answer():
    return NS(candidates=[NS(content=types.Content(role="model", parts=[
        types.Part(text=json.dumps({"reply_text": "SYNTHETIC_NORMAL_REPLY"}))
    ]))])


async def generate(channel, message="Bonjour, je voudrais des informations sur ce produit synthétique.",
                   seller_id=SELLER):
    if channel == "INSTAGRAM":
        return await main.chat_with_agent(ai_request(message=message, seller_id=seller_id))
    if channel == "WHATSAPP_MONO":
        return await main.chat_with_agent(main.ChatRequest(seller_id=seller_id, user_id="212600000001",
                                                           message=message, conversation_id=CONVERSATION))
    messages = [main.BufferedMessage(type="text", content=message, timestamp=1000,
                                    seller_id=seller_id, sender_phone="212600000001",
                                    message_id="synthetic-wa-source", conversation_id=CONVERSATION)]
    return await main.chat_with_agent_batch(messages, seller_id, "212600000001",
                                           conversation_id=CONVERSATION)


@pytest.fixture(autouse=True)
def isolated_context(monkeypatch):
    """Isolate retry/worker contracts from semantic vetoes tested in dedicated suites."""
    monkeypatch.setenv("MOCK_DELIVERY_MODE", "false")
    monkeypatch.delenv("BACKUP_LLM_API_KEY", raising=False)
    monkeypatch.delenv("BACKUP_LLM_URL", raising=False)
    with patch.object(main, "check_and_increment_daily_quota", AsyncMock()), \
         patch.object(main, "ai_provider_slot", provider_slot), \
         patch.object(main, "review_cart_completeness", AsyncMock(return_value=True)), \
         patch.object(main, "review_informational_reply", AsyncMock(return_value=True)), \
         patch.object(main, "_provider_retry_wait", return_value=(0.01, "TEST_BACKOFF"), create=True), \
         patch.object(main, "get_langfuse", return_value=None), \
         patch.object(main.redis_store, "get_history", AsyncMock(return_value=[])), \
         patch.object(main.redis_store, "set_value", AsyncMock()), \
         patch.object(main, "get_seller_catalog_context", AsyncMock(return_value=(None, "synthetic", []))), \
         patch.object(main, "get_active_orders_context", AsyncMock(return_value="")), \
         patch.object(main, "has_product_intent", return_value=False), \
         patch.object(main, "alert_human_intervention", AsyncMock()) as escalation:
        yield escalation


@pytest.mark.asyncio
@pytest.mark.parametrize("channel", ["INSTAGRAM", "WHATSAPP"])
async def test_second_call_two_429_shared_degraded_regression(channel, caplog, isolated_context):
    caplog.set_level(logging.INFO)
    attempts = iter([tool_answer(), provider_failure(429), provider_failure(429)])
    snapshots = []
    async def sdk(**kwargs):
        snapshots.append(copy.deepcopy(kwargs["contents"]))
        value = next(attempts)
        if isinstance(value, Exception):
            raise value
        return value
    with patch.object(main.gemini_client.aio.models, "generate_content", AsyncMock(side_effect=sdk)) as model, \
         patch.object(main.vector_db, "search_store_products", AsyncMock(return_value=[])) as search:
        result = await generate(channel)
    assert result.get("generation_outcome") == "DEGRADED"
    assert result.get("failure_category") == "QUOTA_OR_RATE_LIMIT"
    assert result.get("provider_http_status") == 429
    assert result["agent_reply"] and "ضغط" not in result["agent_reply"]
    assert "Gemini" not in result["agent_reply"] and "429" not in result["agent_reply"]
    assert result.get("media_url") is None and not result.get("escalation_notice")
    assert model.await_count == 3
    search.assert_awaited_once()
    isolated_context.assert_not_awaited()
    assert snapshots[1][-1].parts[0].function_response == snapshots[2][-1].parts[0].function_response
    assert "AI_GENERATION_DEGRADED" in caplog.text
    assert "AI_FALLBACK_CREATED" in caplog.text
    assert "AI_GENERATION_COMPLETED" not in caplog.text and "AI_GENERATION_FAILED" not in caplog.text
    assert "PRIVATE_PROVIDER_BODY_SENTINEL" not in caplog.text
    assert "SYNTHETIC_PRODUCT" not in caplog.text


@pytest.mark.asyncio
@pytest.mark.parametrize("channel", ["INSTAGRAM", "WHATSAPP", "WHATSAPP_MONO"])
@pytest.mark.parametrize("status,category", [(401, "AUTH_ERROR"), (403, "AUTH_ERROR"),
                                           (400, "INVALID_REQUEST"), (413, "CONTEXT_TOO_LARGE")])
async def test_permanent_provider_failure_is_typed_and_never_creates_fallback(channel, status, category,
                                                                           caplog):
    caplog.set_level(logging.INFO)
    with patch.object(main.gemini_client.aio.models, "generate_content", AsyncMock(side_effect=provider_failure(status))) as model, \
         patch.object(main, "call_backup_llm", AsyncMock()) as backup:
        with pytest.raises(main.ProviderGenerationError) as error:
            await generate(channel)
    assert error.value.failure_category == category and error.value.status_code == status
    assert model.await_count == 1
    backup.assert_not_awaited()
    assert "AI_GENERATION_FAILED" in caplog.text
    assert "AI_FALLBACK_CREATED" not in caplog.text and "AI_GENERATION_DEGRADED" not in caplog.text
    assert "PRIVATE_PROVIDER_BODY_SENTINEL" not in caplog.text


@pytest.mark.asyncio
@pytest.mark.parametrize("channel", ["INSTAGRAM", "WHATSAPP", "WHATSAPP_MONO"])
async def test_read_only_tool_timeout_fails_closed_without_tool_replay(channel, caplog):
    caplog.set_level(logging.INFO)
    with patch.object(main.gemini_client.aio.models, "generate_content", AsyncMock(return_value=tool_answer())) as model, \
         patch.object(main.vector_db, "search_store_products", AsyncMock(side_effect=TimeoutError("PRIVATE_TOOL_BODY_SENTINEL"))) as search:
        with pytest.raises(main.ProviderGenerationError) as error:
            await generate(channel)
    assert error.value.failure_category == "TOOL_FAILURE"
    assert model.await_count == 1
    search.assert_awaited_once()
    assert "AI_TOOL_CALL_FAILED" in caplog.text and "AI_GENERATION_FAILED" in caplog.text
    assert "AI_FALLBACK_CREATED" not in caplog.text
    assert "PRIVATE_TOOL_BODY_SENTINEL" not in caplog.text


@pytest.mark.asyncio
@pytest.mark.parametrize("limiter_mode", ["local", "redis"])
async def test_shared_provider_capacity_is_used_by_four_seller_channel_lanes(isolated_redis, limiter_mode):
    active = 0
    maximum = 0
    observed = []
    second_seller = "ba4fb482-5acc-4c21-9086-e093666814d1"
    async def sdk(**kwargs):
        nonlocal active, maximum
        active += 1
        maximum = max(maximum, active)
        req = main._private_context_request.get()
        try:
            await asyncio.sleep(0.025)
            observed.append((str(req.seller_id), req.channel))
            return normal_answer()
        finally:
            active -= 1
    with patch.object(main, "ai_provider_slot", REAL_PROVIDER_SLOT), \
         patch.object(main, "AI_PROVIDER_LIMIT_MODE", limiter_mode), \
         patch.object(main, "AI_PROVIDER_CONCURRENCY", 2), \
         patch.object(main, "AI_PROVIDER_WAIT_POLL_SECONDS", 0.001), \
         patch.object(main, "_ai_provider_semaphore", asyncio.Semaphore(2)), \
         patch.object(main, "dashboard_redis", isolated_redis), \
         patch.object(main.gemini_client.aio.models, "generate_content", AsyncMock(side_effect=sdk)) as model:
        results = await asyncio.gather(*[generate(channel, seller_id=seller)
                                        for seller in [SELLER, second_seller]
                                        for channel in ["INSTAGRAM", "WHATSAPP"]])
    assert maximum == 2 and active == 0
    assert model.await_count == 4
    assert set(observed) == {(seller, channel) for seller in [SELLER, second_seller]
                             for channel in ["INSTAGRAM", "WHATSAPP"]}
    assert all(result["generation_outcome"] == "SUCCESS" for result in results)
    assert await isolated_redis.zcard("smarttijara:ai_provider_slots:gemini") == 0


@pytest.mark.asyncio
@pytest.mark.parametrize("channel", ["INSTAGRAM", "WHATSAPP", "WHATSAPP_MONO"])
@pytest.mark.parametrize("scenario,expected_calls,expected_tools", [
    ("normal", 1, 0), ("tool_normal", 2, 1),
    ("first_retry_success", 2, 0), ("second_retry_success", 3, 1),
])
async def test_normal_and_recovered_turns_keep_normal_outcome(channel, scenario, expected_calls,
                                                            expected_tools, caplog, isolated_context):
    caplog.set_level(logging.INFO)
    sequence = {
        "normal": [normal_answer()],
        "tool_normal": [tool_answer(), normal_answer()],
        "first_retry_success": [provider_failure(429), normal_answer()],
        "second_retry_success": [tool_answer(), provider_failure(429), normal_answer()],
    }[scenario]
    with patch.object(main.gemini_client.aio.models, "generate_content", AsyncMock(side_effect=sequence)) as model, \
         patch.object(main.vector_db, "search_store_products", AsyncMock(return_value=[])) as search:
        result = await generate(channel)
    assert result.get("generation_outcome") == "SUCCESS"
    assert result["agent_reply"] == "SYNTHETIC_NORMAL_REPLY"
    assert model.await_count == expected_calls and search.await_count == expected_tools
    isolated_context.assert_not_awaited()
    assert "AI_GENERATION_COMPLETED" in caplog.text and "AI_GENERATION_DEGRADED" not in caplog.text
    assert "AI_FALLBACK_CREATED" not in caplog.text


@pytest.mark.asyncio
@pytest.mark.parametrize("channel", ["INSTAGRAM", "WHATSAPP", "WHATSAPP_MONO"])
@pytest.mark.parametrize("failure_kind", [429, 503, "timeout", "network"])
async def test_first_call_exhausted_transient_is_shared_degraded(channel, failure_kind, isolated_context):
    import httpx
    error = (TimeoutError() if failure_kind == "timeout" else
             httpx.ConnectError("PRIVATE_NETWORK_BODY_SENTINEL") if failure_kind == "network" else
             provider_failure(failure_kind))
    with patch.object(main.gemini_client.aio.models, "generate_content", AsyncMock(side_effect=error)) as model, \
         patch.object(main.vector_db, "search_store_products", AsyncMock()) as search:
        result = await generate(channel)
    assert result.get("generation_outcome") == "DEGRADED"
    assert result["agent_reply"] and not result.get("escalation_notice")
    assert model.await_count == 2
    search.assert_not_awaited()
    isolated_context.assert_not_awaited()


@pytest.mark.asyncio
@pytest.mark.parametrize("channel,tool_name", [
    ("WHATSAPP", "submit_order"), ("WHATSAPP", "amend_order"),
    ("WHATSAPP_MONO", "submit_order"), ("WHATSAPP_MONO", "amend_order"),
    ("INSTAGRAM", "amend_order"), ("INSTAGRAM", "search_store"),
])
async def test_completed_tool_then_second_call_two_429_never_reexecutes_tool(channel, tool_name,
                                                                         isolated_context):
    from app.channel_capabilities import OrderToolOutcome
    snapshots = []
    initial = tool_answer(tool_name)
    arguments = initial.candidates[0].content.parts[0].function_call.args
    if tool_name == "submit_order":
        arguments["items"] = [dict(product_id="dfc1efb4-28b9-42b0-804d-9971f96ec441",
                                  product_name="Synthetic item", quantity=1, agreed_unit_price=10.0)]
    purchase = (approved_purchase_transport(arguments["items"], [dict(id=arguments["items"][0]["product_id"],
                    name="Synthetic item", price=10)], arguments, initial_delivery={})
                if tool_name == "submit_order" else nullcontext())
    sequence = iter([initial, provider_failure(429), provider_failure(429)])
    async def sdk(**kwargs):
        snapshots.append(copy.deepcopy(kwargs["contents"]))
        value = next(sequence)
        if isinstance(value, Exception):
            raise value
        return value
    with patch.object(main.gemini_client.aio.models, "generate_content", AsyncMock(side_effect=sdk)) as model, \
         patch.object(main, "guard_tool", return_value=None), \
         patch.object(main, "resolve_and_anchor_order_items", AsyncMock(return_value={"outcome": "SUCCESS", "items": arguments.get("items", [])})), \
         patch.object(main, "review_mutation", AsyncMock(return_value=True)), \
         patch.object(main, "submit_order_to_gateway", AsyncMock(return_value=OrderToolOutcome(
             "SYNTHETIC_DURABLE_TOOL_RESULT", outcome="BUSINESS_REJECTION"))) as submit, \
         patch.object(main, "amend_order_to_gateway", AsyncMock(return_value="SYNTHETIC_DURABLE_TOOL_RESULT")) as amend, \
         patch.object(main.vector_db, "search_store_products", AsyncMock(return_value=[])) as search, purchase:
        result = await generate(channel)
    assert result.get("generation_outcome") == ("SUCCESS" if tool_name == "submit_order" else "DEGRADED")
    assert model.await_count == (1 if tool_name == "submit_order" else 3)
    if tool_name == "submit_order":
        assert result["agent_reply"] == "SYNTHETIC_DURABLE_TOOL_RESULT"
    selected = {"submit_order": submit, "amend_order": amend, "search_store": search}[tool_name]
    selected.assert_awaited_once()
    for tool in (submit, amend, search):
        if tool is not selected:
            tool.assert_not_awaited()
    if tool_name != "submit_order":
        assert snapshots[1][-1].parts[0].function_response == snapshots[2][-1].parts[0].function_response
    if tool_name == "amend_order":
        assert snapshots[1][-1].parts[0].function_response.response == {"result": "SYNTHETIC_DURABLE_TOOL_RESULT"}
    isolated_context.assert_not_awaited()


@pytest.mark.asyncio
@pytest.mark.parametrize("dispatch", ["accepted", "ambiguous_timeout", "takeover_rejected"])
@pytest.mark.parametrize("failure_category", ["QUOTA_OR_RATE_LIMIT", "INVALID_RESPONSE"])
async def test_instagram_fallback_uses_claim_once_across_concurrency_replay_and_worker_restart(
        dispatch, failure_category, isolated_context, caplog):
    """Real worker consumes the durable gateway contract; gateway storage is a double.

    This proves worker behavior, not PostgreSQL isolation or physical receipt.
    Actual durable uniqueness and ownership are separately verified in Java.
    """
    import httpx
    from app.chat_worker import ChatWorker
    from test_instagram_ai import buffered, claim, response
    caplog.set_level(logging.INFO)
    claimed = False
    sends = []
    failures = []
    async def gateway(url, **kwargs):
        nonlocal claimed
        if "/ai-turn/claim" in url:
            if claimed:
                return response({"result": "SKIPPED", "reason": "DUPLICATE"})
            claimed = True
            return response(claim(message={"id": "synthetic-mid",
                                          "content": "Bonjour, informations sur ce produit synthétique.",
                                          "createdAt": "2026-10-05T00:00:00Z"}))
        if url.endswith("/send-reply"):
            sends.append(kwargs["json"])
            if dispatch == "ambiguous_timeout":
                raise TimeoutError()
            if dispatch == "takeover_rejected":
                denied = httpx.Response(409, request=httpx.Request("POST", "https://synthetic.invalid"))
                denied.raise_for_status()
            return response({"status": "SENT"})
        if url.endswith("/ai-turn/fail"):
            failures.append(kwargs["json"])
            return response({})
        raise AssertionError("UNEXPECTED_GATEWAY_OPERATION")
    workers = [ChatWorker(), ChatWorker(), ChatWorker()]
    for worker in workers:
        worker._post = AsyncMock(side_effect=gateway)
        worker._fetch_custom_prompt = AsyncMock(return_value="SYNTHETIC_SELLER_INSTRUCTIONS")
    script = ([tool_answer(), NS(candidates=[NS(content=types.Content(role="model", parts=[]))])]
              if failure_category == "INVALID_RESPONSE" else
              [tool_answer(), provider_failure(429), provider_failure(429)])
    with patch.object(main.gemini_client.aio.models, "generate_content", AsyncMock(side_effect=script)) as model, \
         patch.object(main.vector_db, "search_store_products", AsyncMock(return_value=[])) as search, \
         patch.object(main, "http_post", AsyncMock()) as business_post:
        # Two workers collide, then a later worker receives the replay after restart.
        await asyncio.gather(*[worker._execute_instagram_turn(buffered(), time.time()+55)
                               for worker in workers[:2]])
        await workers[2]._execute_instagram_turn(buffered(), time.time()+55)
    assert len(sends) == 1 and sends[0]["requestId"] == str(ai_request().request_id)
    assert sends[0]["sourceMessageId"] == "synthetic-mid"
    assert sends[0]["generationOutcome"] == "DEGRADED"
    assert sends[0]["failureCategory"] == failure_category
    assert sends[0].get("orderId") is None and sends[0].get("productId") is None
    assert sends[0].get("mediaUrl") is None and sends[0].get("mediaType") is None
    assert not sends[0].get("escalationNotice")
    assert not failures
    assert model.await_count == (2 if failure_category == "INVALID_RESPONSE" else 3)
    search.assert_awaited_once()
    business_post.assert_not_awaited()
    assert f"failure_category={failure_category}" in caplog.text
    isolated_context.assert_not_awaited()


@pytest.mark.asyncio
@pytest.mark.parametrize("source_count", [1, 2])
@pytest.mark.parametrize("failure_category", ["QUOTA_OR_RATE_LIMIT", "INVALID_RESPONSE"])
async def test_whatsapp_worker_uses_same_degraded_contract_without_escalating(source_count,
                                                                          failure_category,
                                                                          isolated_context, caplog):
    from app.chat_worker import ChatWorker
    from test_instagram_ai import response
    caplog.set_level(logging.INFO)
    worker = ChatWorker()
    messages = [main.BufferedMessage(type="text", content="Bonjour, informations sur ce produit synthétique.",
                                    timestamp=1000+index, seller_id=SELLER, sender_phone="212600000001",
                                    message_id=f"synthetic-wa-source-{index}", conversation_id=CONVERSATION)
                for index in range(source_count)]
    script = ([tool_answer(), NS(candidates=[NS(content=types.Content(role="model", parts=[]))])]
              if failure_category == "INVALID_RESPONSE" else
              [tool_answer(), provider_failure(429), provider_failure(429)])
    with patch.object(worker, "_post", AsyncMock(return_value=response({"status": "SENT"}))) as post, \
         patch.object(worker, "_log_customer_message_to_gateway", AsyncMock()), \
         patch.object(worker, "_upsert_conversation", AsyncMock(return_value={"id": CONVERSATION,
                                                                             "status": "AI_HANDLING"})) as upsert, \
         patch.object(worker, "_fetch_custom_prompt", AsyncMock(return_value="")), \
         patch.object(worker, "_whatsapp_epoch_current", AsyncMock(return_value=True)), \
         patch.object(worker, "_send_managed_error_reply", AsyncMock()) as error_send, \
         patch.object(main.gemini_client.aio.models, "generate_content", AsyncMock(side_effect=script)) as model, \
         patch.object(main.vector_db, "search_store_products", AsyncMock(return_value=[])) as search, \
         patch.object(main, "http_post", AsyncMock()) as business_post:
        await worker._execute_batch([message.model_dump_json() for message in messages], time.time()+55)
    assert post.await_count == 1 and post.call_args.args[0].endswith("/send-reply")
    payload = post.call_args.kwargs["json"]
    assert payload["generationOutcome"] == "DEGRADED" and payload["failureCategory"] == failure_category
    assert payload["escalationNotice"] is False
    assert payload.get("orderId") is None
    assert payload.get("mediaUrl") is None and payload.get("mediaType") is None
    assert upsert.await_count == 1 and upsert.call_args.kwargs["status"] != "REQUIRES_ATTENTION"
    assert model.await_count == (2 if failure_category == "INVALID_RESPONSE" else 3)
    search.assert_awaited_once()
    business_post.assert_not_awaited()
    assert f"failure_category={failure_category}" in caplog.text
    error_send.assert_not_awaited()
    isolated_context.assert_not_awaited()


@pytest.mark.asyncio
@pytest.mark.parametrize("message,expected_language", [
    ("Bonjour, je voudrais des informations sur ce produit synthétique.", "fr"),
    ("بغيت معلومات على هاد المنتوج", "ar"),
    ("bghit n3ref taman dyal had produit", "ar"),
])
async def test_whatsapp_fallback_is_darija_and_instagram_keeps_customer_language(message,
                                                                              expected_language):
    with patch.object(main.gemini_client.aio.models, "generate_content", AsyncMock(
            side_effect=provider_failure(429))) as model:
        results = await asyncio.gather(*[generate(channel, message)
                                        for channel in ["INSTAGRAM", "WHATSAPP", "WHATSAPP_MONO"]])
    assert results[1]["agent_reply"] == results[2]["agent_reply"] == main.SAFE_REPLIES["ar"]
    text = results[0]["agent_reply"]
    assert bool(re.search(r"[\u0600-\u06ff]", text)) == (expected_language == "ar")
    assert "ضغط" not in text
    assert not any(provider_term in text.lower() for provider_term in ["gemini", "429", "quota", "api error"])
    assert all(result["generation_outcome"] == "DEGRADED" for result in results)
    assert model.await_count == 6


@pytest.mark.parametrize("message,preferred,seller_instructions,expected_language", [
    ("???", "fr", "", "fr"),
    ("???", "ar", "", "ar"),
    ("???", None, "Réponds toujours en français.", "fr"),
    ("???", None, "SYNTHETIC_SELLER_INSTRUCTION", "ar"),
    ("Bonjour, pouvez-vous me donner des informations ?", "ar", "", "fr"),
    ("بغيت معلومات على هاد المنتوج", "fr", "", "ar"),
    ("bghit n3ref taman dyal had produit", "fr", "", "ar"),
])
def test_safe_localization_uses_current_language_then_existing_seller_preference(
        message, preferred, seller_instructions, expected_language):
    from app.ai_fallback import safe_fallback_reply
    text, language = safe_fallback_reply(message, preferred_language=preferred,
                                        seller_instructions=seller_instructions)
    assert language == expected_language
    assert bool(re.search(r"[\u0600-\u06ff]", text)) == (expected_language == "ar")
    assert "ضغط" not in text
    assert message not in text
    if seller_instructions:
        assert seller_instructions not in text
