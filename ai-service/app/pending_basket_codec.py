"""Pure JSON codec, schema validators, and payload shapes for pending baskets."""
from __future__ import annotations

from dataclasses import dataclass
from decimal import Decimal
import hashlib
import json
import math
import re
from typing import Any, Optional
import uuid

from app.trusted_basket import money_text, validate_gateway_quote

PENDING_BASKET_TTL_SECONDS = 1800
_STATUSES = {"EMPTY", "ACTIVE", "PREPARED", "CANCELLED", "COMPLETED", "UNKNOWN"}
_SAVE_STATUSES = {"ACTIVE", "PREPARED", "UNKNOWN"}
_CLOSE_STATUSES = {"EMPTY", "CANCELLED", "COMPLETED", "UNKNOWN"}
_DELIVERY_LIMITS = {"delivery_name": 150, "delivery_phone": 30, "city": 100, "address": 1000}
_LEGACY_FIELDS = {
    "schema", "owner", "revision", "status", "updated_at", "source_timestamp",
    "source_digests", "items", "delivery", "shortages", "reason",
}
_FIELDS = _LEGACY_FIELDS | {"purchase_id", "commercial_revision", "rejected_product_ids", "quote"}
_UNSET = object()


@dataclass(frozen=True)
class BasketSaveState:
    items: Any
    delivery: Any
    shortages: Any = None
    reason: Any = None
    status: str = "ACTIVE"
    quote: Any = _UNSET
    rejected_product_ids: Any = _UNSET


@dataclass(frozen=True)
class BasketSelectionUpdate:
    items: Any
    delivery: Any = None
    rejected_product_ids: Any = None
    quote: Any = _UNSET


def _field(value, name, default=None):
    return value.get(name, default) if isinstance(value, dict) else getattr(value, name, default)


def _uuid(value):
    try:
        return str(uuid.UUID(str(value)))
    except (ValueError, TypeError, AttributeError):
        return None


def _number(value):
    try:
        return type(value) in {int, float} and math.isfinite(value)
    except OverflowError:
        return False


def _text(value, maximum):
    if not isinstance(value, str) or not value.strip():
        return False
    return len(value.encode("utf-16-le", errors="surrogatepass")) // 2 <= maximum


def _valid_int_range(value: Any, low: int, high: int) -> bool:
    return type(value) is int and low <= value <= high


def _attach_candidate_price(item: dict, value: dict) -> Optional[dict]:
    candidate_price = value.get("agreed_unit_price", value.get("agreedUnitPrice"))
    if candidate_price is None:
        return item
    amount = money_text(candidate_price, candidate=True)
    if amount is None:
        return None
    item["agreed_unit_price"] = amount
    return item


def _parse_item_identity(value: dict, identifiers: set) -> Optional[tuple[str, str, int]]:
    identifier = _uuid(value.get("product_id") or value.get("productId"))
    if identifier is None or identifier in identifiers:
        return None
    name = value.get("product_name") or value.get("productName")
    quantity = value.get("quantity")
    if not _text(name, 255) or not _valid_int_range(quantity, 1, 99):
        return None
    return identifier, name, quantity


def _parse_single_item(value: Any, identifiers: set) -> Optional[dict]:
    if not isinstance(value, dict):
        return None
    core = _parse_item_identity(value, identifiers)
    if core is None:
        return None
    identifier, name, quantity = core
    return _attach_candidate_price({"product_id": identifier, "product_name": name, "quantity": quantity}, value)


def _items(values):
    if not isinstance(values, list) or len(values) > 20:
        return None
    result, identifiers = [], set()
    for value in values:
        item = _parse_single_item(value, identifiers)
        if item is None:
            return None
        identifiers.add(item["product_id"])
        result.append(item)
    return result


def _delivery(values):
    if not isinstance(values, dict):
        return None
    result = {}
    for name, maximum in _DELIVERY_LIMITS.items():
        value = values.get(name)
        if value is None:
            continue
        if not _text(value, maximum):
            return None
        result[name] = value
    return result


def _valid_shortage_quantities(available: Any, requested: Any, expected_qty: int) -> bool:
    if not _valid_int_range(available, 0, 2147483647):
        return False
    return type(requested) is int and requested == expected_qty


def _parse_single_shortage(value: Any, selected: dict, identifiers: set) -> Optional[dict]:
    if not isinstance(value, dict):
        return None
    identifier = _uuid(value.get("product_id"))
    if identifier not in selected or identifier in identifiers:
        return None
    available, requested = value.get("available_quantity"), value.get("requested_quantity")
    item = selected[identifier]
    if not _valid_shortage_quantities(available, requested, item["quantity"]):
        return None
    return {"product_id": identifier, "product_name": item["product_name"], "requested_quantity": requested, "available_quantity": available}


