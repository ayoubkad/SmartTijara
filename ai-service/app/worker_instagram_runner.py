"""Instagram authoritative AI turn claim, generation, and dispatch runner."""
from __future__ import annotations

import asyncio
from dataclasses import dataclass
import datetime
import logging
import os
import time
from typing import Any, Dict, List, Optional, Tuple
import uuid

from app.checkout_context import gateway_json
from app.customer_messages import sanitize_customer_message

log = logging.getLogger(__name__)

INTERNAL_HTTP_TIMEOUT_SECONDS = float(os.getenv("INTERNAL_HTTP_TIMEOUT_SECONDS", "5.0"))
DISPATCH_HTTP_TIMEOUT_SECONDS = float(os.getenv("DISPATCH_HTTP_TIMEOUT_SECONDS", "20.0"))
AI_INFERENCE_TIMEOUT_SECONDS = float(os.getenv("AI_INFERENCE_TIMEOUT_SECONDS", "75"))


@dataclass
class InstagramTurnState:
    messages: List[Any]
    message: Any
    request_id: Any
    claim_started: float
    claimed: bool = False
    dispatch_started: bool = False
    degraded: bool = False
    failure_category: Optional[str] = None


@dataclass
class InstagramGenerationOutput:
    request: Any
    result: Dict[str, Any]
    semantic_text: str
    generation_started: float


@dataclass
class InstagramReplyContext:
    request: Any
    message: Any
    request_id: Any
    result: Dict[str, Any]
    reply: str
    receipt: Optional[Dict[str, Any]]
    product_image: Optional[Dict[str, Any]]
    media_proposed: bool
    presentation_truncated: bool


def _compute_instagram_classification(messages: List[Any]) -> str:
    from app.worker_batch_runners import classify_message

    classification = "AI_HANDLING"
    for item in messages:
        if item.source_kind not in (None, "SUPPORTED_TEXT"):
            continue
        current = classify_message(item.content)
        if current == "REQUIRES_ATTENTION":
            return current
        if current == "HOT_LEAD":
            classification = current
    return classification


def _is_valid_instagram_binding(
    conversation: Dict[str, Any],
    message: Any,
    authoritative_ids: List[str],
    source_ids: List[str],
) -> bool:
    if conversation.get("channel") != "INSTAGRAM":
        return False
    if conversation.get("id") != str(message.conversation_id):
        return False
    if conversation.get("integrationId") != str(message.integration_id):
        return False
    if conversation.get("providerExternalId") != message.external_participant_id:
        return False
    if not authoritative_ids or len(authoritative_ids) != len(set(authoritative_ids)):
        return False
    return set(authoritative_ids).issubset(source_ids)


def _validate_instagram_claim_turn(
    turn: Dict[str, Any],
    messages: List[Any],
    source_ids: List[str],
) -> Tuple[Any, Dict[str, Any], List[Dict[str, Any]]]:
    is_batch = len(messages) > 1
    message = messages[0]
    conversation = turn["conversation"]
    sources = turn["messages"] if is_batch else [turn["message"]]
    authoritative_ids = [source["id"] for source in sources]
    if not _is_valid_instagram_binding(conversation, message, authoritative_ids, source_ids):
        raise ValueError("Invalid authoritative conversation binding")
    canonical_id = turn.get("sourceMessageId", authoritative_ids[0])
    if canonical_id not in authoritative_ids:
        raise ValueError("Invalid authoritative batch anchor")
    anchor = next(item for item in messages if item.message_id == canonical_id)
    return anchor, conversation, sources


