"""Synthetic contract regressions; Java remains the commerce transaction owner."""
import json
import logging
from contextlib import nullcontext, asynccontextmanager
from types import SimpleNamespace as NS
from unittest.mock import AsyncMock, MagicMock, patch
import uuid
import time

import httpx
import pytest

from app import main
from app.checkout_context import gateway_failure_outcome, order_outcome
from test_checkout_context import complete_prepare_args, context, wire_response
from test_instagram_ai import SELLER, CONVERSATION, ai_request

PRODUCT = "dfc1efb4-28b9-42b0-804d-9971f96ec441"
OTHER = "eaea54b4-3467-4c4f-bd0f-6a816b4ca5e0"


@pytest.mark.asyncio
@pytest.mark.parametrize("quantity", [0, -1, True, False, 1.0, "2", None, 100])
async def test_invalid_quantity_cannot_be_changed_to_one_or_sent(quantity):
    item = {"product_id": PRODUCT, "quantity": quantity}
    with patch.object(main.postgres_db, "get_seller_products", AsyncMock()) as catalog, \
         patch.object(main.postgres_db, "get_products_by_ids", AsyncMock()) as lookup, \
         patch.object(main, "http_post", AsyncMock()) as post:
        resolved = await main.resolve_and_anchor_order_items(SELLER, [item])
        submitted = await main.submit_order_to_gateway(SELLER, CONVERSATION, "synthetic-user", "synthetic-message",
                                                       "Synthetic", "212600000001", "Synthetic", "Synthetic", items=[item])
    assert resolved["outcome"] == "INVALID_QUANTITY"
    assert submitted.outcome == "BUSINESS_REJECTION" and submitted.rejection_code == "INVALID_QUANTITY"
    catalog.assert_not_awaited(); lookup.assert_not_awaited(); post.assert_not_awaited()


@pytest.mark.asyncio
@pytest.mark.parametrize("price", [None, 130.0, 150.0, 50.0, 0])
async def test_owned_uuid_ignores_catalog_page_limit_and_never_changes_candidate_price(price):
    product = {"id": PRODUCT, "name": "Synthetic product", "price": 130.0}
    with patch.object(main.postgres_db, "get_products_by_ids", AsyncMock(return_value=[product])) as lookup, \
         patch.object(main.postgres_db, "get_seller_products", AsyncMock()) as catalog:
        result = await main.resolve_and_anchor_order_items(SELLER,
                [{"product_id": PRODUCT, "quantity": 2, "agreed_unit_price": price}])
    lookup.assert_awaited_once_with([PRODUCT], SELLER, strict=True)
    catalog.assert_not_awaited()
    assert result["outcome"] == "SUCCESS" and result["items"][0]["agreedUnitPrice"] == (f"{price:.2f}" if price is not None else None)
    assert result["items"][0]["quantity"] == 2 and result["items"][0]["productId"] == PRODUCT


@pytest.mark.asyncio
@pytest.mark.parametrize("price", [None, 130.0, 150.0, 50.0])
async def test_gateway_receives_exact_candidate_price_and_owns_its_rejection(price):
    with patch.object(main, "http_post", AsyncMock(return_value=wire_response(409, {"code": "DISCOUNT_NOT_ALLOWED"}))) as post:
        result = await main.submit_order_to_gateway(SELLER, CONVERSATION, "synthetic-user", "synthetic-message",
                "Synthetic", "212600000001", "Synthetic", "Synthetic",
                items=[{"product_id": PRODUCT, "quantity": 2, "agreed_unit_price": price}], current_text="Bonjour")
    assert post.call_args.kwargs["json"]["items"][0]["agreedUnitPrice"] == (f"{price:.2f}" if price is not None else None)
    assert result.outcome == "BUSINESS_REJECTION" and result.rejection_code == "DISCOUNT_NOT_ALLOWED"
    post.assert_awaited_once()


