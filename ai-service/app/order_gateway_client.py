"""Gateway order submission, active-order context, amendment, and catalog item resolution."""
from __future__ import annotations

import base64
from dataclasses import dataclass
import json
import logging
import re
import sys
from typing import Any, Dict, List, Optional

import httpx

from app.catalog_retrieval import CatalogSearchUnavailable
from app.checkout_context import canonical_uuid, gateway_failure_outcome, order_outcome, validated_order_receipt
from app.order_gateway import (
    bind_checkout_command,
    interpret_order_response,
    order_idempotency_key,
    prepare_order_items,
    send_order_once,
)
from app.trusted_basket import money_text, validate_gateway_quote

log = logging.getLogger("app.main")

_AMEND_FIELD_MAP = {
    "order_number": "orderNumber",
    "delivery_name": "deliveryName",
    "delivery_phone": "deliveryPhone",
    "city": "shippingCity",
    "address": "shippingAddress",
}


def _collab(name: str, default: Any = None) -> Any:
    main_mod = sys.modules.get("app.main")
    if main_mod is not None and hasattr(main_mod, name):
        return getattr(main_mod, name)
    return default


def _sanitize(value: Any) -> str:
    return str(value).replace("\r", " ").replace("\n", " ")


@dataclass(frozen=True)
class GatewayOrderSubmission:
    """Typed parameter object replacing the 23-argument Gateway submission signature."""

    seller_id: str
    conversation_id: str
    user_id: str
    message_id: str
    delivery_name: str
    delivery_phone: str
    city: str
    address: str
    product_name: Optional[str] = None
    target_product_id: Optional[str] = None
    quantity: int = 1
    agreed_unit_price: Optional[float] = None
    items: Optional[List[Dict[str, Any]]] = None
    channel: str = "WHATSAPP"
    checkout_id: Optional[str] = None
    request_id: Optional[str] = None
    checkout_command: Optional[Dict[str, Any]] = None
    current_text: str = ""
    history: Any = None
    custom_prompt: str = ""
    reply_language: Optional[str] = None
    ai_epoch: Optional[int] = None
    purchase_context: Optional[Dict[str, Any]] = None


def _build_amend_payload(seller_id: str, conversation_id: str, message_id: str, args: dict[str, Any]) -> dict[str, Any]:
    payload: dict[str, Any] = {"sellerId": seller_id, "conversationId": conversation_id, "messageId": message_id}
    for source, target in _AMEND_FIELD_MAP.items():
        if source in args:
            payload[target] = args[source]
    if "desired_items" in args:
        payload["desiredItems"] = [{"productId": i.get("product_id"), "quantity": i.get("quantity")} for i in args["desired_items"]]
    return payload


async def _build_ambiguous_amend_response(seller_id: str, conversation_id: str) -> str:
    base_url = _collab("get_gateway_internal_base_url")()
    active = await _collab("http_get")(f"{base_url}/api/internal/orders/active", params={"sellerId": seller_id, "conversationId": conversation_id}, timeout=3.0)
    active.raise_for_status()
    choices = [
        {
            "orderNumber": o.get("orderNumber"),
            "items": [{"productName": i.get("productName"), "quantity": i.get("quantity")} for i in o.get("items", [])],
        }
        for o in active.json()
    ]
    return json.dumps(
        {
            "errorCode": "AMBIGUOUS_TARGET_ORDER",
            "instruction": "Ask the customer to identify the order by product summaries; orderNumber values are INTERNAL and must never appear in customer replies. Never guess or submit a new order",
            "orders": choices,
        },
        ensure_ascii=False,
    )


async def _handle_amend_response(response: httpx.Response, seller_id: str, conversation_id: str) -> str:
    data = response.json()
    if response.status_code == 200:
        return json.dumps(data, ensure_ascii=False)
    if data.get("errorCode") == "AMBIGUOUS_TARGET_ORDER":
        return await _build_ambiguous_amend_response(seller_id, conversation_id)
    return json.dumps({"error": data, "instruction": "Amendment did not succeed. Explain the error; do not create a new order."}, ensure_ascii=False)


