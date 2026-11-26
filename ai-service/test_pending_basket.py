import copy
import json
from types import SimpleNamespace

import pytest

from app.pending_basket import PendingBasketStore


SELLER = "c4865f58-17cb-4fb8-a236-8eee3374adef"
CONVERSATION = "44cfdd4f-5bd9-4e38-9fa5-7346bcebc2df"
INTEGRATION = "670ba47e-7137-4552-9d63-b515b972991d"
PRODUCTS = [
    {"product_id": "dfc1efb4-28b9-42b0-804d-9971f96ec441", "product_name": "Huile 1L", "quantity": 2},
    {"product_id": "eaea54b4-3467-4c4f-bd0f-6a816b4ca5e0", "product_name": "Dattes 1kg", "quantity": 3},
    {"product_id": "61a8cc42-b8c7-456f-8619-80784a207219", "product_name": "Miel 500g", "quantity": 1},
]
DELIVERY = {"delivery_name": "Synthetic recipient", "delivery_phone": "212600000123",
            "city": "Synthetic city", "address": "Synthetic address"}


@pytest.fixture(autouse=True)
async def seed_database():
    yield


class MemoryRedis:
    def __init__(self):
        self.values = {}
        self.expiry = {}
        self.reads = 0
        self.fail = False
        self.conflict = False

    async def get(self, key):
        self.reads += 1
        if self.fail:
            raise ConnectionError("Synthetic cache outage")
        return self.values.get(key)

    async def eval(self, script, count, key, presence, expected, replacement, ttl):
        assert count == 1 and "setex" in script and int(ttl) > 0
        if self.fail:
            raise ConnectionError("Synthetic cache outage")
        current = self.values.get(key)
        if (self.conflict or presence == "MISSING" and current is not None
                or presence == "PRESENT" and current != expected):
            return 0
        self.values[key] = replacement
        self.expiry[key] = int(ttl)
        return 1


def request(channel="INSTAGRAM", timestamp=990, message_id="synthetic-1", **changes):
    values = dict(seller_id=SELLER, conversation_id=CONVERSATION, channel=channel,
                  user_id="12345678901234567890" if channel == "INSTAGRAM" else "212600000123",
                  integration_id=INTEGRATION, ai_epoch=7, source_timestamp=timestamp,
                  message_id=message_id, message_fragments=None)
    if channel == "INSTAGRAM":
        values["message_fragments"] = [SimpleNamespace(message_id=message_id, timestamp=timestamp)]
    values.update(changes)
    return SimpleNamespace(**values)


def shortage():
    return [{"product_id": PRODUCTS[1]["product_id"], "requested_quantity": 3, "available_quantity": 2}]


@pytest.mark.asyncio
@pytest.mark.parametrize("channel", ["INSTAGRAM", "WHATSAPP"])
async def test_owned_shortage_basket_survives_next_turn_without_history(channel):
    redis = MemoryRedis()
    store = PendingBasketStore(redis, clock=lambda: 1000)
    turn = await store.claim_turn(request(channel))
    assert turn.writable and not turn.active and turn.revision == 1
    turn = await store.save(turn, PRODUCTS, DELIVERY, shortage(), reason="OUT_OF_STOCK")
    assert turn.active and turn.revision == 2
    next_turn = await store.claim_turn(request(channel, timestamp=995, message_id="synthetic-2"))
    assert next_turn.writable and next_turn.active and next_turn.revision == 3
    assert next_turn.state["items"] == PRODUCTS
    assert next_turn.state["shortages"][0]["product_name"] == PRODUCTS[1]["product_name"]
    assert next_turn.state["delivery"] == DELIVERY
    assert await store.current(next_turn)
    assert not await store.current(turn)
    assert redis.expiry[next_turn.key] == 1800
    assert "212600000123" not in next_turn.key


@pytest.mark.asyncio
async def test_later_model_result_cannot_overwrite_newer_claim_or_execute_as_current():
    store = PendingBasketStore(MemoryRedis(), clock=lambda: 1000)
    first = await store.claim_turn(request())
    first = await store.save(first, PRODUCTS, DELIVERY, shortage())
    old = await store.claim_turn(request(timestamp=992, message_id="older-model"))
    new = await store.claim_turn(request(timestamp=994, message_id="newer-model"))
    corrected = copy.deepcopy(PRODUCTS)
    corrected[1]["quantity"] = 2
    new = await store.save(new, corrected, DELIVERY)
    assert not await store.current(old)
    failed = await store.save(old, PRODUCTS, DELIVERY)
    assert not failed.writable and failed.reason == "CAS_CONFLICT"
    assert await store.current(new)
    assert new.state["items"][1]["quantity"] == 2


