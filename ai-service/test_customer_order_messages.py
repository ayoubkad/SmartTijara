"""Customer presentation boundaries must not change internal order identity."""
from contextlib import ExitStack
import json
from types import SimpleNamespace as NS
from unittest.mock import AsyncMock, MagicMock, patch

import pytest

from app.customer_messages import sanitize_customer_message, CUSTOMER_ORDER_REPLY_FALLBACK
from app.conversation_intent import clarification, guard_tool
from app.main import (
    BufferedMessage, ChatRequest, amend_order_to_gateway, chat_with_agent,
    chat_with_agent_batch, get_system_prompt, parse_agent_reply, submit_order_to_gateway,
)
from app.chat_worker import chat_worker


SELLER = "c4865f58-17cb-4fb8-a236-8eee3374adef"
CONVERSATION = "44cfdd4f-5bd9-4e38-9fa5-7346bcebc2df"
PRODUCT = "dfc1efb4-28b9-42b0-804d-9971f96ec441"
ORDER = "CMD-000069"


@pytest.fixture(autouse=True)
def known_public_fixture_media():
    # This suite tests text boundaries, not URL validation. No DNS or network
    # access is needed to retain a controlled media fixture.
    with patch("app.main.is_safe_public_https_url", return_value=True):
        yield


def order_context(number, names):
    return f"{number} | CONFIRMED | " + ", ".join("1x " + name for name in names) + " | PRODUCT_NAMES=" + json.dumps(names)


def model_response(text=None, tool=None, args=None):
    part = NS(function_call=NS(name=tool, args=args) if tool else None, text=text)
    return NS(candidates=[NS(content=NS(role="model", parts=[part]))])


@pytest.mark.parametrize("raw,expected", [
    ("Votre commande CMD-000069 a été modifiée.", "Votre commande a été modifiée."),
    ("تم تعديل الطلب ديالك CMD-000069 بنجاح.", "تم تعديل الطلب ديالك بنجاح."),
    ("Votre commande (#cmd-000069) est confirmée.", "Votre commande est confirmée."),
    ("Votre commande n° CMD-000069 est annulée.", "Votre commande est annulée."),
    ("Votre commande **CMD-000069** est confirmée. **2x SSD**", "Votre commande est confirmée. **2x SSD**"),
    ("Votre commande `CMD-000069` est confirmée.", "Votre commande est confirmée."),
    ("الطلبية CMD-PENDING قيد المعالجة.", "الطلبية قيد المعالجة."),
    ("Votre commande \u200f#CMD-000069\u200e est prête.", "Votre commande est prête."),
    ("CMD-000069", CUSTOMER_ORDER_REPLY_FALLBACK),
    ("(#CMD-000069)", CUSTOMER_ORDER_REPLY_FALLBACK),
    ("Votre commande CMD-000069\n• 1x ASUS ROG Zephyrus G14\n• 2x SSD Samsung 980 1TB\nTotal : 18 700 MAD\nTéléphone : +212 7 00 00 00 00",
     "Votre commande\n• 1x ASUS ROG Zephyrus G14\n• 2x SSD Samsung 980 1TB\nTotal : 18 700 MAD\nTéléphone : +212 7 00 00 00 00"),
])
def test_customer_reference_removal_preserves_human_wording_and_order_details(raw, expected):
    assert sanitize_customer_message(raw) == expected


@pytest.mark.parametrize("raw", [
    "Produit X-CMD-000069 : 199 MAD", "Produit CMD-000069-X : 199 MAD",
    "Commande spéciale CMD-LAPTOP", "HP Pavilion 15 : **2x** à 18 700 MAD",
    "212658957078", PRODUCT,
])
def test_unrelated_product_identifiers_and_text_are_unchanged(raw):
    assert sanitize_customer_message(raw) == raw


@pytest.mark.parametrize("reference", [
    "_CMD-000069_", "**CMD-000069**", "__CMD-000069__",
    "# CMD-000069", "№ CMD-000069", "\u061cCMD-000069\u061c",
    "\u061c_CMD-000069_\u061c",
])
def test_paired_markup_and_reference_prefixes_leave_other_customer_details_exact(reference):
    text = f"Votre commande {reference} est confirmée. **2x SSD**\nTotal : 18 700 MAD\nTéléphone : +212 7 00 00 00 00\nSKU X-CMD-000069"
    expected = "Votre commande est confirmée. **2x SSD**\nTotal : 18 700 MAD\nTéléphone : +212 7 00 00 00 00\nSKU X-CMD-000069"
    assert sanitize_customer_message(text) == expected
    assert sanitize_customer_message(reference) == CUSTOMER_ORDER_REPLY_FALLBACK


