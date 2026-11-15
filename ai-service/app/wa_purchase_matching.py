"""Pure WhatsApp purchase epoch matching, duplicate guards, and approved-price preservation."""
from __future__ import annotations

from decimal import Decimal
from typing import Any, Optional

from app.conversation_intent import intent as conversation_intent
from app.trusted_basket import money_text


def _is_valid_epoch(value: Any) -> bool:
    if type(value) is not int:
        return False
    return value >= 0


def _all_none(values: list[Any]) -> bool:
    return all(value is None for value in values)


def has_conflicting_fragment_epochs(req: Any) -> bool:
    fragments = getattr(req, "message_fragments", None)
    if not fragments:
        return False
    epochs = [getattr(fragment, "ai_epoch", None) for fragment in fragments]
    if _all_none(epochs):
        return False
    if len(set(epochs)) > 1:
        return True
    return not all(_is_valid_epoch(value) for value in epochs)


def _fragment_text(fragment: Any) -> str:
    content = getattr(fragment, "content", None)
    return content if isinstance(content, str) else ""


def request_message_text(req: Any) -> str:
    fragments = getattr(req, "message_fragments", None)
    if fragments:
        return " ".join(_fragment_text(fragment) for fragment in fragments)
    message = getattr(req, "message", None)
    return str(message) if message is not None else ""


def has_fresh_active_basket(state: dict[str, Any], consumed_id: Optional[str]) -> bool:
    if state.get("status") != "ACTIVE":
        return False
    if not state.get("items"):
        return False
    return state.get("purchase_id") != consumed_id


def _has_text(value: Any) -> bool:
    return isinstance(value, str) and bool(value.strip())


def _has_non_phone_delivery_fields(delivery: dict[str, Any]) -> bool:
    return all(_has_text(delivery.get(field)) for field in ("delivery_name", "city", "address"))


def resolve_delivery_phone_if_ready(delivery: dict[str, Any], user_id: str, resolve_fn: Any) -> Optional[str]:
    explicit = delivery.get("delivery_phone")
    if _has_text(explicit):
        return resolve_fn(explicit, user_id, "WHATSAPP")
    if _has_non_phone_delivery_fields(delivery):
        return resolve_fn(None, user_id, "WHATSAPP")
    return explicit


def _first_present_value(item: dict[str, Any], keys: tuple[str, ...]) -> Any:
    return next((item[k] for k in keys if item.get(k) is not None), None)


def _optional_money_text(value: Any) -> Optional[str]:
    return money_text(value, candidate=True) if value is not None else None


def _normalized_str(value: Any) -> str:
    return str(value).strip() if value is not None else ""


def _item_signature(
    item: dict[str, Any],
    normalize_fn: Any,
    *,
    price_keys: tuple[str, ...],
    default_qty: Any = None,
) -> tuple[str, str, Any, Optional[str]]:
    pid = _normalized_str(_first_present_value(item, ("product_id", "productId", "id"))).lower()
    pname = normalize_fn(_normalized_str(_first_present_value(item, ("product_name", "productName", "name"))))
    price = _first_present_value(item, price_keys)
    return pid, pname, item.get("quantity", default_qty), _optional_money_text(price)


def _prices_compatible(proposed_price: Optional[str], consumed_price: Optional[str]) -> bool:
    if proposed_price is None or consumed_price is None:
        return True
    return proposed_price == consumed_price


def _identities_match(r_pid: str, r_pname: str, c_pid: str, c_pname: str) -> bool:
    if r_pid:
        return r_pid == c_pid
    return bool(r_pname) and r_pname == c_pname


def _single_item_matches_consumed(
    proposed: tuple[str, str, Any, Optional[str]],
    consumed: tuple[str, str, Any, Optional[str]],
) -> bool:
    r_pid, r_pname, r_qty, r_price = proposed
    c_pid, c_pname, c_qty, c_price = consumed
    if r_qty != c_qty:
        return False
    if not _prices_compatible(r_price, c_price):
        return False
    return _identities_match(r_pid, r_pname, c_pid, c_pname)


def _find_unused_match(
    sig: tuple[str, str, Any, Optional[str]],
    consumed_sigs: list[tuple[str, str, Any, Optional[str]]],
    used: set[int],
) -> Optional[int]:
    return next(
        (idx for idx, candidate in enumerate(consumed_sigs) if idx not in used and _single_item_matches_consumed(sig, candidate)),
        None,
    )


def matches_consumed_items(
    raw_items: list[dict[str, Any]],
    consumed_items: list[dict[str, Any]],
    normalize_fn: Any,
) -> bool:
    if len(raw_items) != len(consumed_items):
        return False
    consumed_sigs = [_item_signature(item, normalize_fn, price_keys=("unitPrice", "agreedUnitPrice")) for item in consumed_items]
    used: set[int] = set()
    for raw in raw_items:
        sig = _item_signature(raw, normalize_fn, price_keys=("agreed_unit_price", "agreedUnitPrice"), default_qty=1)
        idx = _find_unused_match(sig, consumed_sigs, used)
        if idx is None:
            return False
        used.add(idx)
    return True


def _strictly_discounted(state_price: Optional[str], catalog_price: Optional[str]) -> bool:
    if state_price is None or catalog_price is None:
        return False
    return Decimal(state_price) < Decimal(catalog_price)


def _discounted_state_price(item: dict[str, Any], prior: Optional[dict[str, Any]]) -> Optional[str]:
    if prior is None or prior.get("quantity") != item.get("quantity"):
        return None
    state_price = money_text(prior.get("agreed_unit_price"), candidate=True)
    catalog_price = money_text(item.get("catalog_price"), candidate=True)
    if item.get("agreed_unit_price") != catalog_price:
        return None
    return state_price if _strictly_discounted(state_price, catalog_price) else None


def _preserve_line_discount(item: dict[str, Any], state_by_id: dict[str, dict[str, Any]]) -> dict[str, Any]:
    restored = _discounted_state_price(item, state_by_id.get(str(item.get("product_id", "")).lower()))
    if restored is None:
        return item
    return {**item, "agreed_unit_price": restored, "agreedUnitPrice": restored}


def _is_approved_context(context: Optional[dict[str, Any]]) -> bool:
    return isinstance(context, dict) and context.get("status") == "APPROVED"


def preserve_approved_negotiated_prices(
    items: list[dict[str, Any]],
    state: dict[str, Any],
    context: Optional[dict[str, Any]],
    current_text: str,
) -> list[dict[str, Any]]:
    if not _is_approved_context(context):
        return items
    state_items = state.get("items") or []
    if len(state_items) != len(items):
        return items
    if conversation_intent(current_text) in {"amendment", "new"}:
        return items
    state_by_id = {str(it["product_id"]).lower(): it for it in state_items if it.get("product_id")}
    return [_preserve_line_discount(item, state_by_id) for item in items]