@pytest.mark.asyncio
@pytest.mark.parametrize("timestamp,message_id,reason", [
    (995, "synthetic-1", "REPLAY_SOURCE"),
    (989, "older-source", "STALE_SOURCE"),
    (990, "equal-time-source", "STALE_SOURCE"),
])
async def test_replay_and_out_of_order_sources_are_not_writable(timestamp, message_id, reason):
    redis = MemoryRedis()
    store = PendingBasketStore(redis, clock=lambda: 1000)
    turn = await store.claim_turn(request())
    turn = await store.save(turn, PRODUCTS, DELIVERY)
    replay = await store.claim_turn(request(timestamp=timestamp, message_id=message_id))
    assert replay.enabled and not replay.writable and replay.reason == reason
    assert await store.current(turn)


@pytest.mark.asyncio
@pytest.mark.parametrize("status", ["CANCELLED", "COMPLETED"])
async def test_completion_and_cancellation_tombstones_do_not_resurrect_old_orders(status):
    store = PendingBasketStore(MemoryRedis(), clock=lambda: 1000)
    turn = await store.claim_turn(request())
    turn = await store.save(turn, PRODUCTS, DELIVERY)
    closed = await store.close(turn, status)
    assert not closed.active and not closed.state["items"] and not closed.state["delivery"]
    resurrected = await store.save(closed, PRODUCTS, DELIVERY)
    assert not resurrected.writable and resurrected.reason == "STATE_INVALID"
    replay = await store.claim_turn(request())
    assert not replay.writable and replay.reason == "REPLAY_SOURCE"
    fresh = await store.claim_turn(request(timestamp=995, message_id="independent-new-purchase"))
    assert fresh.writable and not fresh.active and fresh.state["items"] == [] and fresh.state["status"] == "EMPTY"
    new_purchase = await store.save(fresh, [PRODUCTS[0]], DELIVERY)
    assert new_purchase.active and new_purchase.state["items"] == [PRODUCTS[0]]


@pytest.mark.asyncio
@pytest.mark.parametrize("status", ["PREPARED", "UNKNOWN"])
async def test_prepared_and_uncertain_baskets_are_not_editable_authority(status):
    store = PendingBasketStore(MemoryRedis(), clock=lambda: 1000)
    turn = await store.claim_turn(request())
    saved = await store.save(turn, PRODUCTS, DELIVERY, status=status)
    assert saved.writable and not saved.active and saved.state["items"] == PRODUCTS
    assert set(saved.state) == {"schema", "owner", "revision", "status", "updated_at", "source_timestamp",
                                "source_digests", "items", "delivery", "shortages", "reason", "purchase_id",
                                "commercial_revision", "rejected_product_ids", "quote"}


@pytest.mark.asyncio
async def test_whatsapp_batch_uses_ordered_owned_sources_and_one_epoch():
    fragments = [SimpleNamespace(message_id=f"source-{index}", timestamp=990 + index,
                  seller_id=SELLER, conversation_id=CONVERSATION, channel="WHATSAPP",
                  sender_phone="212600000123", ai_epoch=7) for index in range(3)]
    store = PendingBasketStore(MemoryRedis(), clock=lambda: 1000)
    turn = await store.claim_turn(request("WHATSAPP", message_fragments=fragments, ai_epoch=None))
    assert turn.writable and turn.state["source_timestamp"] == 992
    assert len(turn.state["source_digests"]) == 3
    fragments[1].ai_epoch = 8
    assert not (await store.claim_turn(request("WHATSAPP", message_fragments=fragments))).enabled


@pytest.mark.asyncio
@pytest.mark.parametrize("changes", [
    {"seller_id": "invalid"}, {"conversation_id": None}, {"integration_id": None},
    {"user_id": "not-a-participant"}, {"message_fragments": None, "source_timestamp": None},
    {"message_fragments": [SimpleNamespace(message_id="source", timestamp=float("nan"))]},
    {"message_fragments": [SimpleNamespace(message_id="source", timestamp=1006)]},
    {"message_fragments": [SimpleNamespace(message_id="source", timestamp=-1000)]},
    {"message_fragments": [SimpleNamespace(message_id="source", timestamp=990, seller_id=INTEGRATION)]},
])
async def test_missing_or_invalid_strong_ownership_disables_state_without_redis(changes):
    redis = MemoryRedis()
    turn = await PendingBasketStore(redis, clock=lambda: 1000).claim_turn(request(**changes))
    assert not turn.enabled and not turn.writable and turn.reason == "SOURCE_UNAVAILABLE"
    assert redis.reads == 0


