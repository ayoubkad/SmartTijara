import copy
import json

import pytest

from app.basket_recovery import (
    basket_clarification,
    basket_context,
    current_shortages,
    edited_basket,
    merge_basket_candidate,
    shortage_reply,
)


ITEMS = [
    {"product_id": "dfc1efb4-28b9-42b0-804d-9971f96ec441", "product_name": "Huile d'Olive 1L", "quantity": 2},
    {"product_id": "eaea54b4-3467-4c4f-bd0f-6a816b4ca5e0", "product_name": "Dattes Medjool 1kg", "quantity": 3},
    {"product_id": "61a8cc42-b8c7-456f-8619-80784a207219", "product_name": "Miel Pur 500g", "quantity": 1},
]
DELIVERY = {"delivery_name": "Synthetic recipient", "delivery_phone": "212600000123",
            "city": "Synthetic city", "address": "Synthetic address"}
REPLACEMENT = {"id": "7f078e60-50e3-42d4-98c9-122ca4c4c7e3", "name": "Verified alternative 1kg"}


@pytest.fixture(autouse=True)
async def seed_database():
    yield


def state():
    return {"status": "ACTIVE", "revision": 4, "items": copy.deepcopy(ITEMS), "delivery": dict(DELIVERY),
            "shortages": [{"product_id": ITEMS[1]["product_id"], "product_name": ITEMS[1]["product_name"],
                           "requested_quantity": 3, "available_quantity": 2}]}


@pytest.mark.parametrize("arguments", [
    {"quantity": 2},
    {"items": [{"quantity": 2}]},
    {"items": [{"product_id": ITEMS[1]["product_id"], "quantity": 2}]},
    {"items": [{"productId": ITEMS[1]["product_id"].upper(), "quantity": 2}]},
    {"items": [{"product_name": ITEMS[1]["product_name"].lower(), "quantity": 2}]},
])
def test_partial_correction_preserves_every_unaffected_line_and_owned_identity(arguments):
    pending = state()
    original = copy.deepcopy(pending)
    merged = merge_basket_candidate(arguments, pending)
    assert [item["quantity"] for item in merged["items"]] == [2, 2, 1]
    assert merged["items"][0] == ITEMS[0] and merged["items"][2] == ITEMS[2]
    assert merged["items"][1]["product_name"] == ITEMS[1]["product_name"]
    assert all(merged[key] == value for key, value in DELIVERY.items())
    assert pending == original
    merged["items"][0]["quantity"] = 99
    assert pending == original


@pytest.mark.parametrize("arguments", [
    None, [], {"items": None}, {"items": []}, {"items": {}}, {"items": [None]},
    {"items": [{"product_id": "malformed", "quantity": 2}]},
    {"items": [{"product_id": ITEMS[1]["product_id"], "productId": ITEMS[0]["product_id"], "quantity": 2}]},
    {"items": [{"product_id": ITEMS[1]["product_id"], "product_name": ITEMS[0]["product_name"], "quantity": 2}]},
    {"items": [{"product_id": ITEMS[1]["product_id"], "name": "Unrelated historical product", "quantity": 2}]},
    {"items": [{"product_id": ITEMS[1]["product_id"], "quantity": 2},
               {"productId": ITEMS[1]["product_id"], "quantity": 1}]},
    {"items": [{"quantity": 2}, {"quantity": 1}]},
    {"items": [{"product_name": "Unresolved product", "quantity": 2},
               {"product_name": "Unresolved product", "quantity": 1}]},
    {"items": [{"product_id": ITEMS[1]["product_id"], "quantity": True}]},
    {"items": [{"product_id": ITEMS[1]["product_id"], "quantity": 0}]},
    {"items": [{"product_id": ITEMS[1]["product_id"], "quantity": 100}]},
    {"items": [{"product_id": ITEMS[1]["product_id"], "agreed_unit_price": float("nan")}]},
    {"items": [{"product_id": ITEMS[1]["product_id"], "agreed_unit_price": 90, "agreedUnitPrice": 95}]},
])
def test_invalid_candidate_is_rejected_whole_without_partial_drop(arguments):
    pending = state()
    original = copy.deepcopy(pending)
    assert merge_basket_candidate(arguments, pending) is None
    assert pending == original


def test_multiple_distinct_name_only_additions_are_preserved_for_later_authoritative_resolution():
    arguments = {"items": [{"product_name": "New selected first product", "quantity": 1},
                           {"product_name": "New selected second product", "quantity": 2}]}
    merged = merge_basket_candidate(arguments, state())
    assert merged["items"][:3] == ITEMS
    assert merged["items"][3:] == arguments["items"]


def test_delivery_update_preserves_other_delivery_values_and_basket():
    merged = merge_basket_candidate({"city": "New synthetic city"}, state())
    assert merged["items"] == ITEMS
    assert merged["city"] == "New synthetic city"
    assert merged["address"] == DELIVERY["address"]


