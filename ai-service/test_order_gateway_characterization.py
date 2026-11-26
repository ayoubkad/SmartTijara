"""Characterize current order/chat boundaries with synthetic, intercepted IO.

These tests call the public main facades and the real order adapter. Commerce
commit/stock decisions remain gateway responsibilities; no provider, Redis or
database connection is needed by this module.
"""
import asyncio
import base64
import copy
import inspect
import json
from contextlib import ExitStack
from types import SimpleNamespace as NS
from unittest.mock import AsyncMock, patch

import pytest

from app import main
from app.channel_capabilities import OrderToolOutcome
from app.checkout_context import order_outcome
from whatsapp_test_support import approved_purchase_transport


SELLER = "c4865f58-17cb-4fb8-a236-8eee3374adef"
OTHER_SELLER = "a77c1d75-9c7f-4204-b6e1-c6dbd9f2fe10"
CONVERSATION = "44cfdd4f-5bd9-4e38-9fa5-7346bcebc2df"
OTHER_CONVERSATION = "6ea557e4-a66b-4f8e-ab80-b447250d9125"
PRODUCT = "dfc1efb4-28b9-42b0-804d-9971f96ec441"
OTHER_PRODUCT = "eaea54b4-3467-4c4f-bd0f-6a816b4ca5e0"
CHECKOUT = "7f078e60-50e3-42d4-98c9-122ca4c4c7e3"
REQUEST = "670ba47e-7137-4552-9d63-b515b972991d"
PHONE = "212600000123"
APPROVAL = dict(intent="CONFIRM_ORDER", explicit_approval=True, requested_changes=False, ambiguous=False)
PRODUCTS = [dict(id=PRODUCT, name="Synthetic item A", price=10),
            dict(id=OTHER_PRODUCT, name="Synthetic item B", price=20)]
LEGACY_CART_KEY = "e37e8e008d07e8d8bb8cbd2210c38f33aef70be8e6e408f83a459afd03ffcdce"


@pytest.fixture(autouse=True)
async def seed_database():
    """Override the global seed fixture: all data in this module is synthetic."""
    yield


@pytest.fixture(autouse=True)
def isolated_semantic_veto():
    """Keep transport/idempotency characterizations isolated from semantic veto policy."""
    with patch.object(main, "review_cart_completeness", AsyncMock(return_value=True)), \
         patch.object(main, "review_informational_reply", AsyncMock(return_value=True)):
        yield


def wire_response(status, body):
    return NS(status_code=status, json=lambda **kwargs: body)


def receipt(seller=SELLER, conversation=CONVERSATION, duplicate=False):
    return dict(id="d5040b1f-b5c2-4dbf-9fe7-5c5079a9dd10", orderNumber="CMD-000042",
                status="CONFIRMED", sellerId=seller, conversationId=conversation, duplicate=duplicate,
                currency="MAD", totalAmount="1350.00")


def order_args(items=None, decision=None):
    return dict(delivery_name="Synthetic recipient", delivery_phone=PHONE,
                city="Synthetic city", address="Synthetic address",
                items=copy.deepcopy(items if items is not None else [dict(product_id=PRODUCT, quantity=3)]),
                confirmation=copy.deepcopy(APPROVAL if decision is None else decision))


def model_answer(calls=None, **reply):
    parts = [NS(text=None, function_call=NS(name=name, args=args)) for name, args in calls] if calls else [
        NS(text=json.dumps(dict(reply_text="Bonjour, voici les informations demandées.", **reply)), function_call=None)]
    return NS(candidates=[NS(content=NS(role="model", parts=parts))])


def history_content(text, role="user"):
    return main.types.Content(role=role, parts=[main.types.Part(text=text)])


def messages_for(texts, seller=SELLER, phone=PHONE, source="source-latest"):
    return [main.BufferedMessage(type="text", content=text, timestamp=1000 + index,
                seller_id=seller, sender_phone=phone,
                message_id=source if index == len(texts) - 1 else "source-older")
            for index, text in enumerate(texts)]