async def amend_order_to_gateway(seller_id: str, conversation_id: str, message_id: str, args: dict[str, Any]) -> str:
    if not conversation_id or not message_id:
        raise ValueError("Stable conversation_id and message_id are required for amendment")
    payload = _build_amend_payload(seller_id, conversation_id, message_id, args)
    try:
        base_url = _collab("get_gateway_internal_base_url")()
        response = await _collab("http_post")(f"{base_url}/api/internal/orders/amend", json=payload, timeout=10.0)
        return await _handle_amend_response(response, seller_id, conversation_id)
    except (httpx.HTTPError, ValueError):
        return "تعذر تأكيد تعديل الطلب. أعد المحاولة بنفس الطلب؛ لا تسجل طلباً جديداً."


def _format_active_order_line(order: dict[str, Any]) -> Optional[str]:
    if order.get("status") != "CONFIRMED":
        return None
    ord_num = order.get("orderNumber") or "PENDING"
    items = order.get("items", [])
    items_str = ", ".join(f"{it.get('quantity', 1)}x {it.get('productName', '')}" for it in items) or "Item"
    items_str = items_str.replace("\n", " ").replace("\r", " ")
    product_names = [it.get("productName") for it in items if isinstance(it.get("productName"), str)]
    return f"{ord_num} | CONFIRMED | {items_str} | PRODUCT_NAMES={json.dumps(product_names, ensure_ascii=False)}"


def _build_active_orders_params(seller_id: str, conversation_id: Optional[str], user_id: Optional[str]) -> dict[str, str]:
    params: dict[str, str] = {"sellerId": seller_id}
    if conversation_id:
        params["conversationId"] = str(conversation_id)
    if user_id:
        params["phone"] = str(user_id)
    return params


async def get_active_orders_context(seller_id: str, conversation_id: Optional[str], user_id: Optional[str]) -> Optional[str]:
    params = _build_active_orders_params(seller_id, conversation_id, user_id)
    try:
        base_url = _collab("get_gateway_internal_base_url")()
        resp = await _collab("http_get")(f"{base_url}/api/internal/orders/active", params=params, timeout=3.0)
        if resp.status_code != 200:
            return None
        orders_list = resp.json()
        if not orders_list:
            return None
        lines = [line for line in (_format_active_order_line(order) for order in orders_list) if line is not None]
        return "\n".join(lines)
    except Exception as exc:
        log.debug("Failed to fetch active orders for context: %s", exc)
        return None


def _aggregate_order_signature(items: list[dict[str, Any]], normalize_fn: Any) -> dict[str, int]:
    aggregated: dict[str, int] = {}
    for item in items:
        ident = str(item.get("productId") or normalize_fn(item.get("productName", ""))).strip().lower()
        aggregated[ident] = aggregated.get(ident, 0) + int(item.get("quantity", 1))
    return aggregated


def items_signature_match(active_order: Dict[str, Any], incoming_items: List[Dict[str, Any]]) -> bool:
    order_items = active_order.get("items", [])
    if not order_items or not incoming_items:
        return False
    normalize_fn = _collab("normalize_arabic_item_name")
    return _aggregate_order_signature(order_items, normalize_fn) == _aggregate_order_signature(incoming_items, normalize_fn)


def _extract_item_price(item: dict[str, Any]) -> Any:
    if item.get("agreed_unit_price") is not None:
        return item.get("agreed_unit_price")
    return item.get("agreedUnitPrice")


def _extract_item_id(item: dict[str, Any]) -> Any:
    if item.get("product_id") is not None:
        return item.get("product_id")
    return item.get("productId")


