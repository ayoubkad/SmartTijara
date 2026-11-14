import copy
import hashlib
import json
import uuid
from decimal import Decimal
from types import SimpleNamespace
from unittest.mock import patch

import pytest
import httpx

from app import main
from app.whatsapp_purchase import (
    canonical_summary, is_clear_quote_confirmation, parse_decisions, review_mutation,
    source_identity, verified_context,
)
from app.pending_basket import PendingBasketStore
from test_bounded_tool_continuation import (
    APPROVAL, CONVERSATION, ORDER, PHONE, PRODUCTS, SELLER, dependencies, model_response,
)
from test_stock_basket_recovery import BasketRedis
from test_trusted_basket import quote


def decision(*values):
    return SimpleNamespace(candidates=[SimpleNamespace(content=SimpleNamespace(
        role="model", parts=[SimpleNamespace(text=json.dumps({"decisions": list(values)}))]))])


def selected():
    return [{"product_id": product["id"], "product_name": product["name"], "quantity": 1}
            for product in (PRODUCTS[0], PRODUCTS[2])]


DELIVERY = dict(delivery_name="Client Test", delivery_phone=PHONE, city="Rabat", address="Adresse test")


@pytest.fixture
def purchase(dependencies):
    client = BasketRedis()
    store = PendingBasketStore(client, clock=lambda: 10000)
    state = SimpleNamespace(context=None, source=None, order_posts=[], reviews=[], prices={}, fake_source=False,
                            receipts={}, quote_posts=[], responses=[], stock={}, lose_ack=False, lose_cache_close=False)
    dependencies.catalog.return_value = ("Synthetic owned catalog", "Grocery", copy.deepcopy(PRODUCTS))

    async def provider(**arguments):
        main._private_model_calls.set(main._private_model_calls.get() + 1)
        assert main._private_model_calls.get() <= 3
        return state.responses.pop(0)

    async def lookup(identifiers, seller, *, strict=False):
        assert seller == SELLER and strict
        return [dict(product, stock=state.stock.get(product["id"], product["stock"]))
                for product in PRODUCTS if product["id"] in identifiers]

    async def post(url, **arguments):
        payload = arguments["json"]
        assert payload["sellerId"] == SELLER and payload["conversationId"] == CONVERSATION
        source = dict(state.source, messageId="not-a-customer-source") if state.fake_source else state.source
        if url.endswith("/purchase/context"):
            body = dict(state.context or {"status": "NONE"}, source=source, sources=[source])
            if body.get("status") == "CONSUMED":
                body["receipt"] = dict(body["receipt"], duplicate=True)
        elif url.endswith("/purchase/review"):
            assert payload["reviewSourceMessageId"] == state.source["messageId"]
            assert payload["fingerprint"] == state.context["fingerprint"]
            state.reviews.append(copy.deepcopy(payload))
            proposed = payload["decision"]
            state.context["status"] = ("APPROVED" if proposed == "APPROVE" else
                "CANCELLED" if proposed == "CANCEL" else state.context["status"] if proposed == "CONTINUE" else "QUOTED")
            body = dict(state.context, source=source, sources=[])
        elif url.endswith("/purchase/quote"):
            state.quote_posts.append(copy.deepcopy(payload))
            items, subtotal, total, discount = [], Decimal("0.00"), Decimal("0.00"), Decimal("0.00")
            for item in payload["items"]:
                product = next(product for product in PRODUCTS if product["id"] == item["productId"])
                available = state.stock.get(product["id"], product["stock"])
                if available is not None and item["quantity"] > available:
                    return SimpleNamespace(status_code=409, json=lambda **kwargs: dict(errorCode="INSUFFICIENT_STOCK"))
                price = Decimal(str(state.prices.get(product["id"], product["price"])))
                unit = Decimal(str(item["agreedUnitPrice"])) if item.get("agreedUnitPrice") is not None else price
                quantity = item["quantity"]
                items.append(dict(productId=product["id"], productName=product["name"], quantity=quantity,
                    catalogUnitPrice=f"{price:.2f}", unitPrice=f"{unit:.2f}",
                    lineDiscount=f"{(price-unit)*quantity:.2f}", lineTotal=f"{unit*quantity:.2f}"))
                subtotal += price * quantity
                total += unit * quantity
                discount += (price-unit) * quantity
            fingerprint = hashlib.sha256(json.dumps(items, sort_keys=True).encode()).hexdigest()
            prior = state.context or {}
            delivery = {key: payload.get(key) for key in ("deliveryName", "deliveryPhone", "shippingCity", "shippingAddress")}
            old_delivery = prior.get("delivery", {})
            changed_delivery = any(old_delivery.get(key) is not None and delivery.get(key) is not None
                                   and old_delivery[key] != delivery[key] for key in delivery)
            approved = prior.get("status") == "APPROVED" and prior.get("fingerprint") == fingerprint and not changed_delivery
            state.context = dict(status="APPROVED" if approved else "QUOTED", purchaseId=payload["purchaseId"] or str(uuid.uuid4()),
                fingerprint=fingerprint, currency="MAD", items=items, subtotal=f"{subtotal:.2f}",
                discount=f"{discount:.2f}", total=f"{total:.2f}", additionalCharges="0.00", delivery=delivery,
                summary="هادي الطلبية ديالك:\n\n" + "\n\n".join(
                    f"• {item['productName']}\n  الكمية: {item['quantity']} — الثمن للوحدة: {Decimal(item['unitPrice']):f} درهم"
                    for item in items) + f"\n\nالمجموع: {total.normalize():f} درهم\n\nواش كتأكد هاد الطلبية؟")
            body = dict(state.context, source=source, sources=[])
        else:
            assert url.endswith("/api/internal/orders")
            assert state.context["status"] == "APPROVED"
            assert payload["sourceMessageId"] == state.source["messageId"]
            assert payload["purchaseId"] == state.context["purchaseId"]
            assert payload["purchaseFingerprint"] == state.context["fingerprint"]
            assert payload["idempotencyKey"] == "wapp:" + payload["purchaseId"]
            state.order_posts.append(copy.deepcopy(payload))
            receipt = dict(id=ORDER, orderNumber="CMD-000042", status="CONFIRMED", sellerId=SELLER,
                conversationId=CONVERSATION, duplicate=False, totalAmount=state.context["total"], currency="MAD")
            state.context.update(status="CONSUMED", receipt=receipt)
            if state.lose_ack:
                raise httpx.ReadTimeout("Synthetic lost acknowledgement")
            if state.lose_cache_close:
                client.fail_next_write = True
            return SimpleNamespace(status_code=201, json=lambda **kwargs: receipt)
        return SimpleNamespace(status_code=200, json=lambda **kwargs: copy.deepcopy(body))

    dependencies.post.side_effect = post
    dependencies.model.side_effect = provider
    dependencies.lookup.side_effect = lookup

    async def invoke(entry="single", *, sequence=1, text="Je choisis huile et miel.", responses=()):
        state.source = dict(messageId=f"source-{sequence}", text=text, occurredAt=f"2026-10-23T00:00:{sequence:02d}Z")
        state.responses = list(responses)
        if entry == "batch":
            messages = [main.BufferedMessage(type="text", content=text, timestamp=9990 + sequence,
                seller_id=SELLER, sender_phone=PHONE, message_id=state.source["messageId"],
                conversation_id=CONVERSATION, ai_epoch=1)]
            return await main.chat_with_agent_batch(messages, SELLER, PHONE, conversation_id=CONVERSATION)
        request = main.ChatRequest(seller_id=SELLER, conversation_id=CONVERSATION, user_id=PHONE,
            message_id=state.source["messageId"], message=text, source_timestamp=9990 + sequence,
            ai_epoch=1, history=[], reply_language="fr")
        return await main.chat_with_agent(request)

    with patch.object(main, "PendingBasketStore", return_value=store):
        yield SimpleNamespace(**vars(dependencies), state=state, invoke=invoke, client=client)


