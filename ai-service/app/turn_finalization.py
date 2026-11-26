"""Turn user-content builders, tool/prompt assembly, reply finalization, and Instagram early checkout."""
from __future__ import annotations

import base64
from dataclasses import dataclass
import logging
import sys
from typing import Any, Optional

from google.genai import types

from app.basket_recovery import basket_context
from app.channel_capabilities import OrderToolOutcome, guard_instagram_order_reply, instagram_order_instruction
from app.checkout_context import existing_order_reply, order_outcome, validated_order_receipt
from app.checkout_response_policy import catalog_information_reply, checkout_response_clarification
from app.conversation_intent import fragment_header
from app.turn_tool_runner import _checked_model_response, _private_model_calls
from app.whatsapp_purchase import INTAKE_INSTRUCTION

log = logging.getLogger("app.main")

_BATCH_PREAMBLE_AR = (
    "الزبون أرسل عدة رسائل متتالية ومترابطة. قم بتحليل كافة النقاط والطلبات الواردة في الرسائل أدناه، "
    "وصغ رداً واحداً متكاملاً، متناسقاً، ومحترفاً يغطي كل تفاصيل استفساراته دون تكرار."
)
_BATCH_PREAMBLE_EN = (
    "These are chronological fragments of ONE unfinished customer turn. Preserve message boundaries. "
    "Later quantity fragments or corrections replace earlier quantities for the preceding product intent "
    "(not a separate order). Resolve the final purchase state before selecting a tool; ask if the "
    "product/quantity target is ambiguous."
)
_SINGLE_FRAGMENT_PREAMBLE = (
    "These are chronological fragments of ONE unfinished customer turn. Preserve message boundaries "
    "and answer once. Later corrections replace earlier intent; do not create separate orders for fragments."
)
_HANDOFF_PHRASE = "غادي نحولك لواحد من فريقنا"
_UNSET = object()


@dataclass(frozen=True)
class TurnPromptSpec:
    seller_name: str
    categories_str: str
    in_context_catalog: Optional[str]
    custom_prompt: str
    active_orders_ctx: Optional[str]
    customer_context_str: str
    channel: str
    max_discount_percent: Optional[int]
    checkout_context: dict[str, Any]
    req: Any = None
    history_message_count: int = 0


@dataclass(frozen=True)
class FinalReplyRequest:
    response: Any
    seller_id: str
    user_id: str
    channel: str
    session_key: str
    message_text: str
    available_products: list[dict[str, Any]]
    searched_products: bool
    model_calls: int
    active_orders_ctx: Optional[str]
    history: Any
    custom_prompt: str
    reply_language: Optional[str]
    deadline: Optional[float]
    batch_mode: bool = False


@dataclass(frozen=True)
class InstagramReviewRequest:
    reply_text: str
    product_id: Optional[str]
    media_url: Optional[str]
    media_type: Optional[str]
    available_products: list[dict[str, Any]]
    model_calls: int
    message_text: str
    history: Any
    custom_prompt: str
    reply_language: Optional[str]
    deadline: Optional[float]


def _collab(name: str, default: Any = None) -> Any:
    main_mod = sys.modules.get("app.main")
    if main_mod is not None:
        if hasattr(main_mod, name):
            return getattr(main_mod, name)
    return default


def _build_fragment_user_content(fragments: list[Any], message_text: str) -> tuple[types.Content, str]:
    fragment_parts = [types.Part(text=_SINGLE_FRAGMENT_PREAMBLE)]
    for index, fragment in enumerate(fragments, 1):
        fragment_parts.extend([types.Part(text=fragment_header(fragment, index)), types.Part(text=fragment.content)])
    return types.Content(role="user", parts=fragment_parts), message_text


def _build_single_image_content(req: Any) -> types.Content:
    image_bytes = base64.b64decode(req.image_base64)
    mime = req.image_mimetype or "image/jpeg"
    return types.Content(
        role="user",
        parts=[types.Part(text=req.message or "📷 صورة من الزبون"), types.Part.from_bytes(data=image_bytes, mime_type=mime)],
    )


def _build_single_audio_content(req: Any) -> types.Content:
    audio_bytes = base64.b64decode(req.audio_base64)
    mime = req.audio_mimetype or "audio/ogg; codecs=opus"
    return types.Content(
        role="user",
        parts=[types.Part(text=req.message or "🎤 رسالة صوتية"), types.Part.from_bytes(data=audio_bytes, mime_type=mime)],
    )