async def chat_entry(batch, *, seller=SELLER, conversation=CONVERSATION, phone=PHONE,
                     source="source-latest", texts=None, messages=None, **request_fields):
    texts = texts or ["Bonjour, utilisez le panier fourni.", "Bonjour, voici les coordonnées de livraison."]
    if batch:
        messages = messages or messages_for(texts, seller, phone, source)
        return await main.chat_with_agent_batch(list(reversed(messages)), seller, phone,
                                              conversation_id=conversation)
    return await main.chat_with_agent(main.ChatRequest(seller_id=seller, user_id=phone,
        conversation_id=conversation, message_id=source, message=texts[-1], **request_fields))


@pytest.fixture
def dependencies():
    async def owned_products(ids, seller, *, strict=False):
        assert seller in {SELLER, OTHER_SELLER}
        assert strict is True
        return [copy.deepcopy(product) for product in PRODUCTS if product["id"] in ids]

    async def accepted(url, **kwargs):
        assert url.endswith("/api/internal/orders")
        command = kwargs["json"]
        return wire_response(201, receipt(command["sellerId"], command["conversationId"]))

    with ExitStack() as stack:
        def stub(owner, name, **kwargs):
            return stack.enter_context(patch.object(owner, name, AsyncMock(**kwargs)))
        stack.enter_context(patch.object(main, "get_langfuse", return_value=None))
        yield NS(
            history=stub(main.redis_store, "get_history", return_value=[]),
            append=stub(main.redis_store, "append_history"),
            memory=stub(main.redis_store, "get_value", side_effect=AssertionError("Unexpected product-memory lookup")),
            set_memory=stub(main.redis_store, "set_value"),
            catalog=stub(main, "get_seller_catalog_context", return_value=("Synthetic catalog", "Synthetic", PRODUCTS)),
            active_orders=stub(main, "get_active_orders_context", return_value=None),
            lookup=stub(main.postgres_db, "get_products_by_ids", side_effect=owned_products),
            pages=stub(main.postgres_db, "get_seller_products", side_effect=AssertionError("Unexpected catalog paging")),
            model=stub(main, "call_gemini_with_retry", return_value=model_answer()),
            post=stub(main, "http_post", side_effect=accepted),
        )


async def submit_cart(items, **changes):
    fields = dict(seller_id=SELLER, conversation_id=CONVERSATION, user_id=PHONE,
        message_id="source-latest", delivery_name="Synthetic recipient", delivery_phone=PHONE,
        city="Synthetic city", address="Synthetic address", items=items)
    fields.update(changes)
    return await main.submit_order_to_gateway(**fields)


def test_submit_order_facade_keeps_existing_signature():
    signature = inspect.signature(main.submit_order_to_gateway)
    expected = ["seller_id", "conversation_id", "user_id", "message_id", "delivery_name", "delivery_phone",
        "city", "address", "product_name", "target_product_id", "quantity", "agreed_unit_price", "items",
        "channel", "checkout_id", "request_id", "checkout_command", "current_text", "history", "custom_prompt",
        "reply_language", "ai_epoch", "purchase_context"]
    assert list(signature.parameters) == expected
    assert all(signature.parameters[name].kind == inspect.Parameter.POSITIONAL_OR_KEYWORD for name in expected[:13])
    assert all(signature.parameters[name].kind == inspect.Parameter.KEYWORD_ONLY for name in expected[13:])
    assert all(signature.parameters[name].default is inspect.Parameter.empty for name in expected[:8])
    assert {name: signature.parameters[name].default for name in expected[8:]} == dict(
        product_name=None, target_product_id=None, quantity=1, agreed_unit_price=None, items=None,
        channel="WHATSAPP", checkout_id=None, request_id=None, checkout_command=None, current_text="",
        history=None, custom_prompt="", reply_language=None, ai_epoch=None, purchase_context=None)
    assert signature.return_annotation == str


