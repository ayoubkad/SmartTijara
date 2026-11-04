import copy
import uuid
from decimal import Decimal

import pytest

from app.trusted_basket import render_basket_summary, validate_gateway_quote


PURCHASE = "44cfdd4f-5bd9-4e38-9fa5-7346bcebc2df"
PRODUCT_IDS = ["dfc1efb4-28b9-42b0-804d-9971f96ec441", "eaea54b4-3467-4c4f-bd0f-6a816b4ca5e0",
               "61a8cc42-b8c7-456f-8619-80784a207219"]


def quote(prices=(95, 140), quantities=(1, 1), units=None):
    units = prices if units is None else units
    items, subtotal, discount, total = [], Decimal("0.00"), Decimal("0.00"), Decimal("0.00")
    for index, (price, quantity, unit) in enumerate(zip(prices, quantities, units)):
        catalog, effective = Decimal(str(price)), Decimal(str(unit))
        line_discount, line_total = (catalog - effective) * quantity, effective * quantity
        items.append({"productId": PRODUCT_IDS[index] if index < 3 else str(uuid.UUID(int=index)),
                      "productName": ("Oil", "Honey", "Rope")[index] if index < 3 else f"Product {index}",
                      "quantity": quantity, "catalogUnitPrice": format(catalog, ".2f"),
                      "unitPrice": format(effective, ".2f"), "lineDiscount": format(line_discount, ".2f"),
                      "lineTotal": format(line_total, ".2f")})
        subtotal += catalog * quantity
        discount += line_discount
        total += line_total
    return {"purchaseId": PURCHASE, "fingerprint": "a" * 64, "currency": "MAD", "items": items,
            "subtotal": format(subtotal, ".2f"), "discount": format(discount, ".2f"),
            "total": format(total, ".2f"), "additionalCharges": "0.00"}


@pytest.mark.parametrize("prices,quantities,names,total", [
    ((95, 140, 85), (2, 1, 2), ("Oil", "Honey", "Jump rope"), "500.00"),
    ((240, 85), (1, 2), ("Pan", "Jump rope"), "410.00"),
    ((95, 140), (1, 1), ("Oil", "Honey"), "235.00"),
    ((95, 140, 85), (3, 2, 2), ("Oil", "Honey", "Jump rope"), "735.00"),
])
def test_incident_baskets_render_exact_authoritative_amounts(prices, quantities, names, total):
    commercial = quote(prices, quantities)
    for item, name in zip(commercial["items"], names):
        item["productName"] = name
    original = copy.deepcopy(commercial)
    valid = validate_gateway_quote(commercial)
    assert valid["total"] == total
    rendered = render_basket_summary(commercial)
    assert f"{total.rstrip('0').rstrip('.')} درهم" in rendered
    assert rendered.count("•") == len(prices)
    assert all(name in rendered for name in names)
    assert len(rendered.encode()) <= 950
    assert commercial == original


def test_decimal_discount_preserves_fifteen_percent_policy_and_exact_totals():
    commercial = quote((95, "0.10"), (2, 3), units=("85.50", "0.09"))
    valid = validate_gateway_quote(commercial)
    assert valid["subtotal"] == "190.30"
    assert valid["discount"] == "19.03"
    assert valid["total"] == "171.27"
    assert "19.03 درهم" in render_basket_summary(commercial)
    assert validate_gateway_quote(quote((100,), (1,), units=(85,))) is not None
    assert validate_gateway_quote(quote((100,), (1,), units=("84.99",))) is None


@pytest.mark.parametrize("change", [
    {"currency": "USD"}, {"purchaseId": "invalid"}, {"fingerprint": "a" * 63},
    {"subtotal": "500.00"}, {"discount": "0.01"}, {"total": "500.00"},
    {"additionalCharges": "1.00"}, {"items": []}, {"total": float("nan")},
    {"total": True}, {"total": "235.001"}, {"total": "2.35e2"},
    {"total": "9999999999999999999999999999999999999"},
])
def test_untrusted_or_malformed_commercial_amounts_fail_closed(change):
    commercial = dict(quote(), **change)
    assert validate_gateway_quote(commercial) is None
    assert render_basket_summary(commercial) is None


