"""Unit tests for consultative persuasion, bounded tiered negotiation, and price guardrail alignment."""
from __future__ import annotations

import json
from types import SimpleNamespace
from unittest.mock import AsyncMock, MagicMock, patch

import pytest

from app.main import BufferedMessage, ChatRequest, chat_with_agent, chat_with_agent_batch, types as genai_types
from app.order_gateway_client import GatewayOrderSubmission, resolve_and_anchor_order_items, submit_gateway_order
from app.prompt_builder import (
    _build_discount_policy_section,
    _build_persuasion_and_closing_section,
    get_system_prompt,
)
from app.turn_finalization import _is_consumed_already_confirmed
from app.wa_basket_session import _enrich_selected_items_with_agreed_prices
from test_bounded_tool_continuation import APPROVAL, CONVERSATION, ORDER, PHONE, PRODUCTS, SELLER, dependencies, model_response
from test_whatsapp_purchase import DELIVERY, decision, purchase, selected, start


def _fake_gateway_submission_post(captured: list[dict]):
    async def _post(url, **kwargs):
        captured.append({"url": url, "json": kwargs["json"]})
        body = {
            "id": ORDER,
            "orderNumber": "CMD-000099",
            "status": "CONFIRMED",
            "sellerId": SELLER,
            "conversationId": CONVERSATION,
            "duplicate": False,
            "totalAmount": "80.75",
            "currency": "MAD",
        }
        return SimpleNamespace(status_code=201, content=json.dumps(body).encode(), json=lambda **_: body)

    return _post


def test_zero_max_discount_enforces_strict_fixed_price_persuasion():
    for prompt in (
        get_system_prompt("متجر النخبة", max_discount_percent=0),
        get_system_prompt("متجر النخبة", custom_instructions="[MAX_DISCOUNT_PERCENT: 0%]"),
        _build_discount_policy_section(0),
    ):
        assert "<discount_and_negotiation_policy>" in prompt
        assert "Maximum authorized discount: 0%" in prompt
        assert "الثمن راه ديجا مناسب بزاف مقارنة بالجودة" in prompt
        assert "strictly fixed at catalog price" in prompt
        assert "Never promise or pass any unauthorized discounted `agreed_unit_price`" in prompt


@pytest.mark.parametrize(
    "prompt_kwargs",
    [
        {"max_discount_percent": 15},
        {"custom_instructions": "Livraison 24h\n[MAX_DISCOUNT_PERCENT: 15%]"},
    ],
)
def test_fifteen_percent_discount_generates_tiered_negotiation_and_floor_rule(prompt_kwargs):
    prompt = get_system_prompt("متجر النخبة", **prompt_kwargs)
    assert "<discount_and_negotiation_policy>" in prompt
    assert "Maximum authorized discount: 15%" in prompt
    assert "1. Initial Anchor:" in prompt
    assert "2. First Pushback (~50% of 15%):" in prompt
    assert "~7.5% off" in prompt
    assert "3. Final Best Offer (Up to 100% of 15%):" in prompt
    assert "آخر ثمن نقدر نديرو ليك باش تاخدها دابا هو..." in prompt
    assert "agreed_unit_price >= original_price * (1 - 15 / 100)" in prompt
    assert "0.85 * original_price" in prompt
    assert "update_basket" in prompt
    assert "SELECT_ITEMS" in prompt
    assert "prepare_checkout" in prompt
    assert "submit_order" in prompt
    assert "agreed_unit_price" in prompt


@pytest.mark.parametrize("channel", ["WHATSAPP", "INSTAGRAM"])
def test_persuasion_and_closing_guidelines_appear_cleanly_across_channels(channel):
    prompt = get_system_prompt("Boutique Atlas", channel=channel, max_discount_percent=15)
    direct_section = _build_persuasion_and_closing_section()
    for text in (direct_section, prompt):
        assert "<persuasion_and_closing>" in text
        assert "Highlight Value Before Price:" in text
        assert "Handle Objections Warmly:" in text
        assert "غالي شوية" in text
        assert "c'est cher" in text
        assert "نشوف ونرجع ليك" in text
        assert "واش كاين شي ثمن زوين؟" in text
        assert "Soft Assumptive Closing:" in text
        assert "Never Invent Fake Scarcity or Fake Specs:" in text
    assert "<discount_and_negotiation_policy>" in prompt
    assert ("update_basket SELECT_ITEMS" if channel == "WHATSAPP" else "prepare_checkout") in prompt


def test_none_max_discount_omits_discount_block_while_keeping_persuasion():
    prompt = get_system_prompt("Boutique Atlas", max_discount_percent=None)
    assert "<persuasion_and_closing>" in prompt
    assert "<discount_and_negotiation_policy>" not in prompt
    assert _build_discount_policy_section(None) == ""