@pytest.mark.asyncio
async def test_whatsapp_key_uses_real_payload_and_preserves_reordered_split_and_repeat_carts(dependencies):
    cart = [dict(product_id=PRODUCT, product_name="Synthetic item A", quantity=3, agreed_unit_price=12.5),
            dict(product_id=OTHER_PRODUCT, product_name="Synthetic item B", quantity=2, agreed_unit_price=0)]
    split = [dict(cart[0], quantity=1), dict(cart[0], quantity=2), cart[1]]
    for items in (cart, list(reversed(cart)), split, cart):
        outcome = await submit_cart(copy.deepcopy(items))
        assert outcome.outcome == "SUCCESS"
    payloads = [call.kwargs["json"] for call in dependencies.post.await_args_list]
    assert [payload["idempotencyKey"] for payload in payloads] == [LEGACY_CART_KEY] * 4
    assert [[item["quantity"] for item in payload["items"]] for payload in payloads] == [[3, 2], [2, 3], [1, 2, 2], [3, 2]]
    assert payloads[0] == dict(sellerId=SELLER, conversationId=CONVERSATION, deliveryName="Synthetic recipient",
        deliveryPhone=PHONE, shippingCity="Synthetic city", shippingAddress="Synthetic address",
        city="Synthetic city", address="Synthetic address", idempotencyKey=LEGACY_CART_KEY, source="AI",
        items=[dict(productId=PRODUCT, productName="Synthetic item A", quantity=3, agreedUnitPrice="12.50"),
               dict(productId=OTHER_PRODUCT, productName="Synthetic item B", quantity=2, agreedUnitPrice="0.00")])
    assert all(call.kwargs["timeout"] == 10.0 for call in dependencies.post.await_args_list)


@pytest.mark.asyncio
async def test_whatsapp_key_retains_current_source_owner_quantity_and_price_boundaries(dependencies):
    cart = [dict(product_id=PRODUCT, quantity=3), dict(product_id=OTHER_PRODUCT, quantity=2)]
    variants = [{}, dict(message_id="source-new"), dict(conversation_id=OTHER_CONVERSATION),
                dict(seller_id=OTHER_SELLER), dict(items=[dict(cart[0], quantity=4), cart[1]]),
                dict(items=[dict(cart[0], agreed_unit_price=999), cart[1]], delivery_name="Different recipient",
                     user_id="212600000999", ai_epoch=8)]
    for changes in variants:
        await submit_cart(copy.deepcopy(changes.get("items", cart)), **{key: value for key, value in changes.items() if key != "items"})
    keys = [call.kwargs["json"]["idempotencyKey"] for call in dependencies.post.await_args_list]
    assert keys[0] == keys[-1] == LEGACY_CART_KEY
    assert len(set(keys[:5])) == 5
    assert dependencies.post.await_args_list[-1].kwargs["json"]["aiEpoch"] == 8


@pytest.mark.asyncio
async def test_instagram_command_and_duplicate_receipt_are_authoritative(dependencies):
    command = dict(deliveryName="Gateway recipient", deliveryPhone="212600000999", shippingCity="Gateway city",
        shippingAddress="Gateway address", items=[dict(productId=OTHER_PRODUCT, productName="Gateway item",
        quantity=7, agreedUnitPrice=4.5)], idempotencyKey="checkout:" + CHECKOUT)
    before = copy.deepcopy(command)
    dependencies.post.side_effect = None
    dependencies.post.return_value = wire_response(200, receipt(duplicate=True))
    result = await submit_cart([dict(product_id=PRODUCT, quantity=False)], channel="INSTAGRAM",
        checkout_id=CHECKOUT, request_id=REQUEST, checkout_command=command, ai_epoch=999)
    payload = dependencies.post.call_args.kwargs["json"]
    assert payload == dict(sellerId=SELLER, conversationId=CONVERSATION, **command,
        city="Gateway city", address="Gateway address", source="AI", checkoutId=CHECKOUT,
        requestId=REQUEST, sourceMessageId="source-latest")
    assert command == before
    assert isinstance(result, OrderToolOutcome) and result.outcome == "SUCCESS"
    assert result.receipt == receipt(duplicate=True)
    dependencies.post.assert_awaited_once()


