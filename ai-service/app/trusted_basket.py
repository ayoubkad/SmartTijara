"""Exact commercial quote validation and bounded customer-facing basket rendering."""
from __future__ import annotations

from dataclasses import dataclass
from decimal import Decimal, InvalidOperation, localcontext
import re
from typing import Any, Optional
import uuid

from app.customer_messages import sanitize_customer_message

_MAX_AMOUNT = Decimal("99999999999999999.99")
_MONEY = re.compile(r"(?:0|[1-9][0-9]{0,16})(?:\.[0-9]{1,2})?\Z")
_FINGERPRINT = re.compile(r"[a-f0-9]{64}")
_QUOTE_FIELDS = {"purchaseId", "fingerprint", "currency", "items", "subtotal", "discount", "total", "additionalCharges"}
_ITEM_AMOUNT_KEYS = ("catalogUnitPrice", "unitPrice", "lineDiscount", "lineTotal")
_TOTAL_AMOUNT_KEYS = ("subtotal", "discount", "total", "additionalCharges")


@dataclass
class _QuoteTotals:
    subtotal: Decimal = Decimal("0.00")
    discount: Decimal = Decimal("0.00")
    total: Decimal = Decimal("0.00")


def _identifier(value):
    if not isinstance(value, str):
        return None
    try:
        return str(uuid.UUID(value))
    except (ValueError, TypeError, AttributeError):
        return None


def _parse_decimal_text(text: str) -> Optional[Decimal]:
    if _MONEY.fullmatch(text) is None:
        return None
    try:
        amount = Decimal(text)
    except InvalidOperation:
        return None
    return None if amount > _MAX_AMOUNT else amount.quantize(Decimal("0.01"))


def _amount(value, *, candidate=False):
    if type(value) not in {str, int, float, Decimal}:
        return None
    if type(value) is float and not candidate:
        # An already-rounded float is not an authoritative decimal. Only an
        # exactly representable cent value can survive this compatibility path.
        value = Decimal.from_float(value)
    return _parse_decimal_text(str(value))


def _money(value):
    return format(value, ".2f")


def money_text(value, *, candidate=False):
    """Exact JSON-safe cents; numeric model proposals remain untrusted candidates."""
    amount = _amount(value, candidate=candidate)
    return _money(amount) if amount is not None else None


def _name(value):
    if not isinstance(value, str) or not value.strip():
        return False
    try:
        return len(value.encode("utf-16-le")) // 2 <= 255
    except UnicodeError:
        return False


def _valid_quantity(quantity: Any) -> bool:
    return type(quantity) is int and 1 <= quantity <= 99


def _parse_selected_entry(item: Any, result: dict) -> Optional[tuple[str, int]]:
    if not isinstance(item, dict):
        return None
    identifier = _identifier(item.get("product_id", item.get("productId")))
    if identifier is None or identifier in result:
        return None
    quantity = item.get("quantity")
    return (identifier, quantity) if _valid_quantity(quantity) else None


def _selected(values):
    if not isinstance(values, list) or not 1 <= len(values) <= 20:
        return None
    result = {}
    for item in values:
        parsed = _parse_selected_entry(item, result)
        if parsed is None:
            return None
        result[parsed[0]] = parsed[1]
    return result


def _validate_quote_purchase_id(value: dict, expected_purchase_id: Any) -> Optional[str]:
    identifier = _identifier(value.get("purchaseId"))
    if identifier is None:
        return None
    if expected_purchase_id is not None and identifier != _identifier(expected_purchase_id):
        return None
    return identifier


def _validate_quote_fingerprint(value: dict) -> Optional[str]:
    if value.get("currency") != "MAD":
        return None
    fingerprint = value.get("fingerprint")
    if not isinstance(fingerprint, str) or _FINGERPRINT.fullmatch(fingerprint) is None:
        return None
    return fingerprint


def _validate_quote_header(value: Any, purchase_id: Any) -> Optional[tuple[str, str]]:
    if not isinstance(value, dict) or not _QUOTE_FIELDS.issubset(value):
        return None
    identifier = _validate_quote_purchase_id(value, purchase_id)
    fingerprint = _validate_quote_fingerprint(value)
    if identifier is None or fingerprint is None:
        return None
    return identifier, fingerprint


def _parse_quote_item_amounts(item: dict) -> Optional[dict[str, Decimal]]:
    amounts = {key: _amount(item.get(key)) for key in _ITEM_AMOUNT_KEYS}
    return None if any(amount is None for amount in amounts.values()) else amounts


def _item_arithmetic_valid(amounts: dict[str, Decimal], quantity: int) -> bool:
    catalog, unit = amounts["catalogUnitPrice"], amounts["unitPrice"]
    if unit > catalog or catalog - unit > catalog * Decimal("0.15"):
        return False
    if amounts["lineDiscount"] != (catalog - unit) * quantity:
        return False
    return amounts["lineTotal"] == unit * quantity


