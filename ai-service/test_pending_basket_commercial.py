import copy
import json

import pytest

from app.basket_recovery import basket_context, merge_basket_candidate
from app.pending_basket import PendingBasketStore
from test_pending_basket import DELIVERY, PRODUCTS, MemoryRedis, request
from test_trusted_basket import quote


def matching_quote(items, purchase_id):
    commercial = quote((95, 140, 85)[:len(items)], tuple(item["quantity"] for item in items))
    commercial["purchaseId"] = purchase_id
    for line, item in zip(commercial["items"], items):
        line["productId"], line["productName"] = item["product_id"], item["product_name"]
    return commercial


@pytest.mark.asyncio
async def test_explicit_initial_selection_is_structured_before_any_checkout():
    redis = MemoryRedis()
    store = PendingBasketStore(redis, clock=lambda: 1000)
    initial = await store.claim_turn(request("WHATSAPP"))
    purchase_id = initial.state["purchase_id"]
    selected = await store.set_selection(initial, PRODUCTS[:2])
    assert selected.writable and selected.active
    assert selected.state["items"] == PRODUCTS[:2] and selected.state["delivery"] == {}
    assert selected.state["commercial_revision"] == 1
    assert selected.state["purchase_id"] == purchase_id
    next_turn = await store.claim_turn(request("WHATSAPP", timestamp=995, message_id="more-delivery"))
    assert next_turn.state["purchase_id"] == purchase_id
    assert next_turn.state["commercial_revision"] == selected.state["commercial_revision"]
    assert next_turn.revision > selected.revision


@pytest.mark.asyncio
async def test_first_backend_quote_binds_authoritative_purchase_without_approval_metadata():
    store = PendingBasketStore(MemoryRedis(), clock=lambda: 1000)
    selected = await store.set_selection(await store.claim_turn(request()), PRODUCTS)
    temporary = selected.state["purchase_id"]
    commercial = matching_quote(PRODUCTS, request().conversation_id)
    bound = await store.bind_quote(selected, dict(commercial, status="APPROVED", approvalSourceMessageId="source"))
    assert bound.writable and bound.state["purchase_id"] != temporary
    assert bound.state["quote"] == commercial
    assert "approvalSourceMessageId" not in bound.token and '"APPROVED"' not in bound.token
    other = dict(commercial, purchaseId=request().integration_id)
    assert not (await store.bind_quote(bound, other)).writable
    assert await store.current(bound)


@pytest.mark.asyncio
async def test_delivery_completion_preserves_commercial_quote_and_version():
    store = PendingBasketStore(MemoryRedis(), clock=lambda: 1000)
    selected = await store.set_selection(await store.claim_turn(request()), PRODUCTS)
    bound = await store.bind_quote(selected, matching_quote(PRODUCTS, selected.state["purchase_id"]))
    completed_delivery = await store.save(bound, PRODUCTS, DELIVERY)
    assert completed_delivery.writable
    assert completed_delivery.state["quote"] == bound.state["quote"]
    assert completed_delivery.state["commercial_revision"] == bound.state["commercial_revision"]
    assert completed_delivery.state["purchase_id"] == bound.state["purchase_id"]


@pytest.mark.asyncio
async def test_material_change_invalidates_quote_without_changing_logical_purchase():
    store = PendingBasketStore(MemoryRedis(), clock=lambda: 1000)
    selected = await store.set_selection(await store.claim_turn(request()), PRODUCTS)
    bound = await store.bind_quote(selected, matching_quote(PRODUCTS, selected.state["purchase_id"]))
    corrected = copy.deepcopy(PRODUCTS)
    corrected[0]["quantity"] = 1
    changed = await store.save(bound, corrected, {})
    assert changed.writable and changed.state["quote"] is None
    assert changed.state["commercial_revision"] == bound.state["commercial_revision"] + 1
    assert changed.state["purchase_id"] == bound.state["purchase_id"]
    assert bound.state["items"] == PRODUCTS


@pytest.mark.asyncio
async def test_current_catalog_price_change_increments_commercial_not_purchase_identity():
    store = PendingBasketStore(MemoryRedis(), clock=lambda: 1000)
    selected = await store.set_selection(await store.claim_turn(request()), PRODUCTS)
    first = matching_quote(PRODUCTS, selected.state["purchase_id"])
    bound = await store.bind_quote(selected, first)
    increased = matching_quote(PRODUCTS, selected.state["purchase_id"])
    increased["items"][0].update(catalogUnitPrice="96.00", unitPrice="96.00", lineTotal="192.00")
    increased.update(subtotal="697.00", total="697.00", fingerprint="b" * 64)
    refreshed = await store.bind_quote(bound, increased)
    assert refreshed.writable
    assert refreshed.state["commercial_revision"] == bound.state["commercial_revision"] + 1
    assert refreshed.state["purchase_id"] == bound.state["purchase_id"]


