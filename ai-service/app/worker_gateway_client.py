"""Gateway HTTP client, auth header injection, and state-sync helpers for ChatWorker."""
from __future__ import annotations

from dataclasses import dataclass
import json
import logging
import os
from typing import Any, Dict, Optional

import httpx

from app.internal_security import (
    _inject_internal_auth_headers as _shared_inject_internal_auth_headers,
    get_gateway_internal_base_url,
    get_gateway_internal_headers,
)

log = logging.getLogger(__name__)

INTERNAL_HTTP_TIMEOUT_SECONDS = float(os.getenv("INTERNAL_HTTP_TIMEOUT_SECONDS", "5.0"))
DISPATCH_HTTP_TIMEOUT_SECONDS = float(os.getenv("DISPATCH_HTTP_TIMEOUT_SECONDS", "20.0"))
UPSERT_SKIP_REASON_SELLER_DELETED = "SELLER_DELETED"
MAX_PENDING_SYNC_RETRIES = int(os.getenv("PENDING_SYNC_MAX_RETRIES", "5"))


@dataclass(frozen=True)
class ConversationUpsertPayload:
    seller_id: str
    sender_phone: str
    customer_name: Optional[str]
    last_message: str
    status: str
    delta: int
    record_history: bool = True
    message_id: Optional[str] = None
    created_at: Optional[str] = None


@dataclass(frozen=True)
class CustomerMessageLogPayload:
    seller_id: str
    sender_phone: str
    content: str
    message_id: str
    created_at: str


@dataclass(frozen=True)
class FallbackReplyRequest:
    seller_id: str
    sender_phone: str
    message_type: str = "audio"
    source_message_id: Optional[str] = None
    source_message: Any = None


@dataclass(frozen=True)
class ManagedErrorReplyRequest:
    seller_id: str
    sender_phone: str
    source_message_id: Optional[str] = None
    source_message: Any = None


@dataclass(frozen=True)
class InstagramTurnFailureRequest:
    message: Any
    request_id: Any
    reason: str


@dataclass(frozen=True)
class SyncRetryContext:
    sync_json: str
    sync_data: Dict[str, object]
    pending_sync_set: str
    error: Exception


def gateway_base_url() -> str:
    return get_gateway_internal_base_url()


def inject_gateway_auth_headers(url: str, kwargs: dict, *, base_url: Optional[str] = None) -> dict:
    resolved_base = (base_url if base_url is not None else gateway_base_url()).rstrip("/")
    return _shared_inject_internal_auth_headers(url, kwargs, base_url=resolved_base)


def is_upsert_skipped(result: Dict[str, object]) -> bool:
    return result.get("skipped") is True


def is_permanent_upsert_failure(exc: BaseException) -> bool:
    if not isinstance(exc, httpx.HTTPStatusError) or exc.response is None:
        return False
    if exc.response.status_code in (204, 404):
        return True
    body = (exc.response.text or "")[:300].lower()
    return "seller" in body and "not found" in body


async def log_customer_message_to_gateway(worker: Any, payload: CustomerMessageLogPayload) -> None:
    log_url = f"{worker._gateway_base_url()}/api/internal/chat/log-message"
    body = {
        "sellerId": payload.seller_id,
        "phone": payload.sender_phone,
        "role": "CUSTOMER",
        "content": payload.content,
        "messageId": payload.message_id,
        "createdAt": payload.created_at,
        "source": "AI_WORKER",
    }
    response = await worker._post(log_url, json=body, timeout=INTERNAL_HTTP_TIMEOUT_SECONDS)
    response.raise_for_status()


async def upsert_conversation(worker: Any, payload: ConversationUpsertPayload) -> Dict[str, object]:
    upsert_url = f"{worker._gateway_base_url()}/api/internal/conversations/upsert"
    body = {
        "sellerId": payload.seller_id,
        "customerPhone": payload.sender_phone,
        "customerName": payload.customer_name,
        "lastMessage": payload.last_message,
        "lastMessageRole": "CUSTOMER",
        "status": payload.status,
        "priorityDelta": payload.delta,
        "recordHistory": payload.record_history,
        "messageId": payload.message_id,
        "createdAt": payload.created_at,
    }
    response = await worker._put(upsert_url, json=body, timeout=INTERNAL_HTTP_TIMEOUT_SECONDS)
    response.raise_for_status()
    if response.status_code == 204 or not response.content:
        log.info("Upsert skipped (seller deleted) seller=%s user=%s", payload.seller_id, payload.sender_phone)
        return {"skipped": True, "reason": UPSERT_SKIP_REASON_SELLER_DELETED}
    return response.json()