@pytest.mark.parametrize("change", [
    {"productId": "invalid"}, {"quantity": True}, {"quantity": 100}, {"quantity": 0},
    {"productName": ""}, {"unitPrice": "96.00"}, {"lineDiscount": "1.00"},
    {"lineTotal": "0.00"}, {"catalogUnitPrice": float("inf")}, {"unitPrice": "95.001"},
])
def test_untrusted_line_arithmetic_and_identity_fail_closed(change):
    commercial = quote()
    commercial["items"][0].update(change)
    assert validate_gateway_quote(commercial) is None


def test_selected_identity_quantity_and_purchase_must_match_quote():
    commercial = quote()
    selected = [{"product_id": item["productId"], "quantity": item["quantity"]} for item in commercial["items"]]
    assert validate_gateway_quote(commercial, selected, PURCHASE) == commercial
    assert validate_gateway_quote(commercial, list(reversed(selected)), PURCHASE) == commercial
    assert validate_gateway_quote(commercial, selected, PRODUCT_IDS[0]) is None
    assert validate_gateway_quote(commercial, selected[:1], PURCHASE) is None
    selected[0]["quantity"] = 2
    assert validate_gateway_quote(commercial, selected, PURCHASE) is None
    commercial["items"].append(commercial["items"][0])
    assert validate_gateway_quote(commercial) is None


def test_gateway_approval_metadata_is_not_cache_authorization():
    commercial = quote()
    response = dict(commercial, status="APPROVED", approvalSourceMessageId="source", reason=None,
                    summary="Gateway exact canonical text")
    assert validate_gateway_quote(response) == commercial
    assert "APPROVED" not in str(validate_gateway_quote(response))


def test_zero_prices_do_not_divide_by_zero_or_invent_discounts():
    commercial = quote((0,), (2,))
    assert validate_gateway_quote(commercial)["total"] == "0.00"


def test_whatsapp_summary_uses_darija_and_exact_catalog_names_at_235_mad():
    commercial = quote()
    names = ["  Huile d'Olive  Extra Vierge 1L — Édition زيت  ", "Miel Pur de Thym 500g (Bio) / عسل e\u0301"]
    for item, name in zip(commercial["items"], names):
        item["productName"] = name
    original = copy.deepcopy(commercial)
    rendered = render_basket_summary(commercial)
    assert rendered.startswith("هادي الطلبية ديالك:")
    assert "المجموع: 235 درهم" in rendered
    assert "واش كتأكد هاد الطلبية؟" in rendered
    assert all(f"• {name}\n" in rendered for name in names)
    assert not any(label in rendered for label in ("Panier", "Total:", "Confirmez", " MAD"))
    assert commercial == original


def test_whatsapp_summary_keeps_long_name_or_declines_instead_of_abbreviating():
    commercial = quote((1,), (1,))
    name = "Édition زيت " * 20
    commercial["items"][0]["productName"] = name
    assert name in render_basket_summary(commercial, maximum_bytes=4000)
    assert render_basket_summary(commercial, maximum_bytes=400) is None


def test_whatsapp_summary_declines_names_changed_by_outbound_safety_filter():
    commercial = quote((1,), (1,))
    commercial["items"][0]["productName"] = "Édition CMD-123"
    assert render_basket_summary(commercial) is None


def test_large_unicode_baskets_are_never_silently_truncated():
    commercial = quote((1,) * 20, (99,) * 20)
    for item in commercial["items"]:
        item["productName"] = "زيت وعسل وتمور " * 15
    assert render_basket_summary(commercial) is None
    assert render_basket_summary(commercial, maximum_bytes=4000) is None
