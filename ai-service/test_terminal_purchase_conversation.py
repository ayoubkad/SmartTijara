"""Terminal purchase history must not replace the current customer conversation."""
import json
import uuid

import pytest

from app import main
from app.pending_basket import PendingBasketStore
from test_pending_basket import MemoryRedis, PRODUCTS as STORE_ITEMS, request
from test_whatsapp_purchase import purchase, dependencies, start, decision, selected
from test_bounded_tool_continuation import model_response
from test_shared_debounce import isolated_redis, redis_server


def cached(purchase):
    return json.loads(next(iter(purchase.client.values.values())))


def replace_cached(purchase, **changes):
    key = next(iter(purchase.client.values))
    value = {**cached(purchase), **changes}
    purchase.client.values[key] = json.dumps(value)
    return value


def terminal(purchase, status):
    if status == "EXPIRED":
        purchase.state.context = {"status": "NONE", "reason": "PURCHASE_EXPIRED"}
    else:
        purchase.state.context["status"] = status


@pytest.mark.parametrize("entry", ["single", "batch"])
@pytest.mark.parametrize("status", ["EXPIRED", "CANCELLED"])
@pytest.mark.parametrize("has_local_quote", [False, True])
async def test_terminal_history_allows_greeting_on_the_first_fresh_turn(purchase, entry, status, has_local_quote):
    await start(purchase, entry)
    old_id = cached(purchase)["purchase_id"]
    terminal(purchase, status)
    if not has_local_quote:
        purchase.client.values.clear()
    calls = purchase.model.await_count
    reply = "وعليكم السلام، لاباس الحمد لله. كيفاش نقدر نعاونك؟"
    result = await purchase.invoke(entry, sequence=2, text="slm cv", responses=[model_response(text=reply)])
    assert result["agent_reply"] == reply
    assert purchase.model.await_count == calls + 1
    assert cached(purchase)["status"] == "EMPTY"
    assert cached(purchase)["items"] == [] and cached(purchase)["quote"] is None
    assert cached(purchase)["purchase_id"] != old_id
    assert len(purchase.state.quote_posts) == 1 and not purchase.state.order_posts
    assert not purchase.state.reviews


@pytest.mark.parametrize("entry", ["single", "batch"])
@pytest.mark.parametrize("status", ["EXPIRED", "CANCELLED"])
async def test_first_selection_after_terminal_quote_is_fresh_and_unapproved(purchase, entry, status):
    await start(purchase, entry)
    old_id = cached(purchase)["purchase_id"]
    terminal(purchase, status)
    items = [dict(selected()[0], quantity=2)]
    result = await purchase.invoke(entry, sequence=2, text="Je veux seulement deux huiles pour un nouvel achat.", responses=[
        model_response([("update_basket", {"action": "SELECT_ITEMS", "ambiguous": False, "items": items})]),
        decision("CONTINUE")])
    assert purchase.state.context["status"] == "QUOTED"
    assert purchase.state.context["purchaseId"] != old_id
    assert len(purchase.state.context["items"]) == 1 and purchase.state.context["items"][0]["quantity"] == 2
    assert result["agent_reply"] == purchase.state.context["summary"]
    assert not purchase.state.order_posts and not purchase.state.reviews


@pytest.mark.parametrize("entry", ["single", "batch"])
@pytest.mark.parametrize("text,tool,args", [
    ("wach ba9a selti?", "update_basket", {"action": "SHOW", "ambiguous": False}),
    ("bghit nkml talabi", "submit_order", {}),
    ("ahe", "submit_order", {}),
])
async def test_expired_checkout_discussion_uses_status_tool_without_authorizing(purchase, entry, text, tool, args):
    await start(purchase, entry)
    terminal(purchase, "EXPIRED")
    calls = purchase.model.await_count
    result = await purchase.invoke(entry, sequence=2, text=text, responses=[model_response([(tool, args)])])
    assert "سالات صلاحية" in result["agent_reply"]
    assert purchase.model.await_count == calls + 1  # Existing semantic routing; no extra reviewer/continuation.
    assert len(purchase.state.quote_posts) == 1 and not purchase.state.order_posts and not purchase.state.reviews


@pytest.mark.parametrize("entry", ["single", "batch"])
async def test_expired_affirmative_cannot_reselect_old_items_from_model_arguments(purchase, entry):
    await start(purchase, entry)
    terminal(purchase, "EXPIRED")
    result = await purchase.invoke(entry, sequence=2, text="ahe", responses=[
        model_response([("submit_order", {"items": selected()})]), decision("UNCLEAR")])
    assert "سالات صلاحية" in result["agent_reply"]
    assert cached(purchase)["status"] == "EMPTY" and cached(purchase)["items"] == []
    assert len(purchase.state.quote_posts) == 1 and not purchase.state.order_posts and not purchase.state.reviews