@pytest.mark.asyncio
async def test_unowned_uuid_cannot_fall_back_to_owned_product_by_name():
    with patch.object(main.postgres_db, "get_products_by_ids", AsyncMock(return_value=[])) as lookup, \
         patch.object(main.postgres_db, "get_seller_products", AsyncMock()) as catalog:
        result = await main.resolve_and_anchor_order_items(SELLER,
                [{"product_id": OTHER, "product_name": "Synthetic product", "quantity": 1}])
    assert result["outcome"] == "PRODUCT_NOT_FOUND"
    lookup.assert_awaited_once_with([OTHER], SELLER, strict=True); catalog.assert_not_awaited()


@pytest.mark.asyncio
@pytest.mark.parametrize("duplicate_name", [False, True])
async def test_name_resolution_follows_pages_and_detects_later_ambiguity(duplicate_name):
    first = [{"id": str(uuid.UUID(int=index + 1)), "name": "Synthetic item " + str(index), "price": 10}
             for index in range(200)]
    target = {"id": PRODUCT, "name": "Synthetic target", "price": 130}
    if duplicate_name:
        first[0] = dict(target, id=OTHER)
    with patch.object(main.postgres_db, "get_seller_products", AsyncMock(side_effect=[first, [target]])) as catalog:
        result = await main.resolve_and_anchor_order_items(SELLER, [{"product_name": target["name"], "quantity": 1}])
    assert [call.kwargs for call in catalog.await_args_list] == [
        {"seller_id": SELLER, "limit": 200, "offset": 0, "strict": True},
        {"seller_id": SELLER, "limit": 200, "offset": 200, "strict": True}]
    assert result["outcome"] == ("AMBIGUOUS_PRODUCT" if duplicate_name else "SUCCESS")
    if not duplicate_name:
        assert result["items"][0]["productId"] == PRODUCT


@pytest.mark.parametrize("status,body,expected", [
    (409, {"code": "INSUFFICIENT_STOCK"}, ("BUSINESS_REJECTION", "INSUFFICIENT_STOCK")),
    (409, {"errorCode": "CHECKOUT_PHONE_NOT_PROVIDED"}, ("BUSINESS_REJECTION", "CHECKOUT_PHONE_NOT_PROVIDED")),
    (409, {"code": "LOCK_TIMEOUT"}, ("TRANSIENT_FAILURE", "LOCK_TIMEOUT")),
    (429, {}, ("TRANSIENT_FAILURE", None)), (429, {"code": "INVALID_PHONE"}, ("TRANSIENT_FAILURE", None)),
    (409, {}, ("AMBIGUOUS", None)), (409, {"code": "NEW_CODE"}, ("AMBIGUOUS", None)),
    (500, {}, ("AMBIGUOUS", None)), (503, {}, ("AMBIGUOUS", None)),
    (409, {"code": []}, ("AMBIGUOUS", None)), (422, {}, ("AMBIGUOUS", None)),
])
def test_shared_gateway_error_contract(status, body, expected):
    assert gateway_failure_outcome(status, body) == expected


@pytest.mark.asyncio
@pytest.mark.parametrize("status,body,outcome", [
    (409, {"code": "CHECKOUT_NAME_REQUIRED"}, "BUSINESS_REJECTION"),
    (409, {"code": "LOCK_TIMEOUT"}, "TRANSIENT_FAILURE"),
    (429, {}, "TRANSIENT_FAILURE"), (409, {}, "AMBIGUOUS"), (503, {}, "AMBIGUOUS"),
])
async def test_prepare_uses_same_failure_contract_and_single_attempt(status, body, outcome):
    resolved = {"outcome": "SUCCESS", "items": [{"product_id": PRODUCT, "quantity": 1}]}
    with patch.object(main, "resolve_and_anchor_order_items", AsyncMock(return_value=resolved)), \
         patch.object(main, "http_post", AsyncMock(return_value=wire_response(status, body))) as post:
        result = await main.prepare_checkout_to_gateway(ai_request(), complete_prepare_args(), "Bonjour")
    assert result.outcome == outcome
    assert "enregistrée et confirmée" not in result
    post.assert_awaited_once()


