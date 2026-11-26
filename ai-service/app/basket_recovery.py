"""Bounded candidate edits and factual shortage messages, never order authority."""
from __future__ import annotations

import copy
from dataclasses import dataclass
import json
from typing import Any, Optional
import unicodedata
import uuid

from app.channel_capabilities import order_reply_language
from app.customer_messages import sanitize_customer_message
from app.trusted_basket import money_text, validate_gateway_quote

_DELIVERY_LIMITS = {"delivery_name": 150, "delivery_phone": 30, "city": 100, "address": 1000}
_SHORTAGE_LABELS = {"fr": ("demandé", "disponible"), "ar": ("المطلوب", "المتوفر"), "en": ("requested", "available")}
_SHORTAGE_ENDINGS = {
    "fr": "Souhaitez-vous réduire la quantité, retirer ce produit ou choisir un remplacement ? Le stock sera revérifié.",
    "ar": "بغيتي تنقص الكمية، تحيد هاد المنتج ولا تختار بديل؟ غادي نعاود نتحقق من المخزون.",
    "en": "Would you like to reduce the quantity, remove this item or choose a replacement? Stock will be checked again.",
}
_SHORTAGE_PREFIXES = {"fr": "Stock insuffisant.", "ar": "المخزون ما كافيش.", "en": "Insufficient stock."}
_SHORTAGE_RETAINED = {
    "fr": " Le panier non confirmé est conservé.",
    "ar": " السلة ما تأكداتش وباقية محفوظة.",
    "en": " Your unconfirmed basket is retained.",
}
_CLARIFICATION_REPLIES = {
    "fr": "Quel produit souhaitez-vous modifier{target} ? Précisez la quantité, le retrait ou le remplacement ; les autres lignes restent inchangées.",
    "ar": "شنو هو المنتج اللي بغيتي تبدل{target}؟ وضح الكمية أو الحذف أو البديل، والباقي يبقى كيف ما هو.",
    "en": "Which product would you like to change{target}? Specify its quantity, removal or replacement; the other items remain unchanged.",
}
_BASKET_CONTEXT_GUIDANCE = (
    "\nThese are selected, seller-verified candidate lines from this purchase, not an order or approval. "
    "Keep every unaffected line and delivery field. A short quantity correction refers to the current shortage discussion, "
    "not historical orders or search neighbors. When exactly one shortage exists its product is the contextual target. "
    "Use prepare_checkout on Instagram or the existing authorized WhatsApp order path with the complete corrected basket. "
    "Use update_basket for removal, substitution, cancellation or a clearly independent new basket; UNCLEAR requires a targeted question. "
    "Availability is an old snapshot and must be refreshed; never auto-reduce quantities. "
    "Any agreed_unit_price is an untrusted candidate, not the current catalogue price. "
    "A search result or historical confirmed order never adds a selected line. "
    "Rejected recommendations remain excluded unless this customer explicitly selects them again. "
    "Use the structured selection tool for explicit new lines or quantity changes before checkout; do not reconstruct from historical orders. "
    "A cached commercial quote is a pricing snapshot, never proof of customer approval. "
    "The Gateway alone computes prices, stock and order authorization.\n</current_unconfirmed_basket>\n"
)


@dataclass(frozen=True)
class BasketReplyContext:
    preserved: bool = False
    current_text: str = ""
    history: Any = None
    custom_prompt: Any = None
    reply_language: Any = None
    channel: Any = None


def _identifier(value):
    if not isinstance(value, str):
        return None
    try:
        return str(uuid.UUID(value))
    except (ValueError, TypeError, AttributeError):
        return None


def _text(value, maximum):
    if not isinstance(value, str) or not value.strip():
        return False
    return len(value.encode("utf-16-le", errors="surrogatepass")) // 2 <= maximum


def _valid_quantity(value: Any) -> bool:
    return type(value) is int and 1 <= value <= 99


def _valid_delivery_value(value: dict, key: str, maximum: int) -> bool:
    if value.get(key) is None:
        return True
    return _text(value[key], maximum)


def _delivery(value):
    if not isinstance(value, dict):
        return None
    result = {}
    for key, maximum in _DELIVERY_LIMITS.items():
        if not _valid_delivery_value(value, key, maximum):
            return None
        if value.get(key) is not None:
            result[key] = value[key]
    return result


def _normalize_alias_token(item: Any, identifier: bool) -> Optional[str]:
    if identifier:
        return _identifier(item)
    return item.strip() if isinstance(item, str) else None