async def start(purchase, entry="single"):
    result = await purchase.invoke(entry, responses=[model_response([("update_basket", {
        "action": "SELECT_ITEMS", "ambiguous": False, "items": selected()})]), decision("CONTINUE")])
    assert result["agent_reply"] == purchase.state.context["summary"]
    assert "المجموع: 235 درهم" in result["agent_reply"]
    assert not purchase.state.order_posts
    return result


@pytest.mark.asyncio
async def test_mutation_review_preserves_postgres_decimal_prices():
    proposed = {"items": [{**item, "catalog_price": price} for item, price in
                         zip(selected(), [Decimal("95.00"), Decimal("140.00")])]}

    async def invoke(*, contents, config, deadline):
        payload = json.loads(contents[0].parts[0].text)
        assert [item["catalog_price"] for item in payload["proposed_basket"]["items"]] == ["95.00", "140.00"]
        return decision("CONTINUE")

    assert await review_mutation({"source": {"text": "Je choisis une huile et un miel."}},
                                 {"items": []}, proposed, "SELECT_ITEMS", invoke=invoke, deadline=None)
    assert proposed["items"][0]["catalog_price"] == Decimal("95.00")


@pytest.mark.asyncio
@pytest.mark.parametrize("price", [object(), Decimal("NaN"), Decimal("Infinity")])
async def test_mutation_review_does_not_coerce_unsupported_prices(price):
    async def invoke(**arguments):
        pytest.fail("Invalid review data must not reach the provider")

    with pytest.raises(TypeError):
        await review_mutation({"source": {"text": "Je choisis une huile."}}, {"items": []},
            {"items": [{**selected()[0], "catalog_price": price}]}, "SELECT_ITEMS", invoke=invoke, deadline=None)