def _validate_supplied_product_id(item: dict[str, Any], uuid_fn: Any) -> tuple[Optional[str], Optional[dict[str, Any]]]:
    supplied_id = _extract_item_id(item)
    if supplied_id is None or supplied_id == "":
        return None, None
    if not isinstance(supplied_id, str):
        return None, {"outcome": "INVALID_PRODUCT"}
    identifier = uuid_fn(supplied_id.strip())
    if identifier is None:
        return None, {"outcome": "INVALID_PRODUCT"}
    return identifier, None


def _validate_raw_item(item: Any, uuid_fn: Any) -> tuple[Optional[str], Optional[dict[str, Any]]]:
    if not isinstance(item, dict):
        return None, {"outcome": "INVALID_PRODUCT"}
    quantity = item.get("quantity", 1)
    if type(quantity) is not int or not 1 <= quantity <= 99:
        return None, {"outcome": "INVALID_QUANTITY"}
    price = _extract_item_price(item)
    if price is not None and money_text(price, candidate=True) is None:
        return None, {"outcome": "VALIDATION_REJECTED"}
    return _validate_supplied_product_id(item, uuid_fn)


def _validate_raw_order_items(raw_items: list[dict[str, Any]], uuid_fn: Any) -> tuple[list[Optional[str]], Optional[dict[str, Any]]]:
    canonical_ids: list[Optional[str]] = []
    for item in raw_items:
        identifier, err = _validate_raw_item(item, uuid_fn)
        if err is not None:
            return [], err
        canonical_ids.append(identifier)
    return canonical_ids, None


def _append_fresh_catalog_page(catalog: list[dict[str, Any]], seen: set[str], page: list[dict[str, Any]]) -> bool:
    fresh = [product for product in page if str(product["id"]) not in seen]
    if not fresh:
        return False
    catalog.extend(fresh)
    seen.update(str(product["id"]) for product in fresh)
    return True


async def _fetch_all_seller_catalog_pages(db: Any, seller_id: str) -> tuple[list[dict[str, Any]], Optional[dict[str, Any]]]:
    catalog: list[dict[str, Any]] = []
    seen: set[str] = set()
    offset = 0
    while True:
        page = await db.get_seller_products(seller_id=seller_id, limit=200, offset=offset, strict=True)
        if not page:
            return catalog, None
        if not _append_fresh_catalog_page(catalog, seen, page):
            return [], {"outcome": "CATALOG_UNAVAILABLE"}
        if len(page) < 200:
            return catalog, None
        offset += len(page)


async def _fetch_catalog_and_owned(
    db: Any, seller_id: str, canonical_ids: list[Optional[str]]
) -> tuple[Optional[tuple[list[dict[str, Any]], list[dict[str, Any]]]], Optional[dict[str, Any]]]:
    identifiers = list(dict.fromkeys(identifier for identifier in canonical_ids if identifier))
    owned_products = await db.get_products_by_ids(identifiers, seller_id, strict=True) if identifiers else []
    if None not in canonical_ids:
        return (owned_products, []), None
    catalog, page_error = await _fetch_all_seller_catalog_pages(db, seller_id)
    if page_error is not None:
        return None, page_error
    return (owned_products, catalog), None


async def _load_grounding_sources(
    db: Any, seller_id: str, canonical_ids: list[Optional[str]], unavailable_cls: type[BaseException]
) -> tuple[Optional[tuple[dict[str, dict[str, Any]], list[dict[str, Any]]]], Optional[dict[str, Any]]]:
    try:
        fetched, page_error = await _fetch_catalog_and_owned(db, seller_id, canonical_ids)
    except unavailable_cls:
        return None, {"outcome": "CATALOG_UNAVAILABLE"}
    if page_error is not None or fetched is None:
        return None, page_error or {"outcome": "CATALOG_UNAVAILABLE"}

    owned_products, catalog = fetched
    owned_by_id = {str(product["id"]).lower(): product for product in owned_products}
    if not catalog and not owned_products:
        log.warning("No matching catalog product for seller_id=%s", _sanitize(seller_id))
        return None, {"outcome": "PRODUCT_NOT_FOUND", "error_msg": "عذراً، المنتج المطلوب غير موجود في كتالوج هذا المتجر."}
    return (owned_by_id, catalog), None