@pytest.mark.asyncio
@pytest.mark.parametrize("case,contract,status,outcome,reason", [
    ("code", "KNOWN_CODE", 409, "BUSINESS_REJECTION", "CHECKOUT_NAME_REQUIRED"),
    ("errorCode", "KNOWN_CODE", 409, "BUSINESS_REJECTION", "CHECKOUT_NAME_REQUIRED"),
    ("opaque", "MISSING_CODE", 409, "AMBIGUOUS", None),
    ("unknown", "UNKNOWN_CODE", 409, "AMBIGUOUS", None),
    ("array", "NON_OBJECT_JSON", 409, "AMBIGUOUS", None),
    ("null", "NON_OBJECT_JSON", 409, "AMBIGUOUS", None),
    ("malformed", "MALFORMED_JSON", 409, "AMBIGUOUS", None),
    ("classifier", "CLIENT_FAILURE", 409, "AMBIGUOUS", None),
    ("connect", "NO_RESPONSE", 0, "TRANSIENT_FAILURE", None),
    ("read", "NO_RESPONSE", 0, "AMBIGUOUS", None),
])
async def test_prepare_traces_http_status_and_fixed_contract_without_response_contents(
        case, contract, status, outcome, reason, caplog):
    from app import checkout_context

    private_marker = "SYNTHETIC_PRIVATE_RESPONSE_MARKER"
    bodies = {"code": {"code": "CHECKOUT_NAME_REQUIRED", "detail": private_marker},
              "errorCode": {"errorCode": "CHECKOUT_NAME_REQUIRED", "detail": private_marker},
              "opaque": {"detail": private_marker, private_marker: private_marker},
              "unknown": {"code": private_marker}, "array": [private_marker], "null": None,
              "classifier": {"code": "CHECKOUT_NAME_REQUIRED"}}
    response = wire_response(409, bodies.get(case))
    if case == "malformed":
        response.json.side_effect = ValueError(private_marker)
    error = {"connect": httpx.ConnectError(private_marker), "read": httpx.ReadTimeout(private_marker)}.get(case)
    post = AsyncMock(side_effect=error) if error else AsyncMock(return_value=response)
    classifier = (patch.object(checkout_context, "gateway_failure_outcome", side_effect=RuntimeError(private_marker))
                  if case == "classifier" else nullcontext())
    request = ai_request()
    token = main._private_context_request.set(request)
    try:
        with caplog.at_level(logging.INFO), classifier, \
             patch.object(main, "resolve_and_anchor_order_items", AsyncMock(return_value={
                 "outcome": "SUCCESS", "items": [{"product_id": PRODUCT, "quantity": 1}]})), \
             patch.object(main, "http_post", post), \
             patch.object(main, "call_gemini_with_retry", AsyncMock()) as model:
            result = await main.prepare_checkout_to_gateway(request, complete_prepare_args(), "Bonjour")
    finally:
        main._private_context_request.reset(token)
    assert result.outcome == outcome and result.rejection_code == reason
    trace = [record.getMessage() for record in caplog.records if "stage=ORDER_TOOL_RESULT" in record.getMessage()]
    assert len(trace) == 1
    assert f"provider_http_status={status}" in trace[0] and f"response_contract={contract}" in trace[0]
    assert f"reason={reason or 'NONE'}" in trace[0] and "tool_name=prepare_checkout" in trace[0]
    assert private_marker not in caplog.text and private_marker not in result
    assert "enregistrée et confirmée" not in result
    post.assert_awaited_once(); model.assert_not_awaited()