@pytest.mark.asyncio
@pytest.mark.parametrize("entry", ["single", "batch"])
@pytest.mark.parametrize("product_identity", ["id", "name"])
async def test_selection_with_postgres_numeric_prices_returns_quote(purchase, entry, product_identity):
    products = [dict(product, price=Decimal(str(product["price"]))) for product in PRODUCTS]
    purchase.lookup.side_effect = None
    purchase.lookup.return_value = products
    purchase.pages.return_value = products
    items = selected()
    if product_identity == "name":
        items = [{key: value for key, value in item.items() if key != "product_id"} for item in items]
    result = await purchase.invoke(entry,
        text="سلام، بغيت نشري وحدة ديال Huile d'Olive Extra Vierge 1L ووحدة ديال Miel Pur de Thym 500g.",
        responses=[model_response([("update_basket", {"action": "SELECT_ITEMS", "ambiguous": False,
                                                      "items": items})]), decision("CONTINUE")])
    assert result["generation_outcome"] == "SUCCESS" and result["failure_category"] == "NONE"
    assert "المجموع: 235 درهم" in result["agent_reply"] and "واش كتأكد هاد الطلبية؟" in result["agent_reply"]
    assert purchase.state.context["status"] == "QUOTED" and not purchase.state.order_posts
    assert [item["productId"] for item in purchase.state.context["items"]] == [PRODUCTS[0]["id"], PRODUCTS[2]["id"]]
    assert [item["quantity"] for item in purchase.state.context["items"]] == [1, 1]
    cached = json.loads(next(iter(purchase.client.values.values())))
    assert cached["status"] == "ACTIVE" and len(cached["items"]) == 2
    assert cached["quote"]["total"] == "235.00"


@pytest.mark.asyncio
@pytest.mark.parametrize("entry", ["single", "batch"])
@pytest.mark.parametrize("text", [
    "سلام، بغيت نشري وحدة ديال Huile d'Olive Extra Vierge 1L ووحدة ديال Miel Pur de Thym 500g.",
    "Je voudrais acheter une Huile d'Olive Extra Vierge 1L et un Miel Pur de Thym 500g.",
])
async def test_purchase_after_parallel_searches_selects_before_delivery(purchase, entry, text):
    purchase.catalog.return_value = (None, "Grocery", [])
    result = await purchase.invoke(entry, text=text, responses=[
        model_response([("search_store", {"query": PRODUCTS[0]["name"]}),
                        ("search_store", {"query": PRODUCTS[2]["name"]})]),
        model_response([("update_basket", {"action": "SELECT_ITEMS", "ambiguous": False,
                                           "items": selected()})]),
        decision("CONTINUE"),
    ])
    assert purchase.search.await_count == 2 and purchase.model.await_count == 3
    for call in purchase.model.await_args_list[:2]:
        config = call.kwargs["config"]
        intake = config.system_instruction.split("2. [ORDER_INTAKE]", 1)[1].split("3. [PRODUCT_DISCOVERY]", 1)[0]
        assert "update_basket SELECT_ITEMS" in intake
        assert "before collecting missing delivery fields" in intake
        assert "`submit_order` باستخدام مصفوفة" not in intake
        declaration = next(declaration for tool in config.tools for declaration in tool.function_declarations
                           if declaration.name == "update_basket")
        assert "Create or edit" in declaration.description
    assert len(purchase.state.quote_posts) == 1 and not purchase.state.order_posts
    assert purchase.state.context["status"] == "QUOTED"
    assert [item["quantity"] for item in purchase.state.context["items"]] == [1, 1]
    assert [item["unitPrice"] for item in purchase.state.context["items"]] == ["95.00", "140.00"]
    assert result["agent_reply"] == purchase.state.context["summary"]
    assert "المجموع: 235 درهم" in result["agent_reply"] and "واش كتأكد هاد الطلبية؟" in result["agent_reply"]
    assert all(value is None for value in purchase.state.context["delivery"].values())
    cached = json.loads(next(iter(purchase.client.values.values())))
    assert cached["status"] == "ACTIVE" and len(cached["items"]) == 2


@pytest.mark.asyncio
@pytest.mark.parametrize("entry", ["single", "batch"])
@pytest.mark.parametrize("text", ["شحال ثمن الزيت والعسل؟", "وريني منتجات للقطط ولكن ما تزيد والو فالطلبية."])
async def test_discovery_after_search_does_not_select_products(purchase, entry, text):
    purchase.catalog.return_value = (None, "Grocery", [])
    products = [PRODUCTS[0], PRODUCTS[2]] if "ثمن" in text else [
        dict(PRODUCTS[0], name="Croquettes pour chats", price=95)]
    purchase.search.side_effect = None
    purchase.search.return_value = products
    result = await purchase.invoke(entry, text=text, responses=[
        model_response([("search_store", {"query": "huile miel" if "ثمن" in text else "produits pour chats"})]),
        model_response(text="\n".join(f"{product['name']}: {product['price']} MAD" for product in products)),
    ])
    assert purchase.model.await_count == 2
    assert not purchase.state.quote_posts and not purchase.state.order_posts
    cached = json.loads(next(iter(purchase.client.values.values())))
    assert cached["status"] == "EMPTY" and cached["items"] == []
    assert "235" not in result["agent_reply"]
    assert all(product["name"] in result["agent_reply"] for product in products)


