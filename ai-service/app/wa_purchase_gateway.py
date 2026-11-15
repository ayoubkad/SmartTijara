"""WhatsApp Gateway purchase API transport, context hydration, review, quoting, and safe summary."""
from __future__ import annotations

import asyncio
from contextvars import ContextVar
import sys
from typing import Any, Optional

import httpx

from app.checkout_context import gateway_failure_outcome, gateway_json, order_outcome
from app.order_gateway import prepare_order_items
from app.trusted_basket import render_basket_summary, validate_gateway_quote
from app.whatsapp_purchase import canonical_summary, quote_items, review_sources, source_identity, verified_context

_pending_basket_session: ContextVar[Any] = ContextVar("pending_basket_session", default=None)

_DELIVERY_GATEWAY_MAP = {
    "delivery_name": "deliveryName",
    "delivery_phone": "deliveryPhone",
    "city": "shippingCity",
    "address": "shippingAddress",
}
_GATEWAY_TO_DELIVERY_MAP = {target: source for source, target in _DELIVERY_GATEWAY_MAP.items()}
_MISSING_DELIVERY_LABELS = (
    ("delivery_name", "الاسم الكامل"),
    ("city", "المدينة"),
    ("address", "العنوان"),
    ("delivery_phone", "رقم الهاتف"),
)
_CONNECT_FAILURES = (httpx.ConnectError, httpx.ConnectTimeout, httpx.PoolTimeout)
_TERMINAL_BASKET_STATUSES = frozenset({"UNKNOWN", "CANCELLED", "COMPLETED"})
_ACTIVE_QUOTE_STATUSES = frozenset({"QUOTED", "APPROVED"})
_EXPIRED_QUOTE_REPLY = "سالات صلاحية هاد السلة. شنو المنتجات اللي بغيتي باش نوجد ليك طلبية جديدة؟"
_DEFAULT_BASKET_PROMPT = "شنو المنتجات اللي بغيتي، وشحال من وحدة من كل منتج؟"


def _collab(name: str, deps: Any = None) -> Any:
    if deps is not None and hasattr(deps, name):
        return getattr(deps, name)
    main_mod = sys.modules.get("app.main")
    if main_mod is not None:
        if hasattr(main_mod, name):
            return getattr(main_mod, name)
    raise AttributeError(f"Collaborator {name!r} is unavailable")


def current_session() -> Any:
    return _pending_basket_session.get()


def current_basket_state() -> Optional[dict[str, Any]]:
    session = current_session()
    return session.turn.state if session is not None else None


def current_purchase_context() -> Optional[dict[str, Any]]:
    return getattr(current_session(), "purchase_context", None)


def _has_writable_session(session: Any) -> bool:
    if session is None or not session.turn.enabled:
        return False
    return bool(session.turn.writable)


def _is_active_quote_status(context: Any) -> bool:
    return isinstance(context, dict) and context.get("status") in _ACTIVE_QUOTE_STATUSES


def is_basket_uncertain() -> bool:
    session = current_session()
    if session is None:
        return False
    if session.turn.reason == "CACHE_UNAVAILABLE":
        return True
    return (session.turn.state or {}).get("status") == "UNKNOWN"


async def is_basket_current() -> bool:
    session = current_session()
    if session is None:
        return True
    if session.turn.reason == "CACHE_UNAVAILABLE":
        return False
    if not session.turn.enabled:
        return True
    if not session.turn.writable:
        return False
    if (session.turn.state or {}).get("status") in _TERMINAL_BASKET_STATUSES:
        return False
    return await session.store.current(session.turn)


async def close_basket_status(status: str) -> bool:
    session = current_session()
    if session is None or not session.turn.enabled:
        return False
    session.turn = await session.store.close(session.turn, status)
    return session.turn.writable


async def shield_submit_order(awaitable: Any, deps: Any = None) -> Any:
    try:
        return await awaitable
    except asyncio.CancelledError:
        _collab("_trace_pipeline", deps)(
            "AI_ORDER_OUTCOME_UNKNOWN", result="AMBIGUOUS", reason="CALL_CANCELLED", tool_name="submit_order"
        )
        try:
            await asyncio.shield(asyncio.wait_for(close_basket_status("UNKNOWN"), timeout=0.25))
        except (Exception, asyncio.CancelledError):
            pass
        raise


def _parse_error_body(response: httpx.Response) -> Any:
    try:
        return gateway_json(response)
    except (ValueError, TypeError):
        return None


def _should_capture_http_error(session: Any, action: str, category: str) -> bool:
    if session is None:
        return False
    return action == "quote" or category != "BUSINESS_REJECTION"


