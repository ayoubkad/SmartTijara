import copy
import asyncio
from decimal import Decimal
import json
from types import SimpleNamespace
from unittest.mock import AsyncMock, patch
import uuid

import pytest

from app import main
from app.pending_basket import PendingBasketStore
from test_shared_debounce import isolated_redis, redis_server
from test_bounded_tool_continuation import (
    APPROVAL, CHECKOUT, CONVERSATION, ORDER, PARTICIPANT, PHONE, PRODUCTS, SELLER,
    candidate_args, classification_response, dependencies, model_response, mutation_supported_response,
)
from whatsapp_test_support import commercial_quote


INTEGRATION = "27b73631-72d8-45b5-9ead-0fac3898a497"
HISTORY = [dict(role="AI", content="Ancienne commande confirmée : chargeur, ballon et balance de cuisine.")]
CORRECTED_SUMMARY = "Récapitulatif canonique : huile × 2, dattes × 2, miel × 1. Total : 590 MAD. Confirmez-vous ?"


class BasketRedis:
    def __init__(self):
        self.values = {}
        self.fail_next_write = False

    async def get(self, key):
        return self.values.get(key)

    async def eval(self, script, number_of_keys, key, presence, expected, replacement, ttl):
        assert number_of_keys == 1 and int(ttl) == 1800
        assert "setex" in script
        if self.fail_next_write:
            self.fail_next_write = False
            return 0
        current = self.values.get(key)
        if (presence == "MISSING" and current is not None) or (presence == "PRESENT" and current != expected):
            return 0
        self.values[key] = replacement
        return 1


def request(entry="instagram", *, sequence=1, message="Je veux acheter huile x2, dattes x3, miel x1.", history=None):
    instagram = entry == "instagram"
    values = dict(seller_id=SELLER, conversation_id=CONVERSATION,
                  channel="INSTAGRAM" if instagram else "WHATSAPP",
                  user_id=PARTICIPANT if instagram else PHONE,
                  request_id=str(uuid.UUID(int=sequence)), message_id=f"synthetic-source-{sequence}",
                  message=message, history=[] if history is None else history, reply_language="fr", ai_epoch=1,
                  source_timestamp=9990 + sequence)
    if instagram:
        values.update(integration_id=INTEGRATION,
                      message_fragments=[dict(message_id=values["message_id"], content=message, timestamp=9990 + sequence)])
    return main.ChatRequest(**values)


async def invoke(entry="instagram", **changes):
    req = request(entry, **changes)
    if entry == "whatsapp_batch":
        messages = [main.BufferedMessage(type="text", content=req.message, timestamp=9990 + changes.get("sequence", 1),
                    seller_id=SELLER, sender_phone=PHONE, message_id=req.message_id,
                    conversation_id=CONVERSATION, ai_epoch=1)]
        return await main.chat_with_agent_batch(messages, SELLER, PHONE, conversation_id=CONVERSATION)
    return await main.chat_with_agent(req)