async def _claim_instagram_turn(
    worker: Any,
    state: InstagramTurnState,
) -> Optional[Tuple[Dict[str, Any], Dict[str, Any], List[Dict[str, Any]]]]:
    is_batch = len(state.messages) > 1
    source_ids = list(dict.fromkeys(item.message_id for item in state.messages))
    claim_payload = {
        "sellerId": state.message.seller_id,
        "conversationId": str(state.message.conversation_id),
        "classification": _compute_instagram_classification(state.messages),
        "sourceMessageIds" if is_batch else "sourceMessageId": source_ids if is_batch else source_ids[0],
    }
    worker._trace_instagram(state.request_id, "AI_BATCH_CLAIM_STARTED", "STARTED")
    endpoint = "claim-batch" if is_batch else "claim"
    response = await worker._post(
        f"{worker._gateway_base_url()}/api/internal/conversations/ai-turn/{endpoint}",
        json=claim_payload,
        timeout=INTERNAL_HTTP_TIMEOUT_SECONDS,
    )
    response.raise_for_status()
    turn = gateway_json(response)
    claimed = turn.get("result") == "CLAIMED"
    elapsed = int((time.monotonic() - state.claim_started) * 1000)
    worker._trace_instagram(turn.get("requestId", state.request_id), "AI_BATCH_CLAIM_COMPLETED", "CLAIMED" if claimed else "SKIPPED", elapsed)
    if not claimed:
        worker._trace_instagram(state.request_id, "AI_ELIGIBILITY", "SKIPPED", elapsed)
        return None
    state.request_id = uuid.UUID(turn["requestId"])
    state.claimed = True
    anchor, conversation, sources = _validate_instagram_claim_turn(turn, state.messages, source_ids)
    state.message = anchor
    worker._trace_instagram(state.request_id, "AI_ELIGIBILITY", "ELIGIBLE")
    return turn, conversation, sources


def _is_eligible_history_item(item: Dict[str, Any], authoritative_ids: set[str], legacy_attachment: str) -> bool:
    if item.get("id") in authoritative_ids:
        return False
    if item.get("content") == legacy_attachment:
        return False
    return item.get("sourceKind") in (None, "SUPPORTED_TEXT")


def _is_novel_intake_row(row: object, recent: set[tuple]) -> bool:
    if not isinstance(row, dict) or row.get("role") != "CUSTOMER":
        return False
    return (row.get("role"), row.get("content"), row.get("createdAt")) not in recent


def _filter_instagram_history(
    turn: Dict[str, Any],
    authoritative_ids: set[str],
) -> Tuple[List[Dict[str, Any]], List[Dict[str, Any]]]:
    from app.instagram_source_policy import LEGACY_ATTACHMENT

    history = [item for item in turn.get("history", []) if _is_eligible_history_item(item, authoritative_ids, LEGACY_ATTACHMENT)]
    recent = {(row.get("role"), row.get("content"), row.get("createdAt")) for row in history[-20:]}
    intake_history = [row for row in (turn.get("checkoutIntakeHistory") or []) if _is_novel_intake_row(row, recent)]
    return history, intake_history


async def _complete_nonsemantic_instagram_turn(worker: Any, state: InstagramTurnState) -> None:
    state.dispatch_started = True
    completed = await worker._post(
        f"{worker._gateway_base_url()}/api/internal/conversations/ai-turn/complete",
        json={
            "sellerId": state.message.seller_id,
            "conversationId": str(state.message.conversation_id),
            "sourceMessageId": state.message.message_id,
            "requestId": str(state.request_id),
            "reason": "NON_SEMANTIC_ONLY",
        },
        timeout=INTERNAL_HTTP_TIMEOUT_SECONDS,
    )
    completed.raise_for_status()
    worker._trace_instagram(state.request_id, "AUXILIARY_EVENT_HANDLED", "IGNORED_SEMANTICALLY")


def _trace_uninterpreted_sources(worker: Any, request_id: Any, batch: Any, result_stage: str) -> None:
    if not batch.uninterpreted_source_count:
        return
    handled_stage = "UNSUPPORTED_MEDIA_HANDLED" if batch.counts["UNSUPPORTED_MEDIA"] else "UNKNOWN_EVENT_HANDLED"
    worker._trace_instagram(request_id, handled_stage, result_stage)


def _should_clarify_instead_of_generate(fragments: List[Any], batch: Any, semantic_text: str) -> bool:
    from app.instagram_source_policy import media_dependent_question

    if not fragments:
        return True
    if not batch.uninterpreted_source_count:
        return False
    return media_dependent_question(semantic_text)


def _build_instagram_fragments(batch: Any) -> List[Any]:
    from app.main import ChatMessageFragment

    return [
        ChatMessageFragment(
            message_id=source["id"],
            content=source["content"],
            timestamp=datetime.datetime.fromisoformat(source["createdAt"].replace("Z", "+00:00")).timestamp(),
        )
        for source in batch.text_sources
    ]


