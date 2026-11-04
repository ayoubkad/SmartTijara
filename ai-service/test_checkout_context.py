"""Shared checkout wire proofs with synthetic data only; no provider/order side effects."""
import json
from types import SimpleNamespace as NS
from unittest.mock import AsyncMock, MagicMock, patch

import httpx
import pytest

from app.checkout_context import canonical_checkout_context, existing_order_reply, validated_order_receipt, order_outcome
from app.channel_capabilities import IG_ORDER_TOOLS, OrderToolOutcome, order_tool_allowed
from test_instagram_ai import SELLER, CONVERSATION, REQUEST, ai_request, buffered, claim, response
from whatsapp_test_support import approved_purchase_transport

CHECKOUT = "eaea54b4-3467-4c4f-bd0f-6a816b4ca5e0"
ORDER = "d5040b1f-b5c2-4dbf-9fe7-5c5079a9dd10"
PRODUCT = "dfc1efb4-28b9-42b0-804d-9971f96ec441"


@pytest.fixture(autouse=True)
def isolated_semantic_veto():
    """Keep checkout wire proofs isolated; dedicated suites exercise real semantic vetoes."""
    from app import main
    with patch.object(main, "review_cart_completeness", AsyncMock(return_value=True)), \
         patch.object(main, "review_informational_reply", AsyncMock(return_value=True)):
        yield


def receipt(duplicate=False, status="CONFIRMED", **changes):
    value = dict(id=ORDER, orderNumber="CMD-000042", sellerId=SELLER, conversationId=CONVERSATION,
                 status=status, duplicate=duplicate, currency="MAD", totalAmount="1350.00")
    value.update(changes)
    return value


@pytest.mark.parametrize("text,preference", [("bonjour", "fr"), ("hello", "en"), ("سلام", "ar")])
def test_whatsapp_success_uses_darija_without_internal_order_reference(text, preference):
    result = order_outcome("SUCCESS", receipt=receipt(), current_text=text,
                           reply_language=preference, channel="WHATSAPP")
    assert result == "تسجلات الطلبية ديالك بنجاح!\nغادي نتواصلو معاك قريباً باش نأكدو التوصيل."
    assert result.outcome == "SUCCESS" and result.receipt == receipt()
    assert "CMD-" not in result


@pytest.mark.parametrize("status", ["CONFIRMED", "SHIPPED", "DELIVERED", "CANCELLED"])
def test_whatsapp_existing_order_status_uses_darija_without_reordering(status):
    result = existing_order_reply(receipt(True, status), current_text="bonjour", reply_language="fr",
                                  channel="WHATSAPP")
    assert "الطلبية" in result and "ما تسجلات حتى طلبية جديدة" in result
    assert "CMD-" not in result and "commande" not in result


@pytest.mark.parametrize("reason", ["CHECKOUT_PHONE_NOT_PROVIDED", "CHECKOUT_NAME_REQUIRED",
                                    "CHECKOUT_CITY_REQUIRED", "CHECKOUT_ADDRESS_REQUIRED", "OUT_OF_STOCK"])
def test_whatsapp_rejection_uses_darija_without_platform_jargon(reason):
    result = order_outcome("BUSINESS_REJECTION", reason, current_text="bonjour", reply_language="fr",
                           channel="WHATSAPP")
    assert "ما تسجلاتش الطلبية" in result and "Instagram" not in result
    assert result.outcome == "BUSINESS_REJECTION" and result.rejection_code == reason


@pytest.mark.parametrize("language,prefix", [("fr", "Votre commande a été enregistrée et confirmée."),
                                            ("ar", "تم تسجيل طلبك بنجاح."),
                                            ("en", "Your order has been recorded and confirmed.")])
def test_instagram_success_language_and_detailed_receipt_are_unchanged(language, prefix):
    result = order_outcome("SUCCESS", receipt=receipt(), reply_language=language, channel="INSTAGRAM")
    assert result.startswith(prefix) and "#CMD-000042" in result and "1350.00 MAD" in result


