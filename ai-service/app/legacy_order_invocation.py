"""Legacy and multi-channel order tool invocation against the Gateway."""
from __future__ import annotations

from dataclasses import dataclass
import sys
from types import SimpleNamespace
from typing import Any, Optional

from app.basket_recovery import merge_basket_candidate
from app.channel_capabilities import OrderToolOutcome
from app.checkout_context import order_outcome
from app.conversation_intent import apply_fragment_quantity
from app.order_confirmation import validate_confirmation_decision

ORDER_TOOL_ALIASES = frozenset({"submit_order", "SubmitOrderItems", "submit_order_items"})
_TRANSIENT_ORDER_REASONS = frozenset({"CATALOG_UNAVAILABLE", "CHECKOUT_CART_REVIEW_UNAVAILABLE"})


def _collab(name: str, default: Any = None) -> Any:
    main_mod = sys.modules.get("app.main")
    if main_mod is not None and hasattr(main_mod, name):
        return getattr(main_mod, name)
    return default


@dataclass(frozen=True)
class OrderToolRequest:
    seller_id: str
    conversation_id: Optional[str]
    user_id: str
    message_id: Optional[str]
    session_key: str
    current_text: str = ""
    history: Any = None
    custom_prompt: str = ""
    reply_language: Optional[str] = None
    channel: str = "WHATSAPP"
    message_fragments: Any = None
    ai_epoch: Optional[int] = None
    review_cart: Any = None
    verify_mutation: Any = None


def _reject_order_outcome(req_obj: OrderToolRequest, reason: str) -> OrderToolOutcome:
    outcome_kind = "TRANSIENT_FAILURE" if reason in _TRANSIENT_ORDER_REASONS else "BUSINESS_REJECTION"
    return order_outcome(
        outcome_kind,
        reason,
        current_text=req_obj.current_text,
        history=req_obj.history,
        custom_prompt=req_obj.custom_prompt,
        reply_language=req_obj.reply_language,
        channel=req_obj.channel,
    )


def _first_present(mapping: dict[str, Any], keys: tuple[str, ...], fallback: Any = None) -> Any:
    for key in keys:
        value = mapping.get(key)
        if value:
            return value
    return fallback


def _extract_agreed_price(item: dict[str, Any]) -> Any:
    if item.get("agreed_unit_price") is not None:
        return item.get("agreed_unit_price")
    return item.get("agreedUnitPrice")


def _update_delivery_from_call_args(args: dict[str, Any], delivery: dict[str, Any]) -> None:
    delivery["delivery_name"] = _first_present(args, ("delivery_name", "customer_name"), delivery.get("delivery_name"))
    delivery["delivery_phone"] = _first_present(
        args, ("delivery_phone", "phone_number", "customer_phone", "phone"), delivery.get("delivery_phone")
    )
    delivery["city"] = args.get("city") or delivery.get("city")
    delivery["address"] = args.get("address") or delivery.get("address")


async def _normalize_legacy_item(item: Any, session_key: str, basket_active: bool) -> Optional[dict[str, Any]]:
    if not isinstance(item, dict):
        return None
    product_id = _first_present(item, ("product_id", "productId", "id"))
    product_name = _first_present(item, ("product_name", "productName", "name"))
    if not product_id and not product_name:
        if not basket_active:
            product_id = await _collab("redis_store").get_value("last_product:" + session_key)
    return {
        "product_id": product_id,
        "product_name": product_name,
        "quantity": item.get("quantity", 1),
        "agreed_unit_price": _extract_agreed_price(item),
    }


async def _collect_call_items(call: Any, delivery: dict[str, Any], ctx: dict[str, Any]) -> Optional[str]:
    args = call.args or {}
    if not isinstance(args, dict):
        return "VALIDATION_REJECTED"
    _update_delivery_from_call_args(args, delivery)
    candidates = args.get("items")
    if candidates is not None and not isinstance(candidates, list):
        return "INVALID_PRODUCT"
    for candidate in candidates or [args]:
        normalized = await _normalize_legacy_item(candidate, ctx["session_key"], ctx["basket_active"])
        if normalized is None:
            return "INVALID_PRODUCT"
        ctx["raw_items"].append(normalized)
    return None