@dataclass(frozen=True)
class InstagramRequestContext:
    turn: Dict[str, Any]
    conversation: Dict[str, Any]
    batch: Any
    history: List[Dict[str, Any]]
    intake_history: List[Dict[str, Any]]
    prompt: str
    fragments: List[Any]


def _build_instagram_chat_request(state: InstagramTurnState, ctx: InstagramRequestContext):
    from app.customer_context import build_customer_context
    from app.main import ChatRequest

    return ChatRequest(
        seller_id=state.message.seller_id,
        user_id=ctx.conversation["providerExternalId"],
        channel="INSTAGRAM",
        conversation_id=str(state.message.conversation_id),
        integration_id=state.message.integration_id,
        message_id=state.message.message_id,
        message=ctx.batch.text_sources[0]["content"],
        message_fragments=ctx.fragments,
        history=ctx.history[-20:],
        custom_prompt=ctx.prompt,
        request_id=state.request_id,
        instagram_uninterpreted_source_count=ctx.batch.uninterpreted_source_count,
        checkout_context=ctx.turn.get("checkoutContext"),
        customer_context=build_customer_context(state.message.seller_id, str(state.message.conversation_id), "INSTAGRAM", ctx.conversation),
        checkout_intake_history=ctx.intake_history,
    )


async def _generate_instagram_result(
    worker: Any,
    state: InstagramTurnState,
    turn_bundle: Tuple[Dict[str, Any], Dict[str, Any], Any],
    deadline: Optional[float],
) -> InstagramGenerationOutput:
    from app.instagram_source_policy import safe_clarification
    from app.main import chat_with_agent

    turn, conversation, batch = turn_bundle
    authoritative_ids = {source["id"] for source in (turn["messages"] if len(state.messages) > 1 else [turn["message"]])}
    history, intake_history = _filter_instagram_history(turn, authoritative_ids)
    prompt_started = time.monotonic()
    prompt = await worker._fetch_custom_prompt(state.message.seller_id)
    worker._trace_instagram(state.request_id, "AI_CONTEXT_SELLER_PROMPT", "COMPLETED", int((time.monotonic() - prompt_started) * 1000))

    generation_started = time.monotonic()
    fragments = _build_instagram_fragments(batch)
    semantic_text = " ".join(source["content"] for source in batch.text_sources)
    if _should_clarify_instead_of_generate(fragments, batch, semantic_text):
        _trace_uninterpreted_sources(worker, state.request_id, batch, "SAFE_CLARIFICATION")
        result = {"agent_reply": safe_clarification(batch.text_sources, history, prompt), "generation_outcome": "SUCCESS", "failure_category": None}
        return InstagramGenerationOutput(request=None, result=result, semantic_text=semantic_text, generation_started=generation_started)

    req_ctx = InstagramRequestContext(
        turn=turn, conversation=conversation, batch=batch, history=history,
        intake_history=intake_history, prompt=prompt, fragments=fragments,
    )
    request = _build_instagram_chat_request(state, req_ctx)
    _trace_uninterpreted_sources(worker, state.request_id, batch, "CONTINUED_WITH_TEXT")
    worker._trace_instagram(state.request_id, "AI_RESPONSE_GENERATION", "STARTED")
    result = await asyncio.wait_for(chat_with_agent(request, deadline=deadline), timeout=AI_INFERENCE_TIMEOUT_SECONDS)
    return InstagramGenerationOutput(request=request, result=result, semantic_text=semantic_text, generation_started=generation_started)