@pytest.mark.asyncio
@pytest.mark.parametrize("shape", ["single_snake", "single_camel", "items_snake", "items_camel"])
@pytest.mark.parametrize("price", [None, 0, 8.5, 5])
async def test_prepare_preserves_candidate_price_aliases_and_java_rejection(shape, price):
    args = complete_prepare_args()
    args.pop("product_id")
    candidate = {"product_id": PRODUCT, "product_name": "Synthetic product", "quantity": 1}
    if shape.endswith("camel"):
        candidate = {"productId": PRODUCT, "productName": "Synthetic product", "quantity": 1}
    if price is not None:
        candidate["agreedUnitPrice" if shape.endswith("camel") else "agreed_unit_price"] = price
    if shape.startswith("items"):
        args["items"] = [candidate]
    else:
        args.update(candidate)
    quote = context("AWAITING_CONFIRMATION")
    approved_price = price if price is not None else 10
    quote["orderCommand"]["items"][0]["agreedUnitPrice"] = approved_price
    quote["summary"] = "Synthetic canonical summary, total " + str(approved_price) + " MAD. Confirmez ?"
    # Current Java owns the 15% rule: these explicit 50%/100% discount
    # candidates are sent unchanged and rejected by its fixed business code.
    rejected = price in {0, 5}
    reply = wire_response(422 if rejected else 200,
            {"code": "DISCOUNT_NOT_ALLOWED"} if rejected else quote)
    product = {"id": PRODUCT, "name": "Synthetic product", "price": 10}
    with patch.object(main.postgres_db, "get_products_by_ids", AsyncMock(return_value=[product])) as owned, \
         patch.object(main, "http_post", AsyncMock(return_value=reply)) as post, \
         patch.object(main, "call_gemini_with_retry", AsyncMock()) as model:
        result = await main.prepare_checkout_to_gateway(ai_request(), args, "Bonjour")
    owned.assert_awaited_once_with([PRODUCT], SELLER, strict=True)
    sent = post.call_args.kwargs["json"]["items"][0]
    assert sent["productId"] == PRODUCT and sent["quantity"] == 1
    assert ("agreedUnitPrice" in sent) == (price is not None)
    if price is not None:
        assert sent["agreedUnitPrice"] == f"{price:.2f}"
    if rejected:
        assert result.outcome == "BUSINESS_REJECTION" and result.rejection_code == "DISCOUNT_NOT_ALLOWED"
        assert "enregistrée et confirmée" not in result
    else:
        assert result["agent_reply"] == quote["summary"]
    post.assert_awaited_once(); model.assert_not_awaited()


@asynccontextmanager
async def authorized_adapter(items, products):
    """Exercise adapter normalization within the real source-bound purchase gate."""
    from whatsapp_test_support import approved_purchase_transport
    with approved_purchase_transport(items, products, {}, initial_delivery={}):
        async def run(calls, fragments=None, **kwargs):
            req = main.ChatRequest(seller_id=SELLER, conversation_id=CONVERSATION, user_id="212600000009",
                message_id="source-2", message="Synthetic delivery completion", ai_epoch=1,
                source_timestamp=time.time()-1)
            # WhatsApp's internal batch path attaches fragments after ingress validation.
            req = req.model_copy(update={"message_fragments": fragments})
            async def generate(deadline):
                return await main.invoke_order_tools_to_gateway(calls, seller_id=SELLER,
                    conversation_id=CONVERSATION, user_id=req.user_id, message_id=req.message_id,
                    session_key="synthetic-session", message_fragments=fragments, ai_epoch=1,
                    verify_mutation=AsyncMock(return_value=True), **kwargs)
            return await main._run_chat_generation(req, generate, None)
        yield run


