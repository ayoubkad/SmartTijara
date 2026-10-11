"""A WhatsApp order uses its source epoch, never a model-supplied replacement."""
from contextlib import ExitStack
from types import SimpleNamespace as NS
from unittest.mock import AsyncMock, patch

import pytest
from pydantic import ValidationError

from app import main
from app.chat_worker import ChatWorker
from test_customer_context_wa import PHONE, buffered
from test_instagram_context import SELLER_A, CONVERSATION_A
from test_checkout_context import PRODUCT, CHECKOUT, REQUEST, context, wire_response


def receipt():
    return {"id": "d5040b1f-b5c2-4dbf-9fe7-5c5079a9dd10", "orderNumber": "CMD-000042",
            "status": "CONFIRMED", "duplicate": False, "sellerId": SELLER_A, "conversationId": CONVERSATION_A}


@pytest.mark.parametrize("epoch", [True, False, -1, "7", 7.0, {}])
@pytest.mark.parametrize("model", ["request", "buffered"])
def test_epoch_requires_actual_nonnegative_integer_in_both_source_models(epoch, model):
    with pytest.raises(ValidationError):
        if model == "request":
            main.ChatRequest(seller_id=SELLER_A, user_id=PHONE, message="Synthetic", ai_epoch=epoch)
        else:
            main.BufferedMessage(**dict(buffered().model_dump(), ai_epoch=epoch))


@pytest.mark.asyncio
@pytest.mark.parametrize("epoch", [True, False, -1, "7", 7.0, {}])
async def test_invalid_epoch_is_business_rejection_without_order_submission(epoch):
    with patch.object(main, "http_post", AsyncMock()) as post:
        result = await main.submit_order_to_gateway(SELLER_A, CONVERSATION_A, PHONE, "synthetic-source",
            "Synthetic", PHONE, "Synthetic", "Synthetic", items=[{"product_id": PRODUCT, "quantity": 1}], ai_epoch=epoch)
    assert result.outcome == "BUSINESS_REJECTION" and result.rejection_code == "CHECKOUT_STATE_CHANGED"
    post.assert_not_awaited()


@pytest.mark.asyncio
@pytest.mark.parametrize("epoch", [None, 0, 7])
async def test_epoch_http_field_is_optional_and_zero_is_preserved(epoch):
    with patch.object(main, "http_post", AsyncMock(return_value=wire_response(201, receipt()))) as post:
        result = await main.submit_order_to_gateway(SELLER_A, CONVERSATION_A, PHONE, "synthetic-source",
            "Synthetic", PHONE, "Synthetic", "Synthetic", items=[{"product_id": PRODUCT, "quantity": 1}], ai_epoch=epoch)
    payload = post.call_args.kwargs["json"]
    assert ("aiEpoch" in payload) == (epoch is not None)
    if epoch is not None:
        assert payload["aiEpoch"] == epoch
    assert result.outcome == "SUCCESS"
    post.assert_awaited_once()


@pytest.mark.asyncio
async def test_instagram_uses_existing_checkout_proof_without_whatsapp_epoch():
    canonical = context()["orderCommand"]
    with patch.object(main, "http_post", AsyncMock(return_value=wire_response(201, receipt()))) as post:
        result = await main.submit_order_to_gateway(SELLER_A, CONVERSATION_A, "123456789012345678901234567890", "synthetic-source",
            "Synthetic", PHONE, "Synthetic", "Synthetic", channel="INSTAGRAM", checkout_id=CHECKOUT,
            request_id=REQUEST, checkout_command=canonical, ai_epoch=7)
    payload = post.call_args.kwargs["json"]
    assert "aiEpoch" not in payload and payload["checkoutId"] == CHECKOUT and payload["requestId"] == REQUEST
    assert payload["idempotencyKey"] == "checkout:" + CHECKOUT and result.outcome == "SUCCESS"


