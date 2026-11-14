from __future__ import annotations
import asyncio
import json
import logging
import os
import time
import traceback
import base64
import httpx
import datetime
import uuid
import socket
import hashlib
from typing import Dict, List, Optional, Tuple, cast

import redis.asyncio as aioredis
from app.config import ALLOWED_MEDIA_TYPES, sanitize_log_value
from app.customer_messages import sanitize_customer_message
from app.checkout_context import gateway_json
from app.metrics import CHAT_DEBOUNCE_TASKS, REDIS_STREAM_LAG, REDIS_STREAM_PENDING, CHAT_DEAD_LETTER_LENGTH

log = logging.getLogger(__name__)


def _default_consumer_name(prefix: str) -> str:
    host = socket.gethostname().replace(":", "-").replace("/", "-")
    return f"{prefix}-{host}-{os.getpid()}-{uuid.uuid4().hex[:8]}"

STREAM_KEY = os.getenv("CHAT_STREAM_KEY", "chat:events")
DEAD_LETTER_KEY = os.getenv("CHAT_DEAD_KEY", "chat:dead")
GROUP_NAME = os.getenv("CHAT_GROUP", "chat-group")
CONSUMER_NAME = os.getenv("CHAT_CONSUMER") or _default_consumer_name("fastapi-chat-worker")
BATCH_SIZE = int(os.getenv("CHAT_BATCH_SIZE", "10"))
MAX_RETRIES = 3
DEDUP_TTL_SECONDS = 3600

# One shared quiet window for both transports, measured from the last unique source.
MESSAGE_DEBOUNCE_SECONDS = int(os.getenv("MESSAGE_DEBOUNCE_SECONDS", "7"))
MESSAGE_BUFFER_MAX_SIZE = int(os.getenv("MESSAGE_BUFFER_MAX_SIZE", "5"))
AI_BATCH_MAX_SOURCE_MESSAGES = 50
CHAT_LOCK_TIMEOUT_SECONDS = int(os.getenv("CHAT_LOCK_TIMEOUT_SECONDS", "90"))
AI_INFERENCE_TIMEOUT_SECONDS = float(os.getenv("AI_INFERENCE_TIMEOUT_SECONDS", "75"))
AI_INFERENCE_DEADLINE_SECONDS = float(os.getenv("AI_INFERENCE_DEADLINE_SECONDS", "70"))
INTERNAL_HTTP_TIMEOUT_SECONDS = float(os.getenv("INTERNAL_HTTP_TIMEOUT_SECONDS", "5.0"))
DISPATCH_HTTP_TIMEOUT_SECONDS = float(os.getenv("DISPATCH_HTTP_TIMEOUT_SECONDS", "20.0"))
REDIS_SOCKET_TIMEOUT_SECONDS = float(os.getenv("REDIS_SOCKET_TIMEOUT_SECONDS", "10.0"))
REDIS_SOCKET_CONNECT_TIMEOUT_SECONDS = float(os.getenv("REDIS_SOCKET_CONNECT_TIMEOUT_SECONDS", "5.0"))
REDIS_RETRY_ON_TIMEOUT = os.getenv("REDIS_RETRY_ON_TIMEOUT", "false").lower() == "true"
STREAM_METRICS_INTERVAL_SECONDS = float(os.getenv("STREAM_METRICS_INTERVAL_SECONDS", "30.0"))
GUARDIAN_SCAN_COUNT = int(os.getenv("GUARDIAN_SCAN_COUNT", "200"))
GUARDIAN_MAX_KEYS_PER_TICK = int(os.getenv("GUARDIAN_MAX_KEYS_PER_TICK", "500"))
HTTP_MAX_CONNECTIONS = int(os.getenv("AI_WORKER_HTTP_MAX_CONNECTIONS", "200"))
HTTP_MAX_KEEPALIVE_CONNECTIONS = int(os.getenv("AI_WORKER_HTTP_MAX_KEEPALIVE_CONNECTIONS", "50"))
BUFFER_TTL = max(70, MESSAGE_DEBOUNCE_SECONDS * 10)
TIMER_TTL = MESSAGE_DEBOUNCE_SECONDS * 2
GUARDIAN_INTERVAL = MESSAGE_DEBOUNCE_SECONDS * 2
GUARDIAN_SET = "smarttijara:active_buffers"
PENDING_SYNC_SET = os.getenv("PENDING_SYNC_KEY", "smarttijara:pending_state_syncs")

# Gateway returns 204 No Content when the seller row was deleted (abandoned onboarding cleanup).
UPSERT_SKIP_REASON_SELLER_DELETED = "SELLER_DELETED"
MAX_PENDING_SYNC_RETRIES = int(os.getenv("PENDING_SYNC_MAX_RETRIES", "5"))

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

ESCALATION_KEYWORDS = (
    "بغيت نهضر", "عيطو ليا", "مشكل", "غلط", "ما خدمتش", "إرجاع",
    "مول محال", "مول المحل", "صاحب المحل", "صاحب لمحل", "بغيت نهضر مع شي حد", "عطني الإدارة", "شي حد"
)
HOT_LEAD_KEYWORDS = (
    "شحال", "الثمن", "التوصيل", "كيفاش ندفع", "واش كاين", "بغيت نشري", "صيفط", "صيفطو",
    "كوموند", "طلب", "شري", "نخري", "متوفر", "سعر", "بشحال", "تمن", "المقاس", "طاي", "عندكم",
    "bchhal", "bch7al", "taman", "thaman", "prix", "twa9it", "livraison", "livre", "sifto",
    "sifth", "siftoha", "bghit", "bghite", "dispo", "disponible", "comond", "comande", "commande",
    "commander", "nchri", "techri", "andkom", "3andkom", "taille", "achiri", "ashiri", "pantalon",
    "veste", "chaussure", "nike", "tshirt", "size", "color", "lon"
)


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


def get_gateway_internal_headers() -> Dict[str, str]:
    header_name = os.getenv("SMARTTIJARA_INTERNAL_API_HEADER", "X-SmartTijara-Internal-Secret")
    secret = os.getenv("SMARTTIJARA_INTERNAL_API_SECRET") or os.getenv("INTERNAL_SERVICE_SECRET") or ""
    if secret:
        return {header_name: secret}
    return {}


def _inject_internal_auth_headers(url: str, kwargs: dict) -> dict:
    gateway_base = ChatWorker._gateway_base_url().rstrip("/")
    is_gateway_call = url == gateway_base or url.startswith(gateway_base + "/")
    if is_gateway_call:
        internal_headers = get_gateway_internal_headers()
        if internal_headers:
            headers = kwargs.get("headers")
            if headers is None:
                kwargs["headers"] = dict(internal_headers)
            elif isinstance(headers, dict):
                merged = dict(headers)
                for k, v in internal_headers.items():
                    merged.setdefault(k, v)
                kwargs["headers"] = merged
            elif isinstance(headers, list):
                merged = list(headers)
                for k, v in internal_headers.items():
                    if not any(ek.lower() == k.lower() for ek, _ in merged):
                        merged.append((k, v))
                kwargs["headers"] = merged
    return kwargs