def test_enrich_selected_items_preserves_and_updates_negotiated_prices():
    product_id = PRODUCTS[0]["id"]
    product_name = PRODUCTS[0]["name"]
    state = {
        "status": "ACTIVE",
        "items": [{"product_id": product_id, "product_name": product_name, "quantity": 1, "agreed_unit_price": "88.00"}],
    }
    normalize = lambda text: " ".join(text.strip().lower().split())

    preserved = _enrich_selected_items_with_agreed_prices(
        [{"product_id": product_id.upper(), "product_name": product_name, "quantity": 2}],
        state,
        normalize,
    )
    assert preserved[0]["agreed_unit_price"] == "88.00"

    preserved_by_name = _enrich_selected_items_with_agreed_prices(
        [{"product_name": f"  {product_name}  ", "quantity": 3}],
        state,
        normalize,
    )
    assert preserved_by_name[0]["agreed_unit_price"] == "88.00"

    upgraded = _enrich_selected_items_with_agreed_prices(
        [{"product_id": product_id, "product_name": product_name, "quantity": 2, "agreed_unit_price": 80.75}],
        state,
        normalize,
    )
    assert upgraded[0]["agreed_unit_price"] == 80.75


@pytest.mark.asyncio
async def test_gateway_client_anchors_and_submits_negotiated_unit_price():
    product = dict(PRODUCTS[0], price=95)
    db = MagicMock()
    db.get_products_by_ids = AsyncMock(return_value=[product])
    resolution = await resolve_and_anchor_order_items(
        SELLER,
        [{"product_id": product["id"], "product_name": product["name"], "quantity": 1, "agreed_unit_price": 80.75}],
        db=db,
        runtime={"normalize_fn": lambda value: value.strip().lower()},
    )
    assert resolution["outcome"] == "SUCCESS"
    assert resolution["items"][0]["agreed_unit_price"] == "80.75"
    assert resolution["items"][0]["agreedUnitPrice"] == "80.75"

    captured: list[dict] = []
    from app import main

    original_post = main.http_post
    main.http_post = _fake_gateway_submission_post(captured)
    try:
        reply = await submit_gateway_order(
            GatewayOrderSubmission(
                seller_id=SELLER,
                conversation_id=CONVERSATION,
                user_id=PHONE,
                message_id="neg-msg-1",
                delivery_name=DELIVERY["delivery_name"],
                delivery_phone=DELIVERY["delivery_phone"],
                city=DELIVERY["city"],
                address=DELIVERY["address"],
                items=resolution["items"],
            )
        )
    finally:
        main.http_post = original_post

    assert getattr(reply, "outcome", None) == "SUCCESS"
    assert captured and captured[0]["json"]["agreedUnitPrice"] == "80.75"
    assert captured[0]["json"]["items"][0]["agreedUnitPrice"] == "80.75"


