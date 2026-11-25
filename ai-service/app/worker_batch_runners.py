"""WhatsApp batch pipeline execution and shared message classification helpers."""
from __future__ import annotations

import asyncio
import base64
from dataclasses import dataclass, field
import datetime
import json
import logging
import os
from typing import Any, Dict, List, Optional, Tuple

import httpx

from app.config import ALLOWED_MEDIA_TYPES
from app.customer_messages import sanitize_customer_message
from app.metrics import CHAT_DEAD_LETTER_LENGTH
from app.worker_instagram_runner import execute_instagram_batch

log = logging.getLogger(__name__)

DEAD_LETTER_KEY = os.getenv("CHAT_DEAD_KEY", "chat:dead")
AI_BATCH_MAX_SOURCE_MESSAGES = 50
CHAT_LOCK_TIMEOUT_SECONDS = int(os.getenv("CHAT_LOCK_TIMEOUT_SECONDS", "90"))
AI_INFERENCE_TIMEOUT_SECONDS = float(os.getenv("AI_INFERENCE_TIMEOUT_SECONDS", "75"))
AI_INFERENCE_DEADLINE_SECONDS = float(os.getenv("AI_INFERENCE_DEADLINE_SECONDS", "70"))
DISPATCH_HTTP_TIMEOUT_SECONDS = float(os.getenv("DISPATCH_HTTP_TIMEOUT_SECONDS", "20.0"))

TAKEOVER_PHRASE = "سمح ليا، غادي نحولك لواحد من فريقنا باش يخدمك بشكل أفضل. لحظة من فضلك."

ESCALATION_KEYWORDS = (
    "بغيت نهضر", "عيطو ليا", "مشكل", "غلط", "ما خدمتش", "إرجاع",
    "مول محال", "مول المحل", "صاحب المحل", "صاحب لمحل", "بغيت نهضر مع شي حد", "عطني الإدارة", "شي حد",
)
HOT_LEAD_KEYWORDS = (
    "شحال", "الثمن", "التوصيل", "كيفاش ندفع", "واش كاين", "بغيت نشري", "صيفط", "صيفطو",
    "كوموند", "طلب", "شري", "نخري", "متوفر", "سعر", "بشحال", "تمن", "المقاس", "طاي", "عندكم",
    "bchhal", "bch7al", "taman", "thaman", "prix", "twa9it", "livraison", "livre", "sifto",
    "sifth", "siftoha", "bghit", "bghite", "dispo", "disponible", "comond", "comande", "commande",
    "commander", "nchri", "techri", "andkom", "3andkom", "taille", "achiri", "ashiri", "pantalon",
    "veste", "chaussure", "nike", "tshirt", "size", "color", "lon",
)

_MEDIA_FALLBACK_PREVIEW = {"audio": "[رسالة صوتية]", "image": "[صورة]"}


def classify_message(message: str) -> str:
    if not message:
        return "AI_HANDLING"
    if any(keyword in message for keyword in ESCALATION_KEYWORDS):
        return "REQUIRES_ATTENTION"
    if any(keyword in message for keyword in HOT_LEAD_KEYWORDS):
        return "HOT_LEAD"
    return "AI_HANDLING"


def priority_delta(status: str) -> int:
    if status == "REQUIRES_ATTENTION":
        return 50
    if status == "HOT_LEAD":
        return 20
    return 0


@dataclass
class WhatsAppBatchContext:
    seller_id: str
    sender_phone: str
    customer_name: Optional[str]
    preview_text: str
    combined_status: str
    combined_delta: int
    last_msg: Any
    last_created_at: str
    last_effective_msg_id: str
    conversation: Dict[str, Any] = field(default_factory=dict)


@dataclass
class ResolvedReplyMedia:
    agent_reply: str
    media_url: Optional[str]
    media_type: Optional[str]


@dataclass(frozen=True)
class DlqFailureRecord:
    raw_messages: List[str]
    error_text: str
    correlation_id: Optional[str] = None


def _deserialize_batch_messages(worker: Any, raw_messages: List[str]) -> List[Any]:
    from app.main import BufferedMessage
    from app.conversation_intent import message_order_key

    messages: List[BufferedMessage] = []
    for raw_msg in raw_messages:
        try:
            text = raw_msg.decode("utf-8") if isinstance(raw_msg, bytes) else raw_msg
            messages.append(BufferedMessage.model_validate_json(text))
        except Exception:
            log.error("event=chat_buffer_deserialization result=INVALID_ENVELOPE")
    if not messages:
        return []
    messages.sort(key=message_order_key)
    bindings = {(m.seller_id, worker._conversation_lane(m.channel, m.conversation_id, m.sender_phone)) for m in messages}
    if len(bindings) != 1:
        log.error("event=chat_batch result=MIXED_CONVERSATION_BINDING")
        return []
    return messages