def _build_single_user_content(req: Any, message_text: str) -> tuple[types.Content, str]:
    if req.message_fragments:
        return _build_fragment_user_content(req.message_fragments, message_text)
    if req.image_base64:
        return _build_single_image_content(req), "[صورة]"
    if req.audio_base64:
        return _build_single_audio_content(req), "[رسالة صوتية]"
    return types.Content(role="user", parts=[types.Part(text=req.message)]), req.message


def _append_batch_image_part(parts: list[types.Part], msg: Any) -> None:
    img_bytes = base64.b64decode(msg.image_base64)
    parts.append(types.Part(text=msg.content or "📷 صورة من الزبون"))
    parts.append(types.Part.from_bytes(data=img_bytes, mime_type=msg.mimetype or "image/jpeg"))


def _append_batch_audio_part(parts: list[types.Part], msg: Any) -> None:
    aud_bytes = base64.b64decode(msg.audio_base64)
    parts.append(types.Part(text=msg.content or "🎤 رسالة صوتية"))
    parts.append(types.Part.from_bytes(data=aud_bytes, mime_type=msg.mimetype or "audio/ogg; codecs=opus"))


def _append_batch_media_part(parts: list[types.Part], msg: Any) -> None:
    if msg.type == "image" and msg.image_base64:
        _append_batch_image_part(parts, msg)
    elif msg.type == "audio" and msg.audio_base64:
        _append_batch_audio_part(parts, msg)


def _build_batch_user_content(messages: list[Any]) -> tuple[types.Content, str]:
    parts = [types.Part(text=_BATCH_PREAMBLE_AR), types.Part(text=_BATCH_PREAMBLE_EN)]
    combined_text = ""
    for index, msg in enumerate(messages, 1):
        parts.append(types.Part(text=fragment_header(msg, index)))
        if msg.type == "text":
            parts.append(types.Part(text=msg.content))
            combined_text += " " + (msg.content or "")
        else:
            _append_batch_media_part(parts, msg)
    return types.Content(role="user", parts=parts), combined_text


def _build_instagram_turn_tools(is_small_catalog: bool, checkout_context: dict[str, Any]) -> list[Any]:
    amend_tool = _collab("amend_order_tool")
    tools_list = [amend_tool] if is_small_catalog else [_collab("search_store_tool"), amend_tool]
    if checkout_context.get("status") == "READY":
        tools_list.append(_collab("submit_order_tool"))
        _collab("_trace_pipeline")("INSTAGRAM_CHECKOUT_READY", result="ELIGIBLE", tool_name="submit_order")
    else:
        tools_list.append(_collab("prepare_checkout_tool"))
    return tools_list


def _should_include_basket_tool(channel: str) -> bool:
    if channel == "WHATSAPP":
        return True
    return (_collab("_basket_state")() or {}).get("status") == "ACTIVE"


def _build_turn_tools(channel: str, is_small_catalog: bool, checkout_context: dict[str, Any]) -> list[Any]:
    if channel == "INSTAGRAM":
        tools_list = _build_instagram_turn_tools(is_small_catalog, checkout_context)
    else:
        submit_tool = _collab("submit_order_tool")
        amend_tool = _collab("amend_order_tool")
        tools_list = [submit_tool, amend_tool] if is_small_catalog else [_collab("search_store_tool"), submit_tool, amend_tool]

    if _should_include_basket_tool(channel):
        tools_list.append(_collab("whatsapp_basket_tool") if channel == "WHATSAPP" else _collab("update_basket_tool"))
    return tools_list


async def _append_instagram_system_instructions(
    system_instruction: str, channel: str, checkout_context: dict[str, Any], req: Any
) -> str:
    if req is not None and req.instagram_uninterpreted_source_count:
        from app.instagram_source_policy import UNREAD_INSTRUCTION
        system_instruction += "\n\n" + UNREAD_INSTRUCTION
    system_instruction += "\n\n" + instagram_order_instruction(channel, checkout_context)
    if req is not None and req.integration_id:
        system_instruction += (
            "\nFor a final product presentation, set product_id to the exact catalogue UUID "
            "only when one specific product is presented. When presenting multiple alternatives "
            "or no specific product, use null; an ambiguous customer choice requires clarification.\n"
        )
    if req is not None:
        system_instruction += await _collab("presented_product_context")(req)
    return system_instruction


