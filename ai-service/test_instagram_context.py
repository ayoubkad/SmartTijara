"""Exact, synthetic model-input contracts; no external model or message send.

The deterministic oracle below proves plumbing and assertions against the
provider-bound input. Its replies are not evidence of a real model's reasoning.
"""
import copy
import json
import logging
import os
from contextlib import asynccontextmanager
from pathlib import Path
from types import SimpleNamespace as NS
from unittest.mock import AsyncMock, patch

import pytest
from pydantic import ValidationError

from app import main
from app.main import ChatHistoryMessage, ChatMessageFragment, ChatRequest, chat_with_agent

SELLER_A = "a75fb482-5acc-4c21-9086-e093666814d1"
SELLER_B = "ba4fb482-5acc-4c21-9086-e093666814d1"
CONVERSATION_A = "44cfdd4f-5bd9-4e38-9fa5-7346bcebc2df"
CONVERSATION_B = "54cfdd4f-5bd9-4e38-9fa5-7346bcebc2df"
REQUEST = "be76c245-0c3e-4192-a4ee-28f789fe7631"
PARTICIPANT = "123456789012345678901234567890"
PRODUCT = "afdad3c9-75e2-46bb-a741-2469df76480d"
INSTRUCTIONS = "SYNTHETIC_MERCHANT_RULE: delivery prices must be explicitly configured."
CATALOG = [{"id": PRODUCT, "name": "Nike Air Max 270", "price": "150 MAD", "stock": 0,
            "description": "synthetic current catalog", "category": "chaussures", "image_url": None}]


def history(role, text, second=0):
    return {"role": role, "content": text, "createdAt": f"2026-10-05T00:00:{second:02d}Z"}


def request(rows, current, **changes):
    values = {"seller_id": SELLER_A, "user_id": PARTICIPANT, "channel": "INSTAGRAM",
              "conversation_id": CONVERSATION_A, "message_id": "synthetic-current-source",
              "message": current, "history": rows, "request_id": REQUEST,
              "seller_name": "SYNTHETIC_STORE_A", "custom_prompt": INSTRUCTIONS}
    values.update(changes)
    return ChatRequest(**values)


def answer(text="SYNTHETIC_ORACLE_REPLY"):
    return NS(candidates=[NS(content=NS(role="model", parts=[NS(
        function_call=None, text=json.dumps({"reply_text": text}, ensure_ascii=False))]))])


def informational_review(config):
    if (config.system_instruction or "").startswith("Review an untrusted assistant reply"):
        return NS(candidates=[NS(content=NS(role="model", parts=[NS(
            function_call=None, text='{"classification":"INFORMATIONAL"}')]))])
    return None


@asynccontextmanager
async def synthetic_provider_slot(provider, deadline):
    yield


def serialize(value):
    if hasattr(value, "model_dump"):
        return value.model_dump(mode="json", exclude_none=True)
    if isinstance(value, NS):
        return {key: serialize(item) for key, item in vars(value).items()}
    if isinstance(value, list):
        return [serialize(item) for item in value]
    if isinstance(value, dict):
        return {key: serialize(item) for key, item in value.items()}
    return value


def record_synthetic_capture(name, calls, expected=None):
    """Optional artifact contains only these hard-coded synthetic fixtures."""
    path = os.getenv("SMARTTIJARA_CONTEXT_CAPTURE_PATH")
    if not path:
        return
    destination = Path(path)
    existing = json.loads(destination.read_text()) if destination.exists() else {}
    existing[name] = {"response_source": "SYNTHETIC_ORACLE_NOT_REAL_MODEL",
                      "expected": expected, "model_client_calls": calls}
    destination.write_text(json.dumps(existing, ensure_ascii=False, indent=2) + "\n")