@pytest.mark.asyncio
@pytest.mark.parametrize("entry", ["single", "batch"])
async def test_real_prior_approval_then_delivery_completes_unchanged_purchase_once(purchase, entry):
    await start(purchase, entry)
    purchase_id = purchase.state.context["purchaseId"]
    result = await purchase.invoke(entry, sequence=2, text="Okay je confirme cette commande.", responses=[
        decision("APPROVE"), model_response([("submit_order", {"items": selected(), "confirmation": APPROVAL})])])
    assert purchase.state.context["status"] == "APPROVED"
    assert "واش كتأكد" not in result["agent_reply"] and not purchase.state.order_posts
    assert "مزيان، تأكدات ليا السلة ديالك." in result["agent_reply"]
    result = await purchase.invoke(entry, sequence=3,
        text="Client Test, Rabat, Adresse test. Mon téléphone est " + PHONE,
        responses=[decision("CONTINUE"), model_response([("submit_order", dict(DELIVERY,
            items=selected(), confirmation=APPROVAL))]), decision("CONTINUE")])
    assert len(purchase.state.order_posts) == 1
    assert purchase.state.order_posts[0]["purchaseId"] == purchase_id
    assert purchase.state.context["status"] == "CONSUMED"
    assert purchase.state.context["receipt"]["totalAmount"] == "235.00"
    assert result["agent_reply"] == "تسجلات الطلبية ديالك بنجاح!\nغادي نتواصلو معاك قريباً باش نأكدو التوصيل."
    cached = json.loads(next(iter(purchase.client.values.values())))
    assert cached["status"] == "COMPLETED"


@pytest.mark.asyncio
@pytest.mark.parametrize("entry", ["single", "batch"])
async def test_delivery_with_fabricated_model_confirmation_never_creates_order(purchase, entry):
    result = await purchase.invoke(entry, text="Je sélectionne huile et miel. Client Test, Rabat, Adresse test.", responses=[
        model_response([("submit_order", dict(DELIVERY, items=selected(), confirmation=APPROVAL))]), decision("CONTINUE")])
    assert not purchase.state.order_posts
    assert purchase.state.context["status"] == "QUOTED"
    assert result["agent_reply"] == purchase.state.context["summary"]


@pytest.mark.asyncio
async def test_fake_nonexistent_or_cross_customer_source_fails_before_quote(purchase):
    purchase.state.fake_source = True
    await purchase.invoke(responses=[model_response([("submit_order", dict(DELIVERY,
        items=selected(), confirmation=APPROVAL))])])
    assert not purchase.state.order_posts and not purchase.state.quote_posts


@pytest.mark.asyncio
async def test_browsing_price_reply_does_not_select_or_authorize_purchase(purchase):
    reply = f"{PRODUCTS[0]['name']} الثمن ديالو 95 درهم."
    result = await purchase.invoke(text="شحال ثمن الزيت؟", responses=[model_response(text=reply)])
    cached = json.loads(next(iter(purchase.client.values.values())))
    assert cached["status"] == "EMPTY" and cached["items"] == []
    assert result["agent_reply"] == reply
    assert not purchase.state.order_posts and not purchase.state.quote_posts


@pytest.mark.asyncio
async def test_negated_real_incident_never_mutates_or_enumerates_old_orders(purchase):
    await start(purchase)
    before = copy.deepcopy(purchase.state.context["items"])
    result = await purchase.invoke(sequence=2,
        text="لا، ما بغيت نبدل والو. كنقصد نفس المنتجات والكميات اللي فالملخص الأخير.",
        responses=[decision("CONTINUE"), model_response([("update_basket", {
            "action": "SET_QUANTITY", "ambiguous": False, "target_product_id": PRODUCTS[0]["id"], "quantity": 99})])])
    assert purchase.state.context["items"] == before
    assert "CMD-" not in result["agent_reply"] and not purchase.state.order_posts


@pytest.mark.asyncio
async def test_price_increase_after_approval_requires_new_summary(purchase):
    await start(purchase)
    await purchase.invoke(sequence=2, text="Okay je confirme cette commande.", responses=[decision("APPROVE"),
        model_response([("submit_order", {"items": selected(), "confirmation": APPROVAL})])])
    purchase.state.prices[PRODUCTS[0]["id"]] = 96
    result = await purchase.invoke(sequence=3, text="Client Test, Rabat, Adresse test.", responses=[
        decision("CONTINUE"), model_response([("submit_order", dict(DELIVERY, items=selected(), confirmation=APPROVAL))]),
        decision("CONTINUE")])
    assert not purchase.state.order_posts and purchase.state.context["status"] == "QUOTED"
    assert "المجموع: 236 درهم" in result["agent_reply"]


@pytest.mark.parametrize("value", [None, {}, {"decisions": [True]}, {"decisions": ["APPROVE", "CONTINUE"]},
                                      {"decisions": ["APPROVE"], "sourceMessageId": "forged"}])
def test_invalid_source_review_cannot_supply_authorization(value):
    response = SimpleNamespace(candidates=[SimpleNamespace(content=SimpleNamespace(
        role="model", parts=[SimpleNamespace(text=json.dumps(value))]))])
    assert parse_decisions(response, 1) is None


def test_quote_arithmetic_is_verified_before_exact_gateway_summary_can_be_used():
    commercial = dict(quote(), status="QUOTED", summary="Authoritative exact summary")
    assert canonical_summary(commercial) == commercial["summary"]
    commercial["total"] = "1.00"
    assert canonical_summary(commercial) is None