def test_unicode_embedded_sku_is_preserved():
    assert sanitize_customer_message("SKU éCMD-000069") == "SKU éCMD-000069"


@pytest.mark.parametrize("message", [
    "Votre commande CMD-000069 a été créée.",
    "Votre commande CMD-000069 a été modifiée.",
    "SSD ajouté à votre commande CMD-000069.",
    "SSD retiré de votre commande CMD-000069.",
    "La quantité de votre commande CMD-000069 est maintenant 2.",
    "Votre commande CMD-000069 est annulée.",
    "Votre commande CMD-000069 est confirmée.",
    "La livraison de votre commande CMD-000069 est confirmée.",
])
@pytest.mark.parametrize("format", ["json", "raw", "fence", "truncated"])
def test_all_order_customer_text_flows_are_filtered_at_parser(message, format):
    payload = json.dumps({"reply_text": message, "product_id": PRODUCT, "media_url": "https://shop.example/photo.jpg", "media_type": "image"})
    raw = {"json": payload, "raw": message, "fence": "```json\n" + payload + "\n```", "truncated": payload[:-1]}[format]
    reply, product_id, media_url, media_type = parse_agent_reply(raw)
    assert "CMD-" not in reply
    assert reply == message.replace(" CMD-000069", "")
    if format != "raw":
        assert product_id == PRODUCT
        assert media_url == "https://shop.example/photo.jpg"
        assert media_type == "image"


def test_prompt_marks_order_ids_as_internal_without_discarding_tool_context():
    prompt = get_system_prompt("Boutique", active_orders_context=order_context(ORDER, ["ASUS ROG Zephyrus G14"]))
    assert ORDER in prompt
    assert "must NEVER appear in final customer text or media captions" in prompt
    assert "ask the customer to choose by order number" not in prompt
    assert "identical carts require further clarification" in prompt


@pytest.mark.parametrize("duplicate", [False, True])
async def test_creation_response_keeps_internal_id_but_no_longer_formats_it_for_customer(duplicate):
    data = {"orderNumber": ORDER, "duplicate": duplicate, "id": "d5040b1f-b5c2-4dbf-9fe7-5c5079a9dd10",
            "sellerId": SELLER, "conversationId": CONVERSATION, "status": "CONFIRMED"}
    response = MagicMock(status_code=200 if duplicate else 201, content=b"json")
    response.json.return_value = data
    with patch("app.main.http_post", new_callable=AsyncMock, return_value=response) as post:
        result = await submit_order_to_gateway(
            seller_id=SELLER, conversation_id=CONVERSATION, user_id="212612345678", message_id="M1",
            delivery_name="Client", delivery_phone="212712345678", city="Casa", address="Centre",
            items=[{"product_id": PRODUCT, "product_name": "ASUS ROG Zephyrus G14", "quantity": 1, "agreed_unit_price": 18700}],
        )
    assert result.outcome == "SUCCESS"
    assert "CMD-" not in result
    assert data["orderNumber"] == ORDER and data["id"] == "d5040b1f-b5c2-4dbf-9fe7-5c5079a9dd10"
    payload = post.call_args.kwargs["json"]
    assert payload["conversationId"] == CONVERSATION
    assert payload["deliveryPhone"] == "212712345678"
    assert payload["items"][0]["productId"] == PRODUCT
    assert payload["idempotencyKey"]


@pytest.mark.parametrize("change", [
    {"desired_items": [{"product_id": PRODUCT, "quantity": 2}]},
    {"desired_items": [{"product_id": PRODUCT, "quantity": 1}, {"product_id": "ssd", "quantity": 1}]},
    {"desired_items": [{"product_id": PRODUCT, "quantity": 1}]},
    {"delivery_phone": "212712345678", "address": "New address"},
])
async def test_amendment_tool_keeps_exact_internal_target_and_complete_response(change):
    data = {"orderNumber": ORDER, "amended": True, "items": [{"productId": PRODUCT, "quantity": 2}], "totalAmount": 18700}
    response = MagicMock(status_code=200)
    response.json.return_value = data
    with patch("app.main.http_post", new_callable=AsyncMock, return_value=response) as post:
        tool_result = await amend_order_to_gateway(SELLER, CONVERSATION, "M2", dict(change, order_number=ORDER))
    assert json.loads(tool_result) == data
    assert post.call_args.kwargs["json"]["orderNumber"] == ORDER
    assert post.call_args.kwargs["json"]["conversationId"] == CONVERSATION
    assert post.call_args.kwargs["json"]["messageId"] == "M2"