def _matches_product_tokens(norm_raw: str, tokens_raw: set[str], norm_pname: str) -> bool:
    if norm_raw in norm_pname or norm_pname in norm_raw:
        return True
    if not tokens_raw:
        return False
    tokens_pname = set(re.findall(r"\w+", norm_pname))
    return tokens_raw.issubset(tokens_pname)


def _collect_token_matches(norm_raw: str, catalog: list[dict[str, Any]], normalize_fn: Any) -> list[dict[str, Any]]:
    tokens_raw = set(re.findall(r"\w+", norm_raw))
    return [
        prod for prod in catalog
        if _matches_product_tokens(norm_raw, tokens_raw, normalize_fn(str(prod.get("name", ""))).lower())
    ]


def _ambiguous_match_error(raw_name: str, matches: list[dict[str, Any]], *, show_preview: bool) -> dict[str, Any]:
    candidates = [p["name"] for p in matches]
    if show_preview:
        preview = ", ".join(candidates[:3])
        msg = f"عذراً، يوجد أكثر من خيار لـ '{raw_name}' ({preview}). يرجى تحديد النسخة المطلوبة بدقة."
    else:
        msg = f"عذراً، يوجد أكثر من منتج مطابق لـ '{raw_name}'. يرجى التحديد بدقة."
    return {"outcome": "AMBIGUOUS_PRODUCT", "unresolved_item": raw_name, "candidates": candidates, "error_msg": msg}


def _match_catalog_product_by_name(raw_name: str, catalog: list[dict[str, Any]], normalize_fn: Any) -> tuple[Optional[dict[str, Any]], Optional[dict[str, Any]]]:
    norm_raw = normalize_fn(raw_name).lower()
    exact_matches = [p for p in catalog if normalize_fn(str(p.get("name", ""))).lower() == norm_raw]
    if len(exact_matches) == 1:
        return exact_matches[0], None
    if len(exact_matches) > 1:
        return None, _ambiguous_match_error(raw_name, exact_matches, show_preview=False)
    token_matches = _collect_token_matches(norm_raw, catalog, normalize_fn)
    if len(token_matches) == 1:
        return token_matches[0], None
    if len(token_matches) > 1:
        return None, _ambiguous_match_error(raw_name, token_matches, show_preview=True)
    return None, None


def _lookup_matched_product(
    raw_name: str, candidate_uuid: Optional[str], sources: dict[str, Any], normalize_fn: Any
) -> tuple[Optional[dict[str, Any]], Optional[dict[str, Any]]]:
    if candidate_uuid:
        matched = sources["owned_by_id"].get(candidate_uuid)
        return (matched, None) if matched else (None, {"outcome": "PRODUCT_NOT_FOUND"})
    if not raw_name:
        return None, {"outcome": "PRODUCT_NOT_FOUND", "unresolved_item": "منتج غير محدد", "error_msg": "عذراً، يجب تحديد اسم كل منتج بدقة لإتمام الطلب."}
    return _match_catalog_product_by_name(raw_name, sources["catalog"], normalize_fn)


def _missing_item_error(raw_name: str, candidate_id: str, seller_id: str) -> dict[str, Any]:
    log.warning("Item '%s' (id=%s) not found in catalog for seller=%s", _sanitize(raw_name), _sanitize(candidate_id), _sanitize(seller_id))
    missing_label = raw_name or candidate_id
    return {"outcome": "PRODUCT_NOT_FOUND", "unresolved_item": missing_label, "error_msg": f"عذراً، المنتج '{missing_label}' غير متوفر في الكتالوج حالياً."}