async def capture_turn(req, oracle=None, catalog=None, active_orders=None):
    calls = []

    async def capture_provider(*, model, contents, config):
        calls.append({"model": model, "contents": serialize(copy.deepcopy(contents)),
                      "config": serialize(copy.deepcopy(config))})
        return informational_review(config) or (oracle(contents, config) if oracle else answer())

    catalog_data = catalog or (json.dumps(CATALOG, ensure_ascii=False), "chaussures", CATALOG)
    with patch.object(main.gemini_client.aio.models, "generate_content", AsyncMock(side_effect=capture_provider)) as sdk, \
         patch("app.main.check_and_increment_daily_quota", AsyncMock()), \
         patch("app.main.ai_provider_slot", synthetic_provider_slot), \
         patch("app.main.get_seller_catalog_context", AsyncMock(return_value=catalog_data)) as catalog_loader, \
         patch("app.main.get_active_orders_context", AsyncMock(return_value=active_orders)) as orders_loader, \
         patch("app.main.redis_store.get_history", AsyncMock()) as redis_history:
        result = await chat_with_agent(req)
    assert sdk.await_count == len(calls)
    assert calls
    catalog_loader.assert_awaited_once_with(req.seller_id)
    orders_loader.assert_awaited_once_with(req.seller_id, req.conversation_id, None)
    redis_history.assert_not_awaited()
    return result, calls


def text_of(content):
    return "\n".join(part.text for part in content.parts if getattr(part, "text", None))


SCENARIOS = [
    ("A_previous_product", [history("CUSTOMER", "بغيت نشوف Nike Air Max 270", 1),
                            history("AI", "Nike Air Max 270 est proposé dans le catalogue synthétique", 2)],
     "واش كاينة بالكحل؟", "Nike Air Max 270", "Nike Air Max 270: disponibilité selon le catalogue actuel"),
    ("B_later_correction", [history("CUSTOMER", "بغيت taille 42", 1)],
     "لا سمح لي 43", "42", "Taille corrigée: 43"),
    ("C_retained_city", [history("CUSTOMER", "أنا فمراكش", 1), history("AI", "Ville enregistrée: Marrakech", 2),
                         history("CUSTOMER", "بغيت نشوف chaussures", 3), history("AI", "Catalogue synthétique", 4)],
     "واش التوصيل عندي شحال؟", "مراكش", "Marrakech: tarif absent, demander au vendeur sans inventer"),
    ("D_human_takeover", [history("CUSTOMER", "واش كاين stock؟", 1), history("HUMAN", "باقي غير جوج", 2)],
     "ناخد واحد", "جوج", "Le vendeur a annoncé deux unités; demande actuelle: une"),
    ("E_changed_product", [history("CUSTOMER", "بغيت pantalon noir", 1), history("AI", "Pantalon présenté", 2),
                           history("CUSTOMER", "خلي pantalon، وريني chaussures", 3), history("AI", "Chaussures présentées", 4)],
     "واش كاين 42؟", "chaussures", "Taille 42 concerne les chaussures, selon le catalogue actuel"),
]


@pytest.mark.asyncio
@pytest.mark.parametrize("name,rows,current,required,expected", SCENARIOS, ids=[row[0] for row in SCENARIOS])
async def test_contextual_scenarios_capture_the_actual_sdk_input(name, rows, current, required, expected):
    def oracle(contents, config):
        assert len(contents) == len(rows) + 1
        assert [text_of(content) for content in contents[:-1]] == [row["content"] for row in rows]
        assert required in "\n".join(text_of(content) for content in contents[:-1])
        assert text_of(contents[-1]) == current
        assert [content.role for content in contents] == [
            "model" if row["role"] in {"AI", "HUMAN"} else "user" for row in rows] + ["user"]
        assert INSTRUCTIONS in config.system_instruction
        assert "SYNTHETIC_STORE_A" in config.system_instruction
        assert '"stock": 0' in config.system_instruction
        assert "Prices and stock come from the current catalog/tool response" in config.system_instruction
        return answer(expected)

    result, calls = await capture_turn(request(rows, current), oracle)
    assert result["agent_reply"] == expected
    assert len(calls) == 2
    reviewed = json.loads(calls[1]["contents"][0]["parts"][0]["text"])
    assert reviewed["assistant_reply"] == expected
    assert reviewed["current_customer_text"] == current
    record_synthetic_capture(name, calls, expected)