def test_unique_full_product_choice_maps_to_internal_order_without_model_guess():
    context = order_context("CMD-000068", ["HP Pavilion 15"]) + "\n" + order_context(ORDER, ["ASUS ROG Zephyrus G14"])
    args = {"order_number": "CMD-000068", "desired_items": [{"product_id": PRODUCT, "quantity": 2}]}
    assert guard_tool("amend_order", args, "bdel quantité f ASUS ROG Zephyrus G14", context) is None
    assert args["order_number"] == ORDER
    assert "CMD-" not in clarification(context)
    assert "ASUS ROG Zephyrus G14" in clarification(context)


@pytest.mark.parametrize("names,text", [
    (["ASUS ROG Zephyrus G14"], "bdel quantité f ASUS"),
    (["ASUS ROG Zephyrus G14"], "bdel quantité f SSD"),
    (["ASUS ROG Zephyrus G14"], "bdel quantité f ASUS ROG Zephyrus G14"),
    (["Smart, X"], "bdel quantité f Smart"),
])
def test_shared_or_partial_product_name_never_resolves_ambiguous_orders(names, text):
    # Both authoritative orders contain the same names; no model-suggested ID
    # can distinguish those orders, even when the customer gives a full name.
    context = order_context("CMD-000068", names) + "\n" + order_context(ORDER, names)
    args = {"order_number": ORDER, "desired_items": [{"product_id": PRODUCT, "quantity": 2}]}
    blocked = guard_tool("amend_order", args, text, context)
    assert blocked and "CMD-" not in blocked and "PRODUCT_NAMES" not in blocked


def test_product_names_with_commas_are_matched_as_whole_names():
    context = order_context("CMD-000068", ["Smart, X"]) + "\n" + order_context(ORDER, ["HP Pavilion 15"])
    assert guard_tool("amend_order", {}, "bdel Smart", context)
    args = {"order_number": ORDER}
    assert guard_tool("amend_order", args, "bdel Smart, X", context) is None
    assert args["order_number"] == "CMD-000068"


def test_historical_explicit_customer_reference_is_accepted_only_internally():
    context = order_context("CMD-000068", ["HP Pavilion 15"]) + "\n" + order_context(ORDER, ["HP Pavilion 15"])
    args = {"order_number": "CMD-000068"}
    assert guard_tool("amend_order", args, "bdel quantité f CMD-000069", context) is None
    assert args["order_number"] == ORDER
    assert "CMD-" not in clarification(context)