def context(status="READY", **changes):
    value = dict(status=status, checkoutId=CHECKOUT, summaryRequestId="670ba47e-7137-4552-9d63-b515b972991d",
                 orderCommand=dict(deliveryName="Synthetic recipient", deliveryPhone="212600000001",
                                   shippingCity="Synthetic city", shippingAddress="Synthetic address",
                                   items=[dict(productId=PRODUCT, productName="Synthetic product", quantity=1, agreedUnitPrice=10)],
                                   idempotencyKey="checkout:" + CHECKOUT),
                 summary="Produit synthétique, quantité 1, total 10 MAD. Confirmez le récapitulatif ?", reason="CHECKOUT_READY")
    value.update(changes)
    return value


def complete_prepare_args(**changes):
    value = dict(delivery_name="Synthetic recipient", delivery_phone="06 00-00-00-01",
                 city="Synthetic city", address="Synthetic address", product_id=PRODUCT, quantity=1)
    value.update(changes)
    return value


def wire_response(status, data):
    answer = MagicMock(status_code=status)
    answer.json.return_value = data
    return answer


def model_answer(text="Indiquez le téléphone de livraison.", tool=None, args=None):
    return NS(candidates=[NS(content=NS(role="model", parts=[NS(function_call=NS(name=tool, args=args or {}) if tool else None,
                                                               text=None if tool else json.dumps({"reply_text": text}))]))])


@pytest.mark.parametrize("http_status,duplicate", [(201, False), (200, True)])
def test_success_requires_actual_persisted_bound_receipt(http_status, duplicate):
    result = validated_order_receipt(receipt(duplicate), http_status, SELLER, CONVERSATION)
    assert result["id"] == ORDER and result["status"] == "CONFIRMED"
    assert set(result) == {"id", "orderNumber", "sellerId", "conversationId", "status", "duplicate"}


@pytest.mark.parametrize("data,status", [
    ({}, 201), ([], 201), (None, 201), (receipt(id="not-uuid"), 201),
    (receipt(orderNumber="PENDING"), 201), (receipt(status="SHIPPED"), 201),
    (receipt(sellerId=ORDER), 201), (receipt(conversationId=ORDER), 201),
    (receipt(duplicate=True), 201), (receipt(duplicate=False), 200),
    (receipt(duplicate="false"), 201), (receipt(), 202),
])
def test_empty_malformed_cross_seller_and_uncommitted_receipts_never_prove_success(data, status):
    assert validated_order_receipt(data, status, SELLER, CONVERSATION) is None


@pytest.mark.parametrize("name", sorted(IG_ORDER_TOOLS))
def test_tool_eligibility_is_conditional_while_whatsapp_unchanged(name):
    assert not order_tool_allowed("INSTAGRAM", name)
    assert not order_tool_allowed("INSTAGRAM", name, context("AWAITING_CONFIRMATION"))
    assert order_tool_allowed("INSTAGRAM", name, context())
    assert order_tool_allowed("WHATSAPP", name)


@pytest.mark.parametrize("bad", [None, {}, {"status": "READY"}, context(checkoutId="not-uuid"),
                                  context(orderCommand={}), context(status="NEW_STATE")])
def test_invalid_checkout_context_fails_closed(bad):
    assert canonical_checkout_context(bad) == {"status": "NONE"}


@pytest.mark.asyncio
@pytest.mark.parametrize("texts", [["Confirmez ma commande"], ["oui", "confirmez"]])
async def test_ready_uses_canonical_command_once_without_model_or_model_prices(texts):
    from app import main
    req = ai_request(message=" ".join(texts), checkout_context=context(), reply_language="fr")
    with patch.object(main, "http_post", AsyncMock(return_value=wire_response(201, receipt()))) as post, \
         patch.object(main, "call_gemini_with_retry", AsyncMock()) as model, \
         patch.object(main, "get_seller_catalog_context", AsyncMock()) as catalog:
        result = await main.chat_with_agent(req)
    assert "enregistrée et confirmée" in result["agent_reply"]
    post.assert_awaited_once(); model.assert_not_awaited(); catalog.assert_not_awaited()
    payload = post.call_args.kwargs["json"]
    assert post.call_args.args[0].endswith("/api/internal/orders")
    assert payload["checkoutId"] == CHECKOUT and payload["requestId"] == REQUEST
    assert payload["sourceMessageId"] == "synthetic-mid" and payload["idempotencyKey"] == "checkout:" + CHECKOUT
    assert payload["deliveryPhone"] == "212600000001" and payload["items"][0]["agreedUnitPrice"] == 10