def _format_utc_iso(timestamp: float) -> str:
    return datetime.datetime.fromtimestamp(timestamp, datetime.timezone.utc).isoformat().replace("+00:00", "Z")


async def _log_whatsapp_batch_messages(worker: Any, messages: List[Any]) -> None:
    log_tasks = [
        worker._log_customer_message_to_gateway(
            seller_id=msg.seller_id,
            sender_phone=msg.sender_phone,
            content=msg.content or _MEDIA_FALLBACK_PREVIEW.get(msg.type, ""),
            message_id=msg.message_id,
            created_at=_format_utc_iso(msg.timestamp),
        )
        for msg in messages
    ]
    if not log_tasks:
        return
    try:
        log.info("Logging %d customer messages in parallel for batch.", len(log_tasks))
        await asyncio.gather(*log_tasks, return_exceptions=True)
    except Exception as exc:
        log.error("Error during parallel message logging: %s", exc)


async def _send_media_fallback(worker: Any, msg: Any) -> None:
    extra = {"source_message": msg} if msg.ai_epoch is not None else {}
    await worker._send_fallback_reply(msg.seller_id, msg.sender_phone, msg.type, msg.message_id, **extra)


def _attach_downloaded_media(msg: Any, media_bytes: bytes, media_mimetype: str) -> Any:
    resolved_mime = msg.mimetype or media_mimetype if media_mimetype == "application/octet-stream" else media_mimetype
    encoded = base64.b64encode(media_bytes).decode("utf-8")
    if msg.type == "audio":
        return msg.model_copy(update={"audio_base64": encoded, "mimetype": resolved_mime or "audio/ogg; codecs=opus"})
    return msg.model_copy(update={"image_base64": encoded, "mimetype": resolved_mime or "image/jpeg"})


async def _handle_media_download_exception(worker: Any, msg: Any, exc: Exception) -> Tuple[Optional[Any], bool]:
    if isinstance(exc, httpx.HTTPStatusError):
        status_code = exc.response.status_code if exc.response is not None else None
        if status_code == 404:
            log.warning("Media not found (404 HTTPStatusError) for seller=%s. Falling back gracefully — message forwarded without attachment.", msg.seller_id)
            return msg.model_copy(update={"audio_base64": None, "image_base64": None}), True
        log.error("Failed to download %s for batch processing (HTTP %s): %s", msg.type, status_code, exc)
    elif "404" in str(exc):
        log.warning("Media not found (404 string matched) for seller=%s. Falling back gracefully — message forwarded without attachment. Error: %s", msg.seller_id, exc)
        return msg.model_copy(update={"audio_base64": None, "image_base64": None}), True
    else:
        log.error("Failed to download %s for batch processing: %s", msg.type, exc)
    await _send_media_fallback(worker, msg)
    return None, False


async def _process_single_media_item(worker: Any, msg: Any, download_fn: Any) -> Tuple[Optional[Any], bool]:
    if msg.type not in {"audio", "image"}:
        return msg, True
    if not msg.message_json:
        log.warning("%s message missing media keys in batch", msg.type.title())
        await _send_media_fallback(worker, msg)
        return None, False
    try:
        log.info("Downloading %s for batch processing, seller=%s", msg.type, msg.seller_id)
        media_bytes, media_mimetype = await asyncio.wait_for(download_fn(msg.seller_id, msg.message_json), timeout=30.0)
        return _attach_downloaded_media(msg, media_bytes, media_mimetype), True
    except Exception as exc:
        return await _handle_media_download_exception(worker, msg, exc)


async def _download_batch_media(worker: Any, messages: List[Any]) -> List[Any]:
    from app.main import download_media_from_evolution

    kept: List[Any] = []
    for msg in messages:
        processed, keep = await _process_single_media_item(worker, msg, download_media_from_evolution)
        if keep and processed is not None:
            kept.append(processed)
    return kept


