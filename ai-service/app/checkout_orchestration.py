"""Instagram checkout preparation and confirmation review orchestration."""
from __future__ import annotations

import re
import sys
import time
from typing import Any, Dict, Optional

import httpx

from app import checkout_context as _checkout_context_mod
from app.basket_recovery import merge_basket_candidate
from app.channel_capabilities import OrderToolOutcome, order_reply_language
from app.checkout_context import (
    BUSINESS_REASONS,
    canonical_checkout_context,
    canonical_uuid,
    gateway_json,
    gateway_reason,
    order_outcome,
)
from app.customer_messages import sanitize_customer_message
from app.legacy_order_invocation import ORDER_TOOL_ALIASES, OrderToolRequest, invoke_order_tools_to_gateway
from app.order_confirmation import (
    confirmation_intake_reply,
    confirmation_review_config,
    confirmation_review_contents,
    parse_confirmation_response,
)
from app.wa_basket_session import _pending_basket_session

_NULL_SYNONYMS = frozenset({"null", "none", "undefined", "n/a", "na", "nil", "false", ""})
_FIELD_MAX_UTF16 = {"delivery_name": 150, "delivery_phone": 30, "city": 100, "address": 1000}
_REQUIRED_DELIVERY_SPEC = (
    ("delivery_name", 150, "CHECKOUT_NAME_REQUIRED"),
    ("delivery_phone", 30, "INSTAGRAM_CHECKOUT_PHONE_REQUIRED"),
    ("city", 100, "CHECKOUT_CITY_REQUIRED"),
    ("address", 1000, "CHECKOUT_ADDRESS_REQUIRED"),
)
_VALID_PURCHASE_INTENTS = frozenset({"NEW_PURCHASE_INTENT", "FOLLOW_UP", "UNCLEAR"})
_REVIEW_REJECT_REASONS = {
    "MODIFY_ORDER": "CHECKOUT_NOT_READY",
    "REJECT_ORDER": "CHECKOUT_CANCELLED",
    "UNCLEAR": "CHECKOUT_CONFIRMATION_REQUIRED",
}


def _collab(name: str, default: Any = None) -> Any:
    main_mod = sys.modules.get("app.main")
    if main_mod is not None and hasattr(main_mod, name):
        return getattr(main_mod, name)
    return default


def _utf16_len(value: str) -> int:
    return len(value.encode("utf-16-le", errors="surrogatepass")) // 2


def _validated_purchase_intent(value: Any) -> Optional[dict[str, Any]]:
    if not isinstance(value, dict) or set(value) != {"intent", "ambiguous"}:
        return None
    intent = value.get("intent")
    if not isinstance(intent, str) or intent not in _VALID_PURCHASE_INTENTS:
        return None
    if type(value.get("ambiguous")) is not bool:
        return None
    return {"intent": intent, "ambiguous": value["ambiguous"]}


def _is_valid_source_str(source: Any) -> bool:
    if not isinstance(source, str) or not source.strip():
        return False
    return _utf16_len(source) <= 512


def _has_valid_evidence_sources(sources: Any) -> bool:
    if not isinstance(sources, list) or not 1 <= len(sources) <= 200:
        return False
    if not all(_is_valid_source_str(source) for source in sources):
        return False
    return len(set(sources)) == len(sources)


def _validated_purchase_evidence(value: Any) -> Optional[dict[str, Any]]:
    if not isinstance(value, dict) or set(value) != {"previousCheckoutId", "sourceMessageIds"}:
        return None
    prev_id = value.get("previousCheckoutId")
    if not isinstance(prev_id, str) or canonical_uuid(prev_id) is None:
        return None
    sources = value.get("sourceMessageIds")
    if not _has_valid_evidence_sources(sources):
        return None
    return {"previousCheckoutId": prev_id, "sourceMessageIds": list(sources)}


def _prepare_rejection(
    req: Any,
    message_text: str,
    outcome: str,
    details: Optional[dict[str, Any]] = None,
) -> OrderToolOutcome:
    info = details or {}
    status = info.get("status", 0)
    resolved_reason = gateway_reason(info.get("reason"))
    _collab("_trace_pipeline")(
        "ORDER_TOOL_RESULT",
        result=outcome,
        reason=resolved_reason or "NONE",
        failure_category="NONE",
        provider_http_status=status if type(status) is int else 0,
        response_contract=info.get("response_contract", "NO_RESPONSE"),
        tool_name="prepare_checkout",
    )
    return order_outcome(
        outcome,
        resolved_reason,
        current_text=message_text,
        history=req.history,
        custom_prompt=req.custom_prompt,
        reply_language=req.reply_language,
    )