def _collect_alias_tokens(values: list, identifier: bool) -> Optional[list[str]]:
    tokens: list[str] = []
    for item in values:
        token = _normalize_alias_token(item, identifier)
        if not token:
            return None
        tokens.append(token)
    return tokens


def _alias(value, names, *, identifier=False):
    values = [value[name] for name in names if name in value and value[name] is not None]
    if not values:
        return None, True
    normalized = _collect_alias_tokens(values, identifier)
    if normalized is None or len(set(normalized)) != 1:
        return None, False
    return normalized[0], True


def _validate_existing_match(existing: dict, identifier: Optional[str], name: Optional[str]) -> bool:
    if identifier is not None and identifier != existing["product_id"]:
        return False
    if name is not None and name.casefold() != existing["product_name"].strip().casefold():
        return False
    return True


def _build_base_candidate(identifier: Optional[str], name: Optional[str], existing: Optional[dict]) -> Optional[dict]:
    if existing is not None:
        return copy.deepcopy(existing) if _validate_existing_match(existing, identifier, name) else None
    result = {}
    if identifier is not None:
        result["product_id"] = identifier
    if name is not None:
        result["product_name"] = name
    return result or None


def _apply_candidate_price(item: dict, result: dict) -> Optional[dict]:
    prices = [money_text(item[key], candidate=True) for key in ("agreed_unit_price", "agreedUnitPrice") if item.get(key) is not None]
    if None in prices or len(set(prices)) > 1:
        return None
    if prices:
        result["agreed_unit_price"] = prices[0]
    return result


def _candidate_identity(item: dict, existing: Optional[dict]) -> Optional[dict]:
    identifier, valid_id = _alias(item, ("product_id", "productId", "id"), identifier=True)
    name, valid_name = _alias(item, ("product_name", "productName", "name"))
    if not valid_id or not valid_name:
        return None
    if name is not None and not _text(name, 255):
        return None
    return _build_base_candidate(identifier, name, existing)


def _candidate(item, *, existing=None):
    if not isinstance(item, dict):
        return None
    result = _candidate_identity(item, existing)
    if result is None:
        return None
    quantity = item.get("quantity", result.get("quantity", 1))
    if not _valid_quantity(quantity):
        return None
    result["quantity"] = quantity
    return _apply_candidate_price(item, result)


def _validated_state_item(value: Any, seen: set) -> Optional[dict]:
    if not isinstance(value, dict) or "quantity" not in value:
        return None
    item = _candidate(value)
    if not item or not {"product_id", "product_name"}.issubset(item):
        return None
    return None if item["product_id"] in seen else item


def _state_items(state):
    if not isinstance(state, dict) or state.get("status") != "ACTIVE":
        return None
    raw = state.get("items")
    if not isinstance(raw, list) or not 1 <= len(raw) <= 20:
        return None
    items, seen = [], set()
    for value in raw:
        item = _validated_state_item(value, seen)
        if item is None:
            return None
        items.append(item)
        seen.add(item["product_id"])
    return items


def _valid_shortage_counts(requested: Any, available: Any) -> bool:
    if not _valid_quantity(requested):
        return False
    return type(available) is int and 0 <= available < requested


def _shortage_matches_selected(identifier: str, requested: int, selected: dict, enforce_selected: bool) -> bool:
    if not enforce_selected:
        return True
    if identifier not in selected:
        return False
    return requested == selected[identifier]["quantity"]


def _shortage_row_name(value: dict, identifier: str, selected: dict) -> Optional[str]:
    name = selected[identifier]["product_name"] if identifier in selected else value.get("product_name")
    return name if _text(name, 255) else None


def _parse_shortage_row(value: Any, selected: dict, seen: set, enforce_selected: bool) -> Optional[dict]:
    if not isinstance(value, dict):
        return None
    identifier = _identifier(value.get("product_id"))
    if identifier is None or identifier in seen:
        return None
    requested, available = value.get("requested_quantity"), value.get("available_quantity")
    name = _shortage_row_name(value, identifier, selected)
    if name is None or not _valid_shortage_counts(requested, available):
        return None
    if not _shortage_matches_selected(identifier, requested, selected, enforce_selected):
        return None
    return {"product_id": identifier, "product_name": name, "requested_quantity": requested, "available_quantity": available}


def _shortage_rows(values, items=None):
    if not isinstance(values, list) or len(values) > 20:
        return []
    selected = {item["product_id"]: item for item in items or []}
    result, seen = [], set()
    for value in values:
        row = _parse_shortage_row(value, selected, seen, items is not None)
        if row is None:
            return []
        result.append(row)
        seen.add(row["product_id"])
    return result


