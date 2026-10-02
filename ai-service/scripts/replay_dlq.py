#!/usr/bin/env python3
"""
SmartTijara Dead Letter Queue (chat:dead) Replay Tool
=====================================================

Provides safe, audited replay of failed chat messages from the Redis Stream DLQ (`chat:dead`)
back into `chat:events` for re-processing.

Key Safety Features:
1. Anti-Conversation Drift: Verifies the current conversation state in PostgreSQL before replaying.
   Skips messages if the conversation has progressed since the crash or if it is currently
   under human control (REQUIRES_ATTENTION, HUMAN_TAKEN, RESOLVED).
2. Dual Dedup Key Purge: Cleanses both Worker keys (`chat:processed:{msg_id}`) and Gateway Ingress
   keys (`smarttijara:dedup:msg:{seller_id}:{msg_id}`, `smarttijara:webhook:processed:{msg_id}`)
   to prevent silent dropping of replayed messages.
3. Batch-Controlled Execution: Defaults to batches of 5 to protect LLM quota budget.
4. Dry-Run & Detailed Inspection: Comprehensive `--list` and `--dry-run` modes.
"""

from __future__ import annotations
import argparse
import asyncio
import datetime
import json
import logging
import os
import sys
from typing import Any, Dict, List, Optional, Tuple
from urllib.parse import urlsplit

import asyncpg
import redis.asyncio as aioredis

logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s [%(levelname)s] %(message)s",
    datefmt="%Y-%m-%d %H:%M:%S",
)
log = logging.getLogger("replay_dlq")

DEAD_LETTER_KEY = os.getenv("CHAT_DEAD_KEY", "chat:dead")
STREAM_KEY = os.getenv("CHAT_STREAM_KEY", "chat:events")


class ConfigurationError(ValueError):
    """Configuration messages contain property names, never credential values."""


def parse_args():
    parser = argparse.ArgumentParser(
        description="SmartTijara DLQ (chat:dead) Replay & Audit Tool"
    )
    parser.add_argument(
        "--list",
        action="store_true",
        help="List all messages in DLQ with error summary and conversation drift analysis",
    )
    parser.add_argument(
        "--id",
        dest="entry_id",
        type=str,
        help="Replay a specific dead message entry by Redis stream ID (e.g., 1789843929230-0)",
    )
    parser.add_argument(
        "--filter",
        dest="filter_term",
        type=str,
        help="Filter messages by substring in error message, correlation ID, or phone",
    )
    parser.add_argument(
        "--batch-size",
        type=int,
        default=5,
        help="Maximum number of messages to replay in this run (default: 5)",
    )
    parser.add_argument(
        "--dry-run",
        action="store_true",
        help="Simulate replay and print actions without modifying Redis or Postgres",
    )
    parser.add_argument(
        "--force",
        action="store_true",
        help="Force replay even if conversation drift or human takeover status is detected",
    )
    return parser.parse_args()


async def get_redis_client() -> aioredis.Redis:
    redis_url = os.getenv("REDIS_URL", "redis://localhost:6379")
    redis_password = os.getenv("REDIS_PASSWORD")
    try:
        url_password = urlsplit(redis_url).password
    except ValueError:
        raise ConfigurationError("REDIS_URL must be a valid authenticated Redis URL") from None
    if not redis_password and not url_password:
        raise ConfigurationError("REDIS_PASSWORD or an authenticated REDIS_URL must be configured")
    try:
        # Pass separate credentials without interpolating them into a URI.
        return aioredis.from_url(redis_url, password=redis_password, decode_responses=True)
    except ValueError:
        raise ConfigurationError("REDIS_URL must be a valid authenticated Redis URL") from None


