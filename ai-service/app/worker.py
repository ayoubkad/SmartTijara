import asyncio
import json
import logging
import os
import socket
import time
import traceback
import random
import uuid
from typing import List, Dict, Any, Tuple, Optional

import redis.asyncio as aioredis
from app.db import encode_passages_batch, vector_db
from app.langfuse_tracing import (
    enter_langfuse_observation,
    exit_langfuse_observation,
    get_langfuse,
    start_langfuse_observation,
)
from app.metrics import REDIS_STREAM_LAG, REDIS_STREAM_PENDING

log = logging.getLogger(__name__)

# Configuration via environment variables
STREAM_KEY = os.getenv("INGESTION_STREAM_KEY", "ingestion:events")
DEAD_LETTER_KEY = os.getenv("INGESTION_DEAD_KEY", "ingestion:dead")
GROUP_NAME = os.getenv("INGESTION_GROUP", "ingestion-group")


def _default_consumer_name(prefix: str) -> str:
    host = socket.gethostname().replace(":", "-").replace("/", "-")
    return f"{prefix}-{host}-{os.getpid()}-{uuid.uuid4().hex[:8]}"


CONSUMER_NAME = os.getenv("INGESTION_CONSUMER") or _default_consumer_name("fastapi-ingestion-worker")
BATCH_SIZE = int(os.getenv("INGESTION_BATCH_SIZE", "100"))
MAX_RETRIES = 3
REDIS_SOCKET_TIMEOUT_SECONDS = float(os.getenv("REDIS_SOCKET_TIMEOUT_SECONDS", "10.0"))
REDIS_SOCKET_CONNECT_TIMEOUT_SECONDS = float(os.getenv("REDIS_SOCKET_CONNECT_TIMEOUT_SECONDS", "5.0"))
REDIS_RETRY_ON_TIMEOUT = os.getenv("REDIS_RETRY_ON_TIMEOUT", "false").lower() == "true"
STREAM_METRICS_INTERVAL_SECONDS = float(os.getenv("STREAM_METRICS_INTERVAL_SECONDS", "30.0"))