def _build_instagram_reply_payload(ctx: InstagramReplyContext) -> Dict[str, Any]:
    degraded = ctx.result.get("generation_outcome") == "DEGRADED"
    payload: Dict[str, Any] = {
        "sellerId": ctx.message.seller_id,
        "channel": "INSTAGRAM",
        "conversationId": str(ctx.message.conversation_id),
        "sourceMessageId": ctx.message.message_id,
        "requestId": str(ctx.request_id),
        "agentReply": ctx.reply,
        "generationOutcome": ctx.result.get("generation_outcome", "SUCCESS"),
        "failureCategory": ctx.result.get("failure_category") if degraded else None,
    }
    if not degraded and ctx.receipt is not None:
        payload["orderId"] = ctx.receipt["id"]
    elif _gateway_media_fanout(ctx.result):
        payload["mediaMode"] = ctx.result.get("media_mode")
        if ctx.result.get("focused_product_id"):
            payload["productId"] = ctx.result.get("focused_product_id")
        browse_ids = ctx.result.get("browse_product_ids") or []
        if browse_ids:
            payload["browseProductIds"] = browse_ids
    elif ctx.product_image is not None:
        payload.update(ctx.product_image)
    return payload


def _gateway_media_fanout(result: Dict[str, Any]) -> bool:
    from app.product_media_policy import uses_gateway_media_fanout
    return uses_gateway_media_fanout(result)


async def _remember_presented_if_sent(
    ctx: InstagramReplyContext,
    send_response: Any,
    outcome: str,
    degraded: bool,
) -> None:
    from app.instagram_reply import instagram_image_delivery_content

    if degraded or outcome != "SENT":
        return
    if "product_reference" not in ctx.result:
        return
    delivered_img = instagram_image_delivery_content(send_response) if ctx.product_image is not None else None
    if ctx.media_proposed and delivered_img is None:
        return
    from app.main import remember_presented_product

    ref = None if ctx.presentation_truncated else ctx.result["product_reference"]
    await remember_presented_product(ctx.request, ref, delivered_img if ctx.product_image is not None else ctx.reply)


async def _dispatch_instagram_reply(worker: Any, state: InstagramTurnState, ctx: InstagramReplyContext) -> None:
    from app.instagram_reply import instagram_image_not_attempted

    state.degraded = ctx.result.get("generation_outcome") == "DEGRADED"
    state.failure_category = ctx.result.get("failure_category")
    if state.degraded:
        worker._trace_fallback_dispatch(ctx.request_id, "INSTAGRAM", "STARTED", state.failure_category)
    reply_payload = _build_instagram_reply_payload(ctx)
    send_response = await worker._post(
        f"{worker._gateway_base_url()}/api/internal/chat/send-reply",
        json=reply_payload,
        timeout=DISPATCH_HTTP_TIMEOUT_SECONDS,
    )
    send_response.raise_for_status()
    if ctx.product_image is not None and instagram_image_not_attempted(send_response, reply_payload):
        worker._trace_instagram(ctx.request_id, "OUTBOUND_GATEWAY", "NOT_ATTEMPTED")
        return
    outcome = worker._fallback_dispatch_result(send_response)
    if state.degraded:
        worker._trace_fallback_dispatch(ctx.request_id, "INSTAGRAM", outcome, state.failure_category)
    worker._trace_instagram(ctx.request_id, "OUTBOUND_GATEWAY", outcome)
    await _remember_presented_if_sent(ctx, send_response, outcome, state.degraded)


def _has_media_proposal(result: Dict[str, Any]) -> bool:
    return result.get("media_url") is not None or result.get("media_type") is not None


def _bound_reply_text(reply: str) -> Tuple[str, bool]:
    sanitized = sanitize_customer_message(reply)
    truncated = len(sanitized.encode("utf-8")) > 1000
    bounded = sanitized.encode("utf-8")[:1000].decode("utf-8", errors="ignore").strip()
    if not bounded:
        raise ValueError("Empty bounded generated response")
    return bounded, truncated