def _extract_item_header(item: Any, seen: set, selected: Optional[dict]) -> Optional[tuple[str, str, int]]:
    if not isinstance(item, dict):
        return None
    product_id = _identifier(item.get("productId"))
    if product_id is None or product_id in seen:
        return None
    name, quantity = item.get("productName"), item.get("quantity")
    if not _name(name) or not _valid_quantity(quantity):
        return None
    if selected is not None and selected.get(product_id) != quantity:
        return None
    return product_id, name, quantity


def _record_quote_item(
    header: tuple[str, str, int],
    amounts: dict[str, Decimal],
    totals: _QuoteTotals,
) -> dict:
    product_id, name, quantity = header
    totals.subtotal += amounts["catalogUnitPrice"] * quantity
    totals.discount += amounts["lineDiscount"]
    totals.total += amounts["lineTotal"]
    formatted_amounts = {k: _money(v) for k, v in amounts.items()}
    return {"productId": product_id, "productName": name, "quantity": quantity, **formatted_amounts}


def _validate_single_quote_item(item: Any, seen: set, selected: Optional[dict], totals: _QuoteTotals) -> Optional[dict]:
    header = _extract_item_header(item, seen, selected)
    if header is None:
        return None
    amounts = _parse_quote_item_amounts(item)
    if amounts is None or not _item_arithmetic_valid(amounts, header[2]):
        return None
    seen.add(header[0])
    return _record_quote_item(header, amounts, totals)


def _parse_supplied_totals(value: dict) -> Optional[dict[str, Decimal]]:
    supplied = {key: _amount(value.get(key)) for key in _TOTAL_AMOUNT_KEYS}
    return None if any(amount is None for amount in supplied.values()) else supplied


def _supplied_totals_match(supplied: dict[str, Decimal], totals: _QuoteTotals) -> bool:
    if supplied["additionalCharges"] != 0 or supplied["subtotal"] != totals.subtotal:
        return False
    if supplied["discount"] != totals.discount or supplied["total"] != totals.total:
        return False
    return totals.total == totals.subtotal - totals.discount and totals.total <= _MAX_AMOUNT


def _validate_quote_totals(value: dict, totals: _QuoteTotals) -> Optional[dict[str, Decimal]]:
    supplied = _parse_supplied_totals(value)
    if supplied is None or not _supplied_totals_match(supplied, totals):
        return None
    return supplied


def _validate_quote_items_and_totals(
    value: dict,
    raw_items: list,
    selected: Optional[dict],
) -> Optional[tuple[list, dict[str, Decimal]]]:
    result, seen, totals = [], set(), _QuoteTotals()
    with localcontext() as context:
        context.prec = 50
        for item in raw_items:
            validated_item = _validate_single_quote_item(item, seen, selected, totals)
            if validated_item is None:
                return None
            result.append(validated_item)
        if selected is not None and seen != set(selected):
            return None
        supplied = _validate_quote_totals(value, totals)
        if supplied is None:
            return None
    return result, supplied


def _coerce_selected_filter(selected_items: Any) -> tuple[bool, Optional[dict]]:
    if selected_items is None:
        return True, None
    selected = _selected(selected_items)
    return (selected is not None), selected


def _build_quote_response(header: tuple[str, str], result: list, supplied: dict[str, Decimal]) -> dict:
    identifier, fingerprint = header
    formatted_totals = {k: _money(v) for k, v in supplied.items()}
    return {"purchaseId": identifier, "fingerprint": fingerprint, "currency": "MAD", "items": result, **formatted_totals}


def validate_gateway_quote(value, selected_items=None, purchase_id=None):
    header = _validate_quote_header(value, purchase_id)
    if header is None:
        return None
    raw = value.get("items")
    if not isinstance(raw, list) or not 1 <= len(raw) <= 20:
        return None
    selected_ok, selected = _coerce_selected_filter(selected_items)
    if not selected_ok:
        return None
    validated = _validate_quote_items_and_totals(value, raw, selected)
    if validated is None:
        return None
    return _build_quote_response(header, validated[0], validated[1])


def _strip_zero_decimals(amount_text: str) -> str:
    return amount_text.rstrip("0").rstrip(".")


def _format_summary_lines(valid: dict, request_approval: bool) -> str:
    lines = [
        f"• {item['productName']}\n  الكمية: {item['quantity']} — الثمن للوحدة: {_strip_zero_decimals(item['unitPrice'])} درهم"
        for item in valid["items"]
    ]
    ending = [f"المجموع: {_strip_zero_decimals(valid['total'])} درهم"]
    if Decimal(valid["discount"]) > 0:
        ending.insert(0, f"التخفيض: {_strip_zero_decimals(valid['discount'])} درهم")
    if request_approval:
        ending.append("واش كتأكد هاد الطلبية؟")
    return "\n\n".join(["هادي الطلبية ديالك:", *lines, *ending])


def render_basket_summary(quote, *, request_approval=True, maximum_bytes=950):
    """Render WhatsApp's Darija recap without changing authoritative catalog names."""
    valid = validate_gateway_quote(quote)
    if valid is None or type(maximum_bytes) is not int:
        return None
    if not 400 <= maximum_bytes <= 4000:
        return None
    rendered = _format_summary_lines(valid, request_approval)
    if len(rendered.encode("utf-8")) > maximum_bytes:
        return None
    return rendered if sanitize_customer_message(rendered) == rendered else None