@pytest.mark.asyncio
@pytest.mark.parametrize("changes", [
    {"seller_id": INTEGRATION}, {"conversation_id": INTEGRATION},
    {"integration_id": CONVERSATION}, {"user_id": "99999999999999999999"},
])
async def test_seller_conversation_integration_and_participant_are_separate_namespaces(changes):
    redis = MemoryRedis()
    store = PendingBasketStore(redis, clock=lambda: 1000)
    original = await store.claim_turn(request())
    original = await store.save(original, PRODUCTS, DELIVERY)
    other = await store.claim_turn(request(**changes))
    assert other.writable and other.key != original.key and other.state["items"] == []


@pytest.mark.asyncio
async def test_whatsapp_epoch_and_channel_isolate_old_drafts():
    store = PendingBasketStore(MemoryRedis(), clock=lambda: 1000)
    original = await store.claim_turn(request("WHATSAPP"))
    original = await store.save(original, PRODUCTS, DELIVERY)
    changed = await store.claim_turn(request("WHATSAPP", ai_epoch=8))
    assert changed.key != original.key and changed.state["items"] == []
    instagram = await store.claim_turn(request())
    assert instagram.key not in {original.key, changed.key}


@pytest.mark.asyncio
async def test_only_whitelisted_candidate_values_are_retained_and_copies_are_independent():
    store = PendingBasketStore(MemoryRedis(), clock=lambda: 1000)
    turn = await store.claim_turn(request())
    items = copy.deepcopy(PRODUCTS)
    items[0].update(agreed_unit_price=90, catalog_price=95, confirmed=True, stock=500)
    delivery = dict(DELIVERY, checkoutId=CONVERSATION, approval={"explicit_approval": True})
    saved = await store.save(turn, items, delivery)
    assert saved.state["items"][0] == dict(PRODUCTS[0], agreed_unit_price="90.00")
    assert saved.state["delivery"] == DELIVERY
    items[0]["quantity"] = 99
    assert saved.state["items"][0]["quantity"] == 2
    assert "approval" not in saved.token and "catalog_price" not in saved.token


@pytest.mark.asyncio
@pytest.mark.parametrize("item_change", [
    {"product_id": "not-a-uuid"}, {"quantity": True}, {"quantity": 0}, {"quantity": 100},
    {"agreed_unit_price": float("nan")}, {"agreed_unit_price": -1}, {"product_name": ""},
])
async def test_invalid_basket_candidate_never_replaces_verified_state(item_change):
    store = PendingBasketStore(MemoryRedis(), clock=lambda: 1000)
    turn = await store.claim_turn(request())
    good = await store.save(turn, PRODUCTS, DELIVERY)
    items = copy.deepcopy(PRODUCTS)
    items[0].update(item_change)
    bad = await store.save(good, items, DELIVERY)
    assert not bad.writable and bad.reason == "STATE_INVALID"
    assert await store.current(good)


@pytest.mark.asyncio
async def test_unknown_stock_and_unselected_shortage_are_never_invented_as_zero():
    store = PendingBasketStore(MemoryRedis(), clock=lambda: 1000)
    turn = await store.claim_turn(request())
    for unavailable in [None, -1, True, "2"]:
        invalid = [{"product_id": PRODUCTS[1]["product_id"], "requested_quantity": 3,
                    "available_quantity": unavailable}]
        assert not (await store.save(turn, PRODUCTS, DELIVERY, invalid)).writable
    invalid = [{"product_id": INTEGRATION, "requested_quantity": 3, "available_quantity": 2}]
    assert not (await store.save(turn, PRODUCTS, DELIVERY, invalid)).writable
    assert not (await store.save(turn, PRODUCTS, DELIVERY, {})).writable


@pytest.mark.asyncio
async def test_corrupt_or_expired_cache_fails_closed_without_rewriting():
    now = [1000]
    redis = MemoryRedis()
    store = PendingBasketStore(redis, clock=lambda: now[0])
    turn = await store.claim_turn(request())
    raw = redis.values[turn.key]
    for change in [{"status": []}, {"revision": True}, {"owner": {}},
                   {"approval": True}, {"source_digests": ["invalid"]}]:
        corrupt = dict(json.loads(raw), **change)
        redis.values[turn.key] = json.dumps(corrupt)
        failed = await store.claim_turn(request(timestamp=995, message_id="next"))
        assert not failed.writable and failed.reason == "STATE_INVALID"
        assert redis.values[turn.key] == json.dumps(corrupt)
    redis.values[turn.key] = raw
    now[0] = 3000
    expired = await store.claim_turn(request(timestamp=2999, message_id="fresh"))
    assert not expired.writable and expired.reason == "STATE_INVALID"