@pytest.fixture
def recovery(dependencies):
    client = BasketRedis()
    store = PendingBasketStore(client, clock=lambda: 10000)
    products = copy.deepcopy(PRODUCTS)
    products[1]["stock"] = 2
    consent = SimpleNamespace(context=None, source=None, direct_quote=False, initial_delivery={})

    def purchase_response():
        value = dict(consent.context, source=consent.source, sources=[])
        return SimpleNamespace(status_code=200, json=lambda **kwargs: copy.deepcopy(value))

    async def lookup(identifiers, seller, *, strict=False):
        assert seller == SELLER and strict is True
        return [copy.deepcopy(product) for product in products if product["id"] in identifiers]

    async def post(url, **arguments):
        payload = arguments["json"]
        selected = {product["id"]: product for product in products}
        assert payload["sellerId"] == SELLER and payload["conversationId"] == CONVERSATION
        for item in payload["items"]:
            product = selected[item["productId"]]
            if product["stock"] is not None and item["quantity"] > product["stock"]:
                error = ({"code": "OUT_OF_STOCK"} if url.endswith("/checkout/prepare") else
                         {"errorCode": "INSUFFICIENT_STOCK", "failedProductName": product["name"],
                          "availableStock": product["stock"]})
                return SimpleNamespace(status_code=409, json=lambda **kwargs: error)
        total = sum(Decimal(str(selected[item["productId"]]["price"])) * item["quantity"] for item in payload["items"])
        if url.endswith("/whatsapp/purchase/quote"):
            delivery = {source: payload.get(target) for source, target in {
                "delivery_name": "deliveryName", "delivery_phone": "deliveryPhone",
                "city": "shippingCity", "address": "shippingAddress"}.items()}
            proposed = commercial_quote(payload["items"], products,
                purchase_id=consent.context["purchaseId"], delivery=delivery)
            proposed["status"] = (consent.context["status"]
                if proposed["fingerprint"] == consent.context["fingerprint"] else "QUOTED")
            consent.context = proposed
            return purchase_response()
        if url.endswith("/checkout/prepare"):
            context = dict(status="AWAITING_CONFIRMATION", checkoutId=CHECKOUT,
                           summaryRequestId=payload["requestId"], summary=CORRECTED_SUMMARY if total == 590 else
                           f"Récapitulatif canonique : total {total} MAD. Confirmez-vous ?",
                           reason="CHECKOUT_CONFIRMATION_REQUIRED", confirmationEligible=False)
            return SimpleNamespace(status_code=200, json=lambda **kwargs: context)
        assert url.endswith("/api/internal/orders")
        receipt = dict(id=ORDER, orderNumber="CMD-000042", status="CONFIRMED", sellerId=SELLER,
                       conversationId=CONVERSATION, duplicate=False, totalAmount=str(total), currency="MAD")
        return SimpleNamespace(status_code=201, json=lambda **kwargs: receipt)

    dependencies.lookup.side_effect = lookup
    dependencies.post.side_effect = post

    async def transport(url, **arguments):
        if url.endswith("/whatsapp/purchase/context"):
            payload = arguments["json"]
            assert payload["sellerId"] == SELLER and payload["conversationId"] == CONVERSATION
            assert payload["aiEpoch"] == 1
            if consent.context is None:
                consent.context = commercial_quote(candidate_args()["items"], products,
                    purchase_id=CHECKOUT, delivery=consent.initial_delivery)
            elif consent.source["messageId"] != payload["sourceMessageId"]:
                consent.context["status"] = "QUOTED"
            consent.source = dict(messageId=payload["sourceMessageId"], text="Current synthetic customer source")
            return purchase_response()
        if consent.direct_quote and url.endswith("/whatsapp/purchase/quote"):
            return purchase_response()
        return await dependencies.post(url, **arguments)

    with patch.object(main, "PendingBasketStore", return_value=store, create=True), \
         patch("app.pending_basket.PendingBasketStore", return_value=store), \
         patch.object(main, "http_post", side_effect=transport):
        yield SimpleNamespace(**vars(dependencies), client=client, store=store, products=products, consent=consent)


def basket_state(recovery):
    assert len(recovery.client.values) == 1
    return json.loads(next(iter(recovery.client.values.values())))


async def reject_initial_basket(recovery, entry="instagram"):
    arguments = candidate_args()
    if entry != "instagram":
        arguments["confirmation"] = copy.deepcopy(APPROVAL)
    tool = "prepare_checkout" if entry == "instagram" else "submit_order"
    recovery.model.side_effect = [model_response([(tool, arguments)]),
        classification_response("CART_COMPLETE") if entry == "instagram" else mutation_supported_response()]
    result = await invoke(entry, message="Je veux acheter et confirme huile x2, dattes x3, miel x1.")
    assert result["agent_reply"] and result["agent_reply"] != CORRECTED_SUMMARY
    state = basket_state(recovery)
    assert state["status"] == "ACTIVE"
    assert [item["quantity"] for item in state["items"]] == [2, 3, 1]
    assert dict(product_id=PRODUCTS[1]["id"], product_name=PRODUCTS[1]["name"],
                requested_quantity=3, available_quantity=2) in state["shortages"]
    return result


@pytest.mark.asyncio
async def test_exact_stock_incident_preserves_three_lines_then_prepares_corrected_590(recovery):
    shortage = await reject_initial_basket(recovery)
    assert PRODUCTS[1]["name"] in shortage["agent_reply"] and "2" in shortage["agent_reply"]
    corrected = candidate_args()
    corrected["items"][1]["quantity"] = 2
    recovery.model.side_effect = [model_response([("prepare_checkout", corrected)]), classification_response("CART_COMPLETE")]
    result = await invoke(sequence=2, message="sf dire ghire 2kg", history=HISTORY)
    assert result["agent_reply"] == CORRECTED_SUMMARY
    payload = recovery.post.await_args.kwargs["json"]
    assert [item["productId"] for item in payload["items"]] == [product["id"] for product in PRODUCTS]
    assert [item["quantity"] for item in payload["items"]] == [2, 2, 1]
    assert payload["sourceMessageId"] == "synthetic-source-2"
    assert payload["requestId"] == str(uuid.UUID(int=2))
    assert recovery.post.await_count == 2
    assert all(call.args[0].endswith("/checkout/prepare") for call in recovery.post.await_args_list)
    review_data = json.loads(recovery.model.await_args.kwargs["contents"][0].parts[0].text)
    assert [item["product_id"] for item in review_data["current_unconfirmed_basket"]["items"]] == [
        product["id"] for product in PRODUCTS]