def _initial_pending_delivery(basket_state: Optional[dict[str, Any]]) -> dict[str, Any]:
    if (basket_state or {}).get("status") != "ACTIVE":
        return {"delivery_name": None, "delivery_phone": None, "city": None, "address": None}
    pending = (basket_state or {}).get("delivery", {})
    return {
        "delivery_name": pending.get("delivery_name"),
        "delivery_phone": pending.get("delivery_phone"),
        "city": pending.get("city"),
        "address": pending.get("address"),
    }


async def _gather_legacy_order_payload(
    tool_calls: list[Any], session_key: str, basket_state: Optional[dict[str, Any]]
) -> tuple[Optional[tuple[dict[str, Any], list[dict[str, Any]]]], Optional[str]]:
    delivery = _initial_pending_delivery(basket_state)
    ctx: dict[str, Any] = {
        "session_key": session_key,
        "basket_active": (basket_state or {}).get("status") == "ACTIVE",
        "raw_items": [],
    }
    for call in tool_calls:
        if getattr(call, "name", None) not in ORDER_TOOL_ALIASES:
            continue
        err = await _collect_call_items(call, delivery, ctx)
        if err is not None:
            return None, err
    return (delivery, ctx["raw_items"]), None


def _is_confirmed_order_call(call: Any) -> tuple[bool, str]:
    candidate_args = call.args
    decision = validate_confirmation_decision(candidate_args.get("confirmation")) if isinstance(candidate_args, dict) else None
    if decision is None:
        return False, "UNCLEAR"
    return decision["intent"] == "CONFIRM_ORDER", decision["intent"]


def _validate_legacy_confirmations(tool_calls: list[Any]) -> Optional[str]:
    order_calls = [call for call in tool_calls if getattr(call, "name", None) in ORDER_TOOL_ALIASES]
    if not order_calls:
        return "CHECKOUT_CONFIRMATION_REQUIRED"
    trace_pipeline = _collab("_trace_pipeline")
    for call in order_calls:
        confirmed, intent_label = _is_confirmed_order_call(call)
        if not confirmed:
            trace_pipeline("AI_ORDER_INTENT", result="NOT_ELIGIBLE", intent=intent_label, tool_name="submit_order")
            return "CHECKOUT_CONFIRMATION_REQUIRED"
    trace_pipeline("AI_ORDER_INTENT", result="VALID", intent="CONFIRM_ORDER", tool_name="submit_order")
    return None


def _should_preserve_multi_item_basket(raw_items: list[dict[str, Any]], basket_state: Optional[dict[str, Any]]) -> bool:
    if (basket_state or {}).get("status") != "ACTIVE":
        return False
    return len(raw_items) > 1


def _apply_fragment_quantities_if_needed(
    raw_items: list[dict[str, Any]], basket_state: Optional[dict[str, Any]], message_fragments: Any
) -> tuple[Optional[list[dict[str, Any]]], Optional[OrderToolOutcome]]:
    if not message_fragments or _should_preserve_multi_item_basket(raw_items, basket_state):
        return raw_items, None
    try:
        return apply_fragment_quantity(raw_items, message_fragments), None
    except ValueError as error:
        return None, OrderToolOutcome(str(error), outcome="BUSINESS_REJECTION", rejection_code="AMBIGUOUS_PRODUCT")


async def _resolve_legacy_order_items(
    req_obj: OrderToolRequest, raw_items: list[dict[str, Any]], basket_state: Optional[dict[str, Any]]
) -> tuple[Optional[list[dict[str, Any]]], Optional[OrderToolOutcome]]:
    adjusted_items, fragment_error = _apply_fragment_quantities_if_needed(raw_items, basket_state, req_obj.message_fragments)
    if fragment_error is not None or adjusted_items is None:
        return None, fragment_error
    merged = merge_basket_candidate({"items": adjusted_items}, basket_state)
    if merged is None:
        return None, _reject_order_outcome(req_obj, "AMBIGUOUS_PRODUCT")
    resolution = await _collab("resolve_and_anchor_order_items")(seller_id=req_obj.seller_id, raw_items=merged["items"])
    if resolution.get("outcome") != "SUCCESS":
        return None, _reject_order_outcome(req_obj, resolution.get("outcome"))
    if req_obj.review_cart is not None:
        coverage = await req_obj.review_cart(resolution["items"])
        if not coverage:
            return None, _reject_order_outcome(req_obj, getattr(coverage, "rejection_code", "CHECKOUT_CART_UNCERTAIN"))
    return resolution["items"], None