async def get_db_pool() -> Optional[asyncpg.Pool]:
    password = os.getenv("POSTGRES_PASSWORD")
    if not password:
        # Keep this outside the connection fallback: missing credentials must fail.
        raise ConfigurationError("POSTGRES_PASSWORD must be configured")
    try:
        pool = await asyncpg.create_pool(
            host=os.getenv("POSTGRES_HOST", "localhost"),
            port=int(os.getenv("POSTGRES_PORT", "5432")),
            user=os.getenv("POSTGRES_USER", "smarttijara_user"),
            password=password,
            database=os.getenv("POSTGRES_DB", "smarttijara_db"),
            min_size=1,
            max_size=3,
            timeout=5.0,
            command_timeout=5.0,
        )
        return pool
    except Exception as e:
        log.warning("Could not connect to PostgreSQL (drift checks may be skipped): %s", type(e).__name__)
        return None


async def check_conversation_drift(
    pool: Optional[asyncpg.Pool],
    seller_id: str,
    customer_phone: str,
    dead_msg_timestamp: float,
) -> Tuple[str, Optional[Dict[str, Any]]]:
    """
    Checks if the conversation in PostgreSQL has drifted or been taken over.
    Returns (verdict, conversation_row).
    Verdicts:
    - 'ELIGIBLE'
    - 'DRIFT_PROGRESS' (activity after the dead message)
    - 'DRIFT_HUMAN_CARE' (status is REQUIRES_ATTENTION, HUMAN_TAKEN, RESOLVED)
    - 'NO_DB_RECORD' (eligible)
    """
    if not pool or not seller_id or not customer_phone:
        return "ELIGIBLE", None

    try:
        async with pool.acquire() as conn:
            row = await conn.fetchrow(
                """
                SELECT id, status, last_activity, last_message
                FROM conversations
                WHERE seller_id = $1::uuid AND customer_phone = $2
                """,
                seller_id,
                customer_phone,
            )
            if not row:
                return "NO_DB_RECORD", None

            status = row["status"]
            last_activity = row["last_activity"]

            # Check if conversation status indicates human takeover or resolved
            if status in ("REQUIRES_ATTENTION", "HUMAN_TAKEN", "RESOLVED"):
                return f"DRIFT_HUMAN_CARE ({status})", dict(row)

            # Check if newer activity occurred after the dead message
            if last_activity:
                # last_activity is a timezone-aware datetime (UTC)
                last_act_ts = last_activity.timestamp()
                # 10 second tolerance
                if last_act_ts > (dead_msg_timestamp + 10.0):
                    return f"DRIFT_PROGRESS (last activity {last_activity.isoformat()})", dict(row)

            return "ELIGIBLE", dict(row)
    except Exception as err:
        log.debug("Drift check failed for %s/%s: %s", seller_id, customer_phone, err)
        return "ELIGIBLE", None


async def purge_dedup_keys(redis: aioredis.Redis, seller_id: str, message_id: str):
    """
    Purges all deduplication keys associated with a message:
    1. Worker deduplication: chat:processed:{message_id}
    2. Gateway Ingress deduplication: smarttijara:dedup:msg:{seller_id}:{message_id}
    3. Gateway processed / processing flags
    """
    keys_to_del = [
        f"chat:processed:{message_id}",
        f"smarttijara:dedup:msg:{seller_id}:{message_id}",
        f"smarttijara:webhook:processed:{message_id}",
        f"smarttijara:webhook:processing:{message_id}",
    ]
    await redis.delete(*keys_to_del)


def parse_raw_messages(raw_msgs_val: Any) -> List[Dict[str, Any]]:
    if not raw_msgs_val:
        return []
    if isinstance(raw_msgs_val, str):
        try:
            raw_msgs_val = json.loads(raw_msgs_val)
        except Exception:
            return []
    if not isinstance(raw_msgs_val, list):
        return []
    result = []
    for item in raw_msgs_val:
        if isinstance(item, str):
            try:
                item = json.loads(item)
            except Exception:
                continue
        if isinstance(item, dict):
            result.append(item)
    return result