@pytest.mark.asyncio
async def test_fresh_stock_loss_rejects_corrected_candidate_without_losing_other_lines(recovery):
    await reject_initial_basket(recovery)
    recovery.products[1]["stock"] = 1
    corrected = candidate_args()
    corrected["items"][1]["quantity"] = 2
    recovery.model.side_effect = [model_response([("prepare_checkout", corrected)]), classification_response("CART_COMPLETE")]
    result = await invoke(sequence=2, message="sf dire ghire 2kg")
    assert result["agent_reply"] != CORRECTED_SUMMARY
    state = basket_state(recovery)
    assert [item["quantity"] for item in state["items"]] == [2, 2, 1]
    assert state["shortages"][0]["available_quantity"] == 1
    assert state["shortages"][0]["requested_quantity"] == 2
    assert state["status"] == "ACTIVE"


@pytest.mark.asyncio
@pytest.mark.parametrize("entry", ["instagram", "whatsapp_single", "whatsapp_batch"])
async def test_replayed_source_never_repeats_rejected_business_operation(entry, recovery):
    await reject_initial_basket(recovery, entry)
    previous_calls = recovery.post.await_count
    previous_state = basket_state(recovery)
    recovery.model.side_effect = [AssertionError("A replay must stop before the provider")]
    result = await invoke(entry, message="Je veux acheter et confirme huile x2, dattes x3, miel x1.")
    assert result["agent_reply"]
    assert recovery.post.await_count == previous_calls
    assert basket_state(recovery) == previous_state


@pytest.mark.asyncio
@pytest.mark.parametrize("entry", ["instagram", "whatsapp_single", "whatsapp_batch"])
@pytest.mark.parametrize("message", [
    "اجعل كمية التمر كيلوغرامين فقط",
    "خلي غير جوج ديال التمر",
    "Mettez seulement deux kilos de dattes.",
    "Make the dates two kilos only.",
    "sf dire ghire 2kg",
    "Dattes غير 2kg والباقي كيف ما هو",
])
async def test_one_line_quantity_correction_merges_only_into_owned_active_candidate(message, entry, recovery):
    await reject_initial_basket(recovery, entry)
    arguments = dict(items=[dict(product_id=PRODUCTS[1]["id"], quantity=2)])
    if entry != "instagram":
        arguments["confirmation"] = copy.deepcopy(APPROVAL)
    tool = "prepare_checkout" if entry == "instagram" else "submit_order"
    recovery.model.side_effect = [model_response([(tool, arguments)]),
        classification_response("CART_COMPLETE") if entry == "instagram" else mutation_supported_response()]
    result = await invoke(entry, sequence=2, message=message, history=HISTORY)
    assert result["agent_reply"]
    payload = recovery.post.await_args.kwargs["json"]
    assert [item["productId"] for item in payload["items"]] == [product["id"] for product in PRODUCTS]
    assert [item["quantity"] for item in payload["items"]] == [2, 2, 1]
    assert payload["deliveryPhone"] == PHONE
    if entry == "instagram":
        assert result["agent_reply"] == CORRECTED_SUMMARY
        assert recovery.post.await_args.args[0].endswith("/checkout/prepare")
    else:
        assert recovery.post.await_args.args[0].endswith("/whatsapp/purchase/quote")
        assert recovery.consent.context["status"] == "QUOTED"
        assert "المجموع: 590 درهم" in result["agent_reply"]
        assert all(not call.args[0].endswith("/api/internal/orders") for call in recovery.post.await_args_list)
        assert "checkoutId" not in payload and "requestId" not in payload