def _format_resolved_order_item(matched_prod: dict[str, Any], item: dict[str, Any]) -> dict[str, Any]:
    requested_price = _extract_item_price(item)
    final_price = money_text(requested_price, candidate=True) if requested_price is not None else None
    product_id_str = str(matched_prod["id"])
    return {
        "product_id": product_id_str,
        "productId": product_id_str,
        "product_name": matched_prod["name"],
        "productName": matched_prod["name"],
        "quantity": item.get("quantity", 1),
        "agreed_unit_price": final_price,
        "agreedUnitPrice": final_price,
        "catalog_price": matched_prod.get("price"),
    }


def _resolve_single_order_item(
    item: dict[str, Any], candidate_uuid: Optional[str], sources: dict[str, Any], normalize_fn: Any
) -> tuple[Optional[dict[str, Any]], Optional[dict[str, Any]]]:
    raw_name = str(item.get("product_name") or item.get("productName") or item.get("name") or "").strip()
    candidate_id = str(item.get("product_id") or item.get("productId") or "").strip()
    matched_prod, match_error = _lookup_matched_product(raw_name, candidate_uuid, sources, normalize_fn)
    if match_error is not None:
        return None, match_error
    if not matched_prod:
        return None, _missing_item_error(raw_name, candidate_id, sources["seller_id"])
    return _format_resolved_order_item(matched_prod, item), None


def _resolve_all_order_items(
    raw_items: List[Dict[str, Any]], canonical_ids: list[Optional[str]], sources: dict[str, Any], normalize_fn: Any
) -> Dict[str, Any]:
    resolved_items: list[dict[str, Any]] = []
    for item, candidate_uuid in zip(raw_items, canonical_ids):
        resolved, item_error = _resolve_single_order_item(item, candidate_uuid, sources, normalize_fn)
        if item_error is not None or resolved is None:
            return item_error or {"outcome": "PRODUCT_NOT_FOUND"}
        resolved_items.append(resolved)
    return {"outcome": "SUCCESS", "items": resolved_items}


def _grounding_dependencies(db: Any, runtime: Optional[dict[str, Any]]) -> dict[str, Any]:
    rt = runtime or {}
    return {
        "uuid_fn": rt.get("canonical_uuid_fn") or canonical_uuid,
        "normalize_fn": rt.get("normalize_fn") or _collab("normalize_arabic_item_name"),
        "unavailable_cls": rt.get("catalog_unavailable_cls") or CatalogSearchUnavailable,
        "db": db if db is not None else _collab("postgres_db"),
    }


async def resolve_and_anchor_order_items(
    seller_id: str,
    raw_items: List[Dict[str, Any]],
    *,
    db: Any = None,
    runtime: Optional[dict[str, Any]] = None,
) -> Dict[str, Any]:
    """Resolve complete seller-owned product identities without changing the cart."""
    if not raw_items:
        return {"outcome": "PRODUCT_NOT_FOUND", "error_msg": "عذراً، قائمة المنتجات فارغة. يرجى تحديد المنتجات المطلوبة."}
    deps = _grounding_dependencies(db, runtime)
    canonical_ids, validation_error = _validate_raw_order_items(raw_items, deps["uuid_fn"])
    if validation_error is not None:
        return validation_error
    loaded, load_error = await _load_grounding_sources(deps["db"], seller_id, canonical_ids, deps["unavailable_cls"])
    if load_error is not None or loaded is None:
        return load_error or {"outcome": "CATALOG_UNAVAILABLE"}
    sources = {"owned_by_id": loaded[0], "catalog": loaded[1], "seller_id": seller_id}
    return _resolve_all_order_items(raw_items, canonical_ids, sources, deps["normalize_fn"])


def _order_result_factory(sub: GatewayOrderSubmission):
    trace_fn = _collab("_trace_pipeline")

    def result(outcome: str, reason: Optional[str] = None, receipt: Any = None, status: int = 0):
        trace_fn("ORDER_TOOL_RESULT", result=outcome, reason=reason or "NONE", failure_category="NONE", provider_http_status=status, tool_name="submit_order")
        return order_outcome(
            outcome, reason, receipt, current_text=sub.current_text, history=sub.history,
            custom_prompt=sub.custom_prompt, reply_language=sub.reply_language, channel=sub.channel,
        )

    return result