@pytest.mark.parametrize("quantity", [None, False, 0, 100, "2", 2.5])
def test_invalid_quantity_edit_never_changes_pending_basket(quantity):
    pending = state()
    changed, outcome = edited_basket(pending, {"action": "SET_QUANTITY", "quantity": quantity, "ambiguous": False})
    assert changed is None and outcome == "UNCLEAR"
    assert pending == state()


def test_contextual_edit_changes_only_one_active_shortage():
    changed, outcome = edited_basket(state(), {"action": "SET_QUANTITY", "quantity": 2, "ambiguous": False})
    assert outcome == "UPDATED" and [item["quantity"] for item in changed] == [2, 2, 1]


@pytest.mark.parametrize("shortages", [[], [
    {"product_id": ITEMS[0]["product_id"], "product_name": ITEMS[0]["product_name"],
     "requested_quantity": 2, "available_quantity": 1},
    {"product_id": ITEMS[1]["product_id"], "product_name": ITEMS[1]["product_name"],
     "requested_quantity": 3, "available_quantity": 2},
]])
def test_ambiguous_contextual_target_never_guesses(shortages):
    pending = state()
    pending["shortages"] = shortages
    assert merge_basket_candidate({"quantity": 2}, pending) is None
    assert edited_basket(pending, {"action": "SET_QUANTITY", "quantity": 2, "ambiguous": False}) == (None, "UNCLEAR")


@pytest.mark.parametrize("identifier", ["malformed", "", REPLACEMENT["id"]])
def test_explicit_invalid_or_absent_target_is_not_replaced_by_shortage_guess(identifier):
    assert edited_basket(state(), {"action": "SET_QUANTITY", "target_product_id": identifier,
                                  "quantity": 2, "ambiguous": False}) == (None, "UNCLEAR")


def test_remove_and_substitute_preserve_unaffected_lines_and_drop_old_price():
    pending = state()
    pending["items"][1]["agreed_unit_price"] = 120
    removed, outcome = edited_basket(pending, {"action": "REMOVE_ITEM", "ambiguous": False})
    assert outcome == "UPDATED" and removed == [ITEMS[0], ITEMS[2]]
    replaced, outcome = edited_basket(pending, {"action": "REPLACE_ITEM", "ambiguous": False}, REPLACEMENT)
    assert outcome == "UPDATED" and replaced[0] == ITEMS[0] and replaced[2] == ITEMS[2]
    assert replaced[1] == {"product_id": REPLACEMENT["id"], "product_name": REPLACEMENT["name"], "quantity": 3}
    assert pending["items"][1]["agreed_unit_price"] == 120


@pytest.mark.parametrize("replacement", [None, {}, {"id": "malformed", "name": "Unknown"},
    {"id": ITEMS[0]["product_id"], "name": ITEMS[0]["product_name"]},
    {"id": REPLACEMENT["id"], "name": ""}])
def test_unverified_or_duplicate_substitution_requires_clarification(replacement):
    assert edited_basket(state(), {"action": "REPLACE_ITEM", "ambiguous": False}, replacement) == (None, "UNCLEAR")


@pytest.mark.parametrize("action", ["CANCEL", "NEW_PURCHASE"])
def test_explicit_cancel_or_independent_purchase_returns_no_old_lines(action):
    assert edited_basket(state(), {"action": action, "ambiguous": False}) == ([], action)
    assert edited_basket(state(), {"action": action, "ambiguous": True}) == (None, "UNCLEAR")


def test_removing_last_item_closes_basket_instead_of_creating_empty_order():
    pending = state()
    pending["items"] = [pending["items"][1]]
    assert edited_basket(pending, {"action": "REMOVE_ITEM", "ambiguous": False}) == ([], "CANCEL")


@pytest.mark.parametrize("stock,expected", [(0, 0), (2, 2), (None, None), (False, None), (-1, None), ("2", None), (3, None)])
def test_stock_snapshot_distinguishes_authoritative_zero_from_unknown(stock, expected):
    products = [{"id": ITEMS[1]["product_id"], "stock": stock}]
    shortages = current_shortages(ITEMS, products)
    if expected is None:
        assert shortages == []
    else:
        assert shortages == [dict(state()["shortages"][0], available_quantity=expected)]


def test_duplicate_or_malformed_inventory_rows_do_not_produce_partial_authoritative_claims():
    product = {"id": ITEMS[1]["product_id"], "stock": 2}
    assert current_shortages(ITEMS, [product, product]) == []
    assert current_shortages(ITEMS, [product, {"id": "invalid", "stock": 0}]) == []