def _has_repeated_moroccan_digits(normalized: str) -> bool:
    if not normalized.startswith("212") or len(normalized) != 12:
        return False
    return len(set(normalized[3:])) < 2


def _is_valid_instagram_delivery_phone(value: str, user_id: str) -> bool:
    if not re.fullmatch(r"[+0-9\s().-]+", value):
        return False
    digits = re.sub(r"[^0-9]", "", value)
    if len(set(digits)) < 2:
        return False
    normalize_fn = _collab("normalize_moroccan_phone_py")
    normalized = normalize_fn(value)
    if not 10 <= len(normalized) <= 15 or _has_repeated_moroccan_digits(normalized):
        return False
    return normalized != normalize_fn(user_id)


def _is_valid_delivery_text(value: Any, maximum: int) -> bool:
    if not isinstance(value, str):
        return False
    if value.strip().lower() in _NULL_SYNONYMS:
        return False
    return _utf16_len(value) <= maximum


def _extract_delivery_fields(args: dict[str, Any]) -> dict[str, Any]:
    phone = args.get("delivery_phone") or args.get("phone_number") or args.get("customer_phone") or args.get("phone")
    return {
        "delivery_name": args.get("delivery_name") or args.get("customer_name"),
        "delivery_phone": phone,
        "city": args.get("city"),
        "address": args.get("address"),
    }


def _check_delivery_field(value: Any, spec: tuple[str, int, str], req: Any, session: Any) -> tuple[bool, Optional[str], Optional[str]]:
    _, maximum, reason = spec
    if not _is_valid_delivery_text(value, maximum):
        if session is None or not session.turn.enabled:
            return False, None, reason
        return True, reason, None
    if reason == "INSTAGRAM_CHECKOUT_PHONE_REQUIRED" and not _is_valid_instagram_delivery_phone(value, req.user_id):
        return False, None, reason
    return True, None, None


def _validate_prepare_checkout_delivery(
    args: dict[str, Any], req: Any
) -> tuple[dict[str, str], Optional[str], Optional[str]]:
    fields = _extract_delivery_fields(args)
    missing_reason: Optional[str] = None
    session = _pending_basket_session.get()
    for spec in _REQUIRED_DELIVERY_SPEC:
        ok, missing, rejection = _check_delivery_field(fields[spec[0]], spec, req, session)
        if not ok:
            return {}, None, rejection
        missing_reason = missing_reason or missing
    sanitized = {key: value for key, value in fields.items() if _is_valid_delivery_text(value, _FIELD_MAX_UTF16[key])}
    return sanitized, missing_reason, None


def _is_confirmed_new_purchase(intent_val: Optional[dict[str, Any]]) -> bool:
    if intent_val is None or intent_val["ambiguous"]:
        return False
    return intent_val["intent"] == "NEW_PURCHASE_INTENT"


def _validate_instagram_evidence_intent(ctx: dict[str, Any], args: dict[str, Any]) -> tuple[Optional[dict[str, Any]], Optional[dict[str, Any]], Optional[str]]:
    evidence = _validated_purchase_evidence(ctx["purchaseEvidence"])
    intent_val = _validated_purchase_intent(args.get("purchase_intent"))
    if evidence is None or not _is_confirmed_new_purchase(intent_val):
        return None, None, "CHECKOUT_NEW_PURCHASE_REQUIRED"
    return intent_val, evidence, None


def _validate_instagram_new_intent(args: dict[str, Any]) -> tuple[Optional[dict[str, Any]], Optional[dict[str, Any]], Optional[str]]:
    intent_val = _validated_purchase_intent(args["purchase_intent"])
    if not _is_confirmed_new_purchase(intent_val):
        return None, None, "CHECKOUT_PURCHASE_INTENT_REQUIRED"
    return intent_val, None, None