def _is_valid_whatsapp_epoch(ai_epoch: Any) -> bool:
    return ai_epoch is None or (type(ai_epoch) is int and ai_epoch >= 0)


def _is_valid_whatsapp_quote(ctx: Any, items: Any) -> bool:
    if ctx is None:
        return True
    if not isinstance(ctx, dict) or ctx.get("status") != "APPROVED":
        return False
    return validate_gateway_quote(ctx, selected_items=items) is not None


def _validate_whatsapp_submission(sub: GatewayOrderSubmission) -> Optional[str]:
    if sub.channel != "WHATSAPP":
        return None
    if not _is_valid_whatsapp_epoch(sub.ai_epoch):
        return "CHECKOUT_STATE_CHANGED"
    if not _is_valid_whatsapp_quote(sub.purchase_context, sub.items):
        return "CHECKOUT_CONFIRMATION_REQUIRED"
    return None


def _build_gateway_order_payload(sub: GatewayOrderSubmission, effective_items: list[dict[str, Any]]) -> dict[str, Any]:
    normalize_fn = _collab("normalize_arabic_item_name")
    idempotency_key = order_idempotency_key(sub.seller_id, sub.conversation_id, sub.message_id, effective_items, normalize_fn)
    payload: dict[str, Any] = {
        "sellerId": sub.seller_id,
        "conversationId": sub.conversation_id,
        "deliveryName": sub.delivery_name,
        "deliveryPhone": sub.delivery_phone,
        "shippingCity": sub.city,
        "shippingAddress": sub.address,
        "city": sub.city,
        "address": sub.address,
        "idempotencyKey": idempotency_key,
        "items": effective_items,
        "source": "AI",
    }
    if sub.channel == "WHATSAPP":
        if sub.ai_epoch is not None:
            payload["aiEpoch"] = sub.ai_epoch
        if sub.purchase_context is not None:
            payload.update(
                purchaseId=sub.purchase_context["purchaseId"],
                purchaseFingerprint=sub.purchase_context["fingerprint"],
                sourceMessageId=sub.message_id,
                idempotencyKey="wapp:" + sub.purchase_context["purchaseId"],
            )
    return payload


def _attach_legacy_single_item_fields(payload: dict[str, Any], effective_items: list[dict[str, Any]]) -> None:
    if len(effective_items) == 1:
        item = effective_items[0]
        payload.update(
            productName=item["productName"],
            productId=item["productId"],
            quantity=item["quantity"],
            agreedUnitPrice=item["agreedUnitPrice"],
        )


def _validate_submission_anchors(sub: GatewayOrderSubmission) -> None:
    if not sub.conversation_id or not str(sub.conversation_id).strip():
        raise ValueError("conversation_id is required for AI order idempotency")
    if not sub.message_id or not str(sub.message_id).strip():
        raise ValueError("message_id is required for AI order idempotency")


def _prepare_submission_items(sub: GatewayOrderSubmission) -> tuple[list[dict[str, Any]], Optional[str]]:
    if sub.channel == "INSTAGRAM":
        return [], None
    candidate = {"product_id": sub.target_product_id, "product_name": sub.product_name, "quantity": sub.quantity, "agreed_unit_price": sub.agreed_unit_price}
    return prepare_order_items(sub.items, candidate)


def _bind_submission_channel_fields(sub: GatewayOrderSubmission, payload: dict[str, Any], effective_items: list[dict[str, Any]]) -> Optional[str]:
    if sub.channel != "INSTAGRAM":
        _attach_legacy_single_item_fields(payload, effective_items)
        return None
    reason = bind_checkout_command(payload, sub.checkout_id, sub.request_id, sub.message_id, sub.checkout_command, canonical_uuid)
    if reason:
        return reason
    _collab("_trace_pipeline")("INSTAGRAM_ORDER_SUBMIT_STARTED", tool_name="submit_order")
    return None


