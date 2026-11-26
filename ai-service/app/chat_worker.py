from __future__ import annotations

import asyncio
import hashlib
import logging
import os
import socket
import time
import traceback
from typing import Dict, List, Optional, Tuple, cast
import uuid

import httpx
import redis.asyncio as aioredis

from app.config import sanitize_log_value
from app.metrics import CHAT_DEAD_LETTER_LENGTH, CHAT_DEBOUNCE_TASKS, REDIS_STREAM_LAG, REDIS_STREAM_PENDING
from app.worker_batch_runners import (
    AI_BATCH_MAX_SOURCE_MESSAGES,
    AI_INFERENCE_DEADLINE_SECONDS,
    AI_INFERENCE_TIMEOUT_SECONDS,
    CHAT_LOCK_TIMEOUT_SECONDS,
    DEAD_LETTER_KEY,
    ESCALATION_KEYWORDS,
    HOT_LEAD_KEYWORDS,
    classify_message,
    execute_batch,
    execute_instagram_batch,
    priority_delta,
)
from app.worker_stream_ingestion import (
    BUFFER_TTL,
    DEDUP_TTL_SECONDS,
    GROUP_NAME,
    GUARDIAN_SET,
    LUA_ATOMIC_FLUSH,
    LUA_BUFFER_ADD,
    LUA_EXTEND_LOCK,
    LUA_RELEASE_LOCK,
    MESSAGE_DEBOUNCE_SECONDS,
    STREAM_KEY,
    TIMER_TTL,
    process_single_stream_message,
)
from app.worker_gateway_client import (
    ConversationUpsertPayload,
    CustomerMessageLogPayload,
    DISPATCH_HTTP_TIMEOUT_SECONDS,
    FallbackReplyRequest,
    INTERNAL_HTTP_TIMEOUT_SECONDS,
    InstagramTurnFailureRequest,
    MAX_PENDING_SYNC_RETRIES,
    ManagedErrorReplyRequest,
    SyncRetryContext,
    UPSERT_SKIP_REASON_SELLER_DELETED,
    admit_instagram_source,
    fail_instagram_turn,
    fetch_custom_prompt,
    gateway_base_url,
    get_gateway_internal_headers,
    inject_gateway_auth_headers,
    is_permanent_upsert_failure,
    is_upsert_skipped,
    log_customer_message_to_gateway,
    replay_pending_sync,
    schedule_pending_sync_retry,
    send_fallback_reply,
    send_managed_error_reply,
    sync_terminal_failure,
    upsert_conversation,
)

log = logging.getLogger(__name__)


def _default_consumer_name(prefix: str) -> str:
    host = socket.gethostname().replace(":", "-").replace("/", "-")
    return f"{prefix}-{host}-{os.getpid()}-{uuid.uuid4().hex[:8]}"


CONSUMER_NAME = os.getenv("CHAT_CONSUMER") or _default_consumer_name("fastapi-chat-worker")
BATCH_SIZE = int(os.getenv("CHAT_BATCH_SIZE", "10"))
MAX_RETRIES = 3
MESSAGE_BUFFER_MAX_SIZE = int(os.getenv("MESSAGE_BUFFER_MAX_SIZE", "5"))
REDIS_SOCKET_TIMEOUT_SECONDS = float(os.getenv("REDIS_SOCKET_TIMEOUT_SECONDS", "10.0"))
REDIS_SOCKET_CONNECT_TIMEOUT_SECONDS = float(os.getenv("REDIS_SOCKET_CONNECT_TIMEOUT_SECONDS", "5.0"))
REDIS_RETRY_ON_TIMEOUT = os.getenv("REDIS_RETRY_ON_TIMEOUT", "false").lower() == "true"
STREAM_METRICS_INTERVAL_SECONDS = float(os.getenv("STREAM_METRICS_INTERVAL_SECONDS", "30.0"))
GUARDIAN_SCAN_COUNT = int(os.getenv("GUARDIAN_SCAN_COUNT", "200"))
GUARDIAN_MAX_KEYS_PER_TICK = int(os.getenv("GUARDIAN_MAX_KEYS_PER_TICK", "500"))
HTTP_MAX_CONNECTIONS = int(os.getenv("AI_WORKER_HTTP_MAX_CONNECTIONS", "200"))
HTTP_MAX_KEEPALIVE_CONNECTIONS = int(os.getenv("AI_WORKER_HTTP_MAX_KEEPALIVE_CONNECTIONS", "50"))
GUARDIAN_INTERVAL = MESSAGE_DEBOUNCE_SECONDS * 2
PENDING_SYNC_SET = os.getenv("PENDING_SYNC_KEY", "smarttijara:pending_state_syncs")