@pytest.mark.asyncio
@pytest.mark.parametrize("item", [
    dict(product_id=PRODUCT, product_name="Aliased item", quantity=2, agreed_unit_price=0),
    dict(productId=PRODUCT, productName="Aliased item", quantity=2, agreedUnitPrice=0),
    dict(id=PRODUCT, name="Aliased item", quantity=2, agreedUnitPrice=0),
    dict(product_id=PRODUCT, productId=OTHER_PRODUCT, id=OTHER_PRODUCT, product_name="Aliased item",
         productName="Ignored alias", name="Ignored name", quantity=2, agreed_unit_price=0, agreedUnitPrice=999),
])
async def test_item_alias_precedence_and_single_item_legacy_fields_reach_http_exactly(item, dependencies):
    await submit_cart([item])
    payload = dependencies.post.call_args.kwargs["json"]
    expected_item = dict(productId=PRODUCT, productName="Aliased item", quantity=2, agreedUnitPrice="0.00")
    assert payload["items"] == [expected_item]
    assert {key: payload[key] for key in expected_item} == expected_item
    assert "sourceMessageId" not in payload and "aiEpoch" not in payload
    dependencies.post.assert_awaited_once()


@pytest.mark.asyncio
async def test_scalar_order_candidate_keeps_legacy_fields_without_catalog_io(dependencies):
    await main.submit_order_to_gateway(SELLER, CONVERSATION, PHONE, "source-latest",
        "Synthetic recipient", PHONE, "Synthetic city", "Synthetic address",
        product_name="Scalar item", target_product_id=PRODUCT, quantity=4, agreed_unit_price=15.75)
    payload = dependencies.post.call_args.kwargs["json"]
    expected_item = dict(productId=PRODUCT, productName="Scalar item", quantity=4, agreedUnitPrice="15.75")
    assert payload["items"] == [expected_item]
    assert {key: payload[key] for key in expected_item} == expected_item
    dependencies.lookup.assert_not_awaited()
    dependencies.pages.assert_not_awaited()


@pytest.mark.asyncio
@pytest.mark.parametrize("changes,reason", [
    (dict(ai_epoch=True), "CHECKOUT_STATE_CHANGED"),
    (dict(ai_epoch=-1), "CHECKOUT_STATE_CHANGED"),
    (dict(items=[None]), "INVALID_PRODUCT"),
    (dict(items=[dict(product_id=PRODUCT, quantity=False, agreed_unit_price=-5)]), "INVALID_QUANTITY"),
    (dict(items=[dict(product_id=PRODUCT, quantity=2, agreed_unit_price=float("nan"))]), "VALIDATION_REJECTED"),
    (dict(channel="INSTAGRAM", checkout_id="invalid", request_id=REQUEST, checkout_command={}), "CHECKOUT_NOT_READY"),
    (dict(channel="INSTAGRAM", checkout_id=CHECKOUT, request_id=REQUEST, checkout_command={}), "CHECKOUT_CONTEXT_INVALID"),
])
async def test_validation_precedence_preserves_rejection_before_network(changes, reason, dependencies):
    # Deliberately invalid quantity also proves epoch validation happens first,
    # and Instagram validates its authoritative command instead of this cart.
    fields = dict(items=[dict(product_id=PRODUCT, quantity=0)])
    fields.update(changes)
    result = await submit_cart(fields.pop("items"), **fields)
    assert result.outcome == "BUSINESS_REJECTION" and result.rejection_code == reason
    dependencies.post.assert_not_awaited()
    dependencies.lookup.assert_not_awaited()


@pytest.mark.asyncio
@pytest.mark.parametrize("field", ["conversation_id", "message_id"])
async def test_missing_idempotency_anchor_still_raises_before_invalid_epoch(field, dependencies):
    with pytest.raises(ValueError, match=field + " is required"):
        await submit_cart([dict(product_id=PRODUCT, quantity=0)], **{field: "  ", "ai_epoch": True})
    dependencies.post.assert_not_awaited()