def test_context_requires_actual_latest_source_and_strong_epoch_identity():
    req = SimpleNamespace(seller_id=SELLER, conversation_id=CONVERSATION, message_id="actual", ai_epoch=1)
    identity = source_identity(req)
    assert identity["sourceMessageId"] == "actual"
    assert verified_context({"status": "NONE", "source": {"messageId": "forged", "text": "yes"}}, identity) is None
    req.ai_epoch = None
    assert source_identity(req) is None


@pytest.mark.parametrize("status", ["NONE", "CONSUMED", "CANCELLED"])
def test_terminal_old_purchase_sources_cannot_block_a_new_selection_after_long_history(status):
    identity = dict(sourceMessageId="actual")
    source = dict(messageId="actual", text="Nouvel achat : une huile.")
    history = [dict(messageId=f"old-{index}", text="Previous purchase discussion") for index in range(199)]
    context = verified_context(dict(status=status, source=source, sources=[*history, source]), identity)
    assert context is not None and len(context["sources"]) == 50
    assert context["sources"][-1] == source


@pytest.mark.parametrize("status", ["QUOTED", "APPROVED"])
def test_unreviewed_active_sources_are_never_truncated_to_skip_a_cancellation(status):
    commercial = dict(quote(), status=status, summary="Canonical summary",
        source=dict(messageId="actual", text="yes"), sources=[
            dict(messageId=f"source-{index}", text="Cancel this purchase" if index == 0 else "yes") for index in range(51)])
    assert verified_context(commercial, dict(sourceMessageId="actual")) is None


@pytest.mark.asyncio
async def test_quantity_change_preserves_other_line_and_invalidates_prior_approval(purchase):
    await start(purchase)
    await purchase.invoke(sequence=2, text="Okay je confirme cette commande.", responses=[decision("APPROVE"),
        model_response([("submit_order", {"confirmation": APPROVAL})])])
    previous_id = purchase.state.context["purchaseId"]
    previous_fingerprint = purchase.state.context["fingerprint"]
    await purchase.invoke(sequence=3, text="Mettez deux huiles et gardez le miel.", responses=[decision("INVALIDATE"),
        model_response([("update_basket", {"action": "SET_QUANTITY", "ambiguous": False,
            "target_product_id": PRODUCTS[0]["id"], "quantity": 2})]), decision("CONTINUE")])
    assert purchase.state.context["status"] == "QUOTED" and not purchase.state.order_posts
    assert purchase.state.context["purchaseId"] == previous_id
    assert purchase.state.context["fingerprint"] != previous_fingerprint
    assert [line["quantity"] for line in purchase.state.context["items"]] == [2, 1]
    assert purchase.state.context["total"] == "330.00"


@pytest.mark.asyncio
async def test_changed_existing_address_requires_fresh_approval(purchase):
    arguments = dict(action="SELECT_ITEMS", ambiguous=False, items=selected(), **DELIVERY)
    await purchase.invoke(responses=[model_response([("update_basket", arguments)]), decision("CONTINUE")])
    purchase.state.context["status"] = "APPROVED"
    result = await purchase.invoke(sequence=2, text="Changez mon adresse pour Nouvelle adresse.", responses=[
        decision("INVALIDATE"), model_response([("submit_order", dict(DELIVERY, address="Nouvelle adresse",
            items=selected(), confirmation=APPROVAL))]), decision("CONTINUE")])
    assert not purchase.state.order_posts and purchase.state.context["status"] == "QUOTED"
    assert purchase.state.context["delivery"]["shippingAddress"] == "Nouvelle adresse"
    assert result["agent_reply"] == purchase.state.context["summary"]


@pytest.mark.asyncio
async def test_rejected_recommendation_stays_separate_until_new_explicit_selection(purchase):
    await purchase.invoke(text="Je ne veux pas les dattes recommandées.", responses=[model_response([("update_basket", {
        "action": "REJECT_ITEM", "ambiguous": False, "target_product_id": PRODUCTS[1]["id"]})]), decision("CONTINUE")])
    state = json.loads(next(iter(purchase.client.values.values())))
    assert state["status"] == "EMPTY" and state["items"] == []
    assert state["rejected_product_ids"] == [PRODUCTS[1]["id"]]
    await purchase.invoke(sequence=2, responses=[model_response([("update_basket", {
        "action": "SELECT_ITEMS", "ambiguous": False, "items": selected()})]), decision("CONTINUE")])
    assert PRODUCTS[1]["id"] not in {line["productId"] for line in purchase.state.context["items"]}
    explicit = [*selected(), dict(product_id=PRODUCTS[1]["id"], product_name=PRODUCTS[1]["name"], quantity=1)]
    await purchase.invoke(sequence=3, text="Ajoutez maintenant les dattes aussi.", responses=[decision("INVALIDATE"),
        model_response([("update_basket", {"action": "SELECT_ITEMS", "ambiguous": False, "items": explicit})]),
        decision("CONTINUE")])
    state = json.loads(next(iter(purchase.client.values.values())))
    assert PRODUCTS[1]["id"] not in state["rejected_product_ids"]
    assert {line["productId"] for line in purchase.state.context["items"]} == {product["id"] for product in PRODUCTS}


