"""Stream message validation, envelope parsing, and atomic Redis Lua buffer ingestion."""
from __future__ import annotations

from dataclasses import dataclass
import datetime
import hashlib
import logging
import os
import time
from typing import Any, Dict, Optional, Tuple
import uuid

log = logging.getLogger(__name__)

STREAM_KEY = os.getenv("CHAT_STREAM_KEY", "chat:events")
GROUP_NAME = os.getenv("CHAT_GROUP", "chat-group")
DEDUP_TTL_SECONDS = 3600
MESSAGE_DEBOUNCE_SECONDS = int(os.getenv("MESSAGE_DEBOUNCE_SECONDS", "7"))
BUFFER_TTL = max(70, MESSAGE_DEBOUNCE_SECONDS * 10)
TIMER_TTL = MESSAGE_DEBOUNCE_SECONDS * 2
GUARDIAN_SET = "smarttijara:active_buffers"

LUA_EXTEND_LOCK = """
-- KEYS[1] = lock_key
-- ARGV[1] = lock_token
-- ARGV[2] = extend_ms
if redis.call("get", KEYS[1]) == ARGV[1] then
    return redis.call("pexpire", KEYS[1], ARGV[2])
else
    return 0
end
"""

LUA_RELEASE_LOCK = """
-- KEYS[1] = lock_key
-- ARGV[1] = lock_token
if redis.call("get", KEYS[1]) == ARGV[1] then
    return redis.call("del", KEYS[1])
else
    return 0
end
"""

LUA_ATOMIC_FLUSH = """
-- KEYS[1] = timer_key        "timer:{seller_id}:{user_id}"
-- KEYS[2] = buffer_key       "buffer:{seller_id}:{user_id}"
-- KEYS[3] = guardian_set     "smarttijara:active_buffers"
-- ARGV[1] = expected_ts      string timestamp that spawned this task;
--                            pass "" to bypass timer check (force-flush)
-- Returns: [] if mismatch/empty, otherwise array of JSON strings

local stored = redis.call('GET', KEYS[1])
if ARGV[1] ~= "" and stored ~= ARGV[1] then return {} end
local msgs = redis.call('LRANGE', KEYS[2], 0, -1)
if #msgs == 0 then return {} end
redis.call('DEL', KEYS[1], KEYS[2])
redis.call('SREM', KEYS[3], KEYS[2])
return msgs
"""

LUA_BUFFER_ADD = """
-- KEYS[1] = buffer_key       "buffer:{seller_id}:{user_id}"
-- KEYS[2] = dedup_key        "chat:processed:{message_id}"
-- KEYS[3] = guardian_set     "smarttijara:active_buffers"
-- KEYS[4] = timer_key (sliding debounce generation)
-- KEYS[5] = optional WhatsApp conversation epoch key
-- ARGV[4] = timer generation; ARGV[5] = timer TTL
-- ARGV[1] = message_json     serialized BufferedMessage
-- ARGV[2] = buffer_ttl       string(int): BUFFER_TTL
-- ARGV[3] = dedup_ttl        "3600"
-- Returns: -1 if duplicate, otherwise LLEN after push

if KEYS[5] ~= '' and ARGV[6] ~= '' then
    local epoch = redis.call('GET', KEYS[5]) or '0'
    if epoch ~= ARGV[6] then return -2 end
end

local existing = redis.call('GET', KEYS[2])
if existing then return -1 end
redis.call('SET', KEYS[2], '1', 'EX', tonumber(ARGV[3]))
redis.call('RPUSH', KEYS[1], ARGV[1])
redis.call('SET', KEYS[4], ARGV[4], 'EX', tonumber(ARGV[5]))
redis.call('EXPIRE', KEYS[1], tonumber(ARGV[2]))
redis.call('SADD', KEYS[3], KEYS[1])
redis.call('EXPIRE', KEYS[3], tonumber(ARGV[2]) * 5)
return redis.call('LLEN', KEYS[1])
"""


@dataclass
class ParsedStreamEnvelope:
    channel: str
    seller_id: Optional[str]
    sender_phone: Optional[str]
    message_type: str
    message_text: str
    conversation_id: Optional[uuid.UUID] = None
    integration_id: Optional[uuid.UUID] = None
    participant_id: Optional[str] = None
    request_id: Optional[uuid.UUID] = None
    source_kind: Optional[str] = None


def _validate_participant_id(participant_id: Optional[str]) -> str:
    if not participant_id:
        raise ValueError("Invalid participant identifier")
    if not participant_id.isascii() or not participant_id.isdigit():
        raise ValueError("Invalid participant identifier")
    if len(participant_id) > 80:
        raise ValueError("Invalid participant identifier")
    return participant_id


def _normalize_instagram_source_kind(worker: Any, data: Dict[str, str]) -> Optional[str]:
    from app.instagram_source_policy import KINDS

    supplied_kind = worker._stream_value(data, "source_kind", "sourceKind")
    if not supplied_kind:
        return None
    return supplied_kind if supplied_kind in KINDS else "UNKNOWN_EVENT"


