"""Shared WhatsApp context reaches both real model-input paths, without live IO."""
import json
from contextlib import ExitStack
from types import SimpleNamespace as NS
from unittest.mock import AsyncMock, patch

import pytest

from app import main
from app.chat_worker import ChatWorker
from app.customer_context import build_customer_context
from test_instagram_context import SELLER_A, SELLER_B, CONVERSATION_A, CONVERSATION_B, answer

PHONE = "212600000123"
NAME = "SYNTHETIC_OWNED_CONVERSATION_NAME"


def buffered(index=0):
    return main.BufferedMessage(type="text", content="SYNTHETIC_CATALOG_QUESTION_" + str(index),
                timestamp=1000 + index, seller_id=SELLER_A, sender_phone=PHONE,
                message_id="synthetic-source-" + str(index), customer_name="SYNTHETIC_PROVIDER_EVENT_NAME")


def model_history(messages):
    return [main.types.Content(role="user", parts=[main.types.Part(text="SYNTHETIC_PREVIOUS_CUSTOMER_TURN")]),
            main.types.Content(role="model", parts=[main.types.Part(text="SYNTHETIC_PREVIOUS_SENT_REPLY")])] + [
            main.types.Content(role="user", parts=[main.types.Part(text=message.content)]) for message in messages]


@pytest.mark.asyncio
@pytest.mark.parametrize("size", [1, 2])
async def test_owned_gateway_customer_facts_reach_worker_single_and_batch_model(size):
    worker = ChatWorker()
    messages = [buffered(index) for index in range(size)]
    summary = {"id": CONVERSATION_A, "channel": "WHATSAPP", "status": "AI_HANDLING",
               "customerName": NAME, "customerPhone": PHONE,
               "providerExternalId": "SYNTHETIC_ROUTING_MUST_NOT_ENTER_CONTEXT",
               "access_token": "SYNTHETIC_CREDENTIAL_MUST_NOT_ENTER_CONTEXT",
               "orderCommand": {"deliveryPhone": "SYNTHETIC_UNVALIDATED_CHECKOUT"}}
    reply = NS(raise_for_status=lambda: None, status_code=200, headers={"X-SmartTijara-Reply-Outcome": "SENT"})
    with ExitStack() as stack:
        def stub(target, value=None):
            return stack.enter_context(patch(target, AsyncMock(return_value=value)))
        stub("app.main.get_seller_catalog_context", ("Synthetic catalog", "Synthetic category", []))
        orders = stub("app.main.get_active_orders_context")
        stub("app.main.redis_store.get_history", model_history(messages))
        stack.enter_context(patch("app.main.get_langfuse", return_value=None))
        model = stub("app.main.call_gemini_with_retry", answer())
        order_mutation = stub("app.main.submit_order_to_gateway")
        stack.enter_context(patch.object(worker, "_log_customer_message_to_gateway", AsyncMock()))
        stack.enter_context(patch.object(worker, "_upsert_conversation", AsyncMock(return_value=summary)))
        stack.enter_context(patch.object(worker, "_fetch_custom_prompt", AsyncMock(return_value="SYNTHETIC_SELLER_RULE")))
        dispatch = stack.enter_context(patch.object(worker, "_post", AsyncMock(return_value=reply)))
        await worker._execute_batch([message.model_dump_json() for message in reversed(messages)])
    model.assert_awaited_once()
    orders.assert_awaited_once_with(SELLER_A, CONVERSATION_A, PHONE)
    order_mutation.assert_not_awaited(); dispatch.assert_awaited_once()
    config = model.call_args.kwargs["config"]
    system = config.system_instruction
    assert NAME in system and '"phone": "' + PHONE + '"' in system
    assert "SYNTHETIC_SELLER_RULE" in system
    for unwanted in ("SYNTHETIC_PROVIDER_EVENT_NAME", "SYNTHETIC_ROUTING_MUST_NOT_ENTER_CONTEXT",
                     "SYNTHETIC_CREDENTIAL_MUST_NOT_ENTER_CONTEXT", "SYNTHETIC_UNVALIDATED_CHECKOUT"):
        assert unwanted not in system
    assert "Only the shared checkout/order tool can validate" in system
    input_texts = [part.text for content in model.call_args.kwargs["contents"] for part in content.parts if part.text]
    assert "SYNTHETIC_PREVIOUS_CUSTOMER_TURN" in input_texts
    assert "SYNTHETIC_PREVIOUS_SENT_REPLY" in input_texts
    for message in messages:
        assert input_texts.count(message.content) == 1
    assert dispatch.call_args.kwargs["json"]["phone"] == PHONE
    assert dispatch.call_args.kwargs["json"]["sourceMessageId"] == messages[-1].message_id


@pytest.mark.asyncio
@pytest.mark.parametrize("size", [1, 2])
@pytest.mark.parametrize("mismatch", ["sellerId", "conversationId"])
async def test_single_and_batch_model_input_drop_context_from_other_owner_or_conversation(size, mismatch):
    messages = [buffered(index) for index in range(size)]
    context = build_customer_context(SELLER_A, CONVERSATION_A, "WHATSAPP",
                {"id": CONVERSATION_A, "channel": "WHATSAPP", "customerPhone": PHONE, "customerName": NAME})
    context[mismatch] = SELLER_B if mismatch == "sellerId" else CONVERSATION_B
    with patch("app.main.call_gemini_with_retry", AsyncMock(return_value=answer())) as model, \
         patch("app.main.get_seller_catalog_context", AsyncMock(return_value=("Synthetic catalog", "Synthetic", []))), \
         patch("app.main.get_active_orders_context", AsyncMock()) as orders, \
         patch("app.main.redis_store.get_history", AsyncMock(return_value=[])), \
         patch("app.main.get_langfuse", return_value=None), \
         patch("app.main.submit_order_to_gateway", AsyncMock()) as order_mutation:
        if size == 1:
            result = await main.chat_with_agent(main.ChatRequest(seller_id=SELLER_A, user_id=PHONE,
                    conversation_id=CONVERSATION_A, message_id=messages[0].message_id,
                    message=messages[0].content, customer_context=context))
        else:
            result = await main.chat_with_agent_batch(messages, SELLER_A, PHONE,
                    conversation_id=CONVERSATION_A, customer_context=context)
    assert result["agent_reply"] == "SYNTHETIC_ORACLE_REPLY"
    model.assert_awaited_once(); order_mutation.assert_not_awaited()
    orders.assert_awaited_once_with(SELLER_A, CONVERSATION_A, PHONE)
    system = model.call_args.kwargs["config"].system_instruction
    assert NAME not in system and "<customer_context>" not in system