class ChatWorker:
    def __init__(self):
        from app.metrics import InstrumentedRedis
        raw_client = aioredis.from_url(
            os.getenv("REDIS_URL", "redis://localhost:6379"),
            decode_responses=True,
            socket_timeout=REDIS_SOCKET_TIMEOUT_SECONDS,
            socket_connect_timeout=REDIS_SOCKET_CONNECT_TIMEOUT_SECONDS,
            retry_on_timeout=REDIS_RETRY_ON_TIMEOUT
        )
        self.redis = InstrumentedRedis(raw_client)
        self._running = False
        self._task = None
        self._guardian_task = None
        self._debounce_tasks: set[asyncio.Task[None]] = set()
        self._guardian_scan_cursors: Dict[str, int] = {}
        self._last_stream_metrics_at = 0.0
        self._http_client: Optional[httpx.AsyncClient] = None
        self.consecutive_failures = 0
        self.mock_delivery_mode = os.getenv("MOCK_DELIVERY_MODE", "false").lower() == "true"

    async def setup(self):
        try:
            await self.redis.xgroup_create(STREAM_KEY, GROUP_NAME, id="0", mkstream=True)
            log.info(f"Created Redis Stream consumer group: {GROUP_NAME} on {STREAM_KEY}")
        except Exception as e:
            if "BUSYGROUP" in str(e):
                log.info(f"Redis Stream consumer group {GROUP_NAME} already exists.")
            else:
                log.error(f"Failed to setup Redis Stream group: {e}")

    async def start(self):
        self._running = True
        self._http_client = httpx.AsyncClient(
            limits=httpx.Limits(
                max_connections=HTTP_MAX_CONNECTIONS,
                max_keepalive_connections=HTTP_MAX_KEEPALIVE_CONNECTIONS,
            )
        )
        self._task = asyncio.create_task(self._loop())
        self._guardian_task = asyncio.create_task(self._guardian_loop())
        log.info(f"Chat worker started: {CONSUMER_NAME}")

    async def stop(self):
        self._running = False
        log.info("Stopping chat worker and draining active buffers...")
        if self._task:
            self._task.cancel()
            try:
                await self._task
            except asyncio.CancelledError:
                pass
        if self._guardian_task:
            self._guardian_task.cancel()
            try:
                await self._guardian_task
            except asyncio.CancelledError:
                pass

        # Allow ongoing debounce tasks a short grace period (up to 3s) to complete
        if self._debounce_tasks:
            try:
                await asyncio.wait_for(
                    asyncio.gather(*list(self._debounce_tasks), return_exceptions=True),
                    timeout=3.0
                )
            except (asyncio.TimeoutError, Exception):
                for task in self._debounce_tasks:
                    if not task.done():
                        task.cancel()
            self._debounce_tasks.clear()
            CHAT_DEBOUNCE_TASKS.set(0)

        if self._http_client is not None:
            await self._http_client.aclose()
            self._http_client = None
        await self.redis.close()
        log.info("Chat worker stopped cleanly.")

    async def _post(self, url: str, **kwargs) -> httpx.Response:
        kwargs = _inject_internal_auth_headers(url, kwargs)
        if self._http_client is not None:
            return await self._http_client.post(url, **kwargs)
        async with httpx.AsyncClient() as client:
            return await client.post(url, **kwargs)

    async def _put(self, url: str, **kwargs) -> httpx.Response:
        kwargs = _inject_internal_auth_headers(url, kwargs)
        if self._http_client is not None:
            return await self._http_client.put(url, **kwargs)
        async with httpx.AsyncClient() as client:
            return await client.put(url, **kwargs)

    async def _get(self, url: str, **kwargs) -> httpx.Response:
        kwargs = _inject_internal_auth_headers(url, kwargs)
        if self._http_client is not None:
            return await self._http_client.get(url, **kwargs)
        async with httpx.AsyncClient() as client:
            return await client.get(url, **kwargs)

    async def _record_stream_metrics(self) -> None:
        now = time.time()
        if now - self._last_stream_metrics_at < STREAM_METRICS_INTERVAL_SECONDS:
            return
        self._last_stream_metrics_at = now
        try:
            groups = await self.redis.xinfo_groups(STREAM_KEY)
            for group in groups or []:
                group_name = group.get("name") if isinstance(group, dict) else None
                if isinstance(group_name, bytes):
                    group_name = group_name.decode("utf-8")
                if group_name != GROUP_NAME:
                    continue
                pending = group.get("pending", 0)
                lag = group.get("lag", 0) or 0
                REDIS_STREAM_PENDING.labels(stream=STREAM_KEY, group=GROUP_NAME).set(float(pending or 0))
                REDIS_STREAM_LAG.labels(stream=STREAM_KEY, group=GROUP_NAME).set(float(lag or 0))
            dlq_len = await self.redis.xlen(DEAD_LETTER_KEY)
            CHAT_DEAD_LETTER_LENGTH.set(float(dlq_len))
        except Exception as metric_err:
            log.debug("Failed to record chat stream metrics: %s", metric_err)

    async def _scan_set_members(self, set_key: str) -> List[str]:
        cursor = self._guardian_scan_cursors.get(set_key, 0)
        members: List[str] = []
        try:
            while len(members) < GUARDIAN_MAX_KEYS_PER_TICK:
                next_cursor, batch = await self.redis.sscan(
                    set_key,
                    cursor=cursor,
                    count=GUARDIAN_SCAN_COUNT,
                )
                cursor = int(next_cursor)
                members.extend(batch or [])
                if cursor == 0:
                    break
            self._guardian_scan_cursors[set_key] = cursor
            return members[:GUARDIAN_MAX_KEYS_PER_TICK]
        except TypeError:
            # Unit-test mocks often implement smembers only. Production Redis uses SSCAN.
            all_members = await self.redis.smembers(set_key)
            return list(all_members or [])[:GUARDIAN_MAX_KEYS_PER_TICK]

    async def _claim_stale_messages(self) -> None:
        """Auto-claims messages in PEL that have been idle > 60s from dead/restarted consumers."""
        try:
            res = await self.redis.xautoclaim(
                name=STREAM_KEY,
                groupname=GROUP_NAME,
                consumername=CONSUMER_NAME,
                min_idle_time=60000,
                start_id="0-0",
                count=BATCH_SIZE,
            )
            if res and len(res) >= 2 and res[1]:
                messages = res[1]
                log.info("Claimed %d stale messages from Redis Stream PEL", len(messages))
                await self._process_messages(messages)
        except Exception as e:
            log.debug("Auto-claim skipped or failed: %s", sanitize_log_value(e))

    async def _loop(self):
        while self._running:
            if self.consecutive_failures >= 3:
                log.critical("Circuit breaker triggered: >= 3 consecutive failures. Backing off for 30 seconds.")
                await asyncio.sleep(30)

            try:
                # 1. Recover stale messages from PEL (crashed/restarted workers)
                await self._claim_stale_messages()

                # 2. PENDING owned by this consumer
                pending = await self.redis.xreadgroup(
                    GROUP_NAME, CONSUMER_NAME, {STREAM_KEY: "0"},
                    count=BATCH_SIZE, block=1000
                )
                if pending:
                    for _stream, messages in pending:
                        await self._process_messages(messages)

                await self._record_stream_metrics()

                # 3. NEW messages
                response = await self.redis.xreadgroup(
                    GROUP_NAME, CONSUMER_NAME, {STREAM_KEY: ">"},
                    count=BATCH_SIZE, block=5000
                )

                if not response:
                    continue

                for _stream, messages in response:
                    await self._process_messages(messages)

            except Exception as e:
                log.error(f"Error in chat worker loop: {e}")
                self.consecutive_failures += 1
                await asyncio.sleep(5)

    async def _process_messages(self, messages: List[Tuple[str, Dict[str, str]]]):
        success_count = 0
        for msg_id, data in messages:
            try:
                await self._process_single_message(msg_id, data)
                success_count += 1
            except Exception as e:
                if data.get("channel") == "INSTAGRAM":
                    self._trace_instagram(data.get("requestId"), "AI_DISPATCH", "FAILED")
                    await self._handle_failure(msg_id, data, "AI_DISPATCH_FAILED")
                else:
                    log.error(f"Error processing chat message {msg_id}: {e}")
                    await self._handle_failure(msg_id, data, str(e))

        if success_count > 0:
            self.consecutive_failures = 0

    async def _process_single_message(self, msg_id: str, data: Dict[str, str]):
        channel = self._stream_value(data, "channel", "channel") or "WHATSAPP"
        seller_id = self._stream_value(data, "seller_id", "sellerId")
        sender_phone = self._stream_value(data, "sender_phone", "senderPhone")
        message_type = self._stream_value(data, "message_type", "messageType") or "text"
        message_text = self._stream_value(data, "message_text", "messageText") or ""
        conversation_id = integration_id = participant_id = request_id = None
        source_kind = None
        if channel == "INSTAGRAM":
            try:
                seller_id = str(uuid.UUID(seller_id))
                conversation_id = uuid.UUID(self._stream_value(data, "conversation_id", "conversationId"))
                integration_id = uuid.UUID(self._stream_value(data, "integration_id", "integrationId"))
                request_id = uuid.UUID(self._stream_value(data, "request_id", "requestId"))
                participant_id = self._stream_value(data, "external_participant_id", "externalParticipantId")
                if not participant_id or not participant_id.isascii() or not participant_id.isdigit() or len(participant_id) > 80:
                    raise ValueError("Invalid participant identifier")
                # Reuse the existing debounce/guardian/lock machinery with a
                # channel + conversation lane, never a fabricated phone number.
                sender_phone = f"INSTAGRAM:{conversation_id}"
                message_text = data.get("text", message_text)
                from app.instagram_source_policy import KINDS
                supplied_kind = self._stream_value(data, "source_kind", "sourceKind")
                if supplied_kind:
                    source_kind = supplied_kind if supplied_kind in KINDS else "UNKNOWN_EVENT"
                if message_type != "text":
                    message_type = "unsupported"
            except (ValueError, TypeError, AttributeError):
                log.warning("event=instagram_ai_dispatch result=INVALID_ENVELOPE")
                await self.redis.xack(STREAM_KEY, GROUP_NAME, msg_id)
                return
        elif channel != "WHATSAPP":
            await self.redis.xack(STREAM_KEY, GROUP_NAME, msg_id)
            return
        else:
            raw_conversation = self._stream_value(data, "conversation_id", "conversationId")
            if raw_conversation:
                try:
                    conversation_id = uuid.UUID(raw_conversation)
                except (ValueError, TypeError, AttributeError):
                    log.warning("event=chat_dispatch result=INVALID_CONVERSATION")
                    await self.redis.xack(STREAM_KEY, GROUP_NAME, msg_id)
                    return

        if not seller_id or not sender_phone:
            log.warning(f"Invalid chat message msg_id={msg_id}, missing fields.")
            await self.redis.xack(STREAM_KEY, GROUP_NAME, msg_id)
            return

        if message_type == "text" and not message_text:
            log.warning(f"Text message without text msg_id={msg_id}")
            await self.redis.xack(STREAM_KEY, GROUP_NAME, msg_id)
            return

        allowed_types = {"text", "audio", "image", "unsupported"} if channel == "INSTAGRAM" else {"text", "audio", "image"}
        if message_type not in allowed_types:
            log.warning(f"Unsupported message_type={message_type} msg_id={msg_id}")
            await self.redis.xack(STREAM_KEY, GROUP_NAME, msg_id)
            return

        try:
            if channel == "INSTAGRAM":
                source_timestamp = data.get("timestamp", msg_id.split("-")[0])
                if isinstance(source_timestamp, str) and "T" in source_timestamp:
                    occurred_at = datetime.datetime.fromisoformat(source_timestamp.replace("Z", "+00:00"))
                    if occurred_at.tzinfo is None:
                        occurred_at = occurred_at.replace(tzinfo=datetime.timezone.utc)
                    timestamp = occurred_at.timestamp()
                else:
                    numeric_timestamp = float(source_timestamp)
                    timestamp = numeric_timestamp / 1000.0 if numeric_timestamp > 100000000000 else numeric_timestamp
            else:
                timestamp = int(msg_id.split("-")[0]) / 1000.0
        except Exception:
            timestamp = time.time()

        message_id = self._stream_value(data, "message_id", "messageId") or msg_id

        from app.main import BufferedMessage
        buffered_msg = BufferedMessage(
            type=message_type,
            content=message_text,
            timestamp=timestamp,
            stream_id=msg_id,
            seller_id=seller_id,
            sender_phone=sender_phone,
            message_id=message_id,
            audio_base64=None,
            image_base64=None,
            mimetype=self._stream_value(data, "mimetype", "mimetype"),
            media_key=self._stream_value(data, "media_key", "mediaKey"),
            message_json=self._stream_value(data, "message_json", "messageJson"),
            customer_name=self._stream_value(data, "customer_name", "customerName"),
            channel=channel,
            conversation_id=conversation_id,
            integration_id=integration_id,
            external_participant_id=participant_id,
            request_id=request_id,
            ai_epoch=self._parse_ai_epoch(data) if channel == "WHATSAPP" else None,
            source_kind=source_kind,
        )

        if channel == "INSTAGRAM" and not await self._admit_instagram_source(buffered_msg):
            await self.redis.xack(STREAM_KEY, GROUP_NAME, msg_id)
            return

        lane = self._conversation_lane(channel, conversation_id, sender_phone)
        digest = hashlib.sha256(message_id.encode("utf-8")).hexdigest()
        dedup_key = f"chat:processed:WHATSAPP:{seller_id}:{digest}"
        if channel == "INSTAGRAM":
            dedup_key = f"chat:processed:INSTAGRAM:{seller_id}:{conversation_id}:{digest}"
        buffer_key = f"buffer:{seller_id}:{lane}"
        timer_key = f"timer:{seller_id}:{lane}"

        timer_generation = str(uuid.uuid4())
        epoch_key = f"chat:epoch:{seller_id}:WHATSAPP:{conversation_id}" if channel == "WHATSAPP" and conversation_id else ""
        try:
            llen = await self.redis.eval(
                LUA_BUFFER_ADD,
                5,
                buffer_key,
                dedup_key,
                GUARDIAN_SET,
                timer_key,
                epoch_key,
                buffered_msg.model_dump_json(),
                str(BUFFER_TTL),
                str(DEDUP_TTL_SECONDS),
                timer_generation,
                str(TIMER_TTL),
                str(buffered_msg.ai_epoch) if buffered_msg.ai_epoch is not None else "",
            )
        except Exception as e:
            if channel == "INSTAGRAM":
                self._trace_instagram(request_id, "AI_DISPATCH", "BUFFER_UNAVAILABLE")
            else:
                self._trace_debounce(seller_id, lane, "BUFFER_UNAVAILABLE")
            # Redis admission owns deduplication and the quiet window. Bypassing
            # it would send immediately and could duplicate another worker.
            raise RuntimeError("BUFFER_UNAVAILABLE") from None

        if llen in (-1, -2):
            if channel == "INSTAGRAM":
                self._trace_instagram(request_id, "AI_DISPATCH", "DUPLICATE")
            else:
                self._trace_debounce(seller_id, lane, "DUPLICATE" if llen == -1 else "STALE_AI_EPOCH")
            await self.redis.xack(STREAM_KEY, GROUP_NAME, msg_id)
            return

        try:
            await self.redis.xack(STREAM_KEY, GROUP_NAME, msg_id)
        except Exception as e:
            log.error(f"Failed to XACK buffered chat message msg_id={msg_id}: {e}. Dedup key remains for safe retry.")
            return

        self._trace_debounce(seller_id, lane, "DEBOUNCE_STARTED" if llen == 1 else "DEBOUNCE_EXTENDED", llen)
        self._spawn_debounce_task(seller_id, lane, timer_generation)

    @staticmethod
    def _conversation_lane(channel: str, conversation_id, sender_phone: str) -> str:
        if conversation_id is not None:
            return f"{channel}:{conversation_id}"
        # Old WhatsApp stream envelopes remain readable without placing a phone
        # in routing keys. New gateway events always provide their conversation.
        digest = hashlib.sha256(sender_phone.encode("utf-8")).hexdigest()
        return f"{channel}:LEGACY:{digest}"

    @staticmethod
    def _parse_ai_epoch(data) -> Optional[int]:
        value = data.get("ai_epoch", data.get("aiEpoch"))
        if value is None:
            return None
        if isinstance(value, bool) or not str(value).isascii() or not str(value).isdigit():
            raise ValueError("INVALID_AI_EPOCH")
        return int(value)

    @staticmethod
    def _trace_debounce(seller_id: str, lane: str, stage: str, count: int = 0):
        lane_hash = hashlib.sha256(f"{seller_id}|{lane}".encode("utf-8")).hexdigest()[:20]
        log.info("event=chat_debounce lane_hash=%s stage=%s timestamp_ms=%d source_count=%d",
                 lane_hash, stage, int(time.time() * 1000), count)

    async def _admit_instagram_source(self, message) -> bool:
        response = await self._post(f"{self._gateway_base_url()}/api/internal/conversations/ai-turn/admit",
                                    json={"sellerId": message.seller_id,
                                          "conversationId": str(message.conversation_id),
                                          "integrationId": str(message.integration_id),
                                          "sourceMessageId": message.message_id,
                                          "requestId": str(message.request_id)},
                                    timeout=INTERNAL_HTTP_TIMEOUT_SECONDS)
        response.raise_for_status()
        admitted = response.json().get("eligible") is True
        self._trace_instagram(message.request_id, "SOURCE_ADMISSION", "ELIGIBLE" if admitted else "SKIPPED")
        return admitted

    async def _whatsapp_epoch_current(self, messages) -> bool:
        captured = {message.ai_epoch for message in messages}
        if captured == {None}:
            return True  # compatibility for old envelopes only
        first = messages[0]
        if len(captured) != 1 or None in captured or first.conversation_id is None:
            return False
        epoch = await self.redis.get(f"chat:epoch:{first.seller_id}:WHATSAPP:{first.conversation_id}")
        if isinstance(epoch, bytes):
            epoch = epoch.decode("ascii")
        return str(epoch or "0") == str(first.ai_epoch)

    @staticmethod
    def _whatsapp_epoch_payload(message) -> dict:
        return {"conversationId": str(message.conversation_id), "aiEpoch": message.ai_epoch} if message.ai_epoch is not None else {}

    async def _debounce_task(self, seller_id: str, user_id: str, ts: str):
        try:
            # Wait a full quiet window. New fragments atomically replace the generation;
            # stale tasks cannot flush a newer burst (checked again inside the Redis Lua).
            await asyncio.sleep(MESSAGE_DEBOUNCE_SECONDS)
            timer_key = f"timer:{seller_id}:{user_id}"
            generation = await self.redis.get(timer_key)
            if isinstance(generation, bytes):
                generation = generation.decode()
            if generation == ts:
                await self._run_locked_pipeline(seller_id, user_id, ts)
        except asyncio.CancelledError:
            raise
        except Exception as e:
            log.error("Error in debounce task: %s", e, exc_info=True)

    async def _guardian_loop(self):
        log.info("Buffer Guardian loop started.")
        while self._running:
            try:
                await asyncio.sleep(GUARDIAN_INTERVAL)
                buffer_keys = await self._scan_set_members(GUARDIAN_SET)
                if buffer_keys:
                    for buffer_key in buffer_keys:
                        exists = await self.redis.exists(buffer_key)
                        if not exists:
                            await self.redis.srem(GUARDIAN_SET, buffer_key)
                            log.info(f"Guardian: Removed expired buffer key {buffer_key} from {GUARDIAN_SET}")
                            continue

                        parsed_key = self._parse_buffer_key(buffer_key)
                        if parsed_key is None:
                            await self.redis.srem(GUARDIAN_SET, buffer_key)
                            log.warning(f"Guardian: Removed invalid buffer key {buffer_key} from {GUARDIAN_SET}")
                            continue

                        seller_id, user_id = parsed_key
                        timer_key = f"timer:{seller_id}:{user_id}"
                        timer_exists = await self.redis.exists(timer_key)
                        if not timer_exists:
                            log.warning(
                                f"Guardian: Orphaned buffer detected for {buffer_key} (no active timer). Force-flushing.")
                            await self._run_locked_pipeline(seller_id, user_id, "")

                pending_syncs = await self._scan_set_members(PENDING_SYNC_SET)
                for sync_json in pending_syncs:
                    await self._replay_pending_sync(sync_json)

            except asyncio.CancelledError:
                break
            except Exception as e:
                log.error(f"Error in Buffer Guardian loop: {e}", exc_info=True)

    async def _lock_watchdog_loop(self, lock_key: str, lock_token: str, extend_ms: int, interval_seconds: float):
        try:
            while True:
                await asyncio.sleep(interval_seconds)
                try:
                    result = await self.redis.eval(LUA_EXTEND_LOCK, 1, lock_key, lock_token, str(extend_ms))
                    if result == 0:
                        log.warning(f"[Watchdog] Lock {lock_key} lost or token mismatch. Stopping watchdog.")
                        break
                    else:
                        log.debug(f"[Watchdog] Successfully extended lock {lock_key} by {extend_ms}ms")
                except asyncio.CancelledError:
                    raise
                except Exception as e:
                    log.error(f"[Watchdog] Transient error extending lock {lock_key}: {e}")
        except asyncio.CancelledError:
            log.debug(f"[Watchdog] Cancelled for lock {lock_key}")

    async def _run_locked_pipeline(
            self,
            seller_id: str,
            user_id: str,
            expected_ts: str,
            force_msgs: Optional[List[str]] = None
    ):
        lock_key = f"lock:chat:{seller_id}:{user_id}"
        buffer_key = f"buffer:{seller_id}:{user_id}"
        timer_key = f"timer:{seller_id}:{user_id}"

        log.info(f"[Lock Queue] Requesting lock for seller={seller_id}, user={user_id}")
        try:
            lock_token = str(uuid.uuid4())
            lock_timeout_ms = int(CHAT_LOCK_TIMEOUT_SECONDS * 1000)

            start_wait = time.time()
            acquired = False
            sleep_time = 0.1
            while time.time() - start_wait < 120.0:
                acquired = await self.redis.set(lock_key, lock_token, nx=True, px=lock_timeout_ms)
                if acquired:
                    break
                await asyncio.sleep(sleep_time)
                sleep_time = min(1.5, sleep_time * 1.5)

            if not acquired:
                log.error(f"[Lock Timeout] Could not acquire lock {lock_key} after 120s")
                return

            log.info(f"[Lock Acquired] {lock_key} with token {lock_token}")

            watchdog_task = asyncio.create_task(
                self._lock_watchdog_loop(lock_key, lock_token, extend_ms=lock_timeout_ms, interval_seconds=10.0)
            )

            try:
                deadline = time.time() + min(AI_INFERENCE_DEADLINE_SECONDS, max(1.0, CHAT_LOCK_TIMEOUT_SECONDS - 5.0))
                try:
                    if force_msgs:
                        flushed_msgs = force_msgs
                    else:
                        flushed_msgs = await self.redis.eval(
                            LUA_ATOMIC_FLUSH,
                            3,
                            timer_key,
                            buffer_key,
                            GUARDIAN_SET,
                            expected_ts
                        )

                    if flushed_msgs:
                        self._trace_debounce(seller_id, user_id, "BATCH_FINALIZED", len(flushed_msgs))
                        await self._execute_batch(cast(List[str], flushed_msgs), deadline=deadline)
                    else:
                        log.info(f"Nothing to process for {lock_key} (already flushed or ts mismatch)")

                finally:
                    pass
            finally:
                if not watchdog_task.done():
                    watchdog_task.cancel()
                    try:
                        await watchdog_task
                    except asyncio.CancelledError:
                        pass

                try:
                    await self.redis.eval(LUA_RELEASE_LOCK, 1, lock_key, lock_token)
                    log.info(f"[Lock Released] {lock_key}")
                except Exception as e:
                    log.error(f"Failed to release lock {lock_key}: {e}")

        except Exception as e:
            log.error(f"Critical error in locked pipeline for {lock_key}: {e}", exc_info=True)

    async def _execute_batch(self, raw_messages: List[str], deadline: Optional[float] = None):
        if not raw_messages:
            return

        from app.main import (
            BufferedMessage,
            ChatRequest,
            GeminiMaxQuotaExhaustedError,
            GeminiDailyQuotaExceededError,
            GeminiServerUnavailableError,
            ProviderGenerationError,
            InferenceEngineError,
            chat_with_agent,
            chat_with_agent_batch,
            download_media_from_evolution,
        )

        messages: List[BufferedMessage] = []
        for raw_msg in raw_messages:
            try:
                if isinstance(raw_msg, bytes):
                    raw_msg = raw_msg.decode("utf-8")
                messages.append(BufferedMessage.model_validate_json(raw_msg))
            except Exception:
                log.error("event=chat_buffer_deserialization result=INVALID_ENVELOPE")

        if not messages:
            return

        from app.conversation_intent import message_order_key
        messages.sort(key=message_order_key)

        bindings = {(message.seller_id, self._conversation_lane(message.channel, message.conversation_id,
                                                               message.sender_phone)) for message in messages}
        if len(bindings) != 1:
            log.error("event=chat_batch result=MIXED_CONVERSATION_BINDING")
            return

        if any(message.channel == "INSTAGRAM" for message in messages):
            # Finalize only after the common quiet window. Very large bursts use
            # bounded groups; every source keeps its own durable gateway row.
            for offset in range(0, len(messages), AI_BATCH_MAX_SOURCE_MESSAGES):
                turn_deadline = time.time() + min(AI_INFERENCE_DEADLINE_SECONDS,
                                                  max(1.0, CHAT_LOCK_TIMEOUT_SECONDS - 5.0))
                await self._execute_instagram_batch(messages[offset:offset + AI_BATCH_MAX_SOURCE_MESSAGES], turn_deadline)
            return

        seller_id = messages[0].seller_id
        sender_phone = messages[0].sender_phone
        customer_name = None
        for m in messages:
            if m.customer_name:
                customer_name = m.customer_name
                break

        log_tasks = []
        for msg in messages:
            content = msg.content
            if not content:
                if msg.type == "audio":
                    content = "[رسالة صوتية]"
                elif msg.type == "image":
                    content = "[صورة]"
                else:
                    content = ""

            dt = datetime.datetime.fromtimestamp(msg.timestamp, datetime.timezone.utc)
            created_at_iso = dt.isoformat().replace("+00:00", "Z")
            effective_msg_id = msg.message_id

            log_tasks.append(
                self._log_customer_message_to_gateway(
                    seller_id=msg.seller_id,
                    sender_phone=msg.sender_phone,
                    content=content,
                    message_id=effective_msg_id,
                    created_at=created_at_iso
                )
            )

        if log_tasks:
            try:
                log.info(f"Logging {len(log_tasks)} customer messages in parallel for batch.")
                await asyncio.gather(*log_tasks, return_exceptions=True)
            except Exception as e:
                log.error(f"Error during parallel message logging: {e}")

        # 🛡️ 🔑 البلينداج الصارم لمعالجة وتنزيل الميديا تحت القصف الوهمي والحقيقي
        skipped_indices: set[int] = set()
        for i, msg in enumerate(messages):
            if msg.type in {"audio", "image"}:
                if not msg.message_json:
                    log.warning(f"{msg.type.title()} message missing media keys in batch")
                    await self._send_fallback_reply(seller_id, sender_phone, msg.type, msg.message_id,
                                                     **({"source_message": msg} if msg.ai_epoch is not None else {}))
                    skipped_indices.add(i)
                    continue
                try:
                    log.info(f"Downloading {msg.type} for batch processing, seller={seller_id}")
                    media_bytes, media_mimetype = await asyncio.wait_for(
                        download_media_from_evolution(seller_id, msg.message_json),
                        timeout=30.0
                    )
                    if media_mimetype == "application/octet-stream":
                        media_mimetype = msg.mimetype or media_mimetype
                    if msg.type == "audio":
                        messages[i] = msg.model_copy(update={
                            "audio_base64": base64.b64encode(media_bytes).decode("utf-8"),
                            "mimetype": media_mimetype or "audio/ogg; codecs=opus",
                        })
                    else:
                        messages[i] = msg.model_copy(update={
                            "image_base64": base64.b64encode(media_bytes).decode("utf-8"),
                            "mimetype": media_mimetype or "image/jpeg",
                        })

                except httpx.HTTPStatusError as http_err:
                    status_code = http_err.response.status_code if http_err.response is not None else None
                    if status_code == 404:
                        # ── 🟢 Graceful 404 degradation ──
                        # الميديا منتهية الصلاحية أو الـ كليان وهمي ف التّيست. الميكانيزم كايحيد الأتاشمنت ويكمل النص عادي
                        log.warning(
                            f"Media not found (404 HTTPStatusError) for seller={seller_id}. Falling back gracefully — message forwarded without attachment.")
                        messages[i] = msg.model_copy(update={"audio_base64": None, "image_base64": None})
                    else:
                        log.error(
                            f"Failed to download {msg.type} for batch processing (HTTP {status_code}): {http_err}")
                        await self._send_fallback_reply(seller_id, sender_phone, msg.type, msg.message_id,
                                                     **({"source_message": msg} if msg.ai_epoch is not None else {}))
                        skipped_indices.add(i)

                except Exception as e:
                    err_str = str(e)
                    # ── 🟢 البلينداج الجراحي للنص المغلّف ──
                    # إذا كانت الـ Exception مغلّفة ومكتوب فيها 404 كـ نص، كادوز كـ Turn نصّي بلا ما يتنـسف الـ Batch
                    if "404" in err_str:
                        log.warning(
                            f"Media not found (404 string matched) for seller={seller_id}. Falling back gracefully — message forwarded without attachment. Error: {e}")
                        messages[i] = msg.model_copy(update={"audio_base64": None, "image_base64": None})
                    else:
                        log.error(f"Failed to download {msg.type} for batch processing: {e}")
                        await self._send_fallback_reply(seller_id, sender_phone, msg.type, msg.message_id,
                                                     **({"source_message": msg} if msg.ai_epoch is not None else {}))
                        skipped_indices.add(i)

        non_skipped_msgs = [messages[i] for i in range(len(messages)) if i not in skipped_indices]
        if not non_skipped_msgs:
            log.warning(
                f"All {len(messages)} message(s) in batch for seller={seller_id} "
                f"user={sender_phone} were skipped due to media errors. "
                "Batch execution aborted gracefully; lock will be released normally."
            )
            return

        preview_parts = []
        for msg in non_skipped_msgs:
            if msg.type == "text":
                preview_parts.append(msg.content)
            elif msg.type == "audio":
                preview_parts.append("[رسالة صوتية]")
            elif msg.type == "image":
                preview_parts.append("[صورة]")

        preview_text = " ".join(preview_parts)[:200]

        combined_status = "AI_HANDLING"
        for msg in non_skipped_msgs:
            status = classify_message(msg.content)
            if status == "REQUIRES_ATTENTION":
                combined_status = "REQUIRES_ATTENTION"
                break
            elif status == "HOT_LEAD":
                combined_status = "HOT_LEAD"

        combined_delta = priority_delta(combined_status)

        last_msg = non_skipped_msgs[-1]
        dt = datetime.datetime.fromtimestamp(last_msg.timestamp, datetime.timezone.utc)
        last_created_at = dt.isoformat().replace("+00:00", "Z")
        last_effective_msg_id = last_msg.message_id

        try:
            conversation = await self._upsert_conversation(
                seller_id=seller_id,
                sender_phone=sender_phone,
                customer_name=customer_name,
                last_message=preview_text,
                status=combined_status,
                delta=combined_delta,
                record_history=False,
                message_id=last_effective_msg_id,
                created_at=last_created_at,
            )

            if self._is_upsert_skipped(conversation):
                log.info(f"Seller was deleted; skipping AI batch seller={seller_id} user={sender_phone}")
                return

            if conversation.get("status") in ("HUMAN_TAKEN", "REQUIRES_ATTENTION", "RESOLVED"):
                log.info(
                    f"Conversation status is {conversation.get('status')}; aborting batch AI call for seller={seller_id}, user={sender_phone}")
                return

            # Java Gateway ConversationService already guarantees monotonic preservation of HOT_LEAD
            # (preventing downgrade to AI_HANDLING). We update local variable without a redundant second network upsert (fixes P4).
            current_db_status = conversation.get("status")
            if current_db_status == "HOT_LEAD" and combined_status not in ("HOT_LEAD", "REQUIRES_ATTENTION"):
                combined_status = "HOT_LEAD"
                combined_delta = 20

            custom_prompt = await self._fetch_custom_prompt(seller_id)
            conv_id = str(conversation.get("id")) if (conversation and conversation.get("id")) else None
            from app.customer_context import build_customer_context
            customer_context = build_customer_context(seller_id, conv_id, "WHATSAPP", conversation)

            if not await self._whatsapp_epoch_current(non_skipped_msgs):
                self._trace_debounce(seller_id, self._conversation_lane("WHATSAPP", last_msg.conversation_id, sender_phone), "STALE_AI_EPOCH")
                return

            if len(non_skipped_msgs) == 1:
                msg = non_skipped_msgs[0]
                chat_req = ChatRequest(
                    seller_id=msg.seller_id,
                    user_id=msg.sender_phone,
                    message=msg.content,
                    custom_prompt=custom_prompt,
                    audio_base64=msg.audio_base64,
                    audio_mimetype=msg.mimetype if msg.type == "audio" else None,
                    image_base64=msg.image_base64,
                    image_mimetype=msg.mimetype if msg.type == "image" else None,
                    persist_history=True,
                    conversation_id=conv_id,
                    message_id=last_effective_msg_id,
                    customer_context=customer_context,
                    ai_epoch=msg.ai_epoch,
                    source_timestamp=msg.timestamp,
                )
                ai_data = await asyncio.wait_for(chat_with_agent(chat_req, deadline=deadline),
                                                 timeout=AI_INFERENCE_TIMEOUT_SECONDS)
            else:
                ai_data = await asyncio.wait_for(
                    chat_with_agent_batch(
                        messages=non_skipped_msgs,
                        seller_id=seller_id,
                        user_id=sender_phone,
                        custom_prompt=custom_prompt,
                        deadline=deadline,
                        conversation_id=conv_id,
                        customer_context=customer_context,
                    ),
                    timeout=AI_INFERENCE_TIMEOUT_SECONDS
                )

            agent_reply = ai_data.get("agent_reply")
            if not agent_reply:
                raise Exception("Empty reply from AI service")

            media_url = ai_data.get("media_url")
            media_type = ai_data.get("media_type")

            # Fallback parsing in case mock/legacy returned stringified JSON in agent_reply
            if not media_url and isinstance(agent_reply, str) and (agent_reply.strip().startswith("{") or agent_reply.strip().startswith("```")):
                from app.main import parse_agent_reply
                parsed_text, parsed_product_id, parsed_media_url, parsed_media_type = parse_agent_reply(agent_reply)
                if parsed_text:
                    agent_reply = parsed_text
                if parsed_media_url:
                    media_url = parsed_media_url
                    media_type = parsed_media_type

            # Resolve dynamic media type safely
            if media_url:
                m_type = (media_type or "").strip().lower()
                if m_type not in ALLOWED_MEDIA_TYPES:
                    if media_url.lower().endswith(".pdf"):
                        media_type = "document"
                    elif any(media_url.lower().endswith(ext) for ext in (".mp4", ".mov", ".avi", ".webm")):
                        media_type = "video"
                    elif any(media_url.lower().endswith(ext) for ext in (".mp3", ".ogg", ".wav", ".m4a", ".aac")):
                        media_type = "audio"
                    else:
                        media_type = "image"
                else:
                    media_type = m_type


            TAKEOVER_PHRASE = "سمح ليا، غادي نحولك لواحد من فريقنا باش يخدمك بشكل أفضل. لحظة من فضلك."
            escalation_notice = ai_data.get("escalation_notice") is True
            if TAKEOVER_PHRASE in agent_reply:
                escalation_notice = True
                log.info(
                    f"🚨 AI Agent triggered textual human handoff for user={sender_phone}. Overriding status to REQUIRES_ATTENTION.")
                try:
                    await self._upsert_conversation(
                        seller_id=seller_id,
                        sender_phone=sender_phone,
                        customer_name=customer_name,
                        last_message=preview_text,
                        status="REQUIRES_ATTENTION",
                        delta=50,
                        record_history=False,
                        message_id=last_effective_msg_id,
                        created_at=last_created_at,
                    )
                except Exception as sync_err:
                    log.error(f"Failed to update database status to REQUIRES_ATTENTION during handoff: {sync_err}")

            # Legacy/mock replies can bypass the agent parser. Keep the final
            # WhatsApp text (also used as a media caption) safe at dispatch.
            agent_reply = sanitize_customer_message(agent_reply)
            spring_boot_url = f"{self._gateway_base_url()}/api/internal/chat/send-reply"
            reply_payload = {
                "sellerId": seller_id,
                "phone": sender_phone,
                "agentReply": agent_reply,
                "mediaUrl": media_url,
                "mediaType": media_type,
                "sourceMessageId": last_effective_msg_id,
                "escalationNotice": escalation_notice,
                "generationOutcome": ai_data.get("generation_outcome", "SUCCESS"),
                "failureCategory": ai_data.get("failure_category") if ai_data.get("generation_outcome") == "DEGRADED" else None,
                **self._whatsapp_epoch_payload(last_msg),
            }
            degraded = ai_data.get("generation_outcome") == "DEGRADED"
            if degraded:
                self._trace_fallback_dispatch(ai_data.get("request_id"), "WHATSAPP", "STARTED", ai_data.get("failure_category"))
            else:
                log.info("Sending batch reply to Spring Boot")
            try:
                sb_resp = await self._post(spring_boot_url, json=reply_payload, timeout=DISPATCH_HTTP_TIMEOUT_SECONDS)
                sb_resp.raise_for_status()
                if degraded:
                    self._trace_fallback_dispatch(ai_data.get("request_id"), "WHATSAPP",
                        self._fallback_dispatch_result(sb_resp), ai_data.get("failure_category"))
            except httpx.HTTPStatusError as http_err:
                if degraded:
                    self._trace_fallback_dispatch(ai_data.get("request_id"), "WHATSAPP", "UNKNOWN", ai_data.get("failure_category"))
                # An HTTP error is not proof that the Gateway did not reserve or
                # send this intent. Its durable result owns recovery.
                log.warning("WHATSAPP_REPLY_DISPATCH result=UNKNOWN status=%s", http_err.response.status_code)
                return
            except Exception as net_err:
                if degraded:
                    # The gateway may have queued or sent this response before
                    # its acknowledgement was lost. Never enqueue another text.
                    self._trace_fallback_dispatch(ai_data.get("request_id"), "WHATSAPP", "UNKNOWN", ai_data.get("failure_category"))
                    return
                log.warning("WHATSAPP_REPLY_DISPATCH result=UNKNOWN reason=%s", type(net_err).__name__)
                return

        except ProviderGenerationError:
            # A permanent shared-engine failure must not enter legacy transient
            # fallbacks simply because its compatibility base class is upstream.
            await self._sync_terminal_failure(seller_id, sender_phone)
            return

        except (GeminiDailyQuotaExceededError, GeminiMaxQuotaExhaustedError, GeminiServerUnavailableError):
            # Only the shared engine may create a classified DEGRADED response.
            # An untyped legacy exception must not bypass that contract with a
            # second, channel-specific generic message or an invented cause.
            log.warning("AI_LEGACY_PROVIDER_FAILURE channel=WHATSAPP result=FAILED reason=UNTYPED_PROVIDER_EXCEPTION")
            await self._sync_terminal_failure(seller_id, sender_phone)
            return

        except InferenceEngineError as e:
            log.error(
                f"Inference terminal failure for {seller_id}/{sender_phone} [Correlation ID: {e.correlation_id}]: {e}")
            dlq_payload = {
                "seller_id": seller_id,
                "sender_phone": sender_phone,
                "batch_size": str(len(raw_messages)),
                "raw_messages": json.dumps(raw_messages),
                "final_error": str(e),
                "correlation_id": e.correlation_id,
                "failed_at": str(asyncio.get_event_loop().time())
            }
            try:
                await self.redis.xadd(DEAD_LETTER_KEY, dlq_payload, maxlen=10000, approximate=True)
                dlq_len = await self.redis.xlen(DEAD_LETTER_KEY)
                CHAT_DEAD_LETTER_LENGTH.set(float(dlq_len))
            except Exception as dlq_err:
                log.error(f"Failed to write batch failure to DLQ: {dlq_err}")

            await self._sync_terminal_failure(seller_id, sender_phone)

        except (asyncio.TimeoutError, TimeoutError):
            # Provider timeouts arrive as typed outcomes from the shared engine.
            # A whole-worker/context timeout has no safe completed outcome and
            # must never manufacture a separate customer notice.
            log.error("AI_WORKER_FAILURE channel=WHATSAPP result=FAILED reason=WORKER_DEADLINE_EXCEEDED")
            dlq_payload = {
                "seller_id": seller_id,
                "sender_phone": sender_phone,
                "batch_size": str(len(raw_messages)),
                "raw_messages": json.dumps(raw_messages),
                "final_error": "WORKER_DEADLINE_EXCEEDED",
                "failed_at": str(asyncio.get_event_loop().time())
            }
            try:
                await self.redis.xadd(DEAD_LETTER_KEY, dlq_payload, maxlen=10000, approximate=True)
            except Exception:
                log.error("AI_WORKER_DLQ_FAILED channel=WHATSAPP reason=DLQ_UNAVAILABLE")
            await self._sync_terminal_failure(seller_id, sender_phone)

        except Exception as e:
            log.error(f"Batch execution failed: {e}", exc_info=True)
            dlq_payload = {
                "seller_id": seller_id,
                "sender_phone": sender_phone,
                "batch_size": str(len(raw_messages)),
                "raw_messages": json.dumps(raw_messages),
                "final_error": str(e),
                "failed_at": str(asyncio.get_event_loop().time())
            }
            try:
                await self.redis.xadd(DEAD_LETTER_KEY, dlq_payload, maxlen=10000, approximate=True)
            except Exception as dlq_err:
                log.error(f"Failed to write batch failure to DLQ: {dlq_err}")

            await self._sync_terminal_failure(seller_id, sender_phone)

    @staticmethod
    def _trace_instagram(request_id, stage: str, result: str, duration_ms: Optional[int] = None):
        # Only generated UUIDs, stage/result enums and timing metadata are logged.
        try:
            safe_request = str(uuid.UUID(str(request_id)))
        except (ValueError, TypeError, AttributeError):
            safe_request = "UNAVAILABLE"
        log.info("event=instagram_ai_trace request_id=%s stage=%s result=%s timestamp_ms=%d duration_ms=%d",
                 safe_request, stage, result, int(time.time() * 1000), duration_ms or 0,
                 extra={"safe_ai_trace": True})

    @staticmethod
    def _fallback_dispatch_result(response):
        result = response.headers.get("X-SmartTijara-Reply-Outcome", "UNKNOWN")
        return result if result in {"SENT", "QUEUED", "SKIPPED", "FAILED", "UNKNOWN"} else "UNKNOWN"

    @staticmethod
    def _trace_fallback_dispatch(request_id, channel, result, category):
        try:
            safe_request = str(uuid.UUID(str(request_id)))
        except (ValueError, TypeError, AttributeError):
            safe_request = "UNAVAILABLE"
        stage = {"STARTED": "AI_FALLBACK_SEND_STARTED", "SENT": "AI_FALLBACK_SEND_SUCCEEDED",
                 "FAILED": "AI_FALLBACK_SEND_FAILED"}.get(result, "AI_FALLBACK_DISPATCH_"+result)
        safe_category = category if category in {"QUOTA_OR_RATE_LIMIT", "TEMPORARY_PROVIDER_ERROR", "TIMEOUT", "INVALID_RESPONSE"} else "UNKNOWN"
        log.info("event=ai_fallback_send request_id=%s channel=%s stage=%s result=%s failure_category=%s timestamp_ms=%d",
                 safe_request, channel, stage, result, safe_category, int(time.time()*1000),
                 extra={"safe_ai_trace": True})

    async def _fail_instagram_turn(self, message, request_id, reason: str):
        try:
            response = await self._post(f"{self._gateway_base_url()}/api/internal/conversations/ai-turn/fail",
                                       json={"sellerId": message.seller_id,
                                             "conversationId": str(message.conversation_id),
                                             "sourceMessageId": message.message_id,
                                             "requestId": str(request_id), "reason": reason},
                                       timeout=INTERNAL_HTTP_TIMEOUT_SECONDS)
            response.raise_for_status()
            self._trace_instagram(request_id, "AI_RESPONSE_GENERATION", reason)
        except Exception:
            self._trace_instagram(request_id, "AI_FAILURE_PERSISTENCE", "FAILED")

    async def _execute_instagram_turn(self, message, deadline: Optional[float]):
        await self._execute_instagram_batch([message], deadline)

    async def _execute_instagram_batch(self, messages, deadline: Optional[float]):
        from app.main import ChatRequest, ChatMessageFragment, chat_with_agent
        from app.instagram_source_policy import partition_sources, media_dependent_question, safe_clarification, LEGACY_ATTACHMENT
        from app.instagram_reply import (image_unavailable_reply, instagram_order_receipt, instagram_product_image,
                                         instagram_image_delivery_content, instagram_image_not_attempted)

        message = messages[0]
        request_id = message.request_id
        claim_started = time.monotonic()
        claimed = False
        dispatch_started = False
        try:
            is_batch = len(messages) > 1
            source_ids = list(dict.fromkeys(item.message_id for item in messages))
            classification = "AI_HANDLING"
            for item in messages:
                if item.source_kind not in (None, "SUPPORTED_TEXT"):
                    continue
                current = classify_message(item.content)
                if current == "REQUIRES_ATTENTION":
                    classification = current
                    break
                if current == "HOT_LEAD":
                    classification = current
            claim_payload = {"sellerId": message.seller_id,
                             "conversationId": str(message.conversation_id),
                             "classification": classification}
            claim_payload["sourceMessageIds" if is_batch else "sourceMessageId"] = source_ids if is_batch else source_ids[0]
            self._trace_instagram(request_id, "AI_BATCH_CLAIM_STARTED", "STARTED")
            response = await self._post(f"{self._gateway_base_url()}/api/internal/conversations/ai-turn/" + ("claim-batch" if is_batch else "claim"),
                                       json=claim_payload,
                                       timeout=INTERNAL_HTTP_TIMEOUT_SECONDS)
            response.raise_for_status()
            turn = gateway_json(response)
            self._trace_instagram(turn.get("requestId", request_id), "AI_BATCH_CLAIM_COMPLETED",
                                  "CLAIMED" if turn.get("result") == "CLAIMED" else "SKIPPED",
                                  int((time.monotonic()-claim_started)*1000))
            if turn.get("result") != "CLAIMED":
                self._trace_instagram(request_id, "AI_ELIGIBILITY", "SKIPPED",
                                      int((time.monotonic() - claim_started) * 1000))
                return
            request_id = uuid.UUID(turn["requestId"])
            claimed = True
            conversation = turn["conversation"]
            sources = turn["messages"] if is_batch else [turn["message"]]
            authoritative_ids = [source["id"] for source in sources]
            if (conversation.get("channel") != "INSTAGRAM"
                    or conversation.get("id") != str(message.conversation_id)
                    or conversation.get("integrationId") != str(message.integration_id)
                    or conversation.get("providerExternalId") != message.external_participant_id
                    or not authoritative_ids or len(authoritative_ids) != len(set(authoritative_ids))
                    or not set(authoritative_ids).issubset(source_ids)):
                raise ValueError("Invalid authoritative conversation binding")
            canonical_id = turn.get("sourceMessageId", authoritative_ids[0])
            # The durable reply anchor follows SQL source identity; the prompt
            # follows event chronology. A delayed event can put the anchor later.
            if canonical_id not in authoritative_ids:
                raise ValueError("Invalid authoritative batch anchor")
            message = next(item for item in messages if item.message_id == canonical_id)
            self._trace_instagram(request_id, "AI_ELIGIBILITY", "ELIGIBLE")
            batch = partition_sources(sources)
            log.info("event=INSTAGRAM_BATCH_CLASSIFIED request_id=%s total_source_count=%d semantic_text_count=%d supported_media_count=%d unsupported_media_count=%d auxiliary_count=%d unknown_count=%d ignored_count=%d timestamp_ms=%d",
                     str(request_id), len(sources), len(batch.text_sources), batch.counts["SUPPORTED_MEDIA"],
                     batch.counts["UNSUPPORTED_MEDIA"], batch.counts["AUXILIARY_EVENT"],
                     batch.counts["UNKNOWN_EVENT"], batch.counts["IGNORED_EVENT"], int(time.time()*1000))
            if not batch.text_sources and not batch.uninterpreted_source_count:
                # Normally excluded during gateway admission. Terminalize a
                # claimed legacy nonsemantic group without sending/escalating.
                dispatch_started = True
                completed = await self._post(f"{self._gateway_base_url()}/api/internal/conversations/ai-turn/complete",
                                            json={"sellerId": message.seller_id,
                                                  "conversationId": str(message.conversation_id),
                                                  "sourceMessageId": message.message_id,
                                                  "requestId": str(request_id), "reason": "NON_SEMANTIC_ONLY"},
                                            timeout=INTERNAL_HTTP_TIMEOUT_SECONDS)
                completed.raise_for_status()
                self._trace_instagram(request_id, "AUXILIARY_EVENT_HANDLED", "IGNORED_SEMANTICALLY")
                return
            history = [item for item in turn.get("history", []) if item.get("id") not in authoritative_ids
                       and item.get("content") != LEGACY_ATTACHMENT
                       and item.get("sourceKind") in (None, "SUPPORTED_TEXT")]
            # Older intake facts supplement, rather than duplicate, the normal
            # twenty-message history. Both lists were scoped/cut off by Java.
            recent = {(row.get("role"), row.get("content"), row.get("createdAt")) for row in history[-20:]}
            intake_history = [row for row in (turn.get("checkoutIntakeHistory") or [])
                              if isinstance(row, dict) and row.get("role") == "CUSTOMER"
                              and (row.get("role"), row.get("content"), row.get("createdAt")) not in recent]
            prompt_started = time.monotonic()
            prompt = await self._fetch_custom_prompt(message.seller_id)
            self._trace_instagram(request_id, "AI_CONTEXT_SELLER_PROMPT", "COMPLETED",
                                  int((time.monotonic()-prompt_started)*1000))
            # Use the authoritative fragment path for one source too: the
            # legacy message field is capped at 4,000 characters for WhatsApp.
            fragments = [ChatMessageFragment(message_id=source["id"], content=source["content"],
                                            timestamp=datetime.datetime.fromisoformat(source["createdAt"].replace("Z", "+00:00")).timestamp())
                         for source in batch.text_sources]
            generation_started = time.monotonic()
            semantic_text = " ".join(source["content"] for source in batch.text_sources)
            clarify = not fragments or (batch.uninterpreted_source_count and media_dependent_question(semantic_text))
            if clarify:
                result = {"agent_reply": safe_clarification(batch.text_sources, history, prompt),
                          "generation_outcome": "SUCCESS", "failure_category": None}
                handled_stage = "UNSUPPORTED_MEDIA_HANDLED" if batch.counts["UNSUPPORTED_MEDIA"] else "UNKNOWN_EVENT_HANDLED"
                self._trace_instagram(request_id, handled_stage, "SAFE_CLARIFICATION")
            else:
                from app.customer_context import build_customer_context
                request = ChatRequest(seller_id=message.seller_id, user_id=conversation["providerExternalId"],
                                      channel="INSTAGRAM", conversation_id=str(message.conversation_id),
                                      integration_id=message.integration_id,
                                      message_id=message.message_id, message=batch.text_sources[0]["content"], message_fragments=fragments,
                                      history=history[-20:], custom_prompt=prompt, request_id=request_id,
                                      instagram_uninterpreted_source_count=batch.uninterpreted_source_count,
                                      checkout_context=turn.get("checkoutContext"),
                                      customer_context=build_customer_context(message.seller_id,
                                          str(message.conversation_id), "INSTAGRAM", conversation),
                                      checkout_intake_history=intake_history)
                if batch.uninterpreted_source_count:
                    handled_stage = "UNSUPPORTED_MEDIA_HANDLED" if batch.counts["UNSUPPORTED_MEDIA"] else "UNKNOWN_EVENT_HANDLED"
                    self._trace_instagram(request_id, handled_stage, "CONTINUED_WITH_TEXT")
                self._trace_instagram(request_id, "AI_RESPONSE_GENERATION", "STARTED")
                result = await asyncio.wait_for(chat_with_agent(request, deadline=deadline), timeout=AI_INFERENCE_TIMEOUT_SECONDS)
            reply = result.get("agent_reply")
            if not isinstance(reply, str) or not reply.strip():
                raise ValueError("Empty generated response")
            if "غادي نحولك لواحد من فريقنا" in reply:
                await self._fail_instagram_turn(message, request_id, "AI_HANDOFF")
                return
            receipt = instagram_order_receipt(result, message.seller_id, str(message.conversation_id))
            product_image = instagram_product_image(result) if receipt is None else None
            media_proposed = result.get("media_url") is not None or result.get("media_type") is not None
            if media_proposed:
                reply = image_unavailable_reply(semantic_text)
            # One provider text send. A codepoint is never split at the 1000-byte
            # boundary, and excess text never creates additional Meta messages.
            reply = sanitize_customer_message(reply)
            presentation_truncated = len(reply.encode("utf-8")) > 1000
            reply = reply.encode("utf-8")[:1000].decode("utf-8", errors="ignore").strip()
            if not reply:
                raise ValueError("Empty bounded generated response")
            self._trace_instagram(request_id, "AI_RESPONSE_GENERATION",
                                  "DEGRADED" if result.get("generation_outcome") == "DEGRADED" else "SUCCESS",
                                  int((time.monotonic() - generation_started) * 1000))
            dispatch_started = True
            degraded = result.get("generation_outcome") == "DEGRADED"
            if degraded:
                self._trace_fallback_dispatch(request_id, "INSTAGRAM", "STARTED", result.get("failure_category"))
            reply_payload = {"sellerId": message.seller_id, "channel": "INSTAGRAM",
                             "conversationId": str(message.conversation_id), "sourceMessageId": message.message_id,
                             "requestId": str(request_id), "agentReply": reply,
                             "generationOutcome": result.get("generation_outcome", "SUCCESS"),
                             "failureCategory": result.get("failure_category") if degraded else None}
            if not degraded and receipt is not None:
                reply_payload["orderId"] = receipt["id"]
            elif product_image is not None:
                reply_payload.update(product_image)
            send_response = await self._post(f"{self._gateway_base_url()}/api/internal/chat/send-reply",
                                            json=reply_payload,
                                            timeout=DISPATCH_HTTP_TIMEOUT_SECONDS)
            send_response.raise_for_status()
            if product_image is not None and instagram_image_not_attempted(send_response, reply_payload):
                # The Gateway committed the owned claim's terminal failure before
                # returning this proof. Do not send again or overwrite its state.
                self._trace_instagram(request_id, "OUTBOUND_GATEWAY", "NOT_ATTEMPTED")
                return
            if degraded:
                self._trace_fallback_dispatch(request_id, "INSTAGRAM", self._fallback_dispatch_result(send_response),
                                             result.get("failure_category"))
            self._trace_instagram(request_id, "OUTBOUND_GATEWAY", self._fallback_dispatch_result(send_response))
            delivered_image_content = instagram_image_delivery_content(send_response) if product_image is not None else None
            if (not degraded and self._fallback_dispatch_result(send_response) == "SENT"
                    and "product_reference" in result
                    and (not media_proposed or delivered_image_content is not None)):
                from app.main import remember_presented_product
                await remember_presented_product(request,
                    None if presentation_truncated else result["product_reference"],
                    delivered_image_content if product_image is not None else reply)
        except (asyncio.TimeoutError, TimeoutError):
            if dispatch_started:
                # The gateway owns durable send outcome. Its HTTP response may
                # time out after Meta accepted; never resubmit or overwrite it.
                self._trace_instagram(request_id, "OUTBOUND_GATEWAY", "UNKNOWN")
                if locals().get("degraded"):
                    self._trace_fallback_dispatch(request_id, "INSTAGRAM", "UNKNOWN", result.get("failure_category"))
            elif claimed:
                await self._fail_instagram_turn(message, request_id, "AI_TIMEOUT")
            else:
                self._trace_instagram(request_id, "AI_ELIGIBILITY", "FAILED")
        except Exception as error:
            from app.main import _model_failure_diagnostic
            category, status = _model_failure_diagnostic(error)
            self._trace_instagram(request_id, "AI_FAILURE_"+category, "FAILED")
            if dispatch_started:
                self._trace_instagram(request_id, "OUTBOUND_GATEWAY", "FAILED")
                if locals().get("degraded"):
                    self._trace_fallback_dispatch(request_id, "INSTAGRAM", "FAILED", result.get("failure_category"))
            elif claimed:
                await self._fail_instagram_turn(message, request_id,
                    "AI_TIMEOUT" if category in {"TIMEOUT", "DEADLINE_EXCEEDED"} else "AI_GENERATION_FAILED")
            else:
                self._trace_instagram(request_id, "AI_ELIGIBILITY", "FAILED")

    async def _handle_failure(self, msg_id: str, data: Dict[str, str], error_msg: str):
        try:
            retries = int(data.get("retries", 0))

            if retries >= MAX_RETRIES:
                log.error(f"FATAL: Chat message {msg_id} reached MAX_RETRIES. Moving to DLQ.")
                dlq_payload = {
                    **data,
                    "original_id": msg_id,
                    "final_error": error_msg,
                    "failed_at": str(asyncio.get_event_loop().time())
                }

                async def _dlq_and_ack():
                    await self.redis.xadd(DEAD_LETTER_KEY, dlq_payload, maxlen=10000, approximate=True)
                    await self.redis.xack(STREAM_KEY, GROUP_NAME, msg_id)

                await asyncio.shield(_dlq_and_ack())
            else:
                log.info(f"Retrying chat message {msg_id} (attempt {retries + 1}/{MAX_RETRIES})")
                new_payload = {**data, "retries": str(retries + 1)}

                async def _requeue_and_ack():
                    await self.redis.xadd(STREAM_KEY, new_payload, maxlen=100000, approximate=True)
                    await self.redis.xack(STREAM_KEY, GROUP_NAME, msg_id)

                await asyncio.shield(_requeue_and_ack())

        except Exception as e:
            log.error(f"Critical error in failure handler for chat {msg_id}: {e}")
            traceback.print_exc()

    async def _log_customer_message_to_gateway(
            self,
            seller_id: str,
            sender_phone: str,
            content: str,
            message_id: str,
            created_at: str,
    ) -> None:
        log_url = f"{self._gateway_base_url()}/api/internal/chat/log-message"
        payload = {
            "sellerId": seller_id,
            "phone": sender_phone,
            "role": "CUSTOMER",
            "content": content,
            "messageId": message_id,
            "createdAt": created_at,
            "source": "AI_WORKER",
        }
        response = await self._post(log_url, json=payload, timeout=INTERNAL_HTTP_TIMEOUT_SECONDS)
        response.raise_for_status()

    async def _send_managed_error_reply(self, seller_id: str, sender_phone: str,
                                       source_message_id: Optional[str] = None, source_message=None):
        await self._sync_terminal_failure(seller_id, sender_phone)
        spring_boot_url = f"{self._gateway_base_url()}/api/internal/chat/send-reply"
        fallback_text = "سمح ليا بزاف، وقع مشكل تقني فهاد اللحظة. حاول مرة أخرى من بعد شوية."

        reply_payload = {
            "sellerId": seller_id,
            "phone": sender_phone,
            "agentReply": fallback_text,
            "sourceMessageId": source_message_id,
            "escalationNotice": True,
            **(self._whatsapp_epoch_payload(source_message) if source_message is not None else {}),
        }
        try:
            response = await self._post(spring_boot_url, json=reply_payload, timeout=DISPATCH_HTTP_TIMEOUT_SECONDS)
            response.raise_for_status()
        except Exception as sb_err:
            # A failed/ambiguous dispatch is not a sent AI history entry.
            log.error("event=whatsapp_managed_notice_dispatch result=FAILED error_type=%s", type(sb_err).__name__)

    async def _send_fallback_reply(
            self,
            seller_id: str,
            sender_phone: str,
            message_type: str = "audio",
            source_message_id: Optional[str] = None,
            source_message=None,
    ):
        spring_boot_url = f"{self._gateway_base_url()}/api/internal/chat/send-reply"
        fallback_text = (
            "سمح ليا خويا، ما قدرتش نشوف الصورة ديالك مزيان. تقدر تكتب ليا شنو بغيتي نعاونك فيه؟"
            if message_type == "image"
            else "سمح ليا خويا، ما قدرتش نسمع الرسالة الصوتية ديالك مزيان. تقدر تكتب ليا الرسالة ديالك؟"
        )
        reply_payload = {
            "sellerId": seller_id,
            "phone": sender_phone,
            "agentReply": fallback_text,
            "sourceMessageId": source_message_id,
            **(self._whatsapp_epoch_payload(source_message) if source_message is not None else {}),
        }
        try:
            await self._post(spring_boot_url, json=reply_payload, timeout=DISPATCH_HTTP_TIMEOUT_SECONDS)
        except Exception as e:
            log.error(f"Failed to send fallback reply: {e}")

    @staticmethod
    def _is_upsert_skipped(result: Dict[str, object]) -> bool:
        return result.get("skipped") is True

    @staticmethod
    def _is_permanent_upsert_failure(exc: BaseException) -> bool:
        if isinstance(exc, httpx.HTTPStatusError):
            response = exc.response
            if response is None:
                return False
            if response.status_code in (204, 404):
                return True
            body = (response.text or "")[:300].lower()
            if "seller" in body and "not found" in body:
                return True
        return False

    async def _replay_pending_sync(self, sync_json: str) -> None:
        try:
            sync_data = json.loads(sync_json)
        except json.JSONDecodeError as decode_err:
            log.error(f"Guardian: invalid pending sync payload, dropping: {decode_err}")
            await self.redis.srem(PENDING_SYNC_SET, sync_json)
            return

        try:
            result = await self._upsert_conversation(
                seller_id=sync_data["seller_id"],
                sender_phone=sync_data["sender_phone"],
                customer_name=None,
                last_message=sync_data["last_message"],
                status=sync_data["status"],
                delta=sync_data["delta"],
                record_history=False,
            )
            await self.redis.srem(PENDING_SYNC_SET, sync_json)
            if self._is_upsert_skipped(result):
                log.info(
                    "Guardian: dropped terminal state sync (seller deleted) "
                    f"seller={sync_data['seller_id']} phone={sync_data['sender_phone']}"
                )
            else:
                log.info(
                    "Guardian: Successfully replayed state sync for "
                    f"{sync_data['seller_id']}/{sync_data['sender_phone']}"
                )
        except Exception as exc:
            if self._is_permanent_upsert_failure(exc):
                await self.redis.srem(PENDING_SYNC_SET, sync_json)
                log.info(
                    "Guardian: dropped terminal state sync (permanent failure) "
                    f"seller={sync_data.get('seller_id')} phone={sync_data.get('sender_phone')}: {exc}"
                )
                return
            await self._schedule_pending_sync_retry(sync_json, sync_data, exc)

    async def _schedule_pending_sync_retry(
            self,
            sync_json: str,
            sync_data: Dict[str, object],
            error: Exception,
    ) -> None:
        retries = int(sync_data.get("retry_count", 0))
        await self.redis.srem(PENDING_SYNC_SET, sync_json)

        if retries >= MAX_PENDING_SYNC_RETRIES:
            log.error(
                "Guardian: giving up on pending state sync after %s retries "
                "seller=%s phone=%s error=%s",
                MAX_PENDING_SYNC_RETRIES,
                sync_data.get("seller_id"),
                sync_data.get("sender_phone"),
                error,
            )
            return

        sync_data["retry_count"] = retries + 1
        new_json = json.dumps(sync_data)
        await self.redis.sadd(PENDING_SYNC_SET, new_json)
        log.warning(
            "Guardian: pending state sync retry %s/%s seller=%s phone=%s error=%s",
            retries + 1,
            MAX_PENDING_SYNC_RETRIES,
            sync_data.get("seller_id"),
            sync_data.get("sender_phone"),
            error,
        )

    async def _upsert_conversation(
            self,
            seller_id: str,
            sender_phone: str,
            customer_name: Optional[str],
            last_message: str,
            status: str,
            delta: int,
            record_history: bool = True,
            message_id: Optional[str] = None,
            created_at: Optional[str] = None,
    ) -> Dict[str, object]:
        upsert_url = f"{self._gateway_base_url()}/api/internal/conversations/upsert"
        payload = {
            "sellerId": seller_id,
            "customerPhone": sender_phone,
            "customerName": customer_name,
            "lastMessage": last_message,
            "lastMessageRole": "CUSTOMER",
            "status": status,
            "priorityDelta": delta,
            "recordHistory": record_history,
            "messageId": message_id,
            "createdAt": created_at,
        }
        response = await self._put(upsert_url, json=payload, timeout=INTERNAL_HTTP_TIMEOUT_SECONDS)
        response.raise_for_status()
        if response.status_code == 204 or not response.content:
            log.info(
                f"Upsert skipped (seller deleted) seller={seller_id} user={sender_phone}"
            )
            return {"skipped": True, "reason": UPSERT_SKIP_REASON_SELLER_DELETED}
        return response.json()

    async def _sync_terminal_failure(self, seller_id: str, sender_phone: str):
        sync_payload = {
            "seller_id": seller_id,
            "sender_phone": sender_phone,
            "last_message": "⚠️ فشل الرد الآلي - يتطلب تدخل بشري",
            "status": "REQUIRES_ATTENTION",
            "delta": 10,
            "retry_count": 0,
        }
        try:
            result = await self._upsert_conversation(
                seller_id=seller_id,
                sender_phone=sender_phone,
                customer_name=None,
                last_message=sync_payload["last_message"],
                status=sync_payload["status"],
                delta=sync_payload["delta"],
                record_history=False
            )
            if self._is_upsert_skipped(result):
                log.info(
                    f"Terminal state sync skipped (seller deleted) seller={seller_id} user={sender_phone}"
                )
                return
        except Exception as state_err:
            log.error(f"Failed to sync conversation state to REQUIRES_ATTENTION: {state_err}. Writing to fallback set.")
            try:
                await self.redis.sadd(PENDING_SYNC_SET, json.dumps(sync_payload))
            except Exception as redis_err:
                log.error(f"CRITICAL: Failed to write fallback sync to Redis: {redis_err}")

    @staticmethod
    def _last_message_for(message_type: str, message_text: str) -> str:
        if message_type == "image":
            return "Image message"
        if message_type == "audio":
            return "Audio message"
        return message_text or ""

    async def _fetch_custom_prompt(self, seller_id: str) -> str:
        prompt_url = f"{self._gateway_base_url()}/api/internal/seller/{seller_id}/prompt"
        try:
            response = await self._get(prompt_url, timeout=INTERNAL_HTTP_TIMEOUT_SECONDS)
            response.raise_for_status()
            data = response.json()
        except Exception:
            log.warning("event=seller_prompt_fetch result=FAILED")
            return ""

        custom_prompt = data.get("customPrompt", "")
        prompt_str = custom_prompt if isinstance(custom_prompt, str) else ""
        max_discount = data.get("maxDiscountPercent")
        if isinstance(max_discount, int) and not isinstance(max_discount, bool):
            clamped = max(0, min(20, max_discount))
            if "[MAX_DISCOUNT_PERCENT:" not in prompt_str:
                suffix = f"[MAX_DISCOUNT_PERCENT: {clamped}%]"
                prompt_str = f"{prompt_str.rstrip()}\n{suffix}".strip()
        return prompt_str

    @staticmethod
    def _gateway_base_url() -> str:
        gateway_url = os.getenv("GATEWAY_INTERNAL_URL", "http://api-gateway:8080").rstrip("/")
        for suffix in ("/api/internal/chat/send-reply", "/api/internal/chat/get-media"):
            if gateway_url.endswith(suffix):
                return gateway_url[:-len(suffix)]
        return gateway_url

    def _spawn_debounce_task(self, seller_id: str, user_id: str, ts: str) -> None:
        task = asyncio.create_task(self._debounce_task(seller_id, user_id, ts))
        self._debounce_tasks.add(task)
        CHAT_DEBOUNCE_TASKS.set(len(self._debounce_tasks))

        def _cleanup(done_task: asyncio.Task[None]) -> None:
            self._debounce_tasks.discard(done_task)
            CHAT_DEBOUNCE_TASKS.set(len(self._debounce_tasks))

        task.add_done_callback(_cleanup)

    @staticmethod
    def _parse_buffer_key(buffer_key: str) -> Optional[Tuple[str, str]]:
        try:
            prefix, seller_id, user_id = buffer_key.split(":", 2)
        except ValueError:
            return None

        if prefix != "buffer" or not seller_id or not user_id:
            return None
        return seller_id, user_id

    @staticmethod
    def _stream_value(data: Dict[str, str], snake_case_key: str, legacy_key: str) -> Optional[str]:
        return data.get(snake_case_key) or data.get(legacy_key)


chat_worker = ChatWorker()