@pytest.mark.asyncio
async def test_concurrent_basket_revision_during_review_prevents_gateway_post(recovery):
    await reject_initial_basket(recovery)
    previous_calls = recovery.post.await_count
    corrected = candidate_args()
    corrected["items"][1]["quantity"] = 2
    count = 0

    async def race(*arguments, **keywords):
        nonlocal count
        count += 1
        if count == 1:
            return model_response([("prepare_checkout", corrected)])
        assert count == 2
        key = next(iter(recovery.client.values))
        current = json.loads(recovery.client.values[key])
        current["revision"] += 1
        recovery.client.values[key] = json.dumps(current)
        return classification_response("CART_COMPLETE")

    recovery.model.side_effect = race
    result = await invoke(sequence=2, message="sf dire ghire 2kg")
    assert result["agent_reply"] != CORRECTED_SUMMARY
    assert recovery.post.await_count == previous_calls


@pytest.mark.asyncio
@pytest.mark.parametrize("action,ambiguous", [("CANCEL", False), ("SET_QUANTITY", True), ("UNCLEAR", False)])
async def test_cancel_or_ambiguous_update_never_runs_business_operation(action, ambiguous, recovery):
    await reject_initial_basket(recovery)
    previous_calls = recovery.post.await_count
    recovery.model.side_effect = [model_response([("update_basket", dict(action=action, ambiguous=ambiguous,
                                        target_product_id=PRODUCTS[1]["id"], quantity=2))])]
    result = await invoke(sequence=2, message="Annulez ce panier." if action == "CANCEL" else "غير جوج كيلو")
    assert result["agent_reply"] and result["agent_reply"] != CORRECTED_SUMMARY
    assert recovery.post.await_count == previous_calls
    state = basket_state(recovery)
    if action == "CANCEL":
        assert state["status"] == "CANCELLED" and state["items"] == []
    else:
        assert [item["quantity"] for item in state["items"]] == [2, 3, 1]


@pytest.mark.asyncio
async def test_remove_shortage_item_preserves_both_unaffected_lines(recovery):
    await reject_initial_basket(recovery)
    corrected = candidate_args()
    corrected["items"] = [corrected["items"][0], corrected["items"][2]]
    recovery.model.side_effect = [
        model_response([("update_basket", dict(action="REMOVE_ITEM", ambiguous=False,
                                              target_product_id=PRODUCTS[1]["id"]))]),
        model_response([("prepare_checkout", corrected)]),
        classification_response("CART_COMPLETE"),
    ]
    result = await invoke(sequence=2, message="Supprimez seulement les dattes, gardez huile et miel.")
    assert result["agent_reply"]
    payload = recovery.post.await_args.kwargs["json"]
    assert [item["productId"] for item in payload["items"]] == [PRODUCTS[0]["id"], PRODUCTS[2]["id"]]
    assert [item["quantity"] for item in payload["items"]] == [2, 1]


@pytest.mark.asyncio
async def test_verified_substitution_preserves_other_products_and_revalidates_replacement(recovery):
    await reject_initial_basket(recovery)
    substitute = dict(id="f2117827-6b22-4822-9a14-bc6ce190a621", name="Dattes alternatives 1kg", price=110, stock=5)
    recovery.products.append(substitute)
    corrected = candidate_args()
    corrected["items"][1] = dict(product_id=substitute["id"], product_name=substitute["name"], quantity=2)
    recovery.model.side_effect = [
        model_response([("update_basket", dict(action="REPLACE_ITEM", ambiguous=False,
                                              target_product_id=PRODUCTS[1]["id"],
                                              replacement_product_id=substitute["id"], quantity=2))]),
        model_response([("prepare_checkout", corrected)]),
        classification_response("CART_COMPLETE"),
    ]
    result = await invoke(sequence=2, message="Remplacez seulement les dattes par deux dattes alternatives.")
    assert result["agent_reply"]
    payload = recovery.post.await_args.kwargs["json"]
    assert [item["productId"] for item in payload["items"]] == [PRODUCTS[0]["id"], substitute["id"], PRODUCTS[2]["id"]]
    assert [item["quantity"] for item in payload["items"]] == [2, 2, 1]


@pytest.mark.asyncio
async def test_substitution_cannot_select_unknown_or_foreign_seller_product(recovery):
    await reject_initial_basket(recovery)
    previous_calls = recovery.post.await_count
    recovery.model.side_effect = [model_response([("update_basket", dict(action="REPLACE_ITEM", ambiguous=False,
                                  target_product_id=PRODUCTS[1]["id"],
                                  replacement_product_id="9b76b730-3951-4673-90bb-83dd7e77da94", quantity=2))])]
    result = await invoke(sequence=2, message="Remplacez les dattes par cet autre produit.")
    assert result["agent_reply"]
    assert recovery.post.await_count == previous_calls
    assert [item["product_id"] for item in basket_state(recovery)["items"]] == [product["id"] for product in PRODUCTS]