@pytest.mark.asyncio
@pytest.mark.parametrize("status,code,outcome", [(409, "CHECKOUT_PHONE_NOT_PROVIDED", "BUSINESS_REJECTION"),
                                                 (409, "INSUFFICIENT_STOCK", "BUSINESS_REJECTION"),
                                                 (409, "PRICE_CHANGED", "BUSINESS_REJECTION"),
                                                 (409, "LOCK_TIMEOUT", "TRANSIENT_FAILURE"),
                                                 (409, "FUTURE_UNKNOWN_CODE", "AMBIGUOUS"),
                                                 (201, None, "AMBIGUOUS"), (500, None, "AMBIGUOUS")])
async def test_order_http_result_categories_never_let_model_rewrite_failure_as_success(status, code, outcome):
    from app import main
    with patch.object(main, "http_post", AsyncMock(return_value=wire_response(status, {"code": code} if code else {}))) as post, \
         patch.object(main, "call_gemini_with_retry", AsyncMock()) as model:
        result = await main.submit_order_to_gateway(SELLER, CONVERSATION, "synthetic-user", "synthetic-source",
                                                   "Synthetic recipient", "212600000001", "Synthetic city", "Synthetic address",
                                                   items=[dict(product_id=PRODUCT, quantity=1)], current_text="bonjour")
    assert isinstance(result, OrderToolOutcome) and result.outcome == outcome
    assert "enregistrée et confirmée" not in result and "a été enregistrée avec succès" not in result
    if outcome == "AMBIGUOUS":
        assert "ما غاديش نعاودو نسجلوها" in result
    post.assert_awaited_once(); model.assert_not_awaited()


@pytest.mark.asyncio
@pytest.mark.parametrize("error,outcome", [(httpx.ReadTimeout("synthetic"), "AMBIGUOUS"),
                                          (httpx.WriteTimeout("synthetic"), "AMBIGUOUS"),
                                          (httpx.ConnectTimeout("synthetic"), "TRANSIENT_FAILURE")])
async def test_timeout_never_blindly_reposts_order(error, outcome):
    from app import main
    with patch.object(main, "http_post", AsyncMock(side_effect=error)) as post:
        result = await main.submit_order_to_gateway(SELLER, CONVERSATION, "synthetic", "synthetic",
                                                   "Synthetic", "212600000001", "Synthetic", "Synthetic",
                                                   items=[dict(product_id=PRODUCT, quantity=1)])
    assert result.outcome == outcome
    post.assert_awaited_once()


@pytest.mark.asyncio
@pytest.mark.parametrize("status", ["CONFIRMED", "SHIPPED", "DELIVERED", "CANCELLED"])
async def test_repeat_confirmation_uses_current_existing_receipt_without_new_order(status):
    from app import main
    ctx = context("CONSUMED", receipt=receipt(True, status), reason="ALREADY_CONFIRMED")
    with patch.object(main, "http_post", AsyncMock()) as post, patch.object(main, "call_gemini_with_retry", AsyncMock()) as model:
        result = await main.chat_with_agent(ai_request(message="bonjour", checkout_context=ctx))
    assert "Aucune" in result["agent_reply"]
    post.assert_not_awaited(); model.assert_not_awaited()
    assert "#CMD-000042" in result["agent_reply"] and "1350.00 MAD" in result["agent_reply"]


