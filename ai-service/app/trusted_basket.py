"""Exact commercial quote validation and bounded customer-facing basket rendering."""
from __future__ import annotations

import re
import uuid
from decimal import Decimal, InvalidOperation, localcontext

from app.customer_messages import sanitize_customer_message


_MAX_AMOUNT = Decimal("99999999999999999.99")
_MONEY = re.compile(r"(?:0|[1-9][0-9]{0,16})(?:\.[0-9]{1,2})?\Z")
_QUOTE_FIELDS = {"purchaseId", "fingerprint", "currency", "items", "subtotal", "discount", "total", "additionalCharges"}


def _identifier(value):
    if not isinstance(value, str):
        return None
    try:
        return str(uuid.UUID(value))
    except (ValueError, TypeError, AttributeError):
        return None


def _amount(value, *, candidate=False):
    if type(value) not in {str, int, float, Decimal}:
        return None
    if type(value) is float and not candidate:
        # An already-rounded float is not an authoritative decimal. Only an
        # exactly representable cent value can survive this compatibility path.
        value = Decimal.from_float(value)
    text = str(value)
    if _MONEY.fullmatch(text) is None:
        return None
    try:
        amount = Decimal(text)
        if amount > _MAX_AMOUNT:
            return None
        return amount.quantize(Decimal("0.01"))
    except InvalidOperation:
        return None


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


def _selected(values):
    if not isinstance(values, list) or not 1 <= len(values) <= 20:
        return None
    result = {}
    for item in values:
        if not isinstance(item, dict):
            return None
        identifier = _identifier(item.get("product_id", item.get("productId")))
        quantity = item.get("quantity")
        if identifier is None or identifier in result or type(quantity) is not int or not 1 <= quantity <= 99:
            return None
        result[identifier] = quantity
    return result


def validate_gateway_quote(value, selected_items=None, purchase_id=None):
    if not isinstance(value, dict) or not _QUOTE_FIELDS.issubset(value):
        return None
    identifier = _identifier(value.get("purchaseId"))
    fingerprint = value.get("fingerprint")
    if (identifier is None or purchase_id is not None and identifier != _identifier(purchase_id)
            or value.get("currency") != "MAD" or not isinstance(fingerprint, str)
            or re.fullmatch(r"[a-f0-9]{64}", fingerprint) is None):
        return None
    raw = value.get("items")
    if not isinstance(raw, list) or not 1 <= len(raw) <= 20:
        return None
    selected = _selected(selected_items) if selected_items is not None else None
    if selected_items is not None and selected is None:
        return None
    result, seen = [], set()
    with localcontext() as context:
        context.prec = 50
        subtotal = discount = total = Decimal("0.00")
        for item in raw:
            if not isinstance(item, dict):
                return None
            product_id = _identifier(item.get("productId"))
            quantity, name = item.get("quantity"), item.get("productName")
            amounts = {key: _amount(item.get(key)) for key in (
                "catalogUnitPrice", "unitPrice", "lineDiscount", "lineTotal")}
            if (product_id is None or product_id in seen or not _name(name)
                    or type(quantity) is not int or not 1 <= quantity <= 99
                    or any(amount is None for amount in amounts.values())
                    or selected is not None and selected.get(product_id) != quantity):
                return None
            catalog, unit = amounts["catalogUnitPrice"], amounts["unitPrice"]
            line_discount, line_total = amounts["lineDiscount"], amounts["lineTotal"]
            if (unit > catalog or catalog - unit > catalog * Decimal("0.15")
                    or line_discount != (catalog - unit) * quantity or line_total != unit * quantity):
                return None
            subtotal += catalog * quantity
            discount += line_discount
            total += line_total
            result.append({"productId": product_id, "productName": name, "quantity": quantity,
                           **{key: _money(amount) for key, amount in amounts.items()}})
            seen.add(product_id)
        if selected is not None and seen != set(selected):
            return None
        supplied = {key: _amount(value.get(key)) for key in ("subtotal", "discount", "total", "additionalCharges")}
        if (any(amount is None for amount in supplied.values())
                or supplied["additionalCharges"] != 0 or supplied["subtotal"] != subtotal
                or supplied["discount"] != discount or supplied["total"] != total
                or total != subtotal - discount or total > _MAX_AMOUNT):
            return None
    return {"purchaseId": identifier, "fingerprint": fingerprint, "currency": "MAD", "items": result,
            **{key: _money(amount) for key, amount in supplied.items()}}


def render_basket_summary(quote, *, request_approval=True, maximum_bytes=950):
    """Render WhatsApp's Darija recap without changing authoritative catalog names."""
    valid = validate_gateway_quote(quote)
    if valid is None or type(maximum_bytes) is not int or not 400 <= maximum_bytes <= 4000:
        return None
    lines = [f"• {item['productName']}\n  الكمية: {item['quantity']} — الثمن للوحدة: "
             f"{item['unitPrice'].rstrip('0').rstrip('.')} درهم" for item in valid["items"]]
    ending = [f"المجموع: {valid['total'].rstrip('0').rstrip('.')} درهم"]
    if Decimal(valid["discount"]) > 0:
        ending.insert(0, f"التخفيض: {valid['discount'].rstrip('0').rstrip('.')} درهم")
    if request_approval:
        ending.append("واش كتأكد هاد الطلبية؟")
    rendered = "\n\n".join(["هادي الطلبية ديالك:", *lines, *ending])
    if len(rendered.encode("utf-8")) <= maximum_bytes and sanitize_customer_message(rendered) == rendered:
        return rendered
    return None