@pytest.mark.asyncio
async def test_cache_outage_and_claim_cas_conflict_do_not_grant_write_permission():
    redis = MemoryRedis()
    store = PendingBasketStore(redis, clock=lambda: 1000)
    redis.fail = True
    failed = await store.claim_turn(request())
    assert not failed.enabled and not failed.writable and failed.reason == "CACHE_UNAVAILABLE"
    redis.fail = False
    redis.conflict = True
    conflict = await store.claim_turn(request())
    assert conflict.enabled and not conflict.writable and conflict.reason == "CAS_CONFLICT"


@pytest.mark.asyncio
async def test_source_history_is_bounded_without_raw_identifiers():
    now = [1000]
    redis = MemoryRedis()
    store = PendingBasketStore(redis, clock=lambda: now[0])
    turn = None
    for index in range(205):
        now[0] += 1
        turn = await store.claim_turn(request(timestamp=now[0], message_id=f"synthetic-source-{index}"))
        assert turn.writable
    assert len(turn.state["source_digests"]) == 200
    assert "synthetic-source" not in turn.token


@pytest.mark.asyncio
@pytest.mark.parametrize("fragments", [
    [],
    [SimpleNamespace(message_id="same", timestamp=990), SimpleNamespace(message_id="same", timestamp=991)],
    [SimpleNamespace(message_id="later", timestamp=991), SimpleNamespace(message_id="earlier", timestamp=990)],
    [SimpleNamespace(message_id="source", timestamp=10 ** 1000)],
    [SimpleNamespace(message_id="\ud800", timestamp=990)],
])
async def test_ambiguous_or_invalid_source_sets_never_read_cache(fragments):
    redis = MemoryRedis()
    turn = await PendingBasketStore(redis, clock=lambda: 1000).claim_turn(request(message_fragments=fragments))
    assert not turn.enabled and redis.reads == 0


@pytest.mark.asyncio
@pytest.mark.parametrize("epoch", [None, -1, True, "7"])
async def test_whatsapp_without_strict_epoch_never_reuses_old_state(epoch):
    redis = MemoryRedis()
    turn = await PendingBasketStore(redis, clock=lambda: 1000).claim_turn(request("WHATSAPP", ai_epoch=epoch))
    assert not turn.enabled and redis.reads == 0


@pytest.mark.asyncio
async def test_duplicate_and_oversized_product_lists_are_rejected_without_partial_state():
    store = PendingBasketStore(MemoryRedis(), clock=lambda: 1000)
    turn = await store.claim_turn(request())
    for items in [[], [PRODUCTS[0], PRODUCTS[0]], PRODUCTS * 7]:
        invalid = await store.save(turn, items, DELIVERY)
        assert not invalid.writable and invalid.reason == "STATE_INVALID"
        assert await store.current(turn)


@pytest.mark.asyncio
async def test_cache_error_after_valid_claim_cannot_save_or_pass_current_guard():
    redis = MemoryRedis()
    store = PendingBasketStore(redis, clock=lambda: 1000)
    turn = await store.claim_turn(request())
    redis.fail = True
    assert not await store.current(turn)
    failed = await store.save(turn, PRODUCTS, DELIVERY)
    assert not failed.writable and failed.reason == "CACHE_UNAVAILABLE"


@pytest.mark.asyncio
async def test_ambiguous_canonical_submission_without_prior_basket_leaves_unknown_tombstone():
    store = PendingBasketStore(MemoryRedis(), clock=lambda: 1000)
    initial = await store.claim_turn(request())
    assert initial.state["status"] == "EMPTY"
    unknown = await store.close(initial, "UNKNOWN")
    assert unknown.writable and unknown.state["status"] == "UNKNOWN" and unknown.state["items"] == []
    next_turn = await store.claim_turn(request(timestamp=995, message_id="later-confirmation"))
    assert next_turn.writable and not next_turn.active and next_turn.state["status"] == "UNKNOWN"
    assert not await store.current(unknown)
    retry = await store.save(next_turn, PRODUCTS, DELIVERY)
    assert not retry.writable and retry.reason == "STATE_INVALID"
    assert await store.current(next_turn)