@pytest.mark.asyncio
@pytest.mark.parametrize("alias", sorted(main.ORDER_TOOL_ALIASES))
@pytest.mark.parametrize("buffered", [False, True])
async def test_alias_cart_localization_and_explicit_name_use_one_invocation(alias, buffered):
    args = {"customer_name": "Synthetic recipient", "phone_number": "06 00-00-00-01",
            "city": "Synthetic city", "address": "Synthetic address", "productName": "Synthetic product",
            "quantity": 2, "agreedUnitPrice": 140,
            "confirmation": dict(intent="CONFIRM_ORDER", explicit_approval=True, requested_changes=False, ambiguous=False)}
    call = NS(name=alias, args=args)
    fragments = [main.BufferedMessage(type="text", content="Je commande Synthetic product", timestamp=time.time()-2, message_id="source-1", ai_epoch=1, seller_id=SELLER, sender_phone="212600000009"),
                 main.BufferedMessage(type="text", content="3", timestamp=time.time()-1, message_id="source-2", ai_epoch=1, seller_id=SELLER, sender_phone="212600000009")] if buffered else None
    expected_qty = 3 if buffered else 2
    resolved = [{"product_id": PRODUCT, "product_name": "Synthetic product", "quantity": expected_qty, "agreed_unit_price": 140}]
    products = [{"id": PRODUCT, "name": "Synthetic product", "price": 140}]
    outcome = order_outcome("BUSINESS_REJECTION", "PRICE_CHANGED", current_text="Bonjour")
    with patch.object(main, "resolve_and_anchor_order_items", AsyncMock(return_value={"outcome": "SUCCESS", "items": resolved})) as resolver, \
         patch.object(main, "submit_order_to_gateway", AsyncMock(return_value=outcome)) as submit, \
         patch.object(main.redis_store, "get_value", AsyncMock(return_value=OTHER)) as memory:
        async with authorized_adapter(resolved, products) as run:
            result = await run([call], fragments, current_text="Bonjour", history=[], custom_prompt="Synthetic", reply_language="fr")
    memory.assert_not_awaited()
    candidate = resolver.call_args.kwargs["raw_items"][0]
    assert candidate["product_name"] == "Synthetic product" and candidate["product_id"] == PRODUCT
    assert candidate["quantity"] == expected_qty and candidate["agreed_unit_price"] == "140.00"
    submit.assert_awaited_once()
    assert submit.call_args.kwargs["reply_language"] == "fr"
    assert submit.call_args.kwargs["current_text"] == "Bonjour" and submit.call_args.kwargs["history"] == []
    assert submit.call_args.kwargs["delivery_phone"] == "212600000001"
    assert submit.call_args.kwargs["purchase_context"]["status"] == "APPROVED"
    assert result is outcome


@pytest.mark.asyncio
async def test_multiple_tool_calls_are_one_complete_cart_and_one_submission():
    calls = [NS(name="submit_order", args={"product_name": "Synthetic A", "quantity": 1,
                "delivery_name": "Synthetic recipient", "delivery_phone": "212600000001", "city": "Rabat", "address": "Synthetic address"}),
             NS(name="submit_order_items", args={"items": [{"product_name": "Synthetic B", "quantity": 2}]})]
    resolved = [{"product_id": PRODUCT, "product_name": "Synthetic A", "quantity": 1, "agreed_unit_price": 100},
                {"product_id": OTHER, "product_name": "Synthetic B", "quantity": 2, "agreed_unit_price": 200}]
    products = [{"id": item["product_id"], "name": item["product_name"], "price": item["agreed_unit_price"]} for item in resolved]
    for call in calls:
        call.args["confirmation"] = dict(intent="CONFIRM_ORDER", explicit_approval=True, requested_changes=False, ambiguous=False)
    with patch.object(main, "resolve_and_anchor_order_items", AsyncMock(return_value={"outcome": "SUCCESS", "items": resolved})) as resolver, \
         patch.object(main, "submit_order_to_gateway", AsyncMock(return_value="synthetic-result")) as submit:
        async with authorized_adapter(resolved, products) as run:
            await run(calls)
    assert len(resolver.call_args.kwargs["raw_items"]) == 2
    submit.assert_awaited_once()
    assert submit.call_args.kwargs["purchase_context"]["status"] == "APPROVED"


@pytest.mark.asyncio
async def test_catalog_sql_pagination_preserves_seller_scope_and_stable_order():
    from app.db import PostgresDB
    database = PostgresDB()
    connection = NS(fetch=AsyncMock(return_value=[]))
    lease = MagicMock()
    lease.__aenter__ = AsyncMock(return_value=connection)
    lease.__aexit__ = AsyncMock(return_value=None)
    database.pool = NS(acquire=MagicMock(return_value=lease))
    with patch.object(database, "_ensure_pool", AsyncMock()):
        await database.get_seller_products(SELLER, limit=200, offset=200)
    query, seller, limit, offset = connection.fetch.call_args.args
    assert "WHERE seller_id = $1::uuid" in query and "ORDER BY name ASC, id ASC" in query
    assert "LIMIT $2 OFFSET $3" in query and (seller, limit, offset) == (SELLER, 200, 200)