async def list_dlq(redis: aioredis.Redis, pool: Optional[asyncpg.Pool], filter_term: Optional[str] = None):
    entries = await redis.xrange(DEAD_LETTER_KEY, "-", "+")
    print(f"\n==================== DLQ ({DEAD_LETTER_KEY}) AUDIT REPORT ====================")
    print(f"Total entries in DLQ: {len(entries)}\n")

    displayed = 0
    for idx, (entry_id, data) in enumerate(entries):
        err = data.get("final_error", "")
        corr = data.get("correlation_id", "")
        phone = data.get("sender_phone", "")
        seller = data.get("seller_id", "")
        raw_msgs = parse_raw_messages(data.get("raw_messages"))

        first_msg = raw_msgs[0] if raw_msgs else {}
        content_snippet = (first_msg.get("content") or "")[:50].replace("\n", " ")
        msg_ts = first_msg.get("timestamp") or 0.0

        search_corpus = f"{err} {corr} {phone} {seller} {content_snippet}".lower()
        if filter_term and filter_term.lower() not in search_corpus:
            continue

        verdict, row = await check_conversation_drift(pool, seller, phone, msg_ts)
        displayed += 1

        print(f"[{idx+1}] ID: {entry_id} | Corr: {corr or 'N/A'} | Phone: {phone}")
        print(f"    - Error    : {err[:90]}")
        print(f"    - Content  : \"{content_snippet}\"")
        print(f"    - Verdict  : {verdict}")
        if row:
            print(f"    - DB State : status={row.get('status')} last_activity={row.get('last_activity')}")
        print("-" * 75)

    print(f"\nSummary: {displayed} of {len(entries)} entries matched criteria.")