def _parse_instagram_envelope(worker: Any, data: Dict[str, str], base: ParsedStreamEnvelope) -> Optional[ParsedStreamEnvelope]:
    try:
        seller_id = str(uuid.UUID(base.seller_id or ""))
        conversation_id = uuid.UUID(worker._stream_value(data, "conversation_id", "conversationId"))
        integration_id = uuid.UUID(worker._stream_value(data, "integration_id", "integrationId"))
        request_id = uuid.UUID(worker._stream_value(data, "request_id", "requestId"))
        participant_id = _validate_participant_id(worker._stream_value(data, "external_participant_id", "externalParticipantId"))
    except (ValueError, TypeError, AttributeError):
        log.warning("event=instagram_ai_dispatch result=INVALID_ENVELOPE")
        return None
    return ParsedStreamEnvelope(
        channel="INSTAGRAM",
        seller_id=seller_id,
        sender_phone=f"INSTAGRAM:{conversation_id}",
        message_type=base.message_type if base.message_type == "text" else "unsupported",
        message_text=data.get("text", base.message_text),
        conversation_id=conversation_id,
        integration_id=integration_id,
        participant_id=participant_id,
        request_id=request_id,
        source_kind=_normalize_instagram_source_kind(worker, data),
    )


def _parse_whatsapp_envelope(worker: Any, data: Dict[str, str], base: ParsedStreamEnvelope) -> Optional[ParsedStreamEnvelope]:
    raw_conversation = worker._stream_value(data, "conversation_id", "conversationId")
    if not raw_conversation:
        return base
    try:
        base.conversation_id = uuid.UUID(raw_conversation)
    except (ValueError, TypeError, AttributeError):
        log.warning("event=chat_dispatch result=INVALID_CONVERSATION")
        return None
    return base


def _validate_message_type_and_content(msg_id: str, env: ParsedStreamEnvelope) -> bool:
    if env.message_type == "text" and not env.message_text:
        log.warning("Text message without text msg_id=%s", msg_id)
        return False
    allowed = {"text", "audio", "image", "unsupported"} if env.channel == "INSTAGRAM" else {"text", "audio", "image"}
    if env.message_type not in allowed:
        log.warning("Unsupported message_type=%s msg_id=%s", env.message_type, msg_id)
        return False
    return True


def _envelope_is_processable(msg_id: str, env: ParsedStreamEnvelope) -> bool:
    if not env.seller_id or not env.sender_phone:
        log.warning("Invalid chat message msg_id=%s, missing fields.", msg_id)
        return False
    return _validate_message_type_and_content(msg_id, env)


def _parse_stream_envelope(worker: Any, msg_id: str, data: Dict[str, str]) -> Optional[ParsedStreamEnvelope]:
    channel = worker._stream_value(data, "channel", "channel") or "WHATSAPP"
    base = ParsedStreamEnvelope(
        channel=channel,
        seller_id=worker._stream_value(data, "seller_id", "sellerId"),
        sender_phone=worker._stream_value(data, "sender_phone", "senderPhone"),
        message_type=worker._stream_value(data, "message_type", "messageType") or "text",
        message_text=worker._stream_value(data, "message_text", "messageText") or "",
    )
    parsers = {"INSTAGRAM": _parse_instagram_envelope, "WHATSAPP": _parse_whatsapp_envelope}
    parser = parsers.get(channel)
    parsed = parser(worker, data, base) if parser else None
    if parsed is None:
        return None
    return parsed if _envelope_is_processable(msg_id, parsed) else None


def _parse_iso_timestamp(source_timestamp: str) -> float:
    occurred_at = datetime.datetime.fromisoformat(source_timestamp.replace("Z", "+00:00"))
    if occurred_at.tzinfo is None:
        occurred_at = occurred_at.replace(tzinfo=datetime.timezone.utc)
    return occurred_at.timestamp()


def _parse_instagram_timestamp(source_timestamp: Any) -> float:
    if isinstance(source_timestamp, str) and "T" in source_timestamp:
        return _parse_iso_timestamp(source_timestamp)
    numeric = float(source_timestamp)
    return numeric / 1000.0 if numeric > 100000000000 else numeric


def _resolve_message_timestamp(channel: str, msg_id: str, data: Dict[str, str]) -> float:
    try:
        if channel == "INSTAGRAM":
            return _parse_instagram_timestamp(data.get("timestamp", msg_id.split("-")[0]))
        return int(msg_id.split("-")[0]) / 1000.0
    except Exception:
        return time.time()


def _build_buffered_message(worker: Any, msg_id: str, data: Dict[str, str], env: ParsedStreamEnvelope):
    from app.main import BufferedMessage

    message_id = worker._stream_value(data, "message_id", "messageId") or msg_id
    return BufferedMessage(
        type=env.message_type,
        content=env.message_text,
        timestamp=_resolve_message_timestamp(env.channel, msg_id, data),
        stream_id=msg_id,
        seller_id=env.seller_id,
        sender_phone=env.sender_phone,
        message_id=message_id,
        audio_base64=None,
        image_base64=None,
        mimetype=worker._stream_value(data, "mimetype", "mimetype"),
        media_key=worker._stream_value(data, "media_key", "mediaKey"),
        message_json=worker._stream_value(data, "message_json", "messageJson"),
        customer_name=worker._stream_value(data, "customer_name", "customerName"),
        channel=env.channel,
        conversation_id=env.conversation_id,
        integration_id=env.integration_id,
        external_participant_id=env.participant_id,
        request_id=env.request_id,
        ai_epoch=worker._parse_ai_epoch(data) if env.channel == "WHATSAPP" else None,
        source_kind=env.source_kind,
    )