@pytest.mark.asyncio
async def test_batch_is_one_logical_user_input_without_duplicate_current_sources():
    fragments = [ChatMessageFragment(message_id=f"synthetic-source-{index}", content=text, timestamp=1791158400 + index)
                 for index, text in enumerate(["Salam", "bghit pantalon", "noir", "taille 32"], 1)]
    req = request([history("CUSTOMER", "previous synthetic question", 1),
                   history("AI", "previous accepted synthetic reply", 2)], "Salam", message_fragments=fragments)
    _, calls = await capture_turn(req)
    contents = calls[0]["contents"]
    assert len(contents) == 3
    assert contents[-1]["role"] == "user"
    parts = contents[-1]["parts"]
    assert len(parts) == 9
    assert [parts[index]["text"] for index in (2, 4, 6, 8)] == [fragment.content for fragment in fragments]
    headers = [json.loads(parts[index]["text"].removeprefix("CUSTOMER_FRAGMENT ")) for index in (1, 3, 5, 7)]
    assert [header["sequence"] for header in headers] == [1, 2, 3, 4]
    assert [header["message_id"] for header in headers] == [fragment.message_id for fragment in fragments]
    assert all(fragment.content not in [part["text"] for content in contents[:-1] for part in content["parts"]]
               for fragment in fragments)
    record_synthetic_capture("four_fragment_batch", calls)


@pytest.mark.asyncio
async def test_authoritative_single_fragment_preserves_all_16000_characters():
    content = "synthetic catalogue question " + "a" * (16000 - len("synthetic catalogue question "))
    fragment = ChatMessageFragment(message_id="synthetic-single-source", content=content, timestamp=1791158400)
    req = request([], content, message_fragments=[fragment])
    assert len(req.message) == 4000  # Legacy field remains backward compatible.
    _, calls = await capture_turn(req)
    assert calls[0]["contents"][-1]["parts"][2]["text"] == content
    assert len(calls[0]["contents"][-1]["parts"][2]["text"]) == 16000
    record_synthetic_capture("single_fragment_16000", calls)


@pytest.mark.asyncio
async def test_long_conversation_retains_twenty_recent_messages_and_loses_old_fact():
    all_rows = [history("CUSTOMER", "SYNTHETIC_OLD_CITY_MARRAKECH", 0)]
    all_rows.extend(history("AI" if index % 2 else "CUSTOMER", f"SYNTHETIC_RECENT_{index:02d}", index)
                    for index in range(1, 40))
    with pytest.raises(ValidationError):
        request(all_rows, "واش التوصيل عندي شحال؟")
    _, calls = await capture_turn(request(all_rows[-20:], "واش التوصيل عندي شحال؟"))
    contents = calls[0]["contents"]
    assert len(contents) == 21
    assert [item["parts"][0]["text"] for item in contents[:-1]] == [row["content"] for row in all_rows[-20:]]
    assert "SYNTHETIC_OLD_CITY_MARRAKECH" not in json.dumps(contents)
    record_synthetic_capture("long_conversation_twenty_recent", calls,
                             "Old city is absent; contextual recall beyond retained messages is not guaranteed")


@pytest.mark.asyncio
async def test_f_distinct_sellers_conversations_and_whatsapp_sessions_do_not_share_context():
    calls_by_scope = {}
    for seller, conversation, sentinel in [
        (SELLER_A, CONVERSATION_A, "SYNTHETIC_PRODUCT_X"),
        (SELLER_A, CONVERSATION_B, "SYNTHETIC_PRODUCT_Y"),
        (SELLER_B, CONVERSATION_A, "SYNTHETIC_PRODUCT_Z"),
    ]:
        req = request([history("CUSTOMER", sentinel, 1)], "واش كاين بالكحل؟",
                      seller_id=seller, conversation_id=conversation)
        _, calls = await capture_turn(req)
        raw_input = json.dumps(calls[0]["contents"])
        assert sentinel in raw_input
        for other in {"SYNTHETIC_PRODUCT_X", "SYNTHETIC_PRODUCT_Y", "SYNTHETIC_PRODUCT_Z"} - {sentinel}:
            assert other not in raw_input
        key = main.get_secure_session_key(seller, PARTICIPANT, "INSTAGRAM", conversation)
        calls_by_scope[key] = calls
        assert key != main.get_secure_session_key(seller, PARTICIPANT, "WHATSAPP")
    assert len(calls_by_scope) == 3
    record_synthetic_capture("F_separate_owned_contexts", calls_by_scope)