async def run_replay(
    redis: aioredis.Redis,
    pool: Optional[asyncpg.Pool],
    entry_id: Optional[str] = None,
    filter_term: Optional[str] = None,
    batch_size: int = 5,
    dry_run: bool = False,
    force: bool = False,
) -> Dict[str, Any]:
    entries = await redis.xrange(DEAD_LETTER_KEY, "-", "+")
    results = {
        "replayed_count": 0,
        "skipped_drift_count": 0,
        "skipped_filter_count": 0,
        "details": [],
    }

    candidates = []
    for e_id, data in entries:
        if entry_id and e_id != entry_id:
            continue

        err = data.get("final_error", "")
        corr = data.get("correlation_id", "")
        phone = data.get("sender_phone", "")
        seller = data.get("seller_id", "")
        raw_msgs = parse_raw_messages(data.get("raw_messages"))

        first_msg = raw_msgs[0] if raw_msgs else {}
        content_snippet = (first_msg.get("content") or "")[:50].replace("\n", " ")
        msg_ts = first_msg.get("timestamp") or 0.0

        search_corpus = f"{err} {corr} {phone} {seller} {content_snippet}".lower()
        if filter_term and filter_term.lower() not in search_corpus:
            results["skipped_filter_count"] += 1
            continue

        verdict, row = await check_conversation_drift(pool, seller, phone, msg_ts)
        is_eligible = verdict in ("ELIGIBLE", "NO_DB_RECORD") or force

        candidates.append({
            "entry_id": e_id,
            "seller_id": seller,
            "sender_phone": phone,
            "correlation_id": corr,
            "final_error": err,
            "raw_messages": raw_msgs,
            "verdict": verdict,
            "is_eligible": is_eligible,
        })

    log.info("Found %d matching candidate messages in DLQ.", len(candidates))

    to_replay = [c for c in candidates if c["is_eligible"]][:batch_size]
    skipped_drift = [c for c in candidates if not c["is_eligible"]]
    results["skipped_drift_count"] = len(skipped_drift)

    for item in skipped_drift:
        log.warning(
            "⏭️  SKIP ID %s (Phone %s): %s (use --force to override)",
            item["entry_id"],
            item["sender_phone"],
            item["verdict"],
        )

    for item in to_replay:
        e_id = item["entry_id"]
        seller = item["seller_id"]
        phone = item["sender_phone"]
        corr = item["correlation_id"]
        raw_msgs = item["raw_messages"]

        log.info(
            "🚀 [%s] Processing ID %s (Phone %s, Corr %s)",
            "DRY-RUN" if dry_run else "REPLAY",
            e_id,
            phone,
            corr or "N/A",
        )

        if dry_run:
            results["replayed_count"] += 1
            results["details"].append({
                "entry_id": e_id,
                "status": "dry_run_success",
                "phone": phone,
                "messages_count": len(raw_msgs),
            })
            continue

        # Real Execution:
        # 1. Purge dedup keys for all sub-messages
        for m in raw_msgs:
            m_id = m.get("message_id")
            if m_id:
                await purge_dedup_keys(redis, seller, m_id)

        # 2. Re-publish each message to chat:events stream
        published_ids = []
        for m in raw_msgs:
            m_type = m.get("type") or "text"
            m_content = m.get("content") or ""
            m_id = m.get("message_id") or e_id
            stream_payload = {
                "sellerId": seller,
                "senderPhone": phone,
                "messageType": m_type,
                "messageText": m_content,
                "lastMessage": m_content,
                "messageId": m_id,
                "mimetype": m.get("mimetype") or "",
                "mediaKey": m.get("media_key") or "",
                "messageJson": m.get("message_json") or "",
                "customerName": m.get("customer_name") or "",
                "conversationStatus": "HOT_LEAD",
                "priorityDelta": "20",
                "replayedFromDlq": "true",
                "originalCorrelationId": corr or "",
            }
            new_stream_id = await redis.xadd(STREAM_KEY, stream_payload)
            published_ids.append(new_stream_id)

        # 3. Delete from chat:dead
        await redis.xdel(DEAD_LETTER_KEY, e_id)

        # 4. Update DLQ Length Gauge
        try:
            from app.metrics import CHAT_DEAD_LETTER_LENGTH
            new_dlq_len = await redis.xlen(DEAD_LETTER_KEY)
            CHAT_DEAD_LETTER_LENGTH.set(float(new_dlq_len))
        except Exception:
            pass

        results["replayed_count"] += 1
        results["details"].append({
            "entry_id": e_id,
            "status": "replayed",
            "phone": phone,
            "new_stream_ids": published_ids,
        })
        log.info("✅ Replayed entry %s -> published to %s (stream IDs: %s) and deleted from %s",
                 e_id, STREAM_KEY, published_ids, DEAD_LETTER_KEY)

    return results


async def main_cli():
    args = parse_args()
    redis = None
    pool = None

    try:
        redis = await get_redis_client()
        pool = await get_db_pool()
        if args.list:
            await list_dlq(redis, pool, args.filter_term)
            return

        res = await run_replay(
            redis=redis,
            pool=pool,
            entry_id=args.entry_id,
            filter_term=args.filter_term,
            batch_size=args.batch_size,
            dry_run=args.dry_run,
            force=args.force,
        )

        mode_str = "[DRY RUN] " if args.dry_run else ""
        print(f"\n{mode_str}Replay Summary:")
        print(f"  - Replayed successfully : {res['replayed_count']}")
        print(f"  - Skipped due to drift  : {res['skipped_drift_count']}")
        print(f"  - Skipped by filter     : {res['skipped_filter_count']}")

        dlq_rem = await redis.xlen(DEAD_LETTER_KEY)
        print(f"  - Remaining DLQ messages: {dlq_rem}\n")
    finally:
        if redis is not None:
            await redis.aclose()
        if pool:
            await pool.close()


if __name__ == "__main__":
    try:
        asyncio.run(main_cli())
    except ConfigurationError as error:
        log.error("%s", error)
        sys.exit(1)
    except Exception as error:
        log.error("Replay failed (%s); check configuration and connectivity.", type(error).__name__)
        sys.exit(1)