def _validate_prepare_checkout_intent(
    req: Any, args: dict[str, Any]
) -> tuple[Optional[dict[str, Any]], Optional[dict[str, Any]], Optional[str]]:
    if req.channel != "INSTAGRAM":
        return None, None, None
    ctx = req.checkout_context if isinstance(req.checkout_context, dict) else {}
    if "purchaseEvidence" in ctx:
        return _validate_instagram_evidence_intent(ctx, args)
    if "purchase_intent" in args:
        return _validate_instagram_new_intent(args)
    return None, None, None


def _first_non_none(mapping: dict[str, Any], primary: str, fallback: str) -> Any:
    value = mapping.get(primary)
    return value if value is not None else mapping.get(fallback)


def _normalize_raw_item_candidate(item: dict[str, Any]) -> dict[str, Any]:
    return {
        "product_id": _first_non_none(item, "product_id", "productId"),
        "product_name": item.get("product_name") or item.get("productName"),
        "quantity": item.get("quantity", 1),
        "agreed_unit_price": _first_non_none(item, "agreed_unit_price", "agreedUnitPrice"),
    }


def _classify_gateway_contract(response: Any) -> tuple[Any, str]:
    try:
        data = gateway_json(response)
    except (ValueError, TypeError):
        return None, "MALFORMED_JSON"
    if not isinstance(data, dict):
        return data, "NON_OBJECT_JSON"
    code = data.get("errorCode") or data.get("code")
    if code is None:
        return data, "MISSING_CODE"
    if isinstance(code, str) and code in BUSINESS_REASONS:
        return data, "KNOWN_CODE"
    return data, "UNKNOWN_CODE"


def _build_payload_item(item: dict[str, Any]) -> dict[str, Any]:
    normalized = {
        "productId": item.get("product_id") or item.get("productId"),
        "productName": item.get("product_name") or item.get("productName"),
        "quantity": item.get("quantity", 1),
    }
    candidate_price = _first_non_none(item, "agreed_unit_price", "agreedUnitPrice")
    if candidate_price is not None:
        normalized["agreedUnitPrice"] = candidate_price
    return normalized


def _build_prepare_payload(
    req: Any,
    args: dict[str, Any],
    resolved_items: list[dict[str, Any]],
    prep_ctx: dict[str, Any],
) -> dict[str, Any]:
    fields = _extract_delivery_fields(args)
    payload: dict[str, Any] = {
        "sellerId": req.seller_id,
        "conversationId": req.conversation_id,
        "sourceMessageId": req.message_id,
        "requestId": str(req.request_id),
        "deliveryName": fields["delivery_name"],
        "deliveryPhone": fields["delivery_phone"],
        "shippingCity": fields["city"],
        "shippingAddress": fields["address"],
        "items": [_build_payload_item(item) for item in resolved_items],
        "language": order_reply_language(prep_ctx["message_text"], req.history, req.custom_prompt, req.reply_language),
    }
    if prep_ctx.get("purchase_intent") is not None:
        payload["purchaseIntent"] = prep_ctx["purchase_intent"]
    if prep_ctx.get("purchase_evidence") is not None:
        payload["purchaseEvidence"] = prep_ctx["purchase_evidence"]
    return payload


def _is_valid_prepared_summary(context: dict[str, Any]) -> Optional[str]:
    if context.get("status") != "AWAITING_CONFIRMATION":
        return None
    summary = context.get("summary")
    if not isinstance(summary, str) or not summary.strip():
        return None
    if len(summary.encode("utf-8")) > 1000:
        return None
    return summary if sanitize_customer_message(summary) == summary else None


async def _handle_prepare_http_response(
    response: httpx.Response, req: Any, post_ctx: dict[str, Any], http_state: dict[str, Any]
) -> Any:
    status = response.status_code
    http_state["status"] = status
    message_text = post_ctx["message_text"]
    data, response_contract = _classify_gateway_contract(response)
    http_state["response_contract"] = response_contract
    if status in {200, 201}:
        summary = _is_valid_prepared_summary(canonical_checkout_context(data))
        if summary is not None:
            await _collab("_remember_basket")(post_ctx["items"], post_ctx["delivery"], status="PREPARED")
            return {"agent_reply": summary, "media_url": None, "media_type": None}
        return _prepare_rejection(
            req, message_text, "BUSINESS_REJECTION",
            {"reason": "CHECKOUT_CONTEXT_INVALID", "status": status, "response_contract": response_contract},
        )
    outcome, reason = _checkout_context_mod.gateway_failure_outcome(status, data)
    result = _prepare_rejection(req, message_text, outcome, {"reason": reason, "status": status, "response_contract": response_contract})
    return await _collab("_basket_stock_rejection")(
        result, post_ctx["items"], post_ctx["delivery"], current_text=message_text,
        history=req.history, custom_prompt=req.custom_prompt, reply_language=req.reply_language,
    )