@pytest.mark.asyncio
@pytest.mark.parametrize("state", ["NONE", "AWAITING_CONFIRMATION"])
async def test_missing_or_not_confirmed_checkout_collects_naturally_without_order(state):
    from app import main
    llm = AsyncMock(return_value=model_answer())
    with patch.object(main, "call_gemini_with_retry", llm), \
         patch.object(main, "get_seller_catalog_context", AsyncMock(return_value=("Synthetic catalog", "Synthetic", []))), \
         patch.object(main, "get_active_orders_context", AsyncMock(return_value=None)), \
         patch.object(main, "http_post", AsyncMock()) as post:
        result = await main.chat_with_agent(ai_request(message="Bonjour, je veux acheter", checkout_context=context(state)))
    assert "téléphone" in result["agent_reply"]
    names = {declaration.name for tool in llm.call_args.kwargs["config"].tools for declaration in tool.function_declarations}
    assert names == {"prepare_checkout", "amend_order"} and "submit_order" not in names
    post.assert_not_awaited()


@pytest.mark.asyncio
async def test_complete_candidate_prepares_exact_summary_without_price_or_phone_fabrication():
    from app import main
    args = dict(delivery_name="Synthetic recipient", delivery_phone="06 00-00-00-01", city="Synthetic city",
                address="Synthetic address", items=[dict(product_id=PRODUCT, product_name="Synthetic product", quantity=1,
                                                         agreed_unit_price=8.5)])
    llm = AsyncMock(return_value=model_answer(tool="prepare_checkout", args=args))
    quoted = context("AWAITING_CONFIRMATION")
    quoted["orderCommand"]["items"][0]["agreedUnitPrice"] = 8.5
    quoted["summary"] = "Produit synthétique, quantité 1, total 8.5 MAD. Confirmez le récapitulatif ?"
    with patch.object(main, "call_gemini_with_retry", llm), \
         patch.object(main, "get_seller_catalog_context", AsyncMock(return_value=("Synthetic catalog", "Synthetic", []))), \
         patch.object(main, "get_active_orders_context", AsyncMock(return_value=None)), \
         patch.object(main, "resolve_and_anchor_order_items", AsyncMock(return_value={"outcome": "SUCCESS", "items": [{"product_id": PRODUCT, "product_name": "Synthetic product", "quantity": 1, "agreed_unit_price": 8.5}]})) as resolver, \
         patch.object(main, "http_post", AsyncMock(return_value=wire_response(200, quoted))) as post:
        result = await main.chat_with_agent(ai_request(message="Bonjour, je veux acheter"))
    assert result["agent_reply"] == quoted["summary"] and llm.await_count == 1
    resolver.assert_awaited_once()
    assert resolver.call_args.args[1][0]["agreed_unit_price"] == 8.5
    payload = post.call_args.kwargs["json"]
    assert payload["deliveryPhone"] == args["delivery_phone"]
    assert payload["items"] == [{"productId": PRODUCT, "productName": "Synthetic product", "quantity": 1, "agreedUnitPrice": 8.5}]
    assert post.call_args.args[0].endswith("/api/internal/conversations/checkout/prepare")
    assert payload["sourceMessageId"] == "synthetic-mid" and payload["requestId"] == REQUEST


@pytest.mark.asyncio
@pytest.mark.parametrize("summary", ["x" * 1001, "CMD-000042 produit", "", None])
async def test_untransmittable_summary_cannot_become_a_confirmation_quote(summary):
    from app import main
    with patch.object(main, "http_post", AsyncMock(return_value=wire_response(200, context("AWAITING_CONFIRMATION", summary=summary)))) as post, \
         patch.object(main, "resolve_and_anchor_order_items", AsyncMock(return_value={"outcome": "SUCCESS", "items": [{"product_id": PRODUCT, "product_name": "Synthetic product", "quantity": 1}]})):
        result = await main.prepare_checkout_to_gateway(ai_request(), complete_prepare_args(), "bonjour")
    assert isinstance(result, OrderToolOutcome) and result.outcome == "BUSINESS_REJECTION"
    assert result.rejection_code == "CHECKOUT_CONTEXT_INVALID"
    post.assert_awaited_once()