def _classify_batch_status(non_skipped: List[Any]) -> str:
    combined_status = "AI_HANDLING"
    for msg in non_skipped:
        status = classify_message(msg.content)
        if status == "REQUIRES_ATTENTION":
            return status
        if status == "HOT_LEAD":
            combined_status = status
    return combined_status


def _build_whatsapp_context(messages: List[Any], non_skipped: List[Any]) -> WhatsAppBatchContext:
    first = messages[0]
    customer_name = next((m.customer_name for m in messages if m.customer_name), None)
    preview_parts = [m.content if m.type == "text" else _MEDIA_FALLBACK_PREVIEW.get(m.type, "") for m in non_skipped]
    combined_status = _classify_batch_status(non_skipped)
    last_msg = non_skipped[-1]
    return WhatsAppBatchContext(
        seller_id=first.seller_id,
        sender_phone=first.sender_phone,
        customer_name=customer_name,
        preview_text=" ".join(part for part in preview_parts if part)[:200],
        combined_status=combined_status,
        combined_delta=priority_delta(combined_status),
        last_msg=last_msg,
        last_created_at=_format_utc_iso(last_msg.timestamp),
        last_effective_msg_id=last_msg.message_id,
    )


@dataclass(frozen=True)
class SingleTurnContext:
    custom_prompt: str
    conv_id: Optional[str]
    customer_context: Any


def _build_single_whatsapp_request(msg: Any, ctx: WhatsAppBatchContext, turn_ctx: SingleTurnContext):
    from app.main import ChatRequest

    return ChatRequest(
        seller_id=msg.seller_id,
        user_id=msg.sender_phone,
        message=msg.content,
        custom_prompt=turn_ctx.custom_prompt,
        audio_base64=msg.audio_base64,
        audio_mimetype=msg.mimetype if msg.type == "audio" else None,
        image_base64=msg.image_base64,
        image_mimetype=msg.mimetype if msg.type == "image" else None,
        persist_history=True,
        conversation_id=turn_ctx.conv_id,
        message_id=ctx.last_effective_msg_id,
        customer_context=turn_ctx.customer_context,
        ai_epoch=msg.ai_epoch,
        source_timestamp=msg.timestamp,
    )


async def _generate_whatsapp_ai_reply(
    worker: Any,
    non_skipped: List[Any],
    ctx: WhatsAppBatchContext,
    deadline: Optional[float],
) -> Dict[str, Any]:
    from app.customer_context import build_customer_context
    from app.main import chat_with_agent, chat_with_agent_batch

    custom_prompt = await worker._fetch_custom_prompt(ctx.seller_id)
    conv_id = str(ctx.conversation.get("id")) if ctx.conversation and ctx.conversation.get("id") else None
    customer_context = build_customer_context(ctx.seller_id, conv_id, "WHATSAPP", ctx.conversation)
    if len(non_skipped) == 1:
        turn_ctx = SingleTurnContext(custom_prompt=custom_prompt, conv_id=conv_id, customer_context=customer_context)
        chat_req = _build_single_whatsapp_request(non_skipped[0], ctx, turn_ctx)
        return await asyncio.wait_for(chat_with_agent(chat_req, deadline=deadline), timeout=AI_INFERENCE_TIMEOUT_SECONDS)
    return await asyncio.wait_for(
        chat_with_agent_batch(
            messages=non_skipped,
            seller_id=ctx.seller_id,
            user_id=ctx.sender_phone,
            custom_prompt=custom_prompt,
            deadline=deadline,
            conversation_id=conv_id,
            customer_context=customer_context,
        ),
        timeout=AI_INFERENCE_TIMEOUT_SECONDS,
    )


def _infer_media_type_from_url(media_url: str) -> str:
    lowered = media_url.lower()
    if lowered.endswith(".pdf"):
        return "document"
    if any(lowered.endswith(ext) for ext in (".mp4", ".mov", ".avi", ".webm")):
        return "video"
    if any(lowered.endswith(ext) for ext in (".mp3", ".ogg", ".wav", ".m4a", ".aac")):
        return "audio"
    return "image"


def _parse_json_fallback_reply(agent_reply: Any, media_url: Optional[str], media_type: Optional[str]) -> ResolvedReplyMedia:
    if media_url or not isinstance(agent_reply, str):
        return ResolvedReplyMedia(agent_reply=agent_reply, media_url=media_url, media_type=media_type)
    stripped = agent_reply.strip()
    if not stripped.startswith(("{", "```")):
        return ResolvedReplyMedia(agent_reply=agent_reply, media_url=media_url, media_type=media_type)
    from app.main import parse_agent_reply

    parsed_text, _pid, parsed_url, parsed_type = parse_agent_reply(agent_reply)
    resolved_text = parsed_text or agent_reply
    if parsed_url:
        return ResolvedReplyMedia(agent_reply=resolved_text, media_url=parsed_url, media_type=parsed_type)
    return ResolvedReplyMedia(agent_reply=resolved_text, media_url=media_url, media_type=media_type)