def _valid_rejected_ids(state: dict) -> Optional[list]:
    rejected = state.get("rejected_product_ids", [])
    if not isinstance(rejected, list) or len(rejected) > 20:
        return None
    return list(rejected) if all(_identifier(identifier) == identifier for identifier in rejected) else None


def _build_basket_facts(state: dict, items: list, delivery: dict) -> dict:
    facts = {
        "revision": state.get("revision"),
        "items": items,
        "delivery": delivery,
        "shortages": _shortage_rows(state.get("shortages", []), items),
    }
    if _identifier(state.get("purchase_id")) is not None:
        facts["purchase_id"] = state["purchase_id"]
        facts["commercial_revision"] = state.get("commercial_revision")
    rejected = _valid_rejected_ids(state)
    if rejected is not None:
        facts["rejected_product_ids"] = rejected
    quote = validate_gateway_quote(state.get("quote"), items, state.get("purchase_id"))
    if quote is not None:
        facts["commercial_quote"] = quote
    return facts


def basket_context(state):
    items = _state_items(state)
    delivery = _delivery(state.get("delivery")) if isinstance(state, dict) else None
    if items is None or delivery is None:
        return ""
    facts = _build_basket_facts(state, items, delivery)
    serialized = json.dumps(facts, ensure_ascii=False).replace("<", "\\u003c").replace(">", "\\u003e")
    return "\n<current_unconfirmed_basket>\n" + serialized + _BASKET_CONTEXT_GUIDANCE


_CANDIDATE_KEYS = frozenset({"product_id", "productId", "id", "product_name", "productName", "name", "quantity"})


def _extract_supplied_items(arguments: dict) -> Optional[list]:
    if "items" not in arguments:
        return [arguments] if _CANDIDATE_KEYS.intersection(arguments) else []
    supplied = arguments.get("items")
    if not isinstance(supplied, list) or not supplied:
        return None
    return supplied if len(supplied) <= 20 else None


def _match_row_by_name(rows: list, name: str) -> tuple[Optional[str], bool]:
    matches = [item for item in rows if item["product_name"].strip().casefold() == name.casefold()]
    if len(matches) > 1:
        return None, False
    return (matches[0]["product_id"] if matches else None), True


def _shortage_fallback_id(value: dict, shortages: list) -> tuple[Optional[str], bool]:
    if "quantity" not in value or len(shortages) != 1:
        return None, False
    return shortages[0]["product_id"], True


def _resolve_merge_identifier(value: dict, rows: list, shortages: list) -> tuple[Optional[str], bool]:
    identifier, valid_id = _alias(value, ("product_id", "productId", "id"), identifier=True)
    name, valid_name = _alias(value, ("product_name", "productName", "name"))
    if not valid_id or not valid_name:
        return None, False
    if identifier is not None:
        return identifier, True
    if name is not None:
        return _match_row_by_name(rows, name)
    return _shortage_fallback_id(value, shortages)


def _store_merged_candidate(
    candidate: dict,
    identifier: Optional[str],
    merge_ctx: tuple[dict, list, set, dict],
) -> bool:
    existing, additions, seen, state = merge_ctx
    key = candidate.get("product_id") or "name:" + candidate["product_name"].casefold()
    if key in seen:
        return False
    seen.add(key)
    if identifier in existing:
        existing[identifier] = candidate
        return True
    if identifier in state.get("rejected_product_ids", []):
        return False
    additions.append(candidate)
    return True


def _apply_merge_candidate(
    value: Any,
    merge_ctx: tuple[list, list, dict, list, set, dict],
) -> bool:
    rows, shortages, existing, additions, seen, state = merge_ctx
    if not isinstance(value, dict):
        return False
    identifier, ok = _resolve_merge_identifier(value, rows, shortages)
    if not ok:
        return False
    candidate = _candidate(value, existing=existing.get(identifier))
    if candidate is None:
        return False
    return _store_merged_candidate(candidate, identifier, (existing, additions, seen, state))


def _merge_supplied_lines(supplied: list, state: dict, rows: list, delivery: dict) -> Optional[dict]:
    existing = {item["product_id"]: item for item in rows}
    additions, seen = [], set()
    shortages = _shortage_rows(state.get("shortages", []), rows)
    merge_ctx = (rows, shortages, existing, additions, seen, state)
    for value in supplied:
        if not _apply_merge_candidate(value, merge_ctx):
            return None
    if len(existing) + len(additions) > 20:
        return None
    return {**delivery, "items": [*existing.values(), *additions]}