async def _post_prepare_checkout(req: Any, payload: dict[str, Any], post_ctx: dict[str, Any]) -> Any:
    message_text = post_ctx["message_text"]
    http_state: dict[str, Any] = {"status": 0, "response_contract": "NO_RESPONSE"}
    try:
        base_url = _collab("get_gateway_internal_base_url")()
        response = await _collab("http_post")(f"{base_url}/api/internal/conversations/checkout/prepare", json=payload, timeout=10.0)
        return await _handle_prepare_http_response(response, req, post_ctx, http_state)
    except (httpx.ConnectError, httpx.ConnectTimeout, httpx.PoolTimeout):
        return _prepare_rejection(req, message_text, "TRANSIENT_FAILURE", http_state)
    except Exception:
        status = http_state["status"]
        return _prepare_rejection(
            req, message_text, "AMBIGUOUS",
            {"status": status, "response_contract": "CLIENT_FAILURE" if status else "NO_RESPONSE"},
        )


def _has_invalid_successor_recovery(req: Any) -> bool:
    if req.channel != "INSTAGRAM" or not isinstance(req.checkout_context, dict):
        return False
    ctx = req.checkout_context
    if "successorRecovery" not in ctx:
        return False
    if ctx["successorRecovery"] != "VERIFIED" or ctx.get("status") != "NONE":
        return True
    return "purchaseEvidence" not in ctx


def _is_valid_raw_item_qty(item: Any) -> bool:
    if not isinstance(item, dict):
        return False
    qty = item.get("quantity", 1)
    return type(qty) is int and 1 <= qty <= 99


def _extract_valid_raw_items(args: dict[str, Any]) -> Optional[list[dict[str, Any]]]:
    raw_items = args.get("items")
    if not isinstance(raw_items, list) or not raw_items:
        raw_items = [_normalize_raw_item_candidate(args)]
    if not all(_is_valid_raw_item_qty(item) for item in raw_items):
        return None
    return [_normalize_raw_item_candidate(item) for item in raw_items]


async def _review_resolved_checkout_cart(
    req: Any, resolved_items: list[dict[str, Any]], message_text: str, review_cart: Any
) -> Optional[OrderToolOutcome]:
    if review_cart is None:
        return None
    coverage = await review_cart(resolved_items)
    if coverage:
        return None
    reason = getattr(coverage, "rejection_code", "CHECKOUT_CART_UNCERTAIN")
    outcome_kind = "TRANSIENT_FAILURE" if reason == "CHECKOUT_CART_REVIEW_UNAVAILABLE" else "BUSINESS_REJECTION"
    return _prepare_rejection(req, message_text, outcome_kind, {"reason": reason})


async def _resolve_and_review_checkout_items(
    req: Any, normalized_items: list[dict[str, Any]], message_text: str, review_cart: Any
) -> tuple[Optional[list[dict[str, Any]]], Optional[OrderToolOutcome]]:
    resolution = await _collab("resolve_and_anchor_order_items")(req.seller_id, normalized_items)
    if resolution.get("outcome") != "SUCCESS":
        outcome_kind = "TRANSIENT_FAILURE" if resolution.get("outcome") == "CATALOG_UNAVAILABLE" else "BUSINESS_REJECTION"
        return None, _prepare_rejection(req, message_text, outcome_kind, {"reason": resolution.get("outcome")})
    resolved_items = resolution["items"]
    review_error = await _review_resolved_checkout_cart(req, resolved_items, message_text, review_cart)
    return (None, review_error) if review_error is not None else (resolved_items, None)


