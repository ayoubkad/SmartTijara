"""Informational replies select relevant verified products without starting checkout."""
import copy
import json

import pytest

from app import main
from test_bounded_tool_continuation import (
    classification_response, dependencies, invoke, model_response,
)
from test_whatsapp_purchase import decision, purchase, selected


SPORTS = [
    dict(id="dfc1efb4-28b9-42b0-804d-9971f96ec441", name="Ballon Football Taille 5", price=180, stock=20),
    dict(id="eaea54b4-3467-4c4f-bd0f-6a816b4ca5e0", name="Corde à sauter Premium", price=85, stock=20),
    dict(id="61a8cc42-b8c7-456f-8619-80784a207219", name="Tapis de Yoga Confort", price=140, stock=20),
]


async def search_reply(purchase, entry, text, reply, *, products=None, product_id=None):
    products = copy.deepcopy(SPORTS if products is None else products)
    purchase.catalog.return_value = (None, "Sports", [])
    purchase.search.side_effect = None
    purchase.search.return_value = products
    result = await purchase.invoke(entry, text=text, responses=[
        model_response([("search_store", {"query": "ballon football"})]),
        model_response(text=reply, product_id=product_id),
    ])
    assert result["generation_outcome"] == "SUCCESS"
    assert purchase.model.await_count == 2
    purchase.search.assert_awaited_once()
    assert not purchase.state.quote_posts and not purchase.state.order_posts
    cached = json.loads(next(iter(purchase.client.values.values())))
    assert cached["status"] == "EMPTY" and cached["items"] == []
    return result


@pytest.mark.asyncio
@pytest.mark.parametrize("entry", ["single", "batch"])
@pytest.mark.parametrize("text", ["wax ttbi3o korate", "wach 3andkom Ballon Football Taille 5?"])
async def test_narrow_product_inquiry_keeps_only_relevant_verified_ball(purchase, entry, text):
    reply = "عندنا Ballon Football Taille 5 بثمن 180 درهم."
    result = await search_reply(purchase, entry, text, reply, product_id=SPORTS[0]["id"])
    assert result["agent_reply"] == reply
    assert all(product["name"] not in result["agent_reply"] for product in SPORTS[1:])
    assert result["media_url"] is None and result["media_type"] is None


@pytest.mark.asyncio
@pytest.mark.parametrize("entry", ["single", "batch"])
async def test_exact_price_inquiry_reuses_in_context_catalog_without_search(purchase, entry):
    purchase.catalog.return_value = (json.dumps(SPORTS, ensure_ascii=False), "Sports", copy.deepcopy(SPORTS))
    reply = "Ballon Football Taille 5 الثمن ديالو 180 درهم."
    result = await purchase.invoke(entry, text="ch7al taman Ballon Football Taille 5?", responses=[
        model_response(text=reply, product_id=SPORTS[0]["id"])])
    assert result["agent_reply"] == reply
    assert purchase.model.await_count == 1
    purchase.search.assert_not_awaited()
    assert not purchase.state.quote_posts and not purchase.state.order_posts


@pytest.mark.asyncio
@pytest.mark.parametrize("entry", ["single", "batch"])
async def test_broad_browsing_can_present_multiple_relevant_sports_products(purchase, entry):
    reply = "عندنا هاد المنتجات الرياضية:\n" + "\n".join(
        f"• {product['name']} — {product['price']} درهم" for product in SPORTS)
    result = await search_reply(purchase, entry, "وريني المنتجات الرياضية اللي عندكم", reply)
    assert result["agent_reply"] == reply
    assert all(product["name"] in result["agent_reply"] for product in SPORTS)


@pytest.mark.asyncio
@pytest.mark.parametrize("entry", ["single", "batch"])
async def test_no_matching_product_keeps_concise_grounded_reply_without_checkout(purchase, entry):
    reply = "ما لقيتش هاد المنتج فالمتجر دابا. بغيتي نشوف ليك بديل؟"
    result = await search_reply(purchase, entry, "عندكم مضرب تنس؟", reply, products=[])
    assert result["agent_reply"] == reply
    assert all(product["name"] not in result["agent_reply"] for product in SPORTS)