@pytest.mark.asyncio
@pytest.mark.parametrize("confirm_text", ["اه", "ahe sf"])
async def test_negotiated_price_persists_across_basket_update_darija_confirm_and_submit(purchase, confirm_text):
    negotiated_item = [{
        "product_id": PRODUCTS[0]["id"],
        "product_name": PRODUCTS[0]["name"],
        "quantity": 1,
        "agreed_unit_price": 80.75,
    }]
    await purchase.invoke(
        sequence=1,
        text="نقص لينا شوية، عطيني ب 80.75 درهم",
        responses=[
            model_response([("update_basket", {"action": "SELECT_ITEMS", "ambiguous": False, "items": negotiated_item})]),
            decision("CONTINUE"),
        ],
    )
    assert purchase.state.context["items"][0]["unitPrice"] == "80.75"

    await purchase.invoke(
        sequence=2,
        text="دير ليا 2 حبات",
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
    assert purchase.state.context["items"][0]["unitPrice"] == "80.75"
    assert purchase.state.context["total"] == "161.50"

    turn3 = await purchase.invoke(
        sequence=3,
        text=confirm_text,
        responses=[
            decision("UNCLEAR"),
            model_response([("submit_order", {
                "items": [{"product_id": PRODUCTS[0]["id"], "product_name": PRODUCTS[0]["name"], "quantity": 2, "agreed_unit_price": 95.0}],
                "confirmation": APPROVAL,
            })]),
        ],
    )
    assert purchase.state.context["status"] == "APPROVED"
    assert not purchase.state.order_posts
    assert "مزيان، تأكدات ليا السلة ديالك." in turn3["agent_reply"]
    assert purchase.state.context["items"][0]["unitPrice"] == "80.75"

    delivery_text = f"{DELIVERY['delivery_name']}, {DELIVERY['city']}, {DELIVERY['address']}, {PHONE}"
    turn4 = await purchase.invoke(
        sequence=4,
        text=delivery_text,
        responses=[
            decision("CONTINUE"),
            model_response([("submit_order", dict(DELIVERY, confirmation=APPROVAL))]),
            decision("CONTINUE"),
        ],
    )
    assert len(purchase.state.order_posts) == 1
    posted = purchase.state.order_posts[0]
    assert posted["agreedUnitPrice"] == "80.75"
    assert posted["items"][0]["agreedUnitPrice"] == "80.75"
    assert posted["items"][0]["quantity"] == 2
    assert purchase.state.context["receipt"]["totalAmount"] == "161.50"
    assert "تسجلات الطلبية ديالك بنجاح!" in turn4["agent_reply"]


def test_prompt_forbids_repeating_greetings_mid_conversation_and_supports_new_orders_with_active():
    initial_prompt = get_system_prompt(
        "Boutique Atlas",
        active_orders_context='CMD-000042 | CONFIRMED | 1x Huile | PRODUCT_NAMES=["Huile"]',
        history_message_count=0,
    )
    assert 'Do NOT repeat "مرحبا", "أهلاً بك", "Bonjour"' in initial_prompt
    assert "history_message_count > 1" in initial_prompt
    assert "Mid-conversation turn" not in initial_prompt
    assert "never refuse or block it as a duplicate of the prior confirmed order" in initial_prompt

    mid_prompt = get_system_prompt("Boutique Atlas", history_message_count=3)
    assert "Mid-conversation turn (history_message_count=3 > 1)" in mid_prompt


@pytest.mark.asyncio
async def test_chat_paths_pass_history_message_count_into_mid_conversation_prompt():
    prior = [
        genai_types.Content(role="user", parts=[genai_types.Part.from_text(text="سلام، كورة؟")]),
        genai_types.Content(role="model", parts=[genai_types.Part.from_text(text='{"reply_text":"عندنا Ballon Football Taille 5 ب 180 درهم"}')]),
    ]
    reply = model_response(text="نقدر نديرو ليك ب 153 درهم.")
    from app import main

    with patch.object(main, "call_gemini_with_retry", AsyncMock(return_value=reply)) as llm_mock, \
         patch.object(main, "get_seller_catalog_context", AsyncMock(return_value=("[]", "Sports", []))), \
         patch.object(main, "get_active_orders_context", AsyncMock(return_value=None)), \
         patch.object(main.redis_store, "get_history", AsyncMock(return_value=prior)):
        await chat_with_agent(ChatRequest(seller_id=SELLER, user_id=PHONE, message="نقص لينا شوية"))
        single_instruction = llm_mock.await_args.kwargs["config"].system_instruction
        assert "Mid-conversation turn (history_message_count=2 > 1)" in single_instruction

        msg = BufferedMessage(type="text", content="نقص لينا شوية", timestamp=1000.0, seller_id=SELLER, sender_phone=PHONE, message_id="mid-greet-1")
        await chat_with_agent_batch([msg], seller_id=SELLER, user_id=PHONE)
        batch_instruction = llm_mock.await_args.kwargs["config"].system_instruction
        assert "Mid-conversation turn (history_message_count=2 > 1)" in batch_instruction


def _register_ballon_product(purchase, monkeypatch):
    import test_whatsapp_purchase as fixtures

    ballon = dict(PRODUCTS[0], id="77ebc1e7-e152-49bd-9ac7-5222a39a50fd", name="Ballon Football Taille 5", price=180, stock=20)
    monkeypatch.setattr(fixtures, "PRODUCTS", [*PRODUCTS, ballon])
    purchase.catalog.return_value = ("Owned catalog", "Grocery, Sports", [*PRODUCTS, ballon])
    purchase.orders.return_value = 'CMD-000042 | CONFIRMED | 1x Huile d\'Olive Extra Vierge 1L | PRODUCT_NAMES=["Huile d\'Olive Extra Vierge 1L"]'
    return ballon


async def _complete_first_confirmed_order(purchase):
    await purchase.invoke(
        responses=[
            model_response([("update_basket", dict(action="SELECT_ITEMS", ambiguous=False, items=selected(), **DELIVERY))]),
            decision("CONTINUE"),
        ]
    )
    await purchase.invoke(sequence=2, text="اه", responses=[decision("APPROVE")])
    assert len(purchase.state.order_posts) == 1
    assert purchase.state.context["status"] == "CONSUMED"


@pytest.mark.asyncio
async def test_confirmed_order_allows_new_negotiated_ballon_order_via_select_items_and_delivery(purchase, monkeypatch):
    ballon = _register_ballon_product(purchase, monkeypatch)
    await _complete_first_confirmed_order(purchase)
    first_purchase_id = purchase.state.context["purchaseId"]

    ballon_item = {"product_id": ballon["id"], "product_name": ballon["name"], "quantity": 1, "agreed_unit_price": 153}
    turn_select = await purchase.invoke(
        sequence=4,
        text="بغيت Ballon Football Taille 5 ب 153 درهم",
        responses=[
            model_response([("update_basket", {"action": "SELECT_ITEMS", "ambiguous": False, "items": [ballon_item]})]),
            decision("CONTINUE"),
        ],
    )
    assert purchase.state.context["status"] == "QUOTED"
    assert purchase.state.context["purchaseId"] != first_purchase_id
    assert purchase.state.context["total"] == "153.00"
    assert "Ballon Football Taille 5" in turn_select["agent_reply"]

    await purchase.invoke(
        sequence=5,
        text="اه",
        responses=[
            decision("APPROVE"),
            model_response([("submit_order", {"items": [ballon_item], "confirmation": APPROVAL})]),
        ],
    )
    assert purchase.state.context["status"] == "APPROVED"

    delivery_args = {
        "delivery_name": "ايوب قديوي",
        "delivery_phone": "0658957078",
        "city": "وادي زم",
        "address": "مصلى قديمة",
        "items": [{"product_id": ballon["id"], "product_name": ballon["name"], "quantity": 1, "agreed_unit_price": 180}],
        "confirmation": APPROVAL,
    }
    turn_submit = await purchase.invoke(
        sequence=6,
        text="ايوب قديوي وادي زم مصلى قديمة 0658957078",
        responses=[
            decision("CONTINUE"),
            model_response([("submit_order", delivery_args)]),
            decision("CONTINUE"),
        ],
    )
    assert len(purchase.state.order_posts) == 2
    second = purchase.state.order_posts[1]
    assert second["purchaseId"] != first_purchase_id
    assert second["agreedUnitPrice"] == "153.00"
    assert second["deliveryPhone"] == "212658957078"
    assert second["shippingCity"] == "وادي زم"
    assert "تسجلات الطلبية ديالك بنجاح!" in turn_submit["agent_reply"]


@pytest.mark.asyncio
async def test_confirmed_order_allows_direct_new_selection_over_consumed_while_blocking_true_duplicate(purchase, monkeypatch):
    ballon = _register_ballon_product(purchase, monkeypatch)
    await _complete_first_confirmed_order(purchase)
    first_purchase_id = purchase.state.context["purchaseId"]

    dup_turn = await purchase.invoke(
        sequence=4,
        text="ايوب قديوي وادي زم مصلى قديمة 0658957078",
        responses=[model_response([("submit_order", {"items": selected(), "confirmation": APPROVAL})])],
    )
    assert dup_turn["agent_reply"] == "الطلبية ديالك راه مسجلة ومأكدة من قبل. ما تسجلات حتى طلبية جديدة."
    assert len(purchase.state.order_posts) == 1

    direct_args = {
        "delivery_name": "ايوب قديوي",
        "delivery_phone": "0658957078",
        "city": "وادي زم",
        "address": "مصلى قديمة",
        "items": [{"product_id": ballon["id"], "product_name": ballon["name"], "quantity": 1, "agreed_unit_price": 153}],
        "confirmation": APPROVAL,
    }
    turn_quote = await purchase.invoke(
        sequence=5,
        text="بغيت Ballon Football Taille 5 ب 153 درهم: ايوب قديوي وادي زم مصلى قديمة 0658957078",
        responses=[
            model_response([("submit_order", direct_args)]),
            decision("CONTINUE"),
        ],
    )
    assert purchase.state.context["status"] == "QUOTED"
    assert purchase.state.context["purchaseId"] != first_purchase_id
    assert purchase.state.context["total"] == "153.00"
    assert "واش كتأكد هاد الطلبية؟" in turn_quote["agent_reply"]

    turn_done = await purchase.invoke(sequence=6, text="اه", responses=[decision("APPROVE")])
    assert len(purchase.state.order_posts) == 2
    assert purchase.state.order_posts[1]["agreedUnitPrice"] == "153.00"
    assert purchase.state.order_posts[1]["deliveryPhone"] == "212658957078"
    assert "تسجلات الطلبية ديالك بنجاح!" in turn_done["agent_reply"]


def test_instagram_consumed_guard_skips_when_fresh_active_basket_exists():
    from app import main

    ctx = {"status": "CONSUMED", "reason": "ALREADY_CONFIRMED", "checkoutId": "11111111-1111-4111-8111-111111111111"}
    with patch.object(main, "_basket_state", return_value={"status": "EMPTY", "items": []}):
        assert _is_consumed_already_confirmed(ctx) is True
    active_state = {"status": "ACTIVE", "purchase_id": "22222222-2222-4222-8222-222222222222", "items": [{"product_id": "p1", "quantity": 1}]}
    with patch.object(main, "_basket_state", return_value=active_state):
        assert _is_consumed_already_confirmed(ctx) is False