def _validate_prepare_inputs(
    req: Any, args: Dict[str, Any], message_text: str
) -> tuple[Optional[dict[str, Any]], Optional[OrderToolOutcome]]:
    merged_args = merge_basket_candidate(args, _collab("_basket_state")())
    if merged_args is None:
        return None, _prepare_rejection(req, message_text, "BUSINESS_REJECTION", {"reason": "AMBIGUOUS_PRODUCT"})
    if _has_invalid_successor_recovery(req):
        return None, _prepare_rejection(req, message_text, "BUSINESS_REJECTION", {"reason": "CHECKOUT_NEW_PURCHASE_REQUIRED"})
    delivery, missing_reason, delivery_rejection = _validate_prepare_checkout_delivery(merged_args, req)
    if delivery_rejection is not None:
        return None, _prepare_rejection(req, message_text, "BUSINESS_REJECTION", {"reason": delivery_rejection})
    purchase_intent, purchase_evidence, intent_rejection = _validate_prepare_checkout_intent(req, merged_args)
    if intent_rejection is not None:
        return None, _prepare_rejection(req, message_text, "BUSINESS_REJECTION", {"reason": intent_rejection})
    normalized_items = _extract_valid_raw_items(merged_args)
    if normalized_items is None:
        return None, _prepare_rejection(req, message_text, "BUSINESS_REJECTION", {"reason": "INVALID_QUANTITY"})
    return {
        "merged_args": merged_args,
        "delivery": delivery,
        "missing_reason": missing_reason,
        "purchase_intent": purchase_intent,
        "purchase_evidence": purchase_evidence,
        "normalized_items": normalized_items,
    }, None


async def prepare_checkout_to_gateway(
    req: Any, args: Dict[str, Any], message_text: str, *, review_cart: Any = None
) -> Any:
    basket_current_fn = _collab("_basket_current")
    if not await basket_current_fn():
        return _prepare_rejection(req, message_text, "BUSINESS_REJECTION", {"reason": "CHECKOUT_STATE_CHANGED"})
    validated, input_error = _validate_prepare_inputs(req, args, message_text)
    if input_error is not None or validated is None:
        return input_error

    resolved_items, resolve_error = await _resolve_and_review_checkout_items(
        req, validated["normalized_items"], message_text, review_cart
    )
    if resolve_error is not None or resolved_items is None:
        return resolve_error

    await _collab("_remember_basket")(resolved_items, validated["delivery"])
    if not await basket_current_fn():
        return _prepare_rejection(req, message_text, "BUSINESS_REJECTION", {"reason": "CHECKOUT_STATE_CHANGED"})
    if validated["missing_reason"] is not None:
        return _prepare_rejection(req, message_text, "BUSINESS_REJECTION", {"reason": validated["missing_reason"]})

    prep_ctx = {
        "message_text": message_text,
        "purchase_intent": validated["purchase_intent"],
        "purchase_evidence": validated["purchase_evidence"],
    }
    payload = _build_prepare_payload(req, validated["merged_args"], resolved_items, prep_ctx)
    return await _post_prepare_checkout(req, payload, {"items": resolved_items, "delivery": validated["delivery"], "message_text": message_text})


def _review_clarification_reply(req: Any, message_text: str, intent: str = "UNCLEAR") -> dict[str, Any]:
    return {
        "agent_reply": confirmation_intake_reply(
            intent,
            current_text=message_text,
            history=req.history,
            custom_prompt=req.custom_prompt,
            reply_language=req.reply_language,
        ),
        "media_url": None,
        "media_type": None,
    }


async def _apply_non_confirm_basket_action(intent: str) -> None:
    if intent == "REJECT_ORDER":
        await _collab("_close_basket")("CANCELLED")
        return
    if intent != "MODIFY_ORDER":
        return
    state = _collab("_basket_state")()
    if (state or {}).get("status") == "PREPARED":
        await _collab("_remember_basket")(state["items"], state["delivery"])


async def _handle_non_confirm_review_outcome(
    req: Any, message_text: str, decision: dict[str, Any], authoritative: dict[str, Any]
) -> dict[str, Any]:
    expected_reason = _REVIEW_REJECT_REASONS[decision["intent"]]
    matched_reason = authoritative.get("reason") == expected_reason
    if matched_reason:
        await _apply_non_confirm_basket_action(decision["intent"])
    return _review_clarification_reply(req, message_text, decision["intent"] if matched_reason else "UNCLEAR")


def _has_valid_review_context(checkout_context: dict[str, Any]) -> bool:
    summary = checkout_context.get("summary")
    if not isinstance(summary, str) or not summary.strip():
        return False
    if not canonical_uuid(checkout_context.get("summaryRequestId")):
        return False
    return bool(canonical_uuid(checkout_context.get("checkoutId")))