async def _assemble_turn_system_instruction(spec: Any = _UNSET, **kwargs: Any) -> str:
    cfg = spec if isinstance(spec, TurnPromptSpec) else TurnPromptSpec(**kwargs)
    system_instruction = _collab("get_system_prompt")(
        store_name=cfg.seller_name,
        categories=cfg.categories_str,
        currency="MAD",
        in_context_catalog=cfg.in_context_catalog,
        custom_instructions=cfg.custom_prompt,
        active_orders_context=cfg.active_orders_ctx,
        customer_context=cfg.customer_context_str,
        channel=cfg.channel,
        max_discount_percent=cfg.max_discount_percent,
        history_message_count=cfg.history_message_count,
    )
    system_instruction += basket_context(_collab("_basket_state")())
    if cfg.channel == "WHATSAPP":
        return system_instruction + "\n" + INTAKE_INSTRUCTION
    return await _append_instagram_system_instructions(system_instruction, cfg.channel, cfg.checkout_context, cfg.req)


async def _maybe_escalate_handoff(seller_id: str, user_id: str, reply_text: str, *, context_label: str) -> bool:
    if _HANDOFF_PHRASE not in reply_text:
        return False
    log.info(f"🚨 Textual {context_label}handoff detected for merchant={seller_id} user={user_id}. Escalating state.")
    try:
        await _collab("alert_human_intervention")(
            seller_id,
            user_id,
            "TAKEOVER",
            f"AI agent requested manual takeover textually{' inside batch.' if context_label else '.'}",
        )
    except Exception as sync_err:
        log.error(f"Failed to post-escalate via alert_human_intervention: {sync_err}")
    return True


def _exhausted_instagram_reply(req: InstagramReviewRequest) -> tuple[str, Optional[str], Optional[str], Optional[str]]:
    reviewed = catalog_information_reply(
        req.available_products, current_text=req.message_text, history=req.history,
        custom_prompt=req.custom_prompt, reply_language=req.reply_language,
    )
    if reviewed is None:
        clarification = checkout_response_clarification(
            current_text=req.message_text, history=req.history,
            custom_prompt=req.custom_prompt, reply_language=req.reply_language,
        )
        return clarification, None, None, None
    if len(req.available_products) != 1 or str(req.available_products[0].get("id")) != req.product_id:
        return reviewed, None, None, None
    return reviewed, req.product_id, req.media_url, req.media_type


async def _review_instagram_final_reply(
    req: InstagramReviewRequest,
) -> tuple[str, Optional[str], Optional[str], Optional[str]]:
    max_calls = _collab("MAX_CHAT_MODEL_CALLS", 3)
    remaining_calls = max(0, min(max_calls - req.model_calls, max_calls - _private_model_calls.get()))
    if remaining_calls == 0:
        return _exhausted_instagram_reply(req)

    if not await _collab("review_informational_reply")(
        req.reply_text, invoke=_collab("call_gemini_with_retry"), deadline=req.deadline,
        remaining_calls=remaining_calls, current_text=req.message_text, history=req.history,
    ):
        _collab("_trace_pipeline")("AI_CHECKOUT_RESPONSE_BLOCKED", result="NOT_ELIGIBLE")
        clarification = checkout_response_clarification(
            current_text=req.message_text, history=req.history,
            custom_prompt=req.custom_prompt, reply_language=req.reply_language,
        )
        return clarification, None, None, None
    return req.reply_text, req.product_id, req.media_url, req.media_type


def _extract_reply_tuple(response: Any) -> tuple[str, Optional[str], Optional[str], Optional[str]]:
    provider_error_cls = _collab("ProviderGenerationError")
    final_reply = _checked_model_response(response, terminal=True).text
    if not final_reply:
        raise provider_error_cls("INVALID_RESPONSE")
    reply_text, product_id, media_url, media_type = _collab("parse_agent_reply")(final_reply)
    if not reply_text:
        raise provider_error_cls("INVALID_RESPONSE")
    return reply_text, product_id, media_url, media_type


def _apply_instagram_pre_media_guards(
    req: FinalReplyRequest, reply_tuple: tuple[str, Optional[str], Optional[str], Optional[str]]
) -> tuple[tuple[str, Optional[str], Optional[str], Optional[str]], bool, bool]:
    reply_text, product_id, media_url, media_type = reply_tuple
    guarded_reply = guard_instagram_order_reply(
        req.channel, reply_text, req.message_text, req.history, req.custom_prompt, req.reply_language, req.active_orders_ctx
    )
    trusted_reply = guarded_reply != reply_text
    if trusted_reply:
        _collab("_trace_pipeline")("AI_ORDER_CONFIRMATION_BLOCKED", result="NOT_ELIGIBLE")
        reply_text, product_id, media_url, media_type = guarded_reply, None, None, None
    from app.instagram_reply import explicit_image_request
    if not explicit_image_request(req.message_text):
        media_url, media_type = None, None
    proposed_media = media_url is not None or media_type is not None
    return (reply_text, product_id, media_url, media_type), trusted_reply, proposed_media


