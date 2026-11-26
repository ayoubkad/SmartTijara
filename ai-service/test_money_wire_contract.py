"""Exact authoritative money through real JSON, basket storage and order adapters."""
import json
from decimal import Decimal
from unittest.mock import AsyncMock, patch

import httpx
import pytest

from app import main
from app.basket_recovery import merge_basket_candidate
from app.checkout_context import gateway_failure_outcome, validated_order_receipt, validated_receipt_amount
from app.order_gateway import interpret_order_response, prepare_order_items
from app.pending_basket import PendingBasketStore
from app.whatsapp_purchase import quote_items
from test_pending_basket import MemoryRedis, request
from test_trusted_basket import quote
from test_checkout_context import SELLER, CONVERSATION, receipt, context
from test_instagram_ai import buffered, claim


AMOUNTS = ["180.00", "235.00", "360.00", "0.01", "0.10", "19.99", "0.00", "90071992547409.93"]


@pytest.mark.parametrize("amount", AMOUNTS)
async def test_authoritative_quote_survives_basket_merge_and_order_json_exactly(amount):
    commercial = quote((amount,), (1,))
    items = quote_items(commercial)
    store = PendingBasketStore(MemoryRedis(), clock=lambda: 1000)
    saved = await store.set_selection(await store.claim_turn(request()), items)
    assert saved.writable
    loaded = await store.claim_turn(request(timestamp=991, message_id="next-source"))
    merged = merge_basket_candidate({}, loaded.state)
    prepared, reason = prepare_order_items(merged["items"], {"product_name": None})
    assert reason is None
    wire = json.loads(json.dumps(prepared))
    assert wire[0]["agreedUnitPrice"] == amount
    assert wire[0]["productName"] == commercial["items"][0]["productName"]


async def test_legacy_numeric_basket_remains_owned_and_writable_after_exact_money_upgrade():
    client = MemoryRedis()
    store = PendingBasketStore(client, clock=lambda: 1000)
    saved = await store.set_selection(await store.claim_turn(request()), quote_items(quote(("19.99",), (1,))))
    key, raw = next(iter(client.values.items()))
    legacy = json.loads(raw)
    legacy["items"][0]["agreed_unit_price"] = 19.99
    client.values[key] = json.dumps(legacy)
    loaded = await store.claim_turn(request(timestamp=991, message_id="next-source"))
    assert loaded.writable
    assert loaded.state["items"][0]["agreed_unit_price"] == "19.99"
    assert loaded.state["purchase_id"] == saved.state["purchase_id"]


def test_real_numeric_receipt_json_is_not_rounded_before_validation():
    raw = json.dumps(receipt(totalAmount="90071992547409.93")).replace('"90071992547409.93"', '90071992547409.93')
    result = interpret_order_response(httpx.Response(201, content=raw), SELLER, CONVERSATION,
        lambda *args: validated_order_receipt(*args, detailed=True), gateway_failure_outcome)
    assert result[0] == "SUCCESS"
    assert result[2]["totalAmount"] == "90071992547409.93"


def test_already_lossy_float_is_not_reinterpreted_as_an_authoritative_receipt_amount():
    assert validated_receipt_amount(float("90071992547409.93"), "MAD") is None


async def test_instagram_claim_preserves_numeric_canonical_command_before_generation():
    from app.chat_worker import chat_worker
    turn = claim()
    checkout = context()
    checkout["orderCommand"]["items"][0]["agreedUnitPrice"] = "90071992547409.93"
    turn["checkoutContext"] = checkout
    raw = json.dumps(turn).replace('"90071992547409.93"', '90071992547409.93')
    incoming = httpx.Response(200, content=raw, request=httpx.Request("POST", "http://gateway.invalid/claim"))
    sent = httpx.Response(200, headers={"X-SmartTijara-Reply-Outcome": "SENT"},
                          request=httpx.Request("POST", "http://gateway.invalid/send"))
    generation = AsyncMock(return_value={"agent_reply": "Bonjour", "media_url": None, "media_type": None})
    with patch.object(chat_worker, "_post", AsyncMock(side_effect=[incoming, sent])), \
         patch.object(chat_worker, "_fetch_custom_prompt", AsyncMock(return_value="")), \
         patch.object(main, "chat_with_agent", generation):
        await chat_worker._execute_instagram_turn(buffered(), None)
    received = generation.call_args.args[0].checkout_context["orderCommand"]["items"][0]
    assert received["agreedUnitPrice"] == "90071992547409.93"


@pytest.mark.parametrize("amount", ["-0.01", "1.001", "not-money", "NaN", "Infinity", "1e3", True,
                                    Decimal("-1"), Decimal("0.001")])
def test_invalid_or_excess_precision_candidates_are_never_submitted(amount):
    prepared, reason = prepare_order_items([{"product_id": "synthetic", "quantity": 1,
                                             "agreed_unit_price": amount}], {"product_name": "Exact name"})
    assert prepared == [] and reason == "VALIDATION_REJECTED"


@pytest.mark.parametrize("amount,expected", [(Decimal("19.99"), "19.99"), ("0.10", "0.10"),
                                            (19.99, "19.99"), (0, "0.00")])
def test_candidate_prices_are_exact_json_values_without_changing_their_value(amount, expected):
    prepared, reason = prepare_order_items([{"product_id": "synthetic", "quantity": 2,
                                             "agreed_unit_price": amount}], {"product_name": "Exact name"})
    assert reason is None and prepared[0]["agreedUnitPrice"] == expected
    assert prepared[0]["quantity"] == 2 and prepared[0]["productName"] == "Exact name"