@pytest.mark.asyncio
@pytest.mark.parametrize("entry", ["single", "batch"])
async def test_mixed_language_catalog_name_stays_exact_in_informational_reply(purchase, entry):
    name = "Crème  Éclat d'été — العناية / Modèle X-2 250ml"
    product = dict(SPORTS[0], name=name)
    reply = f"عندنا {name} بثمن 180 درهم."
    result = await search_reply(purchase, entry, "شحال ثمن هاد الكريم؟", reply, products=[product],
                                product_id=product["id"])
    assert result["agent_reply"] == reply
    assert name.encode("utf-8") in result["agent_reply"].encode("utf-8")


@pytest.mark.asyncio
@pytest.mark.parametrize("entry", ["single", "batch"])
async def test_multi_product_informational_estimate_preserves_quantities_without_checkout(purchase, entry):
    products = [dict(product, price=price) for product, price in zip(SPORTS, (95, 140, 85))]
    quantities = (3, 2, 2)
    total = sum(product["price"] * quantity for product, quantity in zip(products, quantities))
    assert total == 735
    reply = "\n".join(f"• {product['name']}: {quantity} × {product['price']} = {quantity * product['price']} درهم"
                       for product, quantity in zip(products, quantities)) + "\nالمجموع التقريبي: 735 درهم."
    result = await search_reply(purchase, entry, "غير حسب ليا ثمن 3 كرات وجوج حبال وجوج tapis بلا طلبية.",
                                reply, products=products)
    assert result["agent_reply"] == reply
    assert all(product["name"] in result["agent_reply"] for product in products)


@pytest.mark.asyncio
@pytest.mark.parametrize("entry", ["single", "batch"])
async def test_backend_stock_rejection_ends_turn_without_model_generated_order_success(purchase, entry):
    purchase.state.stock[selected()[0]["product_id"]] = 0
    result = await purchase.invoke(entry, text="بغيت نشري وحدة ديال الزيت.", responses=[
        model_response([("update_basket", {"action": "SELECT_ITEMS", "ambiguous": False,
                                           "items": selected()[:1]})]),
        decision("CONTINUE"),
    ])
    assert "الكمية اللي بغيتي ما متوفراش كاملة." in result["agent_reply"]
    assert "المتوفر 0" in result["agent_reply"]
    assert "تسجلات الطلبية ديالك بنجاح" not in result["agent_reply"]
    assert purchase.model.await_count == 2 and not purchase.state.responses
    assert not purchase.state.order_posts and purchase.state.context is None


@pytest.mark.asyncio
@pytest.mark.parametrize("text,reply,product_id", [
    ("wax ttbi3o korate", "عندنا Ballon Football Taille 5 بثمن 180 درهم.", SPORTS[0]["id"]),
    ("وريني المنتجات الرياضية اللي عندكم", "Ballon Football Taille 5 بـ180 درهم وCorde à sauter Premium بـ85 درهم.", None),
])
async def test_instagram_informational_search_keeps_existing_review_and_relevance(dependencies, text, reply, product_id):
    dependencies.search.side_effect = None
    dependencies.search.return_value = copy.deepcopy(SPORTS)
    dependencies.model.side_effect = [
        model_response([("search_store", {"query": "ballon football"})]),
        model_response(text=reply, product_id=product_id),
        classification_response("INFORMATIONAL"),
    ]
    result = await invoke("instagram", text)
    assert result["agent_reply"] == reply
    assert dependencies.model.await_count == 3
    dependencies.search.assert_awaited_once()
    dependencies.post.assert_not_awaited()
    if product_id:
        assert result["product_reference"] == {"product_id": product_id, "product_name": SPORTS[0]["name"]}