@pytest.mark.asyncio
async def test_current_catalog_overrides_old_conversation_price_and_stock_in_system_rules():
    rows = [history("CUSTOMER", "Nike Air Max 270", 1),
            history("AI", "Ancien prix synthétique: 100 MAD; ancien stock: 5", 2)]
    _, calls = await capture_turn(request(rows, "il est encore disponible ?"))
    contents, system = calls[0]["contents"], calls[0]["config"]["system_instruction"]
    assert "ancien stock: 5" in contents[1]["parts"][0]["text"]
    assert '"stock": 0' in system and '"price": "150 MAD"' in system
    assert "Ground all prices, models, specs, and image URLs strictly on this catalog" in system
    assert "Prices and stock come from the current catalog/tool response" in system
    record_synthetic_capture("current_catalog_versus_old_history", calls)


@pytest.mark.asyncio
async def test_confirmed_owned_order_context_and_bounded_merchant_prompt_reach_system():
    orders = 'CMD-900001 | CONFIRMED | 1x SYNTHETIC_PRODUCT | PRODUCT_NAMES=["SYNTHETIC_PRODUCT"]'
    req = request([], "synthetic catalogue question", custom_prompt="RULE_" * 1000)
    assert len(req.custom_prompt) == 4000
    _, calls = await capture_turn(req, active_orders=orders)
    system = calls[0]["config"]["system_instruction"]
    assert orders in system
    assert req.custom_prompt in system
    assert "Internal technical order references" in system
    assert "With multiple CONFIRMED orders" in system
    record_synthetic_capture("owned_order_and_merchant_context", calls)


@pytest.mark.parametrize("field,values", [
    ("history", [dict(role="CUSTOMER", content="a" * 16001)]),
    ("history", [dict(role="SYSTEM", content="synthetic invalid role")]),
    ("message_fragments", [dict(message_id="synthetic", content="a" * 16001, timestamp=1)]),
    ("message_fragments", [dict(message_id=str(index), content="synthetic", timestamp=index) for index in range(51)]),
])
def test_context_input_size_and_role_bounds_are_enforced(field, values):
    with pytest.raises(ValidationError):
        request([], "synthetic current", **{field: values})


@pytest.mark.parametrize("value", ["2026-10-05T00:00:00", "private timestamp sentinel", "private\nfield"])
def test_history_timestamp_rejects_unzoned_and_arbitrary_values(value):
    with pytest.raises(ValidationError):
        ChatHistoryMessage(role="AI", content="synthetic", createdAt=value)


def test_history_timestamp_is_optional_and_normalized_to_utc():
    assert ChatHistoryMessage(role="HUMAN", content="synthetic").createdAt is None
    parsed = ChatHistoryMessage(role="HUMAN", content="synthetic", createdAt="2026-10-05T01:00:00+01:00")
    assert parsed.createdAt.isoformat() == "2026-10-05T00:00:00+00:00"