def _shortages(values, items):
    if not isinstance(values, list) or len(values) > 20:
        return None
    selected = {item["product_id"]: item for item in items}
    result, identifiers = [], set()
    for value in values:
        row = _parse_single_shortage(value, selected, identifiers)
        if row is None:
            return None
        identifiers.add(row["product_id"])
        result.append(row)
    return result


def _reason(value):
    if value is None:
        return True
    return isinstance(value, str) and re.fullmatch(r"[A-Z][A-Z0-9_]{0,79}", value) is not None


def _rejected(values):
    if not isinstance(values, list) or len(values) > 20:
        return None
    identifiers = [_uuid(value) for value in values]
    if any(identifier is None for identifier in identifiers):
        return None
    if len(set(identifiers)) != len(identifiers):
        return None
    return sorted(identifiers)


def _commercial_items(items):
    return sorted(
        (item["product_id"], item["quantity"], format(Decimal(str(item["agreed_unit_price"])).normalize(), "f") if "agreed_unit_price" in item else None)
        for item in items
    )


def _commercial_quote(quote):
    if quote is None:
        return None
    return (
        quote["currency"], quote["subtotal"], quote["discount"], quote["total"], quote["additionalCharges"],
        sorted((item["productId"], item["quantity"], item["catalogUnitPrice"], item["unitPrice"]) for item in quote["items"]),
    )


def _extend_legacy(state):
    if state["schema"] == 2:
        return state
    return dict(state, schema=2, purchase_id=str(uuid.uuid4()), commercial_revision=1 if state["items"] else 0, rejected_product_ids=[], quote=None)


def _encode(state):
    return json.dumps(state, ensure_ascii=False, sort_keys=True, separators=(",", ":"), allow_nan=False)