def _resolve_reply_media(ai_data: Dict[str, Any]) -> ResolvedReplyMedia:
    agent_reply = ai_data.get("agent_reply")
    if not agent_reply:
        raise Exception("Empty reply from AI service")
    resolved = _parse_json_fallback_reply(agent_reply, ai_data.get("media_url"), ai_data.get("media_type"))
    if resolved.media_url:
        normalized = (resolved.media_type or "").strip().lower()
        resolved.media_type = normalized if normalized in ALLOWED_MEDIA_TYPES else _infer_media_type_from_url(resolved.media_url)
    return resolved


async def _sync_handoff_if_needed(worker: Any, ctx: WhatsAppBatchContext, ai_data: Dict[str, Any], agent_reply: str) -> bool:
    escalation_notice = ai_data.get("escalation_notice") is True
    if TAKEOVER_PHRASE not in agent_reply:
        return escalation_notice
    log.info("AI Agent triggered textual human handoff for user=%s. Overriding status to REQUIRES_ATTENTION.", ctx.sender_phone)
    try:
        await worker._upsert_conversation(
            seller_id=ctx.seller_id,
            sender_phone=ctx.sender_phone,
            customer_name=ctx.customer_name,
            last_message=ctx.preview_text,
            status="REQUIRES_ATTENTION",
            delta=50,
            record_history=False,
            message_id=ctx.last_effective_msg_id,
            created_at=ctx.last_created_at,
        )
    except Exception as sync_err:
        log.error("Failed to update database status to REQUIRES_ATTENTION during handoff: %s", sync_err)
    return True


async def _post_whatsapp_reply(worker: Any, reply_payload: Dict[str, Any], ai_data: Dict[str, Any], degraded: bool) -> None:
    url = f"{worker._gateway_base_url()}/api/internal/chat/send-reply"
    try:
        sb_resp = await worker._post(url, json=reply_payload, timeout=DISPATCH_HTTP_TIMEOUT_SECONDS)
        sb_resp.raise_for_status()
        if degraded:
            worker._trace_fallback_dispatch(ai_data.get("request_id"), "WHATSAPP", worker._fallback_dispatch_result(sb_resp), ai_data.get("failure_category"))
    except httpx.HTTPStatusError as http_err:
        if degraded:
            worker._trace_fallback_dispatch(ai_data.get("request_id"), "WHATSAPP", "UNKNOWN", ai_data.get("failure_category"))
        log.warning("WHATSAPP_REPLY_DISPATCH result=UNKNOWN status=%s", http_err.response.status_code)
    except Exception as net_err:
        if degraded:
            worker._trace_fallback_dispatch(ai_data.get("request_id"), "WHATSAPP", "UNKNOWN", ai_data.get("failure_category"))
            return
        log.warning("WHATSAPP_REPLY_DISPATCH result=UNKNOWN reason=%s", type(net_err).__name__)


def _gateway_media_fanout(result: Dict[str, Any]) -> bool:
    from app.product_media_policy import uses_gateway_media_fanout
    return uses_gateway_media_fanout(result)


def _gateway_media_fields(result: Dict[str, Any]) -> Dict[str, Any]:
    if not _gateway_media_fanout(result):
        return {}
    fields: Dict[str, Any] = {"mediaMode": result.get("media_mode")}
    if result.get("focused_product_id"):
        fields["productId"] = result.get("focused_product_id")
    browse_ids = result.get("browse_product_ids") or []
    if browse_ids:
        fields["browseProductIds"] = browse_ids
    return fields