@pytest.mark.asyncio
async def test_safe_context_markers_match_exact_input_counts_without_private_text(caplog):
    caplog.set_level(logging.INFO)
    rows = [history("CUSTOMER", "SYNTHETIC_PRIVATE_CUSTOMER", 1),
            history("HUMAN", "SYNTHETIC_PRIVATE_HUMAN", 2), history("AI", "SYNTHETIC_PRIVATE_AI", 3)]
    fragments = [ChatMessageFragment(message_id="private provider message sentinel",
                                     content="synthetic private catalogue question", timestamp=1791158404)]
    req = request(rows, fragments[0].content, message_fragments=fragments,
                  custom_prompt="SYNTHETIC_PRIVATE_PROMPT", seller_name="SYNTHETIC_PRIVATE_NAME")
    _, calls = await capture_turn(req)
    assert "stage=AI_CONTEXT_BUILD_STARTED" in caplog.text
    assert "stage=AI_CONTEXT_HISTORY_LOADED" in caplog.text
    ready = next(record.message for record in caplog.records if "stage=AI_CONTEXT_READY" in record.message)
    assert "history_message_count=3 batch_source_count=1" in ready
    assert "customer_role_count=1 human_role_count=1 ai_role_count=1" in ready
    assert f"history_character_count={sum(len(row['content']) for row in rows)}" in ready
    assert "oldest_message_timestamp=2026-10-05T00:00:01Z" in ready
    assert "newest_history_timestamp=2026-10-05T00:00:03Z" in ready
    model_text_chars = sum(len(part["text"]) for content in calls[0]["contents"] for part in content["parts"])
    assert f"model_input_text_character_count={model_text_chars}" in ready
    assert f"system_character_count={len(calls[0]['config']['system_instruction'])}" in ready
    assert "estimated_token_count=UNAVAILABLE" in ready
    for sentinel in [PARTICIPANT, "SYNTHETIC_PRIVATE_CUSTOMER", "SYNTHETIC_PRIVATE_HUMAN", "SYNTHETIC_PRIVATE_AI",
                     "SYNTHETIC_PRIVATE_PROMPT", "SYNTHETIC_PRIVATE_NAME", "private provider message sentinel"]:
        assert sentinel not in caplog.text


@pytest.mark.asyncio
async def test_low_signal_context_build_does_not_claim_history_or_model_ready(caplog):
    caplog.set_level(logging.INFO)
    with patch.object(main.gemini_client.aio.models, "generate_content", AsyncMock()) as sdk:
        await chat_with_agent(request([], "?"))
    sdk.assert_not_awaited()
    assert "stage=AI_CONTEXT_BUILD_STARTED" in caplog.text
    assert "stage=AI_CONTEXT_HISTORY_LOADED" not in caplog.text
    assert "stage=AI_CONTEXT_READY" not in caplog.text


@pytest.mark.asyncio
async def test_context_observability_does_not_cross_concurrent_turns(caplog):
    import asyncio
    caplog.set_level(logging.INFO)
    second_request_id = "ce76c245-0c3e-4192-a4ee-28f789fe7631"
    first = request([history("HUMAN", "SYNTHETIC_PRIVATE_A", 1)], "synthetic catalogue A")
    second = request([history("CUSTOMER", "SYNTHETIC_PRIVATE_B", 1), history("AI", "SYNTHETIC_PRIVATE_B2", 2)],
                     "synthetic catalogue B", seller_id=SELLER_B, conversation_id=CONVERSATION_B,
                     request_id=second_request_id)

    async def capture_provider(**kwargs):
        await asyncio.sleep(0)
        return informational_review(kwargs["config"]) or answer()

    with patch.object(main.gemini_client.aio.models, "generate_content", AsyncMock(side_effect=capture_provider)), \
         patch("app.main.check_and_increment_daily_quota", AsyncMock()), \
         patch("app.main.ai_provider_slot", synthetic_provider_slot), \
         patch("app.main.get_seller_catalog_context", AsyncMock(return_value=("synthetic catalog", "category", []))), \
         patch("app.main.get_active_orders_context", AsyncMock(return_value=None)):
        await asyncio.gather(chat_with_agent(first), chat_with_agent(second))
    ready = [record.message for record in caplog.records if "stage=AI_CONTEXT_READY" in record.message]
    assert len(ready) == 4
    assert sum("invocation=2" in line for line in ready) == 2
    first_ready = next(line for line in ready if f"request_id={REQUEST}" in line and "invocation=1" in line)
    second_ready = next(line for line in ready if f"request_id={second_request_id}" in line and "invocation=1" in line)
    assert f"seller_id={SELLER_A} conversation_id={CONVERSATION_A}" in first_ready
    assert "history_message_count=1" in first_ready and "human_role_count=1" in first_ready
    assert f"seller_id={SELLER_B} conversation_id={CONVERSATION_B}" in second_ready
    assert "history_message_count=2" in second_ready and "human_role_count=0" in second_ready
    assert "SYNTHETIC_PRIVATE" not in caplog.text