@pytest.mark.parametrize("batch", [False, True])
@pytest.mark.parametrize("tool,customer_text", [
    ("submit_order", "bghit nchri ASUS ROG Zephyrus G14"),
    ("amend_order", "bdel quantité f CMD-000069"),
    ("amend_order", "bdel quantité f ASUS ROG Zephyrus G14"),
])
async def test_single_and_batch_tool_calls_keep_id_while_final_response_hides_it(batch, tool, customer_text):
    from app import main
    from app.checkout_context import order_outcome
    from whatsapp_test_support import approved_purchase_transport
    from test_whatsapp_purchase import decision
    args = {"order_number": ORDER, "desired_items": [{"product_id": PRODUCT, "quantity": 2}]} if tool == "amend_order" else {
        "delivery_name": "Client", "delivery_phone": "212712345678", "city": "Casa", "address": "Centre",
        "items": [{"product_id": PRODUCT, "product_name": "ASUS ROG Zephyrus G14", "quantity": 1}],
        "confirmation": dict(intent="CONFIRM_ORDER", explicit_approval=True, requested_changes=False, ambiguous=False),
    }
    raw_reply = json.dumps({"reply_text": f"تم تعديل الطلب ديالك {ORDER} بنجاح. المجموع: 18 700 MAD"})
    with ExitStack() as stack:
        def mock(name, **kwargs):
            return stack.enter_context(patch("app.main." + name, new_callable=AsyncMock, **kwargs))
        llm = mock("call_gemini_with_retry", side_effect=[model_response(tool=tool, args=args), model_response(text=raw_reply)])
        mock("get_seller_catalog_context", return_value=("ASUS ROG Zephyrus G14", "pc", [{"id": PRODUCT, "name": "ASUS ROG Zephyrus G14", "price": 18700}]))
        context = order_context(ORDER, ["ASUS ROG Zephyrus G14"])
        if "CMD-" not in customer_text and tool == "amend_order":
            context = order_context("CMD-000068", ["HP Pavilion 15"]) + "\n" + context
            args["order_number"] = "CMD-000068"  # Model guessed the wrong order.
        mock("get_active_orders_context", return_value=context)
        mock("redis_store.get_history", return_value=[])
        mock("redis_store.get_value", return_value=None)
        mock("redis_store.set_value")
        mock("postgres_db.get_products_by_ids", return_value=[{"id": PRODUCT, "name": "ASUS ROG Zephyrus G14", "price": 18700}])
        receipt = dict(id="d5040b1f-b5c2-4dbf-9fe7-5c5079a9dd10", orderNumber=ORDER,
                       sellerId=SELLER, conversationId=CONVERSATION, status="CONFIRMED", duplicate=False)
        success = order_outcome("SUCCESS", receipt=receipt, channel="WHATSAPP")
        submit = mock("submit_order_to_gateway", return_value=success)
        amend = mock("amend_order_to_gateway", return_value=json.dumps({"orderNumber": ORDER, "amended": True}))
        if tool == "submit_order":
            # Completion after source-bound approval; a selection alone cannot authorize.
            stack.enter_context(approved_purchase_transport(args["items"],
                [{"id": PRODUCT, "name": "ASUS ROG Zephyrus G14", "price": 18700}], args, initial_delivery={}))
            customer_text = "Client, Casa, Centre, 212712345678"
            llm.side_effect = [model_response(tool=tool, args=args), decision("CONTINUE")]
        if batch:
            message = BufferedMessage(type="text", content=customer_text, timestamp=1000, seller_id=SELLER,
                                      sender_phone="212612345678", message_id="M2")
            result = await main.chat_with_agent_batch([message], SELLER, "212612345678", conversation_id=CONVERSATION)
        else:
            result = await main.chat_with_agent(ChatRequest(seller_id=SELLER, user_id="212612345678", message=customer_text,
                                                       conversation_id=CONVERSATION, message_id="M2"))
    assert "CMD-" not in result["agent_reply"]
    if tool == "amend_order":
        assert "18 700 MAD" in result["agent_reply"]
        amend.assert_awaited_once()
        assert amend.call_args.args[-1]["order_number"] == ORDER
        assert ORDER in str(llm.call_args_list[-1].kwargs["contents"][-1].parts[0].function_response.response)
        submit.assert_not_awaited()
    else:
        submit.assert_awaited_once()
        assert result["agent_reply"] == str(success)
        assert submit.await_args.kwargs["purchase_context"]["status"] == "APPROVED"
        assert success.receipt["orderNumber"] == ORDER


@pytest.mark.parametrize("batch", [False, True])
@pytest.mark.parametrize("legacy_json", [False, True])
async def test_worker_filters_final_mock_text_and_media_caption_but_keeps_customer_history(batch, legacy_json):
    messages = [BufferedMessage(type="text", content="bdel CMD-000069", timestamp=1000, seller_id=SELLER,
                                sender_phone="212612345678", message_id="M1")]
    if batch:
        messages.append(BufferedMessage(type="text", content="quantité 2", timestamp=1001, seller_id=SELLER,
                                        sender_phone="212612345678", message_id="M2"))
    text = "Votre commande CMD-000069 a été modifiée. Total : 18 700 MAD"
    data = {"agent_reply": text, "media_url": "https://shop.example/photo.jpg", "media_type": "image"}
    if legacy_json:
        data = {"agent_reply": json.dumps({"reply_text": text, "media_url": "https://shop.example/photo.jpg", "media_type": "image"})}
    with patch.object(chat_worker, "_upsert_conversation", new_callable=AsyncMock, return_value={"id": CONVERSATION, "status": "AI_HANDLING"}), \
         patch.object(chat_worker, "_fetch_custom_prompt", new_callable=AsyncMock, return_value=""), \
         patch("app.main.chat_with_agent", new_callable=AsyncMock, return_value=data), \
         patch("app.main.chat_with_agent_batch", new_callable=AsyncMock, return_value=data), \
         patch.object(chat_worker, "_post", new_callable=AsyncMock, return_value=MagicMock(status_code=200)) as post, \
         patch.object(chat_worker, "redis", new_callable=MagicMock):
        await chat_worker._execute_batch([message.model_dump_json() for message in messages])
    send = [call.kwargs["json"] for call in post.call_args_list if call.args[0].endswith("/send-reply")]
    assert len(send) == 1
    assert send[0]["agentReply"] == text.replace(" CMD-000069", "")
    assert send[0]["mediaUrl"] == "https://shop.example/photo.jpg"
    assert send[0]["sourceMessageId"] == messages[-1].message_id
    history = [call.kwargs["json"] for call in post.call_args_list if call.args[0].endswith("/log-message")]
    assert len(history) == len(messages)
    assert "CMD-000069" in str(history[0])