async def _invoke_whatsapp_order_proposal(tool_calls: list[Any], req_obj: OrderToolRequest) -> Any:
    req = SimpleNamespace(
        seller_id=req_obj.seller_id,
        conversation_id=req_obj.conversation_id,
        user_id=req_obj.user_id,
        message_id=req_obj.message_id,
        ai_epoch=req_obj.ai_epoch,
        message_fragments=req_obj.message_fragments,
        history=req_obj.history,
        custom_prompt=req_obj.custom_prompt,
        reply_language=req_obj.reply_language,
    )
    return await _collab("_invoke_wa_order_proposal")(
        tool_calls, req=req, current_text=req_obj.current_text, verify=req_obj.verify_mutation
    )


async def _submit_and_finalize_legacy_order(
    req_obj: OrderToolRequest, resolved_items: list[dict[str, Any]], delivery: dict[str, Any]
) -> Any:
    outcome = await _collab("_submit_basket_order")(_collab("_timed_ai_step")(
        "AI_TOOL_CALL",
        "submit_order",
        _collab("submit_order_to_gateway")(
            seller_id=req_obj.seller_id,
            conversation_id=req_obj.conversation_id,
            user_id=req_obj.user_id,
            message_id=req_obj.message_id,
            delivery_name=delivery["delivery_name"],
            delivery_phone=delivery["delivery_phone"],
            city=delivery["city"],
            address=delivery["address"],
            items=resolved_items,
            channel=req_obj.channel,
            current_text=req_obj.current_text,
            history=req_obj.history,
            custom_prompt=req_obj.custom_prompt,
            reply_language=req_obj.reply_language,
            ai_epoch=req_obj.ai_epoch,
        ),
    ))
    outcome_status = getattr(outcome, "outcome", None)
    if outcome_status == "SUCCESS":
        await _collab("_close_basket")("COMPLETED")
    elif outcome_status == "AMBIGUOUS":
        await _collab("_close_basket")("UNKNOWN")
    return await _collab("_basket_stock_rejection")(
        outcome, resolved_items, delivery, current_text=req_obj.current_text,
        history=req_obj.history, custom_prompt=req_obj.custom_prompt, reply_language=req_obj.reply_language,
    )


async def invoke_order_tools_to_gateway(
    tool_calls: list[Any],
    request: Optional[OrderToolRequest] = None,
    **kwargs: Any,
) -> Any:
    """One normalization and invocation path for single and buffered turns."""
    req_obj = request if isinstance(request, OrderToolRequest) else OrderToolRequest(**kwargs)
    basket_current_fn = _collab("_basket_current")
    if not await basket_current_fn():
        return _reject_order_outcome(req_obj, "CHECKOUT_STATE_CHANGED")
    if req_obj.channel == "WHATSAPP":
        return await _invoke_whatsapp_order_proposal(tool_calls, req_obj)

    confirm_rejection = _validate_legacy_confirmations(tool_calls)
    if confirm_rejection is not None:
        return _reject_order_outcome(req_obj, confirm_rejection)

    basket_state = _collab("_basket_state")()
    gathered, gather_error = await _gather_legacy_order_payload(tool_calls, req_obj.session_key, basket_state)
    if gather_error is not None or gathered is None:
        return _reject_order_outcome(req_obj, gather_error or "VALIDATION_REJECTED")
    delivery, raw_items = gathered

    resolved_items, resolve_error = await _resolve_legacy_order_items(req_obj, raw_items, basket_state)
    if resolve_error is not None or resolved_items is None:
        return resolve_error

    delivery["delivery_phone"] = _collab("resolve_order_delivery_phone")(delivery.get("delivery_phone"), req_obj.user_id, req_obj.channel)
    await _collab("_remember_basket")(resolved_items, delivery)
    if not await basket_current_fn():
        return _reject_order_outcome(req_obj, "CHECKOUT_STATE_CHANGED")
    return await _submit_and_finalize_legacy_order(req_obj, resolved_items, delivery)
