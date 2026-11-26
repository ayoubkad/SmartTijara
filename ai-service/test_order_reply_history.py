"""Canonical order replies keep the customer's language through real call sites."""
from contextlib import ExitStack
from types import SimpleNamespace as NS
from unittest.mock import AsyncMock, patch

import pytest

from app import main
from app.channel_capabilities import order_reply_language
from test_wa_purchase_support import install_approved_wa_purchase


SELLER = "c4865f58-17cb-4fb8-a236-8eee3374adef"
CONVERSATION = "44cfdd4f-5bd9-4e38-9fa5-7346bcebc2df"
PRODUCT = "dfc1efb4-28b9-42b0-804d-9971f96ec441"
PHONE = "212600000123"


@pytest.fixture(autouse=True)
async def seed_database():
    # This suite uses only synthetic, intercepted model/catalog/order responses.
    yield


@pytest.mark.asyncio
@pytest.mark.parametrize("batch", [False, True])
@pytest.mark.parametrize("language,prior_customer,merchant_text", [
    ("fr", "Bonjour, je voudrais commander ce produit.", "Hello, please provide delivery details."),
    ("en", "Hello, I would like to order this item.", "Bonjour, merci de préciser les coordonnées."),
])
@pytest.mark.parametrize("fragments", [
    ["2", "212600000001"],
    ["Alex Morgan", "Jordan Avery"],
    ["Casablanca", "42 Atlas Avenue"],
], ids=["numeric", "name", "address"])
@pytest.mark.parametrize("accepted", [False, True], ids=["rejection", "confirmation"])
async def test_whatsapp_order_reply_uses_loaded_customer_history_after_checkout_fragments(
        batch, language, prior_customer, merchant_text, fragments, accepted):
    texts = fragments if batch else fragments[-1:]
    messages = [main.BufferedMessage(type="text", content=text, timestamp=1000 + index,
                seller_id=SELLER, sender_phone=PHONE, message_id="synthetic-source-" + str(index),
                conversation_id=CONVERSATION, ai_epoch=1)
                for index, text in enumerate(texts)]
    history = [main.types.Content(role="user", parts=[main.types.Part(text=prior_customer)]),
               main.types.Content(role="model", parts=[main.types.Part(text=merchant_text)])] + [
               main.types.Content(role="user", parts=[main.types.Part(text=text)]) for text in texts]
    args = {"delivery_name": "Synthetic Recipient", "delivery_phone": "212600000001",
            "city": "Synthetic City", "address": "Synthetic Address",
            "items": [{"product_id": PRODUCT, "product_name": "Synthetic item", "quantity": 2}]}
    args["confirmation"] = dict(intent="CONFIRM_ORDER", explicit_approval=True, requested_changes=False, ambiguous=False)
    model_response = NS(candidates=[NS(content=NS(role="model", parts=[
            NS(function_call=NS(name="submit_order", args=args), text=None)]))])
    body = {"id": "fd7a6ab1-c754-40c0-aad6-c2c6c3df016f", "orderNumber": "CMD-000069",
            "sellerId": SELLER, "conversationId": CONVERSATION,
            "status": "CONFIRMED", "duplicate": False} if accepted else {"code": "INSUFFICIENT_STOCK"}
    response = NS(status_code=201 if accepted else 409, json=lambda **_: body)
    product = {"id": PRODUCT, "name": "Synthetic item", "price": 10}

    with ExitStack() as stack:
        def stub(target, value=None):
            return stack.enter_context(patch(target, AsyncMock(return_value=value)))
        stack.enter_context(patch("app.main.get_langfuse", return_value=None))
        stub("app.main.redis_store.get_history", history)
        stub("app.main.get_seller_catalog_context", ("Synthetic catalog", "Synthetic category", [product]))
        stub("app.main.get_active_orders_context")
        stub("app.main.postgres_db.get_products_by_ids", [product])
        model = stub("app.main.call_gemini_with_retry", model_response)
        post = AsyncMock(return_value=response)
        install_approved_wa_purchase(stack, [product], order_post=post)
        invoke = stack.enter_context(patch("app.main.invoke_order_tools_to_gateway",
                                          wraps=main.invoke_order_tools_to_gateway))
        if batch:
            result = await main.chat_with_agent_batch(messages, SELLER, PHONE, conversation_id=CONVERSATION)
        else:
            result = await main.chat_with_agent(main.ChatRequest(seller_id=SELLER, user_id=PHONE,
                    conversation_id=CONVERSATION, message_id=messages[0].message_id, ai_epoch=1,
                    source_timestamp=1000, message=texts[0]))

    expected = "تسجلات الطلبية ديالك بنجاح!" if accepted else "ما تسجلاتش الطلبية"
    assert expected in result["agent_reply"]
    model.assert_awaited_once()
    post.assert_awaited_once()
    invoke.assert_awaited_once()
    # Seller messages and the current source turn must not become prior customer facts.
    assert invoke.call_args.kwargs["history"] == [{"role": "CUSTOMER", "content": prior_customer}]
    assert order_reply_language(" ".join(texts), invoke.call_args.kwargs["history"]) == language
    model_texts = [part.text for content in model.call_args.kwargs["contents"] for part in content.parts if part.text]
    for text in texts:
        assert model_texts.count(text) == 1