async def send_managed_error_reply(worker: Any, req: ManagedErrorReplyRequest) -> None:
    await worker._sync_terminal_failure(req.seller_id, req.sender_phone)
    spring_boot_url = f"{worker._gateway_base_url()}/api/internal/chat/send-reply"
    fallback_text = "سمح ليا بزاف، وقع مشكل تقني فهاد اللحظة. حاول مرة أخرى من بعد شوية."
    epoch_fields = worker._whatsapp_epoch_payload(req.source_message) if req.source_message is not None else {}
    reply_payload = {
        "sellerId": req.seller_id,
        "phone": req.sender_phone,
        "agentReply": fallback_text,
        "sourceMessageId": req.source_message_id,
        "escalationNotice": True,
        **epoch_fields,
    }
    try:
        response = await worker._post(spring_boot_url, json=reply_payload, timeout=DISPATCH_HTTP_TIMEOUT_SECONDS)
        response.raise_for_status()
    except Exception as sb_err:
        # A failed/ambiguous dispatch is not a sent AI history entry.
        log.error("event=whatsapp_managed_notice_dispatch result=FAILED error_type=%s", type(sb_err).__name__)


async def send_fallback_reply(worker: Any, req: FallbackReplyRequest) -> None:
    spring_boot_url = f"{worker._gateway_base_url()}/api/internal/chat/send-reply"
    fallback_text = (
        "سمح ليا خويا، ما قدرتش نشوف الصورة ديالك مزيان. تقدر تكتب ليا شنو بغيتي نعاونك فيه؟"
        if req.message_type == "image"
        else "سمح ليا خويا، ما قدرتش نسمع الرسالة الصوتية ديالك مزيان. تقدر تكتب ليا الرسالة ديالك؟"
    )
    epoch_fields = worker._whatsapp_epoch_payload(req.source_message) if req.source_message is not None else {}
    reply_payload = {
        "sellerId": req.seller_id,
        "phone": req.sender_phone,
        "agentReply": fallback_text,
        "sourceMessageId": req.source_message_id,
        **epoch_fields,
    }
    try:
        await worker._post(spring_boot_url, json=reply_payload, timeout=DISPATCH_HTTP_TIMEOUT_SECONDS)
    except Exception as exc:
        log.error("Failed to send fallback reply: %s", exc)


async def sync_terminal_failure(
    worker: Any,
    seller_id: str,
    sender_phone: str,
    pending_sync_set: str,
) -> None:
    sync_payload = {
        "seller_id": seller_id,
        "sender_phone": sender_phone,
        "last_message": "⚠️ فشل الرد الآلي - يتطلب تدخل بشري",
        "status": "REQUIRES_ATTENTION",
        "delta": 10,
        "retry_count": 0,
    }
    try:
        result = await worker._upsert_conversation(
            seller_id=seller_id,
            sender_phone=sender_phone,
            customer_name=None,
            last_message=sync_payload["last_message"],
            status=sync_payload["status"],
            delta=sync_payload["delta"],
            record_history=False,
        )
        if worker._is_upsert_skipped(result):
            log.info("Terminal state sync skipped (seller deleted) seller=%s user=%s", seller_id, sender_phone)
    except Exception as state_err:
        log.error("Failed to sync conversation state to REQUIRES_ATTENTION: %s. Writing to fallback set.", state_err)
        await _persist_pending_sync(worker, pending_sync_set, sync_payload)


async def _persist_pending_sync(worker: Any, pending_sync_set: str, sync_payload: Dict[str, object]) -> None:
    try:
        await worker.redis.sadd(pending_sync_set, json.dumps(sync_payload))
    except Exception as redis_err:
        log.error("CRITICAL: Failed to write fallback sync to Redis: %s", redis_err)


async def _decode_pending_sync(worker: Any, sync_json: str, pending_sync_set: str) -> Optional[Dict[str, object]]:
    try:
        return json.loads(sync_json)
    except json.JSONDecodeError as decode_err:
        log.error("Guardian: invalid pending sync payload, dropping: %s", decode_err)
        await worker.redis.srem(pending_sync_set, sync_json)
        return None


async def schedule_pending_sync_retry(worker: Any, ctx: SyncRetryContext) -> None:
    retries = int(ctx.sync_data.get("retry_count", 0))
    await worker.redis.srem(ctx.pending_sync_set, ctx.sync_json)
    if retries >= MAX_PENDING_SYNC_RETRIES:
        log.error(
            "Guardian: giving up on pending state sync after %s retries seller=%s phone=%s error=%s",
            MAX_PENDING_SYNC_RETRIES,
            ctx.sync_data.get("seller_id"),
            ctx.sync_data.get("sender_phone"),
            ctx.error,
        )
        return
    ctx.sync_data["retry_count"] = retries + 1
    await worker.redis.sadd(ctx.pending_sync_set, json.dumps(ctx.sync_data))
    log.warning(
        "Guardian: pending state sync retry %s/%s seller=%s phone=%s error=%s",
        retries + 1,
        MAX_PENDING_SYNC_RETRIES,
        ctx.sync_data.get("seller_id"),
        ctx.sync_data.get("sender_phone"),
        ctx.error,
    )