async def _apply_instagram_post_media_guards(
    req: FinalReplyRequest,
    reply_tuple: tuple[str, Optional[str], Optional[str], Optional[str]],
    trusted_reply: bool,
    proposed_media: bool,
) -> tuple[str, Optional[str], Optional[str], Optional[str]]:
    reply_text, product_id, media_url, media_type = reply_tuple
    if proposed_media and media_url is None:
        from app.instagram_reply import image_unavailable_reply
        reply_text = image_unavailable_reply(req.message_text, req.reply_language)
        product_id = None
        trusted_reply = True
    if not trusted_reply:
        return await _review_instagram_final_reply(
            InstagramReviewRequest(
                reply_text=reply_text,
                product_id=product_id,
                media_url=media_url,
                media_type=media_type,
                available_products=req.available_products,
                model_calls=req.model_calls,
                message_text=req.message_text,
                history=req.history,
                custom_prompt=req.custom_prompt,
                reply_language=req.reply_language,
                deadline=req.deadline,
            )
        )
    return reply_text, product_id, media_url, media_type


def _build_product_reference_extra(
    req: FinalReplyRequest, product_id: Optional[str]
) -> dict[str, Any]:
    if req.channel != "INSTAGRAM":
        return {}
    if not req.searched_products and not product_id:
        return {}
    selected = [product for product in req.available_products if str(product.get("id")) == product_id]
    reference = (
        {"product_id": str(selected[0]["id"]), "product_name": selected[0]["name"]}
        if len(selected) == 1
        else None
    )
    return {"product_reference": reference}


async def _finalize_turn_reply(req: FinalReplyRequest) -> dict[str, Any]:
    reply_tuple = _extract_reply_tuple(req.response)
    trusted_reply = False
    proposed_media = False
    if req.channel == "INSTAGRAM":
        reply_tuple, trusted_reply, proposed_media = _apply_instagram_pre_media_guards(req, reply_tuple)

    reply_text, product_id, media_url, media_type = reply_tuple
    media_url, media_type = _collab("validate_media_url_against_products")(
        media_url=media_url,
        product_id=product_id,
        available_products=req.available_products,
        reply_text=reply_text,
    )

    if req.channel == "INSTAGRAM":
        reply_text, product_id, media_url, media_type = await _apply_instagram_post_media_guards(
            req, (reply_text, product_id, media_url, media_type), trusted_reply, proposed_media
        )

    handoff_notice = (
        await _maybe_escalate_handoff(
            req.seller_id, req.user_id, reply_text, context_label="batch " if req.batch_mode else ""
        )
        if req.channel == "WHATSAPP"
        else False
    )
    from app.product_media_policy import hybrid_media_directive
    model_text = getattr(getattr(req.response, "text", None), "strip", lambda: None)()
    if model_text is None:
        model_text = getattr(req.response, "text", None)
    directive = hybrid_media_directive(req.message_text, product_id, req.available_products, model_text)
    return {
        "agent_reply": reply_text,
        "media_url": media_url,
        "media_type": media_type,
        "session_key": req.session_key,
        **directive,
        **_build_product_reference_extra(req, product_id),
        **({"escalation_notice": True} if handoff_notice else {}),
    }


def _is_awaiting_confirmation_checkout(req: Any, checkout_context: dict[str, Any]) -> bool:
    if req.channel != "INSTAGRAM" or checkout_context.get("status") != "AWAITING_CONFIRMATION":
        return False
    return checkout_context.get("confirmationEligible") is True


def _has_fresh_active_basket(checkout_context: dict[str, Any]) -> bool:
    state = _collab("_basket_state")()
    if not isinstance(state, dict) or state.get("status") != "ACTIVE":
        return False
    if not state.get("items"):
        return False
    return state.get("purchase_id") != checkout_context.get("checkoutId")


def _is_consumed_already_confirmed(checkout_context: dict[str, Any]) -> bool:
    if checkout_context.get("status") != "CONSUMED" or checkout_context.get("reason") != "ALREADY_CONFIRMED":
        return False
    return not _has_fresh_active_basket(checkout_context)