async def _finalize_instagram_turn(worker: Any, state: InstagramTurnState, output: InstagramGenerationOutput) -> None:
    from app.instagram_reply import image_unavailable_reply, instagram_order_receipt, instagram_product_image

    reply = output.result.get("agent_reply")
    if not isinstance(reply, str) or not reply.strip():
        raise ValueError("Empty generated response")
    if "غادي نحولك لواحد من فريقنا" in reply:
        await worker._fail_instagram_turn(state.message, state.request_id, "AI_HANDOFF")
        return
    receipt = instagram_order_receipt(output.result, state.message.seller_id, str(state.message.conversation_id))
    gateway_media = _gateway_media_fanout(output.result)
    product_image = None if gateway_media or receipt is not None else instagram_product_image(output.result)
    media_proposed = _has_media_proposal(output.result) and not gateway_media
    if media_proposed:
        reply = image_unavailable_reply(output.semantic_text)
    bounded_reply, presentation_truncated = _bound_reply_text(reply)
    outcome = "DEGRADED" if output.result.get("generation_outcome") == "DEGRADED" else "SUCCESS"
    worker._trace_instagram(state.request_id, "AI_RESPONSE_GENERATION", outcome, int((time.monotonic() - output.generation_started) * 1000))
    state.dispatch_started = True
    await _dispatch_instagram_reply(
        worker,
        state,
        InstagramReplyContext(
            request=output.request,
            message=state.message,
            request_id=state.request_id,
            result=output.result,
            reply=bounded_reply,
            receipt=receipt,
            product_image=product_image,
            media_proposed=media_proposed,
            presentation_truncated=presentation_truncated,
        ),
    )


def _trace_outbound_error(worker: Any, state: InstagramTurnState, result: str) -> None:
    worker._trace_instagram(state.request_id, "OUTBOUND_GATEWAY", result)
    if state.degraded:
        worker._trace_fallback_dispatch(state.request_id, "INSTAGRAM", result, state.failure_category)


async def _handle_instagram_timeout(worker: Any, state: InstagramTurnState) -> None:
    if state.dispatch_started:
        _trace_outbound_error(worker, state, "UNKNOWN")
        return
    if state.claimed:
        await worker._fail_instagram_turn(state.message, state.request_id, "AI_TIMEOUT")
        return
    worker._trace_instagram(state.request_id, "AI_ELIGIBILITY", "FAILED")


async def _handle_instagram_failure(worker: Any, state: InstagramTurnState, error: BaseException) -> None:
    from app.main import _model_failure_diagnostic

    category, _status = _model_failure_diagnostic(error)
    worker._trace_instagram(state.request_id, f"AI_FAILURE_{category}", "FAILED")
    if state.dispatch_started:
        _trace_outbound_error(worker, state, "FAILED")
        return
    if state.claimed:
        reason = "AI_TIMEOUT" if category in {"TIMEOUT", "DEADLINE_EXCEEDED"} else "AI_GENERATION_FAILED"
        await worker._fail_instagram_turn(state.message, state.request_id, reason)
        return
    worker._trace_instagram(state.request_id, "AI_ELIGIBILITY", "FAILED")


async def _handle_instagram_batch_error(worker: Any, state: InstagramTurnState, error: BaseException) -> None:
    if isinstance(error, (asyncio.TimeoutError, TimeoutError)):
        await _handle_instagram_timeout(worker, state)
        return
    await _handle_instagram_failure(worker, state, error)


async def execute_instagram_batch(worker: Any, messages: List[Any], deadline: Optional[float]) -> None:
    from app.instagram_source_policy import partition_sources

    state = InstagramTurnState(messages=messages, message=messages[0], request_id=messages[0].request_id, claim_started=time.monotonic())
    try:
        claimed_bundle = await _claim_instagram_turn(worker, state)
        if claimed_bundle is None:
            return
        turn, conversation, sources = claimed_bundle
        batch = partition_sources(sources)
        log.info(
            "event=INSTAGRAM_BATCH_CLASSIFIED request_id=%s total_source_count=%d semantic_text_count=%d supported_media_count=%d unsupported_media_count=%d auxiliary_count=%d unknown_count=%d ignored_count=%d timestamp_ms=%d",
            str(state.request_id), len(sources), len(batch.text_sources), batch.counts["SUPPORTED_MEDIA"],
            batch.counts["UNSUPPORTED_MEDIA"], batch.counts["AUXILIARY_EVENT"],
            batch.counts["UNKNOWN_EVENT"], batch.counts["IGNORED_EVENT"], int(time.time() * 1000),
        )
        if not batch.text_sources and not batch.uninterpreted_source_count:
            await _complete_nonsemantic_instagram_turn(worker, state)
            return
        output = await _generate_instagram_result(worker, state, (turn, conversation, batch), deadline)
        await _finalize_instagram_turn(worker, state, output)
    except Exception as error:
        await _handle_instagram_batch_error(worker, state, error)
