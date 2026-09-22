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
from typing import Dict, List, Optional, Tuple, cast

import redis.asyncio as aioredis
from app.config import ALLOWED_MEDIA_TYPES, sanitize_log_value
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

# 🟢 تمديد الـ Window لـ تجميع أضمن للـ رسائل المتلاحقة
MESSAGE_DEBOUNCE_SECONDS = int(os.getenv("MESSAGE_DEBOUNCE_SECONDS", "7"))
MESSAGE_BUFFER_MAX_SIZE = int(os.getenv("MESSAGE_BUFFER_MAX_SIZE", "5"))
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
BUFFER_TTL = MESSAGE_DEBOUNCE_SECONDS * 10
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
-- ARGV[1] = message_json     serialized BufferedMessage
-- ARGV[2] = buffer_ttl       string(int): BUFFER_TTL
-- ARGV[3] = dedup_ttl        "3600"
-- Returns: -1 if duplicate, otherwise LLEN after push

local existing = redis.call('GET', KEYS[2])
if existing then return -1 end
redis.call('SET', KEYS[2], '1', 'EX', tonumber(ARGV[3]))
redis.call('RPUSH', KEYS[1], ARGV[1])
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
    secret = os.getenv(
        "SMARTTIJARA_INTERNAL_API_SECRET",
        os.getenv("INTERNAL_SERVICE_SECRET", "smarttijara-internal-service-secret-at-least-32-chars-2026!"),
    )
    if secret:
        return {header_name: secret}
    return {}