def _unique_object(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError("Duplicate basket key")
        result[key] = value
    return result


def _parse_json_dict(raw: str) -> Optional[dict]:
    try:
        if len(raw.encode()) > 65536:
            return None
        value = json.loads(raw, object_pairs_hook=_unique_object)
    except (ValueError, TypeError, UnicodeError):
        return None
    return value if isinstance(value, dict) else None


def _decode_identity(value: dict, owner: dict) -> bool:
    schema = value.get("schema")
    if type(schema) is not int or schema not in {1, 2}:
        return False
    expected_fields = _LEGACY_FIELDS if schema == 1 else _FIELDS
    if set(value) != expected_fields:
        return False
    return value["owner"] == owner


def _valid_envelope_status(value: dict) -> bool:
    if not _valid_int_range(value["revision"], 1, 2147483647):
        return False
    if not isinstance(value["status"], str) or value["status"] not in _STATUSES:
        return False
    return _reason(value["reason"])


def _decode_envelope_timing(value: dict, now: float, ttl: int) -> bool:
    if not _valid_envelope_status(value):
        return False
    if not _number(value["updated_at"]) or not now - ttl <= value["updated_at"] <= now + 5:
        return False
    if not _number(value["source_timestamp"]):
        return False
    return 0 <= value["source_timestamp"] <= value["updated_at"] + 5


def _decode_sources(digests: Any) -> bool:
    if not isinstance(digests, list) or not 1 <= len(digests) <= 200:
        return False
    if any(not isinstance(d, str) or re.fullmatch(r"[a-f0-9]{64}", d) is None for d in digests):
        return False
    return len(set(digests)) == len(digests)


def _decode_items(value: dict) -> Optional[list]:
    items = _items(value["items"])
    if items is None:
        return None
    legacy_items = [
        dict(item, agreed_unit_price=money_text(item["agreed_unit_price"], candidate=True)) if "agreed_unit_price" in item else item
        for item in value["items"]
    ]
    return items if items == legacy_items else None


def _decode_delivery(value: dict) -> Optional[dict]:
    delivery = _delivery(value["delivery"])
    if delivery is None or delivery != value["delivery"]:
        return None
    return delivery


def _decode_shortages(value: dict, items: list) -> Optional[list]:
    shortages = _shortages(value["shortages"], items)
    if shortages is None or shortages != value["shortages"]:
        return None
    return shortages


def _status_shapes_valid(value: dict, items: list, delivery: dict, shortages: list) -> bool:
    status = value["status"]
    if status in {"ACTIVE", "PREPARED"} and not items:
        return False
    if status in {"EMPTY", "CANCELLED", "COMPLETED"} and any((items, delivery, shortages)):
        return False
    return True


def _valid_v2_rejected(value: dict, items: list) -> bool:
    rejected = _rejected(value["rejected_product_ids"])
    if rejected is None or rejected != value["rejected_product_ids"]:
        return False
    return not set(rejected).intersection(item["product_id"] for item in items)


def _decode_v2_identifiers(value: dict, items: list) -> bool:
    purchase_id = value["purchase_id"]
    if not isinstance(purchase_id, str) or _uuid(purchase_id) != purchase_id:
        return False
    if not _valid_int_range(value["commercial_revision"], 0, 2147483647):
        return False
    return _valid_v2_rejected(value, items)


def _decode_v2_quote_and_status(value: dict, items: list) -> bool:
    quote = value["quote"]
    if quote is not None and validate_gateway_quote(quote, items, value["purchase_id"]) != quote:
        return False
    if value["status"] in {"EMPTY", "CANCELLED", "COMPLETED"} and quote is not None:
        return False
    return not (value["status"] in {"CANCELLED", "COMPLETED"} and value["rejected_product_ids"])


def _decode_v2_fields(value: dict, items: list) -> bool:
    if not _decode_v2_identifiers(value, items):
        return False
    return _decode_v2_quote_and_status(value, items)


def _decode_envelope_header(raw: Any, owner: dict, now: float, ttl: int) -> Optional[dict]:
    if not isinstance(raw, str):
        return None
    value = _parse_json_dict(raw)
    if value is None or not _decode_identity(value, owner):
        return None
    if not _decode_envelope_timing(value, now, ttl):
        return None
    return value if _decode_sources(value["source_digests"]) else None


def _decode_envelope_body(value: dict) -> Optional[dict]:
    items, delivery = _decode_items(value), _decode_delivery(value)
    if items is None or delivery is None:
        return None
    value["items"] = items
    shortages = _decode_shortages(value, items)
    if shortages is None or not _status_shapes_valid(value, items, delivery, shortages):
        return None
    if value["schema"] == 2 and not _decode_v2_fields(value, items):
        return None
    return value


def decode_basket_payload(raw: Any, owner: dict, now: float, ttl: int) -> Optional[dict]:
    value = _decode_envelope_header(raw, owner, now, ttl)
    if value is None:
        return None
    return _decode_envelope_body(value)


def _validate_save_items_and_delivery(update: BasketSaveState) -> Optional[tuple[list, dict]]:
    if not isinstance(update.status, str) or update.status not in _SAVE_STATUSES:
        return None
    if not _reason(update.reason):
        return None
    selected = _items(update.items)
    coordinates = _delivery(update.delivery)
    if not selected or coordinates is None:
        return None
    return selected, coordinates


def _validate_save_shortages_and_rejections(update: BasketSaveState, previous: dict, selected: list) -> Optional[tuple[list, list]]:
    unavailable = _shortages([] if update.shortages is None else update.shortages, selected)
    rejected = previous["rejected_product_ids"] if update.rejected_product_ids is _UNSET else _rejected(update.rejected_product_ids)
    if unavailable is None or rejected is None:
        return None
    if set(rejected).intersection(item["product_id"] for item in selected):
        return None
    return unavailable, rejected


def validate_save_payload(update: BasketSaveState, previous: dict) -> Optional[tuple[list, dict, list, list]]:
    core = _validate_save_items_and_delivery(update)
    if core is None:
        return None
    selected, coordinates = core
    extras = _validate_save_shortages_and_rejections(update, previous, selected)
    if extras is None:
        return None
    return selected, coordinates, extras[0], extras[1]


def prepare_selection_fields(previous: dict, update: BasketSelectionUpdate) -> Optional[tuple[list, list, dict]]:
    selected = _items(update.items)
    raw_rejected = previous["rejected_product_ids"] if update.rejected_product_ids is None else update.rejected_product_ids
    rejected = _rejected(raw_rejected)
    coordinates = _delivery(previous["delivery"] if update.delivery is None else update.delivery)
    if any(part is None for part in (selected, rejected, coordinates)):
        return None
    selected_ids = {item["product_id"] for item in selected}
    return selected, [identifier for identifier in rejected if identifier not in selected_ids], coordinates


def resolve_save_quote(previous: dict, selected: list, quote: Any, items_changed: bool) -> tuple[Any, bool]:
    if quote is _UNSET:
        return (None if items_changed else previous["quote"]), True
    if quote is None:
        return None, True
    validated = validate_gateway_quote(quote, selected, previous["purchase_id"])
    return validated, validated is not None