@pytest.mark.asyncio
@pytest.mark.parametrize("entry", ["single", "batch"])
async def test_exact_stock_shortage_and_targeted_correction_preserve_all_lines(purchase, entry):
    purchase.state.stock[PRODUCTS[1]["id"]] = 2
    items = [dict(product_id=product["id"], product_name=product["name"], quantity=quantity)
             for product, quantity in zip(PRODUCTS, (2, 3, 1))]
    result = await purchase.invoke(entry, text="Huile x2, dattes x3, miel x1.", responses=[model_response([("update_basket", {
        "action": "SELECT_ITEMS", "ambiguous": False, "items": items})]), decision("CONTINUE")])
    state = json.loads(next(iter(purchase.client.values.values())))
    assert state["status"] == "ACTIVE" and len(state["items"]) == 3
    assert state["shortages"][0]["product_id"] == PRODUCTS[1]["id"]
    assert "3" in result["agent_reply"] and "2" in result["agent_reply"]
    assert "الكمية اللي بغيتي ما متوفراش كاملة." in result["agent_reply"]
    assert PRODUCTS[1]["name"] in result["agent_reply"]
    result = await purchase.invoke(entry, sequence=2, text="sf dire ghire 2kg", responses=[model_response([("update_basket", {
        "action": "SET_QUANTITY", "ambiguous": False, "quantity": 2})]), decision("CONTINUE")])
    assert [line["quantity"] for line in purchase.state.context["items"]] == [2, 2, 1]
    assert "المجموع: 590 درهم" in result["agent_reply"] and not purchase.state.order_posts


@pytest.mark.asyncio
@pytest.mark.parametrize("lost", ["lose_ack", "lose_cache_close"])
async def test_gateway_consumed_receipt_settles_without_reposting_after_lost_local_update(purchase, lost):
    await purchase.invoke(responses=[model_response([("update_basket", dict(action="SELECT_ITEMS", ambiguous=False,
        items=selected(), **DELIVERY))]), decision("CONTINUE")])
    setattr(purchase.state, lost, True)
    await purchase.invoke(sequence=2, text="Okay je confirme cette commande.", responses=[decision("APPROVE")])
    assert len(purchase.state.order_posts) == 1
    cached = json.loads(next(iter(purchase.client.values.values())))
    assert cached["status"] == ("UNKNOWN" if lost == "lose_ack" else "ACTIVE")
    count = purchase.model.await_count
    result = await purchase.invoke(sequence=3, text="Est-ce bien enregistré ?")
    assert len(purchase.state.order_posts) == 1 and purchase.model.await_count == count
    assert result["order_receipt"]["id"] == ORDER
    assert json.loads(next(iter(purchase.client.values.values())))["status"] == "COMPLETED"


@pytest.mark.asyncio
async def test_second_confirmation_does_not_create_another_purchase(purchase):
    await purchase.invoke(responses=[model_response([("update_basket", dict(action="SELECT_ITEMS", ambiguous=False,
        items=selected(), **DELIVERY))]), decision("CONTINUE")])
    await purchase.invoke(sequence=2, text="Okay je confirme cette commande.", responses=[decision("APPROVE")])
    await purchase.invoke(sequence=3, text="Je confirme encore.", responses=[model_response([("submit_order", {
        "items": selected(), "confirmation": APPROVAL})])])
    assert len(purchase.state.order_posts) == 1


@pytest.mark.asyncio
async def test_new_purchase_gets_an_independent_identity_after_completion(purchase):
    await purchase.invoke(responses=[model_response([("update_basket", dict(action="SELECT_ITEMS", ambiguous=False,
        items=selected(), **DELIVERY))]), decision("CONTINUE")])
    await purchase.invoke(sequence=2, text="Okay je confirme cette commande.", responses=[decision("APPROVE")])
    previous_id = purchase.state.context["purchaseId"]
    await purchase.invoke(sequence=3, text="Nouvel achat : une huile seulement.", responses=[model_response([("update_basket", {
        "action": "SELECT_ITEMS", "ambiguous": False, "items": selected()[:1]})]), decision("CONTINUE")])
    assert purchase.state.context["status"] == "QUOTED"
    assert purchase.state.context["purchaseId"] != previous_id
    assert len(purchase.state.context["items"]) == 1 and purchase.state.context["total"] == "95.00"
    assert len(purchase.state.order_posts) == 1


@pytest.mark.asyncio
@pytest.mark.parametrize("entry", ["single", "batch"])
async def test_redis_unavailable_does_not_load_approval_or_create_an_order(purchase, entry):
    async def unavailable(key):
        raise ConnectionError("Synthetic Redis unavailable")
    with patch.object(purchase.client, "get", side_effect=unavailable):
        result = await purchase.invoke(entry, text="Okay je confirme cette commande.")
    assert result["agent_reply"].startswith("ما قدرناش نتحققو واش تسجلات الطلبية.")
    purchase.model.assert_not_awaited()
    purchase.post.assert_not_awaited()


@pytest.mark.asyncio
@pytest.mark.parametrize("entry", ["single", "batch"])
async def test_active_basket_price_reply_keeps_verified_quote_unchanged(purchase, entry):
    await start(purchase)
    before = copy.deepcopy(purchase.state.context)
    quote_count = len(purchase.state.quote_posts)
    reply = f"{PRODUCTS[2]['name']} الثمن ديالو 140 درهم."
    result = await purchase.invoke(entry, sequence=2, text="شحال ثمن العسل اللي فالسلة بلا حتى تغيير؟",
        responses=[decision("CONTINUE"), model_response(text=reply)])
    assert result["agent_reply"] == reply
    assert purchase.state.context == before
    assert len(purchase.state.quote_posts) == quote_count and not purchase.state.order_posts