@pytest.mark.parametrize("status", ["EXPIRED", "CANCELLED"])
async def test_terminal_gateway_history_does_not_destroy_an_independent_unquoted_selection(purchase, status):
    await start(purchase)
    previous = replace_cached(purchase, quote=None, purchase_id=str(uuid.uuid4()))
    terminal(purchase, status)
    reply = "Bonjour, comment puis-je vous aider ?"
    result = await purchase.invoke(sequence=2, text="slm cv", responses=[model_response(text=reply)])
    assert result["agent_reply"] == reply
    assert cached(purchase)["status"] == "ACTIVE"
    assert cached(purchase)["items"] == previous["items"]
    assert cached(purchase)["purchase_id"] == previous["purchase_id"]


async def test_cancellation_for_a_different_quote_does_not_erase_active_work(purchase):
    await start(purchase)
    previous = cached(purchase)
    terminal(purchase, "CANCELLED")
    purchase.state.context["purchaseId"] = str(uuid.uuid4())
    result = await purchase.invoke(sequence=2, text="slm cv", responses=[model_response(text="Salam !")])
    assert result["agent_reply"] == "Salam !"
    assert cached(purchase)["items"] == previous["items"] and cached(purchase)["quote"] == previous["quote"]


@pytest.mark.parametrize("status", ["EXPIRED", "CANCELLED"])
async def test_terminal_history_cannot_clear_unknown_order_outcome(purchase, status):
    await start(purchase)
    before = replace_cached(purchase, status="UNKNOWN")
    terminal(purchase, status)
    await purchase.invoke(sequence=2, text="ahe")
    assert cached(purchase)["status"] == "UNKNOWN"
    assert cached(purchase)["purchase_id"] == before["purchase_id"]
    assert cached(purchase)["items"] == before["items"]
    assert not purchase.state.order_posts


async def test_terminal_reconciliation_cas_failure_does_not_generate_or_create_order(purchase):
    await start(purchase)
    terminal(purchase, "EXPIRED")
    post = purchase.post.side_effect
    async def conflict_on_context(url, **kwargs):
        response = await post(url, **kwargs)
        if url.endswith("/purchase/context"):
            purchase.client.fail_next_write = True
        return response
    purchase.post.side_effect = conflict_on_context
    calls = purchase.model.await_count
    await purchase.invoke(sequence=2, text="Je choisis une huile.")
    assert purchase.model.await_count == calls and not purchase.state.order_posts
    assert cached(purchase)["status"] == "ACTIVE"


async def test_empty_reconciliation_keeps_source_fences_and_blocks_stale_writes():
    client = MemoryRedis()
    store = PendingBasketStore(client, clock=lambda: 1000)
    claimed = await store.claim_turn(request(channel="WHATSAPP"))
    selected_turn = await store.set_selection(claimed, STORE_ITEMS)
    empty = await store.close(selected_turn, "EMPTY")
    assert empty.writable and empty.state["status"] == "EMPTY" and empty.state["items"] == []
    assert empty.state["purchase_id"] != selected_turn.state["purchase_id"]
    assert empty.state["source_digests"] == selected_turn.state["source_digests"]
    assert client.expiry[empty.key] == 1800
    replay = await store.claim_turn(request(channel="WHATSAPP"))
    assert not replay.writable and replay.reason == "REPLAY_SOURCE"
    stale = await store.set_selection(selected_turn, STORE_ITEMS)
    assert not stale.writable and stale.reason == "CAS_CONFLICT"
    assert await store.current(empty)


async def test_empty_reconciliation_cannot_reset_unknown():
    store = PendingBasketStore(MemoryRedis(), clock=lambda: 1000)
    claimed = await store.claim_turn(request(channel="WHATSAPP"))
    unknown = await store.close(await store.set_selection(claimed, STORE_ITEMS), "UNKNOWN")
    rejected = await store.close(unknown, "EMPTY")
    assert not rejected.writable
    assert await store.current(unknown) and rejected.state == unknown.state


async def test_real_redis_newer_claim_wins_over_expiry_reconciliation(isolated_redis):
    store = PendingBasketStore(isolated_redis, clock=lambda: 1000)
    first = await store.claim_turn(request(channel="WHATSAPP"))
    old = await store.set_selection(first, STORE_ITEMS)
    newer = await store.claim_turn(request(channel="WHATSAPP", timestamp=995, message_id="newer-source"))
    rejected = await store.close(old, "EMPTY")
    assert not rejected.writable and rejected.reason == "CAS_CONFLICT"
    assert await store.current(newer) and newer.state["items"] == STORE_ITEMS
    reconciled = await store.close(newer, "EMPTY")
    assert reconciled.writable and await store.current(reconciled)
    assert reconciled.state["items"] == []
    assert 0 < await isolated_redis.ttl(reconciled.key) <= 1800