@pytest.mark.parametrize("language", ["ar", "fr", "en"])
def test_reply_is_valid_utf8_under_950_bytes_and_keeps_shortage_and_options(language):
    shortages = [dict(item, product_name="تمور وزيت وعسل " * 15) for item in current_shortages(ITEMS, [
        {"id": item["product_id"], "stock": 0} for item in ITEMS])]
    reply = shortage_reply(shortages, preserved=True, reply_language=language)
    assert len(reply.encode("utf-8")) <= 950
    assert reply.encode("utf-8").decode("utf-8") == reply
    # The budget admits fewer whole names, never three abbreviated names.
    assert 0 < reply.count("•") < 3
    assert shortages[0]["product_name"] in reply and "…" not in reply
    assert reply.endswith({"ar": "غادي نعاود نتحقق من المخزون.", "fr": "Le stock sera revérifié.",
                           "en": "Stock will be checked again."}[language])
    clarification = basket_clarification({"shortages": shortages}, reply_language=language)
    assert len(clarification.encode("utf-8")) <= 950


def test_unknown_stock_reply_does_not_invent_available_zero_or_claim_retained_basket():
    invalid = [dict(state()["shortages"][0], available_quantity=None)]
    reply = shortage_reply(invalid, preserved=False, reply_language="en")
    assert "available 0" not in reply and "retained" not in reply and "•" not in reply


def test_whatsapp_shortage_uses_darija_and_exact_fresh_catalog_name():
    name = "  Édition زيت  Extra / Miel (500g) e\u0301  "
    shortages = current_shortages(ITEMS, [{"id": ITEMS[1]["product_id"], "name": name, "stock": 2}],
                                  channel="WHATSAPP")
    reply = shortage_reply(shortages, preserved=True, reply_language="fr", channel="WHATSAPP")
    assert f"• {name}: المطلوب 3، المتوفر 2" in reply
    assert reply.startswith("الكمية اللي بغيتي ما متوفراش كاملة.")
    assert "السلة ديالك باقية محفوظة." in reply
    assert "Stock" not in reply
    assert shortages[0]["product_name"] == name


def test_whatsapp_shortage_never_silently_rewrites_reserved_catalog_name():
    shortages = [dict(state()["shortages"][0], product_name="Édition CMD-123")]
    reply = shortage_reply(shortages, preserved=True, channel="WHATSAPP")
    assert "Édition" not in reply and "CMD" not in reply
    assert "الكمية" in reply


@pytest.mark.parametrize("language", ["ar", "fr", "en"])
@pytest.mark.parametrize("channel", ["INSTAGRAM", "WHATSAPP"])
def test_recovery_replies_preserve_full_catalog_names_without_normalizing(language, channel):
    name = "  Édition زيت  Extra / Miel (500g) e\u0301 — " * 3
    shortages = [dict(state()["shortages"][0], product_name=name)]
    reply = shortage_reply(shortages, preserved=True, reply_language=language, channel=channel)
    clarification = basket_clarification({"shortages": shortages}, reply_language=language)
    assert name in reply and name in clarification
    assert "…" not in reply and "…" not in clarification


@pytest.mark.parametrize("name", ["Édition CMD-123", "Édition\u200b spéciale"])
def test_recovery_replies_omit_names_that_cannot_be_displayed_unchanged(name):
    shortages = [dict(state()["shortages"][0], product_name=name)]
    reply = shortage_reply(shortages, preserved=True, reply_language="fr", channel="INSTAGRAM")
    clarification = basket_clarification({"shortages": shortages}, reply_language="fr")
    assert "Édition" not in reply and "Édition" not in clarification
    assert "Stock insuffisant" in reply and "quantité" in clarification


def test_context_uses_only_pending_candidate_and_no_historical_orders_or_approval_metadata():
    pending = state()
    pending.update(confirmed_orders=[{"name": "Charger / football / kitchen scale"}], approval={"explicit": True})
    pending["items"][0].update(catalog_price=95, orderId=REPLACEMENT["id"])
    pending["delivery"]["approval"] = True
    prompt = basket_context(pending)
    facts = json.loads(prompt.split("\n", 2)[2].split("\n", 1)[0])
    assert facts["items"] == ITEMS and facts["delivery"] == DELIVERY
    assert "Charger" not in prompt and "catalog_price" not in prompt and '"approval"' not in prompt
    assert "never auto-reduce" in prompt and "untrusted candidate" in prompt
    assert basket_context(dict(pending, status="COMPLETED")) == ""


@pytest.mark.parametrize("item", [dict(ITEMS[0], product_id="malformed"), dict(ITEMS[0], quantity=None), {}])
def test_corrupt_pending_state_cannot_drive_a_partial_update(item):
    pending = state()
    pending["items"].append(item)
    assert merge_basket_candidate({"quantity": 2}, pending) is None
    assert edited_basket(pending, {"action": "REMOVE_ITEM", "ambiguous": False}) == (None, "UNCLEAR")
    assert basket_context(pending) == ""