class IngestionWorker:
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
        self.consecutive_batch_failures = 0
        self._last_stream_metrics_at = 0.0

    async def setup(self):
        """Ensures the consumer group exists."""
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
        self._task = asyncio.create_task(self._loop())
        log.info(f"Ingestion worker started: {CONSUMER_NAME}")

    async def stop(self):
        self._running = False
        if self._task:
            self._task.cancel()
            try:
                await self._task
            except asyncio.CancelledError:
                pass
        await self.redis.close()
        log.info("Ingestion worker stopped.")

    async def _loop(self):
        while self._running:
            if self.consecutive_batch_failures >= 3:
                log.critical("Circuit breaker triggered: >= 3 consecutive batch failures. Backing off for 30 seconds.")
                await asyncio.sleep(30)
                
            try:
                # 1. First, check for PENDING messages (from previous crashes)
                # This handles messages we claimed but didn't ACK.
                pending = await self.redis.xreadgroup(
                    GROUP_NAME, CONSUMER_NAME, {STREAM_KEY: "0"},
                    count=BATCH_SIZE, block=1000
                )
                if pending:
                    for _stream, messages in pending:
                        await self._process_batch(messages)

                await self._record_stream_metrics()

                # 2. Then, read NEW messages
                response = await self.redis.xreadgroup(
                    GROUP_NAME, CONSUMER_NAME, {STREAM_KEY: ">"},
                    count=BATCH_SIZE, block=5000
                )

                if not response:
                    continue

                for _stream, messages in response:
                    await self._process_batch(messages)

            except Exception as e:
                log.error(f"Error in ingestion worker loop: {e}")
                self.consecutive_batch_failures += 1
                await asyncio.sleep(5)  # Backoff on error

    async def _record_stream_metrics(self):
        now = time.time()
        if now - self._last_stream_metrics_at < STREAM_METRICS_INTERVAL_SECONDS:
            return
        self._last_stream_metrics_at = now
        try:
            groups = await self.redis.xinfo_groups(STREAM_KEY)
        except Exception as exc:
            log.debug("Unable to record ingestion stream metrics: %s", exc)
            return

        for group in groups:
            name = group.get("name")
            if isinstance(name, bytes):
                name = name.decode("utf-8", errors="replace")
            if name != GROUP_NAME:
                continue

            pending = group.get("pending", 0) or 0
            lag = group.get("lag", 0) or 0
            REDIS_STREAM_PENDING.labels(stream=STREAM_KEY, group=GROUP_NAME).set(pending)
            REDIS_STREAM_LAG.labels(stream=STREAM_KEY, group=GROUP_NAME).set(lag)

    async def _process_batch(self, messages: List[Tuple[str, Dict[str, str]]]):
        """
        Fast-Path: Process batch for performance.
        Fallback-Path: Process individual items if the batch fails to isolate poison messages.
        """
        if not messages:
            return

        items_to_upsert = []
        msg_ids = []
        msg_data_map = {}

        langfuse = get_langfuse()
        batch_cm = None
        if langfuse:
            batch_cm = start_langfuse_observation(
                langfuse,
                as_type="span",
                name="ingestion.process_batch",
                metadata={
                    "stream": STREAM_KEY,
                    "consumer": CONSUMER_NAME,
                    "group": GROUP_NAME,
                    "batch_size": len(messages),
                },
                input={"message_count": len(messages)},
            )

        exc: Optional[BaseException] = None
        try:
            if batch_cm:
                enter_langfuse_observation(batch_cm)

            log.info(f"Received {len(messages)} messages from stream.")

            for msg_id, data in messages:
                try:
                    seller_id = data.get("sellerId")
                    product_id = data.get("productId")
                    content = data.get("content", "")

                    if not seller_id or not product_id:
                        log.warning(f"Invalid message format msg_id={msg_id}, skipping.")
                        await self.redis.xack(STREAM_KEY, GROUP_NAME, msg_id)
                        continue

                    items_to_upsert.append((seller_id, product_id, content, {}))
                    msg_ids.append(msg_id)
                    msg_data_map[msg_id] = data

                except Exception as e:
                    log.error(f"Early parse error for {msg_id}: {e}")
                    await self._handle_failure(msg_id, data, str(e))

            if not items_to_upsert:
                return

            try:
                contents = [c for _, _, c, _ in items_to_upsert]
                embed_cm = None
                if langfuse:
                    embed_cm = start_langfuse_observation(
                        langfuse,
                        as_type="span",
                        name="ingestion.embed_batch",
                        metadata={"count": len(contents)},
                        input={"count": len(contents)},
                    )
                if embed_cm:
                    enter_langfuse_observation(embed_cm)
                try:
                    embeddings = await encode_passages_batch(contents)
                finally:
                    if embed_cm:
                        exit_langfuse_observation(embed_cm)
            except Exception as e:
                log.error(f"Batch embedding computation failed: {e}. Falling back to individual processing.")
                embeddings = None  # Signal fallback to compute individually

            if embeddings:

                async def _persist_and_ack_batch():
                    await vector_db.upsert_products_batch(items_to_upsert, embeddings=embeddings)
                    await self.redis.xack(STREAM_KEY, GROUP_NAME, *msg_ids)

                try:
                    # 🚀 ATTEMPT 1: BATCH (Fast Path)
                    log.debug("Attempting batch upsert for %d products", len(items_to_upsert))
                    upsert_cm = None
                    if langfuse:
                        upsert_cm = start_langfuse_observation(
                            langfuse,
                            as_type="span",
                            name="ingestion.upsert_batch",
                            metadata={"count": len(items_to_upsert)},
                            input={"count": len(items_to_upsert)},
                        )
                    if upsert_cm:
                        enter_langfuse_observation(upsert_cm)
                    try:
                        await asyncio.shield(_persist_and_ack_batch())
                    finally:
                        if upsert_cm:
                            exit_langfuse_observation(upsert_cm)

                    log.info(f"Successfully processed and ACKed batch of {len(msg_ids)}.")
                    self.consecutive_batch_failures = 0
                    return  # Exit batch processing successfully

                except Exception as batch_error:
                    # 🛡️ ATTEMPT 2: INDIVIDUAL (Safe Path / Fallback)
                    log.warning("Batch processing failed. Falling back to individual processing: %s", batch_error)

            # Execute Individual Fallback (if batch failed OR embeddings failed)
            success_count = 0
            for i, (seller_id, product_id, content, metadata) in enumerate(items_to_upsert):
                msg_id = msg_ids[i]
                data = msg_data_map[msg_id]
                # Use precomputed embedding if available, otherwise vector_db.upsert_product will compute it
                embedding = embeddings[i] if embeddings else None

                async def _persist_and_ack_single():
                    await vector_db.upsert_product(seller_id, product_id, content, metadata, embedding=embedding)
                    await self.redis.xack(STREAM_KEY, GROUP_NAME, msg_id)

                try:
                    await asyncio.shield(_persist_and_ack_single())
                    log.debug("Successfully processed product_id=%s (individual fallback)", product_id)
                    success_count += 1
                except Exception as individual_error:
                    log.error(
                        "Individual processing failed for product_id=%s: %s",
                        product_id,
                        individual_error,
                    )
                    await self._handle_failure(msg_id, data, str(individual_error))

            if success_count == 0 and len(items_to_upsert) > 0:
                log.error("Complete failure in individual fallback processing")

            self.consecutive_batch_failures = 0

        except Exception as e:
            exc = e
            raise
        finally:
            if batch_cm:
                exit_langfuse_observation(batch_cm, exc)

    async def _handle_failure(self, msg_id: str, data: Dict[str, str], error_msg: str):
        """
        Manages retries by re-queuing to the tail with an incremented counter.
        Moves to DLQ after MAX_RETRIES.
        """
        try:
            retries = int(data.get("retries", 0))
            product_id = data.get("productId", "unknown")

            if retries >= MAX_RETRIES:
                log.error(f"FATAL: Product {product_id} (msg={msg_id}) reached MAX_RETRIES. Moving to DLQ.")
                # Move to Dead-Letter Stream
                dlq_payload = {
                    **data,
                    "original_id": msg_id,
                    "final_error": error_msg,
                    "failed_at": str(asyncio.get_event_loop().time())
                }
                async def _dlq_and_ack():
                    await self.redis.xadd(DEAD_LETTER_KEY, dlq_payload, maxlen=10000, approximate=True)
                    # ACK the original to remove it from the processing pipeline
                    await self.redis.xack(STREAM_KEY, GROUP_NAME, msg_id)
                await asyncio.shield(_dlq_and_ack())
            else:
                # Re-queue to the tail of the stream with incremented retry count
                log.info(f"Retrying product {product_id} (attempt {retries + 1}/{MAX_RETRIES})")
                new_payload = {**data, "retries": str(retries + 1)}
                
                async def _requeue_and_ack():
                    base_delay = min(6.0, 1.5 ** retries)
                    jitter = random.uniform(0.1, 0.5)
                    total_delay = base_delay + jitter
                    log.debug(f"Applying backoff of {total_delay:.2f}s before requeuing product_id={product_id}")
                    await asyncio.sleep(total_delay)
                    # Add new message, then ACK old
                    await self.redis.xadd(STREAM_KEY, new_payload, maxlen=100000, approximate=True)
                    await self.redis.xack(STREAM_KEY, GROUP_NAME, msg_id)
                await asyncio.shield(_requeue_and_ack())
                
        except Exception as e:
            log.error(f"Critical error in failure handler for {msg_id}: {e}")
            traceback.print_exc()

ingestion_worker = IngestionWorker()