def _buffer_keys_for_message(worker: Any, buffered_msg: Any) -> Tuple[str, str, str, str, str]:
    lane = worker._conversation_lane(buffered_msg.channel, buffered_msg.conversation_id, buffered_msg.sender_phone)
    digest = hashlib.sha256(buffered_msg.message_id.encode("utf-8")).hexdigest()
    dedup_key = f"chat:processed:WHATSAPP:{buffered_msg.seller_id}:{digest}"
    if buffered_msg.channel == "INSTAGRAM":
        dedup_key = f"chat:processed:INSTAGRAM:{buffered_msg.seller_id}:{buffered_msg.conversation_id}:{digest}"
    buffer_key = f"buffer:{buffered_msg.seller_id}:{lane}"
    timer_key = f"timer:{buffered_msg.seller_id}:{lane}"
    epoch_key = ""
    if buffered_msg.channel == "WHATSAPP" and buffered_msg.conversation_id:
        epoch_key = f"chat:epoch:{buffered_msg.seller_id}:WHATSAPP:{buffered_msg.conversation_id}"
    return lane, dedup_key, buffer_key, timer_key, epoch_key


def _trace_buffer_unavailable(worker: Any, buffered_msg: Any, lane: str) -> None:
    if buffered_msg.channel == "INSTAGRAM":
        worker._trace_instagram(buffered_msg.request_id, "AI_DISPATCH", "BUFFER_UNAVAILABLE")
        return
    worker._trace_debounce(buffered_msg.seller_id, lane, "BUFFER_UNAVAILABLE")


async def _push_to_redis_buffer(worker: Any, buffered_msg: Any, keys: Tuple[str, str, str, str, str], timer_gen: str) -> int:
    lane, dedup_key, buffer_key, timer_key, epoch_key = keys
    epoch_arg = str(buffered_msg.ai_epoch) if buffered_msg.ai_epoch is not None else ""
    try:
        return await worker.redis.eval(
            LUA_BUFFER_ADD, 5, buffer_key, dedup_key, GUARDIAN_SET, timer_key, epoch_key,
            buffered_msg.model_dump_json(), str(BUFFER_TTL), str(DEDUP_TTL_SECONDS),
            timer_gen, str(TIMER_TTL), epoch_arg,
        )
    except Exception:
        _trace_buffer_unavailable(worker, buffered_msg, lane)
        # Redis admission owns deduplication and the quiet window. Bypassing it would send immediately.
        raise RuntimeError("BUFFER_UNAVAILABLE") from None


def _trace_rejected_buffer_push(worker: Any, buffered_msg: Any, lane: str, llen: int) -> None:
    if buffered_msg.channel == "INSTAGRAM":
        worker._trace_instagram(buffered_msg.request_id, "AI_DISPATCH", "DUPLICATE")
        return
    worker._trace_debounce(buffered_msg.seller_id, lane, "DUPLICATE" if llen == -1 else "STALE_AI_EPOCH")


async def _ack_safely(worker: Any, msg_id: str) -> bool:
    try:
        await worker.redis.xack(STREAM_KEY, GROUP_NAME, msg_id)
        return True
    except Exception as exc:
        log.error("Failed to XACK buffered chat message msg_id=%s: %s. Dedup key remains for safe retry.", msg_id, exc)
        return False


async def process_single_stream_message(worker: Any, msg_id: str, data: Dict[str, str]) -> None:
    env = _parse_stream_envelope(worker, msg_id, data)
    if env is None:
        await worker.redis.xack(STREAM_KEY, GROUP_NAME, msg_id)
        return

    buffered_msg = _build_buffered_message(worker, msg_id, data, env)
    if env.channel == "INSTAGRAM" and not await worker._admit_instagram_source(buffered_msg):
        await worker.redis.xack(STREAM_KEY, GROUP_NAME, msg_id)
        return

    keys = _buffer_keys_for_message(worker, buffered_msg)
    lane = keys[0]
    timer_generation = str(uuid.uuid4())
    llen = await _push_to_redis_buffer(worker, buffered_msg, keys, timer_generation)
    if llen in (-1, -2):
        _trace_rejected_buffer_push(worker, buffered_msg, lane, llen)
        await worker.redis.xack(STREAM_KEY, GROUP_NAME, msg_id)
        return

    if not await _ack_safely(worker, msg_id):
        return

    worker._trace_debounce(env.seller_id, lane, "DEBOUNCE_STARTED" if llen == 1 else "DEBOUNCE_EXTENDED", llen)
    worker._spawn_debounce_task(env.seller_id, lane, timer_generation)