@pytest.mark.asyncio
async def test_browsing_and_rejected_recommendations_never_become_selected_lines():
    store = PendingBasketStore(MemoryRedis(), clock=lambda: 1000)
    initial = await store.claim_turn(request())
    assert not initial.active and initial.state["items"] == []
    rejected_id = PRODUCTS[2]["product_id"]
    rejected = await store.set_selection(initial, [], rejected_product_ids=[rejected_id])
    assert rejected.writable and not rejected.active and rejected.state["status"] == "EMPTY"
    assert rejected.state["commercial_revision"] == 0
    selected = await store.set_selection(rejected, PRODUCTS[:2])
    assert selected.state["rejected_product_ids"] == [rejected_id]
    assert merge_basket_candidate({"items": [PRODUCTS[2]]}, selected.state) is None
    assert not (await store.save(selected, PRODUCTS, {})).writable
    explicit = await store.set_selection(selected, PRODUCTS)
    assert explicit.writable and explicit.state["rejected_product_ids"] == []
    assert explicit.state["items"] == PRODUCTS


@pytest.mark.asyncio
async def test_completed_purchase_cannot_keep_quote_or_reuse_purchase_identity():
    store = PendingBasketStore(MemoryRedis(), clock=lambda: 1000)
    selected = await store.set_selection(await store.claim_turn(request()), PRODUCTS)
    bound = await store.bind_quote(selected, matching_quote(PRODUCTS, selected.state["purchase_id"]))
    completed = await store.close(bound, "COMPLETED")
    assert completed.state["quote"] is None and completed.state["items"] == []
    later = await store.claim_turn(request(timestamp=995, message_id="new-purchase"))
    assert later.state["purchase_id"] != bound.state["purchase_id"]
    assert later.state["commercial_revision"] == 0
    assert not (await store.bind_quote(completed, bound.state["quote"])).writable


@pytest.mark.asyncio
async def test_valid_legacy_state_migrates_once_without_adopting_approval_or_prices():
    redis = MemoryRedis()
    store = PendingBasketStore(redis, clock=lambda: 1000)
    selected = await store.set_selection(await store.claim_turn(request()), PRODUCTS)
    legacy = {key: value for key, value in selected.state.items()
              if key not in {"purchase_id", "commercial_revision", "rejected_product_ids", "quote"}}
    legacy["schema"] = 1
    redis.values[selected.key] = json.dumps(legacy)
    migrated = await store.claim_turn(request(timestamp=995, message_id="migrate"))
    assert migrated.writable and migrated.state["schema"] == 2 and migrated.state["items"] == PRODUCTS
    assert migrated.state["quote"] is None
    assert migrated.state["purchase_id"] != selected.state["purchase_id"]
    assert migrated.state["commercial_revision"] == 1
    invalid_legacy = dict(legacy, approval={"explicit_approval": True})
    redis.values[selected.key] = json.dumps(invalid_legacy)
    rejected = await store.claim_turn(request(timestamp=996, message_id="unknown-schema-field"))
    assert not rejected.writable and rejected.reason == "STATE_INVALID"


@pytest.mark.asyncio
async def test_stale_concurrent_quote_cannot_override_later_correction():
    store = PendingBasketStore(MemoryRedis(), clock=lambda: 1000)
    selected = await store.set_selection(await store.claim_turn(request()), PRODUCTS)
    next_turn = await store.claim_turn(request(timestamp=995, message_id="later-correction"))
    assert not (await store.bind_quote(selected, matching_quote(PRODUCTS, selected.state["purchase_id"]))).writable
    assert await store.current(next_turn)


@pytest.mark.asyncio
async def test_unknown_and_cache_outage_never_allow_selection_or_quote_binding():
    redis = MemoryRedis()
    store = PendingBasketStore(redis, clock=lambda: 1000)
    selected = await store.set_selection(await store.claim_turn(request()), PRODUCTS)
    unknown = await store.close(selected, "UNKNOWN")
    assert not (await store.set_selection(unknown, PRODUCTS)).writable
    assert not (await store.bind_quote(unknown, matching_quote(PRODUCTS, unknown.state["purchase_id"]))).writable
    redis.fail = True
    assert not await store.current(unknown)


@pytest.mark.asyncio
async def test_context_exposes_selected_quote_and_rejections_but_never_approval():
    store = PendingBasketStore(MemoryRedis(), clock=lambda: 1000)
    selected = await store.set_selection(await store.claim_turn(request()), PRODUCTS[:2],
                                         rejected_product_ids=[PRODUCTS[2]["product_id"]])
    bound = await store.bind_quote(selected, matching_quote(PRODUCTS[:2], selected.state["purchase_id"]))
    context = basket_context(dict(bound.state, approval={"explicit_approval": True}))
    assert PRODUCTS[2]["product_id"] in context
    assert '"commercial_quote"' in context and bound.state["purchase_id"] in context
    assert '"explicit_approval"' not in context