@pytest.mark.asyncio
async def test_authoritative_checkout_context_flows_from_sql_claim_to_worker_request():
    from app.chat_worker import chat_worker
    ctx = context("AWAITING_CONFIRMATION")
    post = AsyncMock(side_effect=[response(claim(checkoutContext=ctx)), response({})])
    model = AsyncMock(return_value={"agent_reply": "Synthetic reply"})
    with patch.object(chat_worker, "_post", post), patch.object(chat_worker, "_fetch_custom_prompt", AsyncMock(return_value="")), \
         patch("app.main.chat_with_agent", model):
        await chat_worker._execute_instagram_turn(buffered(), deadline=None)
    assert model.call_args.args[0].checkout_context == ctx


@pytest.mark.parametrize("reason", ["CHECKOUT_PHONE_NOT_PROVIDED", "CHECKOUT_NAME_REQUIRED", "CHECKOUT_CITY_REQUIRED", "CHECKOUT_ADDRESS_REQUIRED"])
def test_missing_field_rejection_has_safe_specific_collection_reply(reason):
    result = order_outcome("BUSINESS_REJECTION", reason, current_text="bonjour")
    assert result.rejection_code == reason and "enregistrée" in result and len(result.encode("utf-8")) <= 1000

@pytest.mark.asyncio
async def test_instagram_preparation_does_not_promote_bare_legacy_cache_to_checkout_authority():
    from app import main
    request = ai_request()
    with patch.object(main.redis_store, "get_value", AsyncMock(return_value=PRODUCT)) as cache, \
         patch.object(main, "resolve_and_anchor_order_items", AsyncMock(return_value={"outcome": "PRODUCT_NOT_FOUND"})) as resolver, \
         patch.object(main, "http_post", AsyncMock()) as post:
        result = await main.prepare_checkout_to_gateway(request, complete_prepare_args(product_id=None), "bonjour")
    assert result.outcome == "BUSINESS_REJECTION" and result.rejection_code == "PRODUCT_NOT_FOUND"
    cache.assert_not_awaited()
    assert resolver.call_args.args[0] == SELLER and resolver.call_args.args[1][0]["product_id"] is None
    post.assert_not_awaited()


@pytest.mark.asyncio
@pytest.mark.parametrize("quantity", [0, -1, 100, True, "2"])
async def test_preparation_does_not_silently_fix_invalid_quantity(quantity):
    from app import main
    with patch.object(main, "resolve_and_anchor_order_items", AsyncMock()) as resolver, patch.object(main, "http_post", AsyncMock()) as post:
        result = await main.prepare_checkout_to_gateway(ai_request(), complete_prepare_args(quantity=quantity), "bonjour")
    assert result.rejection_code == "INVALID_QUANTITY"
    resolver.assert_not_awaited(); post.assert_not_awaited()