@pytest.mark.asyncio
async def test_facade_uses_live_gateway_normalization_and_trace_patches(dependencies):
    with patch.object(main, "get_gateway_internal_base_url", return_value="https://gateway.invalid") as base_url, \
         patch.object(main, "normalize_arabic_item_name", return_value="normalized-synthetic-name") as normalize, \
         patch.object(main, "_trace_pipeline") as trace:
        result = await submit_cart([dict(product_name="Raw synthetic name", quantity=2)])
    dependencies.post.assert_awaited_once()
    assert dependencies.post.call_args.args[0] == "https://gateway.invalid/api/internal/orders"
    normalize.assert_called_once_with("Raw synthetic name")
    base_url.assert_called_once()
    trace.assert_called_once_with("ORDER_TOOL_RESULT", result="SUCCESS", reason="NONE", failure_category="NONE",
                                  provider_http_status=201, tool_name="submit_order")
    assert result.outcome == "SUCCESS"


@pytest.mark.asyncio
@pytest.mark.parametrize("batch", [False, True], ids=["single", "batch"])
@pytest.mark.parametrize("decision", [
    dict(intent="REJECT_ORDER", explicit_approval=False, requested_changes=False, ambiguous=False),
    dict(intent="MODIFY_ORDER", explicit_approval=False, requested_changes=True, ambiguous=False),
    dict(intent="UNCLEAR", explicit_approval=False, requested_changes=False, ambiguous=True),
    dict(APPROVAL, explicit_approval="true"),
])
@pytest.mark.parametrize("conflict_first", [False, True])
async def test_conflicting_model_order_decisions_fail_before_lookup_or_post(batch, decision, conflict_first, dependencies):
    calls = [("submit_order", order_args()), ("submit_order_items", order_args(decision=decision))]
    dependencies.model.return_value = model_answer(list(reversed(calls)) if conflict_first else calls)
    result = await chat_entry(batch, texts=["Bonjour, oui confirmez cette commande."])
    assert result["agent_reply"] == main._wa_safe_summary()
    assert result["generation_outcome"] == "SUCCESS"
    dependencies.model.assert_awaited_once()
    dependencies.lookup.assert_not_awaited()
    dependencies.pages.assert_not_awaited()
    dependencies.memory.assert_not_awaited()
    dependencies.post.assert_not_awaited()
    dependencies.append.assert_not_awaited()


@pytest.mark.asyncio
@pytest.mark.parametrize("batch", [False, True], ids=["single", "batch"])
@pytest.mark.parametrize("body,outcome,reason", [
    ({"code": "INSUFFICIENT_STOCK"}, "BUSINESS_REJECTION", "INSUFFICIENT_STOCK"),
    ({"errorCode": "PRICE_CHANGED"}, "BUSINESS_REJECTION", "PRICE_CHANGED"),
    ({"code": "LOCK_TIMEOUT"}, "TRANSIENT_FAILURE", "LOCK_TIMEOUT"),
    ({}, "AMBIGUOUS", None), ({"code": "FUTURE_UNKNOWN_CODE"}, "AMBIGUOUS", None),
    ([], "AMBIGUOUS", None), ("MALFORMED_JSON", "AMBIGUOUS", None),
])
async def test_both_chat_entries_preserve_real_409_outcome_without_model_rewrite(batch, body, outcome, reason, dependencies):
    dependencies.model.return_value = model_answer([("submit_order", order_args())])
    response = wire_response(409, body)
    if body == "MALFORMED_JSON":
        def malformed():
            raise ValueError("Synthetic invalid response")
        response.json = malformed
    dependencies.post.side_effect = None
    dependencies.post.return_value = response
    captured = []
    original = main.submit_order_to_gateway

    async def observed_submit(*args, **kwargs):
        value = await original(*args, **kwargs)
        captured.append(value)
        return value

    with patch.object(main, "submit_order_to_gateway", AsyncMock(side_effect=observed_submit)), \
         approved_purchase_transport(order_args()["items"], PRODUCTS, order_args()):
        result = await chat_entry(batch)
    assert len(captured) == 1 and isinstance(captured[0], OrderToolOutcome)
    assert captured[0].outcome == outcome and captured[0].rejection_code == reason
    assert result["agent_reply"] == str(captured[0])
    assert result["generation_outcome"] == "SUCCESS"
    assert result["media_url"] is None and result["media_type"] is None
    dependencies.model.assert_not_awaited()
    dependencies.post.assert_awaited_once()
    expected_lookups = []
    if reason in {"OUT_OF_STOCK", "INSUFFICIENT_STOCK"}:
        expected_lookups.append((([PRODUCT], SELLER), {"strict": True}))
    assert [(call.args, call.kwargs) for call in dependencies.lookup.await_args_list] == expected_lookups
    dependencies.append.assert_not_awaited()