def _inject_internal_auth_headers(url: str, kwargs: dict) -> dict:
    return inject_gateway_auth_headers(url, kwargs, base_url=ChatWorker._gateway_base_url())


async def _cancel_and_await_task(task: Optional[asyncio.Task[None]]) -> None:
    if not task:
        return
    task.cancel()
    try:
        await task
    except asyncio.CancelledError:
        pass


class ChatWorker:
    def __init__(self):
        from app.metrics import InstrumentedRedis

        raw_client = aioredis.from_url(
            os.getenv("REDIS_URL", "redis://localhost:6379"),
            decode_responses=True,
            socket_timeout=REDIS_SOCKET_TIMEOUT_SECONDS,
            socket_connect_timeout=REDIS_SOCKET_CONNECT_TIMEOUT_SECONDS,
            retry_on_timeout=REDIS_RETRY_ON_TIMEOUT,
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

    @staticmethod
    def _now() -> float:
        return time.time()

    async def setup(self):
        try:
            await self.redis.xgroup_create(STREAM_KEY, GROUP_NAME, id="0", mkstream=True)
            log.info("Created Redis Stream consumer group: %s on %s", GROUP_NAME, STREAM_KEY)
        except Exception as exc:
            if "BUSYGROUP" in str(exc):
                log.info("Redis Stream consumer group %s already exists.", GROUP_NAME)
            else:
                log.error("Failed to setup Redis Stream group: %s", exc)

    async def start(self):
        self._running = True
        self._http_client = httpx.AsyncClient(
            limits=httpx.Limits(max_connections=HTTP_MAX_CONNECTIONS, max_keepalive_connections=HTTP_MAX_KEEPALIVE_CONNECTIONS)
        )
        self._task = asyncio.create_task(self._loop())
        self._guardian_task = asyncio.create_task(self._guardian_loop())
        log.info("Chat worker started: %s", CONSUMER_NAME)

    async def _drain_debounce_tasks(self) -> None:
        if not self._debounce_tasks:
            return
        try:
            await asyncio.wait_for(asyncio.gather(*list(self._debounce_tasks), return_exceptions=True), timeout=3.0)
        except (asyncio.TimeoutError, Exception):
            for task in self._debounce_tasks:
                if not task.done():
                    task.cancel()
        self._debounce_tasks.clear()
        CHAT_DEBOUNCE_TASKS.set(0)

    async def stop(self):
        self._running = False
        log.info("Stopping chat worker and draining active buffers...")
        await _cancel_and_await_task(self._task)
        await _cancel_and_await_task(self._guardian_task)
        await self._drain_debounce_tasks()
        if self._http_client is not None:
            await self._http_client.aclose()
            self._http_client = None
        await self.redis.close()
        log.info("Chat worker stopped cleanly.")

    async def _request(self, method: str, url: str, **kwargs) -> httpx.Response:
        kwargs = _inject_internal_auth_headers(url, kwargs)
        if self._http_client is not None:
            return await getattr(self._http_client, method)(url, **kwargs)
        async with httpx.AsyncClient() as client:
            return await getattr(client, method)(url, **kwargs)

    async def _post(self, url: str, **kwargs) -> httpx.Response:
        return await self._request("post", url, **kwargs)

    async def _put(self, url: str, **kwargs) -> httpx.Response:
        return await self._request("put", url, **kwargs)

    async def _get(self, url: str, **kwargs) -> httpx.Response:
        return await self._request("get", url, **kwargs)

    @staticmethod
    def _update_group_lag_metrics(group: object) -> None:
        if not isinstance(group, dict):
            return
        raw_name = group.get("name")
        group_name = raw_name.decode("utf-8") if isinstance(raw_name, bytes) else raw_name
        if group_name != GROUP_NAME:
            return
        REDIS_STREAM_PENDING.labels(stream=STREAM_KEY, group=GROUP_NAME).set(float(group.get("pending", 0) or 0))
        REDIS_STREAM_LAG.labels(stream=STREAM_KEY, group=GROUP_NAME).set(float(group.get("lag", 0) or 0))

    async def _record_stream_metrics(self) -> None:
        now = time.time()
        if now - self._last_stream_metrics_at < STREAM_METRICS_INTERVAL_SECONDS:
            return
        self._last_stream_metrics_at = now
        try:
            for group in (await self.redis.xinfo_groups(STREAM_KEY)) or []:
                self._update_group_lag_metrics(group)
            CHAT_DEAD_LETTER_LENGTH.set(float(await self.redis.xlen(DEAD_LETTER_KEY)))
        except Exception as metric_err:
            log.debug("Failed to record chat stream metrics: %s", metric_err)

    async def _scan_set_members(self, set_key: str) -> List[str]:
        cursor = self._guardian_scan_cursors.get(set_key, 0)
        members: List[str] = []
        try:
            while len(members) < GUARDIAN_MAX_KEYS_PER_TICK:
                next_cursor, batch = await self.redis.sscan(set_key, cursor=cursor, count=GUARDIAN_SCAN_COUNT)
                cursor = int(next_cursor)
                members.extend(batch or [])
                if cursor == 0:
                    break
            self._guardian_scan_cursors[set_key] = cursor
            return members[:GUARDIAN_MAX_KEYS_PER_TICK]
        except TypeError:
            return list((await self.redis.smembers(set_key)) or [])[:GUARDIAN_MAX_KEYS_PER_TICK]

    async def _claim_stale_messages(self) -> None:
        """Auto-claims messages in PEL that have been idle > 60s from dead/restarted consumers."""
        try:
            res = await self.redis.xautoclaim(
                name=STREAM_KEY, groupname=GROUP_NAME, consumername=CONSUMER_NAME,
                min_idle_time=60000, start_id="0-0", count=BATCH_SIZE,
            )
            messages = res[1] if res and len(res) >= 2 else None
            if messages:
                log.info("Claimed %d stale messages from Redis Stream PEL", len(messages))
                await self._process_messages(messages)
        except Exception as exc:
            log.debug("Auto-claim skipped or failed: %s", sanitize_log_value(exc))

    async def _poll_stream_once(self) -> None:
        await self._claim_stale_messages()
        pending = await self.redis.xreadgroup(GROUP_NAME, CONSUMER_NAME, {STREAM_KEY: "0"}, count=BATCH_SIZE, block=1000)
        for _stream, messages in pending or ():
            await self._process_messages(messages)
        await self._record_stream_metrics()
        response = await self.redis.xreadgroup(GROUP_NAME, CONSUMER_NAME, {STREAM_KEY: ">"}, count=BATCH_SIZE, block=5000)
        for _stream, messages in response or ():
            await self._process_messages(messages)

    async def _loop(self):
        while self._running:
            if self.consecutive_failures >= 3:
                log.critical("Circuit breaker triggered: >= 3 consecutive failures. Backing off for 30 seconds.")
                await asyncio.sleep(30)
            try:
                await self._poll_stream_once()
            except Exception as exc:
                log.error("Error in chat worker loop: %s", exc)
                self.consecutive_failures += 1
                await asyncio.sleep(5)

    async def _process_messages(self, messages: List[Tuple[str, Dict[str, str]]]):
        success_count = 0
        for msg_id, data in messages:
            try:
                await self._process_single_message(msg_id, data)
                success_count += 1
            except Exception as exc:
                if data.get("channel") == "INSTAGRAM":
                    self._trace_instagram(data.get("requestId"), "AI_DISPATCH", "FAILED")
                    await self._handle_failure(msg_id, data, "AI_DISPATCH_FAILED")
                else:
                    log.error("Error processing chat message %s: %s", msg_id, exc)
                    await self._handle_failure(msg_id, data, str(exc))
        if success_count > 0:
            self.consecutive_failures = 0

    async def _process_single_message(self, msg_id: str, data: Dict[str, str]):
        await process_single_stream_message(self, msg_id, data)

    @staticmethod
    def _conversation_lane(channel: str, conversation_id, sender_phone: str) -> str:
        if conversation_id is not None:
            return f"{channel}:{conversation_id}"
        digest = hashlib.sha256(sender_phone.encode("utf-8")).hexdigest()
        return f"{channel}:LEGACY:{digest}"

    @staticmethod
    def _parse_ai_epoch(data) -> Optional[int]:
        value = data.get("ai_epoch", data.get("aiEpoch"))
        if value is None:
            return None
        if isinstance(value, bool):
            raise ValueError("INVALID_AI_EPOCH")
        text = str(value)
        if not text.isascii() or not text.isdigit():
            raise ValueError("INVALID_AI_EPOCH")
        return int(value)

    @staticmethod
    def _trace_debounce(seller_id: str, lane: str, stage: str, count: int = 0):
        lane_hash = hashlib.sha256(f"{seller_id}|{lane}".encode("utf-8")).hexdigest()[:20]
        log.info("event=chat_debounce lane_hash=%s stage=%s timestamp_ms=%d source_count=%d", lane_hash, stage, int(time.time() * 1000), count)

    async def _admit_instagram_source(self, message) -> bool:
        return await admit_instagram_source(self, message)

    async def _whatsapp_epoch_current(self, messages) -> bool:
        captured = {message.ai_epoch for message in messages}
        if captured == {None}:
            return True
        if len(captured) != 1 or None in captured:
            return False
        first = messages[0]
        if first.conversation_id is None:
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
            await asyncio.sleep(MESSAGE_DEBOUNCE_SECONDS)
            generation = await self.redis.get(f"timer:{seller_id}:{user_id}")
            if isinstance(generation, bytes):
                generation = generation.decode()
            if generation == ts:
                await self._run_locked_pipeline(seller_id, user_id, ts)
        except asyncio.CancelledError:
            raise
        except Exception as exc:
            log.error("Error in debounce task: %s", exc, exc_info=True)

    async def _inspect_guardian_buffer_key(self, buffer_key: str) -> None:
        if not await self.redis.exists(buffer_key):
            await self.redis.srem(GUARDIAN_SET, buffer_key)
            log.info("Guardian: Removed expired buffer key %s from %s", buffer_key, GUARDIAN_SET)
            return
        parsed_key = self._parse_buffer_key(buffer_key)
        if parsed_key is None:
            await self.redis.srem(GUARDIAN_SET, buffer_key)
            log.warning("Guardian: Removed invalid buffer key %s from %s", buffer_key, GUARDIAN_SET)
            return
        seller_id, user_id = parsed_key
        if not await self.redis.exists(f"timer:{seller_id}:{user_id}"):
            log.warning("Guardian: Orphaned buffer detected for %s (no active timer). Force-flushing.", buffer_key)
            await self._run_locked_pipeline(seller_id, user_id, "")

    async def _guardian_loop(self):
        log.info("Buffer Guardian loop started.")
        while self._running:
            try:
                await asyncio.sleep(GUARDIAN_INTERVAL)
                for buffer_key in await self._scan_set_members(GUARDIAN_SET):
                    await self._inspect_guardian_buffer_key(buffer_key)
                for sync_json in await self._scan_set_members(PENDING_SYNC_SET):
                    await self._replay_pending_sync(sync_json)
            except asyncio.CancelledError:
                break
            except Exception as exc:
                log.error("Error in Buffer Guardian loop: %s", exc, exc_info=True)

    async def _lock_watchdog_loop(self, lock_key: str, lock_token: str, extend_ms: int, interval_seconds: float):
        try:
            while True:
                await asyncio.sleep(interval_seconds)
                if not await self._extend_lock_once(lock_key, lock_token, extend_ms):
                    break
        except asyncio.CancelledError:
            log.debug("[Watchdog] Cancelled for lock %s", lock_key)

    async def _extend_lock_once(self, lock_key: str, lock_token: str, extend_ms: int) -> bool:
        try:
            if await self.redis.eval(LUA_EXTEND_LOCK, 1, lock_key, lock_token, str(extend_ms)) == 0:
                log.warning("[Watchdog] Lock %s lost or token mismatch. Stopping watchdog.", lock_key)
                return False
            log.debug("[Watchdog] Successfully extended lock %s by %dms", lock_key, extend_ms)
        except asyncio.CancelledError:
            raise
        except Exception as exc:
            log.error("[Watchdog] Transient error extending lock %s: %s", lock_key, exc)
        return True

    async def _acquire_chat_lock(self, lock_key: str, lock_token: str, lock_timeout_ms: int) -> bool:
        start_wait = time.time()
        sleep_time = 0.1
        while time.time() - start_wait < 120.0:
            if await self.redis.set(lock_key, lock_token, nx=True, px=lock_timeout_ms):
                return True
            await asyncio.sleep(sleep_time)
            sleep_time = min(1.5, sleep_time * 1.5)
        log.error("[Lock Timeout] Could not acquire lock %s after 120s", lock_key)
        return False

    async def _run_locked_pipeline(self, seller_id: str, user_id: str, expected_ts: str, force_msgs: Optional[List[str]] = None):
        lock_key = f"lock:chat:{seller_id}:{user_id}"
        lock_token = str(uuid.uuid4())
        lock_timeout_ms = int(CHAT_LOCK_TIMEOUT_SECONDS * 1000)
        log.info("[Lock Queue] Requesting lock for seller=%s, user=%s", seller_id, user_id)
        try:
            if not await self._acquire_chat_lock(lock_key, lock_token, lock_timeout_ms):
                return
            log.info("[Lock Acquired] %s with token %s", lock_key, lock_token)
            watchdog = asyncio.create_task(self._lock_watchdog_loop(lock_key, lock_token, lock_timeout_ms, 10.0))
            try:
                deadline = time.time() + min(AI_INFERENCE_DEADLINE_SECONDS, max(1.0, CHAT_LOCK_TIMEOUT_SECONDS - 5.0))
                flushed = force_msgs or await self.redis.eval(LUA_ATOMIC_FLUSH, 3, f"timer:{seller_id}:{user_id}", f"buffer:{seller_id}:{user_id}", GUARDIAN_SET, expected_ts)
                if flushed:
                    self._trace_debounce(seller_id, user_id, "BATCH_FINALIZED", len(flushed))
                    await self._execute_batch(cast(List[str], flushed), deadline=deadline)
                else:
                    log.info("Nothing to process for %s (already flushed or ts mismatch)", lock_key)
            finally:
                await _cancel_and_await_task(watchdog)
                await self._release_chat_lock(lock_key, lock_token)
        except Exception as exc:
            log.error("Critical error in locked pipeline for %s: %s", lock_key, exc, exc_info=True)

    async def _release_chat_lock(self, lock_key: str, lock_token: str) -> None:
        try:
            await self.redis.eval(LUA_RELEASE_LOCK, 1, lock_key, lock_token)
            log.info("[Lock Released] %s", lock_key)
        except Exception as exc:
            log.error("Failed to release lock %s: %s", lock_key, exc)

    async def _execute_batch(self, raw_messages: List[str], deadline: Optional[float] = None):
        await execute_batch(self, raw_messages, deadline=deadline)

    @staticmethod
    def _trace_instagram(request_id, stage: str, result: str, duration_ms: Optional[int] = None):
        try:
            safe_request = str(uuid.UUID(str(request_id)))
        except (ValueError, TypeError, AttributeError):
            safe_request = "UNAVAILABLE"
        log.info("event=instagram_ai_trace request_id=%s stage=%s result=%s timestamp_ms=%d duration_ms=%d", safe_request, stage, result, int(time.time() * 1000), duration_ms or 0, extra={"safe_ai_trace": True})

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
        stage = {"STARTED": "AI_FALLBACK_SEND_STARTED", "SENT": "AI_FALLBACK_SEND_SUCCEEDED", "FAILED": "AI_FALLBACK_SEND_FAILED"}.get(result, "AI_FALLBACK_DISPATCH_" + result)
        safe_category = category if category in {"QUOTA_OR_RATE_LIMIT", "TEMPORARY_PROVIDER_ERROR", "TIMEOUT", "INVALID_RESPONSE"} else "UNKNOWN"
        log.info("event=ai_fallback_send request_id=%s channel=%s stage=%s result=%s failure_category=%s timestamp_ms=%d", safe_request, channel, stage, result, safe_category, int(time.time() * 1000), extra={"safe_ai_trace": True})

    async def _fail_instagram_turn(self, message, request_id, reason: str):
        await fail_instagram_turn(self, InstagramTurnFailureRequest(message=message, request_id=request_id, reason=reason))

    async def _execute_instagram_turn(self, message, deadline: Optional[float]):
        await self._execute_instagram_batch([message], deadline)

    async def _execute_instagram_batch(self, messages, deadline: Optional[float]):
        await execute_instagram_batch(self, messages, deadline)

    async def _handle_failure(self, msg_id: str, data: Dict[str, str], error_msg: str):
        try:
            retries = int(data.get("retries", 0))
            if retries >= MAX_RETRIES:
                log.error("FATAL: Chat message %s reached MAX_RETRIES. Moving to DLQ.", msg_id)
                payload = {**data, "original_id": msg_id, "final_error": error_msg, "failed_at": str(asyncio.get_event_loop().time())}
                await self._write_and_ack(DEAD_LETTER_KEY, payload, 10000, msg_id)
            else:
                log.info("Retrying chat message %s (attempt %d/%d)", msg_id, retries + 1, MAX_RETRIES)
                await self._write_and_ack(STREAM_KEY, {**data, "retries": str(retries + 1)}, 100000, msg_id)
        except Exception as exc:
            log.error("Critical error in failure handler for chat %s: %s", msg_id, exc)
            traceback.print_exc()

    async def _write_and_ack(self, key: str, payload: Dict[str, str], maxlen: int, msg_id: str) -> None:
        async def _op():
            await self.redis.xadd(key, payload, maxlen=maxlen, approximate=True)
            await self.redis.xack(STREAM_KEY, GROUP_NAME, msg_id)

        await asyncio.shield(_op())

    async def _log_customer_message_to_gateway(self, *args, **kwargs) -> None:
        payload = args[0] if len(args) == 1 and isinstance(args[0], CustomerMessageLogPayload) else CustomerMessageLogPayload(*args, **kwargs)
        await log_customer_message_to_gateway(self, payload)

    async def _send_managed_error_reply(self, seller_id: str, sender_phone: str, source_message_id: Optional[str] = None, source_message=None):
        await send_managed_error_reply(self, ManagedErrorReplyRequest(seller_id=seller_id, sender_phone=sender_phone, source_message_id=source_message_id, source_message=source_message))

    async def _send_fallback_reply(self, *args, **kwargs):
        req = args[0] if len(args) == 1 and isinstance(args[0], FallbackReplyRequest) else FallbackReplyRequest(*args, **kwargs)
        await send_fallback_reply(self, req)

    @staticmethod
    def _is_upsert_skipped(result: Dict[str, object]) -> bool:
        return is_upsert_skipped(result)

    @staticmethod
    def _is_permanent_upsert_failure(exc: BaseException) -> bool:
        return is_permanent_upsert_failure(exc)

    async def _replay_pending_sync(self, sync_json: str) -> None:
        await replay_pending_sync(self, sync_json, PENDING_SYNC_SET)

    async def _schedule_pending_sync_retry(self, sync_json: str, sync_data: Dict[str, object], error: Exception) -> None:
        await schedule_pending_sync_retry(self, SyncRetryContext(sync_json=sync_json, sync_data=sync_data, pending_sync_set=PENDING_SYNC_SET, error=error))

    async def _upsert_conversation(self, *args, **kwargs) -> Dict[str, object]:
        payload = args[0] if len(args) == 1 and isinstance(args[0], ConversationUpsertPayload) else ConversationUpsertPayload(*args, **kwargs)
        return await upsert_conversation(self, payload)

    async def _sync_terminal_failure(self, seller_id: str, sender_phone: str):
        await sync_terminal_failure(self, seller_id, sender_phone, PENDING_SYNC_SET)

    @staticmethod
    def _last_message_for(message_type: str, message_text: str) -> str:
        if message_type == "image":
            return "Image message"
        if message_type == "audio":
            return "Audio message"
        return message_text or ""

    async def _fetch_custom_prompt(self, seller_id: str) -> str:
        return await fetch_custom_prompt(self, seller_id)

    @staticmethod
    def _gateway_base_url() -> str:
        return gateway_base_url()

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
        if prefix != "buffer":
            return None
        if not seller_id or not user_id:
            return None
        return seller_id, user_id

    @staticmethod
    def _stream_value(data: Dict[str, str], snake_case_key: str, legacy_key: str) -> Optional[str]:
        return data.get(snake_case_key) or data.get(legacy_key)


chat_worker = ChatWorker()