@pytest.mark.asyncio
@pytest.mark.parametrize("entry", ["instagram", "whatsapp_single", "whatsapp_batch"])
async def test_out_of_order_correction_cannot_overwrite_newer_basket(entry, recovery):
    await reject_initial_basket(recovery, entry)
    previous_calls = recovery.post.await_count
    previous_state = basket_state(recovery)
    recovery.model.side_effect = [AssertionError("A stale source must stop before the provider")]
    result = await invoke(entry, sequence=0, message="Ancienne correction de quantité.")
    assert result["agent_reply"]
    assert recovery.post.await_count == previous_calls
    assert basket_state(recovery) == previous_state


@pytest.mark.asyncio
async def test_two_shortages_need_explicit_quantity_target(recovery):
    recovery.products[2]["stock"] = 0
    await reject_initial_basket(recovery)
    previous_calls = recovery.post.await_count
    recovery.model.side_effect = [model_response([("update_basket", dict(action="SET_QUANTITY", ambiguous=False, quantity=2))])]
    result = await invoke(sequence=2, message="غير جوج كيلو")
    assert result["agent_reply"]
    assert recovery.post.await_count == previous_calls
    assert [item["quantity"] for item in basket_state(recovery)["items"]] == [2, 3, 1]


@pytest.mark.asyncio
async def test_empty_provider_reply_after_stock_rejection_retains_verified_candidate(recovery):
    await reject_initial_basket(recovery)
    previous_calls = recovery.post.await_count
    recovery.model.side_effect = [SimpleNamespace(candidates=[]) for _ in range(3)]
    result = await invoke(sequence=2, message="sf dire ghire 2kg")
    assert result["agent_reply"] and result["agent_reply"] != CORRECTED_SUMMARY
    assert recovery.post.await_count == previous_calls
    assert [item["quantity"] for item in basket_state(recovery)["items"]] == [2, 3, 1]


@pytest.mark.asyncio
@pytest.mark.parametrize("entry", ["instagram", "whatsapp_batch"])
async def test_chronological_fragment_correction_keeps_other_basket_lines(entry, recovery):
    await reject_initial_basket(recovery, entry)
    texts = ["خلي التمر", "غير جوج", "والباقي كيف ما هو"]
    fragments = [dict(message_id=f"synthetic-correction-{index}", content=text, timestamp=9992 + index / 10)
                 for index, text in enumerate(texts)]
    arguments = dict(items=[dict(product_id=PRODUCTS[1]["id"], quantity=2)])
    tool = "prepare_checkout" if entry == "instagram" else "submit_order"
    if entry != "instagram":
        arguments["confirmation"] = copy.deepcopy(APPROVAL)
    recovery.model.side_effect = [model_response([(tool, arguments)]),
        classification_response("CART_COMPLETE") if entry == "instagram" else mutation_supported_response()]
    if entry == "instagram":
        req = request(sequence=2, message=" ".join(texts)).model_copy(update={
            "message_fragments": [main.ChatMessageFragment(**fragment) for fragment in fragments]})
        result = await main.chat_with_agent(req)
    else:
        messages = [main.BufferedMessage(type="text", seller_id=SELLER, sender_phone=PHONE,
                    conversation_id=CONVERSATION, ai_epoch=1, **fragment) for fragment in fragments]
        result = await main.chat_with_agent_batch(messages, SELLER, PHONE, conversation_id=CONVERSATION)
    assert result["agent_reply"]
    payload = recovery.post.await_args.kwargs["json"]
    assert [item["productId"] for item in payload["items"]] == [product["id"] for product in PRODUCTS]
    assert [item["quantity"] for item in payload["items"]] == [2, 2, 1]
    assert recovery.post.await_count == 2


@pytest.mark.asyncio
@pytest.mark.parametrize("stock", [0, None])
async def test_zero_stock_is_a_shortage_but_null_stock_is_unbounded(stock, recovery):
    recovery.products[1]["stock"] = stock
    recovery.model.side_effect = [model_response([("prepare_checkout", candidate_args())]),
                                  classification_response("CART_COMPLETE")]
    result = await invoke()
    assert result["agent_reply"]
    recovery.post.assert_awaited_once()
    state = basket_state(recovery)
    if stock == 0:
        assert state["status"] == "ACTIVE"
        assert state["shortages"][0]["available_quantity"] == 0
        assert state["shortages"][0]["requested_quantity"] == 3
    else:
        assert state["status"] == "PREPARED"
        assert state["shortages"] == []
        assert "720" in result["agent_reply"]