def _inject_internal_auth_headers(url: str, kwargs: dict) -> dict:
    gateway_base = ChatWorker._gateway_base_url()
    is_gateway_call = (
        url.startswith(gateway_base)
        or "/api/internal/" in url
        or "/api/webhook/notify-seller" in url
    )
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
                log.error(f"Error processing chat message {msg_id}: {e}")
                await self._handle_failure(msg_id, data, str(e))

        if success_count > 0:
            self.consecutive_failures = 0

    async def _process_single_message(self, msg_id: str, data: Dict[str, str]):
        seller_id = self._stream_value(data, "seller_id", "sellerId")
        sender_phone = self._stream_value(data, "sender_phone", "senderPhone")
        message_type = self._stream_value(data, "message_type", "messageType") or "text"
        message_text = self._stream_value(data, "message_text", "messageText") or ""

        if not seller_id or not sender_phone:
            log.warning(f"Invalid chat message msg_id={msg_id}, missing fields.")
            await self.redis.xack(STREAM_KEY, GROUP_NAME, msg_id)
            return

        if message_type == "text" and not message_text:
            log.warning(f"Text message without text msg_id={msg_id}")
            await self.redis.xack(STREAM_KEY, GROUP_NAME, msg_id)
            return

        if message_type not in {"text", "audio", "image"}:
            log.warning(f"Unsupported message_type={message_type} msg_id={msg_id}")
            await self.redis.xack(STREAM_KEY, GROUP_NAME, msg_id)
            return

        try:
            timestamp_ms = int(msg_id.split("-")[0])
            timestamp = timestamp_ms / 1000.0
        except Exception:
            timestamp = time.time()

        message_id = self._stream_value(data, "message_id", "messageId") or msg_id

        from app.main import BufferedMessage
        buffered_msg = BufferedMessage(
            type=message_type,
            content=message_text,
            timestamp=timestamp,
            seller_id=seller_id,
            sender_phone=sender_phone,
            message_id=message_id,
            audio_base64=None,
            image_base64=None,
            mimetype=self._stream_value(data, "mimetype", "mimetype"),
            media_key=self._stream_value(data, "media_key", "mediaKey"),
            message_json=self._stream_value(data, "message_json", "messageJson"),
            customer_name=self._stream_value(data, "customer_name", "customerName")
        )

        dedup_key = f"chat:processed:{message_id}"
        buffer_key = f"buffer:{seller_id}:{sender_phone}"
        timer_key = f"timer:{seller_id}:{sender_phone}"

        try:
            llen = await self.redis.eval(
                LUA_BUFFER_ADD,
                3,
                buffer_key,
                dedup_key,
                GUARDIAN_SET,
                buffered_msg.model_dump_json(),
                str(BUFFER_TTL),
                str(DEDUP_TTL_SECONDS)
            )
        except Exception as e:
            log.error(f"Redis error during LUA_BUFFER_ADD for msg_id={msg_id}: {e}. Falling back to single processing.")
            try:
                await self.redis.xack(STREAM_KEY, GROUP_NAME, msg_id)
            except Exception as ack_error:
                log.error(f"Failed to XACK after Redis fallback msg_id={msg_id}: {ack_error}")

            await self._run_locked_pipeline(
                seller_id=seller_id,
                user_id=sender_phone,
                expected_ts="",
                force_msgs=[buffered_msg.model_dump_json()]
            )
            return

        if llen == -1:
            log.info(
                f"Duplicate WhatsApp message detected: message_id={message_id or msg_id}. Performing instant ACK and skipping.")
            await self.redis.xack(STREAM_KEY, GROUP_NAME, msg_id)
            return

        try:
            await self.redis.xack(STREAM_KEY, GROUP_NAME, msg_id)
        except Exception as e:
            log.error(f"Failed to XACK buffered chat message msg_id={msg_id}: {e}. Dedup key remains for safe retry.")
            return

        if llen >= MESSAGE_BUFFER_MAX_SIZE:
            log.info(f"Buffer size {llen} >= max size {MESSAGE_BUFFER_MAX_SIZE}. Force flushing.")
            await self._run_locked_pipeline(seller_id, sender_phone, "")
            return

        try:
            timer_set = await self.redis.set(timer_key, str(timestamp), ex=TIMER_TTL, nx=True)
        except Exception as e:
            log.error(f"Redis error setting timer for {buffer_key}: {e}. Guardian will recover orphaned buffer.")
            return
        if not timer_set:
            log.info(f"Timer key {timer_key} already set by another worker. Debouncer is active.")
            return

        self._spawn_debounce_task(seller_id, sender_phone, str(timestamp))

    async def _debounce_task(self, seller_id: str, user_id: str, ts: str):
        buffer_key = f"buffer:{seller_id}:{user_id}"
        log.info(f"Debounce task started for {buffer_key} with ts={ts}")
        try:
            await asyncio.sleep(MESSAGE_DEBOUNCE_SECONDS / 2.0)

            buffered_messages = await self.redis.lrange(buffer_key, 0, -1)
            buffer_size = len(buffered_messages)
            if buffer_size == 0:
                log.info(f"Debounce Phase 1: Buffer for {buffer_key} already flushed. Exit.")
                return
            elif buffer_size == 1:
                log.info(f"Debounce Phase 1: Buffer for {buffer_key} has 1 message. Waiting for Phase 2.")
                await asyncio.sleep(MESSAGE_DEBOUNCE_SECONDS / 2.0)
                await self._run_locked_pipeline(seller_id, user_id, ts)
            else:
                log.info(f"Debounce Phase 1: Burst confirmed (size={buffer_size}) for {buffer_key}. Force-flushing.")
                await self._run_locked_pipeline(seller_id, user_id, "")
        except asyncio.CancelledError:
            raise
        except Exception as e:
            log.error(f"Error in debounce task for {buffer_key}: {e}", exc_info=True)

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
                        log.info(f"Processing batch of {len(flushed_msgs)} messages for {lock_key}")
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
            DAILY_QUOTA_EXHAUSTED_REPLY,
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
            except Exception as e:
                log.error(f"Error deserializing buffered message: {e}")

        if not messages:
            return

        messages.sort(key=lambda m: m.timestamp)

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
                    await self._send_fallback_reply(seller_id, sender_phone, msg.type, msg.message_id)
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
                        await self._send_fallback_reply(seller_id, sender_phone, msg.type, msg.message_id)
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
                        await self._send_fallback_reply(seller_id, sender_phone, msg.type, msg.message_id)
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

            if conversation.get("status") in ("HUMAN_TAKEN", "REQUIRES_ATTENTION"):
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
            if TAKEOVER_PHRASE in agent_reply:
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

            spring_boot_url = f"{self._gateway_base_url()}/api/internal/chat/send-reply"
            reply_payload = {
                "sellerId": seller_id,
                "phone": sender_phone,
                "agentReply": agent_reply,
                "mediaUrl": media_url,
                "mediaType": media_type,
                "sourceMessageId": last_effective_msg_id,
            }
            log.info(f"Sending batch reply to Spring Boot for user={sender_phone}")
            try:
                sb_resp = await self._post(spring_boot_url, json=reply_payload, timeout=DISPATCH_HTTP_TIMEOUT_SECONDS)
                sb_resp.raise_for_status()
            except httpx.HTTPStatusError as http_err:
                log.error(
                    f"🚨 [Delivery Desync Panic] Failed to dispatch AI message to WhatsApp. Status: {http_err.response.status_code}. Correlation ID: {uuid.uuid4().hex[:8]}")
                await self._send_managed_error_reply(seller_id, sender_phone)
                return
            except Exception as net_err:
                log.error(
                    f"🚨 [Delivery Desync Panic] Network error dispatching AI message to Gateway. Error: {net_err}. Correlation ID: {uuid.uuid4().hex[:8]}")
                await self._send_managed_error_reply(seller_id, sender_phone)
                return

        except GeminiDailyQuotaExceededError as e:
            log.warning(f"⚠️ [Daily Quota Fallback] Daily RPD quota limit reached for {seller_id}/{sender_phone}: {e}")
            spring_boot_url = f"{self._gateway_base_url()}/api/internal/chat/send-reply"
            reply_payload = {
                "sellerId": seller_id,
                "phone": sender_phone,
                "agentReply": DAILY_QUOTA_EXHAUSTED_REPLY,
                "sourceMessageId": last_effective_msg_id if "last_effective_msg_id" in locals() else None,
            }
            try:
                await self._post(spring_boot_url, json=reply_payload, timeout=DISPATCH_HTTP_TIMEOUT_SECONDS)
            except Exception as sb_err:
                log.error(f"Failed to send daily quota fallback reply: {sb_err}")
            return

        except GeminiMaxQuotaExhaustedError as e:
            log.error(f"⚠️ [Managed Fallback] Quota boundary hit for {seller_id}/{sender_phone}: {e}")
            spring_boot_url = f"{self._gateway_base_url()}/api/internal/chat/send-reply"
            reply_payload = {
                "sellerId": seller_id,
                "phone": sender_phone,
                "agentReply": "عذراً، ضغط العناية بالطلبات مرتفع حالياً، سأجيبك بعد لحظات قليلة آلياً.",
                "sourceMessageId": last_effective_msg_id if "last_effective_msg_id" in locals() else None,
            }
            try:
                await self._post(spring_boot_url, json=reply_payload, timeout=DISPATCH_HTTP_TIMEOUT_SECONDS)
            except Exception as sb_err:
                log.error(f"Failed to send fallback reply: {sb_err}")
            return

        except GeminiServerUnavailableError as e:
            log.error(
                f"🚨 [Upstream Congestion Fallback] Upstream 503 capacity breach for {seller_id}/{sender_phone}: {e}")
            spring_boot_url = f"{self._gateway_base_url()}/api/internal/chat/send-reply"
            reply_payload = {
                "sellerId": seller_id,
                "phone": sender_phone,
                "agentReply": "عذراً، النظام يواجه ضغطاً مؤقتاً. سنقوم بمعالجة طلبك قريباً.",
                "sourceMessageId": last_effective_msg_id if "last_effective_msg_id" in locals() else None,
            }
            try:
                await self._post(spring_boot_url, json=reply_payload, timeout=DISPATCH_HTTP_TIMEOUT_SECONDS)
            except Exception as sb_err:
                log.error(f"Failed to send fallback reply: {sb_err}")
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

        except (asyncio.TimeoutError, TimeoutError) as e:
            log.error(f"⚠️ [Timeout Fallback] Inference or download timed out for {seller_id}/{sender_phone}: {e}")
            spring_boot_url = f"{self._gateway_base_url()}/api/internal/chat/send-reply"
            reply_payload = {
                "sellerId": seller_id,
                "phone": sender_phone,
                "agentReply": "عذراً، تأخر الرد بسبب الضغط على النظام. سيتم التواصل معك قريباً.",
                "sourceMessageId": last_effective_msg_id if "last_effective_msg_id" in locals() else None,
            }
            try:
                await self._post(spring_boot_url, json=reply_payload, timeout=DISPATCH_HTTP_TIMEOUT_SECONDS)
            except Exception as sb_err:
                log.error(f"Failed to send timeout fallback reply: {sb_err}")

            dlq_payload = {
                "seller_id": seller_id,
                "sender_phone": sender_phone,
                "batch_size": str(len(raw_messages)),
                "raw_messages": json.dumps(raw_messages),
                "final_error": "Inference or download timed out",
                "failed_at": str(asyncio.get_event_loop().time())
            }
            try:
                await self.redis.xadd(DEAD_LETTER_KEY, dlq_payload, maxlen=10000, approximate=True)
            except Exception as dlq_err:
                log.error(f"Failed to write timeout failure to DLQ: {dlq_err}")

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

    async def _send_managed_error_reply(self, seller_id: str, sender_phone: str):
        spring_boot_url = f"{self._gateway_base_url()}/api/internal/chat/send-reply"
        fallback_text = "سمح ليا بزاف، وقع مشكل تقني فهاد اللحظة. حاول مرة أخرى من بعد شوية."

        reply_payload = {
            "sellerId": seller_id,
            "phone": sender_phone,
            "agentReply": fallback_text
        }
        try:
            await self._post(spring_boot_url, json=reply_payload, timeout=DISPATCH_HTTP_TIMEOUT_SECONDS)
        except Exception as sb_err:
            log.error(f"Failed to send managed error reply to WhatsApp/Dashboard: {sb_err}")

            log_url = f"{self._gateway_base_url()}/api/internal/chat/log-message"
            payload = {
                "sellerId": seller_id,
                "phone": sender_phone,
                "role": "AI",
                "content": fallback_text,
                "messageId": str(uuid.uuid4()),
                "createdAt": datetime.datetime.now(datetime.timezone.utc).isoformat().replace("+00:00", "Z"),
            }
            try:
                await self._post(log_url, json=payload, timeout=INTERNAL_HTTP_TIMEOUT_SECONDS)
                await self._upsert_conversation(
                    seller_id=seller_id,
                    sender_phone=sender_phone,
                    customer_name=None,
                    last_message=fallback_text,
                    status="AI_HANDLING",
                    delta=0,
                    record_history=False,
                    message_id=payload["messageId"],
                    created_at=payload["createdAt"]
                )
            except Exception as e:
                log.error(f"Failed to update conversation last_message for managed error reply: {e}")

    async def _send_fallback_reply(
            self,
            seller_id: str,
            sender_phone: str,
            message_type: str = "audio",
            source_message_id: Optional[str] = None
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
        except Exception as e:
            log.warning(f"Could not fetch custom prompt for seller={seller_id}: {e}")
            return ""

        custom_prompt = data.get("customPrompt", "")
        return custom_prompt if isinstance(custom_prompt, str) else ""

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