async def replay_pending_sync(worker: Any, sync_json: str, pending_sync_set: str) -> None:
    sync_data = await _decode_pending_sync(worker, sync_json, pending_sync_set)
    if sync_data is None:
        return
    try:
        result = await worker._upsert_conversation(
            seller_id=sync_data["seller_id"],
            sender_phone=sync_data["sender_phone"],
            customer_name=None,
            last_message=sync_data["last_message"],
            status=sync_data["status"],
            delta=sync_data["delta"],
            record_history=False,
        )
        await worker.redis.srem(pending_sync_set, sync_json)
        status_note = "dropped terminal state sync (seller deleted)" if worker._is_upsert_skipped(result) else "Successfully replayed state sync for"
        log.info("Guardian: %s %s/%s", status_note, sync_data["seller_id"], sync_data["sender_phone"])
    except Exception as exc:
        if worker._is_permanent_upsert_failure(exc):
            await worker.redis.srem(pending_sync_set, sync_json)
            log.info(
                "Guardian: dropped terminal state sync (permanent failure) seller=%s phone=%s: %s",
                sync_data.get("seller_id"),
                sync_data.get("sender_phone"),
                exc,
            )
            return
        await worker._schedule_pending_sync_retry(sync_json, sync_data, exc)


def _format_custom_prompt(data: Dict[str, object]) -> str:
    custom_prompt = data.get("customPrompt", "")
    prompt_str = custom_prompt if isinstance(custom_prompt, str) else ""
    max_discount = data.get("maxDiscountPercent")
    if isinstance(max_discount, int) and not isinstance(max_discount, bool):
        clamped = max(0, min(20, max_discount))
        if "[MAX_DISCOUNT_PERCENT:" not in prompt_str:
            prompt_str = f"{prompt_str.rstrip()}\n[MAX_DISCOUNT_PERCENT: {clamped}%]".strip()
    return prompt_str


async def fetch_custom_prompt(worker: Any, seller_id: str) -> str:
    prompt_url = f"{worker._gateway_base_url()}/api/internal/seller/{seller_id}/prompt"
    try:
        response = await worker._get(prompt_url, timeout=INTERNAL_HTTP_TIMEOUT_SECONDS)
        response.raise_for_status()
        data = response.json()
    except Exception:
        log.warning("event=seller_prompt_fetch result=FAILED")
        return ""
    return _format_custom_prompt(data)


async def admit_instagram_source(worker: Any, message: Any) -> bool:
    response = await worker._post(
        f"{worker._gateway_base_url()}/api/internal/conversations/ai-turn/admit",
        json={
            "sellerId": message.seller_id,
            "conversationId": str(message.conversation_id),
            "integrationId": str(message.integration_id),
            "sourceMessageId": message.message_id,
            "requestId": str(message.request_id),
        },
        timeout=INTERNAL_HTTP_TIMEOUT_SECONDS,
    )
    response.raise_for_status()
    admitted = response.json().get("eligible") is True
    worker._trace_instagram(message.request_id, "SOURCE_ADMISSION", "ELIGIBLE" if admitted else "SKIPPED")
    return admitted


async def fail_instagram_turn(worker: Any, req: InstagramTurnFailureRequest) -> None:
    try:
        response = await worker._post(
            f"{worker._gateway_base_url()}/api/internal/conversations/ai-turn/fail",
            json={
                "sellerId": req.message.seller_id,
                "conversationId": str(req.message.conversation_id),
                "sourceMessageId": req.message.message_id,
                "requestId": str(req.request_id),
                "reason": req.reason,
            },
            timeout=INTERNAL_HTTP_TIMEOUT_SECONDS,
        )
        response.raise_for_status()
        worker._trace_instagram(req.request_id, "AI_RESPONSE_GENERATION", req.reason)
    except Exception:
        worker._trace_instagram(req.request_id, "AI_FAILURE_PERSISTENCE", "FAILED")


__all__ = [
    "ConversationUpsertPayload",
    "CustomerMessageLogPayload",
    "DISPATCH_HTTP_TIMEOUT_SECONDS",
    "FallbackReplyRequest",
    "INTERNAL_HTTP_TIMEOUT_SECONDS",
    "InstagramTurnFailureRequest",
    "MAX_PENDING_SYNC_RETRIES",
    "ManagedErrorReplyRequest",
    "SyncRetryContext",
    "UPSERT_SKIP_REASON_SELLER_DELETED",
    "admit_instagram_source",
    "fail_instagram_turn",
    "fetch_custom_prompt",
    "gateway_base_url",
    "get_gateway_internal_headers",
    "inject_gateway_auth_headers",
    "is_permanent_upsert_failure",
    "is_upsert_skipped",
    "log_customer_message_to_gateway",
    "replay_pending_sync",
    "schedule_pending_sync_retry",
    "send_fallback_reply",
    "send_managed_error_reply",
    "sync_terminal_failure",
    "upsert_conversation",
]