@pytest.mark.asyncio
@pytest.mark.parametrize("field,value,reason,expected", [
    ("delivery_name", None, "CHECKOUT_NAME_REQUIRED", "nom du destinataire"),
    ("delivery_name", " \t ", "CHECKOUT_NAME_REQUIRED", "nom du destinataire"),
    ("delivery_name", "undefined", "CHECKOUT_NAME_REQUIRED", "nom du destinataire"),
    ("delivery_name", 42, "CHECKOUT_NAME_REQUIRED", "nom du destinataire"),
    ("delivery_name", "Synthetic recipient" * 10, "CHECKOUT_NAME_REQUIRED", "nom du destinataire"),
    ("delivery_name", "😀" * 76, "CHECKOUT_NAME_REQUIRED", "nom du destinataire"),
    ("delivery_phone", None, "INSTAGRAM_CHECKOUT_PHONE_REQUIRED", "téléphone de livraison"),
    ("delivery_phone", " \t ", "INSTAGRAM_CHECKOUT_PHONE_REQUIRED", "téléphone de livraison"),
    ("delivery_phone", "null", "INSTAGRAM_CHECKOUT_PHONE_REQUIRED", "téléphone de livraison"),
    ("delivery_phone", "IG_PRIVATE_TEST_MARKER06", "INSTAGRAM_CHECKOUT_PHONE_REQUIRED", "téléphone de livraison"),
    ("delivery_phone", "123456789012345678901234567890", "INSTAGRAM_CHECKOUT_PHONE_REQUIRED", "téléphone de livraison"),
    ("delivery_phone", 212600000001, "INSTAGRAM_CHECKOUT_PHONE_REQUIRED", "téléphone de livraison"),
    ("delivery_phone", "0000000000", "INSTAGRAM_CHECKOUT_PHONE_REQUIRED", "téléphone de livraison"),
    ("delivery_phone", "212000000000", "INSTAGRAM_CHECKOUT_PHONE_REQUIRED", "téléphone de livraison"),
    ("delivery_phone", "06", "INSTAGRAM_CHECKOUT_PHONE_REQUIRED", "téléphone de livraison"),
    ("delivery_phone", "٠٦٠٠٠٠٠٠٠١", "INSTAGRAM_CHECKOUT_PHONE_REQUIRED", "téléphone de livraison"),
    ("delivery_phone", "+06 00-00-00-01" + " " * 30, "INSTAGRAM_CHECKOUT_PHONE_REQUIRED", "téléphone de livraison"),
    ("city", None, "CHECKOUT_CITY_REQUIRED", "ville"),
    ("city", "\n ", "CHECKOUT_CITY_REQUIRED", "ville"),
    ("city", "none", "CHECKOUT_CITY_REQUIRED", "ville"),
    ("city", ["Synthetic city"], "CHECKOUT_CITY_REQUIRED", "ville"),
    ("city", "Synthetic city" * 8, "CHECKOUT_CITY_REQUIRED", "ville"),
    ("address", None, "CHECKOUT_ADDRESS_REQUIRED", "adresse de livraison"),
    ("address", " \t ", "CHECKOUT_ADDRESS_REQUIRED", "adresse de livraison"),
    ("address", "n/a", "CHECKOUT_ADDRESS_REQUIRED", "adresse de livraison"),
    ("address", {"address": "Synthetic address"}, "CHECKOUT_ADDRESS_REQUIRED", "adresse de livraison"),
    ("address", "Synthetic address" * 60, "CHECKOUT_ADDRESS_REQUIRED", "adresse de livraison"),
])
async def test_incomplete_or_invalid_prepare_candidate_collects_field_without_cart_or_network(field, value, reason, expected):
    from app import main
    with patch.object(main.redis_store, "get_value", AsyncMock()) as cache, \
         patch.object(main, "resolve_and_anchor_order_items", AsyncMock()) as resolver, \
         patch.object(main, "http_post", AsyncMock()) as post:
        result = await main.prepare_checkout_to_gateway(ai_request(), complete_prepare_args(**{field: value}), "bonjour")
    assert isinstance(result, OrderToolOutcome) and result.outcome == "BUSINESS_REJECTION"
    assert result.rejection_code == reason and expected in result
    assert "IG_PRIVATE_TEST_MARKER" not in result and "212600000001" not in result
    cache.assert_not_awaited(); resolver.assert_not_awaited(); post.assert_not_awaited()