@pytest.mark.asyncio
async def test_incomplete_delivery_retains_verified_lines_for_next_partial_correction(recovery):
    incomplete = candidate_args(address=None)
    recovery.model.side_effect = [model_response([("prepare_checkout", incomplete)]),
                                  classification_response("CART_COMPLETE")]
    result = await invoke(message="Je veux huile x2, dattes x3 et miel x1; il reste mon adresse à communiquer.")
    assert result["agent_reply"]
    recovery.post.assert_not_awaited()
    state = basket_state(recovery)
    assert [item["quantity"] for item in state["items"]] == [2, 3, 1]
    assert state["status"] == "ACTIVE"
    partial = dict(address="Synthetic address", items=[dict(product_id=PRODUCTS[1]["id"], quantity=2)])
    recovery.model.side_effect = [model_response([("prepare_checkout", partial)]), classification_response("CART_COMPLETE")]
    result = await invoke(sequence=2, message="Mon adresse est Synthetic address, et seulement deux kilos de dattes.")
    assert result["agent_reply"] == CORRECTED_SUMMARY
    recovery.post.assert_awaited_once()
    payload = recovery.post.await_args.kwargs["json"]
    assert [item["productId"] for item in payload["items"]] == [product["id"] for product in PRODUCTS]
    assert [item["quantity"] for item in payload["items"]] == [2, 2, 1]


@pytest.mark.asyncio
@pytest.mark.parametrize("entry", ["whatsapp_single", "whatsapp_batch"])
async def test_active_candidate_does_not_turn_explicit_confirmed_order_amendment_into_new_order(entry, recovery):
    await reject_initial_basket(recovery, entry)
    previous_calls = recovery.post.await_count
    recovery.orders.return_value = "CMD-000001 | CONFIRMED | Chargeur x1 | PRODUCT_NAMES=[\"Chargeur\"]"
    arguments = dict(items=[dict(product_id=PRODUCTS[1]["id"], quantity=2)], confirmation=copy.deepcopy(APPROVAL))
    recovery.model.side_effect = [model_response([("submit_order", arguments)])]
    result = await invoke(entry, sequence=2, message="خلي غير جوج فالطلبية CMD-000001")
    assert result["agent_reply"]
    assert recovery.post.await_count == previous_calls
    assert [item["quantity"] for item in basket_state(recovery)["items"]] == [2, 3, 1]


@pytest.mark.asyncio
@pytest.mark.parametrize("entry", ["whatsapp_single", "whatsapp_batch"])
@pytest.mark.parametrize("explicit_target", [False, True])
async def test_active_candidate_amendment_requires_customer_explicit_order_reference(explicit_target, entry, recovery):
    await reject_initial_basket(recovery, entry)
    recovery.orders.return_value = "CMD-000001 | CONFIRMED | Chargeur x1 | PRODUCT_NAMES=[\"Chargeur\"]"
    arguments = dict(order_number="CMD-999999", quantity=2)
    recovery.model.side_effect = [model_response([("amend_order", arguments)]),
                                  model_response(text="La modification demandée a été traitée.")]
    message = "خلي غير جوج فالطلبية CMD-000001" if explicit_target else "خلي غير جوج ديال التمر"
    amendment = AsyncMock(return_value="Synthetic existing-order amendment response")
    with patch.object(main, "amend_order_to_gateway", amendment):
        result = await invoke(entry, sequence=2, message=message)
    assert result["agent_reply"]
    if explicit_target:
        amendment.assert_awaited_once()
        assert amendment.await_args.args[-1]["order_number"] == "CMD-000001"
    else:
        amendment.assert_not_awaited()
    assert [item["quantity"] for item in basket_state(recovery)["items"]] == [2, 3, 1]