@pytest.mark.asyncio
async def test_authoritative_cancellation_clears_a_stale_active_cache_before_new_purchase(purchase):
    await start(purchase)
    previous_id = purchase.state.context["purchaseId"]
    purchase.state.context["status"] = "CANCELLED"
    count = len(purchase.state.quote_posts)
    await purchase.invoke(sequence=2, text="Est-ce bien annulé ?", responses=[model_response([
        ("update_basket", {"action": "SHOW", "ambiguous": False})])])
    cached = json.loads(next(iter(purchase.client.values.values())))
    # Historical cancellation is reconciled on this fresh source; a cancellation
    # performed by the current turn still writes the usual CANCELLED tombstone.
    assert cached["status"] == "EMPTY" and cached["items"] == []
    assert len(purchase.state.quote_posts) == count and not purchase.state.order_posts
    await purchase.invoke(sequence=3, text="Nouvel achat : une huile seulement.", responses=[model_response([("update_basket", {
        "action": "SELECT_ITEMS", "ambiguous": False, "items": selected()[:1]})]), decision("CONTINUE")])
    assert purchase.state.context["purchaseId"] != previous_id
    assert len(purchase.state.context["items"]) == 1 and not purchase.state.order_posts


@pytest.mark.parametrize("delivery,missing", [
    ({}, ["الاسم الكامل", "المدينة", "العنوان", "رقم الهاتف"]),
    ({"delivery_name": "Client", "delivery_phone": PHONE}, ["المدينة", "العنوان"]),
    ({**DELIVERY, "address": "  "}, ["العنوان"]),
    (DELIVERY, []),
])
def test_approved_reply_requests_only_missing_delivery_fields_in_darija(delivery, missing):
    context = dict(quote(), status="APPROVED", summary="Already presented; never rewrite")
    token = main._pending_basket_session.set(SimpleNamespace(
        purchase_context=context, turn=SimpleNamespace(state={"delivery": delivery})))
    try:
        reply = main._wa_safe_summary()
    finally:
        main._pending_basket_session.reset(token)
    assert reply.startswith("مزيان، تأكدات ليا السلة ديالك.")
    assert "واش كتأكد" not in reply
    assert [line[2:] for line in reply.splitlines() if line.startswith("• ")] == missing
    assert all(text not in reply for text in ("Panier", "Total", "À compléter", "nom /", "APPROVED"))
    assert context["summary"] == "Already presented; never rewrite"


@pytest.mark.asyncio
@pytest.mark.parametrize("entry", ["single", "batch"])
async def test_missing_delivery_clarification_is_darija_and_preserves_approval(purchase, entry):
    await purchase.invoke(entry, responses=[model_response([("update_basket", dict(
        action="SELECT_ITEMS", ambiguous=False, items=selected(),
        delivery_name=DELIVERY["delivery_name"], delivery_phone=PHONE))]), decision("CONTINUE")])
    result = await purchase.invoke(entry, sequence=2, text="Oui je confirme.", responses=[
        decision("APPROVE"), model_response([("submit_order", {"items": selected(), "confirmation": APPROVAL})])])
    assert "• المدينة" in result["agent_reply"] and "• العنوان" in result["agent_reply"]
    assert "• الاسم الكامل" not in result["agent_reply"] and "• رقم الهاتف" not in result["agent_reply"]
    assert "واش كتأكد" not in result["agent_reply"] and purchase.state.context["status"] == "APPROVED"
    assert not purchase.state.order_posts


@pytest.mark.asyncio
@pytest.mark.parametrize("entry", ["single", "batch"])
async def test_removing_product_returns_exact_new_darija_quote_without_order(purchase, entry):
    await start(purchase, entry)
    previous_fingerprint = purchase.state.context["fingerprint"]
    result = await purchase.invoke(entry, sequence=2, text="حيد ليا العسل وخلي الزيت بوحدو.", responses=[
        decision("INVALIDATE"), model_response([("update_basket", {
            "action": "REMOVE_ITEM", "ambiguous": False, "target_product_id": PRODUCTS[2]["id"]})]),
        decision("CONTINUE")])
    assert result["agent_reply"] == purchase.state.context["summary"]
    assert PRODUCTS[0]["name"] in result["agent_reply"] and PRODUCTS[2]["name"] not in result["agent_reply"]
    assert "المجموع: 95 درهم" in result["agent_reply"] and "واش كتأكد هاد الطلبية؟" in result["agent_reply"]
    assert purchase.state.context["fingerprint"] != previous_fingerprint
    assert purchase.state.context["status"] == "QUOTED" and not purchase.state.order_posts