@pytest.mark.asyncio
async def test_tool_followup_marks_every_real_model_bound_input_ready(caplog):
    caplog.set_level(logging.INFO)
    calls = []
    tool_response = NS(candidates=[NS(content=NS(role="model", parts=[NS(
        text=None, function_call=NS(name="search_store", args={"search_query": "Nike Air Max 270"}))]))])
    # SQL/tool rows carry a numeric price; the compact system catalog formats MAD.
    tool_catalog = [dict(product, price=150) for product in CATALOG]

    async def capture_provider(*, model, contents, config):
        calls.append({"model": model, "contents": serialize(copy.deepcopy(contents)), "config": serialize(config)})
        return informational_review(config) or (tool_response if len(calls) == 1 else answer("Synthetic current stock is unavailable"))

    with patch.object(main.gemini_client.aio.models, "generate_content", AsyncMock(side_effect=capture_provider)), \
         patch("app.main.check_and_increment_daily_quota", AsyncMock()), \
         patch("app.main.ai_provider_slot", synthetic_provider_slot), \
         patch("app.main.get_seller_catalog_context", AsyncMock(return_value=(None, "chaussures", []))), \
         patch("app.main.get_active_orders_context", AsyncMock(return_value=None)), \
         patch("app.main.vector_db.search_store_products", AsyncMock(return_value=tool_catalog)), \
         patch("app.main.redis_store.set_value", AsyncMock()):
        await chat_with_agent(request([history("CUSTOMER", "Nike Air Max 270", 1)], "واش كاينة بالكحل؟"))
    assert len(calls) == 3
    assert [item["role"] for item in calls[1]["contents"]] == ["user", "user", "model", "user"]
    response_body = calls[1]["contents"][-1]["parts"][0]["function_response"]["response"]["result"]
    assert "Nike Air Max 270" in response_body
    assert "150MAD" in response_body and "MAD MAD" not in response_body
    assert "OutOfStock" in response_body and "stock: 0" in response_body
    ready = [record.message for record in caplog.records if "stage=AI_CONTEXT_READY" in record.message]
    assert len(ready) == 3 and all(f"invocation={index}" in line for index, line in enumerate(ready, 1))
    record_synthetic_capture("tool_followup_current_catalog", calls)


@pytest.mark.asyncio
async def test_backup_preserves_seller_sides_and_current_fragment_parts_without_network():
    contents = [main.types.Content(role="user", parts=[main.types.Part(text="SYNTHETIC_CUSTOMER")]),
                main.types.Content(role="model", parts=[main.types.Part(text="SYNTHETIC_HUMAN")]),
                main.types.Content(role="model", parts=[main.types.Part(text="SYNTHETIC_AI")]),
                main.types.Content(role="user", parts=[main.types.Part(text="SYNTHETIC_FRAGMENT_1"),
                                                       main.types.Part(text="SYNTHETIC_FRAGMENT_2")])]
    config = main.types.GenerateContentConfig(system_instruction="SYNTHETIC_SYSTEM", max_output_tokens=4096)
    provider_response = NS(raise_for_status=lambda: None,
                           json=lambda: {"choices": [{"message": {"content": "SYNTHETIC_BACKUP_REPLY"}}]})
    with patch.dict(os.environ, {"BACKUP_LLM_URL": "http://127.0.0.1:9/synthetic", "BACKUP_LLM_API_KEY": ""}), \
         patch("app.main.http_post", AsyncMock(return_value=provider_response)) as post, \
         patch("app.main.ai_provider_slot", synthetic_provider_slot):
        await main.call_backup_llm(contents, config)
    body = post.call_args.kwargs["json"]
    assert [item["role"] for item in body["messages"]] == ["system", "user", "assistant", "assistant", "user"]
    assert body["messages"][-1]["content"] == "SYNTHETIC_FRAGMENT_1\nSYNTHETIC_FRAGMENT_2"
    assert body["messages"][2]["content"] == "SYNTHETIC_HUMAN"
    assert body["messages"][0]["content"] == "SYNTHETIC_SYSTEM"