@pytest.mark.asyncio
@pytest.mark.parametrize("epochs", [[7, 8], [7, None], [7, True]])
async def test_mixed_source_epochs_cannot_become_one_checkout_command(epochs):
    call = NS(name="submit_order", args={"product_name": "Synthetic product", "quantity": 1, "ai_epoch": 999})
    fragments = [NS(ai_epoch=epoch) for epoch in epochs]
    with patch.object(main, "resolve_and_anchor_order_items", AsyncMock()) as catalog, \
         patch.object(main, "submit_order_to_gateway", AsyncMock()) as submit:
        result = await main.invoke_order_tools_to_gateway([call], seller_id=SELLER_A, conversation_id=CONVERSATION_A,
            user_id=PHONE, message_id="synthetic-source", session_key="synthetic-session", message_fragments=fragments)
    assert result.rejection_code == "CHECKOUT_STATE_CHANGED"
    catalog.assert_not_awaited(); submit.assert_not_awaited()


@pytest.mark.asyncio
@pytest.mark.parametrize("size", [1, 2])
async def test_worker_single_and_batch_keep_source_epoch_through_order_http_payload(size):
    worker = ChatWorker()
    messages = [buffered(index).model_copy(update={"ai_epoch": 7, "conversation_id": CONVERSATION_A}) for index in range(size)]
    args = {"delivery_name": "Synthetic recipient", "delivery_phone": PHONE, "city": "Synthetic city",
            "address": "Synthetic address", "items": [{"product_id": PRODUCT, "quantity": 1}],
            "ai_epoch": 999, "aiEpoch": 999}
    args["confirmation"] = dict(intent="CONFIRM_ORDER", explicit_approval=True, requested_changes=False, ambiguous=False)
    model_response = NS(candidates=[NS(content=NS(role="model", parts=[NS(text=None,
                        function_call=NS(name="submit_order", args=args))]))])
    summary = {"id": CONVERSATION_A, "channel": "WHATSAPP", "status": "AI_HANDLING", "customerPhone": PHONE}
    ack = NS(raise_for_status=lambda: None, status_code=200, headers={"X-SmartTijara-Reply-Outcome": "SENT"})
    with ExitStack() as stack:
        def stub(target, value=None):
            return stack.enter_context(patch(target, AsyncMock(return_value=value)))
        stub("app.main.get_seller_catalog_context", ("Synthetic catalog", "Synthetic", []))
        stub("app.main.get_active_orders_context")
        stub("app.main.redis_store.get_history", [])
        stub("app.main.postgres_db.get_products_by_ids", [{"id": PRODUCT, "name": "Synthetic product", "price": 10}])
        model = stub("app.main.call_gemini_with_retry", model_response)
        order = stub("app.main.http_post", wire_response(201, receipt()))
        stack.enter_context(patch("app.main.get_langfuse", return_value=None))
        stack.enter_context(patch.object(worker, "_log_customer_message_to_gateway", AsyncMock()))
        stack.enter_context(patch.object(worker, "_upsert_conversation", AsyncMock(return_value=summary)))
        stack.enter_context(patch.object(worker, "_fetch_custom_prompt", AsyncMock(return_value="")))
        stack.enter_context(patch.object(worker, "_whatsapp_epoch_current", AsyncMock(return_value=True)))
        stack.enter_context(patch.object(worker, "_post", AsyncMock(return_value=ack)))
        await worker._execute_batch([message.model_dump_json() for message in reversed(messages)])
    model.assert_awaited_once(); order.assert_awaited_once()
    payload = order.call_args.kwargs["json"]
    assert payload["aiEpoch"] == 7 and payload["conversationId"] == CONVERSATION_A
    assert payload["sellerId"] == SELLER_A and payload["items"][0]["productId"] == PRODUCT
    assert "sourceMessageId" not in payload  # Existing WhatsApp idempotency shape is preserved.
    assert payload["idempotencyKey"]