@pytest.mark.asyncio
@pytest.mark.parametrize("batch", [False, True], ids=["single", "batch"])
async def test_in_flight_order_cancellation_propagates_and_restores_generation_context(batch, dependencies):
    dependencies.model.return_value = model_answer([("submit_order", order_args())])
    post_started = asyncio.Event()
    never_acknowledged = asyncio.Event()
    context_vars = [main._private_channel_turn, main._private_turn_request, main._private_model_calls,
                    main._private_context_request, main._private_history_count, main._ai_call_state]
    restored = []

    async def hanging_post(url, **kwargs):
        assert main._private_context_request.get().seller_id == SELLER
        post_started.set()
        await never_acknowledged.wait()

    async def turn():
        before = [var.get() for var in context_vars]
        try:
            return await chat_entry(batch)
        finally:
            restored.append([var.get() for var in context_vars] == before)

    dependencies.post.side_effect = hanging_post
    with approved_purchase_transport(order_args()["items"], PRODUCTS, order_args()):
        task = asyncio.create_task(turn())
        try:
            await asyncio.wait_for(post_started.wait(), timeout=2)
            task.cancel()
            with pytest.raises(asyncio.CancelledError):
                await task
        finally:
            if not task.done():
                task.cancel()
            await asyncio.gather(task, return_exceptions=True)
    assert restored == [True]
    dependencies.post.assert_awaited_once()
    dependencies.model.assert_not_awaited()
    dependencies.append.assert_not_awaited()


@pytest.mark.asyncio
@pytest.mark.parametrize("batch", [False, True], ids=["single", "batch"])
@pytest.mark.parametrize("media_kind,mime,placeholder", [
    ("image", "image/png", "[صورة]"), ("audio", "audio/ogg", "[رسالة صوتية]"),
])
async def test_multimodal_input_keeps_bytes_and_existing_history_trim_order(batch, media_kind, mime, placeholder, dependencies):
    caption = "SYNTHETIC_CURRENT_MEDIA_CAPTION"
    media_bytes = b"synthetic-media-bytes"
    encoded = base64.b64encode(media_bytes).decode()
    old = [history_content("SYNTHETIC_OLD_" + str(index), "user" if index % 2 else "model") for index in range(23)]
    dependencies.history.return_value = old + [history_content(placeholder)]
    messages = [main.BufferedMessage(type=media_kind, content=caption, timestamp=1000, seller_id=SELLER,
        sender_phone=PHONE, message_id="source-latest", mimetype=mime, **{media_kind + "_base64": encoded})]
    await chat_entry(batch, messages=messages, texts=[caption],
                     **{media_kind + "_base64": encoded, media_kind + "_mimetype": mime})
    contents = dependencies.model.call_args.kwargs["contents"]
    # Preserve the existing distinction: single trims before removing the
    # current tail, whereas batch removes that tail before trimming to 20.
    expected_old = old[-20:] if batch else old[-19:]
    assert contents[:-1] == expected_old
    assert [part.text for part in contents[-1].parts if part.text].count(caption) == 1
    blobs = [part.inline_data for part in contents[-1].parts if part.inline_data]
    assert len(blobs) == 1 and blobs[0].data == media_bytes and blobs[0].mime_type == mime
    dependencies.model.assert_awaited_once()
    dependencies.post.assert_not_awaited()
    dependencies.append.assert_not_awaited()