def _matches_authoritative_review(authoritative: dict[str, Any], checkout_context: dict[str, Any]) -> bool:
    if authoritative.get("status") not in {"READY", "CONSUMED"}:
        return False
    if canonical_uuid(authoritative.get("checkoutId")) != canonical_uuid(checkout_context["checkoutId"]):
        return False
    return canonical_uuid(authoritative.get("summaryRequestId")) == canonical_uuid(checkout_context["summaryRequestId"])


async def _propose_confirmation_decision(req: Any, summary: str, deadline: Optional[float]) -> Optional[dict[str, Any]]:
    started = time.monotonic()
    response = await _collab("call_gemini_with_retry")(
        contents=confirmation_review_contents(req.history, req.message_fragments or [req.message]),
        config=confirmation_review_config(summary),
        deadline=deadline,
    )
    decision = parse_confirmation_response(response)
    _collab("_trace_pipeline")(
        "AI_ORDER_INTENT",
        result="VALID" if decision else "INVALID",
        intent=decision["intent"] if decision else "UNCLEAR",
        duration_ms=int((time.monotonic() - started) * 1000),
        tool_name="review_checkout",
    )
    return decision


def _safe_review_gateway_json(reviewed: httpx.Response) -> Any:
    try:
        return gateway_json(reviewed)
    except (ValueError, TypeError):
        return None


async def _process_review_http_response(
    reviewed: httpx.Response, req: Any, checkout_context: dict[str, Any], ctx: dict[str, Any]
) -> dict[str, Any]:
    status = reviewed.status_code
    data = _safe_review_gateway_json(reviewed)
    message_text, decision = ctx["message_text"], ctx["decision"]
    if status not in {200, 201}:
        outcome, reason = _checkout_context_mod.gateway_failure_outcome(status, data)
        _collab("_trace_pipeline")("CHECKOUT_REVIEW_RESULT", result=outcome, reason=reason or "NONE", provider_http_status=status, tool_name="review_checkout")
        reply_text = str(order_outcome(outcome, reason, current_text=message_text, history=req.history, custom_prompt=req.custom_prompt, reply_language=req.reply_language))
        return {"agent_reply": reply_text, "media_url": None, "media_type": None}
    authoritative = canonical_checkout_context(data)
    if decision["intent"] != "CONFIRM_ORDER":
        return await _handle_non_confirm_review_outcome(req, message_text, decision, authoritative)
    if not _matches_authoritative_review(authoritative, checkout_context):
        return _review_clarification_reply(req, message_text)
    _collab("_trace_pipeline")("CHECKOUT_REVIEW_RESULT", result="AUTHORIZED", tool_name="review_checkout", provider_http_status=status)
    return authoritative


async def review_checkout_turn(
    req: Any, checkout_context: dict[str, Any], message_text: str, deadline: Optional[float]
) -> dict[str, Any]:
    """One existing model invocation proposes intent; trusted Java context binds it."""
    if not _has_valid_review_context(checkout_context):
        return _review_clarification_reply(req, message_text)
    decision = await _propose_confirmation_decision(req, checkout_context["summary"], deadline)
    if decision is None or not await _collab("_basket_current")():
        return _review_clarification_reply(req, message_text)

    payload = {
        "sellerId": req.seller_id,
        "conversationId": req.conversation_id,
        "sourceMessageId": req.message_id,
        "requestId": str(req.request_id),
        "checkoutId": checkout_context["checkoutId"],
        "summaryRequestId": checkout_context["summaryRequestId"],
        "decision": decision,
    }
    try:
        base_url = _collab("get_gateway_internal_base_url")()
        reviewed = await _collab("http_post")(f"{base_url}/api/internal/conversations/checkout/review", json=payload, timeout=10.0)
        return await _process_review_http_response(reviewed, req, checkout_context, {"message_text": message_text, "decision": decision})
    except (httpx.ConnectError, httpx.ConnectTimeout, httpx.PoolTimeout):
        _collab("_trace_pipeline")("CHECKOUT_REVIEW_RESULT", result="TRANSIENT_FAILURE", provider_http_status=0, tool_name="review_checkout")
        return _review_clarification_reply(req, message_text)
    except Exception:
        _collab("_trace_pipeline")("CHECKOUT_REVIEW_RESULT", result="AMBIGUOUS", provider_http_status=0, tool_name="review_checkout")
        return _review_clarification_reply(req, message_text)