async def _consumed_early_checkout_reply(
    req: Any, checkout_context: dict[str, Any], message_text: str, session_key: str
) -> dict[str, Any]:
    receipt = validated_order_receipt(
        checkout_context.get("receipt"), 200, req.seller_id, req.conversation_id, existing=True, detailed=True
    )
    reply = (
        existing_order_reply(
            receipt, current_text=message_text, history=req.history,
            custom_prompt=req.custom_prompt, reply_language=req.reply_language, channel=req.channel,
        )
        if receipt
        else str(order_outcome(
            "AMBIGUOUS", current_text=message_text, history=req.history,
            custom_prompt=req.custom_prompt, reply_language=req.reply_language,
        ))
    )
    _collab("_trace_pipeline")("ORDER_TOOL_RESULT", result="SUCCESS" if receipt else "AMBIGUOUS", tool_name="submit_order")
    if receipt:
        await _collab("_close_basket")("COMPLETED")
    return {
        "agent_reply": reply,
        "media_url": None,
        "media_type": None,
        "session_key": session_key,
        **({"order_receipt": receipt} if receipt is not None else {}),
    }


async def _finalize_ready_checkout_outcome(req: Any, outcome: Any, command: dict[str, Any], message_text: str) -> Any:
    if not isinstance(outcome, OrderToolOutcome):
        return order_outcome(
            "AMBIGUOUS", current_text=message_text, history=req.history,
            custom_prompt=req.custom_prompt, reply_language=req.reply_language,
        )
    if outcome.outcome == "SUCCESS":
        await _collab("_close_basket")("COMPLETED")
    elif outcome.outcome == "AMBIGUOUS":
        await _collab("_close_basket")("UNKNOWN")
    elif outcome.rejection_code in {"OUT_OF_STOCK", "INSUFFICIENT_STOCK"}:
        delivery = {
            "delivery_name": command["deliveryName"],
            "delivery_phone": command["deliveryPhone"],
            "city": command["shippingCity"],
            "address": command["shippingAddress"],
        }
        return await _collab("_basket_stock_rejection")(
            outcome, command["items"], delivery, current_text=message_text,
            history=req.history, custom_prompt=req.custom_prompt, reply_language=req.reply_language,
        )
    return outcome


async def _submit_ready_instagram_checkout(
    req: Any, checkout_context: dict[str, Any], message_text: str, session_key: str
) -> dict[str, Any]:
    if not await _collab("_basket_current")():
        return {
            "agent_reply": str(order_outcome(
                "BUSINESS_REJECTION", "CHECKOUT_STATE_CHANGED", current_text=message_text,
                history=req.history, custom_prompt=req.custom_prompt, reply_language=req.reply_language,
            )),
            "media_url": None,
            "media_type": None,
            "session_key": session_key,
        }
    command = checkout_context["orderCommand"]
    _collab("_trace_pipeline")("INSTAGRAM_CHECKOUT_READY", result="ELIGIBLE", tool_name="submit_order")
    raw_outcome = await _collab("_submit_basket_order")(_collab("_timed_ai_step")(
        "AI_TOOL_CALL",
        "submit_order",
        _collab("submit_order_to_gateway")(
            seller_id=req.seller_id, conversation_id=req.conversation_id, user_id=req.user_id,
            message_id=req.message_id, delivery_name=command["deliveryName"],
            delivery_phone=command["deliveryPhone"], city=command["shippingCity"],
            address=command["shippingAddress"], items=command["items"], channel=req.channel,
            checkout_id=checkout_context["checkoutId"], request_id=str(req.request_id),
            checkout_command=command, current_text=message_text, history=req.history,
            custom_prompt=req.custom_prompt, reply_language=req.reply_language,
        ),
    ))
    outcome = await _finalize_ready_checkout_outcome(req, raw_outcome, command, message_text)
    return {
        "agent_reply": str(outcome),
        "media_url": None,
        "media_type": None,
        "session_key": session_key,
        **({"order_receipt": outcome.receipt} if outcome.outcome == "SUCCESS" else {}),
    }


async def _handle_instagram_early_checkout(
    req: Any, checkout_context: dict[str, Any], turn_ctx: dict[str, Any]
) -> tuple[Optional[dict[str, Any]], dict[str, Any]]:
    message_text, session_key = turn_ctx["message_text"], turn_ctx["session_key"]
    if _is_awaiting_confirmation_checkout(req, checkout_context):
        reviewed = await _collab("review_checkout_turn")(req, checkout_context, message_text, turn_ctx["deadline"])
        if "agent_reply" in reviewed:
            return {**reviewed, "session_key": session_key}, checkout_context
        checkout_context = reviewed

    if _is_consumed_already_confirmed(checkout_context):
        return await _consumed_early_checkout_reply(req, checkout_context, message_text, session_key), checkout_context
    if req.channel == "INSTAGRAM" and checkout_context.get("status") == "READY":
        return await _submit_ready_instagram_checkout(req, checkout_context, message_text, session_key), checkout_context
    return None, checkout_context