@pytest.mark.asyncio
async def test_batch_multimodal_fragment_order_survives_unsorted_input(dependencies):
    image = main.BufferedMessage(type="image", content="SYNTHETIC_IMAGE_CAPTION", timestamp=1001,
        seller_id=SELLER, sender_phone=PHONE, message_id="source-image", mimetype="image/png",
        image_base64=base64.b64encode(b"synthetic-image").decode())
    audio = main.BufferedMessage(type="audio", content="SYNTHETIC_AUDIO_CAPTION", timestamp=1002,
        seller_id=SELLER, sender_phone=PHONE, message_id="source-latest", mimetype="audio/ogg",
        audio_base64=base64.b64encode(b"synthetic-audio").decode())
    await chat_entry(True, messages=[image, audio])
    parts = dependencies.model.call_args.kwargs["contents"][-1].parts
    captions = [part.text for part in parts if part.text in {image.content, audio.content}]
    assert captions == [image.content, audio.content]
    assert [part.inline_data.data for part in parts if part.inline_data] == [b"synthetic-image", b"synthetic-audio"]
    dependencies.append.assert_not_awaited()


@pytest.mark.asyncio
async def test_concurrent_single_and_batch_order_turns_keep_owned_context_and_payload(dependencies):
    both_models_entered = asyncio.Event()
    seen = {}
    contexts_before = [main._private_turn_request.get(), main._private_context_request.get(), main._ai_call_state.get()]

    async def concurrent_model(**kwargs):
        req = main._private_context_request.get()
        identity = req.seller_id
        request_id = main._private_turn_request.get()
        seen[identity] = (req.conversation_id, request_id, main._ai_call_state.get())
        if len(seen) == 2:
            both_models_entered.set()
        await asyncio.wait_for(both_models_entered.wait(), timeout=2)
        assert main._private_context_request.get() is req
        assert main._private_turn_request.get() == request_id
        return model_answer([("submit_order", order_args())])

    dependencies.model.side_effect = concurrent_model
    with approved_purchase_transport(order_args()["items"], PRODUCTS, order_args(), initial_delivery={}), \
         patch.object(main, "review_mutation", AsyncMock(return_value=True)):
        first, second = await asyncio.wait_for(asyncio.gather(
            chat_entry(False, seller=SELLER, conversation=CONVERSATION, source="source-single"),
            chat_entry(True, seller=OTHER_SELLER, conversation=OTHER_CONVERSATION, source="source-batch")), timeout=3)
    assert [first["generation_outcome"], second["generation_outcome"]] == ["SUCCESS", "SUCCESS"]
    payloads = {call.kwargs["json"]["sellerId"]: call.kwargs["json"] for call in dependencies.post.await_args_list}
    assert payloads[SELLER]["conversationId"] == CONVERSATION
    assert payloads[OTHER_SELLER]["conversationId"] == OTHER_CONVERSATION
    assert payloads[SELLER]["idempotencyKey"] != payloads[OTHER_SELLER]["idempotencyKey"]
    assert seen[SELLER][1] != seen[OTHER_SELLER][1]
    assert seen[SELLER][2] is not seen[OTHER_SELLER][2]
    assert first["session_key"] != second["session_key"]
    assert [main._private_turn_request.get(), main._private_context_request.get(), main._ai_call_state.get()] == contexts_before
    assert dependencies.post.await_count == dependencies.model.await_count == 2
    assert {(call.args[1]) for call in dependencies.lookup.await_args_list} == {SELLER, OTHER_SELLER}
    dependencies.append.assert_not_awaited()