def _record_purchase_http_error(action: str, response: httpx.Response, session: Any, deps: Any) -> None:
    category, reason = gateway_failure_outcome(response.status_code, _parse_error_body(response))
    _collab("_trace_pipeline", deps)(
        "WA_PURCHASE_REJECTED",
        result=category,
        reason=reason or "INVALID_RESPONSE",
        tool_name=action,
        provider_http_status=response.status_code,
    )
    if _should_capture_http_error(session, action, category):
        session.purchase_error = order_outcome(category, reason, channel="WHATSAPP")


def _record_purchase_transport_error(action: str, failure: Exception, session: Any, deps: Any) -> None:
    is_transient = action == "context" or isinstance(failure, _CONNECT_FAILURES)
    category = "TRANSIENT_FAILURE" if is_transient else "AMBIGUOUS"
    if session is not None:
        session.purchase_error = order_outcome(category, channel="WHATSAPP")
    _collab("_trace_pipeline", deps)("WA_PURCHASE_REJECTED", result=category, reason="NO_VALID_RESPONSE", tool_name=action)


async def call_purchase_api(action: str, req: Any, deps: Any = None, **values: Any) -> Optional[dict[str, Any]]:
    identity = source_identity(req)
    if identity is None:
        return None
    session = current_session()
    base_url = _collab("get_gateway_internal_base_url", deps)()
    url = f"{base_url}/api/internal/conversations/whatsapp/purchase/{action}"
    try:
        response = await _collab("http_post", deps)(url, json={**identity, **values}, timeout=5.0)
        if response.status_code != 200:
            _record_purchase_http_error(action, response, session, deps)
            return None
        return verified_context(gateway_json(response), identity)
    except (httpx.HTTPError, ValueError, TypeError) as failure:
        _record_purchase_transport_error(action, failure, session, deps)
        return None


def _can_load_purchase(req: Any, session: Any) -> bool:
    if req.channel != "WHATSAPP" or session is None:
        return False
    if session.turn.reason == "CACHE_UNAVAILABLE":
        return False
    return not session.turn.enabled or bool(session.turn.writable)


def _is_active_quoted_basket(state: dict[str, Any]) -> bool:
    return state.get("status") == "ACTIVE" and state.get("quote") is not None


def _should_reconcile_expired_quote(state: dict[str, Any], context: dict[str, Any]) -> bool:
    if not _is_active_quoted_basket(state):
        return False
    if context.get("status") == "CANCELLED":
        return state.get("purchase_id") == context.get("purchaseId")
    return context.get("status") == "NONE" and context.get("reason") == "PURCHASE_EXPIRED"


def _turn_message_identifiers(req: Any) -> set[Any]:
    fragments = getattr(req, "message_fragments", None)
    if fragments:
        return {fragment.message_id for fragment in fragments}
    return {getattr(req, "message_id", None)}


def _attach_turn_sources(req: Any, context: dict[str, Any]) -> None:
    identifiers = _turn_message_identifiers(req)
    turn_sources = [row for row in context["sources"] if row["messageId"] in identifiers]
    context["turnSources"] = turn_sources or [context["source"]]


def _extract_gateway_delivery(context: dict[str, Any]) -> dict[str, Any]:
    raw_delivery = context.get("delivery")
    if not isinstance(raw_delivery, dict):
        return {}
    return {target: raw_delivery.get(source) for source, target in _GATEWAY_TO_DELIVERY_MAP.items()}


async def _hydrate_empty_turn_from_quote(session: Any, context: Optional[dict[str, Any]]) -> None:
    if not _has_writable_session(session) or not _is_active_quote_status(context):
        return
    if (current_basket_state() or {}).get("status") != "EMPTY":
        return
    session.turn = await session.store.set_selection(session.turn, quote_items(context), _extract_gateway_delivery(context))
    session.turn = await session.store.bind_quote(session.turn, context)


async def load_whatsapp_purchase(req: Any, deps: Any = None) -> None:
    session = current_session()
    if not _can_load_purchase(req, session):
        return
    session.purchase_context = await call_purchase_api("context", req, deps=deps)
    context = session.purchase_context
    if context is not None:
        if _should_reconcile_expired_quote(current_basket_state() or {}, context):
            await close_basket_status("EMPTY")
        _attach_turn_sources(req, context)
    await _hydrate_empty_turn_from_quote(session, context)


async def _review_single_source(req: Any, context: dict[str, Any], source: dict[str, Any], meta: dict[str, Any]) -> Optional[dict[str, Any]]:
    turn_sources = context.get("turnSources", context["sources"])
    before = context["status"]
    updated = await call_purchase_api(
        "review",
        req,
        deps=meta["deps"],
        purchaseId=context["purchaseId"],
        fingerprint=context["fingerprint"],
        decision=meta["decision"],
        reviewSourceMessageId=source["messageId"],
    )
    seq = source.get("sequence")
    _collab("_trace_pipeline", meta["deps"])(
        "WA_PURCHASE_REVIEW",
        decision=meta["decision"],
        state_before=before,
        state_after=updated["status"] if updated is not None else "UNAVAILABLE",
        source_sequence=seq if type(seq) is int else "UNKNOWN",
    )
    if updated is not None:
        updated["turnSources"] = turn_sources
    return updated