@pytest.mark.asyncio
@pytest.mark.parametrize("entry", ["single", "batch"])
async def test_show_approved_basket_keeps_names_amount_and_no_second_confirmation(purchase, entry):
    await start(purchase, entry)
    result = await purchase.invoke(entry, sequence=2, text="Oui je confirme, montrez le panier.", responses=[
        decision("APPROVE"), model_response([("update_basket", {"action": "SHOW", "ambiguous": False})])])
    assert all(product["name"] in result["agent_reply"] for product in (PRODUCTS[0], PRODUCTS[2]))
    assert "المجموع: 235 درهم" in result["agent_reply"]
    assert "واش كتأكد" not in result["agent_reply"] and "مزيان، تأكدات ليا السلة ديالك." in result["agent_reply"]
    assert purchase.state.context["status"] == "APPROVED" and not purchase.state.order_posts


@pytest.mark.parametrize("phrase", [
    "ahe sf", "ahe", "ah", "ah sf", "ah safi", "ahe safi", "safi", "sf",
    "wakha", "waha", "ok", "okay", "oui", "d'accord", "c bon", "c'est bon",
    "kammel", "sifet", "akid", "mzyan", "tamam",
    "اه", "آه", "اه صافي", "صافي", "واخا", "نعم", "أكيد", "تمام", "موافق", "أكد",
])
def test_is_clear_quote_confirmation_recognizes_moroccan_arabizi_and_arabic(phrase):
    assert is_clear_quote_confirmation(phrase) is True


@pytest.mark.parametrize("non_confirm", [
    "", "   ", "لا بدلة رأي تاعي بغيت غير 2", "ahe walakin bghit 2",
    "ahe?", "واخا؟", "la", "non", "bghit 3", "cancel",
])
def test_is_clear_quote_confirmation_rejects_changes_questions_and_negations(non_confirm):
    assert is_clear_quote_confirmation(non_confirm) is False


@pytest.mark.asyncio
@pytest.mark.parametrize("confirm_text", ["ahe sf", "ahe", "اه صافي"])
async def test_discounted_quantity_change_then_arabizi_confirmation_advances_to_delivery_without_recap_loop(
    purchase, confirm_text
):
    # Turn 1: Select 3 units with a 15% negotiated discount (80.75 MAD instead of 95.00 MAD)
    discounted_item_3 = [{
        "product_id": PRODUCTS[0]["id"],
        "product_name": PRODUCTS[0]["name"],
        "quantity": 3,
        "agreed_unit_price": 80.75,
    }]
    turn1 = await purchase.invoke(
        sequence=1,
        text="بغيت 3 بالثمن ديال التخفيض",
        responses=[
            model_response([("update_basket", {"action": "SELECT_ITEMS", "ambiguous": False, "items": discounted_item_3})]),
            decision("CONTINUE"),
        ],
    )
    assert purchase.state.context["status"] == "QUOTED"
    assert purchase.state.context["items"][0]["quantity"] == 3
    assert purchase.state.context["items"][0]["unitPrice"] == "80.75"
    assert "واش كتأكد هاد الطلبية؟" in turn1["agent_reply"]

    # Turn 2: Modify quantity from 3 -> 2 ("لا بدلة رأي تاعي بغيت غير 2") even if SELECT_ITEMS omits agreed_unit_price
    turn2 = await purchase.invoke(
        sequence=2,
        text="لا بدلة رأي تاعي بغيت غير 2",
        responses=[
            decision("INVALIDATE"),
            model_response([("update_basket", {
                "action": "SELECT_ITEMS",
                "ambiguous": False,
                "items": [{"product_id": PRODUCTS[0]["id"], "product_name": PRODUCTS[0]["name"], "quantity": 2}],
            })]),
            decision("CONTINUE"),
        ],
    )
    assert purchase.state.context["status"] == "QUOTED"
    assert purchase.state.context["items"][0]["quantity"] == 2
    assert purchase.state.context["items"][0]["unitPrice"] == "80.75"
    assert purchase.state.context["total"] == "161.50"
    assert "واش كتأكد هاد الطلبية؟" in turn2["agent_reply"]

    # Turn 3: Customer replies "ahe sf" / "ahe". Even if the reviewer model returns UNCLEAR and the main model
    # prematurely calls submit_order with unverified historical delivery fields or catalog price,
    # WA_PURCHASE_REVIEW upgrades UNCLEAR -> APPROVE and asks for missing delivery info instead of looping on the recap.
    turn3 = await purchase.invoke(
        sequence=3,
        text=confirm_text,
        responses=[
            decision("UNCLEAR"),
            model_response([("submit_order", {
                "delivery_name": "Stale Historical Name",
                "delivery_phone": PHONE,
                "city": "Stale City",
                "address": "Stale Address",
                "items": [{"product_id": PRODUCTS[0]["id"], "product_name": PRODUCTS[0]["name"], "quantity": 2, "agreed_unit_price": 95.0}],
                "confirmation": APPROVAL,
            })]),
        ],
    )
    assert purchase.state.reviews[-1]["decision"] == "APPROVE"
    assert purchase.state.context["status"] == "APPROVED"
    assert not purchase.state.order_posts
    assert "مزيان، تأكدات ليا السلة ديالك." in turn3["agent_reply"]
    assert "باقي ليا غير هاد المعلومات باش نكمل الطلبية:" in turn3["agent_reply"]
    assert "واش كتأكد هاد الطلبية؟" not in turn3["agent_reply"]