@pytest.mark.asyncio
@pytest.mark.parametrize("partial_candidate", [False, True])
async def test_final_standalone_quantity_fragment_updates_only_dates_in_pending_batch(partial_candidate, recovery):
    await reject_initial_basket(recovery, "whatsapp_batch")
    arguments = candidate_args(confirmation=copy.deepcopy(APPROVAL))
    if partial_candidate:
        arguments["items"] = [dict(product_id=PRODUCTS[1]["id"], quantity=3)]
    else:
        arguments["items"][1]["quantity"] = 2
    recovery.model.side_effect = [model_response([("submit_order", arguments)]), mutation_supported_response()]
    messages = [main.BufferedMessage(type="text", content=text, timestamp=9992 + index / 10,
                message_id=f"synthetic-standalone-{index}", seller_id=SELLER, sender_phone=PHONE,
                conversation_id=CONVERSATION, ai_epoch=1) for index, text in enumerate(["خلي التمر", "2"])]
    result = await main.chat_with_agent_batch(messages, SELLER, PHONE, conversation_id=CONVERSATION)
    assert result["agent_reply"]
    assert recovery.post.await_count == 2
    payload = recovery.post.await_args.kwargs["json"]
    assert [item["productId"] for item in payload["items"]] == [product["id"] for product in PRODUCTS]
    assert [item["quantity"] for item in payload["items"]] == [2, 2, 1]
    review_data = json.loads(recovery.model.await_args.kwargs["contents"][0].parts[0].text)
    assert [item["quantity"] for item in review_data["proposed_basket"]["items"]] == [2, 2, 1]


def ready_context():
    arguments = candidate_args()
    return dict(status="READY", checkoutId=CHECKOUT, summaryRequestId=str(uuid.UUID(int=100)),
        orderCommand=dict(deliveryName=arguments["delivery_name"], deliveryPhone=PHONE,
            shippingCity=arguments["city"], shippingAddress=arguments["address"],
            idempotencyKey="checkout:" + CHECKOUT,
            items=[dict(productId=product["id"], productName=product["name"], quantity=quantity,
                        agreedUnitPrice=product["price"]) for product, quantity in zip(PRODUCTS, [2, 3, 1])]))


@pytest.mark.asyncio
async def test_canonical_submission_stock_loss_creates_recoverable_candidate_after_cache_expiry(recovery):
    req = request().model_copy(update={"checkout_context": ready_context()})
    result = await main.chat_with_agent(req)
    assert PRODUCTS[1]["name"] in result["agent_reply"]
    recovery.model.assert_not_awaited()
    state = basket_state(recovery)
    assert state["status"] == "ACTIVE" and [item["quantity"] for item in state["items"]] == [2, 3, 1]
    assert state["shortages"][0]["available_quantity"] == 2
    recovery.model.side_effect = [model_response([("prepare_checkout", dict(
        items=[dict(product_id=PRODUCTS[1]["id"], quantity=2)]))]), classification_response("CART_COMPLETE")]
    corrected = await invoke(sequence=2, message="Seulement deux kilos de dattes, le reste inchangé.")
    assert corrected["agent_reply"] == CORRECTED_SUMMARY
    assert recovery.post.await_count == 2
    assert [item["quantity"] for item in recovery.post.await_args.kwargs["json"]["items"]] == [2, 2, 1]


@pytest.mark.asyncio
async def test_ambiguous_canonical_submission_without_cached_candidate_blocks_blind_replay(recovery):
    import httpx
    recovery.post.side_effect = httpx.ReadTimeout("Synthetic lost acknowledgement")
    req = request().model_copy(update={"checkout_context": ready_context()})
    result = await main.chat_with_agent(req)
    assert result["agent_reply"] and result.get("order_receipt") is None
    assert basket_state(recovery)["status"] == "UNKNOWN"
    assert basket_state(recovery)["items"] == []
    later = request(sequence=2).model_copy(update={"checkout_context": ready_context()})
    repeated = await main.chat_with_agent(later)
    assert repeated["agent_reply"] and repeated.get("order_receipt") is None
    recovery.post.assert_awaited_once()
    recovery.model.assert_not_awaited()
    receipt = dict(id=ORDER, orderNumber="CMD-000042", status="CONFIRMED", sellerId=SELLER,
        conversationId=CONVERSATION, duplicate=True, totalAmount="720.00", currency="MAD")
    settled = request(sequence=3).model_copy(update={"checkout_context": dict(
        status="CONSUMED", reason="ALREADY_CONFIRMED", checkoutId=CHECKOUT, receipt=receipt)})
    confirmed = await main.chat_with_agent(settled)
    assert confirmed["order_receipt"]["id"] == ORDER
    assert basket_state(recovery)["status"] == "COMPLETED"
    recovery.post.assert_awaited_once()