async def _apply_review_decisions(req: Any, context: dict[str, Any], decisions: list[str], deps: Any) -> None:
    for source, decision in zip(context["sources"], decisions):
        context = await _review_single_source(req, context, source, {"decision": decision, "deps": deps})
        current_session().purchase_context = context
        if context is None:
            return
        if context["status"] == "CANCELLED":
            await close_basket_status("CANCELLED")
            return


async def review_whatsapp_purchase(req: Any, deadline: Optional[float], deps: Any = None) -> None:
    context = current_purchase_context()
    if not _is_active_quote_status(context):
        return
    decisions = await review_sources(context, invoke=_collab("call_gemini_with_retry", deps), deadline=deadline)
    if decisions is None:
        _collab("_trace_pipeline", deps)("WA_PURCHASE_REVIEW", decision="INVALID_RESPONSE", state_before=context["status"], state_after="UNAVAILABLE")
        current_session().purchase_context = None
        return
    await _apply_review_decisions(req, context, decisions, deps)


async def _can_quote_purchase(session: Any) -> bool:
    if not _has_writable_session(session):
        return False
    if current_purchase_context() is None:
        return False
    return await is_basket_current()


def _active_quote_purchase_id(previous_context: dict[str, Any]) -> Optional[str]:
    if _is_active_quote_status(previous_context):
        return previous_context.get("purchaseId")
    return None


def _has_valid_quote_payload(context: dict[str, Any], items: list[dict[str, Any]]) -> bool:
    return validate_gateway_quote(context, selected_items=items) is not None and canonical_summary(context) is not None


async def _bind_valid_quote(
    session: Any, context: Optional[dict[str, Any]], items: list[dict[str, Any]]
) -> Optional[dict[str, Any]]:
    if not _is_active_quote_status(context):
        session.purchase_context = context
        return None
    if not _has_valid_quote_payload(context, items):
        session.purchase_context = None
        return None
    session.turn = await session.store.bind_quote(session.turn, context)
    session.purchase_context = context if session.turn.writable else None
    return session.purchase_context


async def quote_whatsapp_purchase(
    req: Any, items: list[dict[str, Any]], delivery: dict[str, Any], deps: Any = None
) -> Optional[dict[str, Any]]:
    session = current_session()
    if not await _can_quote_purchase(session):
        return None
    session.purchase_error = None
    prepared, reason = prepare_order_items(items, {"product_id": None, "product_name": None, "quantity": 1, "agreed_unit_price": None})
    if reason:
        return None
    purchase_id = _active_quote_purchase_id(current_purchase_context())
    delivery_fields = {target: delivery.get(source) for source, target in _DELIVERY_GATEWAY_MAP.items()}
    context = await call_purchase_api("quote", req, deps=deps, purchaseId=purchase_id, items=prepared, **delivery_fields)
    return await _bind_valid_quote(session, context, items)


def _is_expired_inactive_context(context: Any, state: dict[str, Any]) -> bool:
    if not isinstance(context, dict) or state.get("status") == "ACTIVE":
        return False
    return context.get("status") == "NONE" and context.get("reason") == "PURCHASE_EXPIRED"


def _is_valid_approved_context(context: Any) -> bool:
    if not isinstance(context, dict) or context.get("status") != "APPROVED":
        return False
    return validate_gateway_quote(context) is not None


def _missing_delivery_labels(delivery: dict[str, Any]) -> list[str]:
    return [label for field, label in _MISSING_DELIVERY_LABELS if not isinstance(delivery.get(field), str) or not delivery[field].strip()]


def _format_approved_basket_summary(context: dict[str, Any], delivery: dict[str, Any], include_basket: bool) -> str:
    missing = _missing_delivery_labels(delivery)
    reply = "مزيان، تأكدات ليا السلة ديالك."
    if missing:
        reply += "\n\nباقي ليا غير هاد المعلومات باش نكمل الطلبية:\n" + "\n".join("• " + label for label in missing)
    if include_basket:
        rendered = render_basket_summary(context, request_approval=False, maximum_bytes=4000)
        if rendered:
            reply = rendered + "\n\n" + reply
    return reply


def render_safe_whatsapp_summary(context: Optional[dict[str, Any]] = None, *, include_basket: bool = False) -> str:
    active_context = context or current_purchase_context()
    state = current_basket_state() or {}
    if _is_expired_inactive_context(active_context, state):
        return _EXPIRED_QUOTE_REPLY
    if _is_valid_approved_context(active_context):
        return _format_approved_basket_summary(active_context, state.get("delivery", {}), include_basket)
    return canonical_summary(active_context) or _DEFAULT_BASKET_PROMPT