@pytest.mark.asyncio
@pytest.mark.parametrize("language,text,expected", [
    ("fr", "Bonjour, je souhaite acheter le produit synthétique.", "nom du destinataire"),
    ("ar", "بغيت نشري المنتج الاصطناعي", "الاسم"),
    ("en", "I want to buy the synthetic product.", "recipient’s name"),
])
@pytest.mark.parametrize("fragmented", [False, True])
async def test_premature_prepare_tool_asks_missing_field_without_guessing_old_history_or_second_generation(language, text, expected, fragmented, caplog):
    from app import main
    import logging
    request = ai_request(message=text, reply_language=language,
                         history=[{"role": "CUSTOMER", "content": "OLD_PRIVATE_TEST_MARKER recipient; phone 212600000002; old city and address"}],
                         message_fragments=([dict(message_id="synthetic-source-1", content=text, timestamp=1000),
                                             dict(message_id="synthetic-source-2", content="quantity 1", timestamp=1002)]
                                            if fragmented else None))
    model = AsyncMock(return_value=model_answer(tool="prepare_checkout", args={"product_id": PRODUCT, "quantity": 1}))
    with caplog.at_level(logging.INFO), \
         patch.object(main, "call_gemini_with_retry", model), \
         patch.object(main, "get_seller_catalog_context", AsyncMock(return_value=("Synthetic catalog", "Synthetic", []))), \
         patch.object(main, "get_active_orders_context", AsyncMock(return_value=None)), \
         patch.object(main.redis_store, "get_value", AsyncMock()) as cache, \
         patch.object(main, "resolve_and_anchor_order_items", AsyncMock()) as resolver, \
         patch.object(main, "http_post", AsyncMock()) as post:
        result = await main.chat_with_agent(request)
    assert result["generation_outcome"] == "SUCCESS" and expected in result["agent_reply"]
    model.assert_awaited_once(); cache.assert_not_awaited(); resolver.assert_not_awaited(); post.assert_not_awaited()
    assert "OLD_PRIVATE_TEST_MARKER" not in caplog.text and "212600000002" not in caplog.text
    assert "tool_name=prepare_checkout" in caplog.text and "reason=CHECKOUT_NAME_REQUIRED" in caplog.text
    assert "failure_category=CHECKOUT_NAME_REQUIRED" not in caplog.text


@pytest.mark.asyncio
async def test_missing_phone_does_not_reuse_historic_phone_or_instagram_participant():
    from app import main
    request = ai_request(history=[{"role": "CUSTOMER", "content": "Previous synthetic delivery phone 212600000002"}])
    with patch.object(main.redis_store, "get_value", AsyncMock()) as cache, \
         patch.object(main, "resolve_and_anchor_order_items", AsyncMock()) as resolver, \
         patch.object(main, "http_post", AsyncMock()) as post:
        result = await main.prepare_checkout_to_gateway(request, complete_prepare_args(delivery_phone=None), "bonjour")
    assert result.rejection_code == "INSTAGRAM_CHECKOUT_PHONE_REQUIRED"
    assert "212600000002" not in result and request.user_id not in result
    cache.assert_not_awaited(); resolver.assert_not_awaited(); post.assert_not_awaited()


@pytest.mark.asyncio
@pytest.mark.parametrize("phone_key", ["delivery_phone", "phone_number", "customer_phone", "phone"])
async def test_complete_prepare_aliases_preserve_raw_customer_phone_for_backend_proof(phone_key):
    from app import main
    args = complete_prepare_args(delivery_name=None, delivery_phone=None, customer_name="Synthetic recipient")
    args[phone_key] = "+212 (6) 00-00-00-01"
    quoted = context("AWAITING_CONFIRMATION")
    with patch.object(main, "resolve_and_anchor_order_items", AsyncMock(return_value={"outcome": "SUCCESS", "items": [{"product_id": PRODUCT, "product_name": "Synthetic product", "quantity": 1}]})), \
         patch.object(main, "http_post", AsyncMock(return_value=wire_response(200, quoted))) as post:
        result = await main.prepare_checkout_to_gateway(ai_request(), args, "bonjour")
    assert result["agent_reply"] == quoted["summary"]
    assert post.call_args.kwargs["json"]["deliveryPhone"] == args[phone_key]
    assert post.call_args.kwargs["json"]["deliveryName"] == "Synthetic recipient"
    post.assert_awaited_once()