def _build_whatsapp_reply_payload(
    worker: Any,
    ctx: WhatsAppBatchContext,
    ai_data: Dict[str, Any],
    media_state: ResolvedReplyMedia,
) -> Dict[str, Any]:
    degraded = ai_data.get("generation_outcome") == "DEGRADED"
    return {
        "sellerId": ctx.seller_id,
        "phone": ctx.sender_phone,
        "agentReply": sanitize_customer_message(media_state.agent_reply),
        "mediaUrl": None if _gateway_media_fanout(ai_data) else media_state.media_url,
        "mediaType": None if _gateway_media_fanout(ai_data) else media_state.media_type,
        **_gateway_media_fields(ai_data),
        "sourceMessageId": ctx.last_effective_msg_id,
        "escalationNotice": False,
        "generationOutcome": ai_data.get("generation_outcome", "SUCCESS"),
        "failureCategory": ai_data.get("failure_category") if degraded else None,
        **worker._whatsapp_epoch_payload(ctx.last_msg),
    }


async def _dispatch_whatsapp_reply(
    worker: Any,
    ctx: WhatsAppBatchContext,
    ai_data: Dict[str, Any],
    media_state: ResolvedReplyMedia,
) -> None:
    escalation_notice = await _sync_handoff_if_needed(worker, ctx, ai_data, media_state.agent_reply)
    degraded = ai_data.get("generation_outcome") == "DEGRADED"
    reply_payload = _build_whatsapp_reply_payload(worker, ctx, ai_data, media_state)
    reply_payload["escalationNotice"] = escalation_notice
    if degraded:
        worker._trace_fallback_dispatch(ai_data.get("request_id"), "WHATSAPP", "STARTED", ai_data.get("failure_category"))
    else:
        log.info("Sending batch reply to Spring Boot")
    await _post_whatsapp_reply(worker, reply_payload, ai_data, degraded)


def _log_dlq_write_error(failure: DlqFailureRecord, dlq_err: Exception) -> None:
    if failure.correlation_id is None and failure.error_text == "WORKER_DEADLINE_EXCEEDED":
        log.error("AI_WORKER_DLQ_FAILED channel=WHATSAPP reason=DLQ_UNAVAILABLE")
        return
    log.error("Failed to write batch failure to DLQ: %s", dlq_err)


async def _record_whatsapp_dlq(worker: Any, ctx: WhatsAppBatchContext, failure: DlqFailureRecord) -> None:
    dlq_payload: Dict[str, str] = {
        "seller_id": ctx.seller_id,
        "sender_phone": ctx.sender_phone,
        "batch_size": str(len(failure.raw_messages)),
        "raw_messages": json.dumps(failure.raw_messages),
        "final_error": failure.error_text,
        "failed_at": str(asyncio.get_event_loop().time()),
    }
    if failure.correlation_id is not None:
        dlq_payload["correlation_id"] = failure.correlation_id
    try:
        await worker.redis.xadd(DEAD_LETTER_KEY, dlq_payload, maxlen=10000, approximate=True)
        if failure.correlation_id is not None:
            CHAT_DEAD_LETTER_LENGTH.set(float(await worker.redis.xlen(DEAD_LETTER_KEY)))
    except Exception as dlq_err:
        _log_dlq_write_error(failure, dlq_err)


async def _record_dlq_and_sync(worker: Any, ctx: WhatsAppBatchContext, failure: DlqFailureRecord) -> None:
    await _record_whatsapp_dlq(worker, ctx, failure)
    await worker._sync_terminal_failure(ctx.seller_id, ctx.sender_phone)


async def _handle_whatsapp_batch_exception(
    worker: Any,
    ctx: WhatsAppBatchContext,
    raw_messages: List[str],
    exc: Exception,
) -> None:
    from app.main import (
        GeminiDailyQuotaExceededError,
        GeminiMaxQuotaExhaustedError,
        GeminiServerUnavailableError,
        InferenceEngineError,
        ProviderGenerationError,
    )

    if isinstance(exc, ProviderGenerationError):
        await worker._sync_terminal_failure(ctx.seller_id, ctx.sender_phone)
        return
    if isinstance(exc, (GeminiDailyQuotaExceededError, GeminiMaxQuotaExhaustedError, GeminiServerUnavailableError)):
        log.warning("AI_LEGACY_PROVIDER_FAILURE channel=WHATSAPP result=FAILED reason=UNTYPED_PROVIDER_EXCEPTION")
        await worker._sync_terminal_failure(ctx.seller_id, ctx.sender_phone)
        return
    if isinstance(exc, InferenceEngineError):
        log.error("Inference terminal failure for %s/%s [Correlation ID: %s]: %s", ctx.seller_id, ctx.sender_phone, exc.correlation_id, exc)
        await _record_dlq_and_sync(worker, ctx, DlqFailureRecord(raw_messages, str(exc), correlation_id=exc.correlation_id))
        return
    if isinstance(exc, (asyncio.TimeoutError, TimeoutError)):
        log.error("AI_WORKER_FAILURE channel=WHATSAPP result=FAILED reason=WORKER_DEADLINE_EXCEEDED")
        await _record_dlq_and_sync(worker, ctx, DlqFailureRecord(raw_messages, "WORKER_DEADLINE_EXCEEDED"))
        return
    log.error("Batch execution failed: %s", exc, exc_info=True)
    await _record_dlq_and_sync(worker, ctx, DlqFailureRecord(raw_messages, str(exc)))