@pytest.mark.asyncio
@pytest.mark.parametrize("entry", ["instagram", "whatsapp_single", "whatsapp_batch"])
async def test_quantity_only_shortage_correction_never_uses_last_search_neighbor(entry, recovery):
    await reject_initial_basket(recovery, entry)
    arguments = dict(quantity=2)
    if entry != "instagram":
        arguments["confirmation"] = copy.deepcopy(APPROVAL)
    tool = "prepare_checkout" if entry == "instagram" else "submit_order"
    recovery.model.side_effect = [model_response([(tool, arguments)]),
        classification_response("CART_COMPLETE") if entry == "instagram" else mutation_supported_response()]
    with patch.object(main.redis_store, "get_value", AsyncMock(return_value=PRODUCTS[0]["id"])):
        result = await invoke(entry, sequence=2, message="sf dire ghire 2kg")
    assert result["agent_reply"]
    assert recovery.post.await_count == 2
    assert [item["quantity"] for item in recovery.post.await_args.kwargs["json"]["items"]] == [2, 2, 1]


@pytest.mark.asyncio
@pytest.mark.parametrize("entry", ["instagram", "whatsapp_single", "whatsapp_batch"])
async def test_cancelled_order_submission_retains_unknown_outcome_and_never_blindly_replays(entry, recovery):
    if entry != "instagram":
        recovery.consent.initial_delivery = {field: candidate_args()[field]
            for field in ("delivery_name", "delivery_phone", "city", "address")}
        recovery.consent.direct_quote = True
    recovery.post.side_effect = asyncio.CancelledError()
    recovery.model.side_effect = [model_response([("submit_order", candidate_args(confirmation=APPROVAL))]),
                                  classification_response("CART_COMPLETE")]
    with pytest.raises(asyncio.CancelledError):
        if entry == "instagram":
            await main.chat_with_agent(request().model_copy(update={"checkout_context": ready_context()}))
        else:
            await invoke(entry)
    assert basket_state(recovery)["status"] == "UNKNOWN"
    model_calls = recovery.model.await_count
    result = await invoke(entry, sequence=2, message="Je confirme encore.")
    assert result["agent_reply"] and result.get("order_receipt") is None
    recovery.post.assert_awaited_once()
    assert recovery.model.await_count == model_calls


@pytest.mark.asyncio
@pytest.mark.parametrize("entry", ["instagram", "whatsapp_single", "whatsapp_batch"])
async def test_unavailable_owned_candidate_store_fails_closed_before_model_or_business_post(entry, recovery):
    with patch.object(recovery.client, "get", AsyncMock(side_effect=ConnectionError("Synthetic cache outage"))):
        result = await invoke(entry)
    assert result["agent_reply"] and result.get("order_receipt") is None
    assert any(marker in result["agent_reply"] for marker in ("ne peux pas vérifier", "ما قدرناش نتحققو", "cannot verify"))
    recovery.model.assert_not_awaited()
    recovery.post.assert_not_awaited()


@pytest.mark.asyncio
@pytest.mark.parametrize("entry", ["instagram", "whatsapp_single"])
async def test_owned_candidate_lua_cas_ttl_and_completion_against_disposable_redis(entry, isolated_redis):
    store = PendingBasketStore(isolated_redis, clock=lambda: 10000)
    arguments = candidate_args()
    delivery = {key: arguments[key] for key in ("delivery_name", "delivery_phone", "city", "address")}
    initial = await store.claim_turn(request(entry))
    initial = await store.save(initial, arguments["items"], delivery, [dict(
        product_id=PRODUCTS[1]["id"], requested_quantity=3, available_quantity=2)], reason="OUT_OF_STOCK")
    assert initial.active and 0 < await isolated_redis.ttl(initial.key) <= 1800
    older = await store.claim_turn(request(entry, sequence=2))
    newer = await store.claim_turn(request(entry, sequence=3))
    arguments["items"][1]["quantity"] = 2
    rejected = await store.save(older, arguments["items"], delivery)
    assert not rejected.writable and rejected.reason == "CAS_CONFLICT"
    corrected = await store.save(newer, arguments["items"], delivery)
    assert corrected.active and [item["quantity"] for item in corrected.state["items"]] == [2, 2, 1]
    assert await store.current(corrected) and not await store.current(older)
    completed = await store.close(corrected, "COMPLETED")
    assert completed.writable and completed.state["items"] == []
    independent = await store.claim_turn(request(entry, sequence=4))
    assert independent.writable and independent.state["status"] == "EMPTY" and independent.state["items"] == []