@pytest.mark.asyncio
async def test_numeric_instagram_identity_is_not_accepted_as_customer_phone_even_when_length_is_valid():
    from app import main
    with patch.object(main, "http_post", AsyncMock()) as post, \
         patch.object(main, "resolve_and_anchor_order_items", AsyncMock()) as resolver:
        result = await main.prepare_checkout_to_gateway(ai_request(user_id="212600000001"),
                                                       complete_prepare_args(delivery_phone="+212600000001"), "bonjour")
    assert result.rejection_code == "INSTAGRAM_CHECKOUT_PHONE_REQUIRED"
    post.assert_not_awaited(); resolver.assert_not_awaited()

@pytest.mark.asyncio
@pytest.mark.parametrize("failure", ["EMPTY_201", "MALFORMED_JSON", "OPAQUE_409", "READ_TIMEOUT", "WRITE_TIMEOUT"])
async def test_instagram_ready_uncertain_domain_outcome_never_replays_or_confirms(failure):
    from app import main
    answer = wire_response(409 if failure == "OPAQUE_409" else 201, {})
    if failure == "MALFORMED_JSON":
        answer.json.side_effect = ValueError("synthetic malformed JSON")
    error = {"READ_TIMEOUT": httpx.ReadTimeout("synthetic"), "WRITE_TIMEOUT": httpx.WriteTimeout("synthetic")}.get(failure)
    post = AsyncMock(side_effect=error) if error else AsyncMock(return_value=answer)
    with patch.object(main, "http_post", post), patch.object(main, "call_gemini_with_retry", AsyncMock()) as model:
        result = await main.chat_with_agent(ai_request(message="bonjour", checkout_context=context()))
    assert "pas à nouveau" in result["agent_reply"] and "enregistrée et confirmée" not in result["agent_reply"]
    assert post.call_args.kwargs["json"]["idempotencyKey"] == "checkout:" + CHECKOUT
    post.assert_awaited_once(); model.assert_not_awaited()

@pytest.mark.asyncio
@pytest.mark.parametrize("batch", [False, True])
async def test_whatsapp_real_typed_receipt_finishes_before_any_model_retry(batch):
    from app import main
    args = dict(delivery_name="Synthetic recipient", delivery_phone="212600000001", city="Synthetic city",
                address="Synthetic address", items=[dict(product_id=PRODUCT, product_name="Synthetic product", quantity=1)])
    args["confirmation"] = dict(intent="CONFIRM_ORDER", explicit_approval=True, requested_changes=False, ambiguous=False)
    model = AsyncMock(side_effect=[model_answer(tool="submit_order", args=args), RuntimeError("synthetic second call must never occur")])
    request = main.ChatRequest(seller_id=SELLER, user_id="212600000001", channel="WHATSAPP",
                              conversation_id=CONVERSATION, message_id="synthetic-source", message="bghit synthetic product")
    with patch.object(main, "call_gemini_with_retry", model), \
         patch.object(main.redis_store, "get_history", AsyncMock(return_value=[])), \
         patch.object(main, "get_seller_catalog_context", AsyncMock(return_value=("Synthetic catalog", "Synthetic", []))), \
         patch.object(main, "get_active_orders_context", AsyncMock(return_value=None)), \
         patch.object(main, "resolve_and_anchor_order_items", AsyncMock(return_value={"outcome": "SUCCESS", "items": args["items"]})), \
         patch.object(main, "http_post", AsyncMock(return_value=wire_response(201, receipt()))) as post, \
         approved_purchase_transport(args["items"], [dict(id=PRODUCT, name="Synthetic product", price=10)], args):
        if batch:
            msg = main.BufferedMessage(type="text", content=request.message, timestamp=1000, seller_id=SELLER,
                                       sender_phone="212600000001", message_id="synthetic-source")
            result = await main.chat_with_agent_batch([msg], SELLER, request.user_id, conversation_id=CONVERSATION)
        else:
            result = await main.chat_with_agent(request)
    assert result["generation_outcome"] == "SUCCESS" and "تسجلات الطلبية ديالك بنجاح" in result["agent_reply"]
    assert model.await_count == 0 and post.await_count == 1
    assert post.call_args.kwargs["json"]["source"] == "AI"
    assert "checkoutId" not in post.call_args.kwargs["json"]