def _should_abort_after_upsert(ctx: WhatsAppBatchContext, worker: Any, conversation: Dict[str, Any]) -> bool:
    if worker._is_upsert_skipped(conversation):
        log.info("Seller was deleted; skipping AI batch seller=%s user=%s", ctx.seller_id, ctx.sender_phone)
        return True
    if conversation.get("status") in ("HUMAN_TAKEN", "REQUIRES_ATTENTION", "RESOLVED"):
        log.info("Conversation status is %s; aborting batch AI call for seller=%s, user=%s", conversation.get("status"), ctx.seller_id, ctx.sender_phone)
        return True
    return False


async def _run_whatsapp_pipeline(worker: Any, ctx: WhatsAppBatchContext, non_skipped: List[Any], deadline: Optional[float]) -> None:
    conversation = await worker._upsert_conversation(
        seller_id=ctx.seller_id,
        sender_phone=ctx.sender_phone,
        customer_name=ctx.customer_name,
        last_message=ctx.preview_text,
        status=ctx.combined_status,
        delta=ctx.combined_delta,
        record_history=False,
        message_id=ctx.last_effective_msg_id,
        created_at=ctx.last_created_at,
    )
    if _should_abort_after_upsert(ctx, worker, conversation):
        return
    ctx.conversation = conversation
    if not await worker._whatsapp_epoch_current(non_skipped):
        lane = worker._conversation_lane("WHATSAPP", ctx.last_msg.conversation_id, ctx.sender_phone)
        worker._trace_debounce(ctx.seller_id, lane, "STALE_AI_EPOCH")
        return
    ai_data = await _generate_whatsapp_ai_reply(worker, non_skipped, ctx, deadline)
    media_state = _resolve_reply_media(ai_data)
    await _dispatch_whatsapp_reply(worker, ctx, ai_data, media_state)


async def _dispatch_instagram_bursts(worker: Any, messages: List[Any]) -> None:
    for offset in range(0, len(messages), AI_BATCH_MAX_SOURCE_MESSAGES):
        turn_deadline = worker._now() + min(AI_INFERENCE_DEADLINE_SECONDS, max(1.0, CHAT_LOCK_TIMEOUT_SECONDS - 5.0))
        await worker._execute_instagram_batch(messages[offset:offset + AI_BATCH_MAX_SOURCE_MESSAGES], turn_deadline)


async def execute_batch(worker: Any, raw_messages: List[str], deadline: Optional[float] = None) -> None:
    if not raw_messages:
        return
    messages = _deserialize_batch_messages(worker, raw_messages)
    if not messages:
        return
    if any(message.channel == "INSTAGRAM" for message in messages):
        await _dispatch_instagram_bursts(worker, messages)
        return

    await _log_whatsapp_batch_messages(worker, messages)
    non_skipped = await _download_batch_media(worker, messages)
    if not non_skipped:
        log.warning("All %d message(s) in batch for seller=%s user=%s were skipped due to media errors.", len(messages), messages[0].seller_id, messages[0].sender_phone)
        return

    ctx = _build_whatsapp_context(messages, non_skipped)
    try:
        await _run_whatsapp_pipeline(worker, ctx, non_skipped, deadline)
    except Exception as exc:
        await _handle_whatsapp_batch_exception(worker, ctx, raw_messages, exc)


__all__ = [
    "AI_BATCH_MAX_SOURCE_MESSAGES",
    "AI_INFERENCE_DEADLINE_SECONDS",
    "AI_INFERENCE_TIMEOUT_SECONDS",
    "CHAT_LOCK_TIMEOUT_SECONDS",
    "DEAD_LETTER_KEY",
    "ESCALATION_KEYWORDS",
    "HOT_LEAD_KEYWORDS",
    "classify_message",
    "execute_batch",
    "execute_instagram_batch",
    "priority_delta",
]