def merge_basket_candidate(arguments, state):
    if not isinstance(arguments, dict):
        return None
    if not isinstance(state, dict) or state.get("status") != "ACTIVE":
        return copy.deepcopy(arguments)
    rows = _state_items(state)
    delivery = _delivery(state.get("delivery"))
    supplied = _extract_supplied_items(arguments)
    if any(part is None for part in (rows, delivery, supplied)):
        return None
    merged = _merge_supplied_lines(supplied, state, rows, delivery)
    if merged is None:
        return None
    result = {**delivery, **copy.deepcopy(arguments)}
    result["items"] = merged["items"]
    return result


def _resolve_edit_target(arguments: dict, items: list, shortages: list) -> Optional[dict]:
    supplied_identifier = arguments.get("target_product_id")
    identifier = _identifier(supplied_identifier) if supplied_identifier is not None else None
    if supplied_identifier is not None and identifier is None:
        return None
    if identifier is None and len(shortages) == 1:
        identifier = shortages[0]["product_id"]
    return next((item for item in items if item["product_id"] == identifier), None)


def _valid_replacement_payload(replacement: Any, items: list, quantity: Any) -> Optional[tuple[str, str]]:
    if not isinstance(replacement, dict):
        return None
    replacement_id = _identifier(replacement.get("id"))
    if replacement_id is None or replacement_id in {item["product_id"] for item in items}:
        return None
    name = replacement.get("name")
    if not _valid_quantity(quantity) or not _text(name, 255):
        return None
    return replacement_id, name


def _apply_replace_item(arguments: dict, items: list, target: dict, replacement: Any) -> bool:
    validated = _valid_replacement_payload(replacement, items, arguments.get("quantity", target["quantity"]))
    if validated is None:
        return False
    replacement_id, name = validated
    quantity = arguments.get("quantity", target["quantity"])
    target.clear()
    target.update(product_id=replacement_id, product_name=name, quantity=quantity)
    return True


def _apply_quantity_edit(arguments: dict, items: list, target: dict) -> Optional[list]:
    quantity = arguments.get("quantity")
    if not _valid_quantity(quantity):
        return None
    target["quantity"] = quantity
    return items


def _remove_item_edit(_arguments: dict, items: list, edit_ctx: tuple[dict, Any]) -> Optional[list]:
    target, _replacement = edit_ctx
    return [item for item in items if item["product_id"] != target["product_id"]]


def _replace_item_edit(arguments: dict, items: list, edit_ctx: tuple[dict, Any]) -> Optional[list]:
    target, replacement = edit_ctx
    return items if _apply_replace_item(arguments, items, target, replacement) else None


def _quantity_item_edit(arguments: dict, items: list, edit_ctx: tuple[dict, Any]) -> Optional[list]:
    target, _replacement = edit_ctx
    return _apply_quantity_edit(arguments, items, target)


_EDIT_HANDLERS = {
    "SET_QUANTITY": _quantity_item_edit,
    "REMOVE_ITEM": _remove_item_edit,
    "REPLACE_ITEM": _replace_item_edit,
}


def _apply_item_edit_action(action: str, arguments: dict, items: list, edit_ctx: tuple[dict, Any]) -> Optional[list]:
    handler = _EDIT_HANDLERS.get(action)
    return handler(arguments, items, edit_ctx) if handler is not None else None


def _valid_edit_request(state: Any, arguments: Any) -> Optional[tuple[list, str]]:
    items = _state_items(state)
    if items is None or not isinstance(arguments, dict):
        return None
    if arguments.get("ambiguous") is not False:
        return None
    action = arguments.get("action")
    return (items, action) if isinstance(action, str) else None


def edited_basket(state, arguments, replacement=None):
    validated = _valid_edit_request(state, arguments)
    if validated is None:
        return None, "UNCLEAR"
    items, action = validated
    if action in {"CANCEL", "NEW_PURCHASE"}:
        return [], action
    target = _resolve_edit_target(arguments, items, _shortage_rows(state.get("shortages", []), items))
    if target is None:
        return None, "UNCLEAR"
    updated = _apply_item_edit_action(action, arguments, items, (target, replacement))
    if updated is None:
        return None, "UNCLEAR"
    return updated, "UPDATED" if updated else "CANCEL"