async def submit_gateway_order(sub: GatewayOrderSubmission) -> Any:
    _validate_submission_anchors(sub)
    result = _order_result_factory(sub)
    wa_rejection = _validate_whatsapp_submission(sub)
    if wa_rejection is not None:
        return result("BUSINESS_REJECTION", wa_rejection)

    effective_items, reason = _prepare_submission_items(sub)
    if reason:
        return result("BUSINESS_REJECTION", reason)

    payload = _build_gateway_order_payload(sub, effective_items)
    channel_rejection = _bind_submission_channel_fields(sub, payload, effective_items)
    if channel_rejection:
        return result("BUSINESS_REJECTION", channel_rejection)

    return await send_order_once(
        payload,
        _collab("http_post"),
        _collab("get_gateway_internal_base_url"),
        lambda response: interpret_order_response(
            response,
            sub.seller_id,
            sub.conversation_id,
            lambda *args: validated_order_receipt(*args, detailed=sub.channel == "INSTAGRAM"),
            gateway_failure_outcome,
        ),
        result,
    )


def _parse_escalation_response(resp: httpx.Response) -> dict:
    if not resp.content:
        return {}
    try:
        data = resp.json()
        return data if isinstance(data, dict) else {}
    except Exception:
        return {}


def _log_escalation_outcome(correlation_id: str, seller_id: str, user_id: str, body: dict[str, Any]) -> None:
    if body.get("outcome", "APPLIED") == "IGNORED":
        log.info(
            "Human intervention escalation acknowledged but not applied "
            "[Correlation ID: %s] seller=%s user=%s reason=%s",
            _sanitize(correlation_id), _sanitize(seller_id), _sanitize(user_id), _sanitize(body.get("reason", "unknown")),
        )
        return
    log.info(
        "Human intervention escalation applied [Correlation ID: %s] seller=%s user=%s conversationId=%s",
        _sanitize(correlation_id), _sanitize(seller_id), _sanitize(user_id), _sanitize(body.get("conversationId", "")),
    )


async def alert_human_intervention(
    seller_id: str, user_id: str, correlation_id: str, error_message: str
) -> None:
    """Escalate unexpected inference failures to the internal gateway."""
    api_url = f"{_collab('get_gateway_internal_base_url')()}/api/internal/conversations/escalate"
    payload = {
        "sellerId": seller_id,
        "userId": user_id,
        "status": "REQUIRES_ATTENTION",
        "correlationId": correlation_id,
        "reason": _sanitize(error_message)[:120],
    }
    try:
        resp = await _collab("http_post")(api_url, json=payload, timeout=30.0)
        resp.raise_for_status()
        _log_escalation_outcome(correlation_id, seller_id, user_id, _parse_escalation_response(resp))
    except httpx.HTTPStatusError as error:
        response_body = _sanitize(error.response.text)[:300] if error.response else ""
        log.error(
            "Human intervention escalation rejected [Correlation ID: %s] status=%s body=%s",
            _sanitize(correlation_id), getattr(error.response, "status_code", "unknown"), response_body,
        )
    except Exception as error:
        log.error("Failed to send human intervention escalation [Correlation ID: %s]: %s", _sanitize(correlation_id), _sanitize(error))


async def download_media_from_evolution(seller_id: str, message_json: str) -> tuple[bytes, str]:
    """Download WhatsApp media from Evolution API via Spring Boot internal endpoint."""
    if not message_json:
        raise ValueError("message_json is required to download media from Evolution")
    media_url = f"{_collab('get_gateway_internal_base_url')()}/api/internal/chat/get-media"
    resp = await _collab("http_post")(media_url, json={"sellerId": seller_id, "messageJson": message_json}, timeout=20.0)
    resp.raise_for_status()
    data = resp.json()
    return base64.b64decode(data["base64"]), data.get("mimetype") or "application/octet-stream"


download_audio_from_evolution = download_media_from_evolution