def _build_shortage_record(product: dict, item: dict, channel: Optional[str]) -> Optional[dict]:
    available = product.get("stock")
    if type(available) is not int or not 0 <= available < item["quantity"]:
        return None
    name = product.get("name") if channel == "WHATSAPP" else item["product_name"]
    return {"product_id": item["product_id"], "product_name": name, "requested_quantity": item["quantity"], "available_quantity": available}


def _shortage_entry_for_product(product: Any, requested: dict, seen: set, channel: Optional[str]) -> tuple[Optional[dict], bool]:
    if not isinstance(product, dict):
        return None, False
    identifier = _identifier(product.get("id"))
    if identifier is None or identifier in seen:
        return None, False
    seen.add(identifier)
    if identifier not in requested:
        return None, True
    return _build_shortage_record(product, requested[identifier], channel), True


def current_shortages(items, products, *, channel=None):
    selected = _state_items({"status": "ACTIVE", "items": items})
    if selected is None or not isinstance(products, list):
        return []
    requested = {item["product_id"]: item for item in selected}
    shortages, seen = [], set()
    for product in products:
        entry, ok = _shortage_entry_for_product(product, requested, seen, channel)
        if not ok:
            return []
        if entry is not None:
            shortages.append(entry)
    return shortages


def _display_name(value):
    if any(unicodedata.category(character) in {"Cc", "Cf"} for character in value):
        return ""
    return value if sanitize_customer_message(value) == value else ""


def _coerce_reply_context(context: Optional[BasketReplyContext], kwargs: dict) -> BasketReplyContext:
    if context is not None and not kwargs:
        return context
    return BasketReplyContext(**kwargs)


def basket_clarification(state, context: Optional[BasketReplyContext] = None, **kwargs):
    ctx = _coerce_reply_context(context, kwargs)
    language = order_reply_language(ctx.current_text, ctx.history, ctx.custom_prompt, ctx.reply_language)
    shortages = _shortage_rows(state.get("shortages", [])) if isinstance(state, dict) else []
    target = " / ".join(name for item in shortages[:3] if (name := _display_name(item["product_name"])))
    suffix = ((": " if language == "en" else " : ") + target) if target else ""
    reply = _CLARIFICATION_REPLIES[language].format(target=suffix)
    return reply if len(reply.encode("utf-8")) <= 950 else _CLARIFICATION_REPLIES[language].format(target="")


def _shortage_line_item(item: dict, formatter: Any) -> Optional[str]:
    name = _display_name(item["product_name"])
    return formatter(name, item) if name else None


def _whatsapp_shortage_reply(shortages: Any, preserved: bool) -> str:
    prefix = "الكمية اللي بغيتي ما متوفراش كاملة." + (" السلة ديالك باقية محفوظة." if preserved else "")
    ending = "بغيتي تنقص الكمية، تحيد هاد المنتج ولا تختار بديل؟ غادي نعاود نتأكد شحال باقي متوفر."
    formatter = lambda name, item: f"• {name}: المطلوب {item['requested_quantity']}، المتوفر {item['available_quantity']}"
    lines = [line for item in _shortage_rows(shortages)[:3] if (line := _shortage_line_item(item, formatter))]
    reply = "\n".join([prefix, *lines, ending])
    return reply if len(reply.encode("utf-8")) <= 4000 else "\n".join([prefix, ending])


def _localized_shortage_lines(shortages: Any, language: str) -> list[str]:
    requested, available = _SHORTAGE_LABELS[language]
    formatter = lambda name, item: f"• {name}: {requested} {item['requested_quantity']}, {available} {item['available_quantity']}"
    return [line for item in _shortage_rows(shortages)[:3] if (line := _shortage_line_item(item, formatter))]


def _append_bounded_shortage_lines(reply: str, lines: list[str], ending: str) -> str:
    for line in lines:
        if len("\n".join([reply, line, ending]).encode("utf-8")) <= 950:
            reply += "\n" + line
    return reply + "\n" + ending


def shortage_reply(shortages, context: Optional[BasketReplyContext] = None, **kwargs):
    ctx = _coerce_reply_context(context, kwargs)
    if ctx.channel == "WHATSAPP":
        return _whatsapp_shortage_reply(shortages, ctx.preserved)
    language = order_reply_language(ctx.current_text, ctx.history, ctx.custom_prompt, ctx.reply_language)
    reply = _SHORTAGE_PREFIXES[language] + (_SHORTAGE_RETAINED[language] if ctx.preserved else "")
    return _append_bounded_shortage_lines(reply, _localized_shortage_lines(shortages, language), _SHORTAGE_ENDINGS[language])
